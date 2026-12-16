// @category Firmware
import ghidra.app.script.GhidraScript;
import ghidra.app.cmd.function.CreateFunctionCmd;
import ghidra.program.model.symbol.RefType;
import ghidra.program.model.symbol.SourceType;
import ghidra.program.model.listing.Function;
import java.nio.file.*;
import java.util.*;

public class C01ZSwitches extends GhidraScript {
    public void run() throws Exception {
        Set<Function> owners = new HashSet<>();
        for (String line : Files.readAllLines(Path.of(getScriptArgs()[0]))) {
            String[] row = line.split("\t");
            if (!currentProgram.getName().equals(row[0])) continue;
            var site = toAddr(Long.parseLong(row[1],16));
            var dest = toAddr(Long.parseLong(row[4],16));
            var insn = getInstructionAt(site);
            if (insn == null) continue;
            currentProgram.getReferenceManager().addMemoryReference(site, dest,
                RefType.COMPUTED_JUMP, SourceType.USER_DEFINED, 1);
            if (getInstructionAt(dest) == null) disassemble(dest);
            Function owner = getFunctionContaining(site);
            if (owner != null) owners.add(owner);
        }
        for (Function f : owners) CreateFunctionCmd.fixupFunctionBody(currentProgram,f,monitor);
        analyzeChanges(currentProgram);
    }
}
