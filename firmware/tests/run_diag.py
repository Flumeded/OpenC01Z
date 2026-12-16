"""Exercise the production diagnostic module with simulated PWM registers."""
import sys
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

here = Path(__file__).resolve().parent
sdk = here.parent / "telink_zigbee_sdk/tl_zigbee_sdk"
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
with tempfile.TemporaryDirectory() as work:
    exe = Path(work) / "test"
    for profile in ([], ["-DC01Z_PUBLIC=1", "-I" + str(here.parent / "public")]):
        subprocess.run(["cc", *profile, "-std=gnu99", "-fms-extensions", "-fno-builtin",
                    "-Wno-pointer-to-int-cast", "-Wno-int-to-pointer-cast",
                    "-ffunction-sections", "-fdata-sections",
                    "-Wl,-dead_strip" if sys.platform == "darwin" else "-Wl,--gc-sections",
                    *flags, str(here / "diag_test.c"), "stack/zigbee/zcl/zcl.c", "-o", exe], cwd=sdk, check=True)
        subprocess.run([exe], check=True)
    print("OK: read-only attributes, command events, PWM, report and APS status, history rollover, GPIO masks, debounce and edge counts")
