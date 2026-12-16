"""Teach the project-local REA 7.0 CLI to recognize our explicitly marked TC32 ELFs."""
from pathlib import Path
root=Path(__file__).resolve().parents[2]/'tools/c01z-rea/node_modules/rea-agents/dist/cli-runtime'
p=next(root.glob('binaryTarget-*.js'))
src=p.read_text()
marker='if (architecture === null) return err(`unsupported ELF architecture:'
new='if (machine === 58 && bytes[4] === 1 && bytes[5] === 1 && bytes.subarray(9,13).toString() === "TC32") return ok({format:"elf", architecture:"tc32", availableArchitectures:["tc32"]});'
if new not in src:
    assert src.count(marker)==1
    p.write_text(src.replace(marker,new+'\n\t\t\t'+marker))
p=next(root.glob('binaryTargetTypes-*.js'))
src=p.read_text()
anchor='BINARY_ARCHITECTURES = ['
if '"tc32"' not in src:p.write_text(src.replace(anchor,anchor+'\n\t\t\t"tc32",',1))
p=next(f for f in root.glob('binary-*.js') if 'GHIDRA_ARCHITECTURES = {' in f.read_text())
src=p.read_text()
if 'tc32: true,' not in src:
    p.write_text(src.replace('GHIDRA_ARCHITECTURES = {','GHIDRA_ARCHITECTURES = {\n\t\t\ttc32: true,',1))
