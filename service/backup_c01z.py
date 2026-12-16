"""Read two C01Z images in one port session after checking the physical wiring."""
import argparse
from contextlib import redirect_stdout
from datetime import datetime, timezone
import hashlib
import os
from pathlib import Path
from tempfile import mkdtemp

import serial
from serial.tools.list_ports import comports
import TLSR825xComFlasher as swire


def read_register(port, address, length):
    data = swire.sws_read_data(port, address, length)
    if data is None or len(data) != length:
        raise RuntimeError(f"Short register read at {address:#x}")
    return bytes(data)


def write_register(port, address, data):
    if not swire.rd_sws_wr_addr_usbcom(port, address, data):
        raise RuntimeError(f"Missing UART echo for register {address:#x}")


def flash_id(port):
    # pvvx/TLSRPGM, USB2SWire/src/main.c, CMD_FLASH_GET_JEDEC_ID.
    write_register(port, 0x0D, b'\x00')
    try:
        write_register(port, 0x0C, b'\x9f')
        write_register(port, 0x0C, b'\x00\x0a')
        write_register(port, 0xB3, b'\x80')
        return read_register(port, 0x0C, 3)
    finally:
        try:
            write_register(port, 0x0D, b'\x01')
        finally:
            write_register(port, 0xB3, b'\x00')


def require_halt(port):
    if read_register(port, 0x602, 1) != b'\x05':
        raise RuntimeError("CPU halt not confirmed")


def capture(port, root, activation_ms):
    swire.activate(port, activation_ms)
    if not swire.set_sws_auto_speed(port):
        raise RuntimeError("SWire clock negotiation failed")
    require_halt(port)
    chip = read_register(port, 0x7D, 3)
    chip_id = int.from_bytes(chip[1:], "little")
    print(f"Chip ID {chip_id:#06x}, revision {chip[0]:#04x}", flush=True)
    if chip_id != 0x5562 or chip != read_register(port, 0x7D, 3):
        raise RuntimeError("Unconfirmed 825x family register map")
    jedec = flash_id(port)
    print(f"JEDEC {jedec.hex()}", flush=True)
    if jedec != flash_id(port) or jedec[0] in (0, 0xff) or jedec[1] in (0, 0xff):
        raise RuntimeError("Invalid or unstable flash identification")
    if jedec[2] != 20:
        raise RuntimeError("Flash capacity differs from ZTU specification; review ID")
    size = 1 << jedec[2]
    paths = []
    for index in (1, 2):
        require_halt(port)
        path = root / f"read-{index}.partial"
        with path.open("xb") as output:
            if not swire.FlashReadBlock(port, output, 0, size):
                raise RuntimeError(f"Flash read {index} failed")
        if path.stat().st_size != size:
            raise RuntimeError(f"Incomplete flash read {index}")
        require_halt(port)
        paths.append(path)
    verify(paths, size)


def verify(paths, size):
    first, second = (path.read_bytes() for path in paths)
    for index, data in enumerate((first, second), 1):
        print(f"Read {index}: {len(data)} bytes, SHA-256 {hashlib.sha256(data).hexdigest()}")
    if len(first) != size or first != second:
        raise RuntimeError("Wrong length or different contents")
    sectors = {first[pos:pos + 4096] for pos in range(0, size, 4096)}
    if len(set(first[:4096])) < 16 or len(sectors) < 8 or first[:size//2] == first[size//2:]:
        raise RuntimeError("Implausible boot area or repeating flash image; manual review needed")
    for path in paths:
        path.rename(path.with_suffix(".bin"))
    print("Two complete, identical reads; plausibility checks passed.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port")
    parser.add_argument("--activation-ms", type=int, required=True)
    args = parser.parse_args()
    if args.activation_ms <= 0:
        parser.error("Choose a positive halt acquisition interval")
    if not any(p.device == args.port and (p.vid, p.pid) == (0x1a86, 0x7523) for p in comports()):
        parser.error("Selected CH340 port is absent")
    os.umask(0o077)
    base = Path(__file__).resolve().parents[1] / "backups"
    base.mkdir(mode=0o700, exist_ok=True)
    root = Path(mkdtemp(prefix="c01z-", dir=base))
    print(f"Private capture directory: {root}", flush=True)
    with (root / "read.log").open("x", buffering=1) as log, redirect_stdout(log):
        print(datetime.now(timezone.utc), args.port, args.activation_ms, flush=True)
        port = serial.Serial(port=None, baudrate=swire.COMPORT_DEF_BAUD_RATE,
                             timeout=0.1, write_timeout=3, exclusive=True)
        port.port = args.port
        port.rts = port.dtr = False
        try:
            with port:
                capture(port, root, args.activation_ms)
        except BaseException as error:
            print(f"Capture interrupted: {error!r}", flush=True)
            raise


if __name__ == "__main__":
    main()
