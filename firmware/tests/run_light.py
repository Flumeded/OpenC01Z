"""Exercise the production fade and rejoin handlers on the host."""
import argparse
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]

checkout = root / "telink_zigbee_sdk"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--public-role", choices=("router", "end-device"), default="router")
parser.add_argument("--parent-policy", action="store_true")
parser.add_argument("--link-recovery", action="store_true")
parser.add_argument("--parent-trace", action="store_true")
parser.add_argument("--direct-lqi", action="store_true")
parser.add_argument("--ota-image", type=Path, help="exercise the compiled OTA receiver with this application in simulated flash")
args = parser.parse_args()
if args.ota_image and not args.direct_lqi:
    parser.error("--ota-image requires the current end-device release configuration")
if args.direct_lqi and not args.parent_trace:
    parser.error("--direct-lqi requires --parent-trace")
if args.parent_trace and not (args.link_recovery and args.parent_policy):
    parser.error("--parent-trace requires --link-recovery and --parent-policy")
if args.parent_policy and args.public_role != "end-device":
    parser.error("--parent-policy requires --public-role end-device")
with tempfile.TemporaryDirectory() as name:
    tmp = Path(name)
    archive = tmp / "sdk.tar"
    subprocess.run(["git", "-C", checkout, "archive", "-o", archive,
                    "HEAD", "tl_zigbee_sdk"], check=True)
    subprocess.run(["tar", "-xf", archive], cwd=tmp, check=True)
    subprocess.run(["git", "apply", "--whitespace=nowarn", root / "c01z.patch"], cwd=tmp, check=True)
    subprocess.run(["git", "apply", "--whitespace=nowarn", root / "public/native.patch"], cwd=tmp, check=True)
    if args.public_role == "end-device":
        subprocess.run(["git", "apply", "--whitespace=nowarn", root / "public/powered_ed.patch"], cwd=tmp, check=True)
    if args.parent_policy:
        subprocess.run(["git", "apply", "--whitespace=nowarn", root / "public/parent_policy.patch"], cwd=tmp, check=True)
    sdk = tmp / "tl_zigbee_sdk"
    app = sdk / "apps/zigbee/sampleLight"
    for source in ("c01z_ota.h", "c01z_ota.c", "c01z_counter.h", "c01z_counter.c", "board_c01z.h"):
        shutil.copyfile(root / source, app / source)
    for path in ("public/c01z_public.c", "public/c01z_public.h", "public/c01z_fade.c", "public/c01z_service.h", "public/c01z_service.c", "recovery/rapid_boot.h", "c01z_diag.h"):
        shutil.copy(root / path, app)
    if args.link_recovery:
        subprocess.run(["git", "apply", "--whitespace=nowarn", root / "public/link_recovery.patch"], cwd=tmp, check=True)
        for local in ("c01z_link.c", "c01z_link.h"):
            shutil.copy(root / "public" / local, app)
    if args.parent_trace:
        subprocess.run(["git", "apply", "--whitespace=nowarn", root / "public/parent_trace.patch"], cwd=tmp, check=True)
    project = ET.parse(sdk / "build/zigbee_sampleLight/b85/.cproject")
    flags = []
    for opt in project.iter("option"):
        key = opt.get("superClass", "")
        for value in opt.findall("listOptionValue"):
            val = value.get("value")
            if key.endswith("compiler.option.incpath"):
                flags.append("-I" + val.removeprefix("../../../../"))
            elif key.endswith("compiler.option.def"):
                flags.append("-D" + val)
    flags.append("-DC01Z_PUBLIC=1")
    if args.public_role == "end-device":
        flags.remove("-DROUTER=1")
        flags.extend(["-DEND_DEVICE=1", "-DZB_MAC_RX_ON_WHEN_IDLE=1"])
    if args.parent_policy:
        flags.append("-DC01Z_PARENT_POLICY=1")
    if args.link_recovery:
        flags.append("-DC01Z_LINK_RECOVERY=1")
    if args.direct_lqi:
        subprocess.run(["git", "apply", "--whitespace=nowarn", root / "public/service.patch"], cwd=tmp, check=True)
        subprocess.run(["git", "apply", "--whitespace=nowarn", root / "public/lighting.patch"], cwd=tmp, check=True)
        flags.append("-DC01Z_DIRECT_LQI=1")
    if args.parent_trace:
        flags.append("-DC01Z_PARENT_TRACE=1")
    compiler = ["cc", "-O1", "-fpack-struct", "-fshort-enums", "-std=gnu99", "-fms-extensions", "-fno-builtin",
                    "-Wno-pointer-to-int-cast", "-Wno-int-to-pointer-cast",
                    "-ffunction-sections", "-fdata-sections",
                    "-Wl,-dead_strip" if sys.platform == "darwin" else "-Wl,--gc-sections",
                    *flags]
    if args.direct_lqi:
        # Compile the SDK level accumulator used by Move and Step alongside the captured PWM.
        controls = (app / "sampleLightCtrl.c").read_text()
        begin = controls.index("void light_applyUpdate(")
        end = controls.index("\n}", begin) + 2
        (app / "host_level_update.inc").write_text(controls[begin:end])
    fade_test = tmp / "fade-test"
    subprocess.run([*compiler, root / "tests/fade_test.c", "-o", fade_test], cwd=sdk, check=True)
    subprocess.run([fade_test], check=True)
    network_test = tmp / "rejoin-test"
    subprocess.run([*compiler, root / "tests/rejoin_test.c", "-o", network_test], cwd=sdk, check=True)
    subprocess.run([network_test], check=True)
    print("Verified parent loss, busy stack, capped retry delay, and rejoin cancellation")
    if args.parent_policy:
        print("Verified parent filtering, persistent setting, migration, cancellation and normal parent selection")
    if args.parent_policy and args.link_recovery:
        print("Verified direct-link trial, expiry across wrap, cancellation, restart, legacy migration, stale router reply and flash failure")
    if args.link_recovery:
        print("Verified silent outage, loss while joined, response matching, bounded recovery and OTA deferral")
    if args.direct_lqi:
        scene_test = tmp / "scene-copy-test"
        subprocess.run([*compiler, root / "tests/scene_copy_test.c", "stack/zigbee/zcl/general/zcl_scene.c",
                        "-o", scene_test], cwd=sdk, check=True)
        subprocess.run([scene_test], check=True)
        service_test = tmp / "service-test"
        subprocess.run([*compiler, root / "tests/service_test.c", "-o", service_test], cwd=sdk, check=True)
        subprocess.run([service_test], check=True)

    if args.ota_image:
        sys.path.insert(0, str(root))
        from package_ota import package
        packet = package(args.ota_image.read_bytes(), 0x0201020304050607, 1, from_factory=True)
        receiver = tmp / "ota-transfer-test"
        subprocess.run([*compiler, "-Istack/zigbee/ota", root / "tests/ota_transfer_test.c",
                        "stack/zigbee/ota/otaEpCfg.c", "-o", receiver], cwd=sdk, check=True)
        subprocess.run([receiver], input=packet, check=True)
        print("Verified OTA blocks, interrupted transfer, clean retry, image CRC, destination, boot record and copied bytes.")
