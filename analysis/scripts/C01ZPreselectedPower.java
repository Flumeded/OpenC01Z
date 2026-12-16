// Replay white-level persistence after preselection, an interrupted fade and Stop.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZPreselectedPower extends C01ZPanelInputs {
    private static final int ON = 0x847b28, PWM = 0x8007a4, ROW = BUFFER + 0x400;
    private Snapshot retained;
    private static final int DIRTY = 0x843790, JOURNAL = 0xfc000, SETTINGS = 0xf9000;
    private final class Snapshot {
        final byte[] nv = cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH);
        final byte[] journal = cpu.readMemory(toAddr(JOURNAL), 4096);
        final byte[] settings = readFlash(SETTINGS, 4096);
    }
    private int ms;

    @Override protected void initializeErasedNetworkFlash() {
        if (retained == null) super.initializeErasedNetworkFlash();
        else cpu.writeMemory(toAddr(NETWORK_FLASH), retained.nv);
    }

    @Override protected byte[] initialJournal() {
        return retained == null ? super.initialJournal() : retained.journal;
    }

    private void boot(Snapshot snapshot) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        retained = snapshot;
        if (snapshot != null) {
            eraseFlashSector(SETTINGS);
            programFlash(SETTINGS, snapshot.settings);
        }
        initialize(false);
        equal("board start threshold", call(0x1df54), 4);
        equal("board pairing color", call(0x1dff4), 0);
        equal("startup initialized light engine", read(0x843bc8, 1), 1);
        ms = call(0x20bd8);
    }

    private void advance(int delta) throws Exception {
        int end = ms + delta;
        while (ms < end) {
            ms = Math.min(end, ms + 5);
            write(0x800740, 4, ms * 16000);
            call(0x2b53c);
        }
    }

    private void command(int clusterId, int command, int... bytes) throws Exception {
        cluster = clusterId;
        indicate(0x01, command, bytes);
        response(0x0b, command, 0);
    }

    private void savedState(int on, int level) throws Exception {
        equal("factory NV light record", call(0x2ca8c, 1, 9, 0xc0, 252, ROW), 0);
        equal("saved light marker", read(ROW + 4, 1), 0x5a);
        equal("saved OnOff", read(ROW + 5, 1), on);
        equal("saved white level", read(ROW + 7, 2), level);
    }

    private void resumeAtLevel(Snapshot snapshot, int level) throws Exception {
        boot(snapshot);
        advance(1600);
        equal("power-on policy selects On", read(ON, 1), 1);
        equal("recovered level", read(ON + 2, 2), level);
        equal("startup PWM", read(PWM, 2), level * 48);
    }

    private void checkRestart(Snapshot snapshot, int level) throws Exception {
        resumeAtLevel(snapshot, level);
        command(6, 0);
        advance(1400);
        equal("Off after startup", read(PWM, 2), 0);
        command(6, 1);
        advance(1400);
        equal("ordinary On after restart", read(PWM, 2), level * 48);
    }

    private void interruptedFade() throws Exception {
        command(8, 4, 64, 0, 0);
        advance(4000);
        savedState(1, 252);
        command(8, 4, 224, 40, 0);
        equal("new target accepted before PWM changes", read(ON + 2, 2), 882);
        advance(2000);
        equal("halfway PWM", read(PWM, 2), 26688);
        savedState(1, 252);
        Snapshot halfway = new Snapshot();
        advance(2000);
        equal("requested duration elapsed, output still moving", read(PWM, 2), 41760);
        savedState(1, 252);
        advance(500);
        equal("final duty", read(PWM, 2), 42336);
        savedState(1, 882);
        Snapshot complete = new Snapshot();

        // Reverse the fade and stop it midway through the same endpoint.
        command(8, 4, 64, 40, 0);
        advance(2000);
        int stoppedLevel = read(PWM, 2) / 48;
        command(8, 3);
        equal("stop captures current output", read(ON + 2, 2), stoppedLevel);
        equal("stopped brightness", stoppedLevel, 573);
        advance(2900);
        equal("stopped duty before the save", read(PWM, 2), stoppedLevel * 48);
        savedState(1, 882);
        Snapshot earlyStop = new Snapshot();
        advance(100);
        equal("stopped duty after the save", read(PWM, 2), stoppedLevel * 48);
        savedState(1, stoppedLevel);
        Snapshot savedStop = new Snapshot();

        resumeAtLevel(halfway, 252);
        resumeAtLevel(complete, 882);
        resumeAtLevel(earlyStop, 882);
        resumeAtLevel(savedStop, stoppedLevel);
    }

    @Override public void run() throws Exception {
        try {
            boot(null);
            advance(1600);
            equal("empty flash boots at full duty", read(PWM, 2), 48000);
            command(8, 4, 80, 0, 0);
            advance(1200);
            command(6, 0);
            advance(4000);
            savedState(0, 315);

            command(8, 0, 160, 0, 0, 1, 1); // Move to Level, ExecuteIfOff.
            equal("command keeps strip off", read(ON, 1), 0);
            equal("new target accepted", read(ON + 2, 2), 630);
            int received = ms;
            advance(5);
            equal("new target awaiting save", read(DIRTY, 1), 1);
            savedState(0, 315);
            Snapshot early = new Snapshot();
            while (read(DIRTY, 1) == 1 && ms - received < 3500) {
                equal("strip remains dark while change is pending", read(PWM, 2), 0);
                advance(5);
            }
            equal("render consumed pending save", read(DIRTY, 1), 0);
            equal("strip still dark at save", read(PWM, 2), 0);
            savedState(0, 630);
            equal("save observed on the third 5 ms poll", ms - received, 15);
            Snapshot saved = new Snapshot();
            checkRestart(early, 315);
            checkRestart(saved, 630);
            interruptedFade();
        } finally { if (cpu != null) cpu.dispose(); }
        println("PASS factory preselected level across power loss");
    }
}
