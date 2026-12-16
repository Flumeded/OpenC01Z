"""Find ROM words used by PC-relative loads in mapped factory functions."""
import argparse
import csv
from pathlib import Path
import re
import struct
import sys
from collections import defaultdict

from verify_assembly import assemble

ROOT = Path(__file__).resolve().parents[1]
IMAGES = {'boot': (0, 0x120), 'application': (0x8000, 0x13c)}


def inspect(name):
    base, header = IMAGES[name]
    image = assemble(name)
    copied_size, = struct.unpack_from('<I', image, header)
    folder = ROOT / 'recovered' / name
    free = bytearray(len(image))
    with (folder / 'byte-coverage.tsv').open() as f:
        end = 0
        for r in csv.DictReader(f, delimiter='\t'):
            start = int(r['flash_start'], 16) - base
            assert start == end
            end = int(r['flash_end_exclusive'], 16) - base
            assert start < end <= len(image)
            if r['classification'] == 'data_or_unclassified':
                free[start:end] = bytes([1]) * (end-start)
        assert end == len(image)
    owner = {}
    with (folder / 'body-ranges.tsv').open() as f:
        for r in csv.DictReader(f, delimiter='\t'):
            for pc in range(int(r['start'], 16), int(r['end_exclusive'], 16), 2):
                owner[pc] = int(r['entry'], 16)
    uses = defaultdict(list)
    load = re.compile(r'tloadr r([0-7]),\[pc,#(0x[0-9a-f]+)\]')
    with (folder / 'listings/c01z.asm').open() as f:
        for line in f:
            address, raw, assembly = line.split(maxsplit=2)
            pc = int(address, 16)
            match = load.fullmatch(assembly.strip())
            if pc not in owner or not match:
                continue
            offset = pc if pc < copied_size else pc-base
            word, = struct.unpack_from('<H', image, offset)
            assert bytes.fromhex(raw) == image[offset:offset+2]
            assert word >> 8 == 8+int(match[1])
            displacement = (word & 255) * 4
            assert displacement == int(match[2], 16)
            pool_pc = ((pc + 4) & ~3) + displacement
            # The low PC segment of the application is copied into RAM at boot.
            if base and pc < copied_size:
                assert pool_pc + 4 <= copied_size
            pool = pool_pc if pc < copied_size else pool_pc-base
            assert 0 <= pool <= len(image)-4 and pool % 4 == 0
            uses[pool].append((pc, owner[pc]))
    zero_span = 0
    if name == 'boot':
        start, end = 0x1a0, 0x6000
        assert image[start:end] == bytes(end-start)
        assert all(free[start:end]) and not any(start <= offset < end for offset in uses)
        zero_span = end-start
    return base, free, uses, zero_span


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--words', action='store_true', help='emit addresses and supporting use sites')
    args = parser.parse_args()
    writer = csv.writer(sys.stdout, delimiter='\t', lineterminator='\n')
    if args.words:
        writer.writerow(('image', 'literal_flash', 'previously_unclassified_bytes', 'load_pcs'))
    else:
        writer.writerow(('image', 'load_sites', 'referencing_functions', 'distinct_words',
                         'new_literal_bytes', 'verified_zero_span_bytes', 'remaining_data_or_unclassified'))
    for name in IMAGES:
        base, free, uses, zero_span = inspect(name)
        recovered = 0
        functions = set()
        for offset, sites in sorted(uses.items()):
            count = sum(free[offset:offset+4])
            recovered += count
            functions.update(fn for pc,fn in sites)
            if args.words:
                writer.writerow((name, f'{base+offset:08x}', count,
                                 ','.join(f'{pc:08x}' for pc,fn in sites)))
        if not args.words:
            writer.writerow((name, sum(map(len, uses.values())), len(functions), len(uses),
                             recovered, zero_span, sum(free)-recovered-zero_span))


if __name__ == '__main__':
    main()
