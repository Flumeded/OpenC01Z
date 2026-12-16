"""Offline recovery tests with a simulated board and injected USB disconnect."""
from contextlib import redirect_stdout
from hashlib import sha256
from io import StringIO
from pathlib import Path
import sys
import tempfile
from unittest import TestCase, main
from unittest.mock import Mock, patch

import restore_stock as recovery


class StockRecovery(TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.directory = Path(tmp.name)
        self.reference = bytearray(b'\xff' * recovery.SIZE)
        # Only the simulator accepts these deterministic test patterns.
        loader = b'\x35' * 27148
        app = b'\xa6' * 341476
        self.reference[:len(loader)] = loader
        self.reference[recovery.BASE:recovery.BASE+len(app)] = app
        hashes = patch.multiple(recovery, BOOT_SHA=sha256(loader).hexdigest(),
                                APP_SHA=sha256(app).hexdigest())
        hashes.start()
        self.addCleanup(hashes.stop)
        self.reference[recovery.UNIT:recovery.UNIT+8] = bytes(range(8))
        for n in (1, 2):
            (self.directory / f'read-{n}.bin').write_bytes(self.reference)
        self.flash = bytearray(self.reference)
        self.flash[0x8000:0x800a] = b'x' * 10
        self.flash[0xa000:0xa00a] = b'y' * 10
        self.flash[0xe0000] = 19   # current network state differs from the old capture
        self.status = 0x18
        self.writes = []
        self.fail_at = None
        io = Mock()
        io.exchange.side_effect = lambda p, cmd, count: bytes.fromhex('c86014') if count == 3 else b'\xff'*4
        io.status.side_effect = lambda p, wide: self.status
        io.set_status.side_effect = lambda p, wide, value: setattr(self, 'status', value)
        io.program_sector.side_effect = self.program
        def erase_record(port, command, timeout):
            self.assertEqual(command, bytes.fromhex("200f7000"))
            self.assertEqual(self.flash[recovery.BASE:recovery.END], self.reference[recovery.BASE:recovery.END])
            self.flash[recovery.RECORD:recovery.RECORD+4096] = bytes([255])*4096
        io.write_cmd.side_effect = erase_record
        io.read_sector.side_effect = lambda p, addr: self.flash[addr:addr+4096]
        sw = Mock()
        sw.read_page.side_effect = lambda p, addr: self.flash[addr:addr+256]
        modules = patch.dict(sys.modules, flash_io=io, c01z_swire=sw, backup_c01z=Mock())
        modules.start()
        self.addCleanup(modules.stop)

    def program(self, port, addr, wanted, before):
        self.assertEqual(self.flash[addr:addr+4096], before)
        self.assertEqual(self.status, 0)
        self.writes.append(addr)
        if addr == self.fail_at:
            self.flash[addr:addr+4096] = b'\xff'*4096
            raise RuntimeError('lost USB')
        self.flash[addr:addr+4096] = wanted

    def run_restore(self, apply=True):
        with redirect_stdout(StringIO()):
            recovery.restore(None, recovery.source(self.directory), self.directory, apply)

    def test_resume_preserves_live_nv(self):
        self.run_restore(False)
        self.assertFalse(self.writes)
        self.fail_at = 0x8000
        with self.assertRaises(RuntimeError):
            self.run_restore()
        self.assertEqual(self.status, 0x18)
        self.fail_at = None
        self.run_restore()
        expected = bytearray(self.reference)
        expected[0xe0000] = 19
        self.assertEqual(self.flash, expected)
        self.assertEqual(self.writes, [0xa000, 0x8000, 0x8000])
        self.assertEqual(self.status, 0x18)

    def test_wrong_device_loader_and_pending_record(self):
        for addr in [0, recovery.RECORD, recovery.UNIT]:
            self.flash[addr] ^= 1
            with self.assertRaises(ValueError):
                self.run_restore()
            self.flash[addr] ^= 1
        self.assertFalse(self.writes)

    def test_pending_and_completed_records(self):
        import struct
        for state in range(5):
            ticket = struct.pack("<III", 0x60000 + state, 0x60000, state)
            self.flash[recovery.RECORD:recovery.RECORD+12] = ticket
            self.run_restore()
            final = self.flash[recovery.RECORD:recovery.RECORD+12]
            self.assertEqual(final, bytes([255])*12 if state in (1,2,3) else ticket)

    def test_mismatched_backups(self):
        (self.directory / 'read-2.bin').write_bytes(b'damaged')
        with self.assertRaises(ValueError):
            recovery.source(self.directory)

    def test_identical_but_corrupt_backups(self):
        for address in (0, recovery.BASE):
            data = self.reference.copy()
            data[address] ^= 1
            for n in (1, 2):
                (self.directory / f'read-{n}.bin').write_bytes(data)
            with self.assertRaisesRegex(ValueError, "reference stock"):
                recovery.source(self.directory)


if __name__ == '__main__':
    main()
