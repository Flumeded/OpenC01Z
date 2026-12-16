// Replay Level Control commands through the factory single-white endpoint.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZDimmer extends C01ZZclFixture {
    private static final int ON = 0x847b28, TARGET = ON + 2, APPLIED = 0x847c80, PWM = 0x8007a4;
    protected int cluster = 8;
    private int ms;
    @Override protected int clusterId() { return cluster; }

    private void install() throws Exception {
        startup("c", 0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        // Ready light engine, previous state on, initialized single-white PB4 output.
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(ON, 1, 1);
        write(0x843a1c, 1, 1);
        write(0x843a15, 1, 1);
        write(0x843a17, 1, 255);
        write(0x8439a0, 1, 1);
        write(0x84385c, 1, 1);
        write(0x843848, 1, 8);
        write(0x843860, 4, 48000);
        write(0x843890, 1, 1);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
    }

    protected void advance(int delta) throws Exception {
        int end = ms + delta;
        while (ms < end) {
            ms = Math.min(end, ms + 5);
            write(0x800740, 4, ms * 16000);
            call(0x2b53c);
        }
    }
    protected void onOff(int command) throws Exception {
        cluster = 6;
        indicate(0x11, command);
        cluster = 8;
    }

    protected void expect(String label, int on, int target, int applied, int level) throws Exception {
        equal(label + " OnOff", read(ON, 1), on);
        equal(label + " target", read(TARGET, 2), target);
        equal(label + " applied", read(APPLIED, 2), applied);
        equal(label + " CurrentLevel", stackAttribute(8, 0, 1), level);
        equal(label + " PWM compare", read(PWM, 2), applied * 48);
    }

    protected void readCurrentLevel(int expected) throws Exception {
        indicate(0x10, 0, 0, 0);
        response(1, 0, 0, 0, 0x20, expected);
    }

    private void identifyOutput(int duration, int expectedMin, int expectedMax, int expectedEnd) throws Exception {
        int minimum = 48000, maximum = 0;
        for (int elapsed = 5; elapsed <= duration; elapsed += 5) {
            advance(5);
            int value = read(PWM, 2);
            minimum = Math.min(minimum, value);
            maximum = Math.max(maximum, value);
        }
        equal("lowest Identify PWM", minimum, expectedMin);
        equal("highest Identify PWM", maximum, expectedMax);
        equal("last Identify PWM sample", read(PWM, 2), expectedEnd);
    }

    private void prepareIdentify() throws Exception {
        fresh();
        callUntil(0x109a8, 0x109b0); // Register the factory lighting observer for cluster 3.
        indicate(0x11, 4, 100, 0, 0);
        advance(800);
        expect("settled before Identify", 1, 394, 394, 100);
        cluster = 3;
        equal("Identify server", read(call(0x3c8cc, 1, 3) + 4, 4), 0x40ef5);
    }

    private int[] identifyTrace(int command, int argument) throws Exception {
        prepareIdentify();
        indicate(0x11, command, argument, 0);
        equal("IdentifyTime after delivery", stackAttribute(3, 0, 2), command == 0 ? argument : 0);
        int[] trace = new int[800];
        for (int i = 0; i < trace.length; i++) {
            advance(5);
            trace[i] = read(PWM, 2);
        }
        expect("light state four seconds after Identify", 1, 394, 394, 100);
        if (command == 0 && argument == 30) {
            int remaining = stackAttribute(3, 0, 2);
            if (remaining <= 0 || remaining >= 30)
                throw new IllegalStateException("unexpected IdentifyTime after four seconds: " + remaining);
            indicate(0x11, 1);
            response(0, remaining, 0);
        }
        return trace;
    }

    private void compareIdentifyEffects() throws Exception {
        int[] baseline = identifyTrace(0, 1);
        for (int[] request : new int[][]{{0, 0}, {0, 30}, {0x40, 0}, {0x40, 1},
                {0x40, 2}, {0x40, 0x0b}, {0x40, 0xfe}, {0x40, 0xff}}) {
            int[] actual = identifyTrace(request[0], request[1]);
            int reference = 0, largestOffset = 0, changes = 0;
            for (int i = 0; i < actual.length; i++) {
                if (i > 0 && actual[i] == actual[i - 1]) continue;
                if (i > 0) {
                    int previous = baseline[reference];
                    while (reference < baseline.length && baseline[reference] == previous) reference++;
                    changes++;
                }
                if (reference >= baseline.length) throw new IllegalStateException("extra PWM change");
                equal("Identify PWM at change " + changes, actual[i], baseline[reference]);
                largestOffset = Math.max(largestOffset, Math.abs(i - reference) * 5);
            }
            for (int i = reference; i < baseline.length; i++)
                equal("complete Identify ramp", baseline[i], actual[actual.length - 1]);
            println("Identify trace " + request[0] + "/" + request[1] + " changes " + changes + " maximum shift ms " + largestOffset);
        }
        equal("highest Identify PWM", java.util.Arrays.stream(baseline).max().getAsInt(), 48000);
        equal("lowest Identify PWM", java.util.Arrays.stream(baseline).min().getAsInt(), 4800);
    }

    private void identifyWhileLit() throws Exception {
        prepareIdentify();
        indicate(0x11, 0, 3, 0);
        equal("IdentifyTime", stackAttribute(3, 0, 2), 3);
        indicate(0x11, 1);
        response(0, 3, 0);
        identifyOutput(1000, 18912, 48000, 42240);
        equal("IdentifyTime at the one-second sample", stackAttribute(3, 0, 2), 3);
        indicate(0x11, 0x40, 0, 0); // Trigger Effect, Blink, during an active effect.
        identifyOutput(2000, 4800, 42240, 18912);
        equal("IdentifyTime at the three-second sample", stackAttribute(3, 0, 2), 1);
        indicate(0x11, 1);
        response(0, 1, 0);
        identifyOutput(5000, 18912, 18912, 18912);
        equal("IdentifyTime expired", stackAttribute(3, 0, 2), 0);
        indicate(0x11, 1);
        if (outboundFrame != null) throw new IllegalStateException("idle Identify Query replied");
        expect("after Identify", 1, 394, 394, 100);
    }

    private void requestedTransitions() throws Exception {
        // No scheduler ticks between requests, so the in-flight adjustment stays zero.
        int[] requested = {0, 7, 9, 10, 11, 15, 0xffff};
        int[] stored = {0, 7, 9, 0, 11, 15, 0xffff};
        for (int i = 0; i < requested.length; i++) {
            int duration = requested[i];
            indicate(0x11, 0, 127, duration, duration >>> 8);
            equal("stored transition for " + duration, read(0x843c16, 2), stored[i]);
        }
    }

    private void dimWhileOn() throws Exception {
        indicate(0x11, 0, 127, 0, 0); // Move to Level.
        advance(60);
        expect("absolute request during fade", 1, 500, 60, 127);
        indicate(0x11, 2, 0, 25, 0, 0); // Step from the reported 127.
        advance(60);
        expect("relative step while output is rising", 1, 598, 133, 152);
        indicate(0x11, 1, 1, 64); // Continuous move down.
        expect("move starts", 1, 10, 133, 1);
        readCurrentLevel(1);
        advance(100);
        expect("move underway", 1, 10, 121, 1);
        advance(200);
        indicate(0x11, 3);
        expect("stop captures current output", 1, 61, 61, 15);
        readCurrentLevel(15);
        advance(150);
        expect("output stays stopped", 1, 61, 61, 15);

        indicate(0x11, 4, 100, 0, 0);
        advance(800);
        expect("settled", 1, 394, 394, 100);
        indicate(0x11, 1, 0, 32);
        equal("upward move duration in tenths", read(0x843c16, 2), 48);
        expect("upward destination", 1, 1000, 394, 254);
        advance(150);
        indicate(0x11, 7); // Stop with On/Off.
        expect("second stop", 1, 409, 409, 104);
    }

    private void dimWhileOff() throws Exception {
        onOff(0);
        advance(600);
        expect("ordinary Off", 0, 409, 0, 104);
        equal("default level options", stackAttribute(8, 15, 1), 0);
        indicate(0x11, 0, 192, 0, 0);
        expect("default while off", 0, 409, 0, 104);
        indicate(0x11, 0, 192, 0, 0, 1, 0);
        expect("explicitly disabled while off", 0, 409, 0, 104);
        indicate(0x11, 0, 192, 0, 0, 1, 1);
        expect("explicitly enabled while off", 0, 756, 0, 192);
    }

    private void endpointsOfTravel() throws Exception {
        indicate(0x11, 4, 64, 0, 0);
        advance(700);
        expect("move to level with On/Off", 1, 252, 252, 64);
        indicate(0x11, 6, 1, 70, 0, 0);
        advance(1800);
        expect("step below zero with On/Off", 0, 10, 0, 1);
        indicate(0x11, 5, 0, 254);
        advance(1500);
        expect("move up from off with On/Off", 1, 1000, 1000, 254);
        indicate(0x11, 5, 1, 254);
        advance(1800);
        expect("move down with On/Off", 0, 10, 0, 1);
        indicate(0x11, 4, 64, 0, 0);
        advance(700);
        indicate(0x11, 1, 1, 254);
        advance(1800);
        expect("ordinary move down", 1, 10, 10, 1);
    }

    private void levelForNextOn() throws Exception {
        onOff(0);
        advance(600);
        // Foundation Write Attributes changes Options to ExecuteIfOff.
        indicate(0x10, 2, 15, 0, 0x18, 1);
        response(4, 0);
        equal("stored ExecuteIfOff", stackAttribute(8, 15, 1), 1);
        indicate(0x11, 0, 192, 0, 0);
        advance(80);
        expect("preselect while off", 0, 756, 0, 192);
        indicate(0x11, 0, 64, 0, 0, 1, 0);
        advance(80);
        expect("override takes precedence", 0, 756, 0, 192);
        onOff(1);
        advance(1400);
        expect("plain On uses preselected brightness", 1, 756, 756, 192);
        indicate(0x11, 2, 0, 120, 0, 0);
        advance(1000);
        expect("step saturates at 254", 1, 1000, 1000, 254);
    }

    private void compareTransitions(int duration, int expectedAt300, int expectedAt700) throws Exception {
        indicate(0x11, 0, 64, 0, 0);
        advance(700);
        expect("same initial level", 1, 252, 252, 64);
        indicate(0x11, 0, 192, duration, 0);
        equal("duration used for fade", read(0x843c16, 2), duration == 10 ? 0 : duration);
        advance(300);
        expect("300 ms into fade", 1, 756, expectedAt300, 192);
        advance(400);
        expect("700 ms into fade", 1, 756, expectedAt700, 192);
        advance(800);
        expect("settled output", 1, 756, 756, 192);
    }

    protected void fresh() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        ms = 0;
        cluster = 8;
        install();
    }

    private void loadSwitchProfile(int mode) throws Exception {
        write(0x843f8c, 1, mode);
        write(0x843f8e, 2, 800);
        write(0x847c36, 1, call(0x1e164));
        call(0x1c988);
    }

    private void expectSwitchTimes(int on, int off) throws Exception {
        equal("plain On duration", read(0x842776, 2), on);
        equal("plain Off duration", read(0x84277a, 2), off);
    }

    private void persistedSwitchTimes() throws Exception {
        fresh();
        loadSwitchProfile(1);
        expectSwitchTimes(0, 0);
        loadSwitchProfile(0);
        expectSwitchTimes(800, 800);
        // Two argument registers carry the seven-byte record 00 00 02 BC 00 01 2C.
        call(0x1c944, 0xbc020000, 0x002c0100);
        expectSwitchTimes(700, 300);
        advance(4995);
        fresh();
        loadSwitchProfile(0);
        expectSwitchTimes(800, 800);
        call(0x1c944, 0xbc020000, 0x002c0100);
        advance(5010);
        fresh();
        loadSwitchProfile(1);
        expectSwitchTimes(700, 300);
        call(0x1ca0c);
        expectSwitchTimes(0, 0);
    }

    private void switchTiming(int level, int expectedLit, int offSettled, int onSettled, int expectedChanges) throws Exception {
        fresh();
        loadSwitchProfile(0);
        indicate(0x11, 4, level, 0, 0);
        advance(1500);
        equal("settled PWM before switching", read(PWM, 2), expectedLit);
        for (int command = 0; command < 2; command++) {
            int target = command == 0 ? 0 : expectedLit;
            int last = read(PWM, 2);
            int changes = 0, first = -1, settled = -1;
            onOff(command);
            for (int elapsed = 0; elapsed <= 1200; elapsed += 5) {
                if (elapsed != 0) advance(5);
                int current = read(PWM, 2);
                if (command == 0 ? current > last : current < last)
                    throw new IllegalStateException("non-monotonic switch fade at " + elapsed);
                if (current != last) {
                    changes++;
                    if (first < 0) first = elapsed;
                }
                if (current == target && settled < 0) settled = elapsed;
                last = current;
            }
            equal("delay until first PWM change", first, command == 0 ? 35 : 40);
            equal("time to final PWM", settled, command == 0 ? offSettled : onSettled);
            equal("distinct PWM changes", changes, expectedChanges);
            equal("final PWM", last, target);
        }
    }

    private void readOnOff(int expected) throws Exception {
        indicate(0x10, 0, 0, 0);
        response(1, 0, 0, 0, 0x10, expected);
    }

    private void acknowledged(int command) throws Exception {
        indicate(0x01, command);
        response(0x0b, command, 0);
        equal("default response frame control", outboundFrame[0] & 255, 0x18);
    }

    private void beginSwitchCycle() throws Exception {
        fresh();
        loadSwitchProfile(0);
        indicate(0x11, 4, 127, 0, 0);
        advance(1500);
        equal("settled half brightness", read(PWM, 2), 24000);
        cluster = 6;
        acknowledged(0);
        readOnOff(0);
        equal("Off readback precedes output change", read(PWM, 2), 24000);
        advance(425);
        equal("Off fade complete", read(PWM, 2), 0);
        indicate(0x11, 1);
        if (outboundFrame != null) throw new IllegalStateException("unexpected immediate On response");
        readOnOff(1);
        equal("On readback precedes output change", read(PWM, 2), 0);
        advance(430);
        equal("On reached half brightness", read(PWM, 2), 24000);
    }

    private void reverseAtFadeCompletion(boolean later) throws Exception {
        beginSwitchCycle();
        if (later) advance(5);
        acknowledged(0);
        advance(5);
        if (later) {
            advance(5);
        } else {
            equal("PWM before completion callback", read(PWM, 2), 24000);
            // Follow the next scheduler tick into the old fade's completion branch.
            ms += 5;
            write(0x800740, 4, ms * 16000);
            callUntil(0x2b53c, 0x18318);
            for (String channel : new String[]{"r0", "r1", "r2", "r3"})
                equal("completion writes zero", reg(channel), 0);
            equal("fifth channel also zero", read(reg("sp"), 4), 0);
            resumeUntil(RETURN);
        }
        advance(5);
        int expectedPwm = later ? 24000 : 0;
        equal("PWM just before On", read(PWM, 2), expectedPwm);
        acknowledged(1);
        readOnOff(1);
        for (int elapsed = 0; elapsed < 5000; elapsed += 5) {
            advance(5);
            equal("PWM during five seconds after On", read(PWM, 2), expectedPwm);
        }
        equal("logical brightness target", read(TARGET, 2), 500);
        equal("brightness recorded as applied", read(APPLIED, 2), 500);
        readOnOff(1);
        acknowledged(1);
        advance(1000);
        equal("repeat On", read(PWM, 2), expectedPwm);
        cluster = 8;
        indicate(0x01, 4, 254, 0, 0);
        response(0x0b, 4, 0);
        advance(1500);
        expect("new brightness reaches output", 1, 1000, 1000, 254);
    }

    private void sequencedOnOff() throws Exception {
        fresh();
        loadSwitchProfile(0);
        indicate(0x11, 4, 127, 0, 0);
        advance(1500);
        equal("initial half-brightness PWM", read(PWM, 2), 24000);
        cluster = 6;
        // Each delivered request reverses the state, making an ignored request observable.
        int[] sequences = {200, 199, 199, 80, 79, 255, 0};
        for (int i = 0; i < sequences.length; i++) {
            int command = i % 2;
            int msg = prepareIndication(2, 0x1234, 1, command);
            write(msg + 0x14, 2, i % 2 == 0 ? 0 : 0x2345);
            write(msg + 0x26, 1, sequences[i]);
            callUntil(0x3f754, 0xe88c, msg);
            equal("OnOff handler argument", reg("r1"), command);
            resumeUntil(RETURN);
            if (outboundFrame == null) throw new IllegalStateException("missing OnOff response");
            equal("default response length", outboundFrame.length, 5);
            equal("echoed transaction sequence", outboundFrame[1] & 255, sequences[i]);
            equal("default response", outboundFrame[2] & 255, 0x0b);
            equal("acknowledged command", outboundFrame[3] & 255, command);
            equal("OnOff status", outboundFrame[4] & 255, 0);
            equal("reported OnOff attribute", stackAttribute(6, 0, 1), command);
            advance(500);
            equal("settled PWM", read(PWM, 2), command * 24000);
        }
    }

    private void defaultResponsesWhileOff() throws Exception {
        fresh();
        loadSwitchProfile(0);
        indicate(0x11, 4, 127, 0, 0);
        advance(1500);
        cluster = 6;
        acknowledged(0);
        outboundFrame = null;
        call(0x260bc, 4); // Service the unicast report queue at the same simulated time.
        if (outboundFrame == null) throw new IllegalStateException("missing OnOff report");
        equal("report cluster", outboundCluster, 6);
        equal("report frame length", outboundFrame.length, 7);
        equal("report command", outboundFrame[2] & 255, 0x0a);
        equal("report attribute low byte", outboundFrame[3] & 255, 0);
        equal("report attribute high byte", outboundFrame[4] & 255, 0);
        equal("report Boolean type", outboundFrame[5] & 255, 0x10);
        equal("reported off", outboundFrame[6] & 255, 0);
        equal("OnOff report precedes output change", read(PWM, 2), 24000);
        advance(500);
        acknowledged(1);
        advance(500);
        equal("restored before group command", read(PWM, 2), 24000);
        indicateTo(1, 0x2222, 0x01, 0);
        if (outboundFrame != null) throw new IllegalStateException("unexpected immediate group Off response");
        readOnOff(0);
        advance(500);
        equal("delivered group Off applied", read(PWM, 2), 0);
        cluster = 8;
        indicate(0x01, 0, 254, 0, 0);
        response(0x0b, 0, 0);
        readCurrentLevel(127);
        equal("plain Move to Level while off retains its target", read(TARGET, 2), 500);
        equal("plain Move to Level while off leaves PWM dark", read(PWM, 2), 0);
    }

    @Override public void run() throws Exception {
        try {
            reverseAtFadeCompletion(false);
            reverseAtFadeCompletion(true);
            defaultResponsesWhileOff();
            sequencedOnOff();
            compareIdentifyEffects();
            identifyWhileLit();
            fresh();
            requestedTransitions();
            fresh();
            dimWhileOn();
            dimWhileOff();
            endpointsOfTravel();
            levelForNextOn();
            fresh();
            compareTransitions(9, 411, 629);
            fresh();
            compareTransitions(10, 537, 756);
            fresh();
            compareTransitions(11, 382, 561);
            switchTiming(127, 24000, 425, 430, 79);
            switchTiming(254, 48000, 825, 830, 159);
            persistedSwitchTimes();
            println("PASS factory dimmer commands");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
