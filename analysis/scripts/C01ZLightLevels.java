// Factory level conversion, reporting and single-channel PWM output.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import ghidra.app.script.GhidraScript;

public class C01ZLightLevels extends GhidraScript {
    private static final int STACK = 0x88ff00, RETURN = 0x880010;
    private static final int STATE = 0x847b28, PWM = 0x8007a4;
    private EmulatorHelper cpu;
    private boolean timerFixture;
    private int timerRequests;
    private boolean commandFixture;
    private int currentLevelWrite;

    private boolean commandSideEffect(int pc) {
        switch (pc) {
        case 0x20804:
            if (reg("r0") == 1 && reg("r1") == 8 && reg("r2") == 0)
                currentLevelWrite = read(reg("r3"), 1);
            break;
        case 0xe420: case 0xe490: case 0xe594: case 0xded4: // Reporting side effects.
            break;
        default:
            return false;
        }
        reg("r0", 0);
        reg("pc", reg("lr"));
        return true;
    }

    private void write(int p, int size, int value) {
        cpu.writeMemoryValue(toAddr(p), size, value);
    }

    private int read(int p, int size) {
        byte[] bytes = cpu.readMemory(toAddr(p), size);
        int value = 0;
        for (int i = 0; i < size; ++i) value |= (bytes[i] & 255) << (8 * i);
        return value;
    }

    private void reg(String name, int v) { cpu.writeRegister(name, v); }
    private int reg(String name) { return cpu.readRegister(name).intValue(); }

    private void begin(int pc, int... args) {
        reg("sp", STACK);
        reg("lr", RETURN);
        reg("pc", pc);
        for (int i = 0; i < args.length; ++i) {
            if (i < 4) reg("r" + i, args[i]);
            else write(STACK + 4 * (i - 4), 4, args[i]);
        }
    }

    private void runUntil(int end) throws Exception {
        runUntilEither(end, end);
    }

    private int runUntilEither(int end, int other) throws Exception {
        for (int i = 0; i < 10000; ++i) {
            int pc = (int)cpu.getExecutionAddress().getOffset();
            if (pc == end || pc == other) return pc;
            if (commandFixture && commandSideEffect(pc)) continue;
            if (pc == 0x997c || pc == 0x9974 || pc == 0x9978) {
                // Hardware divider result. Ghidra's flat RAM has no divider peripheral.
                int x = reg("r0"), y = reg("r1");
                int value = pc == 0x9974 ? x / y : pc == 0x9978 ? Integer.remainderUnsigned(x, y)
                                                                : Integer.divideUnsigned(x, y);
                reg("r0", value);
                reg("pc", reg("lr"));
            } else if (timerFixture && (pc == 0x14b28 || pc == 0x14b14)) {
                equal("timer slot", reg("r0"), 0);
                if (pc == 0x14b14) {
                    equal("timer delay", reg("r1"), 5);
                    equal("timer callback", reg("r2"), 0x16385);
                    ++timerRequests;
                }
                reg("r0", 0);
                reg("pc", reg("lr"));
            } else if (!cpu.step(monitor)) {
                throw new IllegalStateException(cpu.getLastError());
            }
        }
        throw new IllegalStateException("step limit at " + cpu.getExecutionAddress());
    }

    private void equal(String label, int got, int expected) {
        if (got != expected)
            throw new IllegalStateException(label + " expected " + expected + ", got " + got);
    }

    private void conversion(int pc, int input, int expected) throws Exception {
        begin(pc, input);
        runUntil(RETURN);
        equal(Integer.toHexString(pc) + " input " + input, reg("r0"), expected);
    }

    private void conversionCases() throws Exception {
        for (int n = 0; n <= 255; ++n) {
            conversion(0xdb04, n, Math.min(360, Math.round(n * (360f / 254f))));
            int scaled = Math.min(1000, Math.round(n * (1000f / 254f)));
            conversion(0xdb48, n, scaled);
            conversion(0xdbfc, n, scaled);
        }
        for (int n = 0; n <= 1000; ++n) {
            int scaled = (int)((double)(n * 0.254f) + 0.5);
            conversion(0xdc40, n, scaled);
            conversion(0xdbc4, n, scaled);
            if (n <= 360) conversion(0xdb8c, n, Math.round(n * (254f / 360f)));
            conversion(0xdcc0, n, Math.round(500f - n * 347 * 0.001f));
        }
        for (int n = 0; n <= 501; ++n)
            conversion(0xdc74, n, Math.round((500 - Math.max(153, Math.min(500, n))) * (1000f / 347f)));
        for (int n : new int[]{1001, 1002, 1003, 1004, 1005, 1006, 1024, 65535}) {
            int raw = (int)((double)(n * 0.254f) + 0.5) & 255;
            conversion(0xdc40, n, raw);
            conversion(0xdbc4, n, Math.min(raw, 254));
            conversion(0xdcc0, n, 153);
            conversion(0xdc74, n, 0);
        }
    }

    private void report(int mode, int primary, int alternate, int expected) throws Exception {
        write(STATE + 1, 1, mode);
        write(STATE + 2, 2, primary);
        write(STATE + 0x18, 2, alternate);
        // Enter after unrelated reporting side effects. r4 holds the state pointer.
        begin(0xe74c);
        reg("r4", STATE);
        runUntil(0x20804);
        equal("endpoint", reg("r0"), 1);
        equal("cluster", reg("r1"), 8);
        equal("attribute", reg("r2"), 0);
        equal("CurrentLevel", read(reg("r3"), 1), expected);
        equal("attribute type", read(reg("sp"), 4), 0x20);
    }

    private void command(int level, int transition, int adjustment, int target, int time) throws Exception {
        write(STATE + 1, 1, 0);
        write(0x843bb8, 2, adjustment);
        begin(0xeed4, 0, level, transition, 0);
        runUntil(0x16f94);
        equal("requested target at setter", reg("r0"), target);
        equal("transition argument", reg("r1"), time);
        write(0x847c3f, 1, 100);
        write(0x847c80, 2, target);
        runUntil(0x0ef7a);
        equal("stored level", read(STATE + 2, 2), target);
        equal("stored value mirror", read(STATE + 0x18, 2), target);
    }

    private void output(int level, int unused, boolean accepted) throws Exception {
        write(PWM, 4, 0x12345678);
        write(0x800790, 2, 0xabcd);
        begin(0x12f1c, unused, 0, 0, level, 0);
        runUntil(RETURN);
        equal("output return", reg("r0"), accepted ? 0 : 1);
        equal("PWM compare and period", read(PWM, 4),
              accepted ? (48000 << 16) | level * 48 : 0x12345678);
        equal("PWM phase", read(0x800790, 2), accepted ? 0 : 0xabcd);
    }

    private void backendCases() throws Exception {
        int[] init = {0x1492c, 0x13c64, 0x14038, 0x14248, 0x14248, 0x1327c, 0x136c0, 0x14618, 0x14618};
        int[] render = {0x149c8, 0x13d44, 0x140bc, 0x1432c, 0x1432c, 0x13340, 0x137bc, 0x146d8, 0x146d8};
        int[] levels = {11, 127, 500, 750, 1000};
        for (int mode = 0; mode < init.length; ++mode) {
            write(0x8439a2, 1, 0);
            write(0x880300, 1, mode);
            begin(0x12e84, 0x880300);
            runUntil(init[mode]);
            equal("backend config pointer", reg("r0"), 0x880304);
            equal("saved backend", read(0x8439a3, 1), mode);
            begin(0x12f1c, levels);
            runUntil(render[mode]);
            int ptr = reg("r0");
            for (int j = 0; j < levels.length; ++j) {
                int scale = mode == 0 || (mode == 1 && j >= 3) ? 1000 : mode < 5 ? 255 : 1023;
                equal("backend " + mode + " field " + j, read(ptr + 2*j, 2), levels[j] * scale / 1000);
            }
        }
        write(0x8439a3, 1, 9);
        begin(0x12f1c, levels);
        runUntil(RETURN);
        equal("invalid output backend", reg("r0"), -1);
    }

    private void configureWhitePwm() {
        write(0x8439a3, 1, 0);  // Native PWM backend.
        write(0x843a1c, 1, 1);  // Initialized output.
        write(0x843a15, 1, 1);  // Single-channel mode.
        write(0x843a17, 1, 255); // No auxiliary control pin.
        write(0x8439a0, 1, 1);
        write(0x84385c, 1, 1);
        write(0x843848, 1, 8);  // PB4 row in factory mux table.
        write(0x843860, 4, 48000);
        write(0x843890, 1, 1);  // Pin already configured.
        write(0x847c34, 1, 0); // Single white channel, independent PWM.
        write(0x847c35, 1, 0);
        write(0x847ca5, 1, 0);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
    }

    private void storedToOutput(int level, int expected) throws Exception {
        write(STATE, 1, 1);
        write(STATE + 1, 1, 0);
        write(STATE + 2, 2, level);
        write(STATE + 4, 2, 500);
        begin(0x15520, STATE);
        runUntil(RETURN);
        int[] vector = new int[5];
        for (int j = 0; j < 5; ++j) {
            vector[j] = read(0x847c68 + 2*j, 2);
            equal("white target vector at level " + level + ", channel " + j,
                  vector[j], j == 3 ? expected : 0);
        }
        begin(0x12f1c, vector);
        runUntil(RETURN);
        equal("compare from stored level " + level, read(PWM, 2), expected * 48);
    }

    private void whiteRange(int minimum, int maximum) throws Exception {
        write(0x847c40, 1, minimum);
        write(0x847c3f, 1, maximum);
        // The literal at 0x15860 is a binary64 reciprocal; stock multiplies
        // the span by it before multiplying by the capped input.
        double slope = (maximum - minimum) * 10 * (1.0 / 990.0);
        for (int level = 0; level <= 1000; ++level) {
            int expected = level < 10 ? 0 : (int) (minimum * 10 + slope * (level - 10));
            storedToOutput(level, expected);
        }
        storedToOutput(1001, maximum * 10);
        storedToOutput(65535, maximum * 10);
    }

    private void hueDistances() throws Exception {
        for (int from = 0; from <= 360; ++from) {
            for (int to : new int[]{0, 1, 180, 359, 360, from}) {
                for (int direction : new int[]{0, 1, 2}) {
                    int delta = direction == 0 ? to - from : from - to;
                    begin(0xdd18, direction, from, to);
                    runUntil(RETURN);
                    equal("directed hue distance", reg("r0"), delta < 0 ? delta + 360 : delta);
                }
            }
        }
    }

    private void reportDelays() throws Exception {
        int mode = 0x880400, delay = 0x880404;
        for (int request : new int[]{0, 1, 2, 255}) {
            for (int random : new int[]{0, 1, 15000, 29999}) {
                write(mode, 1, 255);
                write(delay, 4, -1);
                begin(0xdd58, request, mode, delay);
                if (request == 1) {
                    runUntil(0x299f0);
                    equal("random delay bound", reg("r0"), 30000);
                    reg("r0", random);
                    reg("pc", reg("lr"));
                }
                runUntil(RETURN);
                equal("report mode", read(mode, 1), request == 1 ? 1 : 2);
                equal("report delay", read(delay, 4), request == 1 ? 36000 + random : 0);
            }
        }
    }

    private void effectCallbacks() throws Exception {
        write(0x843772, 2, 0);
        begin(0xdd84);
        runUntil(0x14b14);
        equal("effect sync flags", read(0x843772, 2), 0x0101);
        equal("effect timer slot", reg("r0"), 11);
        equal("effect timer period", reg("r1"), 30000);
        equal("effect timer callback", reg("r2"), 0xdd85);

        int frame = 0x880500;
        write(frame + 31, 1, 0x83);
        for (int status = 0; status < 256; ++status) {
            write(0x843773, 1, 0);
            begin(0xddac, status, frame);
            boolean takesRow = status == 0 || status == 6;
            equal("effect row dispatch", runUntilEither(RETURN, 0x17dac), takesRow ? 0x17dac : RETURN);
            if (takesRow) {
                equal("effect row index", reg("r0"), 0x83);
                reg("pc", reg("lr"));
                runUntil(RETURN);
            }
            equal("effect retry flag", read(0x843773, 1), takesRow || status == 4 ? 0 : 1);
        }
        begin(0xddd4);
        runUntil(0x17548);
        reg("pc", reg("lr"));
        runUntil(RETURN);
    }

    // Stop at the application queue boundary; compare the complete submission,
    // including bytes that should have been cleared by the factory memset.
    private void countdownSubmission(int end, int mode, int delay, int seconds) throws Exception {
        int first = runUntilEither(end, 0x25738);
        if (Integer.compareUnsigned(delay, 35000) >= 0) {
            equal("countdown report suppressed", first, end);
            return;
        }
        equal("countdown filter reached", first, 0x25738);
        equal("countdown filter operation", reg("r0"), 3);
        int tag = reg("r1");
        equal("countdown filter tag", read(tag, 1), 0x6a);
        reg("pc", reg("lr"));
        runUntil(0x25910);
        int descriptor = reg("r0");
        equal("countdown tag pointer", tag, descriptor + 4);
        equal("countdown queue argument 1", reg("r1"), 0);
        equal("countdown queue argument 2", reg("r2"), 1000);
        byte[] expected = new byte[128];
        expected[0] = (byte)delay;
        expected[1] = (byte)(delay >>> 8);
        expected[4] = 0x6a;
        expected[5] = 10;
        expected[11] = expected[20] = expected[28] = 1;
        expected[12] = (byte)mode;
        expected[22] = 6;
        expected[33] = (byte)0xf0;
        expected[34] = 0x23;
        expected[35] = 4;
        for (int i = 0; i < 4; ++i) expected[36+i] = (byte)(seconds >>> (8*i));
        for (int i = 0; i < expected.length; ++i)
            equal("countdown descriptor byte " + i, read(descriptor + i, 1), expected[i] & 255);
        reg("pc", reg("lr"));
        runUntil(end);
    }

    private void countdownReports() throws Exception {
        int seconds = 0x12345678;
        for (int delay : new int[]{0, 34999, 35000, 65535, 65536, -1}) {
            for (int i = 0; i < 160; i += 4) write(STACK - 160 + i, 4, -1);
            begin(0xdddc, 2, delay, seconds);
            countdownSubmission(RETURN, 2, delay, seconds);
        }
        for (int random : new int[]{0, 29535, 29536, 29999}) {
            begin(0xe908, 1, seconds);
            runUntil(0x299f0);
            equal("countdown random bound", reg("r0"), 30000);
            reg("r0", random);
            reg("pc", reg("lr"));
            runUntil(0xdddc);
            int delay = (36000 + random) & 65535;
            equal("command delay passed to reporter", reg("r1"), delay);
            countdownSubmission(0x1800c, 1, delay, seconds);
            equal("seconds passed to timer setter", reg("r0"), seconds);
        }
    }

    private void commandToPwm(int zigbee, int target, int reported) throws Exception {
        commandToPwm(zigbee, target, target, reported);
    }

    private void commandToPwm(int zigbee, int target, int output, int reported) throws Exception {
        write(0x843bc8, 1, 1); // Light engine ready.
        write(0x843c48, 1, 0); // Previous on-state and power-on fade duration.
        write(0x842776, 2, 0);
        write(0x843bb8, 2, 0);
        write(0x847c80, 2, 0);
        write(STATE, 1, 1);
        write(STATE + 1, 1, 0);
        write(PWM, 4, 0x12345678);
        currentLevelWrite = -1;
        commandFixture = true;
        begin(0xeed4, 0, zigbee, 0, 0);
        runUntil(RETURN);
        equal("command CurrentLevel", currentLevelWrite, Math.max(zigbee, 1));
        equal("queued apply callback", read(0x845250 + 45 * 8, 4), 0xddd5);
        int wake = read(0x845148, 4);
        if (wake == 0) throw new IllegalStateException("apply wake missing");
        write(0x800740, 4, read(wake + 4, 4));
        begin(0x2b53c);
        runUntil(RETURN);
        commandFixture = false;
        equal("applied shadow level", read(0x847c80, 2), target);
        equal("command through apply to register " + zigbee, read(PWM, 4), (48000 << 16) | (output * 48));
        // Reread from the same state using the ordinary refresh branch.
        begin(0xe74c);
        reg("r4", STATE);
        runUntil(0x20804);
        equal("refreshed CurrentLevel", read(reg("r3"), 1), reported);
    }

    private void fade(int from, int to, int milliseconds, int step) throws Exception {
        write(0x847c7a, 2, from);
        write(0x847c6e, 2, to);
        write(0x847c60, 1, 1);
        begin(0x14d48, Math.abs(to - from), milliseconds);
        runUntil(RETURN);
        equal("fade increment", read(0x842780, 4), step);
        timerFixture = true;
        timerRequests = 0;
        int current = from;
        while (current != to) {
            current += Integer.signum(to - current) * Math.min(step, Math.abs(to - current));
            begin(0x16384);
            runUntil(RETURN);
            equal("fade vector", read(0x847c7a, 2), current);
            equal("fade compare", read(PWM, 2), current * 48);
        }
        equal("timer requests", timerRequests, (Math.abs(to - from) + step - 1) / step);
        timerFixture = false;
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            backendCases();
            conversionCases();
            hueDistances();
            reportDelays();
            effectCallbacks();
            countdownReports();

            report(0, 0, 1000, 1);
            report(0, 13, 1000, 1);
            report(0, 14, 1000, 4);
            report(1, 14, 1000, 254);
            command(0, 0, 0, 10, 0);
            command(1, 10, 0, 10, 0);
            command(2, 3, 0, 10, 3);
            command(3, 4, 0, 12, 4);
            command(127, 7, 6, 500, 10);
            command(254, 12, 0, 1000, 12);
            configureWhitePwm();
            for (int n = 0; n <= 1000; ++n) output(n, 999, true);
            output(1001, 0, false);
            output(250, 1001, false);
            whiteRange(1, 100);
            commandToPwm(1, 10, 1);
            commandToPwm(2, 10, 1);
            commandToPwm(3, 12, 1);
            commandToPwm(4, 16, 4);
            commandToPwm(127, 500, 127);
            commandToPwm(254, 1000, 254);
            // A synthetic 20–80% white range exercises both the setter and output scaling.
            whiteRange(20, 80);
            commandToPwm(1, 10, 200, 1);
            commandToPwm(127, 500, 496, 127);
            commandToPwm(254, 800, 678, 203);
            whiteRange(1, 9);
            storedToOutput(604, 57); // Integer interpolation would produce 58.
            configureWhitePwm();
            // Clear other channels after the preceding complete state applications.
            for (int i = 0; i < 24; i += 4) write(0x847c68 + i, 4, 0);
            fade(0, 100, 100, 6);
            fade(100, 0, 100, 6);
            fade(0, 10, 100, 1);
            println("PASS factory light levels");
        } finally {
            cpu.dispose();
        }
    }
}
