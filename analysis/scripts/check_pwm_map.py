"""Recover the module-to-PWM mapping from the factory 101 application's literal loads."""
import csv
import struct
import sys

from verify_assembly import assemble

image = assemble("application")


def at(address, layout):
    return struct.unpack_from(layout, image, address - 0x8000)


def literal(pc):
    word, = at(pc, '<H')
    assert word >> 11 == 1, f'Expected PC-relative load at {pc:#x}'
    pool = ((pc + 4) & ~3) + (word & 255) * 4
    return at(pool, '<I')[0]


def count(pc):
    word, = at(pc, '<H')
    assert word >> 11 == 0x15, f'Expected immediate compare at {pc:#x}'
    return word & 255


module_base = literal(0x12b8c)
modules = {}
for i in range(count(0x12ba2)):
    name, selector = at(module_base + 8 * i, '<IB')
    start = name - 0x8000
    modules[selector] = image[start:image.index(0, start)].decode('ascii')
assert len(modules) == 19 and modules[0x15] == 'ZT3L'
pwm_rows = {}
for i in range(count(0x126aa)):
    pad, mux, channel, invert = at(literal(0x12698) + 8*i, '<HBBB')
    assert pad not in pwm_rows and channel < 6 and invert in (0, 1)
    pwm_rows[pad] = (mux, channel, invert)

# Each getter independently loads the same bank of 4-byte pin records.
banks = [
    ({3, 6}, 0x12a9a, 0x12b4a, 0x12aaa),
    ({0x11}, 0x12a78, 0x12b28, 0x12a88),
    ({0x15}, 0x12a58, 0x12b08, 0x12a70),
    (set(modules) - {3, 6, 0x11, 0x15}, 0x12a32, 0x12ae2, 0x12a3e),
]
writer = csv.writer(sys.stdout, delimiter='\t', lineterminator='\n')
writer.writerow(('table_address', 'module_profiles', 'logical_pin', 'port_index', 'bit_index',
                 'gpio_code', 'mux', 'pwm_channel', 'polarity_field'))
for selectors, port_load, bit_load, bound in banks:
    start = literal(port_load)
    assert start == literal(bit_load)
    profiles = ','.join(modules[k] for k in sorted(selectors))
    for i in range(count(bound)):
        address = start + 4*i
        pin, port, bit = at(address, '<BBB')
        gpio = ((port << 8) + (1 << bit)) & 0xffff
        mux, channel, polarity = pwm_rows.get(gpio, ('', '', ''))
        writer.writerow((f'{address:08x}', profiles, pin, port, bit, f'{gpio:04x}',
                         mux, channel, polarity))
        if selectors == {0x15} and pin == 4:
            assert (port, bit, gpio, channel) == (1, 4, 0x0110, 4)
