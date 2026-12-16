// @category Firmware
import ghidra.app.script.GhidraScript;
import ghidra.program.model.address.*;
import ghidra.program.model.mem.*;
import ghidra.program.model.symbol.SourceType;
import java.nio.file.*;

public class C01ZSetup extends GhidraScript {
    public void run() throws Exception {
        Memory m=currentProgram.getMemory();
        MemoryBlock flash=m.getBlock(toAddr(0));
        boolean app=currentProgram.getName().startsWith("application");
        flash.setName("vectors_ramcode");
        int split=app?0x1970:0x6610;
        m.split(flash,toAddr(split));
        MemoryBlock text=m.getBlock(toAddr(split));
        if(app)m.moveBlock(text,toAddr(0x8000+split),monitor);
        text.setName("text_rodata_flash");
        m.createUninitializedBlock("MMIO",toAddr(0x800000),0x10000,false).setVolatile(true);
        int start=app?0x842400:0x847100;
        int end=app?0x84356c:0x84710c;
        byte[] init=new byte[end-start];
        m.getBytes(toAddr(app?0x5a468:0x6a00),init);
        m.createUninitializedBlock("SRAM_before_data",toAddr(0x840000),start-0x840000,false);
        m.createInitializedBlock("initialized_SRAM",toAddr(start),new java.io.ByteArrayInputStream(init),init.length,monitor,false);
        m.createUninitializedBlock("SRAM_after_data",toAddr(end),0x850000-end,false);
        flash.setWrite(false);text.setWrite(false);
        for (String line:Files.readAllLines(Path.of(getScriptArgs()[0]))) {
            String[] row=line.split("\t");
            Address a=toAddr(Long.parseLong(row[0],16));
            if (getInstructionContaining(a)!=null && getInstructionAt(a)==null) continue;
            if (getInstructionAt(a)==null) disassemble(a);
            if (getInstructionAt(a)!=null && getFunctionAt(a)==null && getFunctionContaining(a)==null) createFunction(a,row[1]);
            if(getFunctionAt(a)!=null && !row[1].startsWith("sub_")) getFunctionAt(a).setName(row[1],SourceType.USER_DEFINED);
        }
    }
}
