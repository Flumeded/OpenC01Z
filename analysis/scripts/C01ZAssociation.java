// Execute stock factory-new association from discovery beacons through the MAC response.
// @category C01Z
public class C01ZAssociation extends C01ZChannelScan {
    @Override protected byte[] readFlash(int address, int size) {
        if (address == 0xff000 && size == 8) {
            return new byte[]{0x10, 0x32, 0x54, 0x76, 0x11, 0x22, 0x33, 0x44}; // Synthetic EUI.
        }
        return super.readFlash(address, size);
    }

    private enum Reply { NO_ACK, ACCEPT, TIMEOUT, POLL_EMPTY, POLL_NO_ACK }

    private void freshAssociation(boolean firstOpen, boolean secondOpen, int firstDepth,
                                  int secondDepth, int secondRssi, int expectedRouter, Reply reply) throws Exception {
        initialize();
        call(0x4fa6c); // Fresh address map and neighbor free list as in network initialization.
        call(0x53b58);
        call(0x33c1c);
        write(0x847e75, 1, 2); // Factory light's Zigbee stack profile.
        write(0x847eb9, 1, 3);
        call(0x453bc, 1); // MAC PIB defaults include the computed association response wait.
        call(0x4539c, HOME_CHANNEL);
        int mask = 0x07fff800, dwell = 138240 * 16;
        call(0x48418, mask, 3);
        write(BUFFER, 4, mask);
        write(BUFFER + 4, 1, 3);
        call(0x37a6c, BUFFER, 0x3092d);
        call(0x4f5e8);
        call(0x45528);
        for (int i = 0; i < 16; i++) {
            if (i != 0) tick(i * dwell);
            beacon(i + 1, true);
            if (i == 4) {
                receiveBeacon(0x2222, 0x12345678, -60, firstDepth, firstOpen);
                receiveBeacon(0x3333, 0x12345678, secondRssi, secondDepth, secondOpen);
                equal("MAC heard both beacons", read(0x84d68d, 1), 2);
                equal("network discovery candidates", call(0x5489c), (firstOpen ? 1 : 0) + (secondOpen ? 1 : 0));
            }
        }
        tick(16 * dwell);
        tick(2273 * 16000);
        call(0x4f5e8);
        call(0x45528);
        call(0x4f5e8);
        tick(17 * dwell);
        tunedTo(HOME_CHANNEL);
        call(0x4f5e8);
        call(0x4f5e8); // Next network pump handles the newly posted join request.
        if (expectedRouter == 0) {
            equal("no association frame queued", read(0x847979, 1), 16);
            equal("no queued MAC request", call(0x32a74, 2, BUFFER), 0);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing association failure");
            int result = read(BUFFER + 4, 4);
            equal("discovery completion callback", read(BUFFER, 4), 0x36d79);
            equal("no eligible discovery candidate", read(result, 1), 0xca);
            return;
        }
        callUntil(0x45528, 0x456c4);
        int association = reg("r0");
        equal("association request channel", read(association, 1), 15);
        equal("association request PAN ID", read(association + 2, 2), 0x2345);
        equal("association request destination", read(association + 4, 2), expectedRouter);
        equal("short address selected", read(association + 12, 1), 2);
        int capability = read(association + 13, 1);
        resumeUntil(RETURN);
        tunedTo(15);
        equal("association sent to transmit ring", read(0x847979, 1), 17);
        int slot = call(0x46fc4), frame = read(slot + 8, 4);
        equal("MAC association request header", read(frame, 2), 0xc823);
        equal("outgoing PAN ID", read(frame + 3, 2), 0x2345);
        equal("outgoing destination", read(frame + 5, 2), expectedRouter);
        equal("unassigned source PAN", read(frame + 7, 2), 0xffff);
        equal("MAC association command", read(frame + 17, 1), 1);
        equal("advertised capability", read(frame + 18, 1), capability);
        if (reply != Reply.NO_ACK) {
            pollForAssociation(slot, association, expectedRouter, reply);
            return;
        }
        write(slot + 2, 1, 0xe9); // Local radio completion: no ACK for the association request.
        call(0x32e48, slot);
        equal("association no-ACK status", read(association + 10, 1), 0xe9);
        call(0x4f5e8);
        call(0x4f5e8);
        if (firstOpen && secondOpen) {
            write(0x847980, 1, 1);
            call(0x45528);
            equal("another association transmitted", read(0x847979, 1), 18);
            int next = call(0x46fc4), nextFrame = read(next + 8, 4);
            equal("retry addressed to other router", read(nextFrame + 5, 2), expectedRouter == 0x2222 ? 0x3333 : 0x2222);
            equal("retry is a MAC association request", read(nextFrame + 17, 1), 1);
            write(next + 2, 1, 0xe9);
            call(0x32e48, next);
            call(0x4f5e8);
        }
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing final join result");
        equal("join result callback", read(BUFFER, 4), 0x37821);
        equal("join failed after candidates exhausted", read(read(BUFFER + 4, 4) + 2, 1), 0xc4);
    }

    private void pollForAssociation(int slot, int association, int parent, Reply reply) throws Exception {
        int sent = read(CLOCK, 4);
        write(slot + 2, 1, 0);
        call(0x32e48, slot);
        write(0x847980, 1, 1);
        int pollTime = sent + 200000 * 16;
        tick(pollTime - 1);
        equal("no poll before 200 ms", read(0x847979, 1), 17);
        tick(pollTime);
        equal("poll at 200 ms", read(0x847979, 1), 18);
        int poll = call(0x46fc4), frame = read(poll + 8, 4);
        equal("data request header", read(frame, 2), 0xc863);
        equal("poll destination", read(frame + 5, 2), parent);
        equal("data request command", read(frame + 15, 1), 4);
        equal("waiting for association response", read(STATE, 1), 5);
        int timer = read(0x84d67c, 4);
        equal("association response timeout callback", read(timer, 4), 0x45621);
        int wait = read(timer + 8, 4);
        equal("wait computed from the initialized MAC attributes", read(0x847e20, 2), 11008);
        equal("response timeout in 16 MHz ticks", wait, 176128 * 16);
        int pollPacket = read(poll + 4, 4);
        equal("association uses an internal poll", read(pollPacket + 0xc1, 1), 0xe9);
        int status = reply == Reply.POLL_NO_ACK ? 0xe9 : 0;
        if (reply != Reply.POLL_EMPTY && status == 0) write(poll, 1, read(poll, 1) | 0x10);
        write(poll + 2, 1, status);
        call(0x32e48, poll);
        equal("internal poll packet released", read(pollPacket + 0xc3, 1) & 1, 0);
        equal("no public poll confirmation", call(0x32a74, 1, BUFFER), 0);
        equal("association timer retained", read(0x84d67c, 4), timer);
        if (reply != Reply.ACCEPT) {
            tick(pollTime + wait - 1);
            equal("request outstanding just before expiry", read(0x84796c, 4), association);
            tick(pollTime + wait);
            equal("timeout confirmation", read(association + 0xc0, 1), 0x46);
            equal("no data before expiry", read(association + 10, 1), 0xeb);
        } else {
            int p = call(0x14c8), incoming = p + 0x38;
            write(incoming, 2, 0xcc63); // Extended source and destination, PAN compression.
            write(incoming + 2, 1, 0x27);
            write(incoming + 3, 2, 0x2345);
            write(incoming + 5, 4, read(0x847e0c, 4));
            write(incoming + 9, 4, read(0x847e10, 4));
            write(incoming + 13, 4, 0x18273645);
            write(incoming + 17, 4, 0x54637281);
            write(incoming + 21, 1, 2); // MAC association response.
            write(incoming + 22, 2, 0x6677);
            write(incoming + 24, 1, 0);
            receive(p, incoming, 25, -60);
            equal("successful MAC confirm", read(p + 0xc0, 1), 0x46);
            equal("parent extended address low word", read(p, 4), 0x18273645);
            equal("MAC assigned short address", read(p + 8, 2), 0x6677);
            equal("association status", read(p + 10, 1), 0);
            equal("short address installed", read(0x847e1a, 2), 0x6677);
            equal("response timer removed", read(0x84d67c, 4), 0);
            // Install the same ROM table used by the factory Touchlink initializer.
            call(0x33170, 0x5b438);
            int ranges = 0x847e88;
            for (int i = 0; i < 4; i++) write(ranges + 2 * i, 2, 0x6001 + i);
            callUntil(0x4f5e8, 0x52bf0);
            equal("network receives successful association", reg("r0"), p);
            resumeUntil(0x52d7c);
            equal("registered allocation-range reset callback", reg("r2"), 0x31311);
            resumeUntil(0x31310);
            resumeUntil(0x52c3a);
            for (int i = 0; i < 4; i++) equal("cleared allocation boundary", read(ranges + 2 * i, 2), 0);
            resumeUntil(0x5241c);
            equal("network association status", reg("r1"), 0);
            resumeUntil(RETURN);
            equal("network processed assigned address", read(0x847e66, 2), 0x6677);
            equal("network retained chosen parent", call(0x53fdc), parent);
        }
        equal("association idle", read(STATE, 1), 0);
        equal("outstanding association cleared", read(0x84796c, 4), 0);
    }

    @Override public void run() throws Exception {
        try {
            freshAssociation(true, true, 1, 1, -30, 0x3333, Reply.NO_ACK);
            freshAssociation(true, true, 1, 3, -30, 0x3333, Reply.NO_ACK);
            freshAssociation(true, true, 3, 1, -70, 0x3333, Reply.NO_ACK);
            freshAssociation(true, true, 1, 3, -70, 0x2222, Reply.NO_ACK);
            freshAssociation(true, false, 3, 1, -30, 0x2222, Reply.NO_ACK);
            freshAssociation(false, false, 1, 1, -30, 0, Reply.NO_ACK);
            freshAssociation(true, true, 1, 1, -60, 0x2222, Reply.ACCEPT);
            freshAssociation(false, true, 1, 1, -60, 0x3333, Reply.TIMEOUT);
            freshAssociation(false, true, 1, 1, -60, 0x3333, Reply.POLL_EMPTY);
            freshAssociation(false, true, 1, 1, -60, 0x3333, Reply.POLL_NO_ACK);
            println("PASS factory association");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
