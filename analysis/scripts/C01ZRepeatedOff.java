// Compare separately delivered Off commands against a single command on the recovered C01Z profile.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZRepeatedOff extends C01ZPanelInputs {
    private static final int PWM = 0x8007a4, CLOCK = 0x800740, RENDER = 35 + 10;
    private static final int STEP_MS = 5, INITIAL_COMPARE = 33648;

    private void tick() throws Exception {
        write(CLOCK, 4, read(CLOCK, 4) + STEP_MS * 16000);
        call(0x2b53c);
    }

    private void off() throws Exception {
        int before = read(PWM, 2);
        indicate(0x01, 0);
        response(0x0b, 0, 0);
        equal("OnOff readback", stackAttribute(6, 0, 1), 0);
        equal("PWM at command return", read(PWM, 2), before);
        equal("render timer active", read(0x845104 + RENDER, 1), 1);
        equal("render callback", read(0x845250 + RENDER * 8, 4), 0xddd5);
        equal("render due in 30 ms", read(0x845254 + RENDER * 8, 4) - call(0x20bd8), 30);
    }

    private int[] fade(int firstChange, int darkness, int... deliveries) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            initialize(false);
            equal("configured Off time", read(0x84277a, 2), 800);
            cluster = 8;
            indicate(0x01, 4, 178, 0, 0);
            response(0x0b, 4, 0);
            for (int ms = 0; ms < 1600; ms += STEP_MS) tick();
            equal("starting white duty", read(PWM, 2), INITIAL_COMPARE);
            int[] trace = new int[1000 / STEP_MS + 1];
            int last = INITIAL_COMPARE, changes = 0, next = 0;
            cluster = 6;
            for (int i = 0; i < trace.length; i++) {
                int ms = i * STEP_MS;
                if (i > 0) tick();
                if (next < deliveries.length && deliveries[next] == ms) {
                    off();
                    next++;
                }
                int current = read(PWM, 2);
                if (current > last) throw new IllegalStateException("PWM rose at " + ms);
                if (current != last) {
                    if (changes == 0) equal("first dimming step in ms", ms, firstChange);
                    if (current == 0) equal("first zero in ms", ms, darkness);
                    changes++;
                }
                trace[i] = current;
                last = current;
            }
            equal("all commands delivered", next, deliveries.length);
            equal("distinct PWM changes", changes, 111);
            equal("settled dark", last, 0);
            return trace;
        } finally { cpu.dispose(); }
    }

    private void delayedTrace(int[] single, int[] repeated, int delayMs) {
        int j = 1;
        for (int i = 1; i < single.length; i++) {
            if (single[i] == single[i - 1]) continue;
            while (j < repeated.length && repeated[j] == repeated[j - 1]) j++;
            if (j == repeated.length) throw new IllegalStateException("missing dimming step");
            equal("PWM compare after each change", repeated[j], single[i]);
            int difference = (j - i) * STEP_MS - delayMs;
            if (Math.abs(difference) > STEP_MS)
                throw new IllegalStateException("PWM step timing differs by " + difference + " ms");
            j++;
        }
    }

    @Override public void run() throws Exception {
        int[] single = fade(35, 600, 0);
        delayedTrace(single, fade(55, 620, 0, 20), 20);
        int[] during = fade(35, 605, 0, 200);
        equal("PWM at mid-fade command", during[200 / STEP_MS], 23424);
        if (during[225 / STEP_MS] >= during[200 / STEP_MS])
            throw new IllegalStateException("existing fade did not advance during the new 30 ms wait");
        delayedTrace(single, fade(235, 800, 0, 20, 40, 60, 80, 100, 120, 140, 160, 180, 200), 200);
        println("PASS factory repeated Off timing");
    }
}
