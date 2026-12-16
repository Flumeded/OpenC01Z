// Replay scene recall between starting a countdown and its original deadline.
// @category C01Z
public class C01ZSceneCountdown extends C01ZDimmer {
    private static final int ON = 0x847b28, REMAINING = 0x847c18, PWM = 0x8007a4;

    private void verifyState(String step, int scene, int on, int level, int remaining) throws Exception {
        equal(step + " remaining", read(REMAINING, 4), remaining);
        equal(step + " engine OnOff", read(ON, 1), on);
        equal(step + " OnOff attribute", stackAttribute(6, 0, 1), on);
        equal(step + " reported level", stackAttribute(8, 0, 1), level);
        equal(step + " scene valid", stackAttribute(5, 3, 1), 1);
        equal(step + " current scene", stackAttribute(5, 1, 1), scene);
    }

    private void commandWithTimerReport(int value, int sceneDraw, int command, int... payload) throws Exception {
        int input = prepareIndication(2, 0x1234, 0x11, command, payload);
        if (sceneDraw >= 0) {
            callUntil(0x3f754, 0x11ff0, input); // Immediately after the bounded random draw.
            cpu.writeRegister("r0", sceneDraw);
            resumeUntil(0xdddc);
        } else {
            callUntil(0x3f754, 0xdddc, input);
        }
        equal("requested countdown report", reg("r2"), value);
        int delay = reg("r1") & 0xffff;
        equal("16-bit report delay", delay, sceneDraw < 0 ? 0 : (36000 + sceneDraw) & 0xffff);
        resumeUntil(0xddf6);
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        equal("report delay guard destination", (int)cpu.getExecutionAddress().getOffset(),
            delay >= 35000 ? 0xde48 : 0xddf8);
        if (delay >= 35000) {
            resumeUntil(RETURN);
            return;
        }
        resumeUntil(0xde44); // Report just before application submission.
        int record = reg("r0");
        equal("report cluster", read(record + 0x16, 2), 6);
        equal("report attribute", read(record + 0x20, 2), 0xf000);
        equal("report uint32 type", read(record + 0x22, 1), 0x23);
        equal("report length", read(record + 0x23, 1), 4);
        equal("reported seconds", read(record + 0x24, 4), value);
        resumeUntil(RETURN);
    }

    private void trial(boolean stored, boolean lit, int sceneDraw) throws Exception {
        fresh();
        final int scene = lit ? 11 : 12;
        if (stored) {
            indicate(0x11, 4, 127, 0, 0);
            advance(800);
            if (!lit) { onOff(0); advance(800); }
            cluster = 5;
            indicate(0x11, 4, 0, 0, scene);
            response(4, 0, 0, 0, scene);
        } else {
            cluster = 5;
            indicate(0x11, 0x40, 0, 0, scene, 0, 0, 0, 6, 0, 1, lit ? 1 : 0, 8, 0, 1, 127);
            response(0x40, 0, 0, 0, scene);
        }

        cluster = 8;
        indicate(0x11, 4, 192, 0, 0);
        advance(800);
        if (lit) { onOff(0); advance(800); }
        equal("light starts opposite to scene", read(ON, 1), lit ? 0 : 1);
        cluster = 6;
        commandWithTimerReport(2, -1, 0xf0, 2, 0, 0, 0);
        equal("two seconds armed", read(REMAINING, 4), 2);
        advance(600);
        cluster = 5;
        commandWithTimerReport(0, sceneDraw, 5, 0, 0, scene);
        int level = lit ? 127 : 192; // An Off scene leaves the last used brightness in place.
        verifyState("recall", scene, lit ? 1 : 0, level, 2);
        cluster = 6;
        indicate(0x10, 0, 0, 0xf0);
        response(1, 0, 0xf0, 0, 0x23, 2, 0, 0, 0);
        advance(1150);
        verifyState("before the original deadline", scene, lit ? 1 : 0, level, 1);
        equal("PWM at 1750 ms", read(PWM, 2), lit ? 24000 : 0);
        advance(550);
        verifyState("past the original deadline", scene, lit ? 0 : 1, level, 0);
        advance(800);
        verifyState("settled after expiry", scene, lit ? 0 : 1, level, 0);
        equal("settled PWM", read(PWM, 2), lit ? 0 : 36288);
    }

    @Override public void run() throws Exception {
        try {
            trial(true, true, 0);
            trial(true, false, 29535);
            trial(false, true, 29536);
            trial(false, false, 29999);
            println("PASS factory scene countdown");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
