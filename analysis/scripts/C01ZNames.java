// @category Firmware
import ghidra.app.script.GhidraScript;
import ghidra.program.model.symbol.RefType;
import ghidra.program.model.symbol.SourceType;
import java.nio.file.*;

public class C01ZNames extends GhidraScript {
    private void addCallback(int trampoline, int pointer) {
        var entry = toAddr(pointer & ~1);
        if ((pointer & 1) == 0 || getFunctionAt(entry) == null)
            throw new IllegalStateException("missing factory callback at " + entry);
        currentProgram.getReferenceManager().addMemoryReference(toAddr(trampoline), entry,
            RefType.COMPUTED_JUMP, SourceType.USER_DEFINED, 0);
    }

    public void run() throws Exception {
        if (currentProgram.getName().equals("application")) {
            // The UART send path loads the initialized driver pointer into r3.
            int send = currentProgram.getMemory().getInt(toAddr(0x8433a8));
            if (send != 0x3255d)
                throw new IllegalStateException("missing factory UART send callback");
            addCallback(0x2c0e8, send);
            // Driver setup and factory-new startup install the two receive callbacks.
            addCallback(0x2c034, currentProgram.getMemory().getInt(toAddr(0x26ff8)));
            addCallback(0x26e50, currentProgram.getMemory().getInt(toAddr(0x228fc)));
            // AF data indications use the registered endpoint-zero or light endpoint callback.
            addCallback(0x49664, currentProgram.getMemory().getInt(toAddr(0x366a0)));
            addCallback(0x49664, currentProgram.getMemory().getInt(toAddr(0x1fdcc)));
            // The receive routine loads r3 from the cluster handler field or the foundation hook.
            var targets = new java.util.TreeSet<Integer>();
            targets.add(currentProgram.getMemory().getInt(toAddr(0x2540c)));
            var table = Path.of(getScriptArgs()[0]).resolveSibling("cluster-handlers.tsv");
            var lines = Files.readAllLines(table);
            for (String line : lines.subList(1, lines.size())) {
                targets.add(Integer.parseInt(line.split("\t")[3], 16));
            }
            for (int pointer : targets) addCallback(0x3f97c, pointer);
            var primitives = Files.readAllLines(table.resolveSibling("primitive-handlers.tsv"));
            for (String line : primitives.subList(1, primitives.size())) {
                var fields = line.split("\t", -1);
                long address = Long.parseLong(fields[3], 16);
                int pointer = currentProgram.getMemory().getInt(toAddr(address + 1));
                int expected = fields[4].isEmpty() ? 0 : (Integer.parseInt(fields[4], 16) | 1);
                if (pointer != expected)
                    throw new IllegalStateException("factory primitive pointer differs at " + toAddr(address));
                if (pointer != 0) addCallback(Integer.parseInt(fields[6], 16), pointer);
            }
            // The one-second stack timer walks this null-terminated array.
            int periodic = currentProgram.getMemory().getInt(toAddr(0x36640));
            for (int index = 0; index < 10; index++) {
                int pointer = currentProgram.getMemory().getInt(toAddr(periodic + 4 * index));
                if (index == 9) {
                    if (pointer != 0) throw new IllegalStateException("missing periodic table terminator");
                } else {
                    addCallback(0x36644, pointer);
                }
            }
            var posts = Files.readAllLines(table.resolveSibling("deferred-callbacks.tsv"));
            for (String line : posts.subList(1, posts.size())) {
                var fields = line.split("\t", -1);
                if (fields[4].isEmpty()) continue;
                long flashAddress = Long.parseLong(fields[3], 16);
                // The startup copy maps the first 0x1970 bytes at zero.
                var literal = toAddr(flashAddress < 0x9970 ? flashAddress - 0x8000 : flashAddress);
                int pointer = currentProgram.getMemory().getInt(literal);
                if (pointer != (Integer.parseInt(fields[4], 16) | 1))
                    throw new IllegalStateException("factory callback literal differs at " + literal);
                addCallback(0x32c10, pointer);
            }
        }
        for (String line : Files.readAllLines(Path.of(getScriptArgs()[0]))) {
            var row = line.split("\t");
            if (!currentProgram.getName().equals(row[0])) continue;
            var f = getFunctionAt(toAddr(Long.parseLong(row[1],16)));
            if (f!=null) {
                f.setName(row[2],SourceType.USER_DEFINED);
                f.setComment(row[3]);
            }
        }
    }
}
