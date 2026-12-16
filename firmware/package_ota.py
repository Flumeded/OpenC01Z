"""Build and validate a single-device OpenC01Z Zigbee OTA file."""
import argparse
import hashlib
import os
from pathlib import Path
import struct
import tempfile
import zlib


HEADER = struct.Struct("<IHHHHHIH32sI")
DESTINATION_AND_HW = struct.Struct("<QHH")
ELEMENT = struct.Struct("<HI")
MANUFACTURER = 0x1141
IMAGE_TYPE = 0xD3A3
FACTORY_SHA256 = "44dfe9789cd6baf2392a986b445091cb93988d2e4079ed9b97ac2e004691c7b6"


def package(app, ieee, hardware, from_factory=False):
    if not 0 < ieee < (1 << 64) - 1 or not 0 <= hardware <= 0xffff:
        raise ValueError("Invalid destination or hardware revision")
    if len(app) < 36 or app[6:12] != b"\x5d\x02KNLT":
        raise ValueError("Invalid Telink application")
    ram_units, boot_mode = struct.unpack_from("<HH", app, 12)
    if boot_mode != 0x88 or not 0 < ram_units <= 0x500:
        raise ValueError("Startup image does not fit the C01Z loader's 20 KiB RAM copy")
    if struct.unpack_from("<I", app, 24)[0] != len(app):
        raise ValueError("Telink length mismatch")
    if struct.unpack_from("<I", app, len(app)-4)[0] != zlib.crc32(app[:-4]) ^ 0xffffffff:
        raise ValueError("Telink CRC mismatch")
    image_type = IMAGE_TYPE
    if hashlib.sha256(app).hexdigest() == FACTORY_SHA256:
        version = 101
        label = b"C01Z factory application"
    else:
        version = struct.unpack_from("<I", app, 2)[0]
        manufacturer, image_type = struct.unpack_from("<HH", app, 18)
        bank = {0xca01: 0x10000, 0xca02: 0x68000}.get(image_type)
        if bank is not None and (from_factory or ram_units > 0x300 or
                                 struct.unpack_from("<I", app, 28)[0] != bank):
            raise ValueError("Recovery image requires the matching bank and resident selector")
        if manufacturer != MANUFACTURER or (bank is None and image_type != IMAGE_TYPE) or not 101 < version < 0xffffffff:
            raise ValueError("Application does not declare compatible C01Z OTA identifiers and version")
        label = b"C01Z application"
    rounded = (len(app) + 4095) & ~4095
    if rounded > (0x57000 if image_type in (0xca01, 0xca02) else 0x54000):
        raise ValueError("Application exceeds the C01Z execution area")
    # The first migration uses the OEM slot; subsequent packages use the client's slot.
    if from_factory and (version <= 101 or 0x70000 + rounded > 0xc0000):
        raise ValueError("Image version or size is unsuitable for first install from factory 101")
    header_length = HEADER.size + DESTINATION_AND_HW.size
    total = header_length + ELEMENT.size + len(app)
    header = HEADER.pack(0x0beef11e, 0x100, header_length, 0x06, MANUFACTURER,
                         image_type, version, 2, label, total)
    return header + DESTINATION_AND_HW.pack(ieee, hardware, hardware) + ELEMENT.pack(0, len(app)) + app


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bin", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ieee", required=True, type=lambda s: int(s, 16))
    parser.add_argument("--hardware", required=True, type=int)
    parser.add_argument("--from-factory", action="store_true", help="check the factory client staging area")
    args = parser.parse_args()
    result = package(args.bin.read_bytes(), args.ieee, args.hardware, args.from_factory)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as temp:
        staged = Path(temp) / "package"
        staged.write_bytes(result)
        staged.chmod(0o600)
        os.replace(staged, args.output)
    print(f"{args.output.name}: {len(result)} bytes, SHA-256 {hashlib.sha256(result).hexdigest()}")
