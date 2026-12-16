"""Restore only the factory 101 application from this controller's verified backup."""
import argparse
from hashlib import sha256
from pathlib import Path
import struct
import sys

BASE = 0x8000
END = 0x5c000
SECTOR = 4096
SIZE = 1 << 20
UNIT = 0xff000
RECORD = 0xf7000
APP_SHA = "44dfe9789cd6baf2392a986b445091cb93988d2e4079ed9b97ac2e004691c7b6"
BOOT_SHA = "b4fdbacbff1849187f48160d0c5c6b1c3931f678718eed4fc54548fc5926803c"


def source(directory):
    data = (directory / "read-1.bin").read_bytes()
    if len(data) != SIZE or data != (directory / "read-2.bin").read_bytes():
        raise ValueError("Two identical 1 MiB captures of this unit are required")
    if sha256(data[:27148]).hexdigest() != BOOT_SHA or sha256(data[BASE:BASE+341476]).hexdigest() != APP_SHA:
        raise ValueError("Backup does not contain the reference stock loader and application")
    if data[RECORD:RECORD+12] != b'\xff' * 12 or len(set(data[UNIT:UNIT+8])) < 2:
        raise ValueError("Backup has an active boot record or invalid unit identity")
    return data


def restore(port, reference, backup_dir, write):
    import backup_c01z
    import flash_io as io
    from c01z_swire import read_page
    if read_page(port, UNIT)[:8] != reference[UNIT:UNIT+8]:
        raise ValueError("Connected unit differs from the backup")
    record = bytes(io.read_sector(port, RECORD))
    reset_record = False
    if record[:12] != bytes([255]) * 12:
        checksum, stage, state = struct.unpack_from("<III", record)
        if stage not in (0x60000, 0x70000) or state > 4 or checksum != stage + state:
            raise ValueError("Unrecognized boot record. Preserve a live capture for review.")
        if state in (1, 2, 3):
            if record[12:] != bytes([255]) * (SECTOR - 12) or reference[RECORD:RECORD+SECTOR] != bytes([255])*SECTOR:
                raise ValueError("Unexpected data in the boot-control sector")
            reset_record = True
    for address in range(0, BASE, SECTOR):
        if io.read_sector(port, address) != reference[address:address+SECTOR]:
            raise ValueError("Loader area differs. Application-only recovery cannot repair it.")
    pending = []
    # Commit the first page containing the boot marker last.
    for address in [*range(BASE+SECTOR, END, SECTOR), BASE]:
        before = io.read_sector(port, address)
        wanted = reference[address:address+SECTOR]
        if wanted != before:
            pending.append((address, wanted, before))
    print(f"Matched board and loader. {len(pending)} application sectors differ.", flush=True)
    if reset_record:
        print("A pending native OTA record will be cleared after the application verifies.")
    if io.exchange(port, b'\x9f', 3) != bytes.fromhex('c86014') or io.exchange(port, bytes.fromhex('5a00000000'),4) != bytes([255])*4:
        raise ValueError("Flash variant differs from the tested board")
    # Preserve the known status across loss of USB during a write.
    statefile = backup_dir / "restore-status.txt"
    current = io.status(port, False)
    saved = int(statefile.read_text()) if statefile.exists() else current
    if saved not in (0x18, 0x1c) or current not in (0, saved):
        raise ValueError("Unexpected saved or current flash protection")
    if not write:
        return
    if not statefile.exists():
        with statefile.open("x") as f:
            f.write(str(saved))
    try:
        if pending or reset_record:
            io.set_status(port, False, saved & ~0x1c)
        for i, (address, wanted, before) in enumerate(pending, 1):
            io.program_sector(port, address, wanted, before)
            print(f"Verified {i}/{len(pending)} at {address:#07x}", flush=True)
        for address in range(BASE, END, SECTOR):
            if io.read_sector(port, address) != reference[address:address+SECTOR]:
                raise RuntimeError(f"Final readback failed at {address:#x}")
        if reset_record:
            if io.read_sector(port, RECORD) != record:
                raise RuntimeError("Boot record changed during recovery")
            backup_c01z.require_halt(port)
            io.write_cmd(port, bytes([0x20]) + RECORD.to_bytes(3, "big"), 5)
            if io.read_sector(port, RECORD) != bytes([255]) * SECTOR:
                raise RuntimeError("Boot record erase did not verify")
    finally:
        io.set_status(port, False, saved)
    backup_c01z.require_halt(port)
    print("Stock application verified. CPU halted. Disconnect programming power before normal power.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("backup", type=Path, help="directory containing both private factory captures")
    parser.add_argument("--port", help="CH340 serial port; omit for offline backup verification")
    parser.add_argument("--apply", action="store_true", help="write changed application sectors after the live checks")
    args = parser.parse_args()
    if args.apply and not args.port:
        parser.error("--apply requires --port")
    try:
        reference = source(args.backup)
        print("Factory captures verified.")
        if args.port:
            from c01z_swire import connected
            with connected(args.port, True) as port:
                restore(port, reference, args.backup, args.apply)
    except (OSError, ValueError, RuntimeError) as error:
        sys.exit(str(error))
