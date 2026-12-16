// Replay a router receiving a beacon request and submitting its response to the radio ring.
// @category C01Z
public class C01ZBeaconResponse extends C01ZChannelScan {
    private static final int BUDGET = 0x84d67b, SOURCE = 0x3456, PAN = 0x2345;

    private int request() throws Exception {
        int p = call(0x14c8);
        if (p == 0) throw new IllegalStateException("no command buffer");
        write(p + 4, 4, p + 0x60);
        write(p + 0x60, 1, 7);
        return p;
    }

    private void prepare() throws Exception {
        initialize();
        write(0x847ddd, 1, 0x84);
        write(0x847e72, 1, 2);
        write(0x847e33, 1, 15);
        write(0x847e18, 2, PAN);
        write(0x847e1a, 2, SOURCE);
        write(0x847e5c, 4, 0x12345678);
        write(0x847e60, 4, 0x02102030);
        write(0x847e75, 1, 2);
        write(0x847e71, 1, 3);
        write(0x847e74, 1, 0x37);
    }

    private int scheduledDelay() {
        equal("delayed beacon transmission callback", reg("r0"), 0x45b35);
        int us = reg("r2");
        if (us < 1000 || us > 128000 || us % 1000 != 0)
            throw new IllegalStateException("unexpected beacon delay " + us);
        return us;
    }

    private void transmission(int count, boolean fail) throws Exception {
        prepare();
        int p = request();
        callUntil(0x468a0, 0x45e3c, p, BUFFER, 0);
        equal("three attempts initially available", read(BUDGET, 1), 3);
        resumeUntil(0x2b3cc);
        int us = scheduledDelay();
        resumeUntil(RETURN);
        equal("request released", read(p + 0xc3, 1) & 1, 0);
        for (int n = 1; n <= count; n++) {
            int deadline = read(CLOCK, 4) + us * 16;
            tick(deadline - 1);
            equal("no early transmit", read(0x847979, 1), n - 1);
            tick(deadline);
            equal("beacon queued for radio", read(0x847979, 1), n);
            int ring = call(0x46fc4), packet = read(ring + 4, 4), frame = read(ring + 8, 4);
            equal("reserved beacon buffer", packet, read(0x84d680, 4));
            equal("beacon completion handle", read(packet + 0xc1, 1), 0xe3);
            equal("MAC length without FCS", read(ring + 1, 1), 26);
            equal("short-source broadcast beacon", read(frame, 2), 0x8000);
            equal("source PAN", read(frame + 3, 2), PAN);
            equal("source short address", read(frame + 5, 2), SOURCE);
            equal("Zigbee PRO beacon", read(frame + 11, 2), 0x2200);
            equal("Zigbee depth and both capacity bits", read(frame + 13, 1), 0x9c);
            equal("extended PAN low", read(frame + 14, 4), 0x12345678);
            equal("extended PAN high", read(frame + 18, 4), 0x02102030);
            equal("network update ID", read(frame + 25, 1), 0x37);
            equal("attempts remaining", read(BUDGET, 1), 3 - n);
            write(ring + 2, 1, fail ? 0xe1 : 0); // Local MAC transmission result.
            if (n < count) {
                callUntil(0x32e48, 0x2b3cc, ring);
                us = scheduledDelay();
                resumeUntil(RETURN);
            } else call(0x32e48, ring);
            write(0x847980, 1, 1);
        }
        tick(read(CLOCK, 4) + 128001 * 16);
        equal("no additional beacon", read(0x847979, 1), count);
    }

    private void suppressed(int networkFlags, int capability, int payloadLength) throws Exception {
        prepare();
        write(0x847ddd, 1, networkFlags);
        write(0x847e72, 1, capability);
        write(0x847e33, 1, payloadLength);
        int p = request();
        call(0x468a0, p, BUFFER, 0);
        equal("input buffer released when silent", read(p + 0xc3, 1) & 1, 0);
        equal("no reserved beacon", read(read(0x84d680, 4) + 0xc3, 1) & 8, 0);
        tick(129000 * 16);
        equal("no transmitted response", read(0x847979, 1), 0);
    }

    // Install a test subscriber through the factory setter. These return stubs are
    // fixture choices; their addresses are not evidence of a stock registration.
    private void receiveFilter(int slot, boolean installTable, int callback) throws Exception {
        prepare();
        int table = BUFFER + 0x80;
        if (installTable) {
            for (int i = 0; i < 3; i++) write(table + i * 4, 4, i == slot ? callback : 0x185d9);
            call(0x45588, table);
            equal("stored MAC subscriber table", read(0x847968, 4), table);
        }
        int p = call(0x14c8), frame = p + 0x30;
        write(p + 4, 4, frame);
        write(p + 0x14, 1, 118);
        int header = slot == 2 ? 17 : 7;
        if (slot == 0) {
            write(frame, 2, 0x0803);
            write(frame + 7, 1, 7);
        } else if (slot == 1) {
            write(frame, 2, 0x8000);
            write(frame + 7, 2, 0x0fff);
            write(frame + 11, 2, 0x2200);
            write(p + 0x13, 1, 26);
        } else {
            write(frame, 2, 0xc823);
            write(frame + header, 1, 1);
            write(frame + header + 1, 1, 0x8e);
            write(BUFFER + 0x12, 4, 0x12345678);
        }
        if (callback == 0) {
            call(0x45090, p, BUFFER, header);
        } else {
            callUntil(0x45090, slot == 2 ? 0x467b8 : 0x45398, p, BUFFER, header);
            equal("selected subscriber", reg("r3"), callback);
            resumeUntil(callback & ~1);
            equal("subscriber first argument", reg("r0"), slot == 2 ? p : frame);
            resumeUntil(RETURN);
        }
        boolean allowed = callback != 0x185d9;
        int queued = call(0x32a74, 1, BUFFER);
        if (slot == 0) {
            equal("remaining beacon attempts", read(BUDGET, 1), allowed ? 2 : 0);
            equal("request has no upward indication", queued, 0);
        } else if (allowed) {
            if (queued == 0) throw new IllegalStateException("expected MAC indication");
            equal("indication buffer", read(BUFFER + 4, 4), p);
            equal("indication primitive", read(p + 0xc0, 1), slot == 1 ? 0x4c : 0x47);
            if (slot == 2) {
                equal("association source address", read(p, 4), 0x12345678);
                equal("association capability", read(p + 8, 1), 0x8e);
            }
        } else {
            equal("filtered packet has no upward indication", queued, 0);
        }
        if (slot == 0 || !allowed)
            equal("consumed buffer released", read(p + 0xc3, 1) & 1, 0);
    }

    private void dataBypassesFilters() throws Exception {
        prepare();
        int table = BUFFER + 0x80;
        for (int slot = 0; slot < 3; slot++) write(table + 4 * slot, 4, 0x185d9);
        call(0x45588, table);
        int p = call(0x14c8), frame = p + 0x30;
        write(p + 4, 4, frame);
        write(p + 0x13, 1, 11);
        write(frame, 2, 0x8841);
        write(frame + 9, 2, 0x0108);
        call(0x45090, p, BUFFER, 9);
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing data indication");
        equal("data indication buffer", read(BUFFER + 4, 4), p);
        equal("data indication primitive", read(p + 0xc0, 1), 0x42);
        equal("data payload", read(read(p + 4, 4), 2), 0x0108);
    }

    @Override public void run() throws Exception {
        try {
            suppressed(0x80, 2, 15);
            suppressed(0x84, 0, 15);
            suppressed(0x84, 2, 0);
            for (int slot = 0; slot < 3; slot++) {
                receiveFilter(slot, false, 0);
                receiveFilter(slot, true, 0);
                receiveFilter(slot, true, 0x185d9); // Returns zero.
                receiveFilter(slot, true, 0x2bf49); // Returns the nonzero input pointer.
            }
            dataBypassesFilters();
            transmission(1, false);
            transmission(3, true);
            println("PASS factory beacon response");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
