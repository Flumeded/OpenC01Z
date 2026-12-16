// Replay factory OnOff countdown commands on the registered single-white endpoint.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZCountdown extends C01ZZclFixture {
    private static final int REMAINING = 0x847c18, ON = 0x847b28;
    private int elapsedMs;
    @Override protected int clusterId() { return 6; }
    private void command(int command, int value) throws Exception {
        if (command == 0xf0) indicate(0x11, command, value, value >>> 8, value >>> 16, value >>> 24);
        else indicate(0x11, command);
    }
    private void readCountdown(int expected) throws Exception {
        indicate(0x10, 0, 0, 0xf0);
        response(1, 0, 0xf0, 0, 0x23, expected, expected >>> 8, expected >>> 16, expected >>> 24);
    }

    private void coordinatorCountdown(int addressMode, int request, int random, int delay) throws Exception {
        int seconds = 70;
        int message = prepareIndication(addressMode, 0x1234, 0x11, 0xf0, seconds, 0, 0, 0);
        write(message + 0x14, 2, 0); // Coordinator source address.
        callUntil(0x3f754, 0xe908, message);
        equal("countdown request class for APS mode " + addressMode, reg("r0"), request);
        if (request == 1) {
            resumeUntil(0x299f0);
            equal("delay random bound", reg("r0"), 30000);
            cpu.writeRegister("r0", random);
            cpu.writeRegister("pc", reg("lr"));
        }
        resumeUntil(0xdddc);
        equal("countdown report delay", reg("r1"), delay);
        if (delay < 35000) {
            resumeUntil(0x25910);
            equal("queued countdown delay", read(reg("r0"), 2), delay);
        }
        resumeUntil(0x1800c);
        equal("countdown setter input", reg("r0"), seconds);
        resumeUntil(RETURN);
        expectTime(seconds, seconds);
    }
    private void discovery() throws Exception {
        indicate(0x10, 0x0c, 0, 0, 2);
        response(0x0d, 0, 0, 0, 0x10, 0xfd, 0xff, 0x21);
        indicate(0x10, 0x0c, 0xfe, 0xff, 2);
        response(0x0d, 1);
        indicate(0x10, 0x15, 0, 0, 3);
        response(0x16, 1, 0, 0, 0x10, 5, 0xfd, 0xff, 0x21, 5, 0, 0xf0, 0x23, 7);
    }
    private void expectTime(int remaining, int attribute) throws Exception {
        equal("engine countdown", read(REMAINING, 4), remaining);
        equal("countdown attribute", stackAttribute(6, 0xf000, 4), attribute);
    }
    private void advance(int milliseconds) throws Exception {
        int end = elapsedMs + milliseconds;
        while (elapsedMs < end) {
            elapsedMs = Math.min(end, elapsedMs + 10);
            write(0x800740, 4, elapsedMs * 16000);
            call(0x2b53c);
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x250bc);
            callUntil(0x253f6, 0x25400);
            equal("factory foundation callback", read(0x8483d8, 4), 0x24f4d);
            write(0x843bc8, 1, 1);
            write(0x843c48, 1, 1);
            write(0x847b2a, 2, 700);
            write(ON, 1, 1);

            discovery();
            equal("idle cancel", call(0x1800c, 0), 1);
            command(0xf0, 86400);
            expectTime(86400, 86400);
            equal("one day plus one second", call(0x1800c, 86401), 1);
            expectTime(86400, 86400);
            command(0xf0, 86401);
            expectTime(86400, 86401);
            readCountdown(86401);
            command(0xf0, 62);
            expectTime(62, 62);
            advance(1100);
            expectTime(61, 62);
            readCountdown(62);
            advance(1000);
            expectTime(60, 60);
            readCountdown(60);
            advance(1000);
            expectTime(59, 60);

            advance(400);
            command(0xf0, 2);
            advance(650); // Past the old deadline, before the new one.
            expectTime(2, 2);
            advance(450);
            expectTime(1, 2);
            advance(1000);
            expectTime(0, 0);
            equal("expiry toggles off", stackAttribute(6, 0, 1), 0);
            equal("engine off", read(ON, 1), 0);

            command(0xf0, 1);
            advance(1100);
            equal("expiry toggles on", stackAttribute(6, 0, 1), 1);
            equal("engine on", read(ON, 1), 1);
            command(0xf0, 1);
            command(0xf0, 0);
            advance(1100);
            equal("explicit cancel keeps on", read(ON, 1), 1);
            expectTime(0, 0);

            command(0xf0, 2);
            command(0, 0);
            expectTime(0, 0);
            advance(2300);
            equal("ordinary Off cancels pending toggle", read(ON, 1), 0);
            command(0xf0, 2);
            command(1, 0);
            expectTime(0, 0);
            advance(2300);
            equal("ordinary On cancels pending toggle", read(ON, 1), 1);
            command(0xf0, 2);
            command(2, 0);
            expectTime(0, 0);
            advance(2300);
            equal("ordinary Toggle cancels timer", read(ON, 1), 0);

            command(0xf0, 3);
            advance(100);
            // No event-pump calls for 2.5 s. Deliver one late wake.
            elapsedMs += 2500;
            write(0x800740, 4, elapsedMs * 16000);
            call(0x2b53c);
            advance(60); // Allow other pending slots to dispatch too.
            expectTime(2, 3);
            advance(1100);
            expectTime(1, 3);
            advance(1000);
            equal("late countdown eventually expires", read(ON, 1), 1);
            indicate(0x10, 2, 0, 0xf0, 0x23, 2, 0, 0, 0);
            response(4, 0);
            expectTime(0, 2);
            advance(2300);
            equal("attribute write did not toggle the output", read(ON, 1), 1);
            readCountdown(2);
            coordinatorCountdown(2, 0, 0, 0);
            coordinatorCountdown(1, 1, 29535, 65535);
            coordinatorCountdown(1, 1, 29536, 0);
            coordinatorCountdown(1, 1, 29999, 463);
            println("PASS factory countdown");
        } finally { cpu.dispose(); }
    }
}
