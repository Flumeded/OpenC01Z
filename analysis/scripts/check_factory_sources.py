"""Compile the pinned sampleLight SDK sources and compare selected linked sections to factory 101."""
import csv
import os
import platform
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from verify_assembly import assemble

ROOT = Path(__file__).resolve().parents[2]
SDK = ROOT / "firmware/telink_zigbee_sdk/tl_zigbee_sdk"
DEPS = ROOT / "firmware/.deps"


def compare(image_name, map_name):
    with (ROOT / "analysis/recovered" / map_name).open() as handle:
        rows = list(csv.DictReader(handle, delimiter="\t"))
    image = assemble(image_name)
    project = ET.parse(SDK / "build/zigbee_sampleLight/b85/.cproject")
    flags = ["-O2", "-std=gnu99", "-ffunction-sections", "-fdata-sections", "-fpack-struct",
             "-fshort-enums", "-finline-small-functions", "-fshort-wchar", "-fms-extensions"]
    for option in project.iter("option"):
        kind = option.get("superClass", "")
        for setting in option.findall("listOptionValue"):
            value = setting.attrib["value"]
            if kind.endswith(".compiler.option.def"):
                flags.append("-D" + value)
            elif kind.endswith(".compiler.option.incpath"):
                flags.append("-I" + value.removeprefix("../../../../"))

    runner = []
    env = os.environ.copy()
    if platform.system() == "Darwin":
        runner = [DEPS / "blink", "-jm"]
        env.update(BLINK_OVERLAYS=str(DEPS / "linux") + ":", LD_BIND_NOW="1", MALLOC_MMAP_THRESHOLD_="0")

    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        env["TMPDIR"] = str(work)
        sources = sorted({r["source"] for r in rows if r["source"]})
        objects = {source: f"input{i}.o" for i, source in enumerate(sources)}

        def tool(name, *args, cwd=work):
            subprocess.run([*runner, DEPS / "tc32/bin" / ("tc32-elf-" + name), *args],
                           cwd=cwd, env=env, check=True)

        def compile_one(source):
            tool("gcc", *flags, "-c", source, "-o", work / objects[source], cwd=SDK)
            # Let the linker bind file-local callees whose OEM bodies are outside
            # the sections under comparison. Only symbol visibility is changed.
            locals_to_bind = [r["symbol"] for r in rows if r["kind"] == "local_call" and r["section"] == source]
            if locals_to_bind:
                tool("objcopy", *["--globalize-symbol=" + name for name in locals_to_bind], objects[source])

        with ThreadPoolExecutor(max_workers=min(6, os.cpu_count() or 1)) as pool:
            list(pool.map(compile_one, sources))

        bindings, sections = [], []
        for i, row in enumerate(rows):
            address = int(row["address"], 16)
            if not row["source"]:
                value = address + (row["kind"] in ("call", "local_call"))
                bindings.append(f"{row['symbol']} = {value:#x};")
                continue
            name = f".verified{i}"
            sections.append(f"{name} {address:#x} : {{ KEEP({objects[row['source']]}({row['section']})) }}")
            sections.append(f'ASSERT(SIZEOF({name}) == {row["bytes"]}, "{row["section"]} size")')

        (work / "map.ld").write_text("\n".join([*bindings, "SECTIONS {", *sections,
                                               "/DISCARD/ : { *(*) }", "}"]))
        tool("ld", "--gc-sections", "-T", "map.ld", "-o", "check.elf", *objects.values())
        tool("objcopy", "-O", "binary", "check.elf", "check.bin")
        linked = (work / "check.bin").read_bytes()
        verified = [r for r in rows if r["source"] and r["kind"] != "bss"]
        origin = min(int(r["address"], 16) for r in verified)
        for row in verified:
            address, size = int(row["address"], 16), int(row["bytes"])
            if image_name == "boot":
                offset = address
            elif row["kind"] == "init":
                offset = 0x52468 + address - 0x842400  # Stock initialization image copied to SRAM.
            else:
                offset = address if address < 0x1970 else address - 0x8000
            start = address - origin
            actual, expected = linked[start:start + size], image[offset:offset + size]
            if len(expected) != size or actual != expected:
                raise ValueError(f"{row['symbol']} at {address:#x} differs from the verified listing")

    code = [r for r in verified if r["kind"] in ("function", "functions")]
    functions = sum(len(r["symbol"].split(",")) for r in code)
    print(f"{image_name}: {functions} functions ({sum(int(r['bytes']) for r in code):,} code-section bytes), "
          f"{sum(int(r['bytes']) for r in verified if r not in code):,} data bytes matched "
          f"from {len(sources)} SDK C files")


if __name__ == "__main__":
    compare("application", "sdk-source-map.tsv")
    compare("boot", "sdk-boot-source-map.tsv")
