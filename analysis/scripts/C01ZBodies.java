// @category Firmware
import ghidra.app.script.GhidraScript;
import java.nio.file.*;
import java.io.*;

public class C01ZBodies extends GhidraScript {
    public void run() throws Exception {
        var base = Path.of(getScriptArgs()[0]);
        try (var ranges=new PrintWriter(base.resolve("body-ranges.tsv").toFile());
             var jumps=new PrintWriter(base.resolve("indirect-flow.tsv").toFile())) {
            ranges.println("entry\tstart\tend_exclusive");
            jumps.println("owner\tpc\tinstruction\tresolved_targets");
            for(var f: currentProgram.getFunctionManager().getFunctions(true)) {
                for(var r: f.getBody()) ranges.printf("%s\t%s\t%08x%n",f.getEntryPoint(),r.getMinAddress(),
                    r.getMaxAddress().getOffset()+1);
            }
            for(var ins: currentProgram.getListing().getInstructions(true)) {
                if(!ins.getFlowType().isComputed() || ins.getFlowType().isTerminal()) continue;
                var fn = getFunctionContaining(ins.getAddress());
                var targets = new java.util.TreeSet<String>();
                for(var r:ins.getReferencesFrom()) if(r.getReferenceType().isFlow() && r.getToAddress().isMemoryAddress())
                    targets.add(r.getToAddress().toString());
                jumps.printf("%s\t%s\t%s\t%s%n",fn==null?"":fn.getEntryPoint(),ins.getAddress(),ins,String.join(",",targets));
            }
        }
    }
}
