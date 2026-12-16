"""Recover factory protocol dispatch tables and match primitive IDs to the pinned SDK."""
import csv
from io import BytesIO
from pathlib import Path
import re
import struct
import sys

from elftools.elf.elffile import ELFFile

from verify_assembly import assemble

ROOT = Path(__file__).resolve().parents[2]
STACK = ROOT / "firmware/telink_zigbee_sdk/tl_zigbee_sdk/stack"
ARCHIVE = STACK / "zigbee/lib/tc32_gcc/libzb_router.a"


def sdk_objects(names):
    raw = ARCHIVE.read_bytes()
    assert raw.startswith(b"!<arch>\n")
    offset = 8
    objects = {}
    while offset < len(raw):
        header = raw[offset:offset + 60]
        assert header[58:60] == b"`\n"
        size = int(header[48:58])
        name = header[:16].decode("ascii").strip().rstrip("/")
        offset += 60
        if name in names:
            objects[name] = raw[offset:offset + size]
        offset += size + size % 2
    return objects


def sdk_symbols():
    tables = {
        "mac.o": (("g_zbMacEventFromNwkTbl", 2),),
        "nwk_common.o": (("g_zbNwkEventFromMacTbl", 1), ("g_zbNwkEventFromHighTbl", 3)),
    }
    objects = sdk_objects(tables)
    symbols = {}
    for obj, sections in tables.items():
        elf = ELFFile(BytesIO(objects[obj]))
        symtab = elf.get_section_by_name(".symtab")
        for section_name, queue in sections:
            section = ".rodata." + section_name
            data = elf.get_section_by_name(section).data()
            for reloc in elf.get_section_by_name(".rel" + section).iter_relocations():
                # The comparison SDK stores the pointer at +4 in eight-byte rows.
                offset = reloc["r_offset"]
                assert offset % 8 == 4 and reloc["r_info_type"] == 2
                key = (queue, data[offset - 4])
                assert key not in symbols
                symbols[key] = symtab.get_symbol(reloc["r_info_sym"]).name
    return symbols


def constants(header, prefix):
    text = header.read_text()
    return {int(value, 16): name for name, value in re.findall(
        rf"^#define\s+({prefix}_\w+)\s+(0x[\da-fA-F]+)\s+//!<", text, re.MULTILINE)}


def catalog():
    image = assemble("application")
    mac = constants(STACK / "ieee802154/mac/includes/mac.h", "MAC_(?:MCPS|MLME)")
    nwk = constants(STACK / "zigbee/nwk/includes/nwk.h", "NWK_NL[DM]E")
    symbols = sdk_symbols()
    writer = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n")
    writer.writerow(("queue", "primitive", "sdk_primitive", "entry_address", "factory_handler",
                     "sdk_table_handler", "trampoline"))
    # Literal locations and loop bounds were recovered from the two factory pumps.
    for queue, literal, count, dispatch in ((2, 0x45580, 8, 0x45584), (3, 0x4f6e4, 14, 0x4f6f0),
                                            (1, 0x4f6e8, 13, 0x4f6f0), (4, 0x4f6ec, 2, 0x4f6f0)):
        table, = struct.unpack_from("<I", image, literal - 0x8000)
        for index in range(count):
            entry = table + index * 5
            primitive, pointer = struct.unpack_from("<BI", image, entry - 0x8000)
            assert pointer == 0 or pointer & 1
            label = (mac if queue in (1, 2) else nwk)[primitive]
            writer.writerow((queue, f"{primitive:02x}", label, f"{entry:08x}",
                             f"{pointer - 1:08x}" if pointer else "", symbols.get((queue, primitive), ""),
                             f"{dispatch:08x}"))


if __name__ == "__main__":
    catalog()
