"""Exercise the stock 101 header parser's in-memory path against both release images."""
import argparse
from hashlib import sha256
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

from verify_assembly import assemble

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "firmware"))
from package_ota import FACTORY_SHA256, package

ENTRY, RETURN = 0x2de84, 0x2def6
BUF = 0x100000
OUTPUT = 0x848cd0


def stock_header(header, stock, code):
    registers = [BUF] + [0] * 7
    pc = ENTRY
    output = bytearray(12)
    equal = False

    def value(operand):
        return registers[int(operand[1:])] if operand.startswith('r') else int(operand.lstrip('#'), 0)

    for _ in range(64):
        op, args, step = code[pc]
        if op == 'tpop' and pc == RETURN:
            return registers[0], bytes(output)
        if op in ('tpush', 'tsub', 'tadd'):
            # Only the non-null input path is exercised; its stack frame is unused.
            pass
        elif op in ('tloadrb', 'tloadr'):
            if args[1] == 'pc':
                offset = ((pc + 4) & ~3) + value(args[2]) - 0x8000
                val = struct.unpack_from('<I', stock, offset)[0]
            else:
                val = header[value(args[1]) + value(args[2]) - BUF]
            registers[int(args[0][1:])] = val
        elif op in ('tstorer', 'tstorerh'):
            n = 4 if op == 'tstorer' else 2
            offset = value(args[1]) + value(args[2]) - OUTPUT
            if not 0 <= offset <= len(output) - n:
                raise ValueError('Unexpected OEM result address')
            output[offset:offset+n] = value(args[0]).to_bytes(4, 'little')[:n]
        elif op in ('tmovs', 'tsubs', 'tshftls', 'tors'):
            if op == 'tmovs':
                val = value(args[1])
            elif op == 'tsubs':
                val = value(args[1]) - value(args[2])
            elif op == 'tshftls':
                val = value(args[1]) << value(args[2])
            else:
                val = value(args[0]) | value(args[1])
            registers[int(args[0][1:])] = val & 0xffffffff
            equal = registers[int(args[0][1:])] == 0
        elif op == 'tcmp':
            equal = value(args[0]) == value(args[1])
        elif op in ('tjeq.n', 'tjne.n'):
            if equal == (op == 'tjeq.n'):
                pc = int(args[0], 0)
                continue
        else:
            raise ValueError(f'Unexpected operation at {pc:#x}: {op}')
        pc += step
    raise ValueError('OEM header path did not return')


DEFAULT_KIT = ROOT / 'firmware/out/public/0.5.1/c01z-0.5.1-test.zip'


def check(image=None, kit_path=DEFAULT_KIT, expected_version=114):
    stock = assemble("application")
    assert sha256(stock).hexdigest() == FACTORY_SHA256
    code = {}
    for line in (ROOT / 'analysis/recovered/application/listings/c01z.asm').read_text().splitlines():
        addr, raw, asm = line.split(None, 2)
        addr = int(addr, 16)
        if ENTRY <= addr <= RETURN:
            raw = bytes.fromhex(raw)
            assert stock[addr-0x8000:addr-0x8000+len(raw)] == raw
            op, _, args = asm.partition(' ')
            code[addr] = op, args.replace('[','').replace(']','').replace(' ','').split(','), len(raw)
    if image is None:
        with ZipFile(kit_path) as kit:
            cases = [(role, 109, kit.read(f'c01z-{role}.bin')) for role in ('router', 'end-device')]
    else:
        cases = [(image.name, expected_version, image.read_bytes())]
    for role, version, app in cases:
        eui = 0x0011223344556677
        ota = package(app, eui, 1, from_factory=True)
        result, fields = stock_header(ota[:68], stock, code)
        assert result == 0 and struct.unpack('<IIHH', fields) == (version, len(ota), 0xd3a3, 0x1141)
        assert struct.unpack_from('<QHHHI', ota, 56) == (eui, 1, 1, 0, len(app))
        assert ota[74:] == app and 0x70000 + ((len(ota)+4095)//4096)*4096 <= 0xc0000
        bad, _ = stock_header(bytes(4) + ota[4:68], stock, code)
        assert bad != 0
        print(f'{role}: stock parser read 0x1141/0xd3a3 v{version}, {len(ota)} bytes; bad magic rejected')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    inputs = parser.add_mutually_exclusive_group()
    inputs.add_argument("--kit-109", type=Path, default=DEFAULT_KIT, help="path to the 0.5.1 release ZIP")
    inputs.add_argument("--image-114", type=Path, help="check the 0.5.5 end-device application")
    inputs.add_argument("--image-115", type=Path, help="check the 0.6.0 end-device application")
    inputs.add_argument("--image-116", type=Path, help="check the 0.6.1 end-device application")
    args = parser.parse_args()
    if not (args.image_114 or args.image_115 or args.image_116) and not args.kit_109.is_file():
        parser.error("Download the 0.5.1 release ZIP and pass --kit-109 PATH (see BUILD.md)")
    check(args.image_116 or args.image_115 or args.image_114, args.kit_109, 116 if args.image_116 else 115 if args.image_115 else 114)
