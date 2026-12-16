// Replay ordinary MAC buffering for a polling child, with a synthetic clock and no radio.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZIndirectData extends C01ZEndpointFixture {
    private static final int LIST = 0x847970, GET_COUNT = 0x32c74, CLOCK = 0x800740;
    private static final int CHILD = 0x1234, OTHER = 0x2345, LONG_HIGH = 0x11223344;
    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x32618);
        // Copy the same factory MAC defaults as 0x453BC, leaving physical radio setup out.
        call(0x2d05c, 0x847e00, 0x5a0a8, 0x4c);
        equal("persistence setting", read(0x847e1e, 2), 500);
        equal("queue capacity", read(0x843488, 1), 6);
        write(0x847974, 4, 0x849a74); // TX ring assigned at 0x47128.
        write(0x847980, 1, 1); // Hold the radio consumer while inspecting its TX ring.
    }
    private int message() throws Exception {
        int p = call(0x14c8);
        if (p == 0) throw new IllegalStateException("no Zigbee buffer");
        return p;
    }
    private int enqueue(int mode, int low, int high, int handle) throws Exception {
        return submit(mode, low, high, handle, 4);
    }
    private int submit(int mode, int low, int high, int handle, int options) throws Exception {
        int p = message(), frame = p + 0x70;
        write(p + 8, 1, 2);
        write(p + 19, 1, mode);
        write(p + 11, 4, low);
        write(p + 15, 4, high);
        write(p + 20, 1, 2);
        write(p + 21, 4, frame);
        write(p + 25, 1, handle);
        write(p + 26, 1, options);
        call(0x45fac, p);
        return p;
    }
    private int count(int mode, int low, int high) throws Exception {
        write(BUFFER, 4, low);
        write(BUFFER + 4, 4, high);
        return call(GET_COUNT, mode, BUFFER);
    }
    private void confirm(int p, int status) throws Exception {
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("no MAC confirmation");
        equal("confirmed buffer", read(BUFFER + 4, 4), p);
        equal("MCPS-DATA.confirm", read(p + 0xc0, 1), 0x41);
        equal("reported transmit status", read(p + 9, 1), status);
    }
    private void directDelivery() throws Exception {
        initialize();
        int p = submit(2, CHILD, 0, 1, 0);
        equal("direct frame goes straight to the radio ring", read(0x849a74 + 4, 4), p);
        equal("no pending node for direct frame", read(0x849a74 + 12, 4), 0);
        equal("no pending record for the destination", count(2, CHILD, 0), 0);
    }
    private void capacity() throws Exception {
        initialize();
        enqueue(3, CHILD, LONG_HIGH, 1);
        enqueue(3, CHILD, LONG_HIGH + 1, 2);
        enqueue(2, OTHER, 0, 3);
        for (int i = 0; i < 3; i++) enqueue(2, CHILD, 0, 4 + i);
        equal("short-address count", count(2, CHILD, 0), 3);
        equal("extended match is eight bytes", count(3, CHILD, LONG_HIGH), 1);
        equal("unknown extended address", count(3, CHILD, 0), 0);
        int rejected = enqueue(2, CHILD, 0, 7);
        equal("list still full", call(0x2cf84, LIST), 6);
        confirm(rejected, 0xf1);
    }
    private void expiry() throws Exception {
        initialize();
        int first = enqueue(2, CHILD, 0, 1);
        int second = enqueue(2, OTHER, 0, 2);
        int head = read(LIST, 4), tail = read(head, 4);
        equal("first countdown", read(head + 17, 1), 7);
        equal("extra countdown initially zero", read(head + 18, 1), 0);
        call(0x36674); // Start the stock one-second maintenance table.
        for (int i = 1; i <= 7; i++) {
            tick(i);
            equal("first message ages", read(head + 17, 1), 7 - i);
            equal("second message ages", read(tail + 17, 1), 7 - i);
        }
        equal("both retained after seven services", call(0x2cf84, LIST), 2);
        tick(8);
        confirm(first, 0xf0);
        equal("only first expired at service eight", read(LIST, 4), tail);
        tick(9);
        confirm(second, 0xf0);
        equal("empty after service nine", read(LIST, 4), 0);
    }
    private void localDisassociationConfirm() throws Exception {
        initialize();
        for (int status : new int[]{0, 0xe9}) {
            int p = message();
            write(p + 0xc1, 1, 0xe2);
            write(p + 0xb, 1, 0xff);
            callUntil(0x454a8, 0x45890, p, status);
            resumeUntil(RETURN);
            if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing local confirmation");
            equal("original request buffer", read(BUFFER + 4, 4), p);
            equal("disassociation confirmation primitive", read(p + 0xc0, 1), 0x4a);
            equal("local completion status", read(p + 0xb, 1), status);
            call(0x32698, p);
        }
    }

    private void commandDispatch() throws Exception {
        initialize();
        int p = message(), command = p + 0x70;
        write(p + 4, 4, command);
        int[][] entries = {
            {1, 0x46750}, {7, 0x46870}, {2, 0x467c4}, {3, 0x459a4},
            {4, 0x467bc}, {6, 0x46728}, {8, 0x4667c}
        };
        for (int[] entry : entries) {
            write(command, 1, entry[0]);
            callUntil(0x468a0, 0x46930, p, BUFFER, 0);
            equal("MAC command handler", reg("r3"), entry[1] | 1);
            equal("same command buffer", reg("r0"), p);
        }
        write(command, 1, 5); // PAN ID conflict has no row in the factory table.
        call(0x468a0, p, BUFFER, 0);
        equal("unhandled command released", read(p + 0xc3, 1) & 1, 0);
        p = message();
        write(p + 4, 4, command);
        write(0x84d679, 1, 5);
        write(command, 1, 2);
        callUntil(0x468a0, 0x46930, p, BUFFER, 0);
        equal("association response permitted in state five", reg("r3"), 0x467c5);
        write(command, 1, 4);
        call(0x468a0, p, BUFFER, 0);
        equal("poll released in state five", read(p + 0xc3, 1) & 1, 0);
    }
    private int poll(int mode, int low, int high) throws Exception {
        int p = message();
        write(p + 10, 4, low);
        write(p + 14, 4, high);
        write(p + 18, 1, mode);
        write(p + 4, 4, p + 0x70);
        write(p + 0x70, 1, 4); // MAC Data Request.
        call(0x468a0, p, BUFFER, 0);
        return p;
    }
    private int deliverPoll(int expectedPacket, int position) throws Exception {
        write(BUFFER, 2, CHILD);
        equal("ready for matching poll", call(0x16a8, 2, BUFFER, 1), 0);
        int node = read(LIST, 4);
        equal("selected oldest entry", read(node + 19, 1), 2);
        write(0x847980, 1, 1); // Hold this transmission until the injected radio result.
        int indication = poll(2, CHILD, 0);
        equal("child poll indication", read(indication + 0xc0, 1), 0x63);
        int slot = 0x849a74 + position * 16;
        equal("frame enters TX ring", read(slot + 4, 4), expectedPacket);
        equal("TX ring points back to pending node", read(slot + 12, 4), node);
        equal("in flight", read(node + 19, 1), 3);
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing poll indication");
        equal("indication queue argument", read(BUFFER + 4, 4), indication);
        return node;
    }
    private void txResult(int node, int result, int expected) throws Exception {
        int index = read(0x847978, 1) & 15;
        int tx = 0x849a74 + index * 16;
        equal("pending node in current transmission", read(tx + 12, 4), node);
        write(tx + 2, 1, result);
        call(0x32e48, tx);
        equal("TX ring advanced", read(0x847978, 1) & 15, (index + 1) & 15);
        equal("result in pending node", read(node + 20, 1), expected);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing TX callback");
        int callback = read(BUFFER, 4);
        equal("completion callback", callback, 0x461d1);
        equal("callback pending node", read(BUFFER + 4, 4), node);
        call(callback & ~1, node);
    }
    private void pollAndComplete() throws Exception {
        initialize();
        int first = enqueue(2, CHILD, 0, 1);
        int second = enqueue(2, CHILD, 0, 2);
        write(BUFFER, 2, CHILD);
        equal("poll without selection flag", call(0x16a8, 2, BUFFER, 0), 0xed);
        int node = deliverPoll(first, 0);
        equal("more data pending", read(read(first, 4), 1) & 0x10, 0x10);
        txResult(node, 0xe9, 0xe9); // Synthetic no-ACK result. A later child poll retries.
        equal("ready again", read(node + 19, 1), 1);
        equal("both frames still pending", count(2, CHILD, 0), 2);
        equal("same record on next poll", deliverPoll(first, 1), node);
        txResult(node, 0, 0);
        confirm(first, 0);
        equal("one remaining for child", count(2, CHILD, 0), 1);
        node = deliverPoll(second, 2);
        equal("last fresh frame has no more-data bit", read(read(second, 4), 1) & 0x10, 0);
        txResult(node, 0, 0);
        confirm(second, 0);
        equal("drained child queue", count(2, CHILD, 0), 0);
    }
    private void inFlightExpiry() throws Exception {
        initialize();
        int packet = enqueue(2, CHILD, 0, 1);
        int first = deliverPoll(packet, 0);
        call(0x36674);
        for (int second = 1; second <= 7; second++) tick(second);
        enqueue(2, OTHER, 0, 2);
        int next = read(first, 4);
        for (int second = 8; second <= 9; second++) {
            tick(second);
            equal("expired in flight", read(first + 19, 1), 4);
            equal("later entry has not aged", read(next + 17, 1), 7);
        }
        txResult(first, 0, 0xf0); // A late success arrives after expiry.
        equal("deferred callback returns entry to idle", read(first + 19, 1), 1);
        tick(10);
        confirm(packet, 0xf0);
        equal("later entry now at head", read(LIST, 4), next);
        tick(11);
        equal("aging resumed", read(next + 17, 1), 6);
    }
    private void associationResponse(boolean collect) throws Exception {
        initialize();
        int p = message(), childLow = 0x12345678;
        write(0x847e18, 2, 0x2345);
        write(0x847e0c, 4, 0x10203040);
        write(0x847e10, 4, 0x02506070);
        write(p, 2, CHILD);
        write(p + 2, 4, childLow);
        write(p + 6, 4, LONG_HIGH);
        write(p + 10, 1, 0);
        call(0x457c8, p);
        equal("response queued for child's extended address", count(3, childLow, LONG_HIGH), 1);
        equal("association response handle", read(p + 0xc1, 1), 0xe1);
        if (collect) {
            write(BUFFER, 4, childLow);
            write(BUFFER + 4, 4, LONG_HIGH);
            equal("select pending association response", call(0x16a8, 3, BUFFER, 1), 0);
            int indication = poll(3, childLow, LONG_HIGH);
            if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing child's poll");
            equal("poll packet", read(BUFFER + 4, 4), indication);
            call(0x32698, indication);
            int tx = call(0x46fc4), frame = read(tx + 8, 4);
            equal("association response on the ring", read(tx + 4, 4), p);
            int body = frame + read(tx + 1, 1) - 4;
            equal("association response command", read(body, 1), 2);
            equal("assigned address on wire", read(body + 1, 2), CHILD);
            equal("accepted response on wire", read(body + 3, 1), 0);
            txResult(read(LIST, 4), 0, 0);
        } else {
            call(0x36674);
            for (int second = 1; second <= 8; second++) tick(second);
        }
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing communication status");
        equal("response packet reused", read(BUFFER + 4, 4), p);
        equal("MLME-COMM-STATUS.indication", read(p + 0xc0, 1), 0x57);
        equal("source is extended", read(p + 10, 1), 3);
        equal("source low", read(p + 2, 4), 0x10203040);
        equal("source high", read(p + 6, 4), 0x02506070);
        equal("destination is extended", read(p + 19, 1), 3);
        equal("destination low", read(p + 11, 4), childLow);
        equal("destination high", read(p + 15, 4), LONG_HIGH);
        equal("delivery or queue expiry status", read(p + 20, 1), collect ? 0 : 0xf0);
        equal("pending association removed", read(LIST, 4), 0);
    }

    private void tick(int second) throws Exception {
        write(CLOCK, 4, second * 16000000);
        call(0x2b53c);
    }
    @Override public void run() throws Exception {
        try {
            associationResponse(true);
            associationResponse(false);
            localDisassociationConfirm();
            commandDispatch();
            directDelivery();
            capacity();
            expiry();
            pollAndComplete();
            inFlightExpiry();
            println("PASS factory indirect MAC delivery");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
