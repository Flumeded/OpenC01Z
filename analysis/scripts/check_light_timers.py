"""Check both ends of the factory light engine's slot-zero registrations in ROM."""
import struct

from verify_assembly import assemble

image = assemble("application")


def at(pc, fmt):
    return struct.unpack_from(fmt, image, pc - 0x8000)


def literal(pc, reg):
    word, = at(pc, '<H')
    assert word >> 8 == 8 + reg
    return at(((pc + 4) & ~3) + (word & 255) * 4, '<I')[0]


def call_target(pc):
    hi, lo = at(pc, '<HH')
    assert hi >> 11 == 0x12 and lo >> 11 == 0x13
    signed = (hi & 0x3ff) - (hi & 0x400)
    return pc + 4 + (signed << 12) + 2 * (lo & 0x7ff)


def registration(pc, delay):
    # movs r0,0 (slot); movs r1,delay; load r2 from literal pool; call timer API
    assert at(pc, '<HH') == (0xa000, 0xa100 + delay)
    callback = literal(pc + 4, 2)
    assert callback & 1 and call_target(pc + 6) == 0x14b14
    return callback - 1


table = literal(0x14eaa, 2)
callbacks = []
for target in at(table, '<8I'):
    if at(target, '<H')[0] == 0x6d00:  # pop PC (return without registration)
        callbacks.append(None)
    else:
        callbacks.append(registration(target, 0))
assert callbacks == [0x16384, 0x18068, 0x18068, None, 0x18068, 0x18068, 0x16014, 0x15934]
for callback, site in [(0x16384, 0x16398), (0x18068, 0x18076),
                       (0x16014, 0x1602a), (0x15934, 0x15942)]:
    assert callback in callbacks and registration(site, 5) == callback

# The maximum-delta helper subtracts five pairs of 16-bit values.
base = literal(0x154c4, 4)
pairs = []
for pc in (0x154c6, 0x154d2, 0x154de, 0x154ea, 0x154f6):
    a, b, sub = at(pc, '<HHH')
    assert a & 0xf83f == 0x2820 and b & 0xf83f == 0x2823  # loadrh r0/r3 from r4
    assert sub == 0xeac0 and call_target(pc + 6) == 0x1edd8
    pairs.append((base + ((a >> 6) & 31) * 2, base + ((b >> 6) & 31) * 2))
assert pairs == [(0x847c68 + 2*i, 0x847c74 + 2*i) for i in range(5)]
assert call_target(0x1550a) == 0x1edb8
print('Verified eight mode branches, four self-rearming callbacks and five channel-delta pairs.')
