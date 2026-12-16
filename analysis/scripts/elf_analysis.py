"""Wrap verified TC32 section bytes and inferred symbols for REA's ELF loader.
These derived ELF files have an analysis-only layout and are not OTA binaries.
"""
import csv
import argparse
from pathlib import Path
from struct import pack,pack_into,unpack_from

from verify_assembly import assemble

root=Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("directory", nargs="?", type=Path, default=root)
parser.add_argument("--callback-map", type=Path, help="Add documented application callback entries to the ELF symbol table")
args = parser.parse_args()
destination = args.directory
for name in ("boot","application"):
    d=destination/name
    binary=assemble(name)
    app=name=="application"
    base=0x8000 if app else 0
    first,stored,ram,end=unpack_from('<I',binary,0x13c if app else 0x120)[0], *unpack_from('<III',binary,0x148 if app else 0x12c)
    parts=[(".vectors_ramcode",0,base,binary[:first],5),
           (".text_rodata",base+first,base+first,binary[first:stored-base],5),
           (".data",ram,stored,binary[stored-base:stored-base+end-ram],6)]
    image=bytearray(52+len(parts)*32)
    sh=[(0,)*10]
    shnames=bytearray(b"\0");strings=bytearray(b"\0");symbols=bytearray(16)
    def section(n,t,flags,addr,data,link=0,info=0,align=4,entsize=0):
        image.extend(b'\0'*(-len(image)%align))
        off=len(image);image.extend(data)
        sh.append((len(shnames),t,flags,addr,off,len(data),link,info,align,entsize))
        shnames.extend(n.encode()+b'\0')
        return off
    for i,(title,vma,lma,data,flags) in enumerate(parts):
        off=section(title,1,6 if flags==5 else 3,vma,data)
        pack_into('<8I',image,52+i*32,1,off,vma,lma,len(data),len(data),flags,4)
    with (d/'functions.tsv').open() as f:
        entries = {int(row["entry"], 16): row["name"] for row in csv.DictReader(f, delimiter="\t")}
    if app and args.callback_map:
        with args.callback_map.open() as f:
            for row in csv.DictReader(f, delimiter="\t"):
                address = int(row["entry"], 16)
                if address in entries:
                    raise ValueError(f"duplicate callback address {address:#x}")
                entries[address] = row["role"]
    for addr, symbol_name in entries.items():
        idx=next((i+1 for i,(_,v,_,raw,_) in enumerate(parts) if v<=addr<v+len(raw)),0)
        if idx:
            symbols.extend(pack('<IIIBBH',len(strings),addr,0,0x12,0,idx))
            strings.extend(symbol_name.encode()+b'\0')
    section('.strtab',3,0,0,strings,align=1)
    section('.symtab',2,0,0,symbols,4,1,4,16)
    section('.shstrtab',3,0,0,shnames+b'.shstrtab\0',align=1)
    image.extend(b'\0'*(-len(image)%4));shoff=len(image)
    for h in sh:image.extend(pack('<10I',*h))
    ident=b'\x7fELF\x01\x01\x01'+b'\0'*2+b'TC32'+b'\0'*3
    pack_into('<16sHHIIIIIHHHHHH',image,0,ident,2,58,1,0,52,shoff,0,52,32,len(parts),40,len(sh),len(sh)-1)
    (d/f'{name}.elf').write_bytes(image)
