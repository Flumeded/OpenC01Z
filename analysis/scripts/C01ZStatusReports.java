// Trace the saved-network report timer and the signed ZLL setting in factory 101.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZStatusReports extends C01ZPanelInputs {
    private static final int STATUS = 0x847fe8, CACHED = 0x842439, TEST = 0x8437a6;
    private static final int ZLL_VALUE = 0x842438, THRESHOLD = 0x843421;

    private void status(int fresh, int transition, int flags, int expected) throws Exception {
        call(0x361dc, fresh);
        write(STATUS + 2, 1, transition);
        write(STATUS + 8, 1, flags);
        equal("classification", call(0x240a8), expected);
        write(CACHED, 1, 0x55);
        call(0x10d84);
        equal("update cached class", read(CACHED, 1), expected);
        write(CACHED, 1, 0x55);
        equal("ready predicate", call(0x10d94), expected == 0 ? 1 : 0);
        equal("predicate also cached class", read(CACHED, 1), expected);
    }

    private int queued() throws Exception {
        return call(0x30ef0, read(0x847fc0, 4)) + call(0x30ef0, read(0x847f14, 4));
    }

    private void timer() throws Exception {
        callUntil(0x23ad8, 0x23b14);
        int delay = read(0x845250 + 3 * 8 + 4, 4) - call(0x20bd8);
        if (delay < 15000 || delay >= 17000)
            throw new Exception("Saved-network report delay was " + delay);
        equal("slot 3 callback", read(0x845250 + 3 * 8, 4), 0x260bd);
        status(1, 0, 2, 2);
        int before = queued();
        // Even a stale ready cache cannot override the separate factory-new check.
        write(CACHED, 1, 0);
        call(0x260bc, 3);
        equal("fresh device report count", queued(), before);
        status(0, 1, 2, 2);
        call(0x260bc, 3);
        equal("class 2 report count", queued(), before);
        status(0, 0, 0, 1);
        call(0x260bc, 3);
        equal("class 1 report count", queued(), before);
        status(0, 0, 2, 0);
        callUntil(0x260bc, 0x10638, 3);
        equal("normal report selection", reg("r0"), 0);
        resumeUntil(RETURN);
        if (queued() <= before) throw new Exception("Ready device queued no light reports");
        call(0x10bf8);
        equal("light test entry flag", read(TEST, 1), 1);
        equal("report cache after test entry", read(CACHED, 1), 0);
        callUntil(0x260bc, 0x10638, 3);
        equal("report selection during light test", reg("r0"), 0);
        resumeUntil(RETURN);
    }

    private int pendingAttribute(int cluster, int attribute) throws Exception {
        int found = 0, matches = 0;
        for (int queuePointer : new int[]{0x847fc0, 0x847f14}) {
            int queue = read(queuePointer, 4), count = call(0x30ef0, queue);
            for (int n = 0; n < count; n++) {
                int slot = (read(queue + 5, 1) + n) % read(queue + 4, 1);
                int record = read(read(queue, 4) + 4 * slot, 4);
                if (read(record + 5, 1) == 10 && read(record + 0x16, 2) == cluster &&
                    read(record + 0x20, 2) == attribute) {
                    matches++;
                    found = record;
                }
            }
        }
        equal("one pending report for attribute " + Integer.toHexString(attribute), matches, 1);
        return found;
    }

    private void reportBytes(int cluster, int attribute, int delay, int type, int... payload) throws Exception {
        int row = pendingAttribute(cluster, attribute);
        equal("base delay", read(row, 2), delay);
        equal("encode pending report", call(0x25538, row), 0);
        equal("outgoing cluster", outboundCluster, cluster);
        equal("report size", outboundFrame.length, 6 + payload.length);
        equal("report command", outboundFrame[2] & 255, 10);
        equal("attribute low byte", outboundFrame[3] & 255, attribute & 255);
        equal("attribute high byte", outboundFrame[4] & 255, attribute >>> 8);
        equal("report type", outboundFrame[5] & 255, type);
        for (int n = 0; n < payload.length; n++)
            equal("payload byte " + n, outboundFrame[6 + n] & 255, payload[n]);
    }

    private void settingsInStartupBatch() throws Exception {
        status(0, 0, 2, 0);
        call(0x1a0a0, 1);
        int[] policy = {0, 2, 0, 0, 0, 0, 0, 0, 1, 164, 0, 0};
        for (int n = 0; n < policy.length; n++) write(BUFFER + 0x600 + n, 1, policy[n]);
        call(0x1a110, BUFFER + 0x600, policy.length);
        equal("custom power-up level", read(0x847cb8, 2), 420);
        call(0x25738, 0, 0); // Start with both application report queues empty.
        equal("empty queues", queued(), 0);
        equal("arm countdown", call(0x1800c, 62), 0);
        int original = pendingAttribute(6, 0xf000);
        equal("original queued countdown", read(original + 0x24, 4), 62);
        // A copy isolates the optional manufacturer fields from the live queue.
        int flagged = BUFFER + 0x700;
        cpu.writeMemory(toAddr(flagged), cpu.readMemory(toAddr(original), 0x90));
        write(flagged + 6, 1, 1);
        write(flagged + 8, 2, 0x1141);
        callUntil(0x25538, 0x25534, flagged);
        resumeUntil(0x25580);
        equal("manufacturer header gate", reg("r0"), 0);
        resumeUntil(RETURN);
        equal("flagged copy encoded", reg("r0"), 0);
        equal("manufacturer flag absent", outboundFrame[0] & 4, 0);
        equal("standard report header", outboundFrame[2] & 255, 10);

        callUntil(0x260bc, 0xffa4, 3);
        resumeUntil(RETURN);
        equal("countdown after startup batch", read(0x847c18, 4), 62);
        equal("countdown attribute after startup batch", stackAttribute(6, 0xf000, 4), 62);
        reportBytes(6, 0xf000, 0, 0x23, 0, 0, 0, 0);
        reportBytes(0x300, 0xf00d, 1000, 0x10, 1);
        reportBytes(0x300, 0xf00c, 1500, 0x48, 12, 0, 2, 0, 0, 0, 0, 0, 0, 1, 164, 0, 0);
    }

    private void vendorReport() throws Exception {
        int value = call(0x1e134);
        equal("signed profile value", value & 255, 206);
        call(0x10948, value);
        equal("remembered signed value", read(ZLL_VALUE, 1), 206);
        equal("default threshold", read(THRESHOLD, 1), 134);
        callUntil(0x10444, 0x25910, value);
        int row = reg("r0");
        equal("status report delay", read(row, 2), 0);
        equal("command", read(row + 5, 1), 6);
        equal("cluster", read(row + 0x16, 2), 0xef00);
        equal("payload size", read(row + 0x1c, 1), 10);
        int[] expected = {0, 1, 0x51, 2, 0, 4, 255, 255, 255, 206};
        for (int i = 0; i < expected.length; i++)
            equal("payload byte " + i, read(row + 0x1d + i, 1), expected[i]);
        resumeUntil(RETURN);
        for (int signal = -120; signal <= 0; signal++) {
            int bounded = Math.max(-110, Math.min(-15, signal));
            int lqi = (bounded + 110) * 255 / 95;
            equal("signal conversion", call(0x22e58, 0, signal), lqi);
            equal("offset signal conversion", call(0x22e58, 1, signal + 110), lqi);
        }
    }

    private void liveAndReportedValue() throws Exception {
        int[] data = {0, 1, 0x51, 2, 0, 4, 255, 255, 255, 186}; // Signed -70.
        for (int i = 0; i < data.length; i++) write(BUFFER + 0x600 + i, 1, data[i]);
        callUntil(0x10480, 0x25910, 0, BUFFER + 0x600, data.length);
        int row = reg("r0");
        equal("vendor reply cluster", read(row + 0x16, 2), 0xef00);
        equal("vendor reply command", read(row + 5, 1), 5);
        equal("vendor reply delay", read(row, 2), 0);
        for (int i = 0; i < data.length; i++)
            equal("echoed payload byte " + i, read(row + 0x1d + i, 1), data[i]);
        resumeUntil(RETURN);
        equal("changed live threshold", read(THRESHOLD, 1), 80);
        equal("changed cached setting", read(ZLL_VALUE, 1), 186);
        equal("profile value after live update", call(0x1e134) & 255, 206);
        callUntil(0x260bc, 0x10444, 3);
        equal("reported setting comes from profile", reg("r0") & 255, 206);
        equal("cache refreshed from profile", read(ZLL_VALUE, 1), 206);
        resumeUntil(RETURN);
        equal("threshold after the status report", read(THRESHOLD, 1), 80);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            initialize(false);
            timer();
            vendorReport();
            liveAndReportedValue();
            settingsInStartupBatch();
            cpu.dispose();
            cpu = new EmulatorHelper(currentProgram);
            initialize(true);
            call(0x23ad8);
            equal("factory-new startup leaves report timer inactive", read(0x845104 + 3, 1), 0);
            println("PASS factory status reports and ZLL setting");
        } finally { cpu.dispose(); }
    }
}
