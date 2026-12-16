// Supply synthetic ADC FIFO words to factory 101 and exercise its voltage decisions.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZSupplyVoltage extends C01ZEndpointFixture {
    private static final int CLOCK = 0x800740, REFERENCE = 0x8433b8, BATTERY = 0x845edc;

    private void loadSamples(int[] samples) throws Exception {
        equal("ADC clock address", reg("r0"), CLOCK);
        write(CLOCK, 4, reg("r4") + 401);
        resumeUntil(0x2d8a8);
        int buffer = reg("r1");
        equal("FIFO DMA pointer", read(0x800b08, 2), buffer & 65535);
        equal("FIFO enabled", read(0x800b10, 1) & 4, 4);
        for (int i = 0; i < samples.length; i++) write(buffer + 4 * i, 4, samples[i]);
    }

    private void fifo(int calibration, int[] samples) throws Exception {
        loadSamples(samples);
        write(REFERENCE, 2, calibration);
    }

    private void filtered(int calibration, int[] samples, int expected) throws Exception {
        callUntil(0x26c90, 0x2bb7c);
        equal("supply ADC mode", reg("r0"), 1);
        equal("supply ADC GPIO", reg("r1"), 0x220);
        resumeUntil(0x2d84e);
        fifo(calibration, samples);
        resumeUntil(0x26caa);
        equal("converted voltage", reg("r0"), expected);
        equal("FIFO stopped", read(0x800b10, 1) & 4, 0);
        resumeUntil(0x2bb9c);
        equal("ADC power down", reg("r0"), 0);
        resumeUntil(RETURN);
        equal("supply result", reg("r0"), expected);
    }

    private void constantReading(int value) throws Exception {
        resumeUntil(0x2d84e);
        int[] samples = new int[8];
        java.util.Arrays.fill(samples, value);
        fifo(1024, samples); // Unity conversion so the tests straddle adjacent millivolts.
    }

    private void gate(int entry, int proceed) throws Exception {
        // Start inside the wrapper on the getter call, before the threshold is known.
        callUntil(entry, 0x26c90);
        for (int value : new int[]{2000, 2199, 2200}) {
            constantReading(value);
            resumeUntil(value < 2200 ? 0x26c90 : proceed);
        }
    }

    private void adcConfiguration() throws Exception {
        callUntil(0x26c90, 0x2d62c);
        equal("VBAT pin", reg("r0"), 0x220);
        resumeUntil(0x2d2dc);
        equal("reference channel mask", reg("r0"), 4);
        equal("1.2 V reference", reg("r1"), 2);
        resumeUntil(0x2d2a0);
        equal("driven pin", reg("r0"), 0x220);
        resumeUntil(0x2d4ec);
        equal("differential channel mask", reg("r0"), 4);
        equal("positive mux input", reg("r1"), 10);
        equal("negative mux input", reg("r2"), 15);
        resumeUntil(0x2d37c);
        equal("14-bit resolution", reg("r1"), 3);
        resumeUntil(0x2d3e4);
        equal("six-cycle sampling", reg("r1"), 1);
        resumeUntil(0x2d5d8);
        equal("input prescaler 1/8", reg("r0"), 3);
        constantReading(3200);
        resumeUntil(RETURN);
        equal("configuration reached measurement", reg("r0"), 3200);
    }

    private void startupReference(int word, int expected) throws Exception {
        write(REFERENCE, 2, 1120);
        write(0x80004c, 4, word);
        callUntil(0x31760, 0x3176a);
        equal("hardware word read selector", read(0x800074, 1), 0x62);
        resumeUntil(RETURN);
        equal("hardware selector released", read(0x800074, 1), 0);
        equal("stored two-bit field", read(0x847929, 1), (word >>> 24) & 3);
        equal("stored three-bit field", read(0x84792a, 1), word >>> 29);
        equal("reference after initialization", read(REFERENCE, 2), expected);
        callUntil(0x24d22, 0x2d84e);
        // The reference established by the initializer must survive ADC setup.
        equal("reference at first supply read", read(REFERENCE, 2), expected);
        int[] samples = new int[8];
        java.util.Arrays.fill(samples, 2048);
        loadSamples(samples);
        resumeUntil(0x24d64);
        equal("supply conversion uses the startup reference", reg("r0"), expected * 2);
        equal("startup threshold remains 2200 mV", reg("r5"), 2200);
        resumeUntil(expected * 2 < 2200 ? 0x26c90 : 0x24d2e);
    }

    private void stackSnapshot() throws Exception {
        int saved = read(0x31750, 4);
        write(saved, 4, 0);
        equal("snapshot preserves r0", call(0x31740, 0x1234abcd, 0x34567890), 0x1234abcd);
        equal("snapshot preserves r1", reg("r1"), 0x34567890);
        equal("stack after return", reg("sp"), STACK);
        equal("snapshot after saving two registers", read(saved, 4), STACK - 8);
    }

    private void clockStartupCalibration(boolean enabled) throws Exception {
        write(REFERENCE, 2, 1120);
        write(0x80004c, 4, 0xe1);
        callUntil(0x31668, 0x115e, 0x10);
        equal("clock startup analog status address", read(0x8000b8, 1), 0x7f);
        write(0x8000b9, 1, enabled ? 1 : 0);
        if (enabled) resumeUntil(0x31760);
        resumeUntil(RETURN);
        equal("clock startup calibration gate", read(REFERENCE, 2), enabled ? 1180 : 1120);
    }

    private void startupSampling() throws Exception {
        // Enter at the call from application startup and follow all four batches.
        callUntil(0x24c14, 0x2d62c);
        equal("sampling GPIO", reg("r0"), 0x220);
        int[] after = {0x320d2, 0x320d8, 0x320e4, 0x320ea};
        int[] batch = new int[4];
        for (int i = 0; i < after.length; i++) {
            resumeUntil(0x31fba);
            int buffer = reg("r4");
            equal("DMA buffer address", read(0x800b08, 2), buffer & 0xffff);
            equal("64-byte FIFO size code", read(0x800b0a, 1), 3);
            equal("write pointer reset", read(0x800b1e, 2), 0);
            equal("sampling enabled", read(0x800b10, 1) & 4, 4);
            for (int j = 0; j < 16; j++) write(buffer + 4 * j, 4, 700 + (i + 1) * j);
            write(CLOCK, 4, reg("r0") + 401);
            for (int j = 0; j < 16; j++) {
                resumeUntil(0x31fe2);
                equal("sequential DMA sample index", reg("r7"), j);
                resumeUntil(0x32064);
            }
            resumeUntil(after[i]);
            equal("sampling stopped after batch", read(0x800b10, 1) & 4, 0);
            batch[i] = reg("r0");
            equal("sixteen-bit batch result", batch[i] >>> 16, 0);
        }
        resumeUntil(0x24c18);
        equal("first two batches stored together", read(0x84792c, 4), batch[0] << 16 | batch[1]);
        equal("second two batches stored together", read(0x847930, 4), batch[2] << 16 | batch[3]);
    }

    private void externalPinConfiguration() throws Exception {
        // The first eight ADC inputs are PB0..PB7, then PC4 and PC5.
        for (int channel = 1; channel <= 10; channel++) {
            int bank = channel <= 8 ? 1 : 2;
            int mask = 1 << (channel <= 8 ? channel - 1 : channel - 5);
            int pin = (bank << 8) | mask, base = 0x800580 + 8 * bank;
            write(base + 2, 1, 0);
            write(base + 3, 1, 0xff);
            write(base + 6, 1, 0);
            callUntil(0x2bb7c, 0x2d720, 0, pin);
            equal("base ADC selected pin", reg("r0"), pin);
            resumeUntil(0x2d264);
            resumeUntil(0x31884);
            equal("disable digital input on requested pin", reg("r0"), pin);
            equal("digital input disabled", reg("r1"), 0);
            resumeUntil(0x2d4ec);
            equal("peripheral released to GPIO", read(base + 6, 1), mask);
            equal("output disabled on selected pin only", read(base + 2, 1), mask);
            equal("selected latch low", read(base + 3, 1), 255 ^ mask);
            equal("ADC channel mask", reg("r0"), 4);
            equal("positive input selected from table", reg("r1"), channel);
            equal("negative input is ground", reg("r2"), 15);
            resumeUntil(RETURN);
        }
    }

    private void missingSamples() throws Exception {
        callUntil(0x26c90, 0x2d84e);
        fifo(1175, new int[0]); // DMA delivers no samples.
        for (int i = 0; i < 8; i++) {
            resumeUntil(0x2d8ae);
            write(CLOCK, 4, reg("r2") + 257);
            resumeUntil(0x2d8b6);
        }
        resumeUntil(RETURN);
        equal("empty FIFO voltage", reg("r0"), 0);
    }

    private void calibratedStartup() throws Exception {
        callUntil(0x24d22, 0x26c90);
        for (int raw : new int[]{1917, 1918}) {
            int[] samples = {8191, raw, raw, 1, raw, 0x2001, 8000, raw};
            resumeUntil(0x2d84e);
            fifo(65535, samples);
            resumeUntil(0x24d64);
            equal("filtered startup voltage", reg("r0"), raw * 1175 / 1024);
            resumeUntil(raw == 1917 ? 0x26c90 : 0x24d2e);
        }
    }

    private void reporting() throws Exception {
        startup("c", 0);
        for (int id : new int[]{0x20, 0x21})
            equal("Power Configuration attribute absent", call(0x20828, 1, 1, id, BUFFER, 1), 1);
        // Model a profile that does supply both Power Configuration attributes.
        callUntil(0x26e14, 0x20828, BUFFER + 16, BUFFER + 18);
        for (int id : new int[]{0x21, 0x20}) {
            equal("endpoint", reg("r0"), 1);
            equal("Power Configuration cluster", reg("r1"), 1);
            equal("attribute", reg("r2"), id);
            write(reg("r3"), 1, id == 0x21 ? 151 : 31);
            cpu.writeRegister("r0", 0);
            cpu.writeRegister("pc", reg("lr"));
            resumeUntil(id == 0x21 ? 0x20828 : RETURN);
        }
        equal("millivolts from attribute", read(BUFFER + 16, 2), 3100);
        equal("whole percentage from attribute", read(BUFFER + 18, 1), 75);
    }

    private void percentages() throws Exception {
        write(BATTERY + 12, 2, 3300);
        write(BATTERY + 14, 2, 2200);
        write(BATTERY + 28, 4, BUFFER);
        write(BATTERY + 32, 1, 3);
        int[][] curve = {{2400, 5}, {2800, 45}, {3200, 95}};
        for (int i = 0; i < curve.length; i++) {
            write(BUFFER + 4 * i, 2, curve[i][0]);
            write(BUFFER + 4 * i + 2, 1, curve[i][1]);
        }
        int[][] cases = {{2199,1}, {2200,1}, {2201,5}, {2400,5}, {2600,25}, {2800,45},
                         {3000,70}, {3199,94}, {3200,95}, {3299,95}, {3300,100}, {3400,100}};
        for (int[] point : cases) {
            write(BATTERY + 44, 2, point[0]);
            call(0x26df8, BUFFER + 32, BUFFER + 40);
            equal("cached supply reading", read(BUFFER + 32, 2), point[0]);
            equal("table percentage at " + point[0], read(BUFFER + 40, 1), point[1]);
        }
    }

    private static final int EVENTS = 0x843328, OBSERVER = 0x2bf48;

    private void observeEvent(int type, int entry, int branch) throws Exception {
        int row = EVENTS + type * 12;
        equal("event table type", read(row, 1), type);
        equal("factory event wrapper", read(row + 4, 4), entry | 1);
        equal("stock subscriber slot initially empty", read(row + 8, 4), 0);
        write(row + 8, 4, OBSERVER | 1); // Return-only subscriber for observing the optional interface.
        int eventByte = BUFFER + 0x80;
        for (int input : new int[]{0, 1, 2, 3, 4, 0xf0}) {
            write(eventByte, 1, input);
            if (type == 2 && input > 3) {
                // A callback with a visible side effect distinguishes filtering from delivery.
                write(row + 8, 4, 0x16bbd);
                write(0x843c08, 1, 0);
                call(0x25b48, type, eventByte);
                equal("unmapped event value skipped", read(0x843c08, 1), 0);
                write(row + 8, 4, OBSERVER | 1);
                continue;
            }
            callUntil(0x25b48, 0x25b90, type, eventByte);
            equal("selected wrapper at dispatcher", reg("r3"), entry | 1);
            resumeUntil(entry);
            int context = reg("r0");
            equal("unchanged payload pointer", read(context, 4), eventByte);
            if (type < 2) {
                // Model a profile with both battery attributes, as in the periodic reporting case.
                resumeUntil(0x20828);
                for (int id : new int[]{0x21, 0x20}) {
                    equal("event reads Power Configuration", reg("r1"), 1);
                    equal("event battery attribute", reg("r2"), id);
                    write(reg("r3"), 1, id == 0x21 ? 151 : 31);
                    cpu.writeRegister("r0", 0);
                    cpu.writeRegister("pc", reg("lr"));
                    resumeUntil(id == 0x21 ? 0x20828 : branch);
                }
            } else resumeUntil(branch);
            equal("wrapper loaded installed subscriber", reg("r3"), OBSERVER | 1);
            resumeUntil(OBSERVER);
            int record = reg("r0");
            equal("subscriber sees wrapper's stack record", record, context + 4);
            equal("event kind preserved", read(record, 1), type);
            if (type < 2) {
                equal("attribute voltage mV", read(record + 4, 2), 3100);
                equal("cached voltage mV", read(record + 6, 2), 3000);
                equal("attribute percent", read(record + 8, 1), 75);
                equal("cached percent", read(record + 9, 1), 70);
            } else {
                int value = type == 2 ? (input < 2 ? 0 : input == 2 ? 2 : 1) : input;
                equal("reported event value", read(record + 4, 1), value);
            }
            resumeUntil(RETURN);
        }
        write(row + 8, 4, 0);
    }

    private void applicationEventRecords() throws Exception {
        write(BATTERY + 44, 2, 3000); // Reference curve installed by percentages().
        observeEvent(0, 0x24e50, 0x24e74);
        observeEvent(1, 0x24e50, 0x24e74);
        observeEvent(2, 0x24e0c, 0x24e34);
        observeEvent(3, 0x24df4, 0x24e08);
        observeEvent(4, 0x24ddc, 0x24df0);
    }

    private void periodicBatteryReport() throws Exception {
        callUntil(0x24146, 0x24180);
        equal("board has no percentage attribute", reg("r6"), 1);
        equal("board has no voltage attribute", reg("r0"), 1);
        resumeUntil(0x2410c);

        // Supply successful attribute reads to the same branch for a battery-equipped profile.
        callUntil(0x24146, 0x20828);
        for (int id : new int[]{0x21, 0x20}) {
            equal("battery report reads cluster", reg("r1"), 1);
            equal("battery report reads attribute", reg("r2"), id);
            write(reg("r3"), 1, id == 0x21 ? 151 : 31);
            cpu.writeRegister("r0", 0);
            cpu.writeRegister("pc", reg("lr"));
            resumeUntil(id == 0x21 ? 0x20828 : 0x23f58);
        }
        equal("percentage passed to profile hook", reg("r1"), 151);
        equal("voltage passed to profile hook", reg("r2"), 31);
        resumeUntil(0x241a2);
        equal("stock hook selects standard report", reg("r0"), 0);
        resumeUntil(0x25910);
        int descriptor = reg("r0"), callback = reg("r1") & ~1;
        equal("report callback", callback, 0x26dac);
        equal("queue timeout ms", reg("r2"), 3000);
        equal("attribute count", read(descriptor + 0x1c, 1), 2);
        equal("percentage attribute", read(descriptor + 0x20, 2), 0x21);
        equal("percentage value", read(descriptor + 0x24, 1), 151);
        equal("voltage attribute", read(descriptor + 0x2c, 2), 0x20);
        equal("voltage value", read(descriptor + 0x30, 1), 31);
        for (int status : new int[]{0, 4}) {
            // Use a return-only observer on the second pass.
            write(0x845f14, 4, status == 0 ? 0 : 0x2bf49);
            callUntil(callback, 0x25b48, status, BUFFER);
            equal("battery report completion event type", reg("r0"), 3);
            equal("event payload status", read(reg("r1"), 1), status);
            if (status != 0) {
                resumeUntil(0x2bf48);
                equal("subscriber status", reg("r0"), status);
                equal("subscriber context", reg("r1"), BUFFER);
            }
            resumeUntil(RETURN);
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            stackSnapshot();
            clockStartupCalibration(false);
            clockStartupCalibration(true);
            startupReference(0xc0, 1015);
            startupReference(0x010000ff, 1330);
            startupReference(0xe0, 1175);
            startupReference(0x010000e1, 1180);
            startupReference(0x80, 1120);
            startupReference(0x020000ff, 1120);
            startupReference(0x1ff, 1120);
            startupSampling();
            equal("factory startup threshold", call(0x10a4c), 2200);
            // Sorted samples: 0, 1, 1600, 1800, 2000, 2200, 7000, 8191.
            int[] mixed = {7000, 2000, 0x2001, 2200, 1, 1600, 8191, 1800};
            filtered(1024, mixed, 1900);
            filtered(0, mixed, 1900 * 1175 / 1024);
            filtered(65535, mixed, 1900 * 1175 / 1024);
            filtered(1100, mixed, 1900 * 1100 / 1024);
            adcConfiguration();
            externalPinConfiguration();
            missingSamples();
            calibratedStartup();
            gate(0x24d22, 0x24d2e);
            gate(0x2bc58, 0x2bc60);
            gate(0x2bcb8, 0x2bcc0);
            reporting();
            periodicBatteryReport();
            percentages();
            applicationEventRecords();
            println("PASS factory supply voltage and startup threshold");
        } finally { cpu.dispose(); }
    }
}
