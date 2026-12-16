// Replay decoded delivery reports in the factory router, using synthetic network tables.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZRouteStatus extends C01ZEndpointFixture {
    private static final int LOCAL = 0x1234, REMOTE = 0x2345, HOP = 0x3456, OTHER = 0x4567;
    private static final int ROUTE = 0x84c3b8, NODE = 0x849664, MAP = 0x84b9b8;
    private static final int HEADER = BUFFER + 0x100, COMMAND = BUFFER + 0x200;

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        write(0x847ddd, 1, 4); // Already joined.
        write(0x847e66, 2, LOCAL);
        write(0x84348a, 1, 2); // Two routing slots.
        write(ROUTE + 8, 2, OTHER);
        write(ROUTE + 10, 2, HOP); // Unrelated active destination with the same next hop.
    }

    private void neighbor(int slot, int address, int flags) {
        int entry = NODE + 40 * slot;
        write(0x84b9b0, 4, MAP);
        write(MAP + 20 * slot + 0x10, 2, address);
        write(MAP + 20 * slot + 0x13, 1, 1);
        write(0x84965c, 4, NODE);
        write(0x849661, 1, slot + 1);
        if (slot > 0) {
            write(entry - 40 + 4, 4, entry);
            write(MAP + 20 * (slot - 1) + 4, 4, MAP + 20 * slot);
        }
        write(entry + 0x1a, 2, slot);
        write(entry + 0x22, 1, flags);
    }

    private int report(int recipient, int affected, int reason, int radius) throws Exception {
        int p = call(0x14c8);
        write(p + 0x14, 2, HOP);
        write(HEADER, 2, recipient);
        write(HEADER + 2, 2, 0x5678);
        write(HEADER + 4, 2, 0x0009);
        write(HEADER + 6, 1, radius);
        write(HEADER + 7, 1, 0x34);
        write(HEADER + 0x19, 1, 8);
        write(COMMAND, 1, 3);
        write(COMMAND + 4, 2, affected);
        write(COMMAND + 6, 1, reason);
        return p;
    }

    private void local(int affected, int neighborFlags, int reason, boolean inactive) throws Exception {
        initialize();
        write(ROUTE, 2, affected);
        write(ROUTE + 2, 2, HOP);
        if (neighborFlags != 0) {
            neighbor(0, affected, neighborFlags);
            equal("known affected neighbor", call(0x540d8, affected), NODE);
        }
        int p = report(LOCAL, affected, reason, 4);
        call(0x4f4ac, p, HEADER, COMMAND); // Called by the NWK receiver after decoding status command 3.
        equal("affected route state", read(ROUTE + 4, 1), inactive ? 3 : 0);
        equal("other route via same next hop", read(ROUTE + 12, 1), 0);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing local status event");
        equal("device-object callback", read(BUFFER, 4), 0x3798d);
        equal("same indication", read(BUFFER + 4, 4), p);
        equal("status address", read(p, 2), affected);
        equal("delivered reason", read(p + 2, 1), reason);
        call(0x3798c, p);
        equal("report released", read(p + 0xc3, 1) & 1, 0);
        equal("still joined", read(0x847ddd, 1) & 5, 4);
        equal("no more deferred tasks", call(0x32bcc), 0);
        for (int q = 1; q <= 4; q++)
            equal("no protocol request from status", call(0x32a74, q, BUFFER), 0);
        if (affected == REMOTE && neighborFlags == 0) nextSend(REMOTE, HOP);
    }

    private void queueData(int destination) throws Exception {
        int p = call(0x14c8);
        write(p + 8, 2, destination);
        write(p + 10, 1, 5);
        write(p + 13, 1, 1); // Normal NWK data request with route discovery enabled.
        write(p + 15, 1, 1);
        write(p + 16, 4, p + 0x80);
        write(p + 20, 1, 2);
        write(p + 0x80, 2, 0x0100);
        equal("queued next data request", call(0x32c14, 3, 0x70, p), 0);
    }

    private void nextSend(int destination, int expectedHop) throws Exception {
        queueData(destination);
        callUntil(0x4f5e8, 0x50f3c);
        equal("destination after received status", read(reg("r1"), 2), destination);
        equal("next hop after received status", reg("r2"), expectedHop);
        equal("payload after received status", read(read(reg("sp"), 4), 2), 0x0100);
    }

    private void transit(int reason, int radius, boolean hasRoute, boolean hasThirdRouter,
                         int expectedHop) throws Exception {
        initialize();
        write(ROUTE, 2, hasRoute ? REMOTE : 0);
        write(ROUTE + 2, 2, 0x6789);
        write(0x847df8, 2, 0x8888);
        write(0x847dfa, 2, 0x7777);
        neighbor(0, HOP, 0xa3);
        neighbor(1, 0x7777, 0xa3);
        if (hasThirdRouter) neighbor(2, OTHER, 0xa3);
        int p = report(REMOTE, 0x5678, reason, radius);
        if (expectedHop == 0) {
            call(0x4f4ac, p, HEADER, COMMAND);
            equal("unforwarded report released", read(p + 0xc3, 1) & 1, 0);
            equal("no local callback for transit report", call(0x32bcc), 0);
        } else {
            callUntil(0x4f4ac, 0x50f3c, p, HEADER, COMMAND);
            equal("unchanged final destination", read(reg("r1"), 2), REMOTE);
            equal("selected relay", reg("r2"), expectedHop);
            int data = read(reg("sp"), 4);
            equal("serialized status length", read(reg("sp") + 4, 4), 4);
            equal("command and reason", read(data, 2), 3 | reason << 8);
            equal("affected address in relay", read(data + 2, 2), 0x5678);
        }
        equal("saved incoming relay", read(0x847df8, 2), reason == 12 && radius > 0 ? HOP : 0x8888);
        equal("second excluded relay preserved", read(0x847dfa, 2), 0x7777);
    }

    private void explicitDiscovery(int target, boolean enabled, int expectedStatus, int reason) throws Exception {
        initialize();
        int options = read(0x847e72, 1);
        write(0x847e72, 1, enabled ? options | 2 : options & ~2);
        write(COMMAND, 2, target);
        write(COMMAND + 2, 1, 2); // Short-address unicast.
        write(COMMAND + 3, 1, 7);
        write(COMMAND + 4, 1, 0);
        equal("discovery request accepted into queue", call(0x48cbc, COMMAND), 0);
        cpu.writeMemory(toAddr(COMMAND), new byte[5]);
        callUntil(0x4f5e8, 0x56754);
        int request = reg("r0");
        equal("copied discovery target", read(request, 2), target);
        equal("copied mode, radius and option", read(request + 2, 3), 0x0702);
        if (enabled && target == REMOTE) {
            resumeUntil(0x55c94);
            equal("route discovery broadcast", read(reg("r1"), 2), 0xfffc);
            equal("requested radius", read(reg("r1") + 6, 1), 7);
            equal("requested remote destination", read(reg("r2") + 14, 2), target);
        }
        resumeUntil(RETURN);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing discovery confirmation");
        equal("discovery confirmation callback", read(BUFFER, 4), 0x48ce5);
        equal("same copied buffer", read(BUFFER + 4, 4), request);
        equal("discovery submission status", read(request, 1), expectedStatus);
        equal("discovery reason", read(request + 1, 1), reason);
        call(0x48ce4, request);
        equal("confirmation discarded", read(request + 0xc3, 1) & 1, 0);
    }

    private void diagnosticCounters() throws Exception {
        initialize();
        neighbor(0, REMOTE, 0xa3);
        write(NODE + 0x27, 1, 3);
        write(0x847974, 4, 0x849a74);
        write(0x847e6a, 2, 55);
        write(0x847e6c, 2, 3);
        for (int result : new int[]{0xe9, 0}) {
            write(0x847980, 1, 1);
            nextSend(REMOTE, REMOTE);
            resumeUntil(RETURN);
            int slot = call(0x46fc4);
            write(slot + 2, 1, result);
            call(0x32e48, slot);
            call(0x4f5e8);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing confirmation");
            int confirm = read(BUFFER + 4, 4);
            equal("application confirmation status", read(confirm + 4, 1), result);
            equal("per-neighbor failure streak after MAC result", read(NODE + 0x25, 1), result == 0 ? 0 : 1);
            equal("management transmission counter", read(0x847e6a, 2), 55);
            equal("management failure counter", read(0x847e6c, 2), 3);
            call(0x32698, confirm);
        }
    }

    private void directLoss(int target, boolean alternateRoute, int misses) throws Exception {
        initialize();
        neighbor(0, target, target == 0 ? 0x81 : 0xa3); // Parent coordinator or sibling router.
        write(NODE + 0x26, 1, 128);
        write(ROUTE, 2, alternateRoute ? target : 0x6060);
        write(ROUTE + 2, 2, HOP);
        write(0x847974, 4, 0x849a74); // Stock MAC transmit ring storage.
        equal("factory direct-neighbor cost threshold", read(0x84348c, 1), 5);
        for (int cost = 0; cost <= 7; cost++) {
            write(NODE + 0x27, 1, cost);
            equal("direct lookup by advertised cost", call(0x541cc, target), cost > 0 && cost < 5 ? NODE : 0);
        }
        write(NODE + 0x27, 1, 3);
        for (int miss = 1; miss <= misses; miss++) {
            equal("direct neighbor eligible before send", call(0x541cc, target), NODE);
            write(0x847980, 1, 1);
            nextSend(target, target);
            resumeUntil(RETURN);
            int slot = call(0x46fc4);
            int frame = read(slot + 8, 4);
            equal("MAC data destination on the transmit ring", read(frame + 5, 2), target);
            write(slot + 2, 1, 0xe9); // Radio completed the selected unicast without an ACK.
            call(0x32e48, slot);
            call(0x4f5e8);
            equal("neighbor transmit failure counter", read(NODE + 0x25, 1), miss);
            int lqi = 128 >> Math.max(0, miss - 3);
            equal("reduced measured LQI", read(NODE + 0x26, 1), lqi);
            equal("neighbors counted for Link Status", call(0x53cd4), lqi == 0 ? 0 : 1);
            equal("neighbors included in Link Status", call(0x4ec64, BUFFER + 0x300, 1), lqi == 0 ? 0 : 1);
            equal("neighbor still reports its previous outgoing cost", read(NODE + 0x27, 1), 3);
            equal("state of stored route", read(ROUTE + 4, 1), alternateRoute && miss >= 4 ? 3 : 0);
            equal("route still names its original relay", read(ROUTE + 2, 2), HOP);
            equal("no discovery for direct neighbor", call(0x55b84, target), 0);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing send confirmation");
            equal("network data confirmation callback", read(BUFFER, 4), 0x4a415);
            int confirm = read(BUFFER + 4, 4);
            equal("local sender sees no ACK", read(confirm + 4, 1), 0xe9);
            call(0x32698, confirm); // Both NWK and MAC completed; recycle the application confirmation.
        }
        equal("still eligible after failed transmissions", call(0x541cc, target), NODE);
        expireNeighbor(target);
        if (alternateRoute && misses < 4) {
            nextSend(target, HOP);
            return;
        }
        queueData(target);
        callUntil(0x4f5e8, 0x55c94);
        equal("discovery broadcast after outgoing cost expired", read(reg("r1"), 2), 0xfffc);
        equal("discovery target", read(reg("r2") + 14, 2), target);
    }

    private void routeRecords() throws Exception {
        for (int origin : new int[]{LOCAL, HOP}) {
            initialize();
            write(0x847e78, 1, 15);
            callUntil(0x56dc0, 0x5103c, origin, REMOTE);
            int header = reg("r1"), data = reg("r2");
            equal("record recipient", read(header, 2), REMOTE);
            equal("record origin", read(header + 2, 2), origin);
            equal("initial record radius", read(header + 6, 1), 30);
            equal("record command", read(data, 1), 5);
            int relays = origin == LOCAL ? 0 : 1;
            equal("initial relay count", read(data + 1, 1), relays);
            equal("encoded record size", reg("r3"), 2 + 2 * relays);
            if (relays != 0) equal("initial relay", read(data + 2, 2), LOCAL);
        }
        for (int stop = 0; stop < 4; stop++) {
            initialize();
            int p = call(0x14c8), list = COMMAND + 32;
            write(0x847e54, 1, stop == 2 ? 1 : 2);
            write(HEADER, 2, stop == 1 ? LOCAL : REMOTE);
            write(HEADER + 2, 2, OTHER);
            write(HEADER + 6, 1, stop == 3 ? 0 : 2);
            write(COMMAND, 1, 5);
            write(COMMAND + 4, 4, list);
            write(COMMAND + 8, 1, 1);
            write(list, 2, HOP);
            if (stop == 0) {
                callUntil(0x56ec8, 0x5103c, p, HEADER, COMMAND);
                int data = reg("r2");
                equal("two-relay record", reg("r3"), 6);
                equal("encoded relay count", read(data + 1, 1), 2);
                equal("upstream relay preserved", read(data + 2, 2), HOP);
                equal("local relay appended", read(data + 4, 2), LOCAL);
            } else {
                call(0x56ec8, p, HEADER, COMMAND);
                equal("record consumed", read(p + 0xc3, 1) & 1, 0);
                equal("relay list unchanged", read(COMMAND + 8, 1), 1);
            }
        }
    }

    private void expiredRouteWithoutWaitingPacket() throws Exception {
        initialize();
        write(ROUTE, 2, REMOTE);
        write(ROUTE + 4, 1, 4);
        write(0x847e78, 1, 15);
        int discovery = call(0x55bf0, LOCAL, REMOTE, LOCAL, 0, 0, 23);
        equal("fresh discovery lifetime", read(discovery + 14, 2), 10);
        for (int n = 0; n < 9; n++) call(0x57050);
        callUntil(0x57050, 0x5103c);
        int header = reg("r1"), data = reg("r2");
        equal("status recipient", read(header, 2), REMOTE);
        equal("status originates locally", read(header + 2, 2), LOCAL);
        equal("status radius", read(header + 6, 1), 30);
        equal("serialized length", reg("r3"), 4);
        equal("network status command", read(data, 1), 3);
        equal("status reason", read(data + 1, 1), 10);
        equal("reported address", read(data + 2, 2), REMOTE);
    }

    private void buildLinkStatusFrame() throws Exception {
        initialize();
        write(0x847e1a, 2, LOCAL);
        write(0x847e0c, 4, 0x10203040);
        write(0x847e10, 4, 0x50607080);
        write(0x847e78, 1, 4);
        write(0x847e70, 1, 0xfe);
        for (int flags = 0; flags < 4; flags++) {
            int packet = call(0x14c8);
            int addressFlags = ((flags & 1) << 4) | ((flags & 2) << 2);
            write(packet, 1, 8); // Link status with one neighbor.
            write(packet + 1, 1, 0x61);
            write(packet + 2, 1, flags & 1);
            write(packet + 3, 1, flags >>> 1);
            write(packet + 4, 4, 0x21314151);
            write(packet + 8, 4, 0x61718191);
            write(packet + 12, 2, REMOTE);
            write(packet + 14, 1, 0x37);
            write(packet + 15, 1, 3);
            write(packet + 16, 2, HOP);
            write(packet + 18, 1, 0x32);
            callUntil(0x4f38c, 0x5103c, packet);
            int header = reg("r1"), body = reg("r2");
            equal("same packet submitted", reg("r0"), packet);
            equal("command size includes ID and options", reg("r3"), 5);
            equal("link status ID and options", read(body, 2), 0x6108);
            equal("neighbor address and costs", read(body + 2, 3), HOP | 0x320000);
            equal("send handle", read(packet + 0xc1, 1), 0x37);
            equal("destination and origin", read(header, 4), REMOTE | (LOCAL << 16));
            equal("command header flags", read(header + 4, 2), 9 | (addressFlags << 8));
            equal("radius from configured maximum depth", read(header + 6, 1), 8);
            equal("next sequence including rollover", read(header + 7, 1), (0xfe + flags) & 255);
            if ((flags & 1) != 0) equal("origin IEEE high", read(header + 20, 4), 0x50607080);
            if ((flags & 2) != 0) equal("destination IEEE low", read(header + 8, 4), 0x21314151);
            equal("header length", read(header + 25, 1), 8 + 8 * Integer.bitCount(flags));
            call(0x32698, packet);
        }
    }

    private void headerRoundTrip() throws Exception {
        initialize();
        int wire = BUFFER + 0x300, decoded = BUFFER + 0x380;
        for (int flags = 0; flags < 32; flags++) {
            write(HEADER, 2, REMOTE);
            write(HEADER + 2, 2, LOCAL);
            write(HEADER + 4, 2, 8 | (flags << 8));
            write(HEADER + 6, 2, 0x7c05);
            for (int i = 0; i < 16; i++) write(HEADER + 8 + i, 1, 0x50 + i);
            write(HEADER + 24, 1, 0x49);
            write(HEADER + 26, 2, 0x0102);
            write(HEADER + 28, 4, COMMAND);
            write(COMMAND, 2, HOP);
            write(COMMAND + 2, 2, OTHER);
            cpu.writeMemory(toAddr(wire), new byte[64]);
            int end = call(0x4eb0c, wire, HEADER);
            equal("wire control", read(wire, 2), 8 | (flags << 8));
            equal("wire destination", read(wire + 2, 2), REMOTE);
            equal("wire source", read(wire + 4, 2), LOCAL);
            equal("radius and sequence", read(wire + 6, 2), 0x7c05);
            int cursor = wire + 8;
            for (int i = 0; i < 16; i++) {
                int flag = i < 8 ? 8 : 16;
                if ((flags & flag) != 0) equal("optional IEEE byte", read(cursor++, 1), 0x50 + i);
            }
            if ((flags & 1) != 0) equal("multicast field", read(cursor++, 1), 0x49);
            if ((flags & 4) != 0) {
                equal("relay count and cursor", read(cursor, 2), 0x0102);
                equal("first relay", read(cursor + 2, 2), HOP);
                equal("second relay", read(cursor + 4, 2), OTHER);
                cursor += 6;
            }
            equal("encoder end pointer", end, cursor);
            int total = end - wire + ((flags & 2) != 0 ? 14 : 0);
            equal("computed full header length", call(0x4ead0, HEADER), total);
            equal("parsed full header length", call(0x4ea20, decoded, wire), total);
            equal("decoded destination and source", read(decoded, 4), read(HEADER, 4));
            if ((flags & 4) != 0)
                equal("decoder relay list references encoded bytes", read(decoded + 28, 4), end - 4);
        }
    }

    private void sourceRoute() throws Exception {
        initialize();
        write(HEADER, 2, REMOTE);
        write(HEADER + 2, 2, OTHER);
        write(HEADER + 5, 1, 4);
        write(HEADER + 0x1a, 1, 2);
        write(HEADER + 0x1b, 1, 1);
        write(HEADER + 0x1c, 4, COMMAND);
        write(COMMAND, 2, HOP);
        write(COMMAND + 2, 2, LOCAL);
        write(ROUTE, 2, OTHER);
        write(ROUTE + 5, 1, 4);
        equal("listed local relay accepts frame", call(0x577d0, HEADER), 0);
        equal("next relay", call(0x5772c, HEADER), HOP);
        equal("cursor moved to next relay", read(HEADER + 0x1b, 1), 0);
        equal("source record request consumed", read(ROUTE + 5, 1), 0);
        equal("a different listed relay rejects frame", call(0x577d0, HEADER), 0xc1);
        equal("last relay sends to destination", call(0x5772c, HEADER), REMOTE);
        write(HEADER, 2, LOCAL);
        equal("final destination accepts frame", call(0x577d0, HEADER), 0);
        write(HEADER + 2, 2, LOCAL);
        equal("own source takes precedence", call(0x577d0, HEADER), 0xc1);
        equal("own source has no forwarding hop", call(0x5772c, HEADER), 0xfffe);
        write(HEADER, 2, REMOTE);
        write(HEADER + 2, 2, OTHER);
        write(HEADER + 0x1b, 1, 1);
        neighbor(0, REMOTE, 0x95);
        equal("direct child takes priority over relay list", call(0x5772c, HEADER), REMOTE);
        equal("direct child preserves relay cursor", read(HEADER + 0x1b, 1), 1);
        write(HEADER + 5, 1, 0);
        equal("source-route flag clear", call(0x5772c, HEADER), 0xfffe);
        write(HEADER + 0x1a, 1, 0);
        equal("no relay list to validate", call(0x577d0, HEADER), 0);
    }

    private static final int ADDRESS_TIMER = 0x847994, PENDING_ADDRESS_REPORT = 0x847990;
    private static final int NWK = 0x847e00, CLOCK = 0x800740;
    private static final int ID_LOW = 0x11223344, ID_HIGH = 0x02102030;

    private void initializeAddresses(int flags) throws Exception {
        initialize();
        neighbor(0, REMOTE, flags);
        write(MAP + 8, 4, ID_LOW + 1);
        write(MAP + 12, 4, ID_HIGH);
        write(NWK + 12, 4, ID_LOW);
        write(NWK + 16, 4, ID_HIGH);
        write(NWK + 0x1a, 2, LOCAL);
    }

    private void selectNewAddress() throws Exception {
        // At entry to the factory random-u16 function. Supply ordinary candidate draws.
        int[] draws = {0, 0xfff8, LOCAL, REMOTE, OTHER};
        for (int candidate : draws) {
            cpu.writeRegister("r0", candidate);
            cpu.writeRegister("pc", reg("lr") & ~1);
            if (candidate != OTHER) resumeUntil(0x32a48);
        }
    }

    private void addressBoundaries() throws Exception {
        initializeAddresses(0xa3);
        int packet = call(0x14c8);
        write(NWK + 0x66, 2, 0);
        write(NWK + 0x1a, 2, 0);
        write(COMMAND, 4, ID_LOW + 1);
        write(COMMAND + 4, 4, ID_HIGH);
        equal("coordinator retains address zero", call(0x4f708, packet, 0, COMMAND), 0);
        equal("coordinator has no pending conflict report", read(ADDRESS_TIMER, 4), 0);
        callUntil(0x503fc, 0x32a48);
        for (int candidate : new int[]{0xffff, 0xfff8, 0xfff7}) {
            cpu.writeRegister("r0", candidate);
            cpu.writeRegister("pc", reg("lr") & ~1);
            resumeUntil(candidate == 0xfff7 ? RETURN : 0x32a48);
        }
        equal("highest assignable address", reg("r0"), 0xfff7);
        call(0x32698, packet);
    }

    private void localAddressConflict(boolean fromStatus) throws Exception {
        initializeAddresses(0xa3);
        int packet = call(0x14c8);
        write(COMMAND, 4, ID_LOW);
        write(COMMAND + 4, 4, ID_HIGH);
        equal("same local device", call(0x4f708, packet, LOCAL, COMMAND), 0);
        equal("same recorded neighbor", call(0x4f708, packet, REMOTE, MAP + 8), 0);
        equal("new address has no conflicting neighbor", call(0x4f708, packet, OTHER, COMMAND), 0);
        equal("ordinary observations leave reporting idle", read(ADDRESS_TIMER, 4), 0);
        if (fromStatus) {
            write(packet, 2, LOCAL);
            write(packet + 2, 1, 13);
            callUntil(0x3798c, 0x503fc, packet);
            equal("received status buffer released", read(packet + 0xc3, 1) & 1, 0);
        } else {
            write(packet + 12, 4, COMMAND);
            write(COMMAND + 1, 2, LOCAL);
            write(COMMAND + 3, 4, ID_LOW + 2);
            write(COMMAND + 7, 4, ID_HIGH);
            write(COMMAND + 11, 1, 0x8e);
            callUntil(0x387cc, 0x33520, packet);
            equal("local collision has no child row", reg("r2"), 0);
            resumeUntil(0x503fc);
            equal("pending local address report", read(PENDING_ADDRESS_REPORT, 4), packet);
        }
        resumeUntil(0x32a48);
        selectNewAddress();
        resumeUntil(0x386b4);
        equal("new network address", read(NWK + 0x1a, 2), OTHER);
        equal("new local short address", read(NWK + 0x66, 2), OTHER);
        equal("unchanged local IEEE low", read(NWK + 12, 4), ID_LOW);
        equal("unchanged local IEEE high", read(NWK + 16, 4), ID_HIGH);
        resumeUntil(0x3862c);
        equal("device announcement uses replacement address", reg("r0"), OTHER);
        resumeUntil(RETURN);
        if (!fromStatus) {
            int timer = read(ADDRESS_TIMER, 4);
            equal("delayed report callback", read(timer, 4), 0x331b1);
            int delay = read(timer + 8, 4);
            if (delay < 16000 || delay > 64 * 16000 || delay % 16000 != 0)
                throw new IllegalStateException("address report delay " + delay);
            int deadline = read(CLOCK, 4) + delay;
            write(CLOCK, 4, deadline - 1);
            call(0x2b53c);
            equal("report still pending one tick before deadline", read(ADDRESS_TIMER, 4), timer);
            write(CLOCK, 4, deadline);
            callUntil(0x2b53c, 0x331b0);
            resumeUntil(0x5103c);
            int header = reg("r1"), data = reg("r2");
            equal("delayed report destination", read(header, 2), 0xfffd);
            equal("delayed report source", read(header + 2, 2), OTHER);
            equal("address conflict status command", read(data, 2), 0x0d03);
            equal("still reports the original address", read(data + 2, 2), LOCAL);
            equal("encoded status length", reg("r3"), 4);
        }
    }

    private void childAddressConflict() throws Exception {
        initializeAddresses(0x94);
        int packet = call(0x14c8);
        write(COMMAND, 4, ID_LOW + 2);
        write(COMMAND + 4, 4, ID_HIGH);
        callUntil(0x4f708, 0x332a8, packet, REMOTE, COMMAND);
        equal("recorded child selected", reg("r1"), NODE);
        resumeUntil(0x32a48);
        selectNewAddress();
        resumeUntil(0x50f3c);
        int payload = read(reg("sp"), 4);
        equal("response goes to child's old address", reg("r2"), REMOTE);
        equal("rejoin response command", read(payload, 1), 7);
        equal("replacement child address", read(payload + 1, 2), OTHER);
        equal("response success", read(payload + 3, 1), 0);
        equal("response size", read(reg("sp") + 4, 4), 4);
        resumeUntil(RETURN);
        equal("reported collision handled", reg("r0"), 1);
        equal("new address in child map", read(MAP + 0x10, 2), OTHER);
        equal("router retains own short address", read(NWK + 0x66, 2), LOCAL);
    }

    private void replacePendingAddressReport() throws Exception {
        initializeAddresses(0xa3); // Peer routers keep their own addresses.
        neighbor(1, HOP, 0xa3);
        write(MAP + 28, 4, ID_LOW + 2);
        write(MAP + 32, 4, ID_HIGH);
        write(COMMAND, 4, ID_LOW + 3);
        write(COMMAND + 4, 4, ID_HIGH);
        int first = call(0x14c8);
        equal("first observed collision", call(0x4f708, first, REMOTE, COMMAND), 1);
        equal("first buffer pending", read(PENDING_ADDRESS_REPORT, 4), first);
        int second = call(0x14c8);
        equal("second observed collision", call(0x4f708, second, HOP, COMMAND), 1);
        equal("superseded report buffer released", read(first + 0xc3, 1) & 1, 0);
        equal("new report buffer pending", read(PENDING_ADDRESS_REPORT, 4), second);
        int timer = read(ADDRESS_TIMER, 4);
        equal("only one pending timer", read(0x848008, 4), 1);
        equal("remaining timer belongs to second report", read(timer + 12, 4), second);
        for (int address : new int[]{REMOTE, HOP}) {
            int packet = call(0x14c8);
            write(packet, 2, address);
            write(packet + 2, 1, 13);
            call(0x3798c, packet);
            equal("received report released", read(packet + 0xc3, 1) & 1, 0);
            boolean matches = address == HOP;
            equal("only matching report cancels timer", read(ADDRESS_TIMER, 4), matches ? 0 : timer);
            equal("only matching report clears local buffer", read(PENDING_ADDRESS_REPORT, 4), matches ? 0 : second);
        }
        equal("canceled report released", read(second + 0xc3, 1) & 1, 0);
        equal("local address unchanged", read(NWK + 0x66, 2), LOCAL);
    }

    private void greenPowerAnnouncement(boolean cancel) throws Exception {
        initializeAddresses(0xa3);
        call(0x4f9d0);
        call(0x36604, 0x59324);
        int table = 0x848da4, pending = 0x843544;
        write(table, 4, 0x56785678);
        write(table + 10, 2, HOP);
        write(table + 0x24, 4, ID_LOW + 3);
        write(table + 0x28, 4, ID_HIGH);
        write(table + 0x2c, 2, OTHER);
        write(table + 0x40, 1, 3); // One active row with one sink address.
        write(table + 0x145, 1, 1);
        int packet = call(0x14c8);
        write(packet + 12, 4, COMMAND);
        write(COMMAND + 1, 2, HOP);
        write(COMMAND + 3, 4, ID_LOW + 3);
        write(COMMAND + 7, 4, ID_HIGH);
        write(COMMAND + 11, 1, 0x8e);
        callUntil(0x387cc, 0x388b0, packet);
        equal("factory announcement hook", reg("r3"), 0x355d9);
        resumeUntil(0x355d8);
        resumeUntil(0x33428);
        equal("stored sink address refreshed", read(table + 0x2c, 2), HOP);
        equal("alias conflict broadcast destination", reg("r0"), 0xfffd);
        equal("affected alias", reg("r1"), HOP);
        resumeUntil(RETURN);
        equal("announcement consumed", read(packet + 0xc3, 1) & 1, 0);
        equal("stored pending alias", read(pending + 12, 2), HOP);
        int timer = read(pending + 4, 4);
        equal("alias announcement timer", read(timer, 4), 0x35091);
        if (cancel) {
            write(COMMAND + 3, 4, -1);
            write(COMMAND + 7, 4, -1);
            call(0x355d8, HOP, COMMAND + 3);
            equal("matching alias announcement canceled the timer", read(pending + 4, 4), 0);
        } else {
            int delay = read(timer + 8, 4);
            write(CLOCK, 4, read(CLOCK, 4) + delay);
            callUntil(0x2b53c, 0x35090);
            resumeUntil(0x3862c);
            equal("delayed announcement address", reg("r0"), HOP);
            equal("alias announcement IEEE low", read(reg("r1"), 4), -1);
            equal("alias announcement IEEE high", read(reg("r1") + 4, 4), -1);
            equal("alias announcement capabilities", reg("r2"), 0);
            resumeUntil(RETURN);
            equal("alias timer cleared", read(pending + 4, 4), 0);
            equal("pending alias cleared", read(pending + 12, 2), 0xfffe);
        }
        equal("Green Power announcement leaves local address alone", read(NWK + 0x66, 2), LOCAL);
    }

    private void addressStatusSequence() throws Exception {
        for (int mode = 0; mode <= 1; mode++) {
            initializeAddresses(0xa3);
            write(NWK + 0x70, 1, 75);
            callUntil(0x33428, 0x5103c, REMOTE, HOP, mode);
            int header = reg("r1"), data = reg("r2");
            equal("status recipient", read(header, 2), REMOTE);
            equal("status source", read(header + 2, 2), LOCAL);
            equal("status sequence", read(header + 7, 1), mode == 0 ? 75 : 0);
            equal("next available sequence", read(NWK + 0x70, 1), mode == 0 ? 76 : 75);
            equal("report type", read(data, 2), 0x0d03);
            equal("affected address", read(data + 2, 2), HOP);
        }
    }

    private void expireNeighbor(int target) throws Exception {
        // Same fresh-network settings as the factory startup replay.
        write(0x847e57, 1, 5);
        write(0x847e73, 1, 2);
        write(0x847e50, 1, 15);
        int start = read(0x800740, 4);
        call(0x4f0ac);
        call(0x36674);
        for (int second = 1; second <= 75; second++) {
            int now = start + second * 16000000;
            write(0x800740, 4, now);
            call(0x2b53c);
            if (second % 15 != 0) continue;
            int timer = read(0x84798c, 4);
            equal("link-status deadline", read(timer, 4), 0x4f0cd);
            int jitter = read(timer + 8, 4);
            if (jitter < 5000 * 16 || jitter > 132000 * 16) throw new IllegalStateException("link-status jitter");
            equal("direct hop still eligible before deadline", call(0x541cc, target), NODE);
            write(0x800740, 4, now + jitter);
            call(0x2b53c);
            equal("neighbor advertised cost after aging", read(NODE + 0x27, 1), second < 75 ? 3 : 0);
        }
        equal("expired direct hop", call(0x541cc, target), 0);
        equal("neighbor record still present", call(0x540d8, target), NODE);
    }

    @Override public void run() throws Exception {
        try {
            diagnosticCounters();
            explicitDiscovery(LOCAL, true, 0, 0);
            explicitDiscovery(0xfffc, true, 0xc2, 12);
            explicitDiscovery(REMOTE, false, 0xc2, 4);
            explicitDiscovery(REMOTE, true, 0, 0);
            addressBoundaries();
            localAddressConflict(false);
            localAddressConflict(true);
            replacePendingAddressReport();
            childAddressConflict();
            addressStatusSequence();
            greenPowerAnnouncement(false);
            greenPowerAnnouncement(true);
            headerRoundTrip();
            buildLinkStatusFrame();
            sourceRoute();
            routeRecords();
            expiredRouteWithoutWaitingPacket();
            directLoss(REMOTE, false, 12);
            directLoss(REMOTE, true, 12);
            directLoss(0, true, 12);
            directLoss(REMOTE, true, 3);
            directLoss(0, true, 3);
            for (int reason : new int[]{0, 1, 2, 9, 11, 12}) {
                local(REMOTE, 0, reason, false);
                local(REMOTE, 0xa3, reason, false); // Another router.
                local(REMOTE, 0x95, reason, reason == 1 || reason == 2); // End-device child.
                local(LOCAL, 0, reason, reason == 1 || reason == 2);
            }
            transit(2, 4, true, true, 0x6789);
            transit(2, 0, true, true, 0);
            transit(12, 4, true, true, 0x6789);
            transit(12, 4, false, true, OTHER);
            transit(12, 4, false, false, 0);
            transit(12, 0, false, true, 0);
            println("PASS factory route status");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
