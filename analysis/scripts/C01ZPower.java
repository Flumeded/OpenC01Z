// Power-on behavior of the stock single-white application with synthetic storage.
import ghidra.app.emulator.EmulatorHelper;

public class C01ZPower extends C01ZEndpointFixture {
    private static final int STATE = 0x847b28, POLICY = 0x847cac, PROFILE = 0x881000;
    private static final int SNAPSHOT = 0x9c0;

    private void prepareProfile(int memory, int quiet) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x250bc); // Initialize both application queues before light reporting.
        call(0x1fc3c);
        write(0x843f90, 1, memory);
        write(0x843fca, 1, quiet);
        // A compiled single-white profile with default brightness 100%. The native
        // output backend is already initialized; this test observes light-engine state.
        write(0x8439a2, 1, 1);
        write(PROFILE + 6, 2, 100);
        write(PROFILE + 8, 2, 100);
        write(PROFILE + 10, 1, 100);
        write(PROFILE + 11, 1, 100);
        write(PROFILE + 12, 1, 1);
        write(PROFILE + 13, 1, 100);
        write(PROFILE + 14, 1, 10);
        write(PROFILE + 16, 1, 3);
        write(PROFILE + 20, 2, 76);
        write(PROFILE + 22, 2, 100);
    }

    private void install(int memory, int quiet) throws Exception {
        prepareProfile(memory, quiet);
        equal("install profile", call(0x169b8, PROFILE), 0);
        equal("engine ready", read(0x843bc8, 1), 1);
    }
    private void light(String step, int on, int level) {
        equal(step + " OnOff", read(STATE, 1), on);
        equal(step + " level", read(STATE + 2, 2), level);
    }
    private void pump(int ticks) throws Exception {
        write(0x800740, 4, ticks);
        call(0x2b53c);
    }
    private void capture() throws Exception {
        light("empty store", 1, 1000);
        write(POLICY + 4, 1, 1); // Isolate the save timer. Cold boots below run the full policy routine.
        write(STATE, 1, 0);
        write(STATE + 2, 2, 127);
        call(0x18cd8, 3000);
        pump(16);
        pump(2000 * 16000);
        write(STATE + 2, 2, 335);
        call(0x18cd8, 3000);
        pump(2000 * 16000 + 16);
        pump(3000 * 16000 + 16);
        equal("original deadline superseded", nv.containsKey(SNAPSHOT) ? 1 : 0, 0);
        pump(5000 * 16000 + 16);
        byte[] entry = nv.get(SNAPSHOT);
        if (entry == null) throw new IllegalStateException("no light snapshot at second deadline");
        equal("NV item size", entry.length, 252);
        int sum = 0;
        for (int i = 2; i < entry.length; i++) sum += entry[i] & 255;
        equal("checksum", entry[0] & 255, sum & 255);
        equal("data length", entry[1] & 255, 250);
        equal("light marker", entry[4], 0x5a);
        equal("saved OnOff", entry[5], 0);
        equal("saved white level", (entry[7] & 255) + ((entry[8] & 255) << 8), 335);
    }
    private void profileSelectors() throws Exception {
        // c, cw, rgb, rgbc and rgbcw use the same test for defcolor and rstcor.
        int[] allowed = {0b00001, 0b00011, 0b11100, 0b11101, 0b11111};
        for (int profile = 0; profile < allowed.length; profile++) {
            for (int color = 0; color < 5; color++) {
                int invalid = (allowed[profile] & (1 << color)) == 0 ? 1 : 0;
                equal("profile selector " + profile + " / " + color,
                      call(0x14c2c, profile, color), invalid);
            }
        }
        // The single-white installer checks the normal and commissioning selector independently.
        for (int offset : new int[]{4, 18}) {
            prepareProfile(1, 0);
            write(PROFILE + offset, 1, 2); // Red on a white-only profile.
            equal("profile rejects red selector at " + offset, call(0x169b8, PROFILE), 1);
            equal("engine not started after rejection", read(0x843bc8, 1), 0);
        }
        install(1, 0);
        // Distinct values make it possible to identify the two profile getters.
        write(0x847c41, 1, 87);
        write(0x847c42, 1, 13);
        equal("configured color maximum", call(0x167e0), 87);
        equal("configured color minimum", call(0x167ec), 13);
    }

    private void applyWhiteRecord() throws Exception {
        install(1, 0);
        int record = BUFFER + 0x200;
        int timer = 35 + 4; // Light save slot in the application timer table.
        write(record, 1, 1);
        write(record + 1, 1, 0);
        for (int[] sample : new int[][]{{10, 0}, {335, 725}, {1000, 1000}}) {
            write(record + 2, 2, sample[0]);
            write(record + 4, 2, sample[1]);
            equal("white record accepted", call(0x18d5c, record, 0, 0, 0), 0);
            light("applied record", 1, sample[0]);
            equal("stored white temperature", read(STATE + 4, 2), sample[1]);
        }
        for (int[] sample : new int[][]{{0, 500}, {9, 500}, {1001, 500}, {500, 1001}}) {
            write(STATE, 1, 0);
            write(record + 2, 2, sample[0]);
            write(record + 4, 2, sample[1]);
            equal("out-of-range white record", call(0x18d5c, record, 0, 0, 0), 1);
            light("rejected record copied OnOff before validation", 1, 1000);
            equal("temperature preserved on rejection", read(STATE + 4, 2), 1000);
        }
        write(record, 1, 0);
        write(record + 2, 2, 335);
        write(record + 4, 2, 725);
        equal("off record with reports disabled", call(0x18d5c, record, 0, 0, 0), 0);
        light("off retains old brightness", 0, 1000);
        equal("off retains old temperature", read(STATE + 4, 2), 1000);
        int now = call(0x20bd8);
        equal("off record with reports and snapshot", call(0x18d5c, record, 1, 0, 1), 0);
        light("off copies supplied brightness", 0, 335);
        equal("off copies supplied temperature", read(STATE + 4, 2), 725);
        equal("save scheduled", read(0x845104 + timer, 1), 1);
        equal("snapshot deadline", read(0x845250 + 8 * timer + 4, 4) - now, 5000);
    }

    private void commissioningPreset() throws Exception {
        install(1, 0);
        write(POLICY + 4, 1, 1);
        write(STATE, 1, 0);
        write(STATE + 2, 2, 335);
        call(0x18c64);
        install(1, 0);
        light("previous state loaded from flash", 0, 335);
        write(POLICY + 4, 1, 1);
        callUntil(0x10c60, 0x16920, 8);
        light("status 8 before commissioning preset", 1, 1000);
        int caller = reg("lr") & ~1;
        resumeUntil(caller);
        light("status 8 commissioning preset", 1, 760);
        equal("single-white temperature", read(STATE + 4, 2), 1000);
        call(0x15520, STATE);
        equal("preset white output target", read(0x847c6e, 2), 760);
        byte[] snapshot = nv.get(SNAPSHOT);
        if (snapshot == null) throw new IllegalStateException("status 8 snapshot missing");
        equal("status 8 saved normal default", (snapshot[7] & 255) + ((snapshot[8] & 255) << 8), 1000);
        install(1, 0);
        light("fresh install reads saved default", 1, 1000);
    }

    private void countdownAcrossRestart() throws Exception {
        nv.clear();
        eraseFlashSector(0xf9000);
        install(1, 0);
        write(POLICY + 4, 1, 1);
        write(STATE + 2, 2, 371);
        equal("arm three seconds before snapshot", call(0x1800c, 3), 0);
        equal("countdown running at save", read(0x847c18, 4), 3);
        equal("save light while timer is active", call(0x18c64), 0);
        install(1, 0); // Fresh CPU and RAM, same synthetic NV records.
        call(0x1a1d0);
        light("saved level after restart", 1, 371);
        equal("restored countdown", read(0x847c18, 4), 0);
        for (int ms = 0; ms <= 4100; ms += 10) pump(ms * 16000);
        equal("old deadline remains disarmed", read(0x847c18, 4), 0);
        light("past the old deadline", 1, 371);
    }

    @Override public void run() throws Exception {
        try {
            install(1, 0);
            capture();
            install(1, 0);
            light("snapshot loaded", 0, 335);
            callUntil(0x1a1d0, 0x18d5c);
            int applied = reg("r0");
            equal("ordinary restart requests on", read(applied, 1), 1);
            equal("ordinary restart requests white", read(applied + 1, 1), 0);
            equal("ordinary restart supplies remembered brightness", read(applied + 2, 2), 335);
            equal("ordinary restart requests reports", reg("r1"), 1);
            equal("ordinary restart apply flag", reg("r2"), 0);
            equal("ordinary restart save flag", reg("r3"), 0);
            resumeUntil(RETURN);
            light("ordinary restart", 1, 335);
            install(0, 0);
            light("before default policy", 0, 335);
            call(0x1a1d0);
            light("profile default mode", 1, 1000);
            byte[] snapshot = nv.get(SNAPSHOT);
            equal("save gate", call(0x1a0d0), 0);
            equal("no-op save result", call(0x18c64), 0);
            if (nv.get(SNAPSHOT) != snapshot) throw new IllegalStateException("unexpected snapshot write");
            install(1, 1);
            call(0x1a1d0);
            light("quiet restart", 0, 335);
            // Simulate the first settings timer running before a second power cut.
            int quietDeadline = 0x845250 + (35 + 0x17) * 8 + 4;
            equal("quiet timer first deadline", read(quietDeadline, 4), 50);
            call(0x1a044);
            equal("quiet counter in RAM after write", read(POLICY + 1, 1), 0);
            equal("quiet counter expiry deadline", read(quietDeadline, 4), 5000);
            install(1, 0);
            call(0x1a1d0);
            equal("persisted quiet setting overrides profile", read(POLICY, 1), 1);
            light("quick second restart", 1, 335);
            // Let a subsequent off-state restart run both callbacks before power cuts.
            call(0x1a044);
            install(1, 0);
            call(0x1a1d0);
            light("quiet restart after counter clear", 0, 335);
            call(0x1a044);
            call(0x1a044);
            install(1, 0);
            call(0x1a1d0);
            light("full quiet timer cycle preserves off", 0, 335);
            // Configure a 42% startup level using the original policy setter.
            call(0x1a0a0, 0);
            int command = BUFFER + 0x40;
            write(command + 1, 1, 2);
            write(command + 8, 1, 1);
            write(command + 9, 1, 164);
            call(0x1a110, command, 12);
            call(0x1a078); // Deliver the policy-save callback before resetting RAM.
            install(1, 0);
            light("before custom policy", 0, 335);
            call(0x1a1d0);
            light("custom policy", 1, 420);
            nv.get(SNAPSHOT)[0] ^= 1;
            install(1, 0);
            light("invalid checksum falls back to profile", 1, 1000);
            profileSelectors();
            commissioningPreset();
            applyWhiteRecord();
            countdownAcrossRestart();
            println("PASS factory power-on memory");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
