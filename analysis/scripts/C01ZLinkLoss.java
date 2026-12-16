// Replay local MAC indications and confirmations on the stock router.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZLinkLoss extends C01ZEndpointFixture {
    private static final int ROUTE = 0x84c3b8, DEST = 0x1234, SOURCE = 0x4567, HOP = 0x2345;
    private static final int PACKET = BUFFER + 0x100, NWK_PUMP = 0x4f5e8, MAC_NO_ACK = 0xe9;
    private static final int RECOVERED_HOP = 0x789a;
    private enum Scenario { SYNC_LOSS, LOCAL_REQUEST, LINK_COST, KNOWN_NEIGHBOR, ORDINARY, MANY_TO_ONE, SOURCE_ROUTED, REPLY, NO_REPLY, DISCOVERY_DISABLED }

    private int message() throws Exception {
        int p = call(0x14c8);
        if (p == 0) throw new IllegalStateException("missing stack buffer");
        return p;
    }
    private void post(int primitive, int p) throws Exception {
        equal("queued MAC result", call(0x32c14, 1, primitive, p), 0);
    }
    private void syncLoss() throws Exception {
        int p = message();
        write(p, 1, 0xe0); // MAC_BEACON_LOSS.
        post(0x5c, p);
        call(NWK_PUMP);
        equal("buffer released", read(p + 0xc3, 1) & 1, 0);
        equal("pool free-list head", read(0x849c64, 4), p);
        equal("no deferred callback", call(0x32bcc), 0);
        for (int q = 1; q <= 4; q++) {
            int indices = 0x84d360 + (q - 1) * 0x84;
            equal("queue drained", read(indices, 1), read(indices + 1, 1));
        }
    }
    private void confirm(int status, boolean stopAtSend) throws Exception {
        int p = message();
        write(p + 4, 4, PACKET);
        write(p + 8, 1, 0xc0); // Internal handle with no extra completion callback.
        write(p + 9, 1, status);
        write(p + 10, 2, HOP);
        post(0x41, p);
        if (stopAtSend) callUntil(NWK_PUMP, 0x4f28c);
        else call(NWK_PUMP);
    }
    private void failures(Scenario scenario) throws Exception {
        boolean sourceRoute = scenario == Scenario.SOURCE_ROUTED;
        boolean manyToOne = scenario == Scenario.MANY_TO_ONE;
        boolean retry = scenario == Scenario.REPLY || scenario == Scenario.NO_REPLY
                        || scenario == Scenario.DISCOVERY_DISABLED;
        int flags = manyToOne ? 2 : 0;
        write(0x84348a, 1, 1);
        equal("factory failure threshold", read(0x843471, 1), 3);
        write(ROUTE, 2, DEST);
        write(ROUTE + 2, 2, HOP);
        write(ROUTE + 4, 1, 0); // Active.
        write(ROUTE + 5, 1, flags);
        write(PACKET, 2, sourceRoute ? 0x0408 : 0x0008);
        write(PACKET + 2, 2, DEST);
        write(PACKET + 4, 2, SOURCE);
        write(PACKET + 6, 1, 5);
        write(PACKET + 7, 1, 1);
        if (sourceRoute) {
            write(PACKET + 8, 1, 1); // One relay.
            write(PACKET + 9, 1, 0);
            write(PACKET + 10, 2, HOP);
        }
        confirm(MAC_NO_ACK, false);
        equal("first miss", read(ROUTE + 5, 1), flags | 0x10);
        confirm(0, false);
        equal("success clears counter", read(ROUTE + 5, 1), flags);
        for (int miss = 1; miss <= 3; miss++) {
            confirm(MAC_NO_ACK, false);
            equal("failure count", read(ROUTE + 5, 1), flags | (miss << 4));
            equal("route still active", read(ROUTE + 4, 1), 0);
        }
        confirm(MAC_NO_ACK, !retry);
        equal("route state", read(ROUTE + 4, 1), sourceRoute ? 0 : 3);
        equal("counter cleared", read(ROUTE + 5, 1), flags);
        if (retry) {
            requestDataAfterLoss(scenario);
            return;
        }
        equal("network status command", read(reg("r2"), 1), 3);
        int reason = sourceRoute ? 11 : manyToOne ? 12 : 2;
        equal("command reason", read(reg("r2") + 6, 1), reason);
        equal("network status recipient", read(reg("r1"), 2), manyToOne ? DEST : SOURCE);
        equal("address in status", read(reg("r2") + 4, 2), manyToOne ? SOURCE : DEST);
        if (manyToOne) {
            equal("stored source", read(0x847df8, 2), SOURCE);
            equal("stored next hop", read(0x847dfa, 2), HOP);
        }
    }
    private void queueData(boolean discover, int handle, int payload) throws Exception {
        int p = message();
        write(p + 8, 2, DEST);
        write(p + 10, 1, 5); // Radius.
        write(p + 13, 1, discover ? 1 : 0);
        write(p + 15, 1, handle);
        write(p + 16, 4, p + 0x80);
        write(p + 20, 1, 2);
        write(p + 0x80, 2, payload);
        equal("posted network data request", call(0x32c14, 3, 0x70, p), 0);
    }

    private void requestDataAfterLoss(Scenario scenario) throws Exception {
        write(0x847e66, 2, SOURCE);
        queueData(scenario != Scenario.DISCOVERY_DISABLED, 1, 0x0100);
        if (scenario == Scenario.DISCOVERY_DISABLED) {
            callUntil(NWK_PUMP, 0x50b34);
            equal("route error", reg("r1"), 0xd1);
            equal("route stays inactive", read(ROUTE + 4, 1), 3);
            equal("no discovery entry", call(0x55b84, DEST), 0);
            return;
        }
        callUntil(NWK_PUMP, 0x55c94);
        equal("discovery in progress", read(ROUTE + 4, 1), 1);
        equal("route request broadcast", read(reg("r1"), 2), 0xfffc);
        equal("request command", read(reg("r2"), 1), 1);
        equal("requested destination", read(reg("r2") + 14, 2), DEST);
        int id = read(reg("r2") + 13, 1);
        resumeUntil(RETURN);
        int pending = call(0x55620, DEST, id);
        if (pending == 0) throw new IllegalStateException("data not held for route discovery");
        int discovery = call(0x55b84, DEST);
        for (int handle = 2; handle <= 3; handle++) {
            queueData(true, handle, 0x0100 + handle - 1);
            call(NWK_PUMP);
            equal("same outstanding discovery", call(0x55b84, DEST), discovery);
            equal("stable request ID", read(discovery + 16, 1), id);
        }
        int[] packets = new int[3];
        int count = 0;
        for (int i = 0; i < 16; i++) {
            int slot = 0x84d6b0 + 12 * i;
            if ((read(slot + 11, 1) & 0xc0) != 0xc0) continue;
            equal("held destination", read(slot + 6, 2), DEST);
            equal("held request ID", read(slot + 10, 1), id);
            equal("held application handle", read(slot + 8, 1), count + 1);
            packets[count++] = read(slot, 4);
        }
        equal("all packets held", count, 3);
        if (scenario == Scenario.NO_REPLY) expireDiscovery(id, packets);
        else receiveReply(id, packets, 0x0100);
    }

    private void expireDiscovery(int id, int[] packets) throws Exception {
        int record = call(0x55b84, DEST);
        equal("initial discovery lifetime", read(record + 14, 2), 10);
        int firstPending = call(0x55620, DEST, id);
        equal("separate retained-packet lifetime", read(firstPending + 11, 1) & 0x3f, 60);
        int timer = read(record + 4, 4);
        equal("retry timer", read(timer, 4), 0x55df9);
        equal("retry interval", read(timer + 8, 4), 254000 * 16);
        call(0x36674); // Start the one-second maintenance callback at time zero.
        for (int attempt = 1; attempt <= 5; attempt++) {
            if (attempt == 4) {
                write(0x800740, 4, 16000000);
                call(0x2b53c);
                equal("first maintenance pass", read(record + 14, 2), 9);
            }
            write(0x800740, 4, attempt * 254000 * 16);
            if (attempt <= 4) {
                callUntil(0x2b53c, 0x55c94);
                equal("retry request ID", read(reg("r2") + 13, 1), id);
                equal("retry destination", read(reg("r2") + 14, 2), DEST);
                resumeUntil(RETURN);
            } else {
                call(0x2b53c);
                equal("retry buffer released", read(record, 4), 0);
                equal("retry timer released", read(record + 4, 4), 0);
            }
        }
        for (int second = 2; second <= 9; second++) {
            write(0x800740, 4, second * 16000000);
            call(0x2b53c);
            equal("time remaining", read(record + 14, 2), 10 - second);
            equal("retained-packet lifetime during route discovery", read(firstPending + 11, 1) & 0x3f, 60);
            equal("route still discovering", read(ROUTE + 4, 1), 1);
        }
        write(0x800740, 4, 10 * 16000000);
        callUntil(0x2b53c, 0x50b34);
        for (int i = 0; i < packets.length; i++) {
            if (i > 0) resumeUntil(0x50b34);
            equal("failed pending packet", reg("r0"), packets[i]);
            equal("discovery failure", reg("r1"), 0xd0);
            if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        }
        resumeUntil(RETURN);
        equal("failed route", read(ROUTE + 4, 1), 2);
        equal("discovery entry removed", call(0x55b84, DEST), 0);
        equal("pending entry removed", call(0x55620, DEST, id), 0);
        for (int i = 0; i < packets.length; i++) {
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing timeout confirmation");
            equal("queued APS confirmation", read(BUFFER, 4), 0x4a415);
            int confirmation = read(BUFFER + 4, 4);
            equal("timed-out packet", confirmation, packets[i]);
            equal("terminal discovery status", read(confirmation + 4, 1), 0xd0);
            equal("expired application handle", read(confirmation + 5, 1), i + 1);
            call(0x4a414, confirmation);
        }
        retryAfterExpiry(id);
    }

    private void retryAfterExpiry(int expiredId) throws Exception {
        int clock = read(0x800740, 4);
        queueData(true, 4, 0x0200);
        callUntil(NWK_PUMP, 0x55c94);
        equal("new request is broadcast", read(reg("r1"), 2), 0xfffc);
        equal("same final destination", read(reg("r2") + 14, 2), DEST);
        int id = read(reg("r2") + 13, 1);
        equal("new discovery ID", id, (expiredId + 1) & 255);
        resumeUntil(RETURN);
        int record = call(0x55b84, DEST);
        if (record == 0) throw new IllegalStateException("second discovery missing");
        equal("full second discovery lifetime", read(record + 14, 2), 10);
        equal("new request sent without advancing clock", read(0x800740, 4), clock);
        int pending = call(0x55620, DEST, id);
        if (pending == 0) throw new IllegalStateException("new payload missing");
        equal("new application handle", read(pending + 8, 1), 4);
        // The discovery phase above stops at the NWK broadcast. Model an empty
        // hardware queue here and retain the routing, discovery and pending tables.
        write(0x847974, 4, 0x849a74);
        write(0x847978, 1, read(0x847979, 1));
        write(0x847980, 1, 1); // Hold radio completion until the queued frame is inspected.
        receiveReply(id, new int[]{read(pending, 4)}, 0x0200);
        confirmRecoveredHop(4);
        write(0x847980, 1, 1);

        queueData(true, 5, 0x0201);
        callUntil(NWK_PUMP, 0x50f3c);
        equal("following packet uses recovered hop", reg("r2"), RECOVERED_HOP);
        equal("following packet destination", read(reg("r1"), 2), DEST);
        equal("following packet data", read(read(reg("sp"), 4), 2), 0x0201);
        equal("following packet handle", read(reg("r0") + 0xc1, 1), 5);
        resumeUntil(RETURN);
        confirmRecoveredHop(5);
    }

    private void confirmRecoveredHop(int handle) throws Exception {
        int slot = call(0x46fc4);
        if (slot == 0) throw new IllegalStateException("missing recovered MAC slot");
        int frame = read(slot + 8, 4);
        equal("MAC destination after repair", read(frame + 5, 2), RECOVERED_HOP);
        write(slot + 2, 1, 0); // Supply the radio success indication.
        call(0x32e48, slot);
        call(NWK_PUMP);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing recovered confirmation");
        equal("recovered confirmation callback", read(BUFFER, 4), 0x4a415);
        int confirmation = read(BUFFER + 4, 4);
        equal("successful MAC result reached APS", read(confirmation + 4, 1), 0);
        equal("confirmed application handle", read(confirmation + 5, 1), handle);
        call(0x4a414, confirmation);
    }

    private void receiveReply(int id, int[] packets, int firstPayload) throws Exception {
        int newHop = RECOVERED_HOP;
        int indication = message();
        // At the parsed route-reply boundary, as called by MAC data indication 0x5142C.
        int reply = BUFFER + 0x250;
        write(indication + 0x14, 2, newHop);
        write(indication + 0x27, 1, 120);
        write(reply, 1, 2);
        write(reply + 0x14, 2, SOURCE);
        write(reply + 0x16, 2, DEST);
        write(reply + 0x19, 1, id);
        write(reply + 0x1a, 1, 3);
        call(0x56ba0, indication, BUFFER + 0x220, reply);
        equal("alternate path is active", read(ROUTE + 4, 1), 0);
        equal("new next hop", read(ROUTE + 2, 2), newHop);
        equal("reply cost", read(ROUTE + 6, 1), 3);
        equal("waiting packet removed from pending table", call(0x55620, DEST, id), 0);
        for (int i = 0; i < packets.length; i++) {
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("send queue empty at " + i);
            equal("queued send callback", read(BUFFER, 4), 0x50529);
            int packet = read(BUFFER + 4, 4);
            equal("held packet in slot order", packet, packets[i]);
            callUntil(0x50528, 0x50f3c, packet);
            equal("retried data next hop", reg("r2"), newHop);
            equal("retried data destination", read(reg("r1"), 2), DEST);
            equal("retried payload length", read(reg("sp") + 4, 4), 2);
            equal("retried payload", read(read(reg("sp"), 4), 2), firstPayload + i);
            resumeUntil(RETURN);
        }
    }

    private int incomingRouteRequest(int id, int hop, int lqi, int cost) throws Exception {
        int header = BUFFER + 0x100, command = BUFFER + 0x200;
        int packet = message();
        write(header + 2, 2, SOURCE);
        write(header + 6, 1, 5);
        write(command, 1, 1); // Parsed NWK Route Request.
        write(command + 13, 1, id);
        write(command + 14, 2, DEST);
        write(command + 16, 1, cost);
        write(packet + 0x14, 2, hop);
        write(packet + 0x27, 1, lqi);
        call(0x56810, packet, header, command);
        return packet;
    }

    private void answerLocalRouteRequest() throws Exception {
        write(0x847e66, 2, DEST);
        for (int pass = 0; pass < 4; pass++) {
            // First discovery, equal-cost copy, lower-cost copy, then a fresh discovery.
            int id = pass == 3 ? 0x2b : 0x2a;
            int hop = HOP + pass;
            int packet = incomingRouteRequest(id, hop, 140, pass == 2 ? 2 : 4);
            int record = call(0x55b48, SOURCE, id);
            if (record == 0) throw new IllegalStateException("missing route discovery record");
            equal("reverse hop", read(record + 10, 2), pass == 1 ? HOP : hop);
            equal("accumulated cost", read(record + 17, 1), pass == 2 ? 3 : 5);
            if (pass == 1) {
                equal("equal-cost duplicate has no reply", call(0x32bcc), 0);
                equal("duplicate buffer released", read(packet + 0xc3, 1) & 1, 0);
                continue;
            }
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing route reply");
            equal("deferred route reply encoder", read(BUFFER, 4), 0x338e9);
            equal("reply reuses incoming buffer", read(BUFFER + 4, 4), packet);
            callUntil(0x338e8, 0x50f3c, packet);
            equal("reply goes to previous hop", reg("r2"), hop);
            equal("reply header destination", read(reg("r1"), 2), hop);
            int payload = read(reg("sp"), 4);
            equal("reply size", read(reg("sp") + 4, 4), 8);
            equal("reply command", read(payload, 1), 2);
            equal("reply options", read(payload + 1, 1), 0);
            equal("request ID", read(payload + 2, 1), id);
            equal("originator address", read(payload + 3, 2), SOURCE);
            equal("responder address", read(payload + 5, 2), DEST);
            equal("reply link cost", read(payload + 7, 1), 1);
            // The frame has reached the send boundary. Release the modeled radio's buffer.
            call(0x32698, packet);
        }
    }

    private void linkQualityCosts() throws Exception {
        write(0x847e66, 2, DEST);
        equal("factory maximum accepted link cost", read(0x84347e, 1), 7);
        int[] lqi = {0, 45, 46, 69, 70, 94, 95, 118, 119, 255};
        int[] expected = {7, 7, 5, 5, 3, 3, 2, 2, 1, 1};
        for (int i = 0; i <= lqi.length; i++) {
            boolean bidirectional = i == lqi.length;
            write(0x847e79, 1, bidirectional ? 2 : 0);
            int id = 0x50 + i, hop = HOP + i;
            int packet = incomingRouteRequest(id, hop, bidirectional ? 140 : lqi[i], 1);
            int record = call(0x55b48, SOURCE, id);
            if (record == 0) throw new IllegalStateException("no discovery entry for " + id);
            int cost = bidirectional ? 7 : expected[i];
            equal("selected local link cost", read(record + 19, 1), cost);
            equal("selected accumulated cost", read(record + 17, 1), cost + 1);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing local reply");
            equal("reply for accepted link", read(BUFFER, 4), 0x338e9);
            equal("reply buffer", read(BUFFER + 4, 4), packet);
            call(0x32698, packet);
            call(0x55b28); // Clear the discovery table between independent samples.
        }
    }

    private void linkStatus(int flags, int listedAddress, int lqi, int costByte) throws Exception {
        int header = BUFFER + 0x100, command = BUFFER + 0x200, list = BUFFER + 0x300;
        int packet = message();
        write(header + 2, 2, HOP);
        write(header + 0x19, 1, 8);
        write(packet + 0x1d, 1, 13); // Eight header bytes, two command bytes and one entry.
        write(packet + 0x27, 1, lqi);
        write(command, 1, 8);
        write(command + 4, 4, list);
        write(command + 8, 1, flags | 1);
        write(list, 2, listedAddress);
        write(list + 2, 1, costByte);
        call(0x4f154, packet, header, command);
        equal("link-status buffer released", read(packet + 0xc3, 1) & 1, 0);
    }

    private void knownNeighbor() throws Exception {
        int address = 0x84b9b8, node = 0x849664, advertised = BUFFER + 0x300;
        write(0x847e66, 2, DEST);
        write(0x84b9b0, 4, address); // Short-address map, slot zero.
        write(address + 0x10, 2, HOP);
        write(address + 0x13, 1, 1);
        write(0x84965c, 4, node); // One active router referencing address-map slot zero.
        write(0x849661, 1, 1);
        write(node + 0x22, 1, 0xa3);
        equal("factory lookup of known neighbor", call(0x540d8, HOP), node);
        write(0x847e79, 1, 2); // Bidirectional link costs.
        write(node + 0x26, 1, 81);
        int[] reverse = {5, 1, 0};
        int[] incoming = {140, 81, 169};
        int[] smoothed = {110, 95, 132};
        int[] selected = {5, 2, 7};
        for (int i = 0; i < reverse.length; i++) {
            write(node + 0x27, 1, reverse[i]);
            int id = 0x70 + i;
            int packet = incomingRouteRequest(id, HOP, incoming[i], 1);
            equal("stored smoothed LQI", read(node + 0x26, 1), smoothed[i]);
            int record = call(0x55b48, SOURCE, id);
            if (record == 0) throw new IllegalStateException("no discovery through known neighbor");
            equal("known-neighbor local cost", read(record + 19, 1), selected[i]);
            equal("known-neighbor total cost", read(record + 17, 1), 1 + selected[i]);
            equal("one advertised neighbor", call(0x4ec64, advertised, 1), 1);
            equal("advertised short address", read(advertised, 2), HOP);
            int forward = i == 2 ? 1 : 2;
            equal("advertised directional costs", read(advertised + 2, 1), reverse[i] * 16 + forward);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing reply");
            equal("reply owns request buffer", read(BUFFER + 4, 4), packet);
            call(0x32698, packet);
            call(0x55b28);
        }

        ageSilentNeighbor(node, advertised);
    }

    private void ageSilentNeighbor(int node, int advertised) throws Exception {
        write(0x847e57, 1, 5); // Factory application initializer at 0x25410 sets this limit.
        write(0x847e73, 1, 2); // Factory address allocation mode.
        write(node + 0x23, 1, 4);
        linkStatus(0x60, DEST, 132, 0x53);
        equal("peer reports cost for this device", read(node + 0x27, 1), 3);
        equal("report resets neighbor age", read(node + 0x23, 1), 0);
        linkStatus(0x20, SOURCE, 120, 0x71);
        equal("partial list preserves reverse cost", read(node + 0x27, 1), 3);
        equal("link status replaces LQI", read(node + 0x26, 1), 120);
        linkStatus(0x60, SOURCE, 140, 0x71);
        equal("complete list omitting this device clears cost", read(node + 0x27, 1), 0);
        linkStatus(0x60, DEST, 132, 0x53);
        write(node + 0x25, 1, 9);
        write(BUFFER + 0x380, 2, SOURCE);
        int learnedRoute = call(0x57448, BUFFER + 0x380);
        if (learnedRoute == 0) throw new IllegalStateException("missing learned route");
        equal("learned next hop", read(learnedRoute + 2, 2), HOP);
        int expired = read(0x847d86, 2);
        write(0x847e50, 1, 15); // Factory link-status period in seconds.
        call(0x4f0ac); // Send initial link status and arm its countdown.
        call(0x36674); // Start the network's one-second maintenance callback.
        for (int second = 1; second <= 75; second++) {
            write(0x800740, 4, second * 16000000);
            call(0x2b53c);
            if (second % 15 != 0) continue;
            int timer = read(0x84798c, 4);
            if (timer == 0) throw new IllegalStateException("link-status timer missing");
            equal("link-status timer callback", read(timer, 4), 0x4f0cd);
            int delay = read(timer + 8, 4);
            if (delay < 5000 * 16 || delay > 132000 * 16)
                throw new IllegalStateException("unexpected link-status jitter " + delay);
            equal("neighbor age before deadline", read(node + 0x23, 1), second / 15 - 1);
            write(0x800740, 4, second * 16000000 + delay);
            call(0x2b53c);
            if (second < 75) {
                equal("missed link-status periods", read(node + 0x23, 1), second / 15);
                equal("neighbor retains its LQI", read(node + 0x26, 1), 132);
                equal("neighbor retains outgoing cost", read(node + 0x27, 1), 3);
            }
        }
        equal("expired age and LQI fields", read(node + 0x25, 1) | read(node + 0x26, 2), 0);
        equal("expired period counter", read(node + 0x23, 1), 0);
        equal("expired neighbor statistic", read(0x847d86, 2), expired + 1);
        equal("expired neighbor still in address lookup", call(0x540d8, HOP), node);
        equal("expired neighbor omitted from link status", call(0x4ec64, advertised, 1), 0);
        equal("route lookup after neighbor expiry", call(0x57448, BUFFER + 0x380), learnedRoute);
        equal("route still points through silent neighbor", read(learnedRoute + 2, 2), HOP);
        sendThroughExpiredNeighbor();
        linkStatus(0x60, DEST, 95, 0x52);
        equal("neighbor returns to link status", call(0x4ec64, advertised, 1), 1);
        equal("restored directional costs", read(advertised + 2, 1), 0x22);
    }

    private void sendThroughExpiredNeighbor() throws Exception {
        int request = message();
        write(request + 8, 2, SOURCE);
        write(request + 10, 1, 5);
        write(request + 13, 1, 1); // Permit route discovery.
        write(request + 15, 1, 1);
        write(request + 16, 4, request + 0x80);
        write(request + 20, 1, 2);
        write(request + 0x80, 2, 0x0100);
        equal("queued data after neighbor expiry", call(0x32c14, 3, 0x70, request), 0);
        callUntil(NWK_PUMP, 0x50f3c);
        equal("outgoing data destination after expiry", read(reg("r1"), 2), SOURCE);
        equal("outgoing data next hop after expiry", reg("r2"), HOP);
        equal("outgoing data after expiry", read(read(reg("sp"), 4), 2), 0x0100);
        resumeUntil(RETURN);
    }

    @Override public void run() throws Exception {
        for (Scenario scenario : Scenario.values()) {
            cpu = new EmulatorHelper(currentProgram);
            try {
                call(0x32618);
                write(0x847ddd, 1, 4); // Joined, with retained network configuration throughout the scenario.
                if (scenario == Scenario.SYNC_LOSS) syncLoss();
                else if (scenario == Scenario.LOCAL_REQUEST) answerLocalRouteRequest();
                else if (scenario == Scenario.LINK_COST) linkQualityCosts();
                else if (scenario == Scenario.KNOWN_NEIGHBOR) knownNeighbor();
                else failures(scenario);
                equal("joined and factory-new flags after " + scenario, read(0x847ddd, 1) & 5, 4);
            } finally { cpu.dispose(); }
        }
        println("PASS factory link loss");
    }
}
