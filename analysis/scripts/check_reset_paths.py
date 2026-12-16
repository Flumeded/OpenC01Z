"""Execute the factory TC32 journal search and threshold branches offline.

Only instructions reached in the two leaf paths are implemented. The three
external calls on the threshold path have explicit stubs. All code and literal
words originate in the verified listing. No device or serial port is opened.
"""
import struct
from pathlib import Path

from verify_assembly import assemble

root = Path(__file__).resolve().parents[1]
application = assemble("application")
flash = bytes(0x8000) + application
u32 = 0xffffffff
config = struct.unpack_from("<I",flash,0x18c60)[0]
assert config == 0x847c34
code = {}
for line in (root/"recovered/application/listings/c01z.asm").read_text().splitlines():
    addr, raw, asm = line.split(maxsplit=2)
    addr = int(addr,16)
    if 0x270f8 <= addr < 0x27136 or 0x18c20 <= addr < 0x18c60:
        encoded = bytes.fromhex(raw)
        assert flash[addr:addr+len(encoded)] == encoded
        op, _, args = asm.partition(" ")
        operands = args.replace("[","").replace("]","").split(",")
        def decode(x):
            if x.startswith("r") and x[1:].isdigit(): return int(x[1:])
            if x.startswith("#"): return (int(x[1:],16),)
            if x.startswith("0x"): return (int(x,16),)
            return x
        code[addr] = op,[decode(x) for x in operands],len(encoded)

def execute(start, count=0, input_arg=0, mode=0, threshold=3, extra=0, filled=0):
    pc = start
    regs = [input_arg]+[0]*7
    journal_read = False
    eq=hi=signed_lt=False
    def value(v):
        return regs[v] if isinstance(v,int) else v[0]
    for step in range(5000):
        op,a,size = code[pc]
        here = pc
        pc += size
        if op == "tpush": continue
        if op == "tpop": return regs[0],journal_read
        if op == "tloadr":
            assert a[1]=="pc"
            regs[a[0]]=struct.unpack_from("<I",flash,((here+4)&~3)+value(a[2]))[0]
        elif op == "tloadrb":
            addr = value(a[1])+value(a[2])
            if 0xfc000 <= addr < 0xfd000:
                regs[a[0]]=1 if addr-0xfc000 < filled else 255
                journal_read=True
            else:
                regs[a[0]]={config+16:threshold, config+17:mode}[addr]
        elif op == "tmovs": regs[a[0]]=value(a[1])
        elif op == "tadds": regs[a[0]]=(value(a[1])+value(a[2])) & u32
        elif op == "tshftls": regs[a[0]]=(value(a[1])<<value(a[2]))&u32
        elif op == "tshftrs": regs[a[0]]=value(a[1])>>value(a[2])
        elif op == "tnegs": regs[a[0]]= -value(a[1])&u32
        elif op == "tcmp":
            x,y=map(value,a)
            eq,hi,signed_lt=x==y,x>y,(x^0x80000000)<(y^0x80000000)
        elif op == "tjl":
            dst=value(a[0])
            if dst==0xf9d4: return True,None
            regs[0]={0x272c4:count,0x1df78:extra}[dst]
        elif op in ("tj.n","tjeq.n","tjne.n","tjhi.n","tjlt.n"):
            if {"tj.n":True,"tjeq.n":eq,"tjne.n":not eq,"tjhi.n":hi,"tjlt.n":signed_lt}[op]:
                pc=value(a[0])
        else: raise ValueError((hex(here),op))
    raise ValueError(("step limit",hex(pc),filled))

for filled in range(4097):
    index,read=execute(0x270f8,filled=filled)
    assert read and index==(filled-1)&u32,(filled,index)
for mode in (0,1):
    for arg in (0,1):
        for threshold in (3,4,19):
            for extra in (0,1,2):
                for count in range(21):
                    result,_=execute(0x18c20,count,arg,mode,threshold,extra)
                    trigger=result is True
                    expected=(count>=threshold+extra if arg else (count<threshold if mode else count>=threshold))
                    assert trigger==expected,(mode,arg,threshold,extra,count)
assert struct.unpack_from('<II',flash,0x18c18)==(5000,0x15921)
print("Journal search verified for all 4,097 slot counts. Threshold path verified for 756 input combinations.")
