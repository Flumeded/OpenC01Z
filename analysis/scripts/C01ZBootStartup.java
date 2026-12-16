// Trace the generic factory loader from the reset vector through the first image handoff.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZBootStartup extends C01ZEndpointFixture {
    private static final int APP = 0x8000, RAM = 0x840000, LENGTH = 0x5000;
    private static final int[] ANALOG_ADDRESS = {0x82, 0x34, 0x0b, 0x8c, 0x27, 0x28, 0x29, 0x2a};
    private static final int[] ANALOG_VALUE = {0x64, 0x80, 0x3b, 2, 0, 0, 0, 0};

    private void boot(boolean factoryMarker, int multiplier) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            cpu.writeRegister("pc", 0);
            if (!factoryMarker) write(APP + 8, 1, 0);
            equal("first application marker", read(APP + 8, 1), factoryMarker ? 0x4b : 0);
            write(0x847294, 4, multiplier);
            write(0x800620, 4, 0x100001);
            write(RAM, 4, 0xdeadbeef);
            write(RAM + LENGTH, 4, 0x13572468);
            int digital = 0, analog = 0, pages = 0, records = 0;
            int end = factoryMarker ? 0x67ea : 0xa000;
            for (int steps = 0; steps < 50000; steps++) {
                int pc = reg("pc");
                if (pc == end) {
                    equal("record count", records, 1);
                    equal("application pages", pages, factoryMarker ? 80 : 1);
                    equal("end guard", read(RAM + LENGTH, 4), 0x13572468);
                    if (factoryMarker) {
                        if (!Arrays.equals(cpu.readMemory(toAddr(APP), LENGTH),
                                           cpu.readMemory(toAddr(RAM), LENGTH)))
                            throw new IllegalStateException("factory RAM image differs from flash");
                        equal("handoff register write", read(0x800602, 1), 0x88);
                    } else {
                        equal("RAM entry before fallback branch", read(RAM, 4), 0xdeadbeef);
                    }
                    return;
                }
                switch (pc) {
                case 0x6638:
                    equal("reset vector watchdog preset", read(0x800620, 4), 0x816e40);
                    break;
                case 0x94: case 0x9c:
                    // The processor module leaves the two execution-mode changes unimplemented.
                    // Both subsequent factory stack-pointer loads still execute.
                    cpu.writeRegister("pc", pc + 2);
                    continue;
                case 0x68b8:
                    equal("command table", reg("r0"), 0x69a4);
                    equal("record count passed to interpreter", reg("r1"), 23);
                    break;
                case 0x690e:
                    int offset = digital < 6 ? 0x60 + digital : 0xc40 + digital - 6;
                    equal("digital store address", reg("r3"), 0x1000000 + offset);
                    equal("digital store value", reg("r1"), digital < 3 ? 0 : digital < 6 ? 255 : 4);
                    digital++;
                    break;
                case 0x65cc:
                    equal("analog register", reg("r0"), ANALOG_ADDRESS[analog]);
                    equal("analog byte", reg("r1"), ANALOG_VALUE[analog++]);
                    break;
                case 0x6000: case 0x6014: case 0x6118: case 0x614c:
                    throw new IllegalStateException("unexpected startup call at " + Integer.toHexString(pc));
                case 0x61a8:
                    int address = reg("r0"), size = reg("r1"), destination = reg("r2");
                    if (records == 0) {
                        equal("startup digital stores", digital, 15);
                        equal("startup analog writes", analog, 8);
                        equal("clock select", read(0x800066, 1), 0x20);
                        int threshold = (3000 * multiplier) >>> 18;
                        equal("watchdog capture", read(0x847298, 2), threshold);
                        equal("enabled timer and watchdog", read(0x800620, 4), 0x800040 | (threshold << 9));
                        equal("record address", address, 0xf7000);
                        equal("record size", size, 12);
                        equal("record buffer", destination, 0x847100);
                        byte[] erased = new byte[size];
                        Arrays.fill(erased, (byte)0xff);
                        cpu.writeMemory(toAddr(destination), erased);
                        records++;
                    } else {
                        equal("sequential flash address", address, APP + pages * 256);
                        equal("page size", size, 256);
                        cpu.writeMemory(toAddr(destination), cpu.readMemory(toAddr(address), size));
                        pages++;
                    }
                    cpu.writeRegister("pc", reg("lr"));
                    continue;
                }
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
            }
            throw new IllegalStateException("step limit at " + cpu.getExecutionAddress());
        } finally {
            cpu.dispose();
        }
    }

    // Execute states 2 through 4 against scratch flash and check its complete contents.
    private void installStagedImage(byte[] staged, int length) throws Exception {
        int sectors = (length + 4095) / 4096;
        byte[] destination = new byte[sectors * 4096];
        byte[] savedRecord = new byte[12];
        int erases = 0, pages = 0, recordErases = 0, recordWrites = 0;
        for (int steps = 0; steps < 10000; steps++) {
            int pc = reg("pc");
            if (pc == 0x67a6) {
                equal("destination sectors erased", erases, sectors);
                equal("destination pages written", pages, staged.length / 256);
                equal("two record sector erases", recordErases, 2);
                equal("two record writes", recordWrites, 2);
                for (int i = 0; i < destination.length; i++)
                    equal("installed byte", destination[i] & 255, i < staged.length ? staged[i] & 255 : 255);
                return;
            }
            int address = reg("r0");
            if (pc == 0x6118) {
                if (address == 0xf7000) {
                    Arrays.fill(savedRecord, (byte)0xff);
                    recordErases++;
                } else {
                    equal("next application sector", address, APP + 4096 * erases);
                    Arrays.fill(destination, erases * 4096, (erases + 1) * 4096, (byte)0xff);
                    erases++;
                }
            } else if (pc == 0x614c) {
                byte[] data = cpu.readMemory(toAddr(reg("r2")), reg("r1"));
                if (address == 0xf7000) {
                    equal("record size on restart", data.length, 12);
                    int state = 3 + recordWrites;
                    equal("record state", read(reg("r2") + 8, 1), state);
                    equal("record points to staged slot", read(reg("r2") + 4, 4), 0x70000);
                    equal("record checksum", read(reg("r2"), 4), 0x70000 + state);
                    equal("record sector erased before write", recordErases, recordWrites + 1);
                    for (int i = 0; i < data.length; i++) savedRecord[i] &= data[i];
                    equal("persisted progress state", savedRecord[8], state);
                    recordWrites++;
                } else {
                    equal("page write address", address, APP + pages * 256);
                    equal("one full page", data.length, 256);
                    for (int i = 0; i < data.length; i++) destination[pages * 256 + i] &= data[i];
                    pages++;
                }
            } else if (pc == 0x61a8) {
                equal("next staged read", address, 0x70000 + pages * 256);
                equal("one staged page", reg("r1"), 256);
                cpu.writeMemory(toAddr(reg("r2")), Arrays.copyOfRange(staged, pages * 256, (pages + 1) * 256));
            } else {
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
                continue;
            }
            cpu.writeRegister("pc", reg("lr"));
        }
        throw new IllegalStateException("loader did not finish the staged copy");
    }

    // Begin at the same boot-record fetch reached from the reset vector above.
    private void stagedRecord(boolean validChecksum, boolean erasedPage, int length) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            callUntil(0x6672, 0x61a8);
            equal("OTA record address", reg("r0"), 0xf7000);
            equal("OTA record length", reg("r1"), 12);
            int record = reg("r2");
            write(record, 4, validChecksum ? 0x70001 : 0x70000);
            write(record + 4, 4, 0x70000);
            write(record + 8, 1, 1);
            cpu.writeRegister("pc", reg("lr"));
            resumeUntil(0x61a8);
            equal("first source page", reg("r0"), validChecksum ? 0x70000 : APP);
            equal("first page length", reg("r1"), 256);
            if (!validChecksum) {
                equal("incomplete record selects existing application", read(record + 8, 1), 0);
                return;
            }
            byte[] page = new byte[256];
            Arrays.fill(page, (byte)0xff);
            int dest = reg("r2");
            cpu.writeMemory(toAddr(dest), page);
            byte[] staged = new byte[(length + 255) & ~255];
            Arrays.fill(staged, (byte)0xff);
            if (!erasedPage) {
                for (int i = 0; i < length; i++) staged[i] = (byte)(i * 17 + i / 256);
                cpu.writeMemory(toAddr(dest), Arrays.copyOf(staged, 256));
                write(dest + 8, 1, 0x4b);
                write(dest + 24, 4, length);
                System.arraycopy(cpu.readMemory(toAddr(dest), 256), 0, staged, 0, 256);
            }
            cpu.writeRegister("pc", reg("lr"));
            if (erasedPage) {
                resumeUntil(0x61a8);
                equal("erased staged page selects existing application", reg("r0"), APP);
                equal("reset state", read(record + 8, 1), 0);
            } else {
                resumeUntil(0x671a);
                equal("next loader state", read(record + 8, 1), 2);
                equal("image length rounded to full page", read(reg("r8"), 4), (length + 255) & ~255);
                installStagedImage(staged, length);
            }
        } finally { cpu.dispose(); }
    }

    private void wakePins() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            for (int port = 0; port < 4; ++port) {
                for (int bit = 0; bit < 8; ++bit) {
                    int mask = 1 << bit;
                    for (int high = 0; high <= 1; ++high) {
                        for (int enabled = 0; enabled <= 1; ++enabled) {
                            callUntil(0x6524, 0x658c, (port << 8) | mask, high, enabled);
                            checkWakeRegister(0x21 + port, 0xa5, mask, high == 0);
                            resumeUntil(0x658c);
                            checkWakeRegister(0x27 + port, 0x5a, mask, enabled != 0);
                            resumeUntil(RETURN);
                        }
                    }
                }
            }
        } finally { cpu.dispose(); }
    }

    private void checkWakeRegister(int address, int initial, int mask, boolean set) throws Exception {
        equal("wake register read", reg("r0"), address);
        cpu.writeRegister("r0", initial);
        cpu.writeRegister("pc", reg("lr"));
        resumeUntil(0x65cc);
        equal("wake register write", reg("r0"), address);
        equal("wake register bits", reg("r1"), set ? initial | mask : initial & ~mask);
        cpu.writeRegister("pc", reg("lr"));
    }

    @Override public void run() throws Exception {
        wakePins();
        boot(true, 16000);
        boot(false, 24000);
        stagedRecord(true, false, 256);
        stagedRecord(true, false, 257);
        stagedRecord(true, false, 4097);
        stagedRecord(true, true, 0);
        stagedRecord(false, false, 257);
        println("PASS factory boot startup");
    }
}
