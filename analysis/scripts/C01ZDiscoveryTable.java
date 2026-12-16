// Exercise discovery and rejoin with ordinary synthetic beacon indications.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZDiscoveryTable extends C01ZNetworkFlashFixture {
    private static final int PAN = 0x12345678, OTHER = 0x12345679, HIGH = 0x02102030;
    private static final int PARENT = 0x2121, ALTERNATE = 0x2323;
    private static final int BEACON = 0x847e24, PAN_ID = 0x2345, NWK = 0x4f5e8;

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        call(0x53b58);
        call(0x54744);
        write(0x847ddf, 1, 0x30); // Active scan during network formation accepts different PANs.
        write(0x847e75, 1, 2);
        write(0x847e18, 2, PAN_ID);
        write(0x847e66, 2, 0x6789);
    }

    private int message() throws Exception {
        int p = call(0x14c8);
        if (p == 0) throw new IllegalStateException("no stack buffer");
        return p;
    }

    private void requestPermit(int duration, int expectedStatus) throws Exception {
        equal("posted permit-join request", call(0x37938, duration), 0);
        call(NWK);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing permit confirmation");
        equal("permit confirmation callback", read(BUFFER, 4), 0x37931);
        int packet = read(BUFFER + 4, 4);
        equal("permit confirmation status", read(packet, 1), expectedStatus);
        call(0x37930, packet);
        equal("confirmation buffer released", read(packet + 0xc3, 1) & 1, 0);
    }

    private void managementReplies() throws Exception {
        initialize();
        // Exercise the response serializer only, entirely in emulated memory.
        for (int status : new int[]{0, 0xc8}) {
            int buffer = message();
            int peer = status == 0 ? PARENT : ALTERNATE;
            int sequence = status == 0 ? 0x53 : 0x94;
            callUntil(0x39f24, 0x2da80, buffer, status, sequence, peer);
            equal("management leave reply cluster", reg("r2"), 0x8034);
            equal("reply goes to original requester", read(reg("r1"), 2), peer);
            equal("two-byte leave response", reg("r3"), 2);
            equal("original sequence and result", read(read(reg("sp"), 4), 2), sequence | (status << 8));
            resumeUntil(RETURN);
            equal("reply buffer released", read(buffer + 0xc3, 1) & 1, 0);
        }

        int stockTable = 0x59324;
        equal("stock permit observer slot is empty", read(stockTable + 24, 4), 0);
        for (boolean observer : new boolean[]{false, true}) {
            int table = stockTable;
            if (observer) {
                table = BUFFER + 0x200;
                cpu.writeMemory(toAddr(table), cpu.readMemory(toAddr(stockTable), 32));
                write(table + 24, 4, 0x26335); // Synthetic observer, points to a single return.
            }
            write(0x847a54, 4, table);
            int packet = message(), data = packet + 0x60;
            write(packet + 2, 2, 0xffff);
            write(packet + 12, 4, data);
            write(data, 1, 0x57);
            int seconds = observer ? 3 : 0;
            write(data + 1, 1, seconds);
            callUntil(0x39844, 0x32c14, packet);
            equal("ordinary local permit request queue", reg("r0"), 3);
            equal("ordinary local permit primitive", reg("r1"), 0x77);
            equal("queued window duration", read(reg("r2"), 1), seconds);
            if (observer) {
                resumeUntil(0x3990c);
                equal("registered permit observer", reg("r3"), 0x26335);
                resumeUntil(0x26334);
                equal("observer sees requested duration", read(reg("r0"), 1), seconds);
            }
            resumeUntil(RETURN);
        }
    }

    private void permitWindow() throws Exception {
        initialize();
        write(0x847e72, 1, 2);
        write(0x847ddd, 1, 4);
        requestPermit(2, 0);
        int timer = read(0x8479b8, 4);
        equal("permit timer callback", read(timer, 4), 0x558a9);
        equal("permit timer interval", read(timer + 8, 4), 16000000);
        for (int second = 1; second <= 3; second++) {
            write(0x800740, 4, second * 16000000);
            call(0x2b53c);
            int open = second < 3 ? 1 : 0;
            equal("permit flag", (read(0x847ddd, 1) >> 1) & 1, open);
            equal("association permit", read(0x847e34, 1), open);
        }
        equal("expired timer cleared", read(0x8479b8, 4), 0);
        requestPermit(1, 0);
        requestPermit(255, 0);
        equal("indefinite permit has no timer", read(0x8479b8, 4), 0);
        write(0x800740, 4, 5 * 16000000);
        call(0x2b53c);
        equal("previous timer no longer closes window", read(0x847ddd, 1) & 2, 2);
        requestPermit(0, 0);
        equal("explicit close", read(0x847ddd, 1) & 2, 0);
        write(0x847ddd, 1, 0);
        requestPermit(2, 0xc2);
        equal("no timer when unjoined", read(0x8479b8, 4), 0);
    }

    private void build(int pan, int depth, boolean capacity) throws Exception {
        write(0x847e5c, 4, pan);
        write(0x847e60, 4, HIGH);
        write(0x847e71, 1, depth);
        write(0x847e74, 1, 0x37);
        call(0x5235c);
        equal("Zigbee PRO beacon", read(BEACON, 2), 0x2200);
        equal("advertised depth and capacity bits", read(BEACON + 2, 1), (depth << 3) | (capacity ? 0x84 : 0));
        equal("extended PAN low", read(BEACON + 3, 4), pan);
        equal("extended PAN high", read(BEACON + 7, 4), HIGH);
        equal("unused transmit offset", read(BEACON + 11, 3), 0xffffff);
        equal("update ID", read(BEACON + 14, 1), 0x37);
        equal("beacon payload length", read(0x847e33, 1), 15);
    }

    private void announce(int pan, int sender, int mode, int depth, int quality, boolean open) throws Exception {
        announceOn(15, pan, sender, mode, depth, quality, open);
    }

    private void announceOn(int channel, int pan, int sender, int mode, int depth, int quality, boolean open) throws Exception {
        announceOn(channel, pan, sender, mode, depth, quality, open, true);
    }

    private void announceOn(int channel, int pan, int sender, int mode, int depth, int quality,
                            boolean open, boolean capacity) throws Exception {
        int children = read(0x849662, 1);
        if (!capacity) write(0x849662, 1, read(0x84348e, 1));
        build(pan, depth, capacity);
        write(0x849662, 1, children);
        deliverBeacon(cpu.readMemory(toAddr(BEACON), 15), channel, sender, mode, quality, open);
    }

    private void deliverBeacon(byte[] bytes, int channel, int sender, int mode, int quality, boolean open) throws Exception {
        int p = message(), payload = p + 0x60;
        cpu.writeMemory(toAddr(payload), bytes);
        write(p + 4, 2, PAN_ID);
        write(p + 6, 2, open ? 0x8fff : 0x0fff);
        write(p + 8, 4, sender);
        write(p + 12, 4, 0x02445566);
        write(p + 16, 1, mode);
        write(p + 0x1c, 1, channel);
        write(p + 0x1f, 1, quality);
        write(p + 0x28, 4, payload);
        equal("queue beacon indication", call(0x32c14, 1, 0x4c, p), 0);
        call(NWK);
        equal("indication released", read(p + 0xc3, 1) & 1, 0);
    }

    private int slot(int number) throws Exception { return call(0x548a8, number); }
    private void row(int index, int pan, int sender, int mode, int depth, int lqi) throws Exception {
        int r = slot(index);
        equal("PAN low", read(r, 4), pan);
        equal("PAN high", read(r + 4, 4), HIGH);
        equal("reported address mode", read(r + 20, 1), mode);
        equal("source address", mode == 3 ? read(r + 8, 4) : read(r + 16, 2), sender);
        if (mode == 3) equal("source IEEE high", read(r + 12, 4), 0x02445566);
        equal("depth", read(r + 22, 1) & 15, depth);
        equal("LQI", read(r + 25, 1), lqi);
    }

    private void capacity() throws Exception {
        initialize();
        int[] depths = {3, 7, 5, 4, 6, 2};
        for (int i = 0; i < depths.length; i++) announce(PAN, 0x1000 + i, 2, depths[i], 100 + i, true);
        equal("discovery slots filled", call(0x5489c), 6);
        announce(PAN, 0x1006, 2, 3, 16, true);
        row(0, PAN, 0x1000, 2, 3, 100);
        row(1, PAN, 0x1006, 2, 3, 16);
        row(2, PAN, 0x1002, 2, 5, 102);
        announce(PAN, 0x1007, 2, 6, 244, true);
        row(0, PAN, 0x1000, 2, 3, 100);
        row(1, PAN, 0x1006, 2, 3, 16);
        for (int i = 2; i < 6; i++) row(i, PAN, 0x1000 + i, 2, depths[i], 100 + i);
        announce(PAN, 0x1006, 2, 10, 18, true);
        row(1, PAN, 0x1006, 2, 10, 18);
        announce(PAN, 0x1008, 2, 1, 22, true);
        row(0, PAN, 0x1008, 2, 1, 22); // Slot one has greater depth but follows slot zero.
        row(1, PAN, 0x1006, 2, 10, 18);
        equal("still exactly six", call(0x5489c), 6);
    }

    private void keys() throws Exception {
        initialize();
        announce(PAN, PARENT, 2, 3, 40, false);
        announce(OTHER, PARENT, 2, 4, 50, true);
        announce(PAN, 0x12340000 | PARENT, 3, 5, 60, true);
        announce(OTHER, 0x12340000 | PARENT, 3, 6, 70, true);
        announce(PAN, 0x12340000 | PARENT, 3, 8, 90, true);
        equal("distinct PAN and source combinations", call(0x5489c), 4);
        row(0, PAN, PARENT, 2, 3, 40);
        row(1, OTHER, PARENT, 2, 4, 50);
        row(2, PAN, 0x12340000 | PARENT, 3, 8, 90);
        row(3, OTHER, 0x12340000 | PARENT, 3, 6, 70);
        write(BUFFER, 4, PAN);
        write(BUFFER + 4, 4, HIGH);
        equal("first open eligible entry in the requested PAN", call(0x548bc, BUFFER), slot(2));
        announce(PAN, PARENT, 2, 3, 0, true);
        equal("zero quality excluded", call(0x548bc, BUFFER), slot(2));
        announce(PAN, PARENT, 2, 3, 40, true);
        equal("earlier nonzero open entry chosen", call(0x548bc, BUFFER), slot(0));
        int limit = read(0x84348e, 1);
        write(0x849662, 1, limit);
        build(PAN, 5, false);
    }

    private void knownParent() throws Exception {
        call(0x4f9d0);
        write(BUFFER, 4, 0x44556677);
        write(BUFFER + 4, 4, HIGH);
        equal("map former parent", call(0x4fda0, PARENT, BUFFER, BUFFER + 8), 0);
        int r = BUFFER + 0x40;
        write(r + 0x1a, 2, read(BUFFER + 8, 2));
        write(r + 0x22, 1, 3);
        write(r + 0x26, 1, 100);
        if (call(0x545a4, r, 0) == 0) throw new IllegalStateException("missing parent row");
        write(0x847e16, 2, PARENT);
    }

    private int attempted(int selected, int parent) throws Exception {
        resumeUntil(0x45fac);
        int p = reg("r0");
        equal("selected discovery row", read(0x847dcc, 4), selected);
        equal("addressed rejoin request", read(p + 0xb, 2), parent);
        equal("internal rejoin handle", read(p + 0x19, 1), 0xc3);
        int payload = read(p + 0x15, 4), length = read(p + 0x14, 1);
        equal("NWK rejoin request command", read(payload + length - 2, 1), 6);
        return p;
    }

    private int prepareRejoinResponse(int sender, int status, int assignedAddress) throws Exception {
        int header = BUFFER + 0x100, command = BUFFER + 0x180, response = message();
        write(header + 2, 2, sender);
        write(header + 5, 1, 0x18);
        write(header + 8, 4, read(0x847e0c, 4));
        write(header + 12, 4, read(0x847e10, 4));
        write(header + 16, 4, 0x13572468);
        write(header + 20, 4, HIGH);
        write(command, 1, 7);
        write(command + 4, 2, assignedAddress);
        write(command + 6, 1, status);
        return response;
    }

    private int alternateResponds(int outgoing, int period, boolean roomForParent) throws Exception {
        call(0x45f1c, outgoing, 0);
        call(NWK);
        if (read(0x8479a8, 4) == 0) throw new IllegalStateException("missing second response timer");
        int clock = 0x800740;
        write(clock, 4, read(clock, 4) + period * 16);
        call(0x2b53c);
        equal("one tick waiting for alternate", read(0x8479a4, 1), 1);
        int response = prepareRejoinResponse(ALTERNATE, 0, 0x678a);
        callUntil(0x53034, 0x531f0, response, BUFFER + 0x100, BUFFER + 0x180);
        equal("parent insertion returned a row", reg("r0") != 0 ? 1 : 0, roomForParent ? 1 : 0);
        resumeUntil(RETURN);
        equal("alternate reply cancelled timer", read(0x8479a8, 4), 0);
        equal("tick counter cleared", read(0x8479a4, 1), 0);
        equal("parent lookup after response", call(0x53fdc), roomForParent ? ALTERNATE : 0xfffe);
        equal("parent short address saved in RAM", read(0x847e16, 2), ALTERNATE);
        equal("local network address", read(0x847e66, 2), 0x678a);
        equal("scan results cleared after success", call(0x5489c), 0);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing successful join confirmation");
        equal("join completion callback", read(BUFFER, 4), 0x37821);
        equal("join completion buffer", read(BUFFER + 4, 4), response);
        equal("reported local address", read(response, 2), 0x678a);
        equal("join success", read(response + 2, 1), 0);
        equal("reported channel", read(response + 3, 1), 15);
        equal("reported extended PAN", read(response + 4, 4), PAN);
        write(clock, 4, read(clock, 4) + 4 * period * 16);
        call(0x2b53c);
        equal("no obsolete retry after success", call(0x32a74, 0, BUFFER), 0);
        return response;
    }

    private int startRejoinWindow(boolean poll, int macStatus, boolean alternate) throws Exception {
        initialize();
        call(0x453bc, 1);
        write(0x847e18, 2, PAN_ID);
        equal("factory duration setting", read(0x847e3d, 1), 32);
        equal("default receiver active while idle", read(0x847e47, 1), 1);
        write(0x847e47, 1, poll ? 0 : 1);
        knownParent();
        write(0x847ddf, 1, 0x70); // Saved-network rejoin scan.
        announce(PAN, PARENT, 2, 5, 24, false);
        if (alternate) {
            announce(PAN, ALTERNATE, 2, 1, 145, false);
        } else {
            for (int i = 0; i < 5; i++) announceOn(15, PAN, 0x4000 + i, 2, 2, 100, false, false);
            announce(PAN, ALTERNATE, 2, 6, 245, false);
            equal("crowded table retained six original rows", call(0x5489c), 6);
            for (int i = 0; i < 5; i++) {
                int r = slot(i + 1);
                equal("shallow sender retained", read(r + 16, 2), 0x4000 + i);
                equal("no router capacity", read(r + 0x17, 1) & 6, 0);
            }
        }
        int first = slot(0);
        // Previously attempted parent is seen again while joining is closed.
        equal("select former parent on first pass", call(0x5245c, 0x847e5c, 1), first);
        equal("selection cleared eligibility", read(first + 0x17, 1) & 2, 0);
        int scan = message();
        write(scan, 1, 0);
        write(scan + 1, 1, 1);
        equal("queued completed scan", call(0x32c14, 1, 0x56, scan), 0);
        callUntil(NWK, 0x534e8);
        resumeUntil(0x527f0);
        equal("former parent eligible again", read(first + 0x17, 1) & 2, 2);
        int p = attempted(first, PARENT);
        equal("selected parent marked tried", read(first + 0x17, 1) & 2, 0);
        // Inject local MAC completion at the transmit boundary using the original frame.
        call(0x45f1c, p, macStatus);
        callUntil(NWK, 0x52fe4);
        resumeUntil(0x2b3cc);
        equal("wait for network response", reg("r0"), 0x52571);
        int period = reg("r2");
        equal("factory response interval in microseconds", period, 163840);
        resumeUntil(RETURN);
        return period;
    }

    private void rejoinWindow(boolean poll, int macStatus, boolean alternate) throws Exception {
        final int timer = 0x8479a8, clock = 0x800740;
        int period = startRejoinWindow(poll, macStatus, alternate);
        int second = slot(1);
        int start = read(clock, 4), handle = read(timer, 4);
        if (handle == 0) throw new IllegalStateException("rejoin timer absent");
        call(0x52fe4);
        equal("duplicate confirmation keeps deadline", read(timer, 4), handle);
        for (int n = 1; n <= 4; n++) {
            write(clock, 4, start + 16 * n * period - 1);
            call(0x2b53c);
            equal("ticks before deadline", read(0x8479a4, 1), n - 1);
            write(clock, 4, start + 16 * n * period);
            callUntil(0x2b53c, 0x52570);
            resumeUntil(RETURN);
            int macQueued = call(0x32a74, 2, BUFFER);
            if (poll && n < 4) {
                if (macQueued == 0) throw new IllegalStateException("missing parent poll");
                int req = read(BUFFER + 4, 4);
                equal("MAC poll request", read(req + 0xc0, 1), 0x5d);
                equal("poll sent to former parent", read(req + 2, 2), PARENT);
                call(0x32698, req);
            } else equal("no MAC poll", macQueued, 0);
            if (n < 4) equal("still waiting for response", call(0x32a74, 0, BUFFER), 0);
        }
        equal("wait timer released", read(timer, 4), 0);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing next-parent callback");
        equal("try another candidate", read(BUFFER, 4), 0x527f1);
        int next = read(BUFFER + 4, 4);
        callUntil(0x527f0, 0x5245c, next);
        if (alternate) {
            int alternateRequest = attempted(second, ALTERNATE);
            if (!poll) alternateResponds(alternateRequest, period, true);
        } else {
            resumeUntil(RETURN);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing exhausted join result");
            equal("join result callback", read(BUFFER, 4), 0x37821);
            equal("no suitable network", read(read(BUFFER + 4, 4) + 2, 1), 0xc3);
            equal("no selected candidate remains", read(0x847dcc, 4), 0);
        }
    }

    private void routerAnswersRejoin(boolean delivered) throws Exception {
        initialize();
        call(0x4f9d0);
        write(0x847e71, 1, 2);
        write(0x847e78, 1, 15);
        int p = message(), header = BUFFER + 0x100, cmd = BUFFER + 0x180;
        int child = 0x1234, ieee = 0x34567789;
        write(header + 2, 2, child);
        write(header + 5, 1, 0x12);
        write(header + 16, 4, ieee);
        write(header + 20, 4, HIGH);
        write(cmd, 1, 6);
        write(cmd + 4, 1, 0x8a);
        write(p + 0x27, 1, 100);
        int accepted = read(0x847d88, 4);
        callUntil(0x52de4, 0x52620, p, header, cmd);
        equal("joining sender IEEE", read(reg("r0"), 4), ieee);
        equal("joining capabilities", reg("r1"), 0x8a);
        resumeUntil(0x529a4);
        equal("one accepted rejoin", read(0x847d88, 4), accepted + 1);
        resumeUntil(0x50f3c);
        equal("response to child's short address", reg("r2"), child);
        int payload = read(reg("sp"), 4);
        equal("four-byte rejoin response", read(reg("sp") + 4, 4), 4);
        equal("response command ID", read(payload, 1), 7);
        equal("child keeps its short address", read(payload + 1, 2), child);
        equal("accepted", read(payload + 3, 1), 0);
        // Supply the local transmission result at the network confirmation handler.
        call(0x52f40, p, delivered ? 0 : 0xe9, child);
        if (!delivered) {
            equal("undelivered response released", read(p + 0xc3, 1) & 1, 0);
            equal("no child join indication", call(0x32a74, 0, BUFFER), 0);
            return;
        }
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing child join indication");
        equal("join indication handler", read(BUFFER, 4), 0x3775d);
        equal("indication buffer", read(BUFFER + 4, 4), p);
        equal("joining child IEEE low", read(p, 4), ieee);
        equal("joining child IEEE high", read(p + 4, 4), HIGH);
        equal("joining child short address", read(p + 8, 2), child);
        equal("rejoin method", read(p + 11, 1), 2);
        callUntil(read(BUFFER, 4) & ~1, 0x4e158, p);
        equal("notification uses original buffer", reg("r0"), p);
        equal("notification IEEE low", read(p + 8, 4), ieee);
        equal("notification IEEE high", read(p + 12, 4), HIGH);
        equal("notification child address", read(p + 16, 2), child);
        equal("notification join method", read(p + 19, 1), 2);
    }

    private void parentDeclines(boolean alternateAccepts) throws Exception {
        int period = startRejoinWindow(false, 0, true);
        int first = slot(0), second = slot(1);
        int originalAddress = read(0x847e66, 2);
        // A decoded refusal from the selected parent arrives before the first timer tick.
        int response = prepareRejoinResponse(PARENT, 1, 0xffff);
        if (read(0x8479a8, 4) == 0) throw new IllegalStateException("former parent wait missing");
        call(0x53034, response, BUFFER + 0x100, BUFFER + 0x180);
        equal("refusal cancels the old wait", read(0x8479a8, 4), 0);
        equal("refused parent is ineligible", read(first + 0x17, 1) & 2, 0);
        equal("old local address preserved", read(0x847e66, 2), originalAddress);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("no candidate callback after refusal");
        equal("retry without timer tick", read(BUFFER, 4), 0x527f1);
        equal("same response buffer", read(BUFFER + 4, 4), response);
        callUntil(0x527f0, 0x5245c, response);
        int next = attempted(second, ALTERNATE);
        if (alternateAccepts) {
            alternateResponds(next, period, true);
            return;
        }
        call(0x45f1c, next, 0);
        call(NWK);
        if (read(0x8479a8, 4) == 0) throw new IllegalStateException("alternate parent wait missing");
        response = prepareRejoinResponse(ALTERNATE, 2, 0xffff);
        call(0x53034, response, BUFFER + 0x100, BUFFER + 0x180);
        equal("second refusal cancels wait", read(0x8479a8, 4), 0);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("no candidate callback after second refusal");
        equal("select next after second refusal", read(BUFFER, 4), 0x527f1);
        call(0x527f0, read(BUFFER + 4, 4));
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing final join status");
        equal("join result handler", read(BUFFER, 4), 0x37821);
        equal("no eligible parent left", read(read(BUFFER + 4, 4) + 2, 1), 0xc3);
        equal("two refusals preserve the local address", read(0x847e66, 2), originalAddress);
    }

    private void activeRejoinWithNeighbors(int occupancy, boolean protectLastRoute) throws Exception {
        initialize();
        build(PAN, 1, true); // Build the remote beacon before populating the receiver tables.
        byte[] beacon = cpu.readMemory(toAddr(BEACON), 15);
        call(0x453bc, 1);
        call(0x4f9d0);
        int children = read(0x84348e, 1);
        equal("advertised child capacity limit", children, 16);
        fillNeighborTableWithChildren(children);
        for (int peer = children + 1; peer <= occupancy; peer++) {
            equal("mapped ordinary neighbor", mapFixturePeer(peer), 0);
            int row = BUFFER + 0x40;
            write(row + 0x1a, 2, read(BUFFER + 8, 2));
            write(row + 0x22, 1, 0x22);
            write(row + 0x26, 1, 200);
            if (call(0x545a4, row, 0) == 0) throw new IllegalStateException("missing ordinary neighbor");
            int route = 0x84c3b8 + (peer - children - 1) * 8;
            write(route, 2, peer);
            write(route + 2, 2, peer);
            write(route + 4, 1, 0);
            write(route + 5, 1, peer < occupancy || protectLastRoute ? 2 : 0);
        }
        equal("neighbor occupancy", call(0x53cc8), occupancy);
        equal("former parent absent on entry", call(0x53fdc), 0xfffe);
        write(0x847ddf, 1, 0);
        write(0x847e5c, 4, PAN);
        write(0x847e60, 4, HIGH);
        write(0x84da1e, 1, 2); // Established network context, immediate join-result branch.
        equal("active rejoin requested", call(0x372d4, 2, 1 << 15), 0);
        call(NWK);
        if (call(0x32a74, 2, BUFFER) == 0) throw new IllegalStateException("missing MAC scan request");
        int scan = read(BUFFER + 4, 4);
        equal("active scan confirmed by request", read(scan + 4, 1), 1);
        equal("requested channel", read(scan, 4), 1 << 15);
        deliverBeacon(beacon, 15, ALTERNATE, 2, 145, false);
        write(scan, 1, 0);
        write(scan + 1, 1, 1);
        equal("completed scan posted", call(0x32c14, 1, 0x56, scan), 0);
        int selected = slot(0);
        callUntil(NWK, 0x527f0);
        int outgoing = attempted(selected, ALTERNATE);
        boolean admitsParent = occupancy < read(0x84347c, 1) || !protectLastRoute;
        int result = alternateResponds(outgoing, 163840, admitsParent);
        call(0x37820, result);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing active rejoin completion");
        equal("completion handler", read(BUFFER, 4), 0x36d79);
        equal("completion pointer", read(BUFFER + 4, 4), result);
        equal("successful active rejoin delivered to ZDO", read(result, 1), 0);
        call(0x36e3c, 0x59324);
        callUntil(0x36d78, 0x36e38, result);
        equal("active rejoin forwarded to BDB", reg("r3"), 0x47b65);
        equal("joined before BDB callback", read(0x847ddd, 1) & 4, 4);
        equal("parent at BDB handoff", call(0x53fdc), admitsParent ? ALTERNATE : 0xfffe);
        equal("children retained", read(0x849662, 1), children);
    }

    private void queueResult(int q, int primitive, int original) throws Exception {
        if (call(0x32a74, q, BUFFER) == 0) throw new IllegalStateException("empty result queue " + q);
        equal("same request buffer", read(BUFFER + 4, 4), original);
        equal("queued primitive", read(original + 0xc0, 1), primitive);
    }

    private void formation(int mask, int[] energy, int expectedMask, int[] channels, int chosen) throws Exception {
        initialize();
        write(0x847ddf, 1, 0);
        write(0x847ddd, 1, 0);
        int p = message();
        write(p, 4, mask);
        write(p + 8, 1, 3);
        equal("network formation requested", call(0x32c14, 3, 0x75, p), 0);
        call(NWK);
        queueResult(2, 0x55, p);
        equal("requested channel mask", read(p, 4), mask);
        equal("energy scan first", read(p + 4, 1), 0);
        write(p, 1, 0);
        write(p + 1, 1, 0);
        for (int ch = 11; ch <= 26; ch++)
            write(p + 8 + ch - 11, 1, energy[ch - 11]);
        equal("completed energy scan", call(0x32c14, 1, 0x56, p), 0);
        callUntil(NWK, 0x520ec);
        if (expectedMask == 0) {
            resumeUntil(0x37958);
            equal("formation confirmation buffer", reg("r0"), p);
            equal("formation confirmation primitive", read(p + 0xc0, 1), 0x76);
            equal("no formation channel left", read(p, 1), 0xc4);
            equal("back to idle", read(0x847ddf, 1) >> 4, 0);
            return;
        }
        resumeUntil(RETURN);
        queueResult(2, 0x55, p);
        equal("surviving channels", read(p, 4), expectedMask);
        equal("active scan second", read(p + 4, 1), 1);
        for (int i = 0; i < channels.length; i++) {
            announceOn(channels[i], PAN + i, 0x3001 + i, 2, 4, 100, true);
        }
        equal("all heard beacons retained", call(0x5489c), channels.length);
        // The emulated beacon builder shared RAM with the receiver. Restore the receiver identity.
        write(0x847e5c, 4, 0);
        write(0x847e60, 4, 0);
        write(0x847e0c, 4, 0x11223344);
        write(0x847e10, 4, HIGH);
        write(p, 1, 0);
        write(p + 1, 1, 1);
        equal("completed active scan", call(0x32c14, 1, 0x56, p), 0);
        callUntil(NWK, 0x521f8);
        resumeUntil(0x52180);
        equal("selected formation channel", reg("r2"), chosen);
        resumeUntil(RETURN);
        queueResult(2, 0x5a, p);
        equal("MAC start channel", read(p + 6, 1), chosen);
        boolean occupied = false;
        for (int ch : channels) if (ch == chosen) occupied = true;
        equal("selected PAN avoids a collision on the chosen channel", read(p + 4, 2), occupied ? PAN_ID + 1 : PAN_ID);
        equal("coordinator start flag", read(p + 10, 1), 1);
        equal("extended PAN from local IEEE low", read(0x847e5c, 4), 0x11223344);
        equal("extended PAN from local IEEE high", read(0x847e60, 4), HIGH);
    }

    private void formationChannels() throws Exception {
        int a = 1 << 11, b = 1 << 15, c = 1 << 26;
        int[] energy = new int[16];
        energy[0] = 60; energy[4] = 61; energy[15] = 200;
        formation(a | b | c, energy, a | c, new int[]{11}, 26);
        formation(a | b, energy, a, new int[]{}, 11);
        energy[0] = 61;
        formation(a | b, energy, 0, new int[]{}, 0);
        energy[0] = 20; energy[4] = 40;
        formation(a | b, energy, a | b, new int[]{11, 15}, 11);
        formation(a | b, energy, a | b, new int[]{11, 11, 15}, 15);
        energy[0] = 40;
        formation(a | b, energy, a | b, new int[]{11, 15}, 15);
        formation(a | b, energy, a | b, new int[]{}, 11);
    }

    private void touchlinkChannel(int mask, int[] heard, int expected, boolean preservePan) throws Exception {
        initialize();
        for (int i = 0; i < heard.length; i++)
            announceOn(heard[i], PAN + i, 0x3001 + i, 2, 4, 80 + i, true);
        equal("Touchlink scan results", call(0x5489c), heard.length);
        int state = read(0x3b618, 4);
        write(state + 4, 4, BUFFER);
        write(state + 0x10, 4, 0x12345678);
        write(state + 0x18, 4, mask);
        write(state + 0x1c, 1, 18);
        write(read(0x3b620, 4) + 0x29, 1, 0);
        write(BUFFER + 0x1e, 2, preservePan ? 0x3210 : 0);
        callUntil(0x3b464, expected == 255 ? RETURN : 0x1618);
        equal("least occupied enabled channel", read(state + 0x44, 1), expected);
        equal("channel copied into pending start parameters", read(BUFFER + 0x1d, 1), expected);
        equal("radio restored to peer channel", read(0x847e46, 1), 18);
        if (preservePan) equal("supplied PAN retained", read(BUFFER + 0x1e, 2), 0x3210);
        if (expected != 255) equal("network start continuation", reg("r0"), 0x3aca5);
        equal("discovery rows released", call(0x5489c), 0);
    }

    private void discoveryConfirmation() throws Exception {
        initialize();
        write(0x847ddf, 1, 0);
        write(BUFFER, 4, 1 << 15);
        write(BUFFER + 4, 1, 3);
        callUntil(0x37a6c, 0x331a4, BUFFER, 0x3092d);
        equal("factory commissioning callback", reg("r0"), 0x3092d);
        resumeUntil(RETURN);
        equal("callback registered", read(0x84d6ac, 4), 0x3092d);
        call(NWK);
        if (call(0x32a74, 2, BUFFER) == 0) throw new IllegalStateException("missing active scan");
        int p = read(BUFFER + 4, 4);
        announce(PAN, PARENT, 2, 3, 90, true);
        announce(OTHER, ALTERNATE, 2, 2, 80, true);
        write(p, 1, 0);
        write(p + 1, 1, 1);
        equal("queue completed discovery", call(0x32c14, 1, 0x56, p), 0);
        callUntil(NWK, 0x51cb8);
        equal("dispatch registered scan callback", reg("r2"), 0x3092d);
        resumeUntil(0x3092c);
        equal("discovery hook returns immediately", read(0x3092c, 2), 0x0770);
        equal("discovery completion resumes in the stack", reg("lr") & ~1, 0x51c1a);
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        equal("first instruction after the callback", reg("pc"), 0x51c1a);
        resumeUntil(0x5489c);
        resumeUntil(0x51c1e);
        equal("stack reads the discovery table count", reg("r0"), 2);
        resumeUntil(0x32c14);
        equal("discovery confirmation queue", reg("r0"), 4);
        equal("discovery confirmation primitive", reg("r1"), 0x74);
        equal("original result buffer", reg("r2"), p);
        equal("two descriptors", read(p + 0x81, 1), 2);
        for (int i = 0; i < 2; i++) {
            int d = p + 16 * i;
            equal("descriptor extended PAN", read(d, 4), i == 0 ? PAN : OTHER);
            equal("descriptor extended PAN high", read(d + 4, 4), HIGH);
            equal("descriptor channel", read(d + 8, 1), 15);
            equal("descriptor stack profile", read(d + 9, 1), 2);
            equal("descriptor network version", read(d + 10, 1), 2);
            equal("descriptor join permit", read(d + 13, 1), 1);
            equal("descriptor router capacity", read(d + 14, 1), 1);
            equal("descriptor end-device capacity", read(d + 15, 1), 1);
        }
    }

    @Override public void run() throws Exception {
        try {
            managementReplies();
            permitWindow();
            activeRejoinWithNeighbors(25, true);
            activeRejoinWithNeighbors(26, true);
            activeRejoinWithNeighbors(26, false);
            formationChannels();
            int allowed = (1 << 11) | (1 << 20);
            touchlinkChannel(allowed, new int[]{}, 11, true);
            touchlinkChannel(allowed, new int[]{11, 20}, 11, false);
            touchlinkChannel(allowed, new int[]{11, 11, 20}, 20, false);
            touchlinkChannel(1 << 26, new int[]{26, 26, 11}, 26, true);
            touchlinkChannel(0, new int[]{11}, 255, true);
            discoveryConfirmation();
            parentDeclines(true);
            parentDeclines(false);
            routerAnswersRejoin(true);
            routerAnswersRejoin(false);
            capacity();
            keys();
            rejoinWindow(false, 0, true);
            rejoinWindow(false, 0xe9, false);
            rejoinWindow(true, 0xe9, true);
            println("PASS factory discovery table");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
