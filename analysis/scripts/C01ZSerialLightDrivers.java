// Exercise factory light-output selectors with synthetic driver configurations.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZSerialLightDrivers extends C01ZEndpointFixture {
    private static final int CONFIG = BUFFER + 0x100, LATCH = 0x80058b;
    private static final int[] RENDER = {0,0x13d44,0x140bc,0x1432c,0x1432c,0x13340,0x137bc,0x146d8,0x146d8};

    private void initialize(int mode) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        write(0x842774, 1, 0x15); // ZT3L pin map. PB4 carries data and PB5 carries clock.
        int[] config;
        if (mode == 1) config = new int[]{4,5,0,1,2,255,0,3,0,0,0,0,0,0,1,0};
        else if (mode == 2) config = new int[]{4,5,0,1,2,3,4,20,30,255,0,0};
        else if (mode == 3 || mode == 4) config = new int[]{mode-3,5,4,5,0,1,2,3,4,4,5,255,0,0,0,0};
        else if (mode == 6) config = new int[]{5,4,5,0,1,2,3,4,10,20,30,40,50,255,0,0};
        else config = new int[]{5,4,5,0,1,2,3,4,4,5,255,0};
        write(CONFIG, 1, mode);
        for (int i = 0; i < config.length; i++) write(CONFIG + 4 + i, 1, config[i]);
        equal("mode " + mode + " initialized", call(0x12e84, CONFIG), 0);
        equal("selected driver", read(0x8439a3, 1), mode);
        equal("two outputs start high", read(LATCH, 1) & 0x30, 0x30);
    }

    private String render(int mode, int... levels) throws Exception {
        callUntil(0x12f1c, RENDER[mode], levels);
        int last = read(LATCH, 1);
        StringBuilder edges = new StringBuilder();
        for (int step = 0; step < 300000; step++) {
            int pc = reg("pc");
            if (pc == RETURN) {
                equal("render returned success for mode " + mode, reg("r0"), 0);
                return edges.toString();
            }
            if (pc == 0x12c28) {
                super.resumeUntil(reg("lr") & ~1);
                int next = read(LATCH, 1);
                if ((last & 32) == 0 && (next & 32) != 0) edges.append((next & 16) == 0 ? '0' : '1');
                last = next;
            } else if (pc >= 0x9970 && pc <= 0x997c && (pc & 3) == 0) {
                super.resumeUntil(reg("lr") & ~1);
            } else if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        }
        throw new IllegalStateException("step limit at " + cpu.getExecutionAddress());
    }

    // Reference encoder for the identity channel mapping used above.
    private String expectedEdges(int mode, int[] levels, boolean first) {
        boolean dark = true;
        for (int level : levels) if (level != 0) dark = false;
        int[] header;
        switch (mode) {
            case 1: header = new int[]{0,0,0,0,0,0,1}; break;
            case 2:
                boolean whiteBank = levels[0] == 0 && levels[1] == 0 && levels[2] == 0;
                header = new int[]{0xc0,0x24,whiteBank ? 0x80 : 0};
                break;
            case 3: case 4: header = new int[]{0xc0,0x45,0}; break;
            case 5: header = new int[]{dark ? 0x80 : 0xb0,0x45}; break;
            case 6: header = first ? new int[]{0x90,0x1f,10,20,30,40,50} : new int[]{0x96}; break;
            case 7: case 8: header = new int[]{dark ? 0xc0 : 0xd8,0x45}; break;
            default: throw new IllegalArgumentException("unknown output mode " + mode);
        }
        StringBuilder bits = new StringBuilder();
        for (int value : header) appendByte(bits, mode, value);
        int channels = mode == 1 ? 3 : 5;
        for (int channel = 0; channel < channels; channel++) {
            int value = levels[channel] * (mode < 5 ? 255 : 1023) / 1000;
            if (mode < 5) appendByte(bits, mode, value);
            else if (mode < 7) {
                appendByte(bits, mode, value & 31);
                appendByte(bits, mode, value >> 5);
            } else {
                appendByte(bits, mode, value >> 8);
                appendByte(bits, mode, value & 255);
            }
        }
        return bits.append(mode == 1 ? '1' : '0').toString();
    }

    private void appendByte(StringBuilder bits, int mode, int value) {
        for (int bit = 7; bit >= 0; bit--) bits.append((value >> bit) & 1);
        if (mode != 1) bits.append(value & 1);
    }

    private void verifyOffPredicate() throws Exception {
        int channels = CONFIG + 0x40;
        for (int i = 0; i < 5; i++) write(channels + 2*i, 2, 0);
        write(0x847b28, 1, 0);
        equal("all channels zero and light off", call(0x145e4, channels), 1);
        for (int i = 0; i < 5; i++) {
            write(channels + 2*i, 2, 1);
            equal("nonzero channel " + i, call(0x145e4, channels), 0);
            write(channels + 2*i, 2, 0);
        }
        write(0x847b28, 1, 1);
        equal("all channels zero and light on", call(0x145e4, channels), 0);
    }

    @Override public void run() throws Exception {
        int[][] vectors = {{1000,500,250,0,0},{1000,500,250,0,0},{0,0,0,750,1000},{0,0,0,0,0}};
        try {
            for (int mode = 1; mode <= 8; mode++) {
                initialize(mode);
                for (int n = 0; n < vectors.length; n++) {
                    String observed = render(mode, vectors[n]);
                    String expected = expectedEdges(mode, vectors[n], n == 0);
                    if (!expected.equals(observed))
                        throw new IllegalStateException("Mode " + mode + ", vector " + n
                            + " expected " + expected + ", observed " + observed);
                }
            }
            verifyOffPredicate();
            println("PASS factory serial light output");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
