// Run the factory passive-ack timer, pending packet allocator and broadcast send callbacks.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZBroadcastRetries extends C01ZEndpointFixture {
    private static final int CLOCK = 0x800740, COUNT = 0x848008, NODE = 0x849664;
    private static final int SOURCE = 0x1234, FIRST = 0x2345, SECOND = 0x3456;
    private int original, pending, record;

    @Override protected boolean useFactoryEventBuffers() { return true; }

    private void initializePacket(int destination) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        callUntil(0x24d2e, 0x24d34);
        call(0x4e930, 1);
        call(0x55594);
        call(0x505c4);
        write(0x847dac + 0x31, 1, 4); // Joined network.
        original = call(0x133c);
        write(original + 1, 4, original + 64);
        write(original + 5, 2, destination);
        write(original + 7, 2, SOURCE);
        write(original + 9, 1, 0x08); // NWK data, version 2.
        write(original + 11, 1, 4); // Remaining NWK radius.
        write(original + 12, 1, 77);
        write(original + 64, 1, 0x5a);
        equal("passive acknowledgment interval in microseconds", read(0x847e4c, 4), 500000);
        equal("factory timeout limit", read(0x847e51, 1), 3);
    }

    private void initialize(int destination) throws Exception {
        initializePacket(destination);
        pending = call(0x55660, original, SOURCE, destination, 0, 77);
        record = call(0x50634, pending, SOURCE, 77);
    }

    private void neighbors(int... flags) {
        write(0x84965c, 4, flags.length == 0 ? 0 : NODE);
        write(0x849661, 1, flags.length);
        write(0x84b9b0, 4, 0x84b9b8);
        for (int i = 0; i < flags.length; i++) {
            int node = NODE + i * 40, address = 0x84b9b8 + 20 * i;
            write(node + 4, 4, i + 1 < flags.length ? node + 40 : 0);
            write(node + 0x22, 1, flags[i]);
            write(node + 0x1a, 2, i);
            write(address + 0x10, 2, i == 0 ? FIRST : SECOND);
            write(address + 0x13, 1, 1);
            write(address + 4, 4, i + 1 < flags.length ? address + 20 : 0);
        }
    }

    private void coverage() throws Exception {
        for (int dst : new int[]{0xffff, 0xfffd, 0xfffc}) {
            initialize(dst);
            equal("no routers to wait for", call(0x507c8, record), 1);
            neighbors(0x94); // End-device child, receiver sleeps.
            equal("end device alone", call(0x507c8, record), 1);
            neighbors(0x95);
            equal("always-listening end device alone", call(0x507c8, record), 1);
            neighbors(0xa3, 0x81); // Router and coordinator, both listening.
            equal("no relays yet", call(0x507c8, record), 0);
            call(0x5070c, record, FIRST);
            equal("one of two required relays", call(0x507c8, record), 0);
            call(0x5070c, record, SECOND);
            equal("both neighbors recorded", call(0x507c8, record), 1);
        }
    }

    private void checkPassiveTimer() throws Exception {
        int timer = read(record + 4, 4);
        equal("passive timer callback", read(timer, 4), 0x508a5);
        equal("interval in clock ticks", read(timer + 8, 4), 8000000);
        call(0x50994, record);
        equal("single timer for record", read(COUNT, 4), 1);
        equal("deadline unchanged on second arm", read(timer + 4, 4), 8000000);
        equal("no change on second arm", read(record + 4, 4), timer);
    }

    private void retryOrFinish(boolean hearBoth) throws Exception {
        initializePacket(0xfffc);
        neighbors(0xa3, 0x81);
        int firstRequest = original;
        int header = BUFFER + 32;
        call(0x2d05c, header, firstRequest + 5, 32);
        write(firstRequest + 0xc1, 1, 0x21);
        callUntil(0x5103c, 0x45fac, firstRequest, header, firstRequest + 64, 1);
        equal("first MAC request", reg("r0"), firstRequest);
        equal("first NWK sequence", read(read(firstRequest + 21, 4) + 7, 1), 77);
        equal("first NWK source", read(read(firstRequest + 21, 4) + 4, 2), SOURCE);
        call(0x32698, firstRequest);
        record = call(0x505ec, SOURCE, 77);
        equal("first send created tracking record", record, 0x849b74);
        pending = read(record, 4);
        original = read(pending, 4);
        if (original == 0 || original == firstRequest) throw new IllegalStateException("missing retained copy");
        equal("first send armed 500 ms timer", read(read(record + 4, 4) + 4, 4), 8000000);
        call(0x5070c, record, FIRST);
        checkPassiveTimer();
        for (int timeout = 1; timeout <= 3; timeout++) {
            int timer = read(record + 4, 4), due = read(timer + 4, 4);
            write(CLOCK, 4, due - 1);
            call(0x2b53c);
            equal("no early timeout", read(record + 15, 1), timeout - 1);
            if (hearBoth) call(0x5070c, record, SECOND);
            write(CLOCK, 4, due);
            callUntil(0x2b53c, 0x2b6f8);
            equal("stock timer dispatch target", reg("r3"), 0x508a5);
            resumeUntil(RETURN);
            equal("timer consumed", read(COUNT, 4), 0);
            equal("timeout counted", read(record + 15, 1), timeout);
            equal("timer handle cleared", read(record + 4, 4), 0);
            int queued = call(0x32a74, 0, BUFFER);
            if (hearBoth || timeout == 3) {
                equal("no queued resend", queued, 0);
                equal("pending ref cleared", read(record, 4), 0);
                equal("sender list released", read(record + 8, 4), 0);
                equal("owned packet released", read(original + 0xc3, 1) & 1, 0);
                equal("retains duplicate key", call(0x505ec, SOURCE, 77), record);
                return;
            }
            equal("queued resend callback", read(BUFFER, 4), 0x50529);
            int copy = read(BUFFER + 4, 4);
            equal("retained packet", read(pending, 4), original);
            equal("copy points inside its own buffer", read(copy + 1, 4), copy + 64);
            equal("copied payload", read(copy + 64, 1), 0x5a);
            callUntil(0x50528, 0x5103c, copy);
            equal("network send receives copied packet", reg("r0"), copy);
            equal("network send receives copied payload", reg("r2"), copy + 64);
            resumeUntil(0x50994);
            equal("send rearms same broadcast record", reg("r0"), record);
            resumeUntil(0x50f3c);
            equal("factory send path armed its next deadline", read(read(record + 4, 4) + 4, 4), due + 8000000);
            equal("MAC-facing send receives the copy", reg("r0"), copy);
            equal("next hop is broadcast", reg("r2"), 0xffff);
            resumeUntil(0x45fac);
            int request = reg("r0"), frame = read(request + 21, 4);
            equal("MAC request uses broadcast destination", read(request + 11, 2), 0xffff);
            equal("no individual MAC acknowledgment", read(request + 26, 1) & 1, 0);
            equal("NWK broadcast group preserved", read(frame + 2, 2), 0xfffc);
            equal("NWK source preserved", read(frame + 4, 2), SOURCE);
            equal("NWK sequence preserved", read(frame + 7, 1), 77);
            call(0x32698, request); // End this transmit request at the radio boundary.
        }
    }

    private void sleepyChild() throws Exception {
        initialize(0xffff);
        neighbors(0xa3);
        call(0x509dc, record);
        equal("no child timer for a router", read(COUNT, 4), 0);
        neighbors(0x95, 0x94); // One always listening child and one that polls.
        call(0x509dc, record);
        equal("child timer armed", read(COUNT, 4), 1);
        int period = 16 * (500000 / 26);
        for (int tick = 1; tick <= 3; tick++) {
            write(CLOCK, 4, tick * period);
            callUntil(0x2b53c, 0x2b6f8);
            equal("per-child callback", reg("r3"), 0x50441);
            if (tick == 2) {
                resumeUntil(0x45fac);
                int request = reg("r0");
                equal("MAC destination is the sleeping child", read(request + 11, 2), SECOND);
                equal("indirect transmission and ACK requested", read(request + 26, 1) & 5, 5);
                equal("NWK destination stays broadcast", read(read(request + 21, 4) + 2, 2), 0xffff);
                // Capture the primitive and allow the stock MAC queue to accept it.
            }
            resumeUntil(RETURN);
            equal("child cursor", read(0x847998, 4), tick == 3 ? 0 : NODE + (tick - 1) * 40);
            equal("one child transmission submitted", read(0x847d50 + 0x20, 2), tick < 2 ? 0 : 1);
            equal("timer stops after last child", read(COUNT, 4), tick == 3 ? 0 : 1);
        }
    }

    private void supportRoutines() throws Exception {
        initializePacket(0xffff);
        final int table = 0x84d6b0;
        for (int i = 0; i < 16 * 12; i++) write(table + i, 1, 0x55);
        call(0x55594);
        for (int i = 0; i < 16; i++) {
            int slot = table + i * 12;
            equal("pending packet reset", read(slot, 4), 0);
            equal("source and destination sentinels", read(slot + 4, 4), 0xfffefffe);
            equal("unused pending record", read(slot + 8, 4), 0);
        }
        int a = 0x12345678, b = 0x76543210;
        write(0x84792c, 4, a);
        write(0x847930, 4, b);
        for (int time : new int[]{0, 57, 0x87654321}) {
            a = 18000 * (a & 65535) + (a >>> 16);
            b = 36969 * (b & 65535) + (b >>> 16);
            write(CLOCK, 4, time);
            equal("factory random word", call(0x3211c), (a + (b << 16)) ^ time);
            equal("first updated state", read(0x84792c, 4), a);
            equal("second updated state", read(0x847930, 4), b);
        }
        write(COUNT, 4, 19);
        equal("timer admission at 19", call(0x2b4dc), 1);
        write(COUNT, 4, 20);
        equal("timer admission at 20", call(0x2b4dc), 0);
        equal("delayed send reports no timer", call(0x50a10, original, original + 5, original + 64, 1), 0x14);
    }

    private void randomByteBuffer() throws Exception {
        initializePacket(0xffff);
        int out = BUFFER + 0x300;
        write(0x84792c, 4, 0x12345678);
        write(0x847930, 4, 0x76543210);
        for (int length : new int[]{0, 1, 3, 4, 5, 17, 255}) {
            int a = read(0x84792c, 4), b = read(0x847930, 4);
            byte[] expected = new byte[length];
            for (int i = 0; i < length; i += 4) {
                int word = call(0x3211c);
                for (int j = 0; j < 4 && i + j < length; j++)
                    expected[i + j] = (byte)(word >>> (8 * j));
            }
            int next = call(0x3211c);
            write(0x84792c, 4, a);
            write(0x847930, 4, b);
            for (int i = -1; i <= length; i++) write(out + i, 1, 0x5a);
            call(0x312e0, out, length);
            for (int i = 0; i < length; i++)
                equal("packed random byte", read(out + i, 1), expected[i] & 255);
            equal("leading sentinel", read(out - 1, 1), 0x5a);
            equal("trailing sentinel", read(out + length, 1), 0x5a);
            equal("whole words consumed", call(0x3211c), next);
        }
    }

    private void pendingLifetime() throws Exception {
        initializePacket(0xfffc);
        int first = call(0x55660, original, SOURCE, FIRST, 0, 41);
        equal("initial pending lifetime", read(first + 11, 1), 0xbc);
        call(0x55830);
        int other = call(0x14c8);
        int second = call(0x55660, other, SOURCE, SECOND, 0, 42);
        for (int i = 1; i < 59; i++) call(0x55830);
        equal("first packet still owned", read(first + 11, 1), 0x81);
        equal("second is one sweep younger", read(second + 11, 1), 0x82);
        call(0x55830);
        equal("first slot cleared", read(first, 4), 0);
        equal("first packet released", read(original + 0xc3, 1) & 1, 0);
        equal("other slot retained", read(second, 4), other);
        call(0x55830);
        equal("second packet released", read(other + 0xc3, 1) & 1, 0);
        equal("pending count", read(0x8479b4, 1), 0);
    }

    private void broadcastPanUpdate(boolean timerAvailable) throws Exception {
        initializePacket(0xffff);
        int packet = original, header = BUFFER + 0x100, update = BUFFER + 0x140;
        write(packet + 4, 4, packet + 64);
        write(packet + 0x1d, 1, 21);
        write(header, 2, 0xffff);
        write(header + 2, 2, SOURCE);
        write(header + 6, 2, 0x4d04); // Radius 4 and NWK sequence 77.
        write(header + 0x19, 1, 8);
        write(0x847e68, 2, SOURCE);
        write(0x847e5c, 4, 0x12345678);
        write(0x847e60, 4, 0x02102030);
        write(update, 1, 10);
        write(update + 4, 4, read(0x847e5c, 4));
        write(update + 8, 4, read(0x847e60, 4));
        write(update + 12, 2, 0x4567);
        write(update + 15, 1, 19);
        int payload = packet + 72;
        write(payload, 2, 0x010a);
        write(payload + 2, 4, read(update + 4, 4));
        write(payload + 6, 4, read(update + 8, 4));
        write(payload + 10, 1, 19);
        write(payload + 11, 2, 0x4567);
        write(update + 14, 1, 1);
        write(0x847de2, 2, 0x3456);
        int record = call(0x50634, 0, SOURCE, 77);
        if (record == 0) throw new IllegalStateException("missing broadcast record");
        if (!timerAvailable) write(COUNT, 4, 20);
        callUntil(0x5549c, 0x50a10, packet, header, update);
        equal("forwarded update payload", reg("r2"), payload);
        equal("forwarded update length", reg("r3"), 13);
        if (timerAvailable) {
            resumeUntil(0x5540c);
            equal("rebroadcast timer armed before applying update", read(COUNT, 4), 1);
        } else {
            resumeUntil(0x5058c);
            equal("failed relay releases matching broadcast entry", reg("r0"), record);
        }
        resumeUntil(RETURN);
        equal("original update released", read(packet + 0xc3, 1) & 1, 0);
        equal("proposed PAN after relay attempt", read(0x847de2, 2), timerAvailable ? 0x4567 : 0x3456);
        equal("broadcast record after relay attempt", call(0x505ec, SOURCE, 77), timerAvailable ? record : 0);
    }

    private void delayedSend() throws Exception {
        for (int seed : new int[]{0, 63, 23}) {
            initialize(0xffff);
            write(0x84792c, 4, 0);
            write(0x847930, 4, 0);
            write(CLOCK, 4, seed);
            equal("schedule delayed send", call(0x50a10, original, original + 5, original + 64, 7), 0);
            int delay = 16000 * (1 + seed);
            write(CLOCK, 4, seed + delay - 1);
            call(0x2b53c);
            equal("jitter timer still pending", read(COUNT, 4), 1);
            write(CLOCK, 4, seed + delay);
            callUntil(0x2b53c, 0x2b6f8);
            equal("jitter callback", reg("r3"), 0x335b9);
            resumeUntil(0x5103c);
            int copy = reg("r0");
            equal("delayed payload", reg("r2"), copy + 64);
            equal("captured send argument", reg("r3"), 7);
            equal("saved destination", read(reg("r1"), 2), 0xffff);
        }
    }

    @Override public void run() throws Exception {
        try {
            coverage();
            retryOrFinish(true);
            retryOrFinish(false);
            supportRoutines();
            randomByteBuffer();
            pendingLifetime();
            sleepyChild();
            broadcastPanUpdate(true);
            broadcastPanUpdate(false);
            delayedSend();
            println("PASS factory broadcast relay timers");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
