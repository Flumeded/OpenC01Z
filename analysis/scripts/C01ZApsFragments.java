// Run stock APS block transfer, confirmation and retry timing with a simulated peer.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZApsFragments extends C01ZNetworkFlashFixture {
    private static final int PEER = 0x2345, CLOCK = 0x800740, WINDOW = 0x84d9dc;
    private static final int ADDRESS = BUFFER + 128, DATA = BUFFER + 256, HANDLE = BUFFER + 32;
    private int counter, now;
    private byte[][] frames;

    @Override protected boolean useFactoryZclTransport() { return true; }
    @Override protected boolean useFactoryEventBuffers() { return true; }

    private void resetFixture() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        callUntil(0x24d2e, 0x24d34);
        startup("c", 0);
        call(0x32618);
        callUntil(0x48ca8, 0x32a48);
        int afterRandom = reg("lr") & ~1;
        resumeUntil(afterRandom);
        int seed = reg("r0") & 255;
        resumeUntil(RETURN);
        equal("APS counter seeded on initialization", read(read(0x48cb8, 4), 1), seed);
        write(0x847ddd, 1, 4);
        equal("stock interval in ms", read(0x84da1b, 1), 100);
        equal("stock block window", read(0x84da1c, 1), 1);
        equal("stock block size", read(0x84da1d, 1), 64);
        write(ADDRESS, 2, PEER);
        write(ADDRESS + 8, 2, 0x0104);
        write(ADDRESS + 14, 1, 2);
        write(ADDRESS + 15, 1, 1);
        write(ADDRESS + 16, 1, 8);
        write(ADDRESS + 17, 1, 8);
        for (int i = 0; i < 160; i++) write(DATA + i, 1, (3 * i + 11) & 255);
        write(DATA, 1, 0); // ZCL Read Attributes.
        write(DATA + 2, 1, 0);
        now = read(CLOCK, 4);
    }

    private int pop(int queue, int callback) throws Exception {
        if (call(0x32a74, queue, BUFFER) == 0) throw new IllegalStateException("empty queue " + queue);
        if (callback != 0) equal("queued callback", read(BUFFER, 4), callback | 1);
        return read(BUFFER + 4, 4);
    }

    private void startTransfer(int size) throws Exception {
        equal("accepted unicast", call(0x2da80, 1, ADDRESS, 6, size, DATA, HANDLE), 0);
        counter = read(HANDLE, 1);
        equal("fragment window opened", read(WINDOW + 47, 1), 1);
        equal("number of blocks", read(WINDOW + 42, 1), (size + 63) / 64);
        equal("caller payload retained", read(WINDOW + 36, 4), DATA);
        equal("second transfer busy", call(0x2da80, 1, ADDRESS, 6, size, DATA, HANDLE + 1), 0x39);
    }

    private void localLightIndication(boolean retainTimestamp) throws Exception {
        resetFixture();
        call(0x250bc);
        call(0x1fc3c);
        call(0x4f9d0);
        callUntil(0x30d76, 0x30d82); // Hook installation after the common startup work.
        equal("stock network indication hook installed", read(0x8479a0, 4), 0x30c9d);
        equal("stock APS indication hook installed", read(0x847a2c, 4), 0x30c99);
        int options = read(0x847e79, 1);
        write(0x847e79, 1, retainTimestamp ? options | 0x40 : options & ~0x40);
        int before = stackAttribute(6, 0, 1), command = before == 0 ? 1 : 0;
        int packet = call(0x14c8), nwk = BUFFER + 0x480, bytes = packet + 0x50, aps = bytes + 8;
        int destination = 0x1234, relay = 0x3456;
        write(nwk, 2, destination);
        write(nwk + 2, 2, PEER);
        write(nwk + 5, 1, 0);
        write(nwk + 0x19, 1, 8);
        write(packet, 4, 0x12345678);
        write(packet + 4, 4, bytes);
        write(packet + 0x14, 2, relay);
        write(packet + 0x1d, 1, 19);
        write(packet + 0x27, 1, 147);
        write(aps, 1, 0);
        write(aps + 1, 1, 1);
        write(aps + 2, 2, 6);
        write(aps + 4, 2, 0x0104);
        write(aps + 6, 1, 1);
        write(aps + 7, 1, 41);
        write(aps + 8, 1, 0x11);
        write(aps + 9, 1, 0x37);
        write(aps + 10, 1, command);
        // Begin at the decoded NWK-to-APS handoff. The radio and MAC aren't replayed here.
        callUntil(0x50b4c, 0x50c00, packet, nwk);
        equal("indication hook target", reg("r3"), 0x30c9d);
        equal("same event buffer", reg("r0"), packet);
        equal("payload begins after network header", read(packet, 4), aps);
        equal("APS payload length", read(packet + 4, 1), 11);
        equal("link quality retained", read(packet + 7, 1), 147);
        equal("destination", read(packet + 8, 2), destination);
        equal("originator", read(packet + 10, 2), PEER);
        equal("conditional receive metadata", read(packet + 12, 4), retainTimestamp ? 0x12345678 : 0);
        equal("previous hop", read(packet + 16, 2), relay);
        resumeUntil(0x30c9c);
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        equal("factory hook immediately returns", (int)cpu.getExecutionAddress().getOffset(), 0x50be8);
        resumeUntil(RETURN);
        call(0x4a4a8, pop(0, 0x4a4a8));
        callUntil(0x49844, 0x49ddc, pop(0, 0x49844));
        equal("APS indication hook target", reg("r3"), 0x30c99);
        equal("APS indication hook buffer", reg("r0"), packet);
        resumeUntil(0x30c98);
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        equal("factory APS hook immediately returns", (int)cpu.getExecutionAddress().getOffset(), 0x498a8);
        resumeUntil(RETURN);
        call(0x49394, pop(0, 0x49394));
        call(0x3f754, pop(0, 0x3f754));
        equal("OnOff attribute after command", stackAttribute(6, 0, 1), command);
    }

    private void singleBlock() throws Exception {
        resetFixture();
        equal("64-byte request accepted", call(0x2da80, 1, ADDRESS, 6, 64, DATA, HANDLE), 0);
        equal("one block needs no fragmentation window", read(WINDOW + 47, 1), 0);
        call(0x4a7ac, pop(0, 0x4a7ac));
        int p = pop(3, 0), frame = read(p + 16, 4);
        equal("ordinary APS header", read(frame, 1), 0);
        equal("ordinary frame size", read(p + 20, 1), 72);
        for (int i = 0; i < 64; i++) equal("single block byte", read(frame + 8 + i, 1), read(DATA + i, 1));
        byte[] transmitted = cpu.readMemory(toAddr(frame), 72);
        resetFixture();
        call(0x1fc3c);
        call(0x4f9d0);
        int received = call(0x14c8), wire = received + 0x40;
        write(received, 4, wire);
        write(received + 4, 1, transmitted.length);
        write(received + 10, 2, PEER);
        cpu.writeMemory(toAddr(wire), transmitted);
        call(0x4a4a8, received);
        call(0x49844, pop(0, 0x49844));
        callUntil(0x49394, 0x3cf08, pop(0, 0x49394));
        int indication = reg("r0");
        equal("unfragmented delivery length", read(indication + 10, 2), 64);
        int payload = read(indication + 12, 4);
        for (int i = 0; i < 64; i++) equal("single-frame delivery", read(payload + i, 1), read(DATA + i, 1));
        resumeUntil(RETURN);
        equal("unfragmented delivery queued", pop(0, 0x3f754), indication);
    }

    private int outgoing(int block, int blocks, int size, boolean repeat) throws Exception {
        if (!repeat) {
            call(0x4b134, pop(0, 0x4b134));
            call(0x4a7ac, pop(0, 0x4a7ac));
        }
        int p = pop(3, 0), frame = read(p + 16, 4);
        equal("NWK destination", read(p + 8, 2), PEER);
        equal("acknowledged extended APS frame", read(frame, 1), 0xc0);
        equal("APS counter", read(frame + 7, 1), counter);
        equal("first or subsequent header", read(frame + 8, 1), block == 0 ? 1 : 2);
        equal("header block field", read(frame + 9, 1), block == 0 ? blocks : block);
        int bytes = Math.min(size - 64 * block, 64);
        equal("whole frame length", read(p + 20, 1), 10 + bytes);
        for (int i = 0; i < bytes; i++)
            equal("fragment payload", read(frame + 10 + i, 1), read(DATA + block * 64 + i, 1));
        frames[block] = cpu.readMemory(toAddr(frame), 10 + bytes);
        return p;
    }

    private void networkResult(int p) throws Exception {
        call(0x50b34, p, 0, read(p + 15, 1));
        call(0x4a414, pop(0, 0x4a414));
    }

    private void peerAck(int block, int bitmap) throws Exception {
        int p = call(0x14c8), frame = p + 0x40;
        write(p, 4, frame);
        write(p + 4, 1, 11);
        write(p + 10, 2, PEER);
        write(frame, 1, 0x82);
        write(frame + 1, 1, 1);
        write(frame + 2, 2, 6);
        write(frame + 4, 2, 0x0104);
        write(frame + 6, 1, 1);
        write(frame + 7, 1, counter);
        write(frame + 8, 1, 2);
        write(frame + 9, 1, block);
        write(frame + 10, 1, bitmap);
        if (bitmap == 255) {
            call(0x4a4a8, p);
        } else {
            callUntil(0x4a4a8, 0x4a384, p);
            resumeUntil(RETURN);
        }
    }

    private void delay() throws Exception {
        write(CLOCK, 4, now + 99999 * 16);
        call(0x2b53c);
        equal("no early block queued", call(0x32a74, 0, BUFFER), 0);
        now += 100000 * 16;
        write(CLOCK, 4, now);
        callUntil(0x2b53c, 0x2b6f8);
        equal("interframe dispatcher target", reg("r3"), 0x4a3e5);
        resumeUntil(0x4a3e4);
        resumeUntil(RETURN);
    }

    private void transfer(int size, boolean missing) throws Exception {
        resetFixture();
        startTransfer(size);
        int blocks = (size + 63) / 64;
        frames = new byte[blocks][];
        for (int block = 0; block < blocks; block++) {
            int p = outgoing(block, blocks, size, false);
            networkResult(p);
            if (block == 0 && missing) {
                peerAck(0, 0xfe);
                p = outgoing(block, blocks, size, true);
                networkResult(p);
            }
            peerAck(block, 255);
            if (block + 1 < blocks) delay();
        }
        equal("closed window", read(WINDOW + 47, 1), 0);
        int result = pop(0, 0x2d9e8);
        equal("application result", read(result + 11, 1), 0);
        equal("original APS counter", read(result + 17, 1), counter);
        call(0x2d9e8, result);
        startTransfer(size);
    }

    private void receive(int size, boolean abandon) throws Exception {
        resetFixture();
        call(0x1fc3c);
        int rx = read(0x49be8, 4);
        int blocks = frames.length;
        for (int i = 0; i < blocks; i++) {
            int p = call(0x14c8), frame = p + 0x40;
            write(p, 4, frame);
            write(p + 4, 1, frames[i].length);
            write(p + 10, 2, PEER);
            cpu.writeMemory(toAddr(frame), frames[i]);
            call(0x4a4a8, p);
            equal("receive task carries the incoming packet", pop(0, 0x49844), p);
            if (i == 0) {
                callUntil(0x49844, 0x310bc, p);
                equal("reservation from block count", reg("r0"), 37 + blocks * 64);
                int returnPc = reg("lr") & ~1;
                resumeUntil(returnPc);
                if (blocks == 3) equal("stock allocator declined reservation", reg("r0"), 0);
                resumeUntil(RETURN);
            } else {
                call(0x49844, p);
            }
            if (blocks == 3) {
                equal("largest available factory buffer", call(0x3124c), 172);
                equal("no receive assembly admitted", read(rx + 89, 1), 0);
                equal("no ACK for unadmitted transfer", call(0x32a74, 3, BUFFER), 0);
                equal("no block delivery", call(0x32a74, 0, BUFFER), 0);
                return;
            }
            int ack = pop(3, 0), header = read(ack + 16, 4);
            equal("ACK destination", read(ack + 8, 2), PEER);
            equal("ACK frame length", read(ack + 20, 1), 11);
            equal("ACK control", read(header, 1), 0x82);
            equal("ACK block", read(header + 9, 1), i);
            equal("positive ACK bitmap", read(header + 10, 1), 255);
            call(0x32698, ack); // Stop the outbound acknowledgement at the NWK queue.
            int completed = pop(0, 0x4905c);
            callUntil(0x4905c, 0x48d14, completed);
            resumeUntil(RETURN);
            if (abandon) {
                int timer = read(rx, 4);
                equal("receive cleanup callback", read(timer, 4), 0x491f9);
                equal("receive timer interval", read(timer + 8, 4), 2000000 * 16);
                for (int tick = 1; tick <= 3; tick++) {
                    write(CLOCK, 4, read(timer + 4, 4));
                    callUntil(0x2b53c, 0x2b6f8);
                    equal("receive expiry dispatcher target", reg("r3"), 0x491f9);
                    resumeUntil(0x491f8);
                    resumeUntil(RETURN);
                    equal("partial receive buffer retained", read(rx + 4, 4) != 0 ? 1 : 0, tick < 3 ? 1 : 0);
                }
                equal("nothing delivered after timeout", call(0x32a74, 0, BUFFER), 0);
                return;
            }
        }
        int delivered = pop(0, 0x49270);
        equal("delivered request size", read(delivered + 35, 2), size);
        for (int i = 0; i < size; i++) equal("reassembled byte", read(delivered + 37 + i, 1), read(DATA + i, 1));
        callUntil(0x49270, 0x49390, delivered);
        equal("endpoint registered callback", reg("r3"), 0x3cf09);
        equal("original indication", reg("r0"), delivered);
        resumeUntil(0x3cf08);
        resumeUntil(RETURN);
        equal("ZCL task gets assembled indication", pop(0, read(0x3cf14, 4) & ~1), delivered);
    }

    private void ordinaryRead(int peer, int apsCounter, boolean delivered) throws Exception {
        int p = call(0x14c8), frame = p + 0x40;
        call(0x2d00c, p, 0, 0x40);
        write(p, 4, frame);
        write(p + 4, 1, 13);
        write(p + 10, 2, peer);
        write(frame, 1, 0x40);
        write(frame + 1, 1, 1);
        write(frame + 2, 2, 6);
        write(frame + 4, 2, 0x0104);
        write(frame + 6, 1, 1);
        write(frame + 7, 1, apsCounter);
        write(frame + 8, 4, 0x3700); // Read Attributes, sequence 0x37, OnOff attribute 0.
        write(frame + 12, 1, 0);
        call(0x4a4a8, p);
        int task = pop(0, 0x49844);
        callUntil(0x49844, 0x49668, task);
        resumeUntil(RETURN);
        int ack = pop(3, 0), reply = read(ack + 16, 4);
        equal("ordinary ACK destination", read(ack + 8, 2), peer);
        equal("ordinary ACK control", read(reply, 1), 2);
        equal("ordinary ACK counter", read(reply + 7, 1), apsCounter);
        call(0x32698, ack);
        if (delivered) {
            equal("new read reaches endpoint queue", pop(0, 0x49394), p);
            call(0x32698, p);
        } else {
            equal("duplicate filtered before endpoint queue", call(0x32a74, 0, BUFFER), 0);
        }
    }

    private void deduplication() throws Exception {
        resetFixture();
        call(0x1fc3c);
        call(0x4f9d0);
        for (int i = 0; i < 2; i++) {
            write(ADDRESS, 4, 0x12345670 + i);
            write(ADDRESS + 4, 4, 0x02000000);
            equal("initialize known sender", call(0x4fda0, PEER + i, ADDRESS, BUFFER), 0);
        }
        call(0x36674);
        ordinaryRead(PEER, 41, true);
        ordinaryRead(PEER, 41, false);
        ordinaryRead(PEER + 1, 41, true);
        ordinaryRead(PEER, 42, true);
        ordinaryRead(PEER, 41, true);
        equal("resolve peer history row", call(0x4ff40, PEER, 0, 0, BUFFER), 0);
        int history = read(0x49bdc, 4) + 0x1f + 20 * read(BUFFER, 2);
        equal("three ticks in new history", (read(history, 1) >>> 1) & 3, 3);
        for (int tick = 1; tick <= 5; tick++) {
            write(CLOCK, 4, now + tick * 16000000);
            callUntil(0x2b53c, 0x4a108);
            resumeUntil(RETURN);
            equal("history countdown", (read(history, 1) >>> 1) & 3,
                  tick <= 2 ? 3 - tick : 5 - tick);
            if (tick == 2) {
                ordinaryRead(PEER, 41, false);
                equal("duplicate refreshes all three ticks", (read(history, 1) >>> 1) & 3, 3);
            }
        }
        ordinaryRead(PEER, 41, true);
    }

    @Override public void run() throws Exception {
        try {
            singleBlock();
            localLightIndication(false);
            localLightIndication(true);
            transfer(65, false);
            receive(65, false);
            transfer(129, false);
            receive(129, false);
            transfer(128, true);
            receive(128, false);
            transfer(127, false);
            receive(127, false);
            receive(127, true);
            deduplication();
            println("PASS factory APS fragment transfer");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
