// Compare endpoint command responses, stored state and white PWM during the pairing indication.
// @category C01Z
public class C01ZPairingCommands extends C01ZPairingLight {
    private static final int STATE = 0x847b28;
    private static final int IDLE = -1, BLINK = 0, RAMP = 1;

    private void blink() throws Exception {
        startPulse(0, 6);
        equal("blink duration in ms", read(0x843be4, 4), 6000);
        for (int i = 0; i <= 24; i++) {
            pump(1 + 250 * i);
            int compare = i == 24 ? 48000 : (i % 2) * 36480;
            equal("blink PWM compare", read(PWM, 2), compare);
            equal("blink callbacks", read(0x843c68, 4), i + 1);
            equal("blink timer active", read(ACTIVE + TIMER, 1), i < 24 ? 1 : 0);
        }
    }

    private void profileLimits() throws Exception {
        prepareOutput(0, 15);
        int[] configured = {1, 15, 605, 606, 65535};
        int[] effective = {6, 15, 605, 1200, 1200};
        write(0x843f7e, 1, 20); // A synthetic twenty-minute window separates the 605/606 cases.
        for (int i = 0; i < configured.length; i++) {
            write(0x843f80, 2, configured[i]);
            call(0x19510);
            equal("configured indication length", read(0x843be4, 4), effective[i] * 1000);
            equal("stop active alternate indication", call(0x19578), 0);
            equal("stop cancels timer", read(ACTIVE + TIMER, 1), 0);
        }
        write(0x843f7e, 1, 1);
        write(0x843f80, 2, 120);
        call(0x19510);
        equal("shorter commissioning window caps indication", read(0x843be4, 4), 60000);
        call(0x19578);
        write(0x843bc8, 1, 0);
        equal("indicator rejects inactive engine", call(0x18f94, 1000), 2);
        equal("stop rejects inactive engine", call(0x18fcc), 2);
        equal("timer stays inactive", read(ACTIVE + TIMER, 1), 0);
    }

    private void channelVector(int selector, int brightness) {
        for (int i = 0; i < 5; i++) {
            int actual = i == 4 ? read(reg("sp"), 4) : reg("r" + i);
            boolean selected = selector == i + 2 || selector == 5;
            equal("selected color channel", actual, i < 3 && selected ? brightness : 0);
        }
    }

    private void alternateColors() throws Exception {
        // Exercise the shared indicator's RGB profiles at the five-channel writer boundary.
        prepareOutput(0, 15);
        for (int selector = 2; selector <= 5; selector++) {
            write(0x847c34 + 18, 1, selector);
            write(0x847c34 + 4, 1, selector);
            write(0x843bff, 1, 1); // Bright half of the square-wave indication.
            call(0x18f94, 1000);
            callUntil(0x1916c, 0x12f1c);
            channelVector(selector, 760);
            resumeUntil(RETURN);
            callUntil(0x1916c, 0x12f1c);
            channelVector(selector, 0);
            resumeUntil(RETURN);
            callUntil(0x18fcc, 0x12f1c);
            channelVector(selector, 1000);
            resumeUntil(RETURN);
        }
    }

    private void prepareIndicationTimers() throws Exception {
        prepareOutput(1, 15);
        for (int slot : new int[]{0, 2, 3, 11})
            call(0x14b14, slot, 1000, 0x15921);
        write(0x843bb8, 2, 500);
        write(0x843772, 2, 0xffff);
        write(0x847c60 + 0x43, 1, 0);
        call(0x194f8);
        equal("transition estimate reset", read(0x843bb8, 2), 0);
        equal("mode timer flags reset", read(0x843772, 2), 0);
        equal("light engine flag set", read(0x847c60 + 0x43, 1), 1);
        for (int slot : new int[]{0, 3, 11})
            equal("previous timer cancelled", read(ACTIVE + 35 + slot, 1), 0);
        equal("indication slot still active", read(ACTIVE + TIMER, 1), 1);
    }

    private void sendCommand(boolean off, int level) throws Exception {
        cluster = off ? 6 : 8;
        int cmd = off ? 0 : 4;
        int[] payload = off ? new int[]{} : new int[]{level, 0, 0};
        indicate(0x01, cmd, payload);
        response(0x0b, cmd, 0);
    }

    private void settle(int first, int last) throws Exception {
        for (int ms = first; ms <= last; ms += 5) pump(ms);
    }

    private void commandDuringPulse(int mode, boolean off) throws Exception {
        if (mode == IDLE) prepareOutput(1, 15);
        else startPulse(mode, 15);
        settle(1, 501);
        sendCommand(off, 64);
        equal("accepted OnOff", read(STATE, 1), off ? 0 : 1);
        equal("accepted engine level", read(STATE + 2, 2), off ? 394 : 252);
        equal("command preserves indicator timer", read(ACTIVE + TIMER, 1), mode == IDLE ? 0 : 1);
        int end = mode == IDLE ? 2501 : 17001;
        settle(506, end);
        equal("indicator finished", read(ACTIVE + TIMER, 1), 0);
        cluster = off ? 6 : 8;
        indicate(0x10, 0, 0, 0);
        response(1, 0, 0, 0, off ? 0x10 : 0x20, off ? 0 : 64);
        int requestedCompare = off ? 0 : 12096;
        equal("PWM after the indication", read(PWM, 2), mode == IDLE ? requestedCompare : 48000);
        if (mode == RAMP && !off) {
            int message = prepareIndication(2, 0x1234, 0x01, 4, 64, 0, 0);
            callUntil(0x3f754, 0x16ffe, message);
            equal("level used for equality test", reg("r0"), 252);
            equal("compared request", reg("r4"), 252);
            equal("white intensity at comparison", read(PWM, 2), 48000);
            resumeUntil(0x0ef7a);
            equal("same-level early return", reg("r0"), 1);
            resumeUntil(RETURN);
            response(0x0b, 4, 0);
        } else {
            sendCommand(off, 64);
        }
        settle(end + 5, end + 2000);
        equal("PWM after the same request again", read(PWM, 2),
              mode == RAMP && !off ? 48000 : requestedCompare);
        if (mode == RAMP && !off) {
            sendCommand(false, 65);
            settle(end + 2005, end + 4000);
            equal("new target at level 65", read(STATE + 2, 2), 256);
            equal("new level reaches PWM", read(PWM, 2), 12288);
            sendCommand(false, 64);
            settle(end + 4005, end + 6000);
            equal("original level reachable after changing it", read(PWM, 2), 12096);
        }
    }

    private void changedProfileDefault() throws Exception {
        prepareOutput(RAMP, 6);
        write(0x847c3a, 2, 420); // Compiled profile default, independent of requested OnOff.
        call(0x236f4, 3);
        settle(1, 501);
        sendCommand(true, 0);
        settle(506, 8501);
        equal("indication expired", read(ACTIVE + TIMER, 1), 0);
        equal("PWM follows the changed profile default", read(PWM, 2), 20160);
        indicate(0x10, 0, 0, 0);
        response(1, 0, 0, 0, 0x10, 0);
    }

    @Override public void run() throws Exception {
        try {
            changedProfileDefault();
            profileLimits();
            alternateColors();
            prepareIndicationTimers();
            blink();
            for (int mode : new int[]{IDLE, BLINK, RAMP}) {
                commandDuringPulse(mode, false);
                commandDuringPulse(mode, true);
            }
        } finally { if (cpu != null) cpu.dispose(); }
        println("PASS factory commands during pairing indication");
    }
}
