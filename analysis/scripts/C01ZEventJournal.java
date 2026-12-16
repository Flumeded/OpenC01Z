// Replay the factory journal writer and read the actual descriptors it queues for transmission.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZEventJournal extends C01ZZclFixture {
    private static final int TABLE = 0x847f18, NV_KEY = 0x0b02;
    private int regular;
    private int cluster;
    @Override protected int clusterId() { return cluster; }
    @Override protected boolean useFactoryApplicationHeap() { return true; }

    private void fillJournal() throws Exception {
        write(0x847fde, 1, 0); // Select the path that uses the persisted record.
        write(0x847fea, 1, 0);
        for (int second = 1; second <= 21; second++) {
            write(0x800740, 4, 16000000 * second);
            if (second == 1) call(0x25d0c);
            else if (second == 2) call(0x25d18);
            else if (second == 3) {
                write(0x847fce, 2, 0);
                write(0x847e66, 2, 0x2345);
                call(0x23968);
                equal("initial address learned without logging", read(TABLE + 14, 1), 0);
                write(0x847e66, 2, 0x4567);
                call(0x23968);
                call(0x23968);
                equal("repeated address adds no record", read(TABLE + 19, 1), 0);
            }
            else equal("append result", call(0x25c2c, 0x16), 1);
            equal("factory seconds", call(0x24800), second);
            int slot = (second - 1) % 20;
            equal("timestamp", read(TABLE + 5 * slot, 4), second);
            equal("event code", read(TABLE + 5 * slot + 4, 1), second == 1 ? 13 : second == 2 ? 3 : 0x16);
        }
        equal("persisted bytes", nv.get(NV_KEY).length, 100);
        write(TABLE + 9, 1, 0);
        call(0x25bb0);
        equal("restore from persisted record", read(TABLE + 9, 1), 3);
    }

    private int batch(int[] seconds) throws Exception {
        equal("queued journal report", call(0x30ef0, regular), 1);
        int record = call(0x30edc, regular);
        equal("Report Attributes", read(record + 5, 1), 10);
        equal("attribute ID", read(record + 0x20, 2), 0xffdf);
        equal("string type", read(record + 0x22, 1), 0x42);
        equal("journal payload bytes", read(record + 0x24, 1), seconds.length * 5);
        equal("confirmation callback", read(record + 0x80, 4), 0x25da1);
        for (int i = 0; i < seconds.length; i++) {
            int address = record + 0x25 + 5 * i;
            equal("report timestamp", read(address, 4), seconds[i]);
            equal("report event code", read(address + 4, 1), seconds[i] == 2 ? 3 : 0x16);
        }
        outboundFrame = null;
        equal("encoded journal result", call(0x25538, record), 0);
        equal("Basic cluster", outboundCluster, 0);
        equal("encoded length", outboundFrame.length, 7 + seconds.length * 5);
        equal("attribute report command", outboundFrame[2] & 255, 10);
        equal("attribute ID in frame", (outboundFrame[3] & 255) | ((outboundFrame[4] & 255) << 8), 0xffdf);
        equal("character string in frame", outboundFrame[5] & 255, 0x42);
        equal("string length in frame", outboundFrame[6] & 255, seconds.length * 5);
        for (int i = 0; i < seconds.length * 5; i++)
            equal("encoded record byte", outboundFrame[7 + i] & 255, read(record + 0x25 + i, 1));
        return read(record + 4, 1);
    }

    private int scheduledReport(int due) throws Exception {
        int now = call(0x20bd8);
        outboundFrame = null;
        while (now < due - 1) {
            now += Math.min(1000, due - 1 - now);
            write(0x800740, 4, now * 16000);
            call(0x2b53c);
        }
        equal("no report before timer", call(0x30ef0, regular), 0);
        for (int ms = due; ms <= due + 20 && call(0x30ef0, regular) == 0; ms++) {
            write(0x800740, 4, ms * 16000);
            call(0x2b53c);
        }
        equal("one scheduled report", call(0x30ef0, regular), 1);
        return call(0x30edc, regular);
    }

    private int periodicStatus(boolean startupReport) throws Exception {
        int due = read(0x845250 + 13 * 8 + 4, 4);
        equal("periodic timer armed", read(0x845104 + 13, 1), 1);
        int row = scheduledReport(due);
        equal("status completion callback", read(row + 0x80, 4), startupReport ? 0x23245 : 0x231d5);
        equal("status report timeout window", read(row + 0x88, 4) - read(row + 0x84, 4), startupReport ? 1000 : 3000);
        int interval = read(0x845250 + 13 * 8 + 4, 4) - call(0x20bd8);
        if (!startupReport && (interval < 150000 || interval >= 180000))
            throw new IllegalStateException("periodic report interval " + interval);
        if (outboundFrame == null) call(0x260bc, 4);
        if (outboundFrame == null) throw new IllegalStateException("missing periodic report");
        equal("periodic report cluster", outboundCluster, 0);
        int[] expected = {10, 1, 0, 0x20, 101, 0xe2, 0xff, 0x20, 0x35, 0xe4, 0xff, 0x20, startupReport ? 1 : 0};
        equal("periodic report length", outboundFrame.length, 2 + expected.length);
        for (int i = 0; i < expected.length; i++)
            equal("periodic report byte " + i, outboundFrame[2 + i] & 255, expected[i]);
        return read(row + 4, 1);
    }

    private void defaultResponse(int sequence, int callback) throws Exception {
        int input = prepareIndication(2, 0, 0x10, 0x0b, 0x0a, 0);
        write(input + 0x26, 1, sequence);
        callUntil(0x3f754, 0x25518, input);
        equal("callback address at branch", reg("r3"), callback | 1);
        equal("response completion status", reg("r0"), 0);
        resumeUntil(callback);
        resumeUntil(RETURN);
    }

    private void unansweredReport(int callback) throws Exception {
        int row = call(0x30edc, regular);
        // Service one tick just before expiry and one at the absolute deadline.
        int end = read(row + 0x88, 4);
        write(0x800740, 4, (end - 1) * 16000);
        call(0x260bc, 4);
        equal("report pending before deadline", call(0x30edc, regular), row);
        write(0x800740, 4, end * 16000);
        callUntil(0x260bc, 0x26298, 4);
        equal("expired report callback", reg("r3"), callback | 1);
        equal("expiry completion status", reg("r0"), 1);
        resumeUntil(callback);
        resumeUntil(RETURN);
    }

    private void delivery() throws Exception {
        call(0x361dc, 1); // Factory-new status has no automatic journal upload.
        call(0x260bc, 13);
        equal("factory-new status queue empty", call(0x30ef0, regular), 0);
        call(0x361dc, 0);
        write(0x847ff0, 1, 0);
        equal("saved-network class with ready bit clear", call(0x240a8), 1);
        call(0x260bc, 13);
        equal("not-ready status queue empty", call(0x30ef0, regular), 0);
        int[] first = {21, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        int[] second = {13, 14, 15, 16, 17, 18, 19, 20};
        write(BUFFER, 1, 101);
        equal("set Basic application version", call(0x20804, 1, 0, 1, BUFFER, 0x20), 0);
        call(0x361dc, 0);
        write(0x847ff0, 1, 2);
        equal("status class ready", call(0x240a8), 0);
        equal("configure stock report period", call(0x235f4, 0, 150000), 1);
        periodicStatus(false);
        unansweredReport(0x231d4);
        equal("failed status leaves journal unsent", call(0x30ef0, regular), 0);
        equal("failed status leaves readiness clear", read(0x847fe3, 1), 0);
        equal("journal still saved", nv.get(NV_KEY)[4], 0x16);
        defaultResponse(periodicStatus(false), 0x231d4);
        equal("status acknowledged", read(0x847fe3, 1), 1);
        batch(first);
        equal("persistent first record pending", nv.get(NV_KEY)[4], 0x16);
        call(0x260bc, 4);
        unansweredReport(0x25da0);
        equal("failed report removed from transmit queue", call(0x30ef0, regular), 0);
        equal("failed report retained in NV", nv.get(NV_KEY)[4], 0x16);
        defaultResponse(periodicStatus(false), 0x231d4);
        int sequence = batch(first);
        defaultResponse(sequence, 0x25da0);
        equal("first batch committed", nv.get(NV_KEY)[4], 0);
        sequence = batch(second);
        defaultResponse(sequence, 0x25da0);
        equal("queue empty after final confirmation", call(0x30ef0, regular), 0);
        for (int i = 0; i < 20; i++) equal("persistent journal drained", nv.get(NV_KEY)[5 * i + 4], 0);
    }

    private int timerDelay(int slot, int minimum, int limit) throws Exception {
        equal("timer armed " + slot, read(0x845104 + slot, 1), 1);
        equal("framework timer callback", read(0x845250 + slot * 8, 4), 0x260bd);
        int due = read(0x845250 + slot * 8 + 4, 4);
        int delay = due - call(0x20bd8);
        if (delay < minimum || delay >= limit)
            throw new IllegalStateException("slot " + slot + " delay " + delay);
        return due;
    }

    private void basicInterview() throws Exception {
        call(0x361dc, 0); // Saved network, single-white endpoint installed.
        call(0x233f4);    // Initialize the options record from empty fixture storage.
        write(BUFFER, 1, 101);
        equal("initialize interview endpoint version", call(0x20804, 1, 0, 1, BUFFER, 0x20), 0);
        call(0x235f4, 0, 150000);
        call(0x20acc, 13);
        int options = 0x847ff0, savedOptions = 0x0b01;
        indicate(0x10, 0, 0, 0, 1, 0, 4, 0, 5, 0, 7, 0);
        indicate(0x10, 0, 0xfe, 0xff);
        equal("split Basic reads leave readiness clear", read(options, 1) & 2, 0);
        equal("split reads leave timer stopped", call(0x20af8, 13), 0);
        write(0x800740, 4, 16000 * 200);
        indicate(0x10, 0, 0xfe, 0xff, 7, 0, 5, 0, 4, 0, 1, 0, 0, 0);
        equal("interview records completion uptime", read(0x845ce0, 4), call(0x20bd8));
        equal("first interview at 200 ms", read(0x845ce0, 4), 200);
        equal("full Basic read enables reporting", read(options, 1) & 2, 2);
        equal("saved ready bit", nv.get(savedOptions)[8] & 2, 2);
        equal("cached class after interview", read(0x842439, 1), 0);
        int due = timerDelay(13, 10000, 15000);
        write(0x800740, 4, 16000 * 1200);
        indicate(0x10, 0, 0, 0, 4, 0, 1, 0, 5, 0, 7, 0, 0xfe, 0xff);
        equal("second interview refreshes completion uptime", read(0x845ce0, 4), 1200);
        equal("repeat full read preserves deadline", read(0x845250 + 13 * 8 + 4, 4), due);
        call(0x20acc, 13);
        indicate(0x10, 0, 0, 0, 4, 0, 1, 0, 5, 0, 7, 0, 0xfe, 0xff);
        timerDelay(13, 10000, 15000);
        equal("original periodic interval retained", read(0x845cdc, 4), 150000);
        defaultResponse(periodicStatus(false), 0x231d4);
    }

    private void startupRetries() throws Exception {
        call(0x361dc, 0);
        write(0x847ff0, 1, 2);
        write(BUFFER, 1, 101);
        equal("initialize app version", call(0x20804, 1, 0, 1, BUFFER, 0x20), 0);
        callUntil(0x23ad8, 0x23ae2); // Execute the startup write that marks the first status report.
        equal("startup marker", read(0x845cd4, 1), 1);
        equal("initial retry count in factory data", read(0x84331d, 1), 10);
        call(0x235f4, 0, 150000);
        equal("save first event", call(0x25c2c, 0x16), 1);
        for (int remaining = 9; remaining >= 0; remaining--) {
            periodicStatus(true);
            unansweredReport(0x23244);
            equal("remaining retries", read(0x84331d, 1), remaining);
            equal("startup still pending", read(0x845cd4, 1), 1);
            equal("journal still pending", nv.get(NV_KEY)[4] & 255, 0x16);
            int minimum = remaining == 0 ? 150000 : 5000 + 1000 * remaining;
            timerDelay(13, minimum, minimum + (remaining == 0 ? 30000 : 10000));
        }
        defaultResponse(periodicStatus(true), 0x23244);
        equal("startup acknowledged", read(0x845cd4, 1), 0);
        equal("ready flag", read(0x847fe3, 1), 1);
        equal("journal deferred", call(0x30ef0, regular), 0);
        timerDelay(13, 150000, 180000);
        int journalDue = timerDelay(30, 60000, 120000);
        int row = scheduledReport(journalDue);
        equal("journal attribute", read(row + 0x20, 2), 0xffdf);
        equal("journal code survives startup retries", read(row + 0x29, 1), 0x16);
        defaultResponse(read(row + 4, 1), 0x25da0);
        equal("journal committed", nv.get(NV_KEY)[4], 0);
    }

    private void appendDuringUpload() throws Exception {
        call(0x361dc, 0);
        write(0x800740, 4, 16000000);
        call(0x25c2c, 0x16);
        call(0x25d24);
        int first = batch(new int[]{1});
        write(0x800740, 4, 32000000);
        call(0x25d18); // Append a second event while the first frame awaits its reply.
        defaultResponse(first, 0x25da0);
        int followup = batch(new int[]{1, 2});
        if (first == followup) throw new IllegalStateException("no new sequence for combined batch");
        defaultResponse(followup, 0x25da0);
        equal("combined batch drains queue", call(0x30ef0, regular), 0);
        equal("first event committed", nv.get(NV_KEY)[4], 0);
        equal("second event committed", nv.get(NV_KEY)[9], 0);
    }

    private void joinWithPendingReports() throws Exception {
        call(0x361dc, 0);
        write(0x800740, 4, 16000000);
        equal("save journal event before join", call(0x25c2c, 0x16), 1);
        call(0x25d24);
        int oldSequence = batch(new int[]{1});
        byte[] firstPayload = outboundFrame.clone();
        int priority = read(0x847fc0, 4);
        cluster = 6;
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(0x847b28, 1, 1);
        indicateTo(2, 0, 0x11, 0);
        equal("priority report waiting", call(0x30ef0, priority), 1);
        int lightReport = call(0x30edc, priority);
        equal("queued light report cluster", read(lightReport + 0x16, 2), 6);
        equal("queued OnOff attribute", read(lightReport + 0x20, 2), 0);
        equal("queued light report value", read(lightReport + 0x24, 1), 0);
        callUntil(0x236f4, 0x25738, 5); // Enter joined status with both reports pending.
        equal("join selects clear-all mode", reg("r0"), 0);
        int afterClear = reg("lr") & ~1;
        resumeUntil(afterClear);
        equal("old light report discarded", read(priority + 8, 1), 0);
        equal("old journal report discarded", read(regular + 8, 1), 0);
        equal("saved journal survived", nv.get(NV_KEY)[4] & 255, 0x16);
        resumeUntil(RETURN);
        equal("joined state recorded", read(0x847f02, 1), 5);
        equal("new regular queue entries after join", call(0x30ef0, regular), 16);
        int onOffReports = 0;
        int start = call(0x20bd8);
        for (int ms = start; ms < start + 60000 && call(0x30ef0, regular) != 0; ms += 50) {
            write(0x800740, 4, ms * 16000);
            outboundFrame = null;
            call(0x260bc, 4);
            if (outboundFrame != null && outboundCluster == 6 && outboundFrame.length >= 7 &&
                outboundFrame[2] == 10 && outboundFrame[3] == 0 && outboundFrame[4] == 0 &&
                outboundFrame[5] == 0x10) {
                equal("new join reports default On", outboundFrame[6], 1);
                onOffReports++;
            }
        }
        equal("fresh join reports serviced", call(0x30ef0, regular), 0);
        if (onOffReports == 0) throw new IllegalStateException("missing OnOff report after join");
        cluster = 0;
        call(0x25d24);
        int newSequence = batch(new int[]{1});
        if (newSequence == oldSequence) throw new IllegalStateException("reused journal sequence");
        for (int i = 2; i < firstPayload.length; i++)
            equal("retried journal payload", outboundFrame[i], firstPayload[i]);
        int reply = prepareIndication(2, 0, 0x10, 0x0b, 0x0a, 0);
        write(reply + 0x26, 1, oldSequence);
        call(0x3f754, reply);
        equal("late response ignored", call(0x30ef0, regular), 1);
        equal("late response retained NV copy", nv.get(NV_KEY)[4] & 255, 0x16);
        defaultResponse(newSequence, 0x25da0);
        equal("current response committed journal", nv.get(NV_KEY)[4], 0);

        call(0x361dc, 1);
        equal("store event while factory new", call(0x25c2c, 0x16), 1);
        callUntil(0x25d24, 0x25a44);
        equal("not joined enqueue status", reg("r0"), 4);
        equal("journal failure callback", reg("r7"), 0x25da1);
        resumeUntil(0x25da0);
        resumeUntil(RETURN);
        equal("no journal report queued while factory new", call(0x30ef0, regular), 0);
        equal("failure leaves journal available", nv.get(NV_KEY)[4] & 255, 0x16);
    }

    private void fromSource(int source, int frameControl, int command, int... payload) throws Exception {
        int message = prepareIndication(2, 0x1234, frameControl, command, payload);
        write(message + 0x14, 2, source);
        call(0x3f754, message);
    }

    private void coordinatorTraffic() throws Exception {
        int deadline = 0x845250 + 13 * 8 + 4;
        call(0x361dc, 0);
        call(0x236a4, 1);
        write(BUFFER, 1, 101);
        equal("set version for status exchange", call(0x20804, 1, 0, 1, BUFFER, 0x20), 0);
        call(0x235f4, 0, 150000);
        int sequence = periodicStatus(false);
        int beforeAck = read(deadline, 4);
        equal("fresh deferral byte", read(0x847fe2, 1), 0);
        write(0x847fe2, 1, 1);
        fromSource(0, 0x10, 0, 1, 0);
        equal("no deferral before status acknowledgement", read(deadline, 4), beforeAck);
        write(0x847fe2, 1, 0);
        defaultResponse(sequence, 0x231d4);
        int ordinary = timerDelay(13, 150000, 180000);
        equal("deferral byte after endpoint setup and status ACK", read(0x847fe2, 1), 0);
        cluster = 6;
        fromSource(0, 0x10, 0, 0, 0);
        equal("default policy keeps status deadline on read", read(deadline, 4), ordinary);
        // Enable only this gate to test the optional path independently of board configuration.
        write(0x847fe2, 1, 1);
        fromSource(0, 0x11, 1);
        equal("light on in coordinator command handler", stackAttribute(6, 0, 1), 1);
        fromSource(0, 0x11, 0);
        equal("light off in coordinator command handler", stackAttribute(6, 0, 1), 0);
        equal("On and Off preserved status deadline", read(deadline, 4), ordinary);
        fromSource(0x2255, 0x10, 0, 0, 0);
        response(1, 0, 0, 0, 0x10, 0);
        equal("other source read keeps status deadline", read(deadline, 4), ordinary);
        fromSource(0, 0x10, 0, 0, 0);
        response(1, 0, 0, 0, 0x10, 0);
        int first = timerDelay(13, 400000, 500000);
        int later = call(0x20bd8) + 110000;
        write(0x800740, 4, later * 16000);
        fromSource(0, 0x10, 0, 0, 0);
        response(1, 0, 0, 0, 0x10, 0);
        int second = timerDelay(13, 400000, 500000);
        if (second <= first) throw new IllegalStateException("second read did not postpone status");
        equal("configured period retained", read(0x845cdc, 4), 150000);
        cluster = 0;
        call(0x25738, 0, 0); // Drain light-state reports to isolate the periodic report.
        defaultResponse(periodicStatus(false), 0x231d4);
        // The coordinator's Default Response itself also qualifies for deferral.
        timerDelay(13, 400000, 500000);
    }

    private void initialize() throws Exception {
        cluster = 0;
        nv.clear();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        regular = read(0x847f14, 4);
    }

    @Override public void run() throws Exception {
        initialize();
        try {
            fillJournal();
            delivery();
        } finally { cpu.dispose(); }
        initialize();
        try {
            basicInterview();
        } finally { cpu.dispose(); }
        initialize();
        try {
            startupRetries();
        } finally { cpu.dispose(); }
        initialize();
        try {
            coordinatorTraffic();
        } finally { cpu.dispose(); }
        initialize();
        try {
            joinWithPendingReports();
        } finally { cpu.dispose(); }
        initialize();
        try {
            appendDuringUpload();
            println("PASS factory event journal and batch confirmation");
        } finally { cpu.dispose(); }
    }
}
