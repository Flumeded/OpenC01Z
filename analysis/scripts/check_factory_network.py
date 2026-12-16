"""Relink complete network-stack function sections and verify their references."""
import csv
import os
import platform
import struct
import subprocess
import tempfile
from pathlib import Path

from verify_assembly import assemble

ROOT = Path(__file__).resolve().parents[2]
DEPS = ROOT / "firmware/.deps"
ARCHIVE = ROOT / "firmware/telink_zigbee_sdk/tl_zigbee_sdk/stack/zigbee/lib/tc32_gcc/libzb_router.a"


def check_references(image, row):
    address = int(row["address"], 16)
    for ref in filter(None, row["reference_sites"].split(",")):
        site, _, displacement = ref.partition("+")
        pc = int(site.removeprefix("&"), 16)
        word, = struct.unpack_from("<I", image, pc - 0x8000)
        if site.startswith("&"):
            # The literal at this site contains the tagged TC32 function pointer.
            matches = word == address + 1
        elif row["object_or_binding"] == "data" or ":.bss." in row["object_or_binding"]:
            matches = word == address + int(displacement or 0)
        else:
            first, second = word & 0xffff, word >> 16
            signed_high = (first & 1023) - (first & 1024)
            target = pc + 4 + (signed_high << 12) + ((second & 2047) << 1)
            matches = first >> 11 == 18 and second >> 11 == 19 and target == address
        if not matches:
            raise ValueError(f"{pc:#x} does not reference {row['symbol']}")


def check():
    image = assemble("application")
    with (ROOT / "analysis/recovered/network-link-map.tsv").open() as handle:
        rows = list(csv.DictReader(handle, delimiter="\t"))
    sections = []
    bindings = []
    objects = set()
    layout = []
    for row in rows:
        check_references(image, row)
        name = row["symbol"]
        address = int(row["address"], 16)
        kind = row["object_or_binding"]
        if kind in ("data", "code"):
            # Linker function symbols use a tagged address.
            bindings.append(f"{name} = {address + (kind == 'code'):#x};")
        elif ":.bss." in kind:
            # References to a local section symbol must resolve inside its SDK object.
            obj, section = kind.split(":")
            objects.add(obj)
            layout.append(f".{name} {address:#x} (NOLOAD) : {{ KEEP({obj}({section})) }}")
        else:
            objects.add(kind)
            layout.append(f".{name} {address:#x} : {{ KEEP({kind}(.text.{name})) }}")
            sections.append((name, address, int(row["section_bytes"])))

    runner = []
    env = os.environ.copy()
    if platform.system() == "Darwin":
        runner = [DEPS / "blink", "-jm"]
        env.update(LD_BIND_NOW="1", BLINK_OVERLAYS=str(DEPS / "linux") + ":",
                   MALLOC_MMAP_THRESHOLD_="0")
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)

        def run(tool, *args):
            subprocess.run([*runner, DEPS / "tc32/bin" / ("tc32-elf-" + tool), *args],
                           cwd=work, env=env, check=True)

        (work / "layout.ld").write_text("\n".join([
            *bindings, "SECTIONS {", *layout, "/DISCARD/ : { *(*) }", "}"]))
        run("ar", "x", ARCHIVE, *sorted(objects))
        run("ld", "--gc-sections", "-T", "layout.ld", "-o", "network.elf", *sorted(objects))
        for name, address, size in sections:
            run("objcopy", "-j", "." + name, "-O", "binary", "network.elf", "section.bin")
            output = (work / "section.bin").read_bytes()
            start = address - 0x8000
            if len(output) != size or output != image[start:start + size]:
                raise ValueError(f"{name} at {address:#x} differs from factory 101")
    print(f"{len(sections)} sections from {len(objects)} SDK objects matched "
          f"({sum(size for _, _, size in sections):,} bytes)")


if __name__ == "__main__":
    check()
