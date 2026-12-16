// Observe the one-week application deadline and its journal entry with erased synthetic flash.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZStartupDeadline extends C01ZZclFixture {
    private static final int WEEK_MS = 7 * 24 * 60 * 60 * 1000;
    private static final int CLOCK = 0x800740, JOURNAL = 0x847f18;
    private int cluster = 6;
    private boolean provisioned = true;
    @Override protected int clusterId() { return cluster; }

    @Override protected byte[] readFlash(int address, int size) {
        if (address != 0xfd000 && address != 0xfb000) return super.readFlash(address, size);
        byte[] record = new byte[size];
        Arrays.fill(record, (byte)0xff);
        if (address == 0xfd000 && provisioned) {
            for (int i = 0; i < size; i++) record[i] = (byte)(17 + i);
        }
        return record;
    }

    private void readOnOff(int expected) throws Exception {
        indicate(0x10, 0, 0, 0);
        response(1, 0, 0, 0, 0x10, expected);
    }

    private void correctLocalTime(int seconds) throws Exception {
        cluster = 10;
        indicateTo(2, 0, 0x18, 1, 7, 0, 0, 0x23, seconds, seconds >>> 8, seconds >>> 16, seconds >>> 24);
        equal("coordinator time applied", call(0x24800), seconds);
        cluster = 6;
    }

    private void advanceClock(int start, int end) throws Exception {
        // Each sample is less than one full 32-bit hardware-counter wrap from the previous one.
        for (int ms = start; ms < end;) {
            ms += Math.min(240000, end - ms);
            write(CLOCK, 4, ms * 16000);
            call(0x20bd8);
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x250bc);
            callUntil(0x253f6, 0x25400);
            call(0xd684);
            int context = read(0x847fbc, 4);
            if (context == 0) throw new IllegalStateException("missing startup descriptor");
            write(0x847fde, 1, 0); // Use the persistent journal.
            write(0x847fea, 1, 0);
            write(CLOCK, 4, 160000);
            call(0x24698, 0);
            callUntil(0x25094, 0x30db8);
            int descriptor = reg("r0");
            resumeUntil(0x481d4);
            for (int i = 0; i < 16; i++)
                equal("derivation reads synthetic record", read(reg("r0") + i, 1), 17 + i);
            int output = reg("r1"), afterDerivation = reg("lr") & ~1;
            resumeUntil(0x4d964);
            aesBlocks(2);
            resumeUntil(afterDerivation);
            byte[] derived = cpu.readMemory(toAddr(output), 16);
            resumeUntil(0x30d98);
            equal("application passes the initialized descriptor", reg("r0"), descriptor);
            equal("descriptor type", read(descriptor, 1), 0);
            if (!Arrays.equals(cpu.readMemory(toAddr(descriptor + 1), 16), derived))
                throw new IllegalStateException("descriptor differs from derived result");
            resumeUntil(RETURN);
            int settings = read(0x2515c, 4);
            equal("commissioning settings retain descriptor data", read(settings + 1, 4), descriptor + 1);
            equal("commissioning settings type", read(settings, 1), 0);
            int now = call(0x20bd8);
            int due = read(context, 4);
            equal("seven-day deadline", due - now, WEEK_MS);

            callUntil(0x2872c, 0x286a8);
            resumeUntil(0x21c00);
            resumeUntil(RETURN);
            equal("missing board record", reg("r0"), 0);
            equal("missing record leaves the deadline armed", read(context, 4), due);
            cpu.writeMemory(toAddr(BUFFER), new byte[]{'0', '0', 0});
            callUntil(0x2868c, 0x285bc, BUFFER);
            resumeUntil(0x29548);
            resumeUntil(RETURN);
            equal("invalid signature", reg("r0"), 0);

            advanceClock(10, 10 + WEEK_MS - 1);
            equal("one ms before deadline", call(0x20bd8), due - 1);
            for (int seconds : new int[]{16 * 86400, 3 * 86400}) {
                correctLocalTime(seconds);
                call(0x25080);
                equal("deadline unchanged by local time", read(context, 4), due);
            }
            equal("no journal event before deadline", read(JOURNAL + 4, 1), 0);
            indicate(0x11, 1);
            readOnOff(1);
            write(CLOCK, 4, (10 + WEEK_MS) * 16000);
            equal("deadline reached", call(0x20bd8), due);
            callUntil(0x25080, 0x2502c);
            resumeUntil(0x25028);
            resumeUntil(0x2503e);
            equal("deadline poll enabled", reg("r0"), 1);
            resumeUntil(0x2502c);
            resumeUntil(0x25028);
            resumeUntil(0x25070);
            equal("event gate enabled at expiry", reg("r0"), 1);
            resumeUntil(0x25d0c);
            resumeUntil(RETURN);
            equal("one-shot deadline retired", read(context, 4), -1);
            equal("first event", read(JOURNAL + 4, 1), 13);
            equal("journal timestamp follows corrected local time", read(JOURNAL, 4), 3 * 86400);
            equal("stored event code", nv.get(0x0b02)[4] & 255, 13);
            readOnOff(1);
            indicate(0x11, 0);
            readOnOff(0);
            advanceClock(10 + WEEK_MS, 10 + 2 * WEEK_MS);
            call(0x25080);
            equal("no duplicate", read(JOURNAL + 9, 1), 0);
            call(0x361dc, 1); // Select the factory-new branch using the stock setter.
            callUntil(0x2510c, 0x482c4);
            equal("BDB receives application commissioning settings", reg("r0"), settings);
            equal("factory-new commissioning", reg("r1"), 1);
            int destination = read(0x48344, 4), afterConfig = reg("lr") & ~1;
            resumeUntil(afterConfig);
            equal("stack copied configured type", read(destination + 0x4c, 1), read(settings, 1));
            equal("stack retained application descriptor pointer", read(destination + 0x4d, 4), descriptor + 1);
            equal("stack retained distributed settings pointer", read(destination + 0x48, 4), read(settings + 6, 4));
            int type = BUFFER, result = BUFFER + 16;
            write(type, 1, 0xa5);
            callUntil(0x48204, 0x481d4, type, result);
            resumeUntil(0x4d964);
            aesBlocks(2);
            resumeUntil(RETURN);
            equal("provisioned commissioning record", reg("r0"), 0);
            equal("loaded record type", read(type, 1), 0);
            if (!Arrays.equals(cpu.readMemory(toAddr(result), 16), derived))
                throw new IllegalStateException("standalone load disagrees with initialization");
            provisioned = false;
            write(type, 1, 0xa5);
            equal("erased commissioning record", call(0x48204, type, result), 0x10);
            equal("missing record preserves type", read(type, 1), 0xa5);
            if (!Arrays.equals(cpu.readMemory(toAddr(result), 16), derived))
                throw new IllegalStateException("missing record changed output");
            println("PASS factory seven-day application deadline");
        } finally { cpu.dispose(); }
    }
}
