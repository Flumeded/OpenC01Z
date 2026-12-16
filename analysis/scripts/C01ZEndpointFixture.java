// Shared factory registration, emulated SRAM, divider, temporary heap and NV store.
import ghidra.app.emulator.EmulatorHelper;
import ghidra.app.script.GhidraScript;
import java.nio.charset.StandardCharsets;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public abstract class C01ZEndpointFixture extends GhidraScript {
    protected static final int RETURN = 0x880010, STACK = 0x88ff00, BUFFER = 0x880100;
    protected EmulatorHelper cpu;
    private int heap;
    protected byte[] outboundFrame;
    protected int outboundCluster;
    protected final Map<Integer, byte[]> nv = new HashMap<>();

    // Stand-in for the configuration-sector flash driver. No device data is loaded.
    private final byte[] settingsSector = new byte[4096];
    { Arrays.fill(settingsSector, (byte)0xff); }

    protected void equal(String name, int actual, int expected) {
        if (actual != expected)
            throw new IllegalStateException(name + ": got " + actual + ", expected " + expected);
    }
    protected int reg(String name) { return cpu.readRegister(name).intValue(); }
    protected void write(int address, int size, int value) {
        cpu.writeMemoryValue(toAddr(address), size, value);
    }
    protected int read(int address, int size) {
        byte[] bytes = cpu.readMemory(toAddr(address), size);
        int result = 0;
        for (int i = 0; i < size; i++) result |= (bytes[i] & 255) << (8 * i);
        return result;
    }
    protected boolean useFactoryZclTransport() { return false; }
    protected boolean useFactoryNvDriver() { return false; }
    protected boolean useFactoryEventBuffers() { return false; }
    protected boolean useFactoryApplicationHeap() { return false; }
    protected byte[] readFlash(int address, int size) {
        equal("settings read address", address, 0xf9000);
        return Arrays.copyOf(settingsSector, size);
    }
    protected void eraseFlashSector(int address) {
        equal("settings erase address", address, 0xf9000);
        Arrays.fill(settingsSector, (byte)0xff);
    }
    protected void programFlash(int address, byte[] bytes) {
        equal("settings write address", address, 0xf9000);
        for (int i = 0; i < bytes.length; i++) settingsSector[i] &= bytes[i];
    }
    private void finish(int value) {
        cpu.writeRegister("r0", value);
        cpu.writeRegister("pc", reg("lr"));
    }
    protected int mapFixturePeer(int i) throws Exception {
        write(BUFFER, 4, i);
        write(BUFFER + 4, 4, 0x02111111);
        return call(0x4fda0, i, BUFFER, BUFFER + 8);
    }

    protected void fillNeighborTableWithChildren(int count) throws Exception {
        int row = BUFFER + 0x40;
        for (int i = 1; i <= count; i++) {
            equal("mapped child", mapFixturePeer(i), 0);
            write(row + 0x1a, 2, read(BUFFER + 8, 2));
            write(row + 0x22, 1, 0x13); // Child relationship.
            write(row + 0x26, 1, 200);
            if (call(0x545a4, row, 0) == 0) throw new IllegalStateException("missing child row");
        }
        equal("occupied neighbor slots", read(0x849661, 1), count);
    }

    // Execute factory code between AES hardware requests, modeling one peripheral block at a time.
    protected void aesBlocks(int rounds) throws Exception {
        Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
        for (int i = 0; i < rounds; i++) {
            resumeUntil(0x314ec);
            byte[] key = cpu.readMemory(toAddr(reg("r0")), 16);
            byte[] block = cpu.readMemory(toAddr(reg("r1")), 16);
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            cpu.writeMemory(toAddr(reg("r2")), aes.doFinal(block));
            cpu.writeRegister("r0", 0);
            cpu.writeRegister("pc", reg("lr"));
        }
    }

    protected void callUntil(int address, int end, int... args) throws Exception {
        cpu.writeRegister("sp", STACK);
        cpu.writeRegister("lr", RETURN);
        cpu.writeRegister("pc", address);
        for (int i = 0; i < args.length; i++) {
            if (i < 4) cpu.writeRegister("r" + i, args[i]);
            else write(STACK + 4 * (i - 4), 4, args[i]);
        }
        resumeUntil(end);
    }
    protected void resumeUntil(int end) throws Exception {
        for (int i = 0; i < 500000; i++) {
            int pc = (int)cpu.getExecutionAddress().getOffset();
            if (pc == end) return;
            boolean eventBuffer = pc == 0x310bc || pc == 0x311b0;
            boolean appHeap = pc == 0x27390 || pc == 0x274a4 || pc == 0x24f94 || pc == 0x24fa0;
            if ((eventBuffer && useFactoryEventBuffers()) || (appHeap && useFactoryApplicationHeap())) {
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
                continue;
            }
            switch (pc) {
            case 0x11ce: // Advance the 16 MHz peripheral clock across the stock busy wait.
                equal("busy-wait clock register", reg("r2"), 0x800740);
                write(0x800740, 4, reg("r1") + reg("r0") + 1);
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
                break;
            case 0x27390: case 0x310bc: case 0x24f94: // Temporary system heap, distinct from the original endpoint arena.
                int ptr = heap;
                heap += (reg("r0") + 3) & ~3;
                if (heap > 0x87ff00) throw new IllegalStateException("fixture heap exhausted");
                finish(ptr);
                break;
            case 0x274a4: case 0x311b0: case 0x24fa0:
                finish(0);
                break;
            case 0x9970: case 0x9974: case 0x9978: case 0x997c: // Integer divider peripheral.
                int a = reg("r0"), b = reg("r1");
                if (b == 0) throw new IllegalStateException("zero divisor at caller " + Integer.toHexString(reg("lr")));
                if (pc == 0x9970) finish(a % b);
                else if (pc == 0x9974) finish(a / b);
                else if (pc == 0x9978) finish(Integer.remainderUnsigned(a, b));
                else finish(Integer.divideUnsigned(a, b));
                break;
            case 0x2bcb4: // Flash erase driver called by the application configuration writer.
                eraseFlashSector(reg("r0"));
                finish(0);
                break;
            case 0x2bc50: case 0x2bca0:
                int size = reg("r1"), ram = reg("r2");
                if (size < 0 || size > settingsSector.length)
                    throw new IllegalStateException("settings transfer length " + size);
                if (pc == 0x2bca0) {
                    cpu.writeMemory(toAddr(ram), readFlash(reg("r0"), size));
                } else {
                    programFlash(reg("r0"), cpu.readMemory(toAddr(ram), size));
                }
                finish(0);
                break;
            case 0x2da80: // Most endpoint cases capture outgoing frames before transport.
                if (useFactoryZclTransport()) {
                    if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
                    break;
                }
                outboundCluster = reg("r2");
                outboundFrame = cpu.readMemory(toAddr(read(reg("sp"), 4)), reg("r3"));
                finish(0);
                break;
            case 0x2ca8c: case 0x2c694: // Model persisted records by namespace and ID.
                if (useFactoryNvDriver()) {
                    if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
                    break;
                }
                equal("NV enable argument", reg("r0"), 1);
                int id = reg("r1") * 256 + reg("r2"), len = reg("r3"), buffer = read(reg("sp"), 4);
                if (pc == 0x2c694) {
                    nv.put(id, cpu.readMemory(toAddr(buffer), len));
                    finish(0);
                } else {
                    byte[] record = nv.get(id);
                    if (record != null) {
                        equal("NV read length", record.length, len);
                        cpu.writeMemory(toAddr(buffer), record);
                    }
                    finish(record == null ? 1 : 0);
                }
                break;
            default:
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
            }
        }
        throw new IllegalStateException("step limit at " + cpu.getExecutionAddress());
    }
    protected int call(int address, int... args) throws Exception {
        callUntil(address, RETURN, args);
        return reg("r0");
    }
    protected void startup(String mode, int selector) throws Exception {
        heap = 0x860000;
        write(0x843fdd, 1, 1);
        cpu.writeMemory(toAddr(0x843f5b), (mode + "\0").getBytes(StandardCharsets.US_ASCII));
        equal("profile lookup", call(0x1dc58), selector);
        // Start immediately after the board configuration loader, before the profile selector.
        // The profile selector, endpoint compiler and stored attribute handling all execute.
        callUntil(0x1225a, 0x1227a);
        equal("saved selector", read(0x8437a7, 1), selector);
        equal("endpoint count", read(0x847da6, 1), 2);
        // The caller enables the Identify server immediately after building the endpoints.
        callUntil(0x109a0, 0x109a4);
    }
    protected int stackAttribute(int cluster, int attribute, int size) throws Exception {
        equal("stack read", call(0x3cb30, 1, cluster, attribute, BUFFER + 16, BUFFER), 0);
        equal("stack width", read(BUFFER + 16, 2), size);
        return read(BUFFER, size);
    }
}
