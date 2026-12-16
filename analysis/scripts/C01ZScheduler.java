// Replay factory light timer registration through both scheduler layers.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import ghidra.app.script.GhidraScript;

public class C01ZScheduler extends GhidraScript {
    private static final int TICKS = 0x800740, IRQ = 0x800643, MILLIS = 0x845144;
    private static final int ACTIVE = 0x845104, RECORD = 0x845250, HANDLE = 0x845148;
    private static final int HEAD = 0x8477fc, NEAREST = 0x847800, COUNT = 0x848008;
    private static final int NODE = 0x84800c, CALLBACK = 0x16bbc, FLAG = 0x843c08;
    private static final int PUMP = 0x2b53c, RETURN = 0x880010;
    private EmulatorHelper cpu;
    private int lastSlot, fired;

    private void write(int address, int size, int value) {
        cpu.writeMemoryValue(toAddr(address), size, value);
    }

    private int read(int address, int size) {
        int value = 0;
        byte[] bytes = cpu.readMemory(toAddr(address), size);
        for (int i = 0; i < size; i++) value |= (bytes[i] & 255) << (8 * i);
        return value;
    }

    private void check(String label, int value, int expected) {
        if (value != expected)
            throw new IllegalStateException(label + ": " + value + " expected " + expected);
    }

    private int reg(String name) { return cpu.readRegister(name).intValue(); }

    private int call(int address, int... args) throws Exception {
        cpu.writeRegister("sp", 0x88ff00);
        cpu.writeRegister("lr", RETURN);
        cpu.writeRegister("pc", address);
        for (int i = 0; i < args.length; i++) cpu.writeRegister("r" + i, args[i]);
        for (int i = 0; i < 100000; i++) {
            int pc = (int)cpu.getExecutionAddress().getOffset();
            if (pc == RETURN) return reg("r0");
            if (pc == CALLBACK) {
                lastSlot = reg("r0");
                check("slot cleared before callback", read(ACTIVE + lastSlot, 1), 0);
                check("IRQ state restored before callback", read(IRQ, 1), 1);
                fired++;
            }
            if (pc == 0x9978 || pc == 0x997c) {
                int a = reg("r0"), b = reg("r1");
                cpu.writeRegister("r0", pc == 0x9978 ? Integer.remainderUnsigned(a, b)
                                                     : Integer.divideUnsigned(a, b));
                cpu.writeRegister("pc", reg("lr"));
            } else if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        }
        throw new IllegalStateException("step limit at " + cpu.getExecutionAddress());
    }

    private void pumpAt(int ticks) throws Exception {
        write(TICKS, 4, ticks);
        call(PUMP);
    }

    private void lightSlots() throws Exception {
        check("stock slot count", read(0x84331c, 1), 64);
        check("stock event pool", read(0x84348d, 1), 24);
        check("ticks per microsecond", read(0x8434c8, 1), 16);
        check("missing callback", call(0x14b14, 0, 5, 0), 1);
        check("no wake for invalid request", read(HANDLE, 4), 0);
        check("arm fade slot", call(0x14b14, 0, 5, CALLBACK | 1), 0);
        check("slot zero translated", read(RECORD + 35 * 8 + 4, 4), 5);
        check("initial wake", read(NODE + 4, 4), 16);
        call(0x14b14, 10, 5, CALLBACK | 1);
        check("second slot active", call(0x12e70, 10), 1);
        check("only one queue node", read(COUNT, 4), 1);
        check("shared handle", read(HANDLE, 4), NODE);
        pumpAt(15);
        check("early pump keeps original deadline", read(NODE + 4, 4), 16);
        pumpAt(16);
        check("wake rescheduled for five milliseconds", read(NODE + 4, 4), 80016);
        pumpAt(80015);
        check("no early light callback", fired, 0);
        pumpAt(80016);
        check("one callback per wake", fired, 1);
        check("equal deadlines prefer higher slot", lastSlot, 45);
        check("factory callback ran", read(FLAG, 1), 1);
        check("millisecond clock", read(MILLIS, 4), 5);
        pumpAt(80032);
        check("other callback", lastSlot, 35);
        check("both ran", fired, 2);
        pumpAt(80048);
        check("last handle cleared", read(HANDLE, 4), 0);
        check("empty queue", read(HEAD, 4), 0);
        check("nearest pointer cleared", read(NEAREST, 4), 0);
        check("node freed", read(COUNT, 4), 0);
    }

    private void cancelAndRearm() throws Exception {
        call(0x14b14, 0, 20, CALLBACK | 1);
        call(0x14b28, 0);
        check("cancel status", call(0x12e70, 0), 0);
        check("callback retained", read(RECORD + 35 * 8, 4), CALLBACK | 1);
        call(0x20c7c, 35, 0);
        check("zero rearm gets one millisecond", read(RECORD + 35 * 8 + 4, 4), 6);
        call(0x20be8, 64, 1, CALLBACK | 1);
        check("no second node", read(COUNT, 4), 1);
        pumpAt(96048);
        check("rearmed callback", fired, 3);
        pumpAt(96064);
        check("empty again", read(COUNT, 4), 0);
    }

    private void wrappedClock() throws Exception {
        write(0x8450fc, 4, -8000);
        write(0x845454, 4, 0);
        write(MILLIS, 4, -1);
        write(TICKS, 4, 7999);
        check("wrapped hardware tick below ms", call(0x20bd8), -1);
        write(TICKS, 4, 8000);
        check("hardware and millisecond wrap", call(0x20bd8), 0);
        check("no remainder", read(0x845454, 4), 0);
    }

    private void fullPool() throws Exception {
        final int savedHandle = 0x880080;
        for (int i = 0; i < 24; i++) {
            int node = call(0x2b3cc, CALLBACK | 1, 0, 1000000);
            check("pool entry " + i, node, NODE + i * 24);
        }
        check("all entries allocated", read(COUNT, 4), 24);
        check("light arm return at capacity", call(0x14b14, 0, 0, CALLBACK | 1), 0);
        check("slot marked active at capacity", call(0x12e70, 0), 1);
        check("wake allocation failed", read(HANDLE, 4), 0);
        check("event error record", read(0x8477dc, 2), 0x115);
        pumpAt(8016);
        check("no dispatch", fired, 3);
        write(savedHandle, 4, NODE);
        check("release one entry", call(0x2b4bc, savedHandle), 0);
        check("released handle cleared", read(savedHandle, 4), 0);
        check("no wake created by free", read(HANDLE, 4), 0);
        call(0x14b14, 10, 1, CALLBACK | 1);
        check("next arm creates wake", read(HANDLE, 4), NODE);
        pumpAt(8032);
        check("previously pending callback", fired, 4);
        check("previously pending slot", lastSlot, 35);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            write(IRQ, 1, 1);
            lightSlots();
            cancelAndRearm();
            wrappedClock();
            fullPool();
            println("PASS factory scheduler");
        } finally { cpu.dispose(); }
    }
}
