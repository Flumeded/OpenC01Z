// @category Firmware
import ghidra.app.script.GhidraScript;
import ghidra.app.decompiler.*;
import ghidra.program.model.listing.*;
import ghidra.program.model.symbol.*;
import java.io.*;
import java.nio.file.*;

public class C01ZExport extends GhidraScript {
    public void run() throws Exception {
        Path dir=Path.of(getScriptArgs()[0]);
        DecompInterface de=new DecompInterface();
        de.openProgram(currentProgram);
        try (PrintWriter idx=new PrintWriter(dir.resolve("functions.tsv").toFile());
             PrintWriter asm=new PrintWriter(dir.resolve("listings/c01z.asm").toFile());
             PrintWriter c=new PrintWriter(dir.resolve("pseudocode/c01z.c").toFile());
             PrintWriter calls=new PrintWriter(dir.resolve("calls.tsv").toFile())) {
            idx.println("entry\tname\tbody_bytes\tinstructions\tdecompilation");
            calls.println("caller\tsite\ttarget\tkind");
            for (Instruction i:currentProgram.getListing().getInstructions(true)) {
                for (var r:i.getReferencesFrom()) if(r.getReferenceType().isCall()) {
                    Function f=getFunctionContaining(i.getAddress());
                    calls.printf("%s\t%s\t%s\t%s%n", f==null?"":f.getEntryPoint(),i.getAddress(),r.getToAddress(),r.getReferenceType());
                }
                asm.printf("%s  %-10s %s%n",i.getAddress(),java.util.HexFormat.of().formatHex(i.getBytes()),i);
            }
            for (Function f:currentProgram.getFunctionManager().getFunctions(true)) {
                if(monitor.isCancelled()) break;
                DecompileResults r=de.decompileFunction(f,15,monitor);
                int n=0;
                for(Instruction i:currentProgram.getListing().getInstructions(f.getBody(),true)) n++;
                boolean ok=r.decompileCompleted() && r.getDecompiledFunction()!=null;
                idx.printf("%s\t%s\t%d\t%d\t%s%n",f.getEntryPoint(),f.getName(),f.getBody().getNumAddresses(),n,ok?"ok":"failed");
                if(ok) c.printf("\n/* entry %s */\n%s%n",f.getEntryPoint(),r.getDecompiledFunction().getC());
            }
        } finally {de.dispose();}
    }
}
