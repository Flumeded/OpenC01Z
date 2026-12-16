// Exercise factory ZDO device and parent announcements with synthetic network addresses.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZAnnouncements extends C01ZNetworkFlashFixture {
    private static final int COUNTDOWN = 0x84da19, CLOCK = 0x800740;
    private static final int LIST = 0x882000, ADDRESS_TABLE = 0x84b9c0;

    private boolean stockNv;
    @Override protected boolean useFactoryNvDriver() { return stockNv; }

    private void initialize() throws Exception {
        stockNv = false;
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        outboundFrame = null;
        write(0x847a64, 1, 0xfe); // Known ZDO transaction sequence.
    }

    private void destination(int cluster, int address, int length) {
        equal("ZDO source endpoint", reg("r0"), 0);
        equal("ZDO destination", read(reg("r1"), 2), address);
        equal("ZDO cluster", reg("r2"), cluster);
        equal("payload length", reg("r3"), length);
    }

    private void device(boolean factoryNew, boolean announceDirectly) throws Exception {
        initialize();
        write(0x847ddd, 1, factoryNew ? 1 : 0);
        write(0x847ddf, 1, factoryNew ? 0 : 0x70);
        write(0x847e1a, 2, 0x2345);
        write(0x847e0c, 4, 0x01020304);
        write(0x847e10, 4, 0x11223344);
        int capability = call(0x2da64);
        if (announceDirectly) callUntil(0x365b8, 0x2da80);
        else callUntil(0x36d78, 0x2da80, BUFFER);
        destination(0x13, 0xfffd, 12);
        int frame = read(reg("sp"), 4);
        equal("device sequence", read(frame, 1), 0xfe);
        equal("device short address", read(frame + 1, 2), 0x2345);
        equal("device extended address, low", read(frame + 3, 4), 0x01020304);
        equal("device extended address, high", read(frame + 7, 4), 0x11223344);
        equal("device capability", read(frame + 11, 1), capability);
        if (announceDirectly) {
            resumeUntil(RETURN);
            equal("local announcement wrapper status", reg("r0"), 0);
        }
    }

    private void children(int count) {
        // Interleave the two qualifying child relationships with a nonchild router.
        int total = count + 1;
        write(0x84965c, 4, LIST);
        for (int i = 0; i < total; i++) {
            int node = LIST + 0x40 * i;
            write(node + 4, 4, i + 1 == total ? 0 : node + 0x40);
            write(node + 0x1a, 2, i);
            write(node + 0x22, 1, i == 0 ? 0xa2 : i % 2 == 1 ? 0x94 : 0xd4);
            write(ADDRESS_TABLE + 20 * i, 4, 0x11220000 + i);
            write(ADDRESS_TABLE + 20 * i + 4, 4, 0x33445566);
        }
    }

    private int advanceToExpiry(int second) throws Exception {
        int delay = read(COUNTDOWN, 1);
        if (delay < 10 || delay > 19) throw new IllegalStateException("parent countdown " + delay);
        outboundFrame = null;
        for (int tick = 1; tick < delay; tick++) {
            write(CLOCK, 4, ++second * 16000000);
            call(0x2b53c);
            equal("seconds remaining", read(COUNTDOWN, 1), delay - tick);
            if (outboundFrame != null) throw new IllegalStateException("early announcement");
        }
        write(CLOCK, 4, ++second * 16000000);
        return second;
    }

    private void parents(int count) throws Exception {
        initialize();
        children(count);
        equal("eligible child count", call(0x53d30), count);
        call(0x36674); // Register the one-second stack callback.
        call(0x365c4);
        int second = 0, sent = 0, sequence = 0xfe;
        do {
            second = advanceToExpiry(second);
            if (count == 0) {
                call(0x2b53c);
                if (outboundFrame != null) throw new IllegalStateException("empty parent broadcast");
                break;
            }
            int batch = Math.min(10, count - sent);
            callUntil(0x2b53c, 0x2da80);
            destination(0x1f, 0xfffc, 2 + batch * 8);
            int frame = read(reg("sp"), 4);
            equal("parent sequence", read(frame, 1), sequence++ & 255);
            equal("children in frame", read(frame + 1, 1), batch);
            for (int i = 0; i < batch; i++) {
                equal("child low address", read(frame + 2 + 8 * i, 4), 0x11220001 + sent + i);
                equal("child high address", read(frame + 6 + 8 * i, 4), 0x33445566);
            }
            resumeUntil(RETURN);
            sent += batch;
            equal("children remaining", read(0x847a5e, 1), count - sent);
        } while (sent < count);
        equal("countdown disarmed", read(COUNTDOWN, 1), 0);
    }

    private void requestDispatch() throws Exception {
        initialize();
        String[] ids = {"NWK_ADDR_REQ_CLID", "IEEE_ADDR_REQ_CLID", "NODE_DESC_REQ_CLID", "POWER_DESC_REQ_CLID", "SIMPLE_DESC_REQ_CLID", "ACTIVE_EP_REQ_CLID",
            "MATCH_DESC_REQ_CLID", "COMPLEX_DESC_REQ_CLID", "USER_DESC_REQ_CLID", "DISCOVERY_CACHE_REQ_CLID", "DEVICE_ANNCE_CLID", "PARENT_ANNCE_CLID",
            "SYSTEM_SERVER_DISCOVERY_REQ_CLID", "END_DEVICE_BIND_REQ_CLID", "BIND_REQ_CLID", "UNBIND_REQ_CLID", "MGMT_LQI_REQ_CLID",
            "MGMT_RTG_REQ_CLID", "MGMT_BIND_REQ_CLID", "MGMT_LEAVE_REQ_CLID", "MGMT_PERMIT_JOINING_REQ_CLID", "MGMT_NWK_UPDATE_REQ_CLID"};
        var lines = new java.util.ArrayList<String>();
        lines.add("cluster\tsdk_cluster_name\trom_row\thandler");
        for (int i = 0; i < ids.length; i++) {
            int row = 0x5a388 + i * 8;
            int cluster = read(row, 2), handler = read(row + 4, 4);
            write(BUFFER + 8, 2, cluster);
            if (handler == 0) {
                equal("unhandled request", call(0x3a044, BUFFER), 0x84);
            } else {
                if (cluster == 0x34) {
                    callUntil(0x3a044, 0x234f8, BUFFER);
                    equal("leave pre-dispatch hook returns immediately", read(0x234f8, 2), 0x0770);
                    resumeUntil(0x3a088);
                } else callUntil(0x3a044, 0x3a088, BUFFER);
                equal("selected ZDO request handler", reg("r3"), handler);
                equal("original indication", reg("r0"), BUFFER);
            }
            lines.add(String.format("%04x\t%s\t%08x\t%08x", cluster, ids[i], row, handler & ~1));
        }
        java.nio.file.Files.write(java.nio.file.Path.of(getScriptArgs()[0]), lines);
    }

    private int indication(int cluster) throws Exception {
        int p = call(0x14c8);
        if (p == 0) throw new IllegalStateException("no indication buffer");
        write(p + 8, 2, cluster);
        write(p + 0xc, 4, BUFFER);
        write(p + 0x14, 2, 0x4567); // APS source short address.
        write(p + 0x1c, 2, 0x4567);
        write(BUFFER, 1, 0x43);
        return p;
    }

    private void descriptorResponse(int cluster, int endpoint, int status, int length) throws Exception {
        int p = indication(cluster);
        write(p + 2, 2, 0x2345);
        write(p + 10, 2, cluster == 4 ? 4 : 3);
        write(BUFFER + 1, 2, 0x2345);
        write(BUFFER + 3, 1, endpoint);
        if (status == 0) {
            int encoder = cluster == 2 ? 0x36a90 : cluster == 3 ? 0x36aa0 : 0x369f4;
            callUntil(0x3a044, encoder, p);
            resumeUntil(0x2da80);
        } else {
            callUntil(0x3a044, 0x2da80, p);
        }
        destination(0x8000 | cluster, 0x4567, length);
        int frame = read(reg("sp"), 4);
        equal("transaction sequence", read(frame, 1), 0x43);
        equal("descriptor status", read(frame + 1, 1), status);
        equal("address of interest", read(frame + 2, 2), 0x2345);
        if (cluster == 2) {
            equal("router logical type", read(frame + 4, 1) & 7, 1);
            equal("MAC capabilities", read(frame + 6, 1), 0x8e);
            equal("manufacturer", read(frame + 7, 2), 0x1141);
            equal("stack compliance revision", read(frame + 12, 2) >>> 9, 21);
        } else if (cluster == 4) {
            equal("simple descriptor length", read(frame + 4, 1), length - 5);
            if (status == 0) {
                equal("endpoint", read(frame + 5, 1), endpoint);
                equal("profile", read(frame + 6, 2), endpoint == 1 ? 0x0104 : 0xa1e0);
                equal("device", read(frame + 8, 2), endpoint == 1 ? 0x0101 : 0x0061);
                int inputs = read(frame + 11, 1);
                equal("input cluster count", inputs, endpoint == 1 ? 9 : 0);
                equal("output cluster count", read(frame + 12 + 2 * inputs, 1), endpoint == 1 ? 2 : 1);
            }
        }
        resumeUntil(RETURN);
    }

    private byte[] deviceRequest(int entry, int cluster, int... data) throws Exception {
        int input = BUFFER + 256, seqOut = input + 48;
        int seq = read(0x847a64, 1);
        for (int i = 0; i < data.length; i++) write(input + i, 1, data[i]);
        callUntil(entry, 0x2da80, 0x2345, input, seqOut, 0);
        equal("originating endpoint", reg("r0"), 0);
        equal("queried device", read(reg("r1"), 2), 0x2345);
        equal("device request cluster", reg("r2"), cluster);
        resumeUntil(RETURN);
        equal("transaction ID returned to caller", read(seqOut, 1), seq);
        equal("transaction ID carried by request", outboundFrame[0] & 255, seq);
        return outboundFrame;
    }

    private void roundTripDescriptor(int entry, int id, int endpoint, int length) throws Exception {
        int[] args = id == 4 ? new int[]{0x45, 0x23, endpoint} : new int[]{0x45, 0x23};
        byte[] request = deviceRequest(entry, id, args);
        equal("request length", request.length, 1 + args.length);
        for (int i = 0; i < args.length; i++) equal("descriptor request bytes", request[i + 1] & 255, args[i]);
        int message = indication(id);
        write(message, 1, 2);
        write(message + 2, 2, 0x2345);
        write(message + 10, 2, request.length);
        cpu.writeMemory(toAddr(BUFFER), request);
        callUntil(0x3a120, 0x2da80, message);
        destination(0x8000 + id, 0x4567, length);
        resumeUntil(RETURN);
        equal("echoed transaction", outboundFrame[0] & 255, request[0] & 255);
        equal("descriptor status", outboundFrame[1] & 255, 0);
        if (id == 4) equal("replied endpoint", outboundFrame[5] & 255, endpoint);
        else equal("router type", outboundFrame[4] & 7, 1);
    }

    private void matchEndpoint(int profile, int[] inputs, int[] outputs, int expectedEndpoint) throws Exception {
        int[] args = new int[6 + 2 * (inputs.length + outputs.length)];
        args[0] = 0x45;
        args[1] = 0x23;
        args[2] = profile & 255;
        args[3] = profile >>> 8;
        args[4] = inputs.length;
        args[5] = outputs.length;
        int cursor = 6;
        for (int[] clusters : new int[][]{inputs, outputs})
            for (int cluster : clusters) {
                args[cursor++] = cluster & 255;
                args[cursor++] = cluster >>> 8;
            }
        byte[] request = deviceRequest(0x3627c, 6, args);
        equal("match request length", request.length, args.length + 1);
        equal("wire input count", request[5] & 255, inputs.length);
        equal("wire output count follows input list", request[6 + 2 * inputs.length] & 255, outputs.length);
        int message = indication(6);
        write(message, 1, 2);
        write(message + 2, 2, 0x2345);
        write(message + 10, 2, request.length);
        cpu.writeMemory(toAddr(BUFFER), request);
        callUntil(0x3a120, 0x2da80, message);
        destination(0x8006, 0x4567, expectedEndpoint == 0 ? 5 : 6);
        resumeUntil(RETURN);
        equal("match response sequence", outboundFrame[0] & 255, request[0] & 255);
        equal("match response status", outboundFrame[1] & 255, 0);
        equal("number of matching endpoints", outboundFrame[4] & 255, expectedEndpoint == 0 ? 0 : 1);
        if (expectedEndpoint != 0) equal("matching endpoint", outboundFrame[5] & 255, expectedEndpoint);
    }

    private void clientInterview() throws Exception {
        initialize();
        startup("c", 0);
        call(0x1fc3c);
        write(0x847e66, 2, 0x2345);
        write(0x847e1a, 2, 0x2345);
        roundTripDescriptor(0x362f4, 2, 0, 17);
        roundTripDescriptor(0x362c0, 4, 1, 35);
        roundTripDescriptor(0x362c0, 4, 242, 15);
        matchEndpoint(0x0104, new int[]{6, 8}, new int[]{0x19}, 1);
        matchEndpoint(0xa1e0, new int[]{}, new int[]{0x21}, 242);
        matchEndpoint(0xa1e0, new int[]{}, new int[]{0x19}, 0);
    }

    private static final int BDB = 0x8478f8, NETWORK = 0x847e00;

    private void coordinatorCheckStart(boolean factoryNew) throws Exception {
        initialize();
        write(0x847ddd, 1, factoryNew ? 1 : 4);
        write(BDB + 0x27, 1, 3);
        equal("factory coordinator check enabled", read(NETWORK + 0xbc, 1), 0);
        call(0x30930, 6);
        write(CLOCK, 4, 999 * 16000);
        call(0x2b53c);
        if (outboundFrame != null) throw new IllegalStateException("early coordinator probe");
        write(CLOCK, 4, 16000000);
        if (factoryNew) {
            call(0x2b53c);
            if (outboundFrame != null) throw new IllegalStateException("factory-new probe");
            equal("no retry timer on factory-new device", read(BDB + 8, 4), 0);
        } else {
            checkCoordinatorRequest(0xfe);
            equal("configured retry count", read(NETWORK + 0xbb, 1), 3);
        }
    }

    private void checkCoordinatorRequest(int sequence) throws Exception {
        callUntil(0x2b53c, 0x2da80);
        destination(2, 0, 3);
        int frame = read(reg("sp"), 4);
        equal("probe transaction", read(frame, 1), sequence);
        equal("queried coordinator address", read(frame + 1, 2), 0);
        resumeUntil(RETURN);
    }

    private void unansweredCoordinator() throws Exception {
        coordinatorCheckStart(false);
        for (int attempt = 1; attempt <= 3; attempt++) {
            write(CLOCK, 4, (1 + 5 * attempt) * 16000000);
            checkCoordinatorRequest((0xfe + attempt) & 255);
            equal("probe retry count", read(NETWORK + 0xba, 1), attempt);
        }
        write(CLOCK, 4, 21 * 16000000);
        callUntil(0x2b53c, 0x36478);
        int req = reg("r0");
        equal("leave own extended address", read(req, 4), read(NETWORK + 0xc, 4));
        equal("leave own extended address high", read(req + 4, 4), read(NETWORK + 0x10, 4));
        equal("both leave options clear", read(req + 8, 2), 0);
        resumeUntil(RETURN);
        equal("queued leave latched", read(BDB + 0x2b, 1) & 4, 4);
        write(CLOCK, 4, 24 * 16000000);
        call(0x2b53c);
        equal("follow-up retry callback ran", read(NETWORK + 0xba, 1), 5);
        write(0x847ddd, 1, 0);
        write(CLOCK, 4, 27 * 16000000);
        call(0x2b53c);
        equal("retry timer retired", read(BDB + 8, 4), 0);
        equal("completion status after leaving", read(BDB + 0x28, 1), 10);
    }

    private void expeditedCoordinatorTimeout() throws Exception {
        initialize();
        equal("no coordinator timeout to expedite", call(0x30c24), 0);
        coordinatorCheckStart(false);
        callUntil(0x23f88, 0x30c24);
        resumeUntil(0x36478);
        equal("watchdog exhausted retry budget", read(NETWORK + 0xba, 1), 4);
        resumeUntil(RETURN);
        equal("leave queued without three more probes", read(BDB + 0x2b, 1) & 4, 4);
        equal("only initial probe consumed a sequence", read(0x847a64, 1), 0xff);
    }

    private void coordinatorResponse(int status, int revision) throws Exception {
        coordinatorCheckStart(false);
        int message = indication(0x8002);
        write(message + 0x14, 2, 0);
        write(message + 10, 2, status == 0 ? 17 : 4);
        write(BUFFER, 1, 0xfe);
        write(BUFFER + 1, 1, status);
        write(BUFFER + 2, 2, 0);
        write(BUFFER + 12, 2, revision << 9);
        callUntil(0x3a120, 0x47b18, message);
        if (status == 0 && revision == 21) {
            resumeUntil(0x4cc3c);
            equal("Trust Center link key requested", reg("r0"), 4);
            resumeUntil(0x47b48);
            equal("key request unavailable in fixture", reg("r0"), 0xa3);
        }
        resumeUntil(RETURN);
        if (status == 0) {
            equal("coordinator reply cancels retry timer", read(BDB + 8, 4), 0);
            equal("coordinator check succeeded", read(NETWORK + 0xb6, 1), 1);
            write(CLOCK, 4, 6 * 16000000);
            outboundFrame = null;
            call(0x2b53c);
            if (outboundFrame != null) throw new IllegalStateException("retry after success");
        } else {
            write(CLOCK, 4, 6 * 16000000);
            checkCoordinatorRequest(0xff);
        }
    }

    private void powerDescriptorReply(int expected) throws Exception {
        descriptorResponse(3, 0, 0, 6);
        equal("advertised power descriptor", (outboundFrame[4] & 255) | ((outboundFrame[5] & 255) << 8), expected);
    }

    private void descriptors() throws Exception {
        initialize();
        startup("c", 0);
        call(0x1fc3c);
        write(0x847e66, 2, 0x2345);
        descriptorResponse(2, 0, 0, 17);
        powerDescriptorReply(0xc110);
        int power = BUFFER + 0x120;
        write(power, 2, 0x4221);
        call(0x366f0, power);
        write(power, 2, 0xffff);
        powerDescriptorReply(0x4221);
        descriptorResponse(4, 1, 0, 35);
        descriptorResponse(4, 242, 0, 15);
        descriptorResponse(4, 2, 0x83, 5);
        descriptorResponse(4, 0, 0x82, 5);

        int copy = BUFFER + 0x100;
        equal("factory logical type", call(0x2da70), 1);
        equal("factory MAC capabilities", call(0x2da64), 0x8e);
        equal("factory compliance revision", call(0x2da58), 21);
        call(0x36a90, copy);
        write(copy, 1, 0xe2);
        write(copy + 2, 1, 0x80);
        write(copy + 8, 2, (23 << 9) | 0x101);
        call(0x36704, copy);
        call(0x2da48, 0x1234);
        call(0x36a90, copy);
        equal("masked logical type", call(0x2da70), 2);
        equal("changed MAC capabilities", call(0x2da64), 0x80);
        equal("revision excludes low server-mask bits", call(0x2da58), 23);
        equal("updated manufacturer", read(copy + 3, 2), 0x1234);
        int table = call(0x36ab0);
        for (int i = 0; i < 2; i++) {
            int id = i == 0 ? 1 : 242;
            equal("indexed endpoint ID", call(0x36acc, i), id);
            equal("registration table row", read(table + 16 * i + 12, 1), id);
            equal("index for endpoint", call(0x36840, id), i);
        }
        equal("matching profile and endpoint", call(0x3695c, 0x0104, 1), 0);
        equal("mismatched profile and endpoint", call(0x3695c, 0x0104, 242), 0x89);
        equal("wildcard endpoint", call(0x3695c, 0xa1e0, 255), 0);
        equal("wildcard profile", call(0x3695c, 0xffff, 242), 0);
        equal("remove unknown endpoint", call(0x36718, 2), 0);
        equal("remove light endpoint", call(0x36718, 1), 1);
        equal("removed endpoint absent", call(0x36840, 1), 255);
        equal("remaining endpoint moved to first row", call(0x36840, 242), 0);
        equal("remaining registrations", call(0x36ac0), 1);

        // Fill the unused rows so that clearing every row is observable.
        for (int i = 16; i < 256; i++) write(table + i, 1, 0x5a);
        int before = read(table - 1, 1), after = read(table + 256, 1);
        call(0x366dc);
        for (int i = 0; i < 256; i++) equal("cleared endpoint table byte", read(table + i, 1), 0);
        equal("byte preceding endpoint table", read(table - 1, 1), before);
        equal("byte following endpoint table", read(table + 256, 1), after);
        equal("separate registration count retained", call(0x36ac0), 1);
        equal("proxy no longer found", call(0x36840, 242), 0xff);
    }

    private void receiveDevice() throws Exception {
        initialize();
        int p = indication(0x13);
        write(BUFFER + 1, 2, 0x4567);
        write(BUFFER + 3, 4, 0x55667788);
        write(BUFFER + 7, 4, 0x11223344);
        write(BUFFER + 11, 1, 0x8e);
        int table = 0x84c3b8;
        write(0x84348a, 1, 3);
        write(table, 4, 0x22224567); // Destination announced.
        write(table + 8, 4, 0x45671111); // Next hop announced.
        write(table + 16, 4, 0x33331111);
        call(0x3a120, p);
        equal("cleared destination route", read(table, 4), 0xfffefffe);
        equal("cleared next-hop route", read(table + 8, 4), 0xfffefffe);
        equal("preserved independent route", read(table + 16, 4), 0x33331111);
        equal("released announce indication", read(p + 0xc3, 1) & 1, 0);
    }

    private void receiveParent(boolean overlap) throws Exception {
        initialize();
        startup("c", 0); // Initialize the fixture system heap for the deferred response.
        children(2);
        int p = indication(0x1f);
        write(BUFFER + 1, 1, 2);
        write(BUFFER + 2, 4, overlap ? 0x11220002 : 0xdead1234);
        write(BUFFER + 6, 4, 0x33445566);
        write(BUFFER + 10, 4, 0x11220008);
        write(BUFFER + 14, 4, 0x33445566);
        callUntil(0x3a120, 0x2b3cc, p);
        equal("parent response callback", reg("r0"), 0x3845d);
        equal("deferred original indication", reg("r1"), p);
        int delay = reg("r2");
        if (delay < 1000000 || delay > 2550000 || delay % 50000 != 0)
            throw new IllegalStateException("response delay " + delay);
        resumeUntil(RETURN);
        int due = read(CLOCK, 4) + delay * 16;
        write(CLOCK, 4, due - 1);
        call(0x2b53c);
        equal("holding indication until deadline", read(p + 0xc3, 1) & 1, 1);
        if (outboundFrame != null) throw new IllegalStateException("premature parent response");
        write(CLOCK, 4, due);
        if (overlap) {
            callUntil(0x2b53c, 0x2da80);
            destination(0x801f, 0x4567, 11);
            int frame = read(reg("sp"), 4);
            equal("response sequence", read(frame, 1), 0x43);
            equal("response success", read(frame + 1, 1), 0);
            equal("one overlapping child", read(frame + 2, 1), 1);
            equal("matching low address", read(frame + 3, 4), 0x11220002);
            equal("matching high address", read(frame + 7, 4), 0x33445566);
            resumeUntil(RETURN);
        } else {
            call(0x2b53c);
            if (outboundFrame != null) throw new IllegalStateException("unexpected response without overlap");
        }
        equal("released parent indication", read(p + 0xc3, 1) & 1, 0);
        if (overlap) acceptParentResponse(outboundFrame);
    }

    private void acceptParentResponse(byte[] reply) throws Exception {
        initialize();
        stockNv = true;
        initializeErasedNetworkFlash();
        call(0x4f9d0);
        call(0x53b58);
        int ieee = BUFFER + 48, slot = BUFFER + 56, row = BUFFER + 64;
        for (int child = 1; child <= 2; child++) {
            write(ieee, 4, 0x11220000 + child);
            write(ieee + 4, 4, 0x33445566);
            equal("map announced child", call(0x4fda0, 0x1200 + child, ieee, slot), 0);
            write(row + 0x1a, 2, read(slot, 2));
            write(row + 0x22, 1, 0x14);
            write(row + 0x26, 1, 120);
            if (call(0x545a4, row, 0) == 0) throw new IllegalStateException("missing child");
        }
        equal("two neighbors before parent response", read(0x849661, 1), 2);
        int p = indication(0x801f);
        write(p + 10, 2, reply.length);
        cpu.writeMemory(toAddr(BUFFER), reply);
        callUntil(0x3a08c, 0x38934, p);
        resumeUntil(0x50200);
        equal("matched child's network address", read(reg("r0"), 2), 0x1202);
        resumeUntil(RETURN);
        equal("one neighbor after reconciliation", read(0x849661, 1), 1);
        equal("matched child gone", call(0x54154, ieee), 0);
        write(ieee, 4, 0x11220001);
        if (call(0x54154, ieee) == 0) throw new IllegalStateException("unlisted child missing");
    }

    private void unsupportedDescriptor() throws Exception {
        initialize();
        for (int cluster : new int[]{0x0010, 0x0039}) {
            int request = indication(cluster);
            write(BUFFER + 1, 2, 0x2345);
            write(request + 10, 2, 3);
            if (cluster == 0x0010) {
                call(0x3a120, request);
                equal("empty legacy descriptor handler releases frame", read(request + 0xc3, 1) & 1, 0);
                if (outboundFrame != null) throw new IllegalStateException("unexpected legacy response");
            } else {
                callUntil(0x3a120, 0x391b0, request);
                resumeUntil(0x2da80);
                destination(0x8039, 0x4567, 2);
                int frame = read(reg("sp"), 4);
                equal("unsupported response sequence and status", read(frame, 2), 0x8443);
                resumeUntil(RETURN);
                equal("out-of-table request released", read(request + 0xc3, 1) & 1, 0);
            }
        }
    }

    private void energyScan(int count) throws Exception {
        initialize();
        int p = indication(0x38), mask = (1 << 11) | (1 << 20);
        write(BUFFER + 1, 4, mask);
        write(BUFFER + 5, 1, 3);
        write(BUFFER + 6, 1, count);
        write(p + 10, 2, 7);
        callUntil(0x3a044, 0x2b3cc, p);
        equal("energy scan timer", reg("r0"), 0x37099);
        equal("timer uses original buffer", reg("r1"), p);
        int delay = reg("r2");
        equal("energy scan delay in microseconds", delay, 200000);
        resumeUntil(RETURN);
        write(CLOCK, 4, delay * 16);
        callUntil(0x2b53c, 0x37098);
        resumeUntil(RETURN);
        equal("remaining scan count", read(0x84da51, 1), Math.max(0, count - 1));
        call(0x4f5e8);
        if (call(0x32a74, 2, BUFFER) == 0) throw new IllegalStateException("no MAC scan posted");
        equal("original packet reused", read(BUFFER + 4, 4), p);
        equal("MAC scan primitive", read(p + 0xc0, 1), 0x55);
        equal("requested channel mask", read(p, 4), mask);
        equal("energy-detect scan type", read(p + 4, 1), 0);
        equal("requested duration", read(p + 5, 1), 3);

        // Run the successful scan with synthetic RSSI. Inject the unsuccessful MAC confirmation separately.
        int status = count == 0 ? 0xea : 0, samples = count == 0 ? 0 : 2;
        if (samples == 0) {
            write(p, 1, status);
            write(p + 1, 1, 0);
            write(p + 3, 1, 0);
            equal("failed MAC scan queued", call(0x32c14, 1, 0x56, p), 0);
        } else {
            call(0x2b158, 0, 0x2f541); // Factory radio startup registers the energy sampler here.
            call(0x4539c, 15);
            write(0x800441, 1, 50); // -60 dBm on the first channel.
            call(0x46d68, p);
            int timer = read(0x84d68f, 4);
            equal("first requested channel", call(0x2f600), 11);
            call(0x2b53c);
            write(CLOCK, 4, read(timer + 4, 4));
            callUntil(0x2b53c, 0x4539c);
            equal("second requested channel", reg("r0"), 20);
            write(0x800441, 1, 70); // -40 dBm from the second retune onward.
            resumeUntil(RETURN);
            call(0x2b53c);
            for (int i = 0; i < 2; i++) {
                write(CLOCK, 4, read(timer + 4, 4));
                call(0x2b53c);
            }
            equal("home channel after energy scan", call(0x2f600), 15);
            equal("measured energy sample count", read(p + 3, 1), samples);
            equal("measured energy values", read(p + 8, 2), 0xa875);
        }
        write(0x847e6a, 2, 0x1234);
        write(0x847e6c, 2, 0x0123);
        call(0x4f5e8);
        callUntil(0x32be8, 0x370f4);
        equal("scan completion buffer", reg("r0"), p);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x39910);
        resumeUntil(0x2da80);
        destination(0x8038, 0x4567, 11 + samples);
        int frame = read(reg("sp"), 4);
        equal("management transaction sequence", read(frame, 1), 0x43);
        equal("scan status", read(frame + 1, 1), status);
        equal("requested channel mask echoed", read(frame + 2, 4), mask);
        equal("transmission counter in response", read(frame + 6, 2), 0x1234);
        equal("failure counter in response", read(frame + 8, 2), 0x0123);
        equal("energy sample count", read(frame + 10, 1), samples);
        if (samples != 0) equal("energy samples in order", read(frame + 11, 2), 0xa875);
        resumeUntil(RETURN);
        equal("reported counters retained", read(0x847e6a, 4), 0x01231234);
        call(0x370f4, p);
        equal("duplicate completion posts no notification", call(0x32bcc), 0);
    }

    private enum QueryTarget { SELF, UNKNOWN, CHILD, ROUTER }

    private void addressRequest(int cluster, QueryTarget target, boolean broadcast, boolean extended) throws Exception {
        initialize();
        startup("c", 0);
        call(0x4f9d0);
        int shortAddress = 0x2345, ieeeLow = 0x12345678, ieeeHigh = 0x02000001;
        write(0x847e0c, 4, ieeeLow);
        write(0x847e10, 4, ieeeHigh);
        write(0x847e1a, 2, shortAddress);
        write(0x847e66, 2, shortAddress);
        equal("record local address pair", call(0x4fda0, shortAddress, 0x847e0c, BUFFER + 0x180), 0);
        int p = indication(cluster);
        write(p + 2, 2, broadcast ? 0xfffc : shortAddress);
        write(p + 10, 2, cluster == 0 ? 11 : 5);
        boolean self = target == QueryTarget.SELF;
        boolean canAnswer = self || target == QueryTarget.CHILD;
        int requestedShort = self ? shortAddress : 0x5678;
        int requestedLow = self ? ieeeLow : 0x44556677;
        if (target == QueryTarget.CHILD || target == QueryTarget.ROUTER) {
            int neighborIeee = BUFFER + 0x190, slot = BUFFER + 0x180;
            write(neighborIeee, 4, requestedLow);
            write(neighborIeee + 4, 4, ieeeHigh);
            equal("record neighbor address", call(0x4fda0, requestedShort, neighborIeee, slot), 0);
            write(0x84965c, 4, LIST);
            write(LIST + 0x1a, 2, read(slot, 2));
            write(LIST + 0x22, 1, target == QueryTarget.CHILD ? 0x94 : 0xa2);
            equal("find active neighbor by IEEE", call(0x54154, neighborIeee), LIST);
            equal("self absent from neighbor list", call(0x54154, 0x847e0c), 0);
        }
        if (cluster == 0) {
            write(BUFFER + 1, 4, requestedLow);
            write(BUFFER + 5, 4, ieeeHigh);
            write(BUFFER + 9, 2, extended ? 1 : 0);
        } else {
            write(BUFFER + 1, 2, requestedShort);
            write(BUFFER + 3, 2, extended ? 1 : 0);
        }
        callUntil(0x3a120, 0x2b3cc, p);
        equal("address request timer handler", reg("r0"), cluster == 0 ? 0x381b1 : 0x37f3d);
        equal("retained address request", reg("r1"), p);
        equal("response delay in microseconds", reg("r2"), 200000);
        resumeUntil(RETURN);
        int due = read(CLOCK, 4) + 3200000;
        write(CLOCK, 4, due - 1);
        call(0x2b53c);
        equal("waiting for reply deadline", read(p + 0xc3, 1) & 1, 1);
        if (outboundFrame != null) throw new IllegalStateException("early address response");
        write(CLOCK, 4, due);
        if (!canAnswer && broadcast) {
            call(0x2b53c);
            if (outboundFrame != null) throw new IllegalStateException("unexpected broadcast reply");
        } else {
            callUntil(0x2b53c, 0x2da80);
            destination(0x8000 | cluster, 0x4567, extended ? 13 : 12);
            int frame = read(reg("sp"), 4);
            equal("original sequence", read(frame, 1), 0x43);
            equal("address query status", read(frame + 1, 1), canAnswer ? 0 : 0x81);
            if (canAnswer) {
                equal("reported IEEE low", read(frame + 2, 4), requestedLow);
                equal("reported IEEE high", read(frame + 6, 4), ieeeHigh);
                equal("reported short address", read(frame + 10, 2), requestedShort);
                if (extended) equal("zero associated children", read(frame + 12, 1), 0);
            }
            resumeUntil(RETURN);
        }
        equal("released address request", read(p + 0xc3, 1) & 1, 0);
    }

    private void managementReads() throws Exception {
        initialize();
        write(0x847e5c, 4, 0x10203040);
        write(0x847e60, 4, 0x55667788);
        write(0x849661, 1, 3); // Three active neighbors spread across four slots.
        write(0x84347c, 1, 4);
        int[] slots = {0, 2, 3};
        for (int i = 0; i < slots.length; i++) {
            int node = 0x849664 + slots[i] * 0x28;
            write(node + 0x1a, 2, i);
            write(node + 0x22, 1, 0xa3); // Router, receiver on, sibling.
            write(node + 0x24, 1, i + 1);
            write(node + 0x26, 1, 123 - i);
            write(ADDRESS_TABLE + 20 * i, 4, 0x11000000 + i);
            write(ADDRESS_TABLE + 20 * i + 4, 4, 0x22334455);
            write(ADDRESS_TABLE + 20 * i + 8, 2, 0x4560 + i);
        }
        for (int start : new int[]{0, 1, 2, 3, 4}) {
            int p = indication(0x31);
            write(BUFFER + 1, 1, start);
            int count = Math.min(2, Math.max(0, slots.length - start));
            callUntil(0x3a120, 0x2da80, p);
            destination(0x8031, 0x4567, 5 + 22 * count);
            int frame = read(reg("sp"), 4);
            equal("reply sequence and success", read(frame, 2), 0x43);
            equal("reported active neighbors", read(frame + 2, 1), slots.length);
            equal("requested start", read(frame + 3, 1), start);
            equal("entries on page", read(frame + 4, 1), count);
            for (int i = 0; i < count; i++) {
                int row = frame + 5 + 22 * i, index = start + i;
                equal("network extended PAN, low", read(row, 4), 0x10203040);
                equal("network extended PAN, high", read(row + 4, 4), 0x55667788);
                equal("neighbor extended address, low", read(row + 8, 4), 0x11000000 + index);
                equal("neighbor extended address, high", read(row + 12, 4), 0x22334455);
                equal("neighbor short address", read(row + 16, 2), 0x4560 + index);
                equal("sibling router with receiver on", read(row + 18, 1), 0x25);
                equal("permit joining unknown", read(row + 19, 1), 2);
                equal("neighbor depth", read(row + 20, 1), 1 + index);
                equal("neighbor LQI", read(row + 21, 1), 123 - index);
            }
            resumeUntil(RETURN);
            equal("released LQI request", read(p + 0xc3, 1) & 1, 0);
        }
        int p = indication(0x32);
        outboundFrame = null;
        call(0x3a120, p);
        equal("released routing-table request", read(p + 0xc3, 1) & 1, 0);
        if (outboundFrame != null) throw new IllegalStateException("unexpected routing-table reply");
    }

    @Override public void run() throws Exception {
        try {
            requestDispatch();
            descriptors();
            clientInterview();
            coordinatorCheckStart(true);
            unansweredCoordinator();
            expeditedCoordinatorTimeout();
            coordinatorResponse(0, 20);
            coordinatorResponse(0, 21);
            coordinatorResponse(0x83, 0);
            managementReads();
            unsupportedDescriptor();
            energyScan(0);
            energyScan(3);
            for (int cluster : new int[]{0, 1}) {
                addressRequest(cluster, QueryTarget.SELF, true, false);
                addressRequest(cluster, QueryTarget.SELF, false, true);
                addressRequest(cluster, QueryTarget.UNKNOWN, false, false);
                addressRequest(cluster, QueryTarget.UNKNOWN, true, false);
                addressRequest(cluster, QueryTarget.CHILD, true, false);
                addressRequest(cluster, QueryTarget.ROUTER, true, false);
            }
            receiveDevice();
            receiveParent(false);
            receiveParent(true);
            device(true, false);
            device(false, false);
            device(false, true);
            for (int count : new int[]{0, 1, 10, 11, 21}) parents(count);
            println("PASS factory announcements");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
