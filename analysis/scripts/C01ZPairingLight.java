// Replay the network-status indication with the recovered single-white pairing profile.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZPairingLight extends C01ZZclFixture {
    protected static final int PWM = 0x8007a4, TIMER = 37, ACTIVE = 0x845104, RECORD = 0x845250;
    protected int cluster;
    @Override protected int clusterId() { return cluster; }
    @Override protected boolean useFactoryNvDriver() { return true; }

    private void startPulse() throws Exception { startPulse(1, 15); }

    protected void prepareOutput(int reminderMode, int durationSeconds) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        startup("c", 0);
        // Resume after the endpoint builder with the caller's duration pointer.
        write(0x84243a, 2, 600);
        cpu.writeRegister("r5", 0x84243a);
        callUntil(0x109a4, 0x10a06);
        equal("framework automatic window on loss", read(0x847ef5, 1), 0);
        equal("framework default window length", read(0x847ef8, 4), 600000);
        call(0x32618);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(0x843f7e, 1, 10); // wfct, minutes
        write(0x843f7f, 1, reminderMode);  // remdmode
        write(0x843f80, 2, durationSeconds); // pairt, seconds
        write(0x843bc8, 1, 1);  // initialized light engine
        write(0x847c3a, 2, 1000); // default and pairing white levels after profile installation
        write(0x847c3c, 2, 1000);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
        write(0x847c48, 2, 760);
        write(0x847c4a, 2, 1000);
        write(0x843a1c, 1, 1);
        write(0x843a15, 1, 1);
        write(0x843a17, 1, 255);
        write(0x8439a0, 1, 1);
        write(0x84385c, 1, 1);
        write(0x843848, 1, 8);
        write(0x843860, 4, 48000);
        write(0x843890, 1, 1);
        write(0x847b28, 1, 1);
        write(0x847b2a, 2, 394); // A previous brightness distinct from the configured default.
        call(0x12f1c, 0, 0, 0, 394, 0);
        equal("pre-pairing PWM", read(PWM, 2), 18912);
    }

    protected void startPulse(int reminderMode, int durationSeconds) throws Exception {
        prepareOutput(reminderMode, durationSeconds);
        call(0x236f4, 3);
        equal("network window in seconds", read(0x84243a, 2), 600);
        if (reminderMode == 1) {
            equal("pairing steps", read(0x843c68, 4), durationSeconds);
            equal("half-cycle in milliseconds", read(0x843bb4, 4), 1000);
            equal("effect timer", read(RECORD + 8 * TIMER, 4), 0x15245);
        } else {
            equal("blink elapsed steps at start", read(0x843c68, 4), 0);
            equal("blink timer", read(RECORD + 8 * TIMER, 4), 0x1916d);
        }
    }

    protected void pump(int ms) throws Exception {
        write(0x800740, 4, ms * 16000);
        call(0x2b53c);
    }

    private void timeOut() throws Exception {
        int[] firstCycle = {36480, 23568, 6576, 1152, 480, 1152, 6576, 23568, 36480};
        for (int i = 0; i <= 1500; i++) {
            pump(1 + 10 * i);
            if (i <= 200 && i % 25 == 0)
                equal("white PWM at " + i * 10 + " ms", read(PWM, 2), firstCycle[i / 25]);
            if (i % 100 == 0)
                equal("remaining half-cycles", read(0x843c68, 4), 15 - i / 100);
        }
        equal("pairing light timed out", read(ACTIVE + TIMER, 1), 0);
        for (int ms = 15006; ms <= 19001; ms += 5) pump(ms);
        equal("default PWM after pairing indication", read(PWM, 2), 48000);
        equal("stored user target after pairing indication", read(0x847b2a, 2), 394);
    }

    private void snapshotLevel(int expected) throws Exception {
        equal("read light snapshot", call(0x2ca8c, 1, 9, 0xc0, 252, BUFFER), 0);
        equal("snapshot light marker", read(BUFFER + 4, 1), 0x5a);
        equal("snapshot brightness", read(BUFFER + 7, 2), expected);
    }

    private void joinDuringPulse() throws Exception {
        startPulse();
        write(0x843f90, 1, 1); // pmemory
        write(0x847cb0, 1, 1); // Active power-memory policy before joining.
        equal("save previous brightness", call(0x18c64), 0);
        snapshotLevel(394);
        write(0x847efc, 1, 2); // Open steering phase.
        write(0x847efd, 1, 1);
        for (int ms = 1; ms <= 501; ms += 10) pump(ms);
        equal("pulse before joining", read(PWM, 2), 6576);
        // The stack has acquired a network. Use a synthetic PAN ID and short address.
        write(0x847ddd, 1, 4);
        write(0x847e46, 1, 15);
        write(0x847e5c, 4, 0x12345678); // Synthetic extended PAN ID.
        write(0x847e60, 4, 0x10203040);
        write(0x847e64, 2, 0x1234);
        write(0x847e66, 2, 0x5678);
        callUntil(0x23d38, 0x27250);
        equal("settings erase target", reg("r5"), 0x27141);
        equal("sector to clear", reg("r0"), 0xf9000);
        resumeUntil(0x27140);
        resumeUntil(0x2bcb4);
        equal("driver erase address", reg("r0"), 0xf9000);
        resumeUntil(0x2bc50);
        equal("settings write address", reg("r0"), 0xf9000);
        equal("settings write length", reg("r1"), 400);
        for (int i = 0; i < 400; i++) equal("cleared settings byte", read(reg("r2") + i, 1), 0);
        resumeUntil(RETURN);
        equal("commissioning status after join", read(0x847f02, 1), 5);
        equal("commissioning window is closed", read(0x847efd, 1), 0);
        equal("join indication callback", read(RECORD + 8 * TIMER, 4), 0x158b5);
        equal("pulse replaced by 200 ms indication", read(RECORD + 8 * TIMER + 4, 4), 701);
        equal("default white target", read(0x847b2a, 2), 1000);
        equal("reported CurrentLevel", stackAttribute(8, 0, 1), 254);
        equal("join starts IdentifyTime", stackAttribute(3, 0, 2), 180);
        snapshotLevel(1000);
        equal("read saved network", call(0x23320, BUFFER), 1);
        equal("stored PAN ID", read(BUFFER, 2), 0x1234);
        equal("stored short address", read(BUFFER + 2, 2), 0x5678);
        equal("stored channel", read(BUFFER + 4, 1), 15);
        for (int ms = 501; ms < 701; ms++) {
            pump(ms);
            equal("dark during join indication", read(PWM, 2), 0);
        }
        pump(701);
        equal("join flash ends", read(ACTIVE + TIMER, 1), 0);
        equal("full brightness at 200 ms", read(PWM, 2), 48000);
        for (int ms = 706; ms <= 2501; ms += 5) {
            pump(ms);
            equal("steady PWM while Identify counts down", read(PWM, 2), 48000);
        }
        equal("separate Identify timer two seconds later", stackAttribute(3, 0, 2), 178);
        // Invoke the same Move to Level handler reached from the Zigbee endpoint.
        call(0xeed4, 1, 100, 0, 0);
        for (int ms = 2506; ms <= 4001; ms += 5) pump(ms);
        equal("user brightness after commissioning", read(0x847b2a, 2), 394);
        equal("settled user PWM", read(PWM, 2), 18912);
        int identifyTime = stackAttribute(3, 0, 2);
        call(0x23d38); // Same joined state, this time with the window closed.
        equal("repeat poll keeps the light target", read(0x847b2a, 2), 394);
        equal("repeat poll keeps PWM", read(PWM, 2), 18912);
        equal("no new acknowledgement pulse", read(ACTIVE + TIMER, 1), 0);
        equal("repeat poll keeps IdentifyTime", stackAttribute(3, 0, 2), identifyTime);
    }

    private int journalCount(int code) throws Exception {
        if (call(0x2ca8c, 1, 11, 2, 100, BUFFER) != 0) return 0;
        int count = 0;
        for (int i = 0; i < 20; i++) {
            if (read(BUFFER + 5 * i + 4, 1) == code) count++;
        }
        return count;
    }

    private void loseConfiguration(boolean flagged) throws Exception {
        // Start a rejoin against the known extended PAN on channel 15.
        callUntil(0x372d4, 0x32c14, 2, 1 << 15);
        equal("rejoin request queue", reg("r0"), 3);
        equal("NLME-JOIN.request", reg("r1"), 0x7d);
        int request = reg("r2");
        equal("rejoin extended PAN low", read(request, 4), 0x12345678);
        equal("rejoin extended PAN high", read(request + 4, 4), 0x10203040);
        equal("rejoin channel mask", read(request + 8, 4), 1 << 15);
        equal("rejoin method", read(request + 12, 1), 2);
        resumeUntil(RETURN);
        equal("request accepted", reg("r0"), 0);
        equal("joined and factory-new both clear during rejoin", read(0x847ddd, 1) & 5, 0);
        call(0x260bc, 2);
        equal("closed window and retained configuration", read(0x847efd, 1), 0);
        equal("application still in status 5", read(0x847f02, 1), 5);
        equal("PWM with retained configuration", read(PWM, 2), 18912);
        call(0x18c64);
        snapshotLevel(394);
        int priorLoss = journalCount(0x13), priorWindow = journalCount(0x12);
        if (flagged) call(0x23558);
        call(0x361dc, 1); // Independently model the stack switching to factory-new.
        callUntil(0x260bc, 0x10c60, 2);
        equal("first notification on configuration loss", reg("r0"), flagged ? 10 : 8);
        resumeUntil(RETURN);
        equal("persisted configuration-loss events", journalCount(0x13), priorLoss + (flagged ? 0 : 1));
        equal("persisted commissioning-window events", journalCount(0x12), priorWindow + (flagged ? 0 : 1));
        equal("loss branch consumes the flag", read(0x847f10, 1), 0);
        if (flagged) {
            equal("alternate status", read(0x847f02, 1), 10);
            equal("window still closed", read(0x847efd, 1), 0);
            snapshotLevel(394);
            equal("user target retained", read(0x847b2a, 2), 394);
            equal("reported level retained", stackAttribute(8, 0, 1), 100);
            equal("slot 12 callback", read(RECORD + 12 * 8, 4), 0x260bd);
            equal("slot 12 deadline", read(RECORD + 12 * 8 + 4, 4), 7001);
        } else {
            equal("status after nested window request", read(0x847f02, 1), 9);
            equal("window reopened", read(0x847efd, 1), 1);
            equal("window duration", read(0x847f08, 4), 600000);
            equal("factory-new phase", read(0x847efc, 1), 2);
            equal("scheduled steering poll", read(RECORD + 2 * 8 + 4, 4), 4101);
            snapshotLevel(1000);
            equal("pairing target", read(0x847b2a, 2), 760);
            equal("reported profile default", stackAttribute(8, 0, 1), 254);
        }
        equal("output immediately after poll", read(PWM, 2), 18912);
        for (int ms = 4006; ms <= 4121; ms += 5) pump(ms);
        equal("status after another 120 ms", read(0x847f02, 1), flagged ? 10 : 3);
        equal("PWM after another 120 ms", read(PWM, 2), flagged ? 18912 : 36432);
    }

    private void identifyRequestDuration() throws Exception {
        prepareOutput(1, 15);
        for (int seconds : new int[]{1, 3, 0xffff}) {
            call(0x1219c, seconds);
            equal("Identify half-cycles", read(0x843c68, 4), seconds == 0xffff ? 10 : 2 * seconds);
            equal("Identify half-cycle duration", read(0x843bb4, 4), 500);
            equal("Identify ramp callback", read(RECORD + 8 * TIMER, 4), 0x15245);
            equal("Identify timer armed", read(ACTIVE + TIMER, 1), 1);
            call(0x1219c, 0);
            equal("zero duration stops Identify", read(ACTIVE + TIMER, 1), 0);
        }
    }

    @Override public void run() throws Exception {
        try {
            identifyRequestDuration();
            joinDuringPulse();
            loseConfiguration(false);
            joinDuringPulse();
            loseConfiguration(true);
            startPulse();
            timeOut();
            println("PASS factory pairing light");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
