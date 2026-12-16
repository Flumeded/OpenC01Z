"""Assemble the public C01Z test kit from verified single-bank builds."""
import hashlib
import re
from pathlib import Path
import struct
import sys
import tempfile
import zipfile

here = Path(__file__).resolve().parent
root = here.parent
sys.path.insert(0, str(root))
from package_ota import package


def bundle(output, version="0.5.1", file_version=109, roles=("router", "end-device")):
    files = {name: (here / name).read_bytes() for name in ("c01z.mjs", "prepare.py")}
    files.update({name: (root / name).read_bytes() for name in ("package_ota.py", "decode_log.py")})
    project = root.parent
    files["README.md"] = (project / "INSTALL.md").read_bytes()
    for name in ("LICENSE", "docs/THIRD_PARTY.md", "HARDWARE.md", "docs/USAGE.md",
                 "docs/assets/ch340g-ztu-wiring.png",
                 "service/backup_c01z.py", "service/c01z_swire.py", "service/flash_io.py",
                 "service/restore_stock.py", "service/TLSR825xComFlasher.py"):
        files[name] = (project / name).read_bytes()
    for role in roles:
        data = (output / role / "c01z.bin").read_bytes()
        package(data, 1, 1, from_factory=True)
        if struct.unpack_from("<I", data, 2)[0] != file_version:
            raise ValueError(f"Unexpected OTA version in {role}")
        # The node descriptor is initialized in SRAM from the .data image.
        layout = (output / role / "c01z.map").read_text()
        def address(pattern):
            match = re.search(pattern, layout)
            if not match:
                raise ValueError(f"Missing map entry for {pattern}")
            return int(match[1], 16)
        init = address(r"(0x[0-9a-f]+)\s+PROVIDE \(_dstored_bin_,")
        ram = address(r"(0x[0-9a-f]+)\s+PROVIDE \(_start_data_,")
        descriptor = init + address(r"\.data\.ndt\s+(0x[0-9a-f]+)") - ram
        logical_type = 1 if role == "router" else 2
        if (data[descriptor] & 7) != logical_type or (data[descriptor + 2] & 0x0c) != 0x0c:
            raise ValueError(f"Wrong network role, power source or idle receiver in {role}")
        files[f"c01z-{role}.bin"] = data
    if "router" in roles and "end-device" in roles and files["c01z-router.bin"] == files["c01z-end-device.bin"]:
        raise ValueError("The two role images are identical")
    files["SHA256SUMS"] = "".join(f"{hashlib.sha256(data).hexdigest()}  {name}\n"
                                  for name, data in sorted(files.items())).encode()
    suffix = "test" if file_version == 109 else "kit"
    dest = output / f"c01z-{version}-{suffix}.zip"
    with tempfile.TemporaryDirectory(dir=output) as tmp:
        staged = Path(tmp) / "kit.zip"
        with zipfile.ZipFile(staged, "w") as archive:
            for name, data in sorted(files.items()):
                archive.writestr(zipfile.ZipInfo(name), data, compress_type=zipfile.ZIP_DEFLATED)
        staged.replace(dest)
    return dest


if __name__ == "__main__":
    print(bundle(root / "out/release-0.6.1", "0.6.1", 116, ("end-device",)))
