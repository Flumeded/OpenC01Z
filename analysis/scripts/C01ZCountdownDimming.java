// Test which normal dimmer commands preserve an armed factory countdown.
// @category C01Z
public class C01ZCountdownDimming extends C01ZDimmer {
    private static final int REMAINING = 0x847c18, ON = 0x847b28;
    private enum Timer { EXPIRES, CANCELLED_AT_START, CANCELLED_DURING_FADE }
    private void trial(String label, Timer timer, boolean initiallyOn, int command, int... payload) throws Exception {
        fresh();
        indicate(0x11, 4, 127, 0, 0);
        advance(800);
        if (!initiallyOn) { onOff(0); advance(800); }
        equal("initial state", read(ON, 1), initiallyOn ? 1 : 0);
        cluster = 6;
        indicate(0x11, 0xf0, 3, 0, 0, 0);
        equal("countdown armed", read(REMAINING, 4), 3);
        cluster = 8;
        indicate(0x11, command, payload);
        int immediate = read(REMAINING, 4), atStart = read(ON, 1);
        advance(1500);
        int halfway = read(REMAINING, 4), atHalf = read(ON, 1);
        advance(2000);
        equal("timer idle after deadline", read(REMAINING, 4), 0);
        equal(label + " timer on receipt", immediate, timer == Timer.CANCELLED_AT_START ? 0 : 3);
        equal(label + " light on receipt", atStart, 1);
        equal(label + " timer at 1.5 s", halfway, timer == Timer.EXPIRES ? 2 : 0);
        equal(label + " light at 1.5 s", atHalf, timer == Timer.CANCELLED_DURING_FADE ? 0 : 1);
        equal(label + " light at 3.5 s", read(ON, 1), timer == Timer.CANCELLED_AT_START ? 1 : 0);
        equal(label + " reported OnOff after deadline", stackAttribute(6, 0, 1), read(ON, 1));
    }
    @Override public void run() throws Exception {
        try {
            trial("level_while_on", Timer.EXPIRES, true, 0, 192, 0, 0);
            trial("level_onoff_while_on", Timer.EXPIRES, true, 4, 192, 0, 0);
            trial("level_onoff_from_off", Timer.EXPIRES, false, 4, 192, 0, 0);
            trial("level_onoff_to_zero", Timer.CANCELLED_DURING_FADE, true, 4, 0, 0, 0);
            trial("move_up_from_off", Timer.CANCELLED_AT_START, false, 5, 0, 200);
            trial("move_up_while_on", Timer.EXPIRES, true, 5, 0, 200);
            trial("move_down_plain", Timer.EXPIRES, true, 1, 1, 200);
            trial("move_down_onoff", Timer.CANCELLED_DURING_FADE, true, 5, 1, 200);
            trial("step_up_onoff_from_off", Timer.EXPIRES, false, 6, 0, 32, 0, 0);
            trial("stop_onoff", Timer.EXPIRES, true, 7);
            println("PASS countdown and dimmer interaction");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
