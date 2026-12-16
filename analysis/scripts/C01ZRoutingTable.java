// Exercise the unmodified factory routing functions using synthetic entries in emulator RAM.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import ghidra.app.script.GhidraScript;
import java.util.Arrays;

public class C01ZRoutingTable extends GhidraScript {
    private static final int TABLE = 0x84c3b8, SIZE = 0x84348a;
    private static final int ARG = 0x880200, RETURN = 0x880010, STACK = 0x88ff00;
    private static final int DST = 0x1234, HOP = 0x5678;
    private EmulatorHelper cpu;
    private int[] outgoing;
    private int neighbourCalls;

    private void write(int pos, int size, int value) {
        cpu.writeMemoryValue(toAddr(pos), size, value);
    }

    private byte[] read(int pos, int size) {
        return size == 0 ? new byte[0] : cpu.readMemory(toAddr(pos), size);
    }

    private void require(boolean pass, String label) {
        if (!pass) throw new IllegalStateException(label);
    }

    private int call(int pc, int arg) throws Exception {
        cpu.writeRegister("sp", STACK);
        cpu.writeRegister("lr", RETURN);
        cpu.writeRegister("r0", arg);
        cpu.writeRegister("pc", pc);
        for (int i = 0; i < 10000; ++i) {
            if (cpu.getExecutionAddress().getOffset() == RETURN)
                return cpu.readRegister("r0").intValue();
            // Only full-table allocation fixtures substitute the nested neighbour lookup.
            if (cpu.getExecutionAddress().getOffset() == 0x540d8 && outgoing != null) {
                int dest = cpu.readRegister("r0").intValue();
                int metric = outgoing[dest - 0x100];
                ++neighbourCalls;
                write(ARG + 0x100 + 39, 1, Math.max(metric, 0));
                cpu.writeRegister("r0", metric < 0 ? 0 : ARG + 0x100);
                cpu.writeRegister("pc", cpu.readRegister("lr"));
                continue;
            }
            if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        }
        throw new IllegalStateException("step limit at " + cpu.getExecutionAddress());
    }

    private void entry(int slot, int dest, int hop, int state, int flags, int age) {
        int p = TABLE + 8 * slot;
        write(p, 2, dest);
        write(p + 2, 2, hop);
        write(p + 4, 1, state);
        write(p + 5, 1, flags);
        write(p + 6, 1, 0x36);
        write(p + 7, 1, age);
    }

    private void lookups() throws Exception {
        write(SIZE, 2, 2);
        write(ARG, 2, DST);
        for (int state = 0; state <= 4; ++state) {
            entry(0, 5, 6, 3, 0, 5);
            entry(1, DST, HOP, state, 0, 5);
            require(call(0x571a0, 0) == (state == 0 ? 1 : 0), "count");
            require(call(0x571d8, DST) == (state == 0 ? TABLE + 8 : 0), "active destination");
            require(call(0x57228, HOP) == (state == 0 ? TABLE + 8 : 0), "active next hop");
            require(call(0x572e0, DST) == TABLE + 8, "destination in any state");
            int eligible = state == 0 || state == 1 || state == 4 ? TABLE + 8 : 0;
            require(call(0x57278, HOP) == eligible && call(0x57278, DST) == eligible, "either address");
            boolean usable = state == 0 || state == 4;
            require(call(0x57448, ARG) == (usable ? TABLE + 8 : 0), "lookup result");
            require(read(TABLE + 12, 1)[0] == (usable ? 0 : state), "lookup state");
        }
        entry(1, DST, 0xfffe, 4, 0, 5);
        require(call(0x57448, ARG) == 0 && read(TABLE + 12, 1)[0] == 4, "unknown next hop");
        entry(0, DST, HOP, 3, 0, 5);
        entry(1, DST, HOP, 0, 0, 5);
        require(call(0x57448, ARG) == 0, "first duplicate destination wins");
        write(SIZE, 2, 0);
        require(call(0x57448, ARG) == 0 && call(0x571a0, 0) == 0, "empty table");
    }

    private void periodic() throws Exception {
        write(SIZE, 2, 5);
        entry(0, DST, HOP, 0, 0, 253);
        entry(1, DST, HOP, 0, 2, 7);
        entry(2, DST, HOP, 1, 0, 8);
        entry(3, DST, HOP, 3, 0, 9);
        entry(4, DST, HOP, 4, 0, 10);
        byte[] expected = read(TABLE, 40);
        for (int age : new int[]{254, 255, 255}) {
            call(0x57834, 0);
            expected[7] = (byte)age;
            require(Arrays.equals(expected, read(TABLE, 40)), "aging pass " + age);
        }
    }

    private void clearAndReset() throws Exception {
        byte[] empty = {(byte)254, (byte)255, (byte)254, (byte)255, 3, 0, 0, 0};
        write(SIZE, 2, 3);
        entry(0, DST, HOP, 4, 0x7f, 7);
        entry(1, 3, DST, 0, 0x3f, 8);
        entry(2, 4, 5, 0, 0x3f, 9);
        byte[] third = read(TABLE + 16, 8);
        call(0x574c8, DST);
        require(Arrays.equals(empty, read(TABLE, 8)) && Arrays.equals(empty, read(TABLE + 8, 8)), "delete matches");
        require(Arrays.equals(third, read(TABLE + 16, 8)), "delete preserves unrelated entry");
        entry(3, 9, 4, 0, 0xff, 0x4e);
        byte[] guard = read(TABLE + 24, 8);
        call(0x57198, 0);
        for (int i = 0; i < 3; ++i) require(Arrays.equals(empty, read(TABLE + i * 8, 8)), "reset");
        require(Arrays.equals(guard, read(TABLE + 24, 8)), "reset respects size");
        for (int flags = 0; flags < 8; ++flags) {
            entry(1, DST, HOP, 0, flags, 12);
            call(0x576cc, DST);
            int wanted = (flags & 1) == 0 ? flags & ~4 : flags;
            require(read(TABLE + 13, 1)[0] == wanted, "record-required flags");
        }
    }

    private void allocate(int[] states, int[] ages, int[] metrics, int expected, int calls)
            throws Exception {
        int count = states.length;
        write(SIZE, 2, count);
        for (int i = 0; i < count; ++i) entry(i, 0x100 + i, HOP, states[i], 0x3f, ages[i]);
        byte[] expectedTable = read(TABLE, count * 8);
        if (expected >= 0) {
            byte[] created = {0x34, 0x12, (byte)254, (byte)255, 1, 0, 0, 0};
            System.arraycopy(created, 0, expectedTable, expected * 8, 8);
        }
        outgoing = metrics;
        neighbourCalls = 0;
        int result = call(0x57334, DST);
        outgoing = null;
        require(result == (expected < 0 ? 0 : TABLE + expected * 8), "allocated slot");
        require(neighbourCalls == calls, "neighbour lookup count");
        require(Arrays.equals(expectedTable, read(TABLE, expectedTable.length)), "allocation changes");
    }

    private void allocation() throws Exception {
        allocate(new int[]{}, new int[]{}, new int[]{}, -1, 0);
        allocate(new int[]{0, 3, 2}, new int[]{9, 1, 2}, new int[]{}, 1, 0);
        allocate(new int[]{2, 3}, new int[]{1, 9}, new int[]{}, 0, 0);
        allocate(new int[]{0, 0, 0}, new int[]{12, 2, 1}, new int[]{0, 4, 1}, 1, 2);
        allocate(new int[]{0, 1, 4}, new int[]{2, 9, 9}, new int[]{-1, 5, 6}, 1, 3);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            require(read(SIZE, 2)[0] == 48 && read(SIZE, 2)[1] == 0, "factory default table capacity");
            require(read(0x84348c, 1)[0] == 5, "factory outgoing threshold");
            allocation();
            lookups();
            periodic();
            clearAndReset();
            println("PASS factory routing table");
        } finally {
            cpu.dispose();
        }
    }
}
