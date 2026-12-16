"""List factory task-post call sites whose r0 argument comes from a ROM literal."""
import csv
from pathlib import Path
import re
import struct
import sys

from literal_pools import inspect
from verify_assembly import assemble

ANALYSIS = Path(__file__).resolve().parents[1]
RECOVERED = ANALYSIS / "recovered"
POST = "tjl 0x00001618"


def rows(path):
    with path.open() as stream:
        return list(csv.DictReader(stream, delimiter="\t"))


def catalog():
    folder = RECOVERED / "application"
    image = assemble("application")
    base, _, uses, _ = inspect("application")
    loads = {pc: (offset, owner) for offset, sites in uses.items() for pc, owner in sites}
    mapped = {int(row["entry"], 16) for row in rows(folder / "functions.tsv")}
    entries = mapped | {int(r["target_pc"], 16) for r in rows(RECOVERED / "switches.tsv")
                        if r["image"] == "application"}
    instructions = []
    by_pc = {}
    for line in (folder / "listings/c01z.asm").read_text().splitlines():
        address, raw, asm = line.split(maxsplit=2)
        pc = int(address, 16)
        by_pc[pc] = asm
        instructions.append((pc, len(raw) // 2, asm))
        branch = re.fullmatch(r"tj\w*(?:\.n)? (0x[0-9a-f]+)", asm)
        if branch:
            entries.add(int(branch[1], 16))
    calls = {int(row["site"], 16): int(row["caller"], 16) for row in rows(folder / "calls.tsv")
             if row["target"] == "00001618"}
    writer = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n")
    writer.writerow(("caller", "post_site", "literal_load", "literal_flash", "callback", "in_function_index"))
    candidate = None
    previous_end = None
    for pc, size, asm in instructions:
        if pc != previous_end or pc in entries:
            candidate = None
        previous_end = pc + size
        if asm == POST and pc in calls:
            # The stock loop caches this callback in callee-saved r8 across iterations.
            # Its first iteration is independently replayed in C01ZDeferred.java.
            if pc == 0x55a08:
                assert by_pc[0x559c2] == "tloadr r1,[pc,#0x70]"
                assert by_pc[0x559c4] == "tmov r8,r1" and by_pc[0x55a06] == "tmov r0,r8"
                assert by_pc[0x55a24] == "tjne.n 0x000559d0"
                assert not any(re.match(r"\w+ r8(?:,|$)", by_pc[addr])
                               for addr in by_pc if 0x559c4 < addr <= 0x55a24)
                offset, owner = loads[0x559c2]
                candidate = (0x559c2, owner, offset)
            if candidate and candidate[1] == calls[pc]:
                load, _, offset = candidate
                pointer, = struct.unpack_from("<I", image, offset)
                assert pointer & 1
                target = pointer - 1
                writer.writerow((f"{calls[pc]:08x}", f"{pc:08x}", f"{load:08x}",
                                 f"{base + offset:08x}", f"{target:08x}", int(target in mapped)))
            else:
                writer.writerow((f"{calls[pc]:08x}", f"{pc:08x}", "", "", "", ""))
        if pc in loads and asm.startswith("tloadr r0,[pc,"):
            offset, owner = loads[pc]
            candidate = (pc, owner, offset)
        elif not re.fullmatch(r"(?:tmovs|tmov|tadds|tshftls|tloadr[bhs]?) r[1-7],.+", asm):
            # Only allow a small set of straight-line instructions known to preserve r0.
            candidate = None


if __name__ == "__main__":
    catalog()
