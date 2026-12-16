"""Personalize an OpenC01Z application image for Zigbee2MQTT."""
import argparse
import hashlib
import os
from pathlib import Path
import struct
import tempfile
from package_ota import package


def prepare(directory, role, ieee):
    if role is None:
        role = "router" if (directory / "c01z-router.bin").exists() else "end-device"
    name = f"c01z-{role}.bin"
    hashes = {}
    for line in (directory / "SHA256SUMS").read_text().splitlines():
        digest, filename = line.split("  ", 1)
        hashes[filename] = digest
    image = (directory / name).read_bytes()
    if hashlib.sha256(image).hexdigest() != hashes[name]:
        raise ValueError("Image differs from the release manifest")
    digits = ieee.lower().removeprefix("0x").replace(":", "")
    if len(digits) != 16 or any(c not in "0123456789abcdef" for c in digits):
        raise ValueError("IEEE must contain 16 hex digits")
    value = int(digits, 16)
    ota = package(image, value, 1, from_factory=True)
    file_version, = struct.unpack_from("<I", image, 2)
    version = {109: "0.5.1", 114: "0.5.5", 115: "0.6.0", 116: "0.6.1"}[file_version]
    dest = directory / f"c01z-{version}-{role}-{value:016x}.zigbee"
    with tempfile.TemporaryDirectory(dir=directory) as temp:
        staged = Path(temp) / "image"
        staged.write_bytes(ota)
        staged.chmod(0o600)
        os.replace(staged, dest)
    return dest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ieee", required=True, help="destination device IEEE from Zigbee2MQTT")
    parser.add_argument("--role", choices=("router", "end-device"), help="defaults to the role shipped in the kit")
    args = parser.parse_args()
    try:
        print(prepare(Path(__file__).resolve().parent, args.role, args.ieee))
    except (OSError, ValueError, KeyError) as exc:
        parser.exit(1, f"{exc}\n")
