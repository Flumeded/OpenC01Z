"""Direct SWire I/O for the tested C01Z flash and CH340 USB IDs."""
from contextlib import contextmanager
import io
import time

from serial import Serial
from serial.tools.list_ports import comports
import backup_c01z as backup

sw = backup.swire
PAGE = 256
SECTOR = 4096


@contextmanager
def connected(device, activate):
    if not any(p.device == device and (p.vid, p.pid) == (0x1a86, 0x7523) for p in comports()):
        raise RuntimeError("CH340 not found")
    port = Serial(port=None, baudrate=sw.COMPORT_DEF_BAUD_RATE, timeout=0.2, write_timeout=3, exclusive=True)
    port.port = device
    port.rts = port.dtr = False
    with port:
        if activate:
            sw.activate(port, 150)
            if not sw.set_sws_auto_speed(port):
                raise RuntimeError("No SWire clock")
        backup.require_halt(port)
        chip = backup.read_register(port, 0x7d, 3)
        if chip != bytes.fromhex("026255") or backup.flash_id(port) != bytes.fromhex("c86014"):
            raise RuntimeError("Device or flash identification differs")
        yield port


def resync(port):
    time.sleep(0.08)
    port.reset_input_buffer()
    sw.rd_wr_usbcom_blk(port, sw.sws_code_end())
    backup.write_register(port, 0x0d, b'\x01')
    backup.write_register(port, 0xb3, b'\x00')
    backup.require_halt(port)


def read_page(port, addr):
    for attempt in range(1, 5):
        out = io.BytesIO()
        if sw.FlashReadBlock(port, out, addr, PAGE) and out.tell() == PAGE:
            return out.getvalue()
        print(f"Read retry at {addr:#08x}, attempt {attempt}", flush=True)
        resync(port)
    raise RuntimeError(f"No valid SWire read at {addr:#x}")
