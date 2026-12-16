"""Build the pinned Telink B85 example or the C01Z application, without device access."""
import argparse
import hashlib
import os
import platform
import re
import shutil
import struct
import subprocess
import tempfile
import urllib.request
import xml.etree.ElementTree as ET
import zlib
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DEPS = ROOT / ".deps"
SDK = ROOT / "telink_zigbee_sdk"

TC32_URL = ("https://raw.githubusercontent.com/pvvx/TLSRPGM/39b41c61f1c69794d71f7c268bb50837e2dd067c/"
            "sources/UART2SWire/tools/linux/tc32_gcc_v2.0.tar.bz2")
TC32_SHA256 = "33b854be3e3db3dba4b4dacdda2cd4ea1c94dfd4d562864a095956de7991b430"


def fetch_deps():
    DEPS.mkdir(exist_ok=True)
    subprocess.run(["git", "-C", ROOT, "submodule", "update", "--init", "--", SDK.name], check=True)
    compiler = DEPS / "tc32"
    with tempfile.TemporaryDirectory(dir=DEPS) as tmp:
        stage = Path(tmp)
        if compiler.exists():
            if not os.access(compiler / "bin/tc32-elf-gcc", os.X_OK):
                raise SystemExit(f"Incomplete toolchain at {compiler}")
            print(f"Using existing toolchain at {compiler}")
        else:
            archive = stage / "tc32.tar.bz2"
            with urllib.request.urlopen(TC32_URL, timeout=90) as source, archive.open("wb") as dest:
                shutil.copyfileobj(source, dest)
            if hashlib.sha256(archive.read_bytes()).hexdigest() != TC32_SHA256:
                raise SystemExit("TC32 archive checksum mismatch")
            subprocess.run(["tar", "-xjf", archive, "-C", stage], check=True)
            (stage / "tc32").rename(compiler)
    print(f"SDK ready at {SDK}, compiler at {compiler}")


def check_c01z_diagnostics(image, symbols, offset, public=False, parent_policy=False, parent_trace=False, services=False):
    if not 0 < symbols["_rstored_"] <= 0x5000:
        raise ValueError("RAM startup code exceeds the original loader's initial copy")
    if "c01z_reserve_counter" not in symbols:
        raise ValueError("Migration of the outgoing Zigbee counter is missing")
    table = symbols["c01z_diag_attrs"] - offset
    types = (0x23, 0x23, 0x21, 0x10, 0x23, 0x23, 0x23, 0x23, 0x41, 0x21)
    if offset != 0x8000 or public:
        types += (0x41,)
    if public:
        types += (0x41, 0x20, 0x21)
    if parent_policy:
        types += (0x10, 0x21)
    if parent_trace:
        types += (0x41,)
    if services:
        types += (0x10, 0x41, 0x23)
    types += (0x21,)
    for slot, expected_type in enumerate(types):
        attr, attr_type, access, storage = struct.unpack_from("<HBBI", image, table + slot * 8)
        expected_id = 0xfffd if slot == len(types) - 1 else slot
        if (attr, attr_type, access) != (expected_id, expected_type, 1):
            raise ValueError(f"Unexpected Zigbee diagnostic attribute at slot {slot}")
        if not symbols["_start_data_"] <= storage < symbols["_end_bss_"]:
            raise ValueError(f"Unexpected storage for diagnostic attribute {attr}")


def linked_function(assembly, name):
    block = re.search(r"^[0-9a-f]+ <" + re.escape(name) + r">:\n(.*?)(?=^\s*$)", assembly, re.M | re.S)
    if not block:
        raise ValueError(f"Missing linked function {name}")
    return block[1]


def check_service_hooks(assembly):
    for caller, callee in (("app_task", "c01z_fade_poll"), ("app_task", "c01z_diag_poll"),
                           ("c01z_diag_poll", "c01z_service_poll"), ("c01z_link_response", "c01z_service_reply")):
        if f"<{callee}>" not in linked_function(assembly, caller):
            raise ValueError(f"Missing service call: {caller} must call {callee}")


def check_link_recovery_image(image, assembly, role, expected_version):
    if struct.unpack_from("<I", image, 2)[0] != expected_version:
        raise ValueError("Unexpected link recovery OTA version")
    for caller, callee in (("zdp_serverCmdHandler", "c01z_link_response"),
                           ("zbdemo_bdbCommissioningCb", "c01z_link_hint"),
                           ("c01z_diag_poll", "c01z_link_poll"),
                           ("c01z_link_poll", "zb_zdoNodeDescReq")):
        if f"<{callee}>" not in linked_function(assembly, caller):
            raise ValueError(f"{caller} has no call to {callee}")
    poll = linked_function(assembly, "c01z_link_poll")
    if ("<zb_routeDiscReq>" in poll) != (role == "router"):
        raise ValueError("Wrong route discovery behavior for the selected role")
    rejoin = poll if "<zb_rejoinReq>" in poll else linked_function(assembly, "secure_rejoin")
    if "<zb_rejoinSecModeSet>" not in rejoin or "<zb_rejoinReq>" not in rejoin:
        raise ValueError("Secure rejoin is missing from link recovery")


def check_parent_policy_image(image, symbols, assembly, expected_version=110):
    if struct.unpack_from("<I", image, 2)[0] != expected_version:
        raise ValueError("Unexpected coordinator-policy OTA version")
    descriptor = symbols["_dstored_bin_"] + symbols["ndt"] - symbols["_start_data_"]
    if image[descriptor] & 7 != 2 or image[descriptor + 2] & 0x0c != 0x0c:
        raise ValueError("Parent policy requires a mains-powered, receiver-on end device")
    # The pinned vendor stack implements discovery in a prebuilt library.
    # Fail the build if a different library bypasses the beacon admission hook.
    update = "tl_zbAdditionNeighborTableUpdate"
    wrapper = "__wrap_" + update
    beacon = linked_function(assembly, "tl_zbMacMlmeBeaconNotifyIndicationHandler")
    if f"<{wrapper}>" not in beacon or f"<{update}>" in beacon or f"<{update}>" not in linked_function(assembly, wrapper):
        raise ValueError("The SDK beacon path does not use the parent-policy filter")
    for caller in ("nwk_assocJoinReq", "nwk_rejoinReq"):
        if "<tl_zbNwkParentChoose>" not in linked_function(assembly, caller):
            raise ValueError(f"{caller} does not use the expected parent selection")
    if "<tl_zbAdditionNeighborEntryGetFromIdx>" not in linked_function(assembly, "tl_zbNwkParentChoose"):
        raise ValueError("The SDK parent selector does not consult the filtered table")


def build(target, output, slot=None, public_role=None, parent_policy=False, link_recovery=False, parent_trace=False, direct_lqi=False):
    if not (SDK / ".git").exists():
        raise SystemExit("Initialize the SDK with git submodule update --init")
    sdk_rev = subprocess.check_output(["git", "-C", ROOT, "rev-parse", ":./" + SDK.name], text=True).strip()
    env = os.environ.copy()
    runner = []
    if platform.system() == "Darwin":
        runner = [str(DEPS / "blink"), "-jm"]
        env.update(LD_BIND_NOW="1", BLINK_OVERLAYS=str(DEPS / "linux") + ":", MALLOC_MMAP_THRESHOLD_="0")
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as scratch:
        work = Path(scratch)
        env["TMPDIR"] = str(work)
        # Export only committed SDK inputs, including the Eclipse build definition.
        archive = work / "sdk.tar"
        subprocess.run(["git", "-C", SDK, "archive", "-o", archive, sdk_rev,
                        "tl_zigbee_sdk"], check=True)
        subprocess.run(["tar", "-xf", archive, "-C", work], check=True)
        sdk = work / "tl_zigbee_sdk"
        if target == "c01z":
            subprocess.run(["git", "apply", "--whitespace=nowarn", str(ROOT / "c01z.patch")],
                           cwd=work, check=True)
            if slot:
                subprocess.run(["git", "apply", "--whitespace=nowarn", str(ROOT / "recovery/ab.patch")],
                               cwd=work, check=True)
                for name in ("slots.h", "trial.c", "trial.h", "rapid_boot.c", "rapid_boot.h"):
                    shutil.copy(ROOT / "recovery" / name, sdk / "apps/zigbee/sampleLight")
            if public_role:
                subprocess.run(["git", "apply", "--whitespace=nowarn", ROOT / "public/native.patch"], cwd=work, check=True)
                if public_role == "end-device":
                    subprocess.run(["git", "apply", "--whitespace=nowarn", ROOT / "public/powered_ed.patch"], cwd=work, check=True)
                if parent_policy:
                    subprocess.run(["git", "apply", "--whitespace=nowarn", ROOT / "public/parent_policy.patch"], cwd=work, check=True)
                app = sdk / "apps/zigbee/sampleLight"
                if link_recovery:
                    subprocess.run(["git", "apply", "--whitespace=nowarn", ROOT / "public/link_recovery.patch"], cwd=work, check=True)
                    for name in ("c01z_link.c", "c01z_link.h"):
                        shutil.copy(ROOT / "public" / name, app)
                for name in ("rapid_boot.c", "rapid_boot.h"):
                    shutil.copy(ROOT / "recovery" / name, app)
                for name in ("c01z_public.c", "c01z_public.h", "c01z_fade.c", "c01z_service.c", "c01z_service.h"):
                    shutil.copy(ROOT / "public" / name, app)
            for filename in ("board_c01z.h", "c01z_diag.h", "c01z_diag.c", "c01z_counter.h", "c01z_counter.c", "c01z_ota.h", "c01z_ota.c"):
                shutil.copy(ROOT / filename, sdk / "apps/zigbee/sampleLight")
        project = sdk / "build/zigbee_sampleLight/b85"
        config = ET.parse(project / ".cproject")

        def values(kind):
            return [node.get("value") for opt in config.iter("option")
                    if opt.get("superClass", "").endswith("." + kind)
                    for node in opt.findall("listOptionValue")]

        def sdk_path(flag):
            return flag.removeprefix("../../../../")

        def run_tool(tool, *args):
            subprocess.run([*runner, DEPS / "tc32/bin" / ("tc32-elf-" + tool), *args],
                           cwd=sdk, env=env, check=True)

        sources = set()
        for link in ET.parse(project / ".project").findall(".//link"):
            uri = link.findtext("locationURI")
            if uri.startswith("PARENT-3-PROJECT_LOC/"):
                path = sdk / uri.split("/", 1)[1]
                candidates = path.rglob("*") if path.is_dir() else [path]
                sources.update(p.relative_to(sdk) for p in candidates if p.suffix in (".c", ".S"))
        if target == "c01z":
            sources.remove(Path("apps/zigbee/sampleLight/app_ui.c"))
        includes = ["-I" + sdk_path(p) for p in values("compiler.option.incpath")]
        cflags = ["-O2", "-std=gnu99", "-ffunction-sections", "-fdata-sections", "-fpack-struct",
                  "-fshort-enums", "-finline-small-functions", "-fshort-wchar", "-fms-extensions"]
        cflags += ["-D" + d for d in values("compiler.option.def")]
        aflags = ["-DMCU_CORE_8258", "-DMCU_STARTUP_8258", "-DBOOT_LOADER_MODE"]

        libs = values("linker.option.libs")
        if public_role:
            cflags.append("-DC01Z_PUBLIC=1")
            aflags.append("-DC01Z_PUBLIC=1")
            if public_role == "end-device":
                cflags.remove("-DROUTER=1")
                cflags.extend(["-DEND_DEVICE=1", "-DZB_MAC_RX_ON_WHEN_IDLE=1"])
                libs[libs.index("zb_router")] = "zb_ed"
        if link_recovery:
            cflags.append("-DC01Z_LINK_RECOVERY=1")
        if direct_lqi:
            subprocess.run(["git", "apply", "--whitespace=nowarn", ROOT / "public/service.patch"], cwd=work, check=True)
            subprocess.run(["git", "apply", "--whitespace=nowarn", ROOT / "public/lighting.patch"], cwd=work, check=True)
            cflags.append("-DC01Z_DIRECT_LQI=1")
            aflags.append("-DC01Z_DIRECT_LQI=1")
        if parent_trace:
            cflags.append("-DC01Z_PARENT_TRACE=1")
            subprocess.run(["git", "apply", "--whitespace=nowarn", ROOT / "public/parent_trace.patch"], cwd=work, check=True)
        ldflags = []
        if parent_policy:
            cflags.append("-DC01Z_PARENT_POLICY=1")
            aflags.append("-DC01Z_PARENT_POLICY=1")
            ldflags.append("--wrap=tl_zbAdditionNeighborTableUpdate")
        if slot:
            slot_flag = "-DC01Z_SLOT=" + ("0x10000" if slot == "A" else "0x68000")
            cflags.append(slot_flag)
            aflags.append(slot_flag)

        def compile_source(path):
            obj = Path("objects") / path.with_suffix(".o")
            (sdk / obj.parent).mkdir(parents=True, exist_ok=True)
            flags = cflags if path.suffix == ".c" else aflags
            run_tool("gcc", *flags, *includes, "-c", path, "-o", obj)
            return str(obj)

        with ThreadPoolExecutor(max_workers=min(8, os.cpu_count() or 1)) as pool:
            objects = list(pool.map(compile_source, sorted(sources)))
        elf = target + ".elf"
        binary = target + ".bin"
        mapfile = target + ".map"
        run_tool("ld", *ldflags, "--gc-sections", "-T", "platform/boot/8258/boot_8258.link",
                 "-Map", mapfile, "-o", elf, *objects,
                 *["-L" + sdk_path(p) for p in values("linker.option.libpath")],
                 "--start-group", *["-l" + library for library in libs], "--end-group")
        run_tool("objcopy", "-O", "binary", elf, binary)
        checker = sdk / "tools/tl_check_fw2.out"
        checker.chmod(0o755)
        subprocess.run([*runner, checker, binary], cwd=sdk, env=env, check=True)
        image = (sdk / binary).read_bytes()
        if image[8:12] != b"KNLT" or struct.unpack_from("<I", image, 24)[0] != len(image):
            raise ValueError("Invalid Telink image header or length")
        if image[6:8] != b"\x5d\x02" or struct.unpack_from("<I", image, len(image) - 4)[0] != (
                zlib.crc32(image[:-4]) ^ 0xffffffff):
            raise ValueError("Telink CRC check failed")
        listing = subprocess.check_output(
            [*runner, DEPS / "tc32/bin/tc32-elf-nm", "-n", elf], cwd=sdk, env=env, text=True)
        symbols = {}
        for line in listing.splitlines():
            parts = line.split()
            if len(parts) == 3:
                symbols[parts[2]] = int(parts[0], 16)
        offset = 0x8000 if target == "c01z" else 0x10000
        limit = 0x5c000 if target == "c01z" else 0x7a000
        if slot:
            offset = 0x10000 if slot == "A" else 0x68000
            limit = offset + 0x57000
            if struct.unpack_from("<I", image, 28)[0] != offset or symbols["_rstored_"] > 0x3000:
                raise ValueError("Invalid recovery bank header or RAM overlap")
        if symbols["__FW_OFFSET"] != offset or offset + len(image) > limit:
            raise ValueError("Linked image exceeds the target application area")
        if symbols["__start"] != 0 or not 0x840000 <= symbols["_end_custom_bss_"] < 0x850000:
            raise ValueError("Invalid TC32 entry point or SRAM layout")
        if target == "c01z":
            descriptor = symbols["sampleLight_simpleDesc"] - offset
            profile, device, endpoint, version, inputs, outputs, cluster_ptr = struct.unpack_from(
                "<HHBBBBI", image, descriptor)
            clusters = struct.unpack_from(f"<{inputs}H", image, cluster_ptr - offset)
            expected_clients = (0x000a, 0x0019) if direct_lqi else (0x0019,)
            if (profile, device, endpoint, version, outputs) != (0x104, 0x101, 1, 1, len(expected_clients)):
                raise ValueError("Unexpected C01Z Zigbee descriptor")
            if clusters != (0xfc10, 0, 3, 4, 5, 6, 8):
                raise ValueError(f"Unexpected C01Z server clusters: {clusters}")
            out_ptr = struct.unpack_from("<I", image, descriptor + 12)[0]
            if struct.unpack_from(f"<{outputs}H", image, out_ptr - offset) != expected_clients:
                raise ValueError("Unexpected Zigbee client clusters on endpoint 1")
            check_c01z_diagnostics(image, symbols, offset, bool(public_role), parent_policy, parent_trace, direct_lqi)
        if parent_policy or link_recovery:
            assembly = subprocess.check_output(
                [*runner, DEPS / "tc32/bin/tc32-elf-objdump", "-d", elf], cwd=sdk, env=env, text=True)
        if direct_lqi:
            check_service_hooks(assembly)
        trace_version = 116 if direct_lqi else 113
        if parent_policy:
            check_parent_policy_image(image, symbols, assembly, trace_version if parent_trace else (112 if link_recovery else 110))
        if link_recovery:
            check_link_recovery_image(image, assembly, public_role, trace_version if parent_trace else (112 if parent_policy else 111))
        for artifact in (elf, binary, mapfile):
            shutil.copyfile(sdk / artifact, output / artifact)
        print(f"{target}: {len(image)} bytes, SHA-256 {hashlib.sha256(image).hexdigest()}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["sampleLight", "c01z", "fetch-deps"])
    parser.add_argument("--out", default=ROOT / "out", type=Path)
    parser.add_argument("--slot", choices=["A", "B"], help="build for the resident recovery selector")
    parser.add_argument("--public-role", choices=["router", "end-device"], help="build the single-bank public image")
    parser.add_argument("--parent-policy", action="store_true", help="include the optional coordinator-only setting in a powered end-device build")
    parser.add_argument("--link-recovery", action="store_true", help="build with active two-way connectivity recovery")
    parser.add_argument("--parent-trace", action="store_true", help="record direct-parent trial evidence in RAM (QA image)")
    parser.add_argument("--direct-lqi", action="store_true", help="trial weak coordinator candidates with real two-way verification")
    args = parser.parse_args()
    if args.direct_lqi and not args.parent_trace:
        parser.error("--direct-lqi requires --parent-trace")
    if args.parent_trace and not (args.parent_policy and args.link_recovery):
        parser.error("--parent-trace requires --parent-policy and --link-recovery")
    if args.link_recovery and not args.public_role:
        parser.error("--link-recovery requires a public role")
    if args.parent_policy and args.public_role != "end-device":
        parser.error("--parent-policy requires --public-role end-device")
    if args.target == "fetch-deps":
        fetch_deps()
        parser.exit()
    if args.public_role and (args.slot or args.target != "c01z" or args.out == ROOT / "out"):
        parser.error("select c01z, a separate output directory and no recovery slot")
    if args.slot and (args.target != "c01z" or args.out == ROOT / "out"):
        parser.error("select c01z and a separate --out directory for a slot image")
    build(args.target, args.out.resolve(), args.slot, args.public_role, args.parent_policy, args.link_recovery, args.parent_trace, args.direct_lqi)
