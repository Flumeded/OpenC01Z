// Run factory ZCL and APS delivery using local NWK confirmations and a synthetic peer.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZApsDelivery extends C01ZZclFixture {
    private static final int TX = 0x84d8b8, PEER = 0x2345, CLOCK = 0x800740;
    private static final int ADDRESS = BUFFER + 0x200, PAYLOAD = BUFFER + 0x280;
    private int handle, counter, sequence, zclControl, reportedOn;
    private boolean factoryEventBuffers, factoryNv;
    @Override protected boolean useFactoryNvDriver() { return factoryNv; }

    @Override protected int clusterId() { return 6; }
    @Override protected boolean useFactoryZclTransport() { return true; }
    @Override protected boolean useFactoryEventBuffers() { return factoryEventBuffers; }

    private void initialize() throws Exception {
        factoryEventBuffers = false;
        factoryNv = false;
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x32618);
        write(0x847ddd, 1, 4);
        reportedOn = 1;
        sequence = 0x56;
        zclControl = 0x18;
        call(0x36674); // Factory one-second scheduler.
    }

    private int event(int expectedCallback) throws Exception {
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing deferred callback");
        equal("queued callback", read(BUFFER, 4), expectedCallback | 1);
        return read(BUFFER + 4, 4);
    }

    private void submit(boolean ack, int peer) throws Exception {
        write(ADDRESS, 2, peer);
        write(ADDRESS + 14, 1, 2); // Short destination address.
        queueReport(ack);
        buildRequest();
    }

    private void queueReport(boolean ack) throws Exception {
        write(ADDRESS + 8, 2, 0x0104);
        write(ADDRESS + 15, 1, 1);
        write(ADDRESS + 16, 1, ack ? 4 : 0);
        write(ADDRESS + 17, 1, 8);
        write(PAYLOAD, 4, 0x01100000); // OnOff attribute, Boolean, on.
        equal("ZCL report queued", call(0x3cd78, 1, ADDRESS, 6, 10, 0, 1, 1, 0, 0x56, 4, PAYLOAD), 0);
    }

    private void setExtendedDestination() {
        write(ADDRESS, 4, 0x12345678);
        write(ADDRESS + 4, 4, 0x02000001);
        write(ADDRESS + 14, 1, 3);
    }

    private int requestShortAddress() throws Exception {
        setExtendedDestination();
        queueReport(true);
        int p = event(0x4a7ac);
        handle = read(p + 14, 1);
        counter = read(p + 15, 1);
        callUntil(0x4a7ac, 0x48f8c, p);
        equal("APS waits for short address", read(TX + 18, 1) >> 4, 1);
        resumeUntil(0x36218);
        equal("query destination", reg("r0"), 0xfffc);
        equal("resolution callback", reg("r3"), 0x36cd9);
        resumeUntil(0x360b4);
        equal("space for single address query", reg("r1"), 11);
        resumeUntil(0x37d08);
        int expectedSequence = read(0x847a64, 1);
        resumeUntil(0x37dc4);
        int request = reg("r0"), payload = read(request, 4);
        equal("NWK address query cluster", read(request + 16, 2), 0);
        equal("query payload length", read(request + 18, 1), 11);
        equal("requested address low", read(payload + 1, 4), read(ADDRESS, 4));
        equal("requested address high", read(payload + 5, 4), read(ADDRESS + 4, 4));
        equal("single-device query and start index zero", read(payload + 9, 2), 0);
        int seq = read(payload, 1);
        equal("sequence stamped on request", seq, expectedSequence);
        equal("next sequence", read(0x847a64, 1), (seq + 1) & 0xff);
        resumeUntil(RETURN);
        equal("pending lookup sequence", read(TX + 17, 1), seq);
        // Deliver the lookup to the NWK boundary and confirm just that broadcast.
        call(0x4a7ac, event(0x4a7ac));
        if (call(0x32a74, 3, BUFFER) == 0) throw new IllegalStateException("no discovery broadcast");
        int broadcast = read(BUFFER + 4, 4);
        equal("broadcast address", read(broadcast + 8, 2), 0xfffc);
        call(0x50b34, broadcast, 0, read(broadcast + 15, 1));
        call(0x4a414, event(0x4a414));
        call(0x2d9e8, event(0x2d9e8));
        return seq;
    }

    private int addressIndication(int seq, int status) throws Exception {
        int indication = call(0x14c8), response = BUFFER + 0x540;
        write(indication + 8, 2, 0x8000);
        write(indication + 10, 2, status == 0 ? 12 : 2);
        write(indication + 12, 4, response);
        write(indication + 20, 2, PEER);
        write(response, 1, seq);
        write(response + 1, 1, status);
        if (status == 0) {
            write(response + 2, 4, read(ADDRESS, 4));
            write(response + 6, 4, read(ADDRESS + 4, 4));
            write(response + 10, 2, PEER);
        }
        return indication;
    }

    private void addressResponse(int seq, int status) throws Exception {
        int slot = call(0x37d8c, seq);
        if (slot == 0) throw new IllegalStateException("missing ZDO callback");
        equal("registered callback", read(slot, 4), 0x36cd9);
        int indication = addressIndication(seq, status);
        callUntil(0x3a120, 0x37d88, indication);
        equal("sequence selected resolution callback", reg("r3"), 0x36cd9);
        resumeUntil(0x36cd8);
        resumeUntil(RETURN);
        equal("response released callback slot", call(0x37d8c, seq), 0);
    }

    private void resolveAddress(int elapsedTicks) throws Exception {
        initialize();
        call(0x4f9d0);
        int seq = requestShortAddress();
        for (int second = 1; second <= elapsedTicks; second++) tick(second);
        addressResponse(seq, 0);
        networkResult(outgoing(true, PEER), 0);
        peerAck();
        int confirm = event(0x2d9e8);
        equal("resolved report acknowledged", read(confirm + 11, 1), 0);
        call(0x2d9e8, confirm);
        equal("lookup populated reverse map", call(0x4ffc4, PEER, BUFFER), 0);
        equal("cached IEEE low", read(BUFFER, 4), read(ADDRESS, 4));
        equal("cached IEEE high", read(BUFFER + 4, 4), read(ADDRESS + 4, 4));
        queueReport(true);
        buildRequest();
        outgoing(true, PEER);
    }

    private void unresolvedAddress(boolean peerReplied) throws Exception {
        initialize();
        call(0x4f9d0);
        int seq = requestShortAddress();
        if (peerReplied) {
            addressResponse(seq, 0x81);
            equal("failed response left map empty", call(0x4ffc4, PEER, BUFFER), 0xff);
        }
        for (int second = 1; second <= 8; second++) {
            tick(second);
            equal("transaction waiting for address", read(TX + 18, 1) >> 4, 1);
            equal("remaining address ticks", read(TX + 21, 1), 8 - second);
            equal("unchanged APS retry allowance", read(TX + 19, 1), 3);
            equal("no NWK transmission", call(0x32a74, 3, BUFFER), 0);
        }
        tick(9);
        equal("expired transaction released", read(0x84d9d8, 1), 0);
        equal("no NWK transmission on expiry", call(0x32a74, 3, BUFFER), 0);
        int confirm = event(0x2d9e8);
        equal("APS no short address", read(confirm + 11, 1), 0xa9);
        equal("original report handle", read(confirm + 16, 1), handle);
        call(0x2d9e8, confirm);
    }

    private void responseAfterExpiry(boolean replaceCallback) throws Exception {
        initialize();
        call(0x4f9d0);
        write(0x847a64, 1, 0xff);
        int seq = requestShortAddress();
        for (int second = 1; second <= 10; second++) tick(second);
        int confirm = event(0x2d9e8);
        equal("original report already expired", read(confirm + 11, 1), 0xa9);
        call(0x2d9e8, confirm);
        if (replaceCallback) {
            for (int i = 1; i <= 4; i++) call(0x37d18, 0x36cd9, (seq + i) & 0xff, 1);
            equal("late response has no matching callback", call(0x37d8c, seq), 0);
            int indication = addressIndication(seq, 0);
            callUntil(0x3a120, 0x37d44, indication);
            equal("mapping present before callback dispatch", read(0x84b9b4, 2), 1);
            resumeUntil(RETURN);
        } else {
            addressResponse(seq, 0);
        }
        equal("late reply cached", call(0x4ffc4, PEER, BUFFER), 0);
        equal("no repeat of expired payload", call(0x32a74, 3, BUFFER), 0);
        equal("no second application confirmation", call(0x32a74, 0, BUFFER), 0);
        queueReport(true);
        buildRequest();
        outgoing(true, PEER);
    }

    private void responseCallbackSlots() throws Exception {
        initialize();
        int[] slots = new int[4];
        for (int i = 0; i < 5; i++) {
            int seq = 0x35 + i;
            equal("register response callback", call(0x37d18, 0x36cd9, seq, 1), 0);
            int slot = call(0x37d8c, seq);
            if (slot == 0) throw new IllegalStateException("callback registration lost");
            equal("callback entry point", read(slot, 4), 0x36cd9);
            equal("callback sequence", read(slot + 4, 2), seq);
            if (i < 4) slots[i] = slot;
            else equal("fifth registration reused oldest slot", slot, slots[0]);
        }
        equal("oldest sequence retired", call(0x37d8c, 0x35), 0);
        for (int i = 1; i < 4; i++) {
            equal("other callbacks retained", call(0x37d8c, 0x35 + i), slots[i]);
        }
    }

    private void addressMapChanges() throws Exception {
        initialize();
        call(0x4f9d0);
        setExtendedDestination();
        int slot = BUFFER + 0x120, address = slot + 4;
        equal("new peer", call(0x4fda0, PEER, ADDRESS, slot), 0);
        int original = read(slot, 2);
        equal("peer gets new short address", call(0x4fda0, 0x3456, ADDRESS, slot), 0);
        equal("same map slot", read(slot, 2), original);
        equal("old short no longer resolves", call(0x4fb78, PEER, address, slot), 0xff);
        equal("find short by IEEE", call(0x4fb08, address, ADDRESS, slot), 0);
        equal("updated short", read(address, 2), 0x3456);
        equal("short absent", call(0x4ff40, 0x4567, 0, 0, slot), 0xff);
        equal("reserve short-only row", call(0x4ff40, 0x4567, 1, 0, slot), 0);
        int temporary = read(slot, 2);
        equal("two active map rows", read(0x84b9b4, 2), 2);
        equal("second active row is original", read(call(0x4ffd8, 1) + 16, 2), 0x3456);
        callUntil(0x4fda0, 0x4fa74, 0x4567, ADDRESS, slot);
        equal("release reserved row", reg("r0"), temporary);
        resumeUntil(RETURN);
        equal("merge preserved IEEE slot", read(slot, 2), original);
        equal("one active map row", read(0x84b9b4, 2), 1);
        equal("merged row now first", read(call(0x4ffd8, 0) + 16, 2), 0x4567);
        equal("no second row", call(0x4ffd8, 1), 0);
        equal("resolve merged address", call(0x4fb78, 0x4567, address, slot), 0);
        equal("merged IEEE low", read(address, 4), read(ADDRESS, 4));
        equal("merged IEEE high", read(address + 4, 4), read(ADDRESS + 4, 4));
        equal("resolved original slot", read(slot, 2), original);
    }

    private void buildRequest() throws Exception {
        int p = event(0x4a7ac);
        handle = read(p + 14, 1);
        counter = read(p + 15, 1);
        call(0x4a7ac, p);
        equal("one APS transaction", read(0x84d9d8, 1), 1);
        equal("three retries available initially", read(TX + 19, 1), 3);
    }

    private int outgoing(boolean ack, int peer) throws Exception {
        if (call(0x32a74, 3, BUFFER) == 0) throw new IllegalStateException("missing NWK data request");
        int p = read(BUFFER + 4, 4), frame = read(p + 16, 4);
        equal("NWK data request", read(p + 0xc0, 1), 0x70);
        equal("NWK destination", read(p + 8, 2), peer);
        equal("same NWK handle", read(p + 15, 1), handle);
        equal("APS frame control", read(frame, 1), ack ? 0x40 : 0);
        equal("destination endpoint", read(frame + 1, 1), 1);
        equal("OnOff cluster", read(frame + 2, 2), 6);
        equal("profile", read(frame + 4, 2), 0x0104);
        equal("source endpoint", read(frame + 6, 1), 1);
        equal("APS counter", read(frame + 7, 1), counter);
        equal("report length including headers", read(p + 20, 1), 15);
        equal("ZCL report header", read(frame + 8, 3), 0x0a0000 | (sequence << 8) | zclControl);
        equal("reported attribute", read(frame + 11, 4), (reportedOn << 24) | 0x100000);
        return p;
    }

    private void networkResult(int p, int status) throws Exception {
        call(0x50b34, p, status, handle);
        equal("confirmation buffer", event(0x4a414), p);
        call(0x4a414, p);
    }

    private void done(int status, int peer) throws Exception {
        int result = event(0x2d9e8);
        equal("application confirmation address", read(result, 2), peer);
        equal("application confirmation status", read(result + 11, 1), status);
        equal("application confirmation handle", read(result + 16, 1), handle);
        equal("APS transaction released", read(0x84d9d8, 1), 0);
        equal("no pending retry", call(0x32a74, 3, BUFFER), 0);
        call(0x2d9e8, result);
    }

    private void bindReportRecipient(int peer) throws Exception {
        int row = BUFFER + 0x400;
        write(row, 4, 0x22334455);
        write(row + 4, 4, 0x02112233);
        write(row + 8, 1, 1);
        write(row + 9, 2, 6);
        write(row + 11, 1, 3);
        write(row + 12, 4, 0x55660000 | peer);
        write(row + 16, 4, 0x02112233);
        write(row + 20, 1, 1);
        equal("map bound recipient", call(0x4fda0, peer, row + 12, BUFFER), 0);
        equal("add OnOff binding", call(0x4ba28, row), 0);
    }

    private int diagnosticCount(int key) {
        int table = read(0x1fbb8, 4);
        for (int i = 0; i < 16; i++)
            if (read(table + 8 * i + 4, 4) == key) return read(table + 8 * i, 4);
        return 0;
    }

    private void boundReportDelivery(int secondStatus) throws Exception {
        initialize();
        factoryNv = true;
        initializeErasedNetworkFlash();
        call(0x4f9d0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x4b2f8);
        write(0x847e0c, 4, 0x22334455);
        write(0x847e10, 4, 0x02112233);
        write(0x847e1a, 2, 0x1234);
        equal("map local source", call(0x4fda0, 0x1234, 0x847e0c, BUFFER), 0);
        write(ADDRESS + 14, 1, 0);
        queueReport(false);
        int unbound = event(0x4a7ac);
        call(0x4a7ac, unbound);
        int unavailable = event(0x2d9e8);
        equal("no bound device status", read(unavailable + 11, 1), 0xa8);
        equal("no request sent without a binding", call(0x32a74, 3, BUFFER), 0);
        call(0x2d9e8, unavailable);
        int[] peers = {PEER, 0x3456};
        for (int peer : peers) bindReportRecipient(peer);
        for (int i = 0; call(0x32bcc) != 0; i++) {
            if (i == 32) throw new IllegalStateException("binding save queue failed to drain");
            call(0x32be8);
        }
        queueReport(false);
        int original = event(0x4a7ac);
        handle = read(original + 14, 1);
        counter = read(original + 15, 1);
        callUntil(0x4a7ac, 0x2b3cc, original);
        equal("bound destination timer", reg("r0"), 0x4ac41);
        equal("first delay in microseconds", reg("r2"), 1000);
        int context = reg("r1");
        equal("number of recipients", read(context + 5, 1), peers.length);
        resumeUntil(RETURN);

        int initialErrors = diagnosticCount(0xe9);
        for (int i = 0; i < peers.length; i++) {
            int time = 1000 + i * 100000;
            write(CLOCK, 4, (time - 1) * 16);
            call(0x2b53c);
            equal("no premature NWK request", call(0x32a74, 3, BUFFER), 0);
            write(CLOCK, 4, time * 16);
            callUntil(0x2b53c, 0x4ac40);
            equal("same bound request", reg("r0"), context);
            equal("next recipient index", read(context + 4, 1), i);
            resumeUntil(0x4a7ac);
            int copy = reg("r0");
            if (copy == original) throw new IllegalStateException("reused original request");
            equal("copy has its own payload", read(copy, 4) - copy, read(original, 4) - original);
            resumeUntil(RETURN);
            int status = i == 0 ? 0xe9 : secondStatus;
            networkResult(outgoing(false, peers[i]), status);
            int confirm = event(0x2d9e8);
            equal("bound confirmation mode", read(confirm + 8, 1), 3);
            equal("bound confirmation destination", read(confirm, 4), 0x55660000 | peers[i]);
            equal("per-recipient status", read(confirm + 11, 1), status);
            equal("original application handle", read(confirm + 16, 1), handle);
            callUntil(0x2d9e8, 0x1fbbc, confirm);
            if (status != 0) {
                resumeUntil(0x1fb70);
                equal("diagnostic key is only the delivery status", reg("r0"), status);
            }
            resumeUntil(RETURN);
            equal("shared error count", diagnosticCount(0xe9),
                  initialErrors + (i == 0 || secondStatus == 0 ? 1 : 2));
        }
        equal("original request released", read(original + 0xc3, 1) & 1, 0);
        write(CLOCK, 4, 201000 * 16);
        call(0x2b53c);
        equal("no third destination", call(0x32a74, 3, BUFFER), 0);
    }

    private void periodicTimerGuard() throws Exception {
        initialize();
        // This isolated entry has no known caller in the application. Exercise the final table slot.
        int lastFlags = TX + 11 * 24 + 18;
        for (int[] sample : new int[][]{{0x13, 0, 1}, {0x35, 0, 1}, {0x23, 0, 0},
                                        {0x34, 0, 0}, {0, 1, 1}, {0, 0, 0}}) {
            call(0x36674);
            equal("periodic timer started", call(0x2b18c, 0x847a6c), 1);
            write(lastFlags, 1, sample[0]);
            write(0x847a28, 1, sample[1]);
            call(0x4a0b8);
            equal("periodic timer after guard", call(0x2b18c, 0x847a6c), sample[2]);
        }
    }

    private void immediate(boolean ack, int status, int attempts) throws Exception {
        initialize();
        submit(ack, PEER);
        for (int i = 0; i < attempts; i++) {
            equal("retry allowance before attempt", read(TX + 19, 1), 3 - i);
            networkResult(outgoing(ack, PEER), status);
        }
        done(status == 0x20 ? 0 : status, PEER);
    }

    private void peerAck() throws Exception {
        int p = call(0x14c8), frame = p + 0x50;
        write(p, 4, frame);
        write(p + 4, 1, 8);
        write(p + 10, 2, PEER);
        write(frame, 1, 2);
        write(frame + 1, 1, 1);
        write(frame + 2, 2, 6);
        write(frame + 4, 2, 0x104);
        write(frame + 6, 1, 1);
        write(frame + 7, 1, counter);
        call(0x4a4a8, p);
    }

    private void tick(int seconds) throws Exception {
        write(CLOCK, 4, seconds * 16000000);
        call(0x2b53c);
    }

    private void waitForAck(boolean arrives, int offsetMillis) throws Exception {
        initialize();
        write(CLOCK, 4, offsetMillis * 16000);
        submit(true, PEER);
        int seconds = 0;
        for (int i = 0; i < 4; i++) {
            networkResult(outgoing(true, PEER), 0);
            equal("awaiting peer acknowledgement", read(TX + 18, 1) >> 4, 3);
            for (int j = 0; j < 2; j++) {
                tick(++seconds);
                equal("no early retry", call(0x32a74, 3, BUFFER), 0);
                equal("still waiting", read(TX + 18, 1) >> 4, 3);
            }
            if (arrives && i == 1) {
                peerAck();
                done(0, PEER);
                tick(++seconds);
                equal("no retry after acknowledged delivery", call(0x32a74, 3, BUFFER), 0);
                return;
            }
            tick(++seconds);
        }
        done(0xa7, PEER);
    }

    private void defaultResponse() throws Exception {
        int indication = BUFFER + 0x400;
        write(indication, 1, 2);
        write(indication + 1, 1, 1);
        write(indication + 2, 2, 0);
        write(indication + 5, 1, 1);
        write(indication + 6, 2, 0x104);
        write(indication + 8, 2, 6);
        write(indication + 0x1f, 1, 1);
        write(indication + 0x23, 2, 5);
        write(indication + 0x25, 1, 0x10);
        write(indication + 0x26, 1, sequence);
        write(indication + 0x27, 1, 0x0b); // Successful Default Response to Report Attributes.
        write(indication + 0x28, 2, 0x000a);
        call(0x3f754, indication);
    }

    private void stockReports(int status, boolean responds) throws Exception {
        initialize();
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        int queue = read(0x847f14, 4);
        int previousCounter = -1;
        for (int cycle = 0; cycle < 2; cycle++) {
            int start = 5000 + 2000 * cycle;
            write(CLOCK, 4, start * 16000);
            call(0xe3bc, 1, 0, 1); // Same sender and mode used by the factory light engine.
            equal("OnOff report in application queue", call(0x30ef0, queue), 1);
            int report = call(0x30edc, queue);
            sequence = read(report + 4, 1);
            zclControl = 0x08;
            equal("one-second report window", read(report + 0x88, 4) - start, 1000);
            int sent = 0;
            // Service the real timer at each possible transmit, expiry and response deadline.
            for (int ms : new int[]{0, 1, 100, 111, 200, 201, 400, 401, 600, 601, 800, 801, 1000, 1001, 1011}) {
                write(CLOCK, 4, (start + ms) * 16000);
                call(0x2b53c);
                if (ms == 100 && responds) {
                    defaultResponse();
                    equal("ZCL response retires the queued report", call(0x30ef0, queue), 0);
                }
                if (call(0x32bcc) == 0) continue;
                buildRequest();
                int spacing = cycle == 0 ? 800 : 200;
                int expectedTime = 1 + sent * spacing;
                equal("application transmission time", ms, expectedTime);
                if (previousCounter >= 0) equal("new APS counter on application retry", counter, (previousCounter + 1) & 255);
                previousCounter = counter;
                networkResult(outgoing(false, 0), status);
                done(status, 0);
                sent++;
            }
            equal("report removed at deadline or on response", call(0x30ef0, queue), 0);
            int attemptsWithoutResponse = cycle == 0 ? 2 : 5;
            equal("application transmissions in window", sent, responds ? 1 : attemptsWithoutResponse);
        }
    }

    private int receiveOffAndQueueReport() throws Exception {
        initialize();
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(0x847b28, 1, 1); // Ready single-white engine, currently on.
        indicateTo(2, 0, 0x11, 0);
        equal("Off applied to the light engine", read(0x847b28, 1), 0);
        int regular = read(0x847f14, 4), priority = read(0x847fc0, 4);
        equal("no regular report queued", call(0x30ef0, regular), 0);
        equal("one priority report queued", call(0x30ef0, priority), 1);
        int report = call(0x30edc, priority);
        sequence = read(report + 4, 1);
        equal("priority report mode", read(report + 12, 1), 2);
        zclControl = 0x18;
        reportedOn = 0;
        return priority;
    }

    private void receivedOff() throws Exception {
        int priority = receiveOffAndQueueReport();
        write(CLOCK, 4, 16000);
        call(0x2b53c);
        equal("application retired priority report before NWK delivery", call(0x30ef0, priority), 0);
        buildRequest();
        networkResult(outgoing(false, 0), 0xe9);
        done(0xe9, 0);
        equal("report queue after failed NWK delivery", call(0x30ef0, priority), 0);
        for (int ms = 10; ms <= 1200; ms += 10) {
            write(CLOCK, 4, ms * 16000);
            call(0x2b53c);
            equal("no APS retransmission of the priority report", call(0x32a74, 3, BUFFER), 0);
            equal("no deferred send after the failed priority report", call(0x32bcc), 0);
        }
        equal("Off retained locally", read(0x847b28, 1), 0);
    }

    private void priorityReportWithoutEventStorage() throws Exception {
        int priority = receiveOffAndQueueReport();
        factoryEventBuffers = true;
        call(0x310b4);
        int[] allocated = new int[32];
        for (int i = 0; i < allocated.length; i++) {
            allocated[i] = call(0x310bc, 9);
            if (allocated[i] == 0) throw new IllegalStateException("missing event block " + i);
        }
        write(CLOCK, 4, 16000);
        callUntil(0x2b53c, 0x3cd78);
        int returnToSender = reg("lr");
        resumeUntil(returnToSender);
        equal("Off report encoder status when all blocks are held", reg("r0"), 0x89);
        resumeUntil(RETURN);
        equal("priority queue after encoder returns", call(0x30ef0, priority), 0);
        equal("no APS send posted", call(0x32bcc), 0);
        for (int pointer : allocated) equal("release event storage", call(0x311b0, pointer), 0);
        for (int ms = 10; ms <= 1200; ms += 10) {
            write(CLOCK, 4, ms * 16000);
            call(0x2b53c);
            equal("priority queue after capacity returns", call(0x30ef0, priority), 0);
            equal("deferred queue after capacity returns", call(0x32bcc), 0);
        }
        equal("light retains Off after local report failure", read(0x847b28, 1), 0);
    }

    private void undiscoveredRoute() throws Exception {
        initialize();
        write(0x847dde, 1, 0x10); // Discovery setting observed on both stock startup branches.
        write(0x847e66, 2, 0x1234);
        submit(true, PEER);
        callUntil(0x4f5e8, 0x51a18);
        int p = reg("r0");
        equal("real APS request permits route discovery", read(p + 13, 1), 1);
        resumeUntil(0x55c94);
        equal("route request for the report recipient", read(reg("r2") + 14, 2), PEER);
        resumeUntil(RETURN);
        for (int second = 1; second <= 10; second++) {
            write(CLOCK, 4, second * 16000000);
            if (second == 10) {
                callUntil(0x2b53c, 0x50b34);
                equal("NWK discovery failure", reg("r1"), 0xd0);
                equal("original handle", reg("r2"), handle);
                resumeUntil(RETURN);
            } else {
                call(0x2b53c);
                equal("APS waits for NWK", read(TX + 18, 1) >> 4, 2);
                equal("APS retry budget untouched", read(TX + 19, 1), 3);
            }
        }
        int confirm = event(0x4a414);
        call(0x4a414, confirm);
        done(0xd0, PEER);
    }

    private void deferredConfirmationCopy() throws Exception {
        initialize();
        factoryEventBuffers = true;
        call(0x310b4);
        byte[] confirm = new byte[18];
        confirm[0] = 0x45;
        confirm[1] = 0x23;
        confirm[10] = 1;
        confirm[17] = 0x41;
        cpu.writeMemory(toAddr(PAYLOAD), confirm);
        call(0x36b9c, PAYLOAD);
        int copy = event(0x2d9e8);
        cpu.writeMemory(toAddr(PAYLOAD), new byte[18]);
        for (int i = 0; i < confirm.length; i++)
            equal("deferred confirmation byte", read(copy + i, 1), confirm[i] & 255);
        callUntil(0x2d9e8, 0x311b0, copy);
        equal("dispatcher releases its copy", reg("r0"), copy);
        resumeUntil(RETURN);
    }

    @Override public void run() throws Exception {
        try {
            periodicTimerGuard();
            deferredConfirmationCopy();
            boundReportDelivery(0);
            boundReportDelivery(0xe9);
            addressMapChanges();
            resolveAddress(0);
            resolveAddress(8);
            responseAfterExpiry(false);
            responseAfterExpiry(true);
            responseCallbackSlots();
            unresolvedAddress(false);
            unresolvedAddress(true);
            undiscoveredRoute();
            receivedOff();
            priorityReportWithoutEventStorage();
            stockReports(0, false);
            stockReports(0, true);
            stockReports(0xe9, false);
            immediate(false, 0, 1);
            immediate(false, 0xe9, 1);
            immediate(false, 0x20, 1);
            immediate(true, 0xd1, 4);
            immediate(true, 0xe9, 4);
            immediate(true, 0xd0, 1);
            immediate(true, 0xf0, 1);
            waitForAck(false, 0);
            waitForAck(false, 900);
            waitForAck(true, 0);
            println("PASS factory APS delivery");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
