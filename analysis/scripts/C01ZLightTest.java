// Exercise the separate light-test callback with the recovered C01Z profile and retained NV.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZLightTest extends C01ZPanelInputs {
    private static final int PROFILE = 0x843d4c, PWM = 0x8007a4;
    private static final int ACTIVE = 0x845104, TIMERS = 0x845250, ROW = BUFFER + 0x400;
    private byte[] retained;

    @Override protected void initializeErasedNetworkFlash() {
        if (retained == null) super.initializeErasedNetworkFlash();
        else cpu.writeMemory(toAddr(NETWORK_FLASH), retained);
    }

    private void boot(boolean keepFlash) throws Exception { boot(keepFlash, false); }

    private void boot(boolean keepFlash, boolean factoryNew) throws Exception {
        if (cpu != null) {
            retained = keepFlash ? cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH) : null;
            cpu.dispose();
        }
        cpu = new EmulatorHelper(currentProgram);
        initialize(factoryNew);
        equal("saved repeat-test setting", read(PROFILE + 2, 1), 0);
        equal("saved C channel test duration", read(PROFILE + 3, 1), 1);
        equal("saved W and RGB durations", read(PROFILE + 4, 2), 0);
    }

    private void enter() throws Exception {
        callUntil(0x10bf8, 0x1ae08);
        resumeUntil(0x10c26); // Stop after the light-test entry returns to its caller.
    }

    private void windowClose(boolean testRequested, boolean high) throws Exception {
        boot(false, true);
        final int serial = 0x845cac, pin = 0x80;
        call(0x2f5d0, 20);
        equal("initial radio channel", read(0x847e46, 1), 20);
        write(serial, 1, 0);
        write(serial + 2, 1, testRequested ? 1 : 0);
        write(serial + 16, 4, 0); // Isolate the window-close decision from the startup continuation.
        write(0x800580, 1, high ? pin : 0);
        call(0x23034, 16);
        int slot = 21;
        equal("test timer follows serial state", read(ACTIVE + slot, 1), testRequested ? 1 : 0);
        equal("test flag before deferred entry", read(0x8437a6, 1), 0);
        equal("radio channel before deferred entry", read(0x847e46, 1), 20);
        if (!testRequested) return;

        equal("production test callback", read(TIMERS + slot * 8, 4), 0x23035);
        equal("immediate dispatch", read(TIMERS + slot * 8 + 4, 4), call(0x20bd8));
        write(0x800740, 4, read(0x800740, 4) + 5 * 16000);
        // Several startup callbacks can already be due. The stock dispatcher serves one per call.
        for (int n = 0; n < 64; n++) {
            callUntil(0x20ca8, 0x20d48);
            if (reg("r0") == slot) break;
            resumeUntil(RETURN);
        }
        equal("dispatched serial test slot", reg("r0"), slot);
        equal("serial callback target", reg("r3"), 0x23035);
        resumeUntil(0x10bf8);
        resumeUntil(0xdf1c);
        equal("test flag set before PA7 setup", read(0x8437a6, 1), 1);
        write(0x800581, 1, 0x05);
        write(0x800582, 1, 0x12);
        write(0x800586, 1, 0x24);
        resumeUntil(0x31818);
        equal("pull pin PA7", reg("r0"), pin);
        equal("10k pull-up selector", reg("r1"), 3);
        resumeUntil(0x10c2a);
        equal("input enabled", read(0x800581, 1), 0x05 | pin);
        equal("output disabled", read(0x800582, 1), 0x12 | pin);
        equal("GPIO function", read(0x800586, 1), 0x24 | pin);
        equal("button scanner still empty", read(0x845d80, 1), 0);
        resumeUntil(0x2f5d0);
        equal("radio driver channel selection", reg("r0"), 11);
        resumeUntil(RETURN);
        equal("channel after production-test entry", read(0x847e46, 1), 11);
    }

    private void timer(int slot, int callback, int delay) throws Exception {
        int index = 35 + slot;
        equal("timer active " + slot, read(ACTIVE + index, 1), 1);
        equal("timer callback", read(TIMERS + index * 8, 4), callback | 1);
        equal("timer delay", read(TIMERS + index * 8 + 4, 4) - call(0x20bd8), delay);
    }

    private void record(int stage, int minutes, int starts) throws Exception {
        equal("test record available", call(0x14904, ROW), 0);
        equal("stored stage", read(ROW, 1), stage);
        equal("stored elapsed minutes", read(ROW + 2, 2), minutes);
        equal("stored test-entry count", read(ROW + 4, 1), starts);
    }

    private void writeRecord(int stage, int minutes, int starts) throws Exception {
        write(ROW, 4, minutes << 16 | stage);
        write(ROW + 4, 4, starts);
        equal("test record saved", call(0x148d4, ROW), 0);
    }

    private void stages() throws Exception {
        boot(false);
        equal("absent marker", call(0x14904, ROW), 2);
        enter();
        timer(2, 0x1a5ac, 10);
        call(0x1a5ac);
        equal("first white test output", read(PWM, 2), 48000);
        equal("white and dark test selectors", read(0x843d94, 2), 0x0503);
        for (int tick = 2; tick <= 201; tick++) {
            call(0x1a5ac);
            equal("stage 2 white PWM at tick " + tick, read(PWM, 2),
                  tick <= 100 || tick == 201 ? 48000 : 0);
        }
        // Advance the counters across the last callbacks of the two-minute stage.
        write(0x843da0, 4, 11998);
        call(0x1a5ac);
        equal("no write before two-minute boundary", call(0x14904, ROW), 2);
        call(0x1a5ac);
        record(3, 0, 0);
        timer(3, 0x1a758, 10);
        equal("stage 2 timer cancelled", read(ACTIVE + 37, 1), 0);
        boot(true);
        record(3, 0, 0);
        enter();
        timer(3, 0x1a758, 10);
        call(0x1a758);
        equal("stage 3 white output", read(PWM, 2), 48000);
        int lastSelector = read(0x843d8c, 1);
        for (int pass = 1; pass <= 5; pass++) {
            write(0x843db2, 1, lastSelector);
            write(0x843d3e, 2, 49);
            call(0x1a758);
            equal("completed sequence count", read(0x843d90, 2), pass);
        }
        timer(4, 0x1ab98, 500);
        equal("stage 3 lead-in timer cancelled", read(ACTIVE + 38, 1), 0);
        call(0x1ab98);
        equal("saved profile total durations", read(0x843d7c, 4), 1);
        write(0x843d88, 4, 118);
        call(0x1ab98);
        record(3, 0, 0);
        call(0x1ab98);
        record(4, 1, 0);
        equal("timed stage complete", read(ACTIVE + 39, 1), 0);
        boot(true);
        enter();
        timer(5, 0x1a928, 10);
        call(0x1a928);
        timer(5, 0x1a928, 10);
        int initialDuty = read(PWM, 2);
        for (int tick = 0; tick < 10; tick++) call(0x1a928);
        if (initialDuty == read(PWM, 2))
            throw new Exception("Stage 4 ramp did not change the white PWM duty");
    }

    private void independentRecords() throws Exception {
        boot(false);
        int snapshot = ROW + 32;
        for (int i = 0; i < 236; i++) write(snapshot + i, 1, i);
        equal("snapshot saved", call(0x148bc, snapshot), 0);
        writeRecord(3, 7, 2);
        equal("snapshot read", call(0x148ec, snapshot + 256), 0);
        for (int i = 0; i < 236; i++)
            equal("snapshot byte " + i, read(snapshot + 256 + i, 1), i);
        write(snapshot, 1, 99);
        equal("snapshot updated", call(0x148bc, snapshot), 0);
        record(3, 7, 2);
    }

    private void resumeMinute() throws Exception {
        boot(false);
        writeRecord(3, 0, 0);
        // Extend the hold to two minutes so the first checkpoint is observable.
        for (int minute = 0; minute < 2; minute++) {
            boot(true);
            enter();
            timer(3, 0x1a758, 10);
            write(PROFILE + 3, 1, 2);
            call(0x1a758);
            write(0x843db2, 1, read(0x843d8c, 1));
            write(0x843d3e, 2, 49);
            write(0x843d90, 2, 4);
            call(0x1a758);
            timer(4, 0x1ab98, 500);
            call(0x1ab98);
            equal("restored elapsed minutes", read(0x843d8e, 2), minute);
            write(0x843d88, 4, 119);
            call(0x1ab98);
            record(minute == 0 ? 3 : 4, minute + 1, 0);
        }
    }

    private void repeatEntry() throws Exception {
        boot(false);
        writeRecord(4, 1, 0);
        for (int count = 1; count <= 3; count++) {
            boot(true);
            write(PROFILE + 2, 1, 1); // Counterfactual: enable the optional repeat-test flag.
            enter();
            record(count == 3 ? 2 : 4, count == 3 ? 0 : 1, count);
            timer(6, 0x1a4a4, 5000);
        }
        timer(2, 0x1a5ac, 10);
        call(0x1a4a4);
        record(2, 0, 0);
        equal("counter-clear timer stopped", read(ACTIVE + 41, 1), 0);
    }

    @Override public void run() throws Exception {
        try {
            for (boolean high : new boolean[]{false, true}) {
                windowClose(false, high);
                windowClose(true, high);
            }
            stages();
            repeatEntry();
            independentRecords();
            resumeMinute();
        } finally { if (cpu != null) cpu.dispose(); }
        println("PASS factory light test and retained stage");
    }
}
