// Replay short Zigbee dimmer steps from the bottom of the stock white range.
// @category C01Z
public class C01ZLowLevelSteps extends C01ZDimmer {
    private void startAtMinimum() throws Exception {
        fresh();
        indicate(0x11, 4, 1, 0, 0);
        advance(300);
        expect("minimum stable level", 1, 10, 10, 1);
    }

    private void smallSteps(boolean sendStop) throws Exception {
        startAtMinimum();
        for (int step = 1; step <= 5; step++) {
            indicate(0x01, 2, 0, 1, 0, 0);
            response(0x0b, 2, 0);
            readCurrentLevel(1);
            advance(250);
            if (sendStop) indicate(0x11, 3);
            expect("repeated one-level Step", 1, 10, 10, 1);
            readCurrentLevel(1);
        }
    }

    private void approachFromAbove() throws Exception {
        startAtMinimum();
        indicate(0x11, 2, 0, 2, 0, 0);
        advance(250);
        expect("step from 1 to 3", 1, 12, 12, 3);
        indicate(0x11, 2, 1, 1, 0, 0);
        advance(250);
        expect("step down to 2", 1, 10, 10, 2);
        indicate(0x01, 2, 1, 1, 0, 0);
        response(0x0b, 2, 0);
        advance(250);
        expect("one-level step down from 2 retains the reported 2", 1, 10, 10, 2);
        indicate(0x11, 2, 0, 1, 0, 0);
        advance(250);
        expect("step up from same PWM but reported level 2", 1, 12, 12, 3);
    }

    private void stepsBeforeFirstPwmChange() throws Exception {
        startAtMinimum();
        // Move past the shared output of levels 1 and 2 before stepping by ones.
        indicate(0x01, 2, 0, 2, 0, 0);
        response(0x0b, 2, 0);
        for (int level = 3; level <= 6; level++) {
            readCurrentLevel(level);
            equal("PWM before scheduler tick", read(0x8007a4, 2), 480);
            if (level < 6) {
                indicate(0x01, 2, 0, 1, 0, 0);
                response(0x0b, 2, 0);
            }
        }
        advance(300);
        expect("three further steps settle at level 6", 1, 24, 24, 6);
    }

    private void absoluteLevelSweep() throws Exception {
        startAtMinimum();
        int previous = read(0x8007a4, 2);
        int distinctOutputs = 1;
        for (int level = 2; level <= 254; level++) {
            // Each batch gets a fresh temporary fixture heap. Enter it at the
            // preceding level so every measured command is still a one-level rise.
            if (level > 2 && (level - 2) % 32 == 0) {
                fresh();
                indicate(0x11, 4, level - 1, 0, 0);
                advance(1200);
                equal("batch starts at preceding PWM", read(0x8007a4, 2), previous);
            }
            indicate(0x11, 4, level, 0, 0); // Move to Level with On/Off, zero transition.
            advance(150);
            int target = Math.max(10, (level * 1000 + 127) / 254);
            int expectedReadback = level == 2 ? 1 : level;
            expect("steady level " + level, 1, target, target, expectedReadback);
            int compare = read(0x8007a4, 2);
            if (compare > previous) distinctOutputs++;
            previous = compare;
        }
        equal("distinct positive PWM outputs from 254 levels", distinctOutputs, 253);
    }

    private void traceSingleStep() throws Exception {
        startAtMinimum();
        int message = prepareIndication(2, 0x1234, 0x01, 2, 0, 1, 0, 0, 1, 0);
        callUntil(0x3f754, 0x10e28, message);
        int outerSp = reg("sp"), caller = reg("lr") & ~1;
        resumeUntil(0x11a1a);
        resumeUntil(0xe374);
        equal("level options cluster", reg("r0"), 8);
        equal("Step options mask", reg("r1"), 1);
        equal("Step options override", reg("r2"), 0);
        resumeUntil(0xeed4);
        equal("requested level from Step", reg("r1"), 2);
        resumeUntil(0x16f94);
        equal("clamped internal target", reg("r0"), 10);
        resumeUntil(0xef7a);
        equal("unchanged applied level", reg("r0"), 1);
        resumeUntil(0x10f82);
        int row = reg("r5"), index = reg("r6");
        resumeUntil(0x10f8a);
        equal("next Level Control row", reg("r5"), row + 8);
        equal("next row index", reg("r6"), index + 1);
        resumeUntil(0x10ea2);
        resumeUntil(caller);
        equal("restored application dispatcher stack", reg("sp"), outerSp);
        resumeUntil(RETURN);
        response(0x0b, 2, 0);
        readCurrentLevel(1);
    }

    private void switchCycleAtLevelTwo() throws Exception {
        startAtMinimum();
        indicate(0x11, 4, 3, 0, 0);
        advance(250);
        indicate(0x11, 2, 1, 1, 0, 0);
        advance(250);
        expect("reported 2 before power commands", 1, 10, 10, 2);
        onOff(0);
        advance(300);
        expect("Off preserves level 2", 0, 10, 0, 2);
        readCurrentLevel(2);
        onOff(1);
        advance(300);
        expect("On restores the shared minimum output", 1, 10, 10, 2);
        readCurrentLevel(2);
        indicate(0x11, 2, 0, 1, 0, 0);
        advance(250);
        expect("Step after switching starts at 2", 1, 12, 12, 3);
    }

    private void lowLevelWhileOff(int executeIfOff) throws Exception {
        startAtMinimum();
        onOff(0);
        advance(300);
        int message = prepareIndication(2, 0x1234, 0x01, 0, 3, 0, 0, 1, executeIfOff);
        callUntil(0x3f754, 0x11a0c, message);
        resumeUntil(0x10fb6);
        equal("Move to Level options mask", reg("r1"), 1);
        equal("Move to Level options override", reg("r2"), executeIfOff);
        resumeUntil(0x10fc8);
        equal("resolved ExecuteIfOff", reg("sl"), executeIfOff);
        resumeUntil(executeIfOff == 1 ? 0xeed4 : 0x10f82);
        resumeUntil(RETURN);
        response(0x0b, 0, 0);
        int target = executeIfOff == 1 ? 12 : 10;
        int level = executeIfOff == 1 ? 3 : 1;
        advance(300);
        expect("selected output while off", 0, target, 0, level);
        onOff(1);
        advance(300);
        expect("low level applied on next On", 1, target, target, level);
    }

    private void optionBytesWhileOff() throws Exception {
        startAtMinimum();
        onOff(0);
        advance(300);
        int previous = 1;
        // Stored Options, command mask, override, requested level, applied by the endpoint.
        int[][] cases = {{0, 3, 1, 80, 0}, {0, 1, 3, 80, 0}, {0, 1, 1, 80, 1},
                         {2, 0, 0, 100, 1}, {2, 3, 0, 120, 1}, {2, 1, 0, 150, 0},
                         {2, 1, 3, 150, 0}, {3, 1, 1, 160, 1}};
        for (int[] c : cases) {
            indicate(0x10, 2, 15, 0, 0x18, c[0]);
            response(4, 0);
            equal("stored complete Options byte", stackAttribute(8, 15, 1), c[0]);
            indicate(1, 0, c[3], 0, 0, c[1], c[2]);
            response(0x0b, 0, 0);
            if (c[4] == 1) previous = c[3];
            readCurrentLevel(previous);
            advance(100);
            equal("option change keeps switch off", stackAttribute(6, 0, 1), 0);
            equal("option change keeps PWM dark", read(0x8007a4, 2), 0);
        }
        onOff(1);
        advance(1200);
        equal("On uses last accepted level", read(0x8007a4, 2), 630 * 48);
    }

    private void deliveredCommand(int sequence, int command, int... payload) throws Exception {
        int message = prepareIndication(2, 0x1234, 1, command, payload);
        write(message + 0x26, 1, sequence);
        call(0x3f754, message);
        if (outboundFrame == null) throw new IllegalStateException("missing default response");
        equal("response sequence", outboundFrame[1] & 255, sequence);
        equal("default response", outboundFrame[2], 0x0b);
        equal("acknowledged command", outboundFrame[3], command);
        equal("success", outboundFrame[4], 0);
    }

    private void repeatedTransactions() throws Exception {
        fresh();
        indicate(0x11, 4, 60, 0, 0);
        advance(800);
        for (int i = 1; i <= 2; i++) {
            deliveredCommand(180, 2, 0, 10, 0, 0);
            equal("target after each delivered step", stackAttribute(8, 0, 1), 60 + 10 * i);
        }
        deliveredCommand(179, 2, 0, 10, 0, 0);
        readCurrentLevel(90);
        advance(800);
        equal("settled PWM after three steps", read(0x8007a4, 2), 354 * 48);
        cluster = 6;
        deliveredCommand(178, 2);
        equal("first toggle turned off", stackAttribute(6, 0, 1), 0);
        advance(800);
        equal("first toggle reached zero PWM", read(0x8007a4, 2), 0);
        deliveredCommand(178, 2);
        equal("repeated toggle turned on", stackAttribute(6, 0, 1), 1);
        advance(800);
        equal("second toggle restored output", read(0x8007a4, 2), 354 * 48);
        cluster = 8;
        extendedLevelCommand(6, 0x118da, 0, 10, 0, 0);
        readCurrentLevel(100);
        extendedLevelCommand(5, 0x11932, 0, 32);
        extendedLevelCommand(7, 0x10f7c);
        extendedLevelCommand(0xf0, 0xe9e0, 0xf4, 1);
        equal("vendor command selected half brightness", read(0x847b2a, 2), 500);
    }

    private void extendedLevelCommand(int command, int branch, int... payload) throws Exception {
        int msg = prepareIndication(2, 0x1234, 1, command, payload);
        callUntil(0x3f754, 0x11862, msg);
        equal("command ID at extended level branch", reg("r3"), command);
        resumeUntil(branch);
        resumeUntil(RETURN);
        response(0x0b, command, 0);
    }

    @Override public void run() throws Exception {
        try {
            absoluteLevelSweep();
            optionBytesWhileOff();
            repeatedTransactions();
            smallSteps(false);
            smallSteps(true);
            approachFromAbove();
            stepsBeforeFirstPwmChange();
            switchCycleAtLevelTwo();
            traceSingleStep();
            lowLevelWhileOff(0);
            lowLevelWhileOff(1);
            println("PASS factory low-level steps");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
