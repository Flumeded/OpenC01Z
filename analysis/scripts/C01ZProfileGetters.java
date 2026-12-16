// Check recovered getter roles against the original profile descriptors and instructions.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class C01ZProfileGetters extends C01ZEndpointFixture {
    private static final int READY = 0x843fdd;

    private void verifyNumeric(int entry, int address, int width, String rule) throws Exception {
        int mask = width == 4 ? -1 : (1 << (8 * width)) - 1;
        int[] probes = {0, 1, 2, 3, 5, 6, 9, 10, 11, 50, 99, 100, 101, 200, 255,
                        256, 500, 800, 0x8001, 0xabcd, 0x87654321, -1};
        for (int probe : probes) {
            int stored = probe & mask;
            write(address, width, stored);
            int expected = stored;
            switch (rule) {
            case "raw": break;
            case "3..255 writeback": expected = Math.max(3, stored); break;
            case "6..65535 writeback": expected = Math.max(6, stored); break;
            case "10..100": expected = Math.max(10, Math.min(stored, 100)); break;
            case "0..100": expected = Math.min(stored, 100); break;
            default: throw new IllegalArgumentException(rule);
            }
            equal("getter at " + Integer.toHexString(entry), call(entry), expected);
            equal("field after read", read(address, width), rule.endsWith("writeback") ? expected : stored);
        }
    }

    private void verifyField(String[] row) throws Exception {
        int entry = Integer.parseInt(row[0], 16), descriptor = Integer.parseInt(row[2], 16);
        int key = read(descriptor, 4), field = read(descriptor + 4, 4), width = read(descriptor + 8, 1);
        byte[] name = ("," + row[1] + ":\0").getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < name.length; i++) equal("descriptor key", read(key + i, 1), name[i]);
        write(READY, 1, 0);
        equal("unloaded " + row[1], call(entry), Integer.parseUnsignedInt(row[3], 16));
        write(READY, 1, 1);
        switch (row[4]) {
        case "color code":
            for (int value = 0; value <= 255; value++) {
                write(field, 1, value);
                int index = "cwrgb".indexOf(value);
                equal("color code", call(entry), index < 0 ? 255 : index);
            }
            break;
        case "negative two digits":
            for (int magnitude = 0; magnitude < 100; magnitude++) {
                write(field, 1, '-');
                write(field + 1, 1, '0' + magnitude / 10);
                write(field + 2, 1, '0' + magnitude % 10);
                write(field + 3, 1, 0);
                equal("encoded negative level", call(entry), (-magnitude) & 255);
            }
            break;
        default:
            verifyNumeric(entry, field, width, row[4]);
        }
    }

    private void moduleName() throws Exception {
        byte[] name = "ZT3L\0".getBytes(StandardCharsets.US_ASCII);
        cpu.writeMemory(toAddr(0x843f61), name);
        write(BUFFER, 4, -1);
        write(BUFFER + 4, 1, 0xa5);
        write(BUFFER + 8, 1, 0xa5);
        write(READY, 1, 0);
        call(0x1dedc, BUFFER, BUFFER + 8);
        equal("buffer while unloaded", read(BUFFER, 4), -1);
        equal("length while unloaded", read(BUFFER + 8, 1), 0xa5);
        write(READY, 1, 1);
        call(0x1dedc, BUFFER, BUFFER + 8);
        equal("module length", read(BUFFER + 8, 1), name.length - 1);
        for (int i = 0; i < name.length - 1; i++) equal("module name", read(BUFFER + i, 1), name[i]);
        equal("byte after copied name", read(BUFFER + 4, 1), 0xa5);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            var lines = Files.readAllLines(Path.of(getScriptArgs()[0]));
            equal("catalog entries", lines.size() - 1, 61);
            for (String row : lines.subList(1, lines.size())) verifyField(row.split("\t"));
            moduleName();
            println("PASS factory profile getters");
        } finally { cpu.dispose(); }
    }
}
