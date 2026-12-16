// Verify apparent indirect branches against the return address and stack pointer on entry.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;

public class C01ZSavedReturns extends C01ZZclFixture {
    @Override protected int clusterId() { return 0x0300; }

    private void string(int address, String text) {
        cpu.writeMemory(toAddr(address), (text + "\0").getBytes(StandardCharsets.US_ASCII));
    }
    private void expectString(int address, String text) {
        for (int i = 0; i < text.length(); i++) equal("string byte", read(address + i, 1), text.charAt(i));
        equal("string terminator", read(address + text.length(), 1), 0);
    }
    private void returns(int entry, int jump, int... args) throws Exception {
        callUntil(entry, jump, args);
        equal("saved caller at " + Integer.toHexString(jump), reg("r3"), RETURN);
        equal("restored stack pointer", reg("sp"), STACK);
        resumeUntil(RETURN);
    }

    private void formatters() throws Exception {
        int format = BUFFER + 64, parsed = BUFFER + 128;
        string(format, "%d.%d");
        returns(0x28188, 0x28198, BUFFER, 12, format, 12, 34);
        expectString(BUFFER, "12.34");
        equal("formatted length", reg("r0"), 5);
        returns(0x28188, 0x28198, BUFFER, 4, format, 12, 34);
        expectString(BUFFER, "12.");
        equal("printed length at truncation", reg("r0"), 5);
        string(BUFFER, "-12.34");
        returns(0x2819c, 0x2821a, BUFFER, format, parsed, parsed + 4);
        equal("parsed first signed field", read(parsed, 4), -12);
        equal("parsed second field", read(parsed + 4, 4), 34);
        string(format, "%.1f");
        callUntil(0x28188, 0x277c4, BUFFER, 20, format, 0, 0x3ff80000);
        int caller = reg("lr"), frame = reg("sp");
        resumeUntil(0x27bc4);
        equal("floating formatter returns to the observed call site", reg("r3"), caller);
        equal("floating formatter restored its caller stack", reg("sp"), frame);
        resumeUntil(RETURN);
        expectString(BUFFER, "1.5");
        int version = call(0x29b70, 0x65);
        expectString(version, "1.2.5");
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x250bc);
            callUntil(0x253f6, 0x25400);
            // Legal empty schedule and vendor records. By-value arguments after r3 use the stack.
            for (int i = 0; i < 18; i++) write(STACK + 4 * i, 4, 0);
            int[][] sites = {{0xfb04,0xfb52},{0xfbd4,0xfc20},{0xfd38,0xfd94},
                {0x10220,0x10240},{0x10310,0x10330},{0x1bfa0,0x1c068},
                {0x1c0fc,0x1c1d2},{0x1c87c,0x1c8ac},{0x1cfbc,0x1cfda}};
            for (int[] site : sites) returns(site[0], site[1], 0, 0, 0, 0);
            formatters();
            println("PASS factory saved return addresses");
        } finally { cpu.dispose(); }
    }
}
