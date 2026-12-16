// Replay the daily light profile and ordinary wall-switch commands on endpoint 1.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

public class C01ZDailyLight extends C01ZZclFixture {
    private static final int PROFILE = 0x843e24, STATE = 0x843e08, ON = 0x847b28;
    private static final int PAUSED = 0x843e21, MINUTES = 0x843e02, ACTIVE = 0x845104;
    private static final LocalDateTime EPOCH = LocalDateTime.of(2000, 1, 1, 0, 0);
    private int cluster;
    @Override protected int clusterId() { return cluster; }

    private void bootLight() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
        write(ON, 1, 1);
        write(ON + 2, 2, 500);
    }

    private void time(int day, int hour, int minute) throws Exception {
        LocalDateTime when = LocalDateTime.of(2019, 1, day, hour, minute);
        write(BUFFER, 2, 7);
        write(BUFFER + 2, 1, 0);
        write(BUFFER + 3, 1, 0x23);
        write(BUFFER + 4, 4, (int)ChronoUnit.SECONDS.between(EPOCH, when));
        call(0x24760, 10, BUFFER, 8);
    }

    private void profile(int mode, int weekdays) throws Exception {
        cluster = 0x0300;
        indicate(0x11, 0xf6, 0,1,mode,weekdays,2,
                 1,8,0,0,0,0,0,20,0, 1,10,0,0,0,0,0,80,0);
        equal("daily profile enabled", read(PROFILE + 1, 1), 1);
    }

    private static final int EVALUATE = 57, RAMP = 55, PAUSE_TICK = 48;
    private static final int TIMERS = 0x845250;

    // Advance one scheduled callback, with its timer state verified before delivery.
    private void fire(int slot, int callback) throws Exception {
        equal("timer armed", read(ACTIVE + slot, 1), 1);
        equal("registered timer callback", read(TIMERS + slot * 8, 4), callback | 1);
        call(callback);
    }

    private void phaseAt(int hour, int level, int from, int to) throws Exception {
        bootLight();
        profile(0, 127);
        time(7, hour, 0);
        fire(EVALUATE, 0x1ba7c);
        equal("daily profile brightness", read(ON + 2, 2), level);
        equal("active phase", read(STATE + 17, 1), from);
        equal("next phase", read(STATE + 18, 1), to);
    }

    private void manualLevel() throws Exception {
        cluster = 8;
        indicate(0x01, 4, 192, 0, 0);
        response(0x0b, 4, 0);
        equal("manual brightness", read(ON + 2, 2), 756);
    }

    private void overrideAtNight() throws Exception {
        bootLight();
        profile(0, 127);
        time(7, 23, 58);
        fire(EVALUATE, 0x1ba7c);
        fire(EVALUATE, 0x1ba7c);
        equal("phase ramp armed before manual change", read(ACTIVE + RAMP, 1), 1);
        manualLevel();
        equal("profile still enabled", read(PROFILE + 1, 1), 1);
        equal("phase ramp cancelled", read(ACTIVE + RAMP, 1), 0);
        equal("evaluation cancelled", read(ACTIVE + EVALUATE, 1), 0);
        equal("minute callback period", read(TIMERS + PAUSE_TICK * 8 + 4, 4), 60000);
        equal("minutes to midnight", read(MINUTES, 2), 2);
        for (int remaining : new int[]{1, 0}) {
            fire(PAUSE_TICK, 0x1b858);
            equal("minutes remaining", read(MINUTES, 2), remaining);
            equal("override still active", read(PAUSED, 1), 1);
            equal("manual level retained", read(ON + 2, 2), 756);
        }
        time(8, 0, 1);
        fire(PAUSE_TICK, 0x1b858);
        equal("override released", read(PAUSED, 1), 0);
        equal("minute timer stopped", read(ACTIVE + PAUSE_TICK, 1), 0);
        equal("next evaluation delay", read(TIMERS + EVALUATE * 8 + 4, 4), 10000);
        fire(EVALUATE, 0x1ba7c);
        equal("first evaluation computes the next target", read(STATE + 3, 2), 417);
        equal("evaluation leaves output for the ramp", read(ON + 2, 2), 756);
    }

    private void restartDuringOverride() throws Exception {
        bootLight();
        profile(0, 2); // Monday only.
        time(7, 9, 0);
        fire(EVALUATE, 0x1ba7c);
        manualLevel();
        equal("override active before restart", read(PAUSED, 1), 1);
        equal("minutes to midnight before restart", read(MINUTES, 2), 900);

        bootLight(); // New CPU and RAM, same emulated settings sector.
        call(0x1c214);
        equal("restored profile enabled", read(PROFILE + 1, 1), 1);
        equal("restored weekday mask", read(PROFILE + 3, 1), 2);
        equal("restored phase count", read(PROFILE + 4, 1), 2);
        equal("override cleared at boot", read(PAUSED, 1), 0);
        equal("countdown cleared", read(MINUTES, 2), 0);
        equal("no override timer after boot", read(ACTIVE + PAUSE_TICK, 1), 0);
        equal("initial evaluation interval", read(TIMERS + EVALUATE * 8 + 4, 4), 10000);
        write(ON + 2, 2, 612); // Distinguishes an actual output change from the initial level.
        call(0x24a50, BUFFER);
        equal("initial year", read(BUFFER, 2), 2000);
        callUntil(0x1ba7c, 0x14b14);
        equal("first retry slot", reg("r0"), 22);
        equal("initial retry delay requested", reg("r1"), 1000);
        resumeUntil(reg("lr") & ~1);
        resumeUntil(0x14b14);
        equal("second retry slot", reg("r0"), 22);
        equal("replacement retry delay", reg("r1"), 10000);
        resumeUntil(RETURN);
        equal("level retained without a valid clock", read(ON + 2, 2), 612);
        equal("final interval without a valid clock", read(TIMERS + EVALUATE * 8 + 4, 4), 10000);
        time(8, 9, 0);
        fire(EVALUATE, 0x1ba7c);
        equal("Tuesday excluded after restart", read(ON + 2, 2), 612);
        time(14, 9, 0);
        fire(EVALUATE, 0x1ba7c);
        equal("Monday resumes interpolated brightness", read(ON + 2, 2), 500);
    }

    private void replacePausedProfile(boolean enabled) throws Exception {
        bootLight();
        profile(0, 2);
        time(7, 9, 0);
        manualLevel();
        equal("override timer active before editing", read(ACTIVE + PAUSE_TICK, 1), 1);

        cluster = 0x0300;
        indicate(0x11, 0xf6, 0, enabled ? 1 : 0, 0, 2, 2,
                 1,8,0,0,0,0,0,30,0, 1,10,0,0,0,0,0,90,0);
        equal("old override cleared immediately", read(PAUSED, 1), 0);
        equal("old countdown cleared", read(MINUTES, 2), 0);
        equal("cleanup tick pending", read(ACTIVE + PAUSE_TICK, 1), 1);
        fire(PAUSE_TICK, 0x1b858);
        equal("cleanup tick stopped", read(ACTIVE + PAUSE_TICK, 1), 0);
        equal("evaluation follows new enable flag", read(ACTIVE + EVALUATE, 1), enabled ? 1 : 0);
        if (enabled) {
            fire(EVALUATE, 0x1ba7c);
            equal("new profile replaces manual brightness", read(ON + 2, 2), 600);
        }
        bootLight();
        call(0x1c214);
        equal("edited enable flag survived restart", read(PROFILE + 1, 1), enabled ? 1 : 0);
        equal("edited brightness survived restart", read(PROFILE + 12, 1), 30);
        equal("startup obeys edited flag", read(ACTIVE + EVALUATE, 1), enabled ? 1 : 0);
    }

    private void stopProfileInModeThree() throws Exception {
        bootLight();
        profile(0, 127);
        time(7, 9, 0);
        fire(EVALUATE, 0x1ba7c);
        fire(EVALUATE, 0x1ba7c);
        for (int mode : new int[]{0, 1, 2, 3}) {
            write(ON + 1, 1, mode);
            if (mode == 3) {
                callUntil(0xfea0, 0x1c2f0);
                resumeUntil(0x1c1f0);
                resumeUntil(0x185d8);
                resumeUntil(RETURN);
            } else {
                call(0xfea0);
            }
            equal("mode-dependent ramp cancellation", read(ACTIVE + RAMP, 1), mode == 3 ? 0 : 1);
        }
        equal("evaluation stopped", read(ACTIVE + EVALUATE, 1), 0);
        equal("profile still enabled", read(PROFILE + 1, 1), 1);
        equal("stop does not create an override", read(PAUSED, 1), 0);
        equal("stop does not arm midnight timer", read(ACTIVE + PAUSE_TICK, 1), 0);
        bootLight();
        call(0x1c214);
        equal("saved profile still enabled after stop", read(PROFILE + 1, 1), 1);
        equal("boot rearms the stopped profile", read(ACTIVE + EVALUATE, 1), 1);
    }

    private void extendedCommand(int command, int startOn, int endOn) throws Exception {
        bootLight();
        profile(0, 2); // Monday.
        time(7, 23, 59);
        cluster = 6;
        write(ON, 1, startOn);
        int[] payload = command == 0x42 ? new int[]{0,10,0,5,0} :
                        command == 0x40 ? new int[]{0,0} : new int[]{};
        int msg = prepareIndication(2, 0x1234, 1, command, payload);
        callUntil(0x3f754, 0x10e28, msg);
        int caller = reg("lr") & ~1;
        if (command == 0x41 || command == 0x42) {
            resumeUntil(0x10ea0);
            resumeUntil(caller);
            equal("application returned unhandled", reg("r0"), 1);
            resumeUntil(0x3edd4);
            equal("cluster supplied success", reg("r2"), 0);
        }
        resumeUntil(RETURN);
        response(0x0b, command, 0);
        equal("light state after command", read(ON, 1), endOn);
        equal("profile paused", read(PAUSED, 1), 1);
        equal("manual minutes to midnight", read(MINUTES, 2), 1);
    }

    private void quarterHourMode() throws Exception {
        bootLight();
        profile(15, 127);
        time(7, 7, 59);
        fire(EVALUATE, 0x1ba7c);
        equal("previous phase", read(ON + 2, 2), 800);
        time(7, 8, 0);
        fire(EVALUATE, 0x1ba7c);
        equal("ramp startup delay", read(TIMERS + RAMP * 8 + 4, 4), 1000);
        for (int i = 0; i < 16; i++) {
            fire(RAMP, 0x1b950);
            equal("phase brightness after ramp tick", read(ON + 2, 2), Math.max(200, 760 - 40 * i));
            equal("phase ramp interval", read(TIMERS + RAMP * 8 + 4, 4), 60000);
        }
    }

    @Override public void run() throws Exception {
        try {
            phaseAt(8, 200, 0, 1);
            phaseAt(9, 500, 0, 1);
            phaseAt(10, 800, 1, 0);
            phaseAt(21, 500, 1, 0);
            phaseAt(7, 227, 1, 0);
            overrideAtNight();
            extendedCommand(0, 1, 0);
            extendedCommand(1, 0, 1);
            extendedCommand(2, 1, 0);
            extendedCommand(0x40, 1, 0);
            for (int command : new int[]{0x41, 0x42}) {
                extendedCommand(command, 0, 0);
                extendedCommand(command, 1, 1);
            }
            bootLight();
            profile(0, 2);
            time(8, 23, 59); // Tuesday, outside the schedule.
            manualLevel();
            equal("no suspension on excluded weekday", read(PAUSED, 1), 0);
            equal("no minute timer on excluded weekday", read(ACTIVE + PAUSE_TICK, 1), 0);
            quarterHourMode();
            restartDuringOverride();
            stopProfileInModeThree();
            replacePausedProfile(true);
            replacePausedProfile(false);
            println("PASS factory daily lighting overrides");
        } finally {
            if (cpu != null) cpu.dispose();
        }
    }
}
