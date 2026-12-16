// @category Firmware
import ghidra.app.script.GhidraScript;
import java.nio.file.*;

public class C01ZTimers extends GhidraScript {
    public void run() throws Exception {
        for (String row : Files.readAllLines(Path.of(getScriptArgs()[0]))) {
            if (row.startsWith("entry")) continue;
            var a = toAddr(Long.parseLong(row.split("\t")[0], 16));
            if (getFunctionAt(a) != null || getFunctionContaining(a) != null) continue;
            if (getInstructionAt(a) == null) disassemble(a);
            if (getInstructionAt(a) != null) createFunction(a, row.split("\t")[1] + "_" + a);
        }
        analyzeChanges(currentProgram);
    }
}
