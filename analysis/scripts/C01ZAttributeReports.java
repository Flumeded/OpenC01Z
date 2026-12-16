// Replay Configure Reporting, readback and the stock timer against single-white light attributes.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZAttributeReports extends C01ZZclFixture {
    private static final int TICK = 0x3ff98, TIMER = 0x84784c;
    private int cluster = 8, value, slot;
    private boolean factoryEventBuffers;
    @Override protected boolean useFactoryEventBuffers() { return factoryEventBuffers; }
    @Override protected int clusterId() { return cluster; }

    private void configure(int min, int max, int change) throws Exception {
        if (cluster == 8) indicate(0, 6, 0, 0, 0, 0x20, min & 255, min >>> 8, max & 255, max >>> 8, change);
        else indicate(0, 6, 0, 0, 0, 0x10, min & 255, min >>> 8, max & 255, max >>> 8);
        response(7, 0, 0, 0, 0);
        slot = call(0x3fa0c, 1, cluster, 0);
        if (slot == 0) throw new IllegalStateException("configured attribute missing");
        value = read(call(0x3cac8, 1, cluster, 0) + 4, 4);
    }

    private static final int BIND = BUFFER + 0x100;

    private void binding(int clusterId) throws Exception {
        // A normal extended-address binding from the light to a synthetic coordinator.
        write(BIND, 4, 0x01020304);
        write(BIND + 4, 4, 0x11223344);
        write(0x847e0c, 4, read(BIND, 4));
        write(0x847e10, 4, read(BIND + 4, 4));
        write(BIND + 8, 1, 1);
        write(BIND + 9, 2, clusterId);
        write(BIND + 11, 1, 3);
        write(BIND + 12, 4, 0x55667788);
        write(BIND + 16, 4, 0x01020304);
        write(BIND + 20, 1, 1);
        equal("add binding", call(0x4ba28, BIND), 0);
        int count = read(0x84926e, 1);
        equal("add identical binding again", call(0x36328, 1, BIND), 0);
        equal("duplicate leaves count unchanged", read(0x84926e, 1), count);
    }

    private void checkSend(int entry, int level, boolean expected) throws Exception {
        write(value, 1, level);
        outboundFrame = null;
        call(entry);
        if (!expected) {
            if (outboundFrame != null) throw new IllegalStateException("unexpected report at value " + level);
            return;
        }
        if (outboundFrame == null) throw new IllegalStateException("missing report at value " + level);
        equal("report cluster", outboundCluster, cluster);
        equal("report bytes", outboundFrame.length, 7);
        equal("Report Attributes", outboundFrame[2] & 255, 10);
        equal("attribute ID", (outboundFrame[3] & 255) | ((outboundFrame[4] & 255) << 8), 0);
        equal("attribute type", outboundFrame[5] & 255, cluster == 8 ? 0x20 : 0x10);
        equal("reported value", outboundFrame[6] & 255, level);
        equal("cached report value", read(slot + 32, 1), level);
    }

    private void levelReports() throws Exception {
        configure(2, 5, 10);
        indicate(0, 8, 0, 0, 0);
        response(9, 0, 0, 0, 0, 0x20, 2, 0, 5, 0, 10);
        equal("no binding initially", call(0x3660c, 8, 1), 0);
        call(0x40450, 1);
        equal("timer absent without binding", read(TIMER, 4), 0);
        checkSend(TICK, 50, false);
        checkSend(TICK, 50, false);
        equal("cached value unchanged without binding", read(slot + 32, 1), 0);
        binding(8);
        equal("matching endpoint and cluster", call(0x3660c, 8, 1), 1);
        equal("different cluster", call(0x3660c, 6, 1), 0);
        equal("different endpoint", call(0x3660c, 8, 2), 0);
        call(0x40450, 1);
        if (read(TIMER, 4) == 0) throw new IllegalStateException("bound timer missing");
        checkSend(TICK, 50, false);
        checkSend(TICK, 50, true);
        checkSend(TICK, 65, false); // Minimum interval.
        checkSend(TICK, 60, false); // Exactly ten above the previous report.
        checkSend(TICK, 61, true);
        checkSend(TICK, 50, false);
        checkSend(TICK, 50, true);
        for (int i = 1; i < 5; i++) checkSend(TICK, 50, false);
        checkSend(TICK, 50, true); // Maximum interval, unchanged.
    }

    private void reconfigure() throws Exception {
        configure(0, 0, 3);
        equal("single reused slot", read(0x8483e8, 1), 1);
        checkSend(0x402ac, 53, false);
        checkSend(0x402ac, 54, true);
        configure(0xffff, 0, 0);
        indicate(0, 8, 0, 0, 0);
        response(9, 0, 0, 0, 0, 0x20, 2, 0, 5, 0, 0);
        configure(0, 0xffff, 0);
        equal("no active reporting settings", call(0x3f9c0), 0);
        equal("timer callback requests removal", call(TICK), -1);
        equal("timer handle cleared", read(TIMER, 4), 0);
    }

    private void discreteReports() throws Exception {
        cluster = 6;
        configure(0, 0, 0);
        write(value, 1, 1);
        checkSend(0x402ac, 1, false);
        binding(6);
        checkSend(0x402ac, 1, true);
        checkSend(0x402ac, 1, false);
        checkSend(0x402ac, 0, true);
        equal("remove OnOff binding", call(0x36328, 0, BIND), 0);
        equal("binding lookup after removal", call(0x3660c, 6, 1), 0);
        equal("level binding retained", call(0x3660c, 8, 1), 1);
        checkSend(0x402ac, 1, false);
    }

    private void initialize() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        write(0x847ddd, 1, 4);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        equal("CurrentLevel type", read(call(0x3cac8, 1, 8, 0) + 2, 1), 0x20);
        call(0x3f990);
        call(0x4f9d0);
        call(0x4b2f8);
    }

    private void at(int millis, int level, boolean expected) throws Exception {
        write(0x800740, 4, millis * 16000);
        checkSend(0x2b53c, level, expected);
    }

    private void scheduledReports() throws Exception {
        cluster = 8;
        binding(8);
        write(BUFFER, 4, 10);
        equal("unknown default attribute rejected", call(0x47f70, 1, 0x104, 8, 0xabcd, 2, 5, BUFFER), 0x86);
        equal("rejected rule consumes no slot", read(0x8483e8, 1), 0);
        equal("install default rule", call(0x47f70, 1, 0x104, 8, 0, 2, 5, BUFFER), 0);
        equal("keep existing rule", call(0x47f70, 1, 0x104, 8, 0, 1, 2, BUFFER), 0x8a);
        slot = call(0x3fa0c, 1, 8, 0);
        value = read(call(0x3cac8, 1, 8, 0) + 4, 4);
        call(0x25178);
        equal("registered application poll", read(0x8477f8, 4), 0x25081);
        at(0, 50, false);
        int timer = read(TIMER, 4);
        equal("scheduled report tick", read(timer, 4), TICK | 1);
        equal("one-second period", read(timer + 8, 4), 16000000);
        at(1000, 50, false);
        at(1999, 50, false);
        at(2000, 50, true);
        at(3000, 60, false);
        at(4000, 60, false);
        at(5000, 61, true);
        for (int ms = 6000; ms < 10000; ms += 1000) at(ms, 61, false);
        at(10000, 61, true);
        call(0x24610);
        equal("timer cancelled", read(TIMER, 4), 0);
        write(0x847ddd, 1, 1);
        at(11000, 90, false);
        equal("factory-new poll leaves reporting stopped", read(TIMER, 4), 0);
    }

    private void restoreLevelBinding(int restoredLevel) throws Exception {
        cluster = 8;
        binding(8);
        configure(2, 5, 10);
        call(0x25178);
        at(0, 50, false);
        at(1000, 50, false);
        at(2000, 50, true);

        equal("remove level binding", call(0x36328, 0, BIND), 0);
        equal("binding removed", call(0x3660c, 8, 1), 0);
        at(3000, 65, false);
        at(4000, 80, false);
        equal("unbound attempt leaves last reported level", read(slot + 32, 1), 50);
        equal("minimum interval restarted", read(slot + 14, 4), 2000);
        equal("maximum interval restarted", read(slot + 18, 4), 5000);
        // Read Attributes still returns the current level while reporting has no destination.
        indicate(0, 0, 0, 0);
        response(1, 0, 0, 0, 0x20, 80);
        binding(8);
        at(5000, restoredLevel, false);
        if (restoredLevel == 90) {
            at(6000, 90, true);
        } else {
            for (int ms = 6000; ms < 9000; ms += 1000) at(ms, restoredLevel, false);
            at(9000, restoredLevel, true);
        }
    }

    private void reportWithOccupiedBuffers() throws Exception {
        cluster = 8;
        configure(0, 0, 3);
        binding(8);
        factoryEventBuffers = true;
        call(0x310b4);
        checkSend(0x402ac, 50, true);
        int[] held = new int[32];
        for (int i = 0; i < held.length; i++) {
            held[i] = call(0x310bc, 9);
            if (held[i] == 0) throw new IllegalStateException("missing event buffer " + i);
        }
        checkSend(0x402ac, 80, false);
        equal("value cached after unsuccessful encoding", read(slot + 32, 1), 80);
        for (int address : held) equal("release owned buffer", call(0x311b0, address), 0);
        checkSend(0x402ac, 80, false);
        checkSend(0x402ac, 83, false);
        checkSend(0x402ac, 84, true);
    }

    @Override public void run() throws Exception {
        initialize();
        try {
            levelReports();
            reconfigure();
            discreteReports();
        } finally { cpu.dispose(); }
        initialize();
        try {
            cluster = 8;
            indicate(0, 8, 0, 0, 0);
            response(9, 0, 0, 0, 0, 0x20, 0, 0, 255, 255, 0);
            cluster = 6;
            indicate(0, 8, 0, 0, 0);
            response(9, 0, 0, 0, 0, 0x10, 0, 0, 0, 0);
        } finally { cpu.dispose(); }
        nv.clear(); // Independent factory defaults for the scheduler replay.
        initialize();
        try {
            scheduledReports();
        } finally { cpu.dispose(); }
        nv.clear();
        for (int restoredLevel : new int[]{90, 52}) {
            initialize();
            try { restoreLevelBinding(restoredLevel); }
            finally { cpu.dispose(); }
            nv.clear();
        }
        initialize();
        try {
            reportWithOccupiedBuffers();
            println("PASS factory attribute reporting");
        } finally { cpu.dispose(); }
    }
}
