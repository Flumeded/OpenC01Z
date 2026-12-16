"""Checked flash transactions used by the C01Z wired bench."""
import time
import backup_c01z as backup
from c01z_swire import read_page, PAGE, SECTOR

def exchange(port, cmd, count=0):
    """One flash SPI transaction using the SWire FIFO and checked register writes."""
    wr = backup.write_register
    wr(port, 0xb3, b'\x80')
    try:
        wr(port, 0x0d, b'\x00')
        # Bound the number of USB echo bytes pending, including for page programs.
        for pos in range(0, len(cmd), 16):
            wr(port, 0x0c, cmd[pos:pos + 16])
        if count:
            # As in FlashReadBlock: issue a dummy clock and enable SPI autoread.
            wr(port, 0x0c, b'\x00')
            wr(port, 0x0d, b'\x0a')
            return backup.read_register(port, 0x0c, count)
    finally:
        try:
            wr(port, 0x0d, b'\x01')
        finally:
            wr(port, 0xb3, b'\x00')


def write_cmd(port, cmd, max_sec):
    exchange(port, b'\x06')
    if exchange(port, b'\x05', 1)[0] & 3 != 2:
        raise RuntimeError("Flash write-enable failed")
    exchange(port, cmd)
    deadline = time.monotonic() + max_sec
    while time.monotonic() < deadline:
        if not exchange(port, b'\x05', 1)[0] & 1:
            return
    raise RuntimeError("Flash remained busy")


def status(port, wide):
    lo = exchange(port, b'\x05', 1)[0]
    hi = exchange(port, b'\x35', 1)[0] if wide else 0
    if lo & 1:
        raise RuntimeError("Flash unexpectedly busy")
    return (hi << 8) | (lo & 0xfc)


def set_status(port, wide, bits):
    if status(port, wide) == bits:
        return
    write_cmd(port, b'\x01' + bits.to_bytes(2 if wide else 1, 'little'), 3)
    if status(port, wide) != bits:
        raise RuntimeError("Flash status readback mismatch")


def read_sector(port, addr):
    return b''.join(read_page(port, addr + i) for i in range(0, SECTOR, PAGE))


def program_sector(port, addr, data, old):
    if len(data) != SECTOR or addr % SECTOR or not (0x8000 <= addr < 0x5c000):
        raise ValueError("Invalid C01Z sector")
    backup.require_halt(port)
    actual = read_sector(port, addr)
    if actual == data:
        return
    if actual != old:
        raise RuntimeError(f"Live bytes at {addr:#x} differ from the captured sector")
    write_cmd(port, b'\x20' + addr.to_bytes(3, 'big'), 5)
    for i in range(0, SECTOR, PAGE):
        page = data[i:i+PAGE]
        if page != b'\xff' * PAGE:
            write_cmd(port, b'\x02' + (addr+i).to_bytes(3, 'big') + page, 2)
    if read_sector(port, addr) != data:
        raise RuntimeError(f"Program verification failed at {addr:#x}; CPU remains halted")
