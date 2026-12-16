// Factory OTA client timing, starting at the registered ZCL cluster handler.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZOtaWait extends C01ZEndpointFixture {
    private static final int APS = BUFFER;
    private static final int INCOMING = BUFFER + 80;
    private int clusterHandler;
    private static final int PAYLOAD = BUFFER + 32;
    private static final int OTA_STATE = 0x847870;
    private static final int PERIOD_MS = 0x84786e;
    private static final int BLOCK_RETRIES = 0x848cb2;
    private static final int END_RETRIES = 0x848cb3;
    private static final int IMAGE_VERSION = 0x01020304;
    private static final int DISPATCH = 0x2edac;
    private static final int ARM_TIMER = 0x2b1c8;
    private static final int POST_TASK = 0x1618;
    private static final int COMPLETE = 0x2e110;

    private void receiveUntil(int command, int stop) throws Exception {
        write(INCOMING + 12, 1, command);
        callUntil(clusterHandler, stop, INCOMING);
    }

    private void registerCluster() {
        int table = read(0x8483e0, 4);
        for (int i = 0; i < read(0x8483df, 1); i++) {
            int row = table + 16 * i;
            if (read(row + 14, 1) == 1 && read(row + 12, 2) == 0x19) {
                clusterHandler = read(row + 4, 4) & ~1;
                equal("registered OTA callback", read(row + 8, 4), DISPATCH | 1);
                write(INCOMING, 4, read(row + 8, 4));
                return;
            }
        }
        throw new IllegalStateException("OTA cluster missing from endpoint 1");
    }

    private void dispatchSites() throws Exception {
        // Each pair is a standard OTA command and its indirect call site.
        int[][] sites = {{0, 0x42f38}, {1, 0x42f3e}, {2, 0x42f38}, {3, 0x42f3c},
                         {4, 0x42f40}, {5, 0x42f38}, {6, 0x42f38}, {7, 0x42f38},
                         {8, 0x42f3a}, {9, 0x42f38}};
        for (int[] site : sites) {
            int command = site[0];
            boolean fromServer = command == 0 || command == 2 || command == 5 ||
                                 command == 7 || command == 9;
            write(INCOMING + 8, 1, fromServer ? 0x09 : 0x01);
            write(PAYLOAD, 1, command == 5 ? 0x97 : 0);
            receiveUntil(command, site[1]);
            resumeUntil(DISPATCH);
            equal("decoded OTA command", reg("r1"), command);
            equal("decoded endpoint", read(reg("r0") + 7, 1), 1);
            equal("decoded frame direction", read(reg("r0") + 8, 1), fromServer ? 1 : 0);
        }
    }

    private void timer(int callback, int intervalUs, int argument) {
        equal("timer callback", read(reg("r0"), 4), callback | 1);
        equal("timer interval in microseconds", reg("r1"), intervalUs);
        equal("timer argument", read(reg("r0") + 12, 4), argument);
    }

    private void waitForBlock() throws Exception {
        write(OTA_STATE, 1, 1);
        write(BLOCK_RETRIES, 1, 7);
        write(PERIOD_MS, 2, 10);
        write(PAYLOAD, 1, 0x97);
        write(PAYLOAD + 1, 4, 100);
        write(PAYLOAD + 5, 4, 103);
        write(PAYLOAD + 9, 2, 25);
        receiveUntil(5, ARM_TIMER);
        timer(0x2dd50, 1000000, 3);
        equal("future request time clears retry count", read(BLOCK_RETRIES, 1), 0);
        equal("future request time preserves minimum period", read(PERIOD_MS, 2), 10);
        equal("first wait tick", call(0x2dd50, 3), 0);
        equal("second wait tick", call(0x2dd50, 3), 0);
        callUntil(0x2dd50, POST_TASK, 3);
        equal("third tick posts the block sender", reg("r0"), 0x2eafd);
        equal("elapsed wait reset", read(0x847854, 4), 0);

        write(PAYLOAD + 5, 4, 100);
        write(BLOCK_RETRIES, 1, 7);
        receiveUntil(5, ARM_TIMER);
        timer(0x2dd8c, 25000, 0);
        equal("equal times adopt the new period", read(PERIOD_MS, 2), 25);
        equal("equal times preserve retry count", read(BLOCK_RETRIES, 1), 7);
        write(OTA_STATE, 1, 0);
        equal("idle wait callback stops", call(0x2dd50, 1), -1);
    }

    private void upgradeEnd() throws Exception {
        write(PAYLOAD, 2, 0x1141);
        write(PAYLOAD + 2, 2, 0xd3a3);
        write(PAYLOAD + 4, 4, IMAGE_VERSION);
        write(PAYLOAD + 8, 4, 100);
        write(PAYLOAD + 12, 4, -1);
        write(OTA_STATE, 1, 2);
        receiveUntil(7, ARM_TIMER);
        timer(0x2e28c, 1000000, 3600);
        equal("server defers upgrade", read(OTA_STATE, 1), 3);

        // A repeated deferral in state 3 must leave an existing countdown alone.
        write(0x84785c, 4, 99);
        receiveUntil(7, RETURN);
        equal("repeated deferral handled", reg("r0"), 0);
        equal("elapsed time preserved", read(0x84785c, 4), 99);
        write(0x84785c, 4, 0);
        write(PAYLOAD + 12, 4, 103);
        receiveUntil(7, ARM_TIMER);
        timer(0x2e28c, 1000000, 3);
        equal("scheduled upgrade", read(OTA_STATE, 1), 4);
        equal("first upgrade tick", call(0x2e28c, 3), 0);
        equal("second upgrade tick", call(0x2e28c, 3), 0);
        callUntil(0x2e28c, COMPLETE, 3);
        equal("countdown expires with success", reg("r0"), 0);

        write(OTA_STATE, 1, 3);
        receiveUntil(7, 0x2f4e0);
        equal("registered upgrade-state callback", reg("r3"), 0x30ca9);
        equal("upgrade-state event", reg("r0"), 1);
        equal("upgrade countdown reported", reg("r1"), 4);

        for (int upgradeTime : new int[]{100, 99}) {
            write(OTA_STATE, 1, 2);
            write(PAYLOAD + 12, 4, upgradeTime);
            receiveUntil(7, COMPLETE);
            equal("due upgrade reaches completion immediately", reg("r0"), 0);
        }
    }

    private void periodicQueryGate() throws Exception {
        int record = 0x848cb8, enable = 0x845cfc, busy = 0x848cb4;
        for (int[] flags : new int[][]{{0, 0}, {1, 1}, {1, 0}}) {
            write(enable, 1, flags[0]);
            write(busy, 1, flags[1]);
            callUntil(0x2e0c8, 0x246bc, 30);
            resumeUntil(0x2e0d2);
            equal("query scheduler enable byte", reg("r0"), flags[0]);
            resumeUntil(RETURN);
            equal("periodic query timer membership", call(0x2b18c, record), flags[0] & (1 - flags[1]));
        }
        equal("timer uses minute ticks", read(record + 8, 4), 60000000 * 16);
        equal("query after 30 ticks", read(record + 12, 4), 30);
        call(0x2e0c8, 7);
        equal("repeat arm preserves original interval", read(record + 12, 4), 30);
        call(0x2b2ec, record);
        equal("periodic query removed", call(0x2b18c, record), 0);
        write(enable, 1, 0);
    }

    private void abortTransfer() throws Exception {
        write(OTA_STATE, 1, 1);
        write(BLOCK_RETRIES, 1, 4);
        write(PAYLOAD, 1, 0x95);
        receiveUntil(5, COMPLETE);
        equal("server abort status", reg("r0"), 0x95);
        equal("server abort clears retries", read(BLOCK_RETRIES, 1), 0);
        equal("server abort clears transfer state", read(OTA_STATE, 1), 0);
        resumeUntil(0x2e1d0);
        equal("registered completion callback", reg("r3"), 0x30ca9);
        equal("completion event", reg("r0"), 2);
        equal("abort status at application", reg("r1"), 0x95);
        write(0x845cfc, 1, 1); // Enable the query scheduler's network-state gate.
        resumeUntil(0x2e0c8);
        equal("query interval requested after abort", reg("r0"), 30);
        resumeUntil(ARM_TIMER);
        timer(0x2e8dc, 60000000, 30);
    }

    private void findServer() throws Exception {
        write(0x848cee, 1, 0); // No discovered server endpoint.
        write(0x843448, 4, -1);
        write(0x84344c, 4, -1);
        for (int tick = 1; tick < 30; tick++) {
            call(0x2e8dc, 30);
            equal("elapsed query minutes", read(0x847858, 1), tick);
        }
        callUntil(0x2e8dc, 0x3627c, 30);
        equal("Match Descriptor broadcast", reg("r0"), 0xfffd);
        equal("OTA server cluster sought", read(reg("r1") + 6, 2), 0x19);
        equal("registered discovery response", reg("r3"), 0x2e9b9);
        equal("elapsed minutes reset", read(0x847858, 1), 0);
        int seq = read(0x847a64, 1);
        resumeUntil(0x2da80);
        equal("ZDO Match Descriptor cluster", reg("r2"), 6);
        equal("APS destination", read(reg("r1"), 2), 0xfffd);
        int[] expected = {seq, 0xfd, 0xff, 4, 1, 1, 0x19, 0, 0};
        equal("serialized query length", reg("r3"), expected.length);
        for (int i = 0; i < expected.length; i++)
            equal("OTA discovery request byte", read(read(reg("sp"), 4) + i, 1), expected[i]);
        resumeUntil(RETURN);
        int slot = call(0x37d8c, seq);
        if (slot == 0) throw new IllegalStateException("discovery callback missing");
        equal("response callback registered by sender", read(slot, 4), 0x2e9b9);

        int response = BUFFER + 160;
        int descriptor = BUFFER + 200;
        write(response + 7, 4, descriptor);
        write(descriptor + 1, 1, 0);
        write(descriptor + 2, 2, 0x1234);
        write(descriptor, 1, seq);
        write(descriptor + 4, 1, 2);
        write(descriptor + 5, 1, 3);
        write(descriptor + 6, 1, 11);
        call(0x32618);
        int indication = call(0x14c8);
        write(indication + 8, 2, 0x8006);
        write(indication + 10, 2, 7);
        write(indication + 12, 4, descriptor);
        write(indication + 20, 2, 0x1234);
        callUntil(0x3a120, 0x37d88, indication);
        equal("matched discovery sequence", reg("r3"), 0x2e9b9);
        resumeUntil(0x2e9b8);
        resumeUntil(0x2da80);
        equal("discovered OTA server address", read(reg("r1"), 2), 0x1234);
        equal("discovered server endpoint", read(reg("r1") + 15, 1), 3);
        equal("query cluster", reg("r2"), 0x19);
        equal("Query Next Image after discovery", read(read(reg("sp"), 4) + 2, 1), 1);
        resumeUntil(RETURN);
        equal("response slot consumed", call(0x37d8c, seq), 0);

        write(0x848cee, 1, 0);
        write(0x843448, 4, 0x01020304);
        write(0x84344c, 4, 0x05060708);
        callUntil(0x2e8dc, 0x36218, 1);
        equal("known IEEE address uses network address lookup", reg("r0"), 0xfffc);
        equal("network address response callback", reg("r3"), 0x2ec05);
        equal("server IEEE low word", read(reg("r1"), 4), 0x01020304);

        write(descriptor + 10, 2, 0x2345);
        callUntil(0x2ec04, 0x2da80, response);
        equal("network lookup updates destination", read(reg("r1"), 2), 0x2345);
        equal("query after network lookup", read(read(reg("sp"), 4) + 2, 1), 1);

        // While a download is underway, the address response resumes block requests.
        write(0x848cee, 1, 3);
        write(PERIOD_MS, 2, 0);
        write(BLOCK_RETRIES, 1, 7);
        callUntil(0x2ec04, 0x2ec8c, response);
        equal("resume callback", reg("r3"), 0x30ca9);
        equal("transfer start event on resume", reg("r0"), 0);
        equal("resumed transfer sends block request", outboundFrame[2], 3);
        equal("network lookup clears prior retries", read(BLOCK_RETRIES, 1), 0);
    }

    private void ieeeAddress() throws Exception {
        int response = BUFFER + 160;
        int descriptor = BUFFER + 200;
        write(response + 7, 4, descriptor);
        callUntil(0x2dda0, 0x36248);
        equal("IEEE lookup destination", reg("r0"), 0x2345);
        equal("IEEE address response callback", reg("r3"), 0x2eb65);
        resumeUntil(0x2da80);
        equal("IEEE Address Request cluster", reg("r2"), 1);
        equal("IEEE lookup length", reg("r3"), 5);
        int frame = read(reg("sp"), 4);
        equal("IEEE lookup for the server", read(frame + 1, 2), 0x2345);
        equal("single-device query and start index", read(frame + 3, 2), 0);
        resumeUntil(RETURN);
        write(descriptor + 1, 1, 0);
        write(descriptor + 2, 4, 0x11121314);
        write(descriptor + 6, 4, 0x15161718);
        callUntil(0x2eb64, 0x2ebd4, response);
        equal("registered start callback", reg("r3"), 0x30ca9);
        equal("start event", reg("r0"), 0);
        equal("success status", reg("r1"), 0);
        equal("server IEEE low word", read(0x843448, 4), 0x11121314);
        equal("server IEEE high word", read(0x84344c, 4), 0x15161718);
        resumeUntil(RETURN);
        equal("application transfer flag set", read(0x847fe0, 1), 1);

        write(descriptor + 1, 1, 1);
        callUntil(0x2eb64, COMPLETE, response);
        equal("unsuccessful IEEE lookup aborts", reg("r0"), 0x95);
        resumeUntil(0x2e0c8);
        equal("application transfer flag cleared", read(0x847fe0, 1), 0);
        callUntil(0x2e1fc, ARM_TIMER);
        timer(0x2e1d4, 3000000, 0);
        callUntil(0x2e21c, 0x2b2ec);
        equal("cancel same OTA timer", reg("r0"), 0x848cb8);
        for (int entry : new int[]{0x2e1d4, 0x2e1e4, 0x2e1f0}) {
            callUntil(entry, COMPLETE);
            equal("abort completion status", reg("r0"), 0x95);
        }
    }

    private void endRetries(int state, int delaySeconds) throws Exception {
        write(OTA_STATE, 1, state);
        write(END_RETRIES, 1, 0);
        for (int attempt = 1; attempt <= 4; attempt++) {
            callUntil(0x2e22c, POST_TASK);
            equal("end request task", reg("r0"), 0x2ecd9);
            equal("delay in seconds", reg("r1"), delaySeconds);
            equal("upgrade end count", read(END_RETRIES, 1), attempt);
        }
        callUntil(0x2e22c, COMPLETE);
        equal("fifth expiration completes", reg("r0"), 0);
        equal("fifth expiration count", read(END_RETRIES, 1), 5);
        callUntil(0x2ecd8, ARM_TIMER, delaySeconds);
        timer(0x2e28c, 1000000, delaySeconds);
        equal("Upgrade End cluster", outboundCluster, 0x19);
        equal("Upgrade End frame length", outboundFrame.length, 12);
        equal("Upgrade End request command", outboundFrame[2], 6);
        equal("Upgrade End success", outboundFrame[3], 0);
        equal("Upgrade End version low byte", outboundFrame[8], 4);
        equal("Upgrade End version high byte", outboundFrame[11], 1);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x1fc3c);
            write(0x843434, 4, IMAGE_VERSION);
            registerCluster();
            write(INCOMING + 4, 4, APS);
            write(INCOMING + 13, 4, PAYLOAD);
            write(APS + 1, 1, 1);
            write(APS + 2, 2, 0);
            write(APS + 5, 1, 2);
            write(APS + 6, 2, 0x104);
            write(APS + 20, 2, 0x1234);
            periodicQueryGate();
            dispatchSites();
            for (int direction : new int[]{1, 9}) {
                write(INCOMING + 8, 1, direction);
                receiveUntil(0xff, 0x42576);
                equal("unsupported OTA command", reg("r0"), 0x81);
                resumeUntil(RETURN);
                equal("OTA dispatcher restored stack", reg("sp"), STACK);
                equal("OTA dispatcher returned status", reg("r0"), 0x81);
            }
            write(INCOMING + 8, 1, 0x09);
            waitForBlock();
            upgradeEnd();
            endRetries(2, 2);
            endRetries(3, 3600);
            abortTransfer();
            findServer();
            ieeeAddress();
            callUntil(0x30ca8, 0x2de20, 2, 0);
            equal("successful completion clears transfer flag", read(0x847fe0, 1), 0);
            println("PASS factory OTA server waits and upgrade countdowns");
        } finally {
            cpu.dispose();
        }
    }
}
