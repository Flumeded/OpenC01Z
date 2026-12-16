// Replay network broadcast tracking and its receive-side duplicate check in factory 101.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZBroadcastCache extends C01ZZclFixture {
    private static final int TABLE = 0x849b74, USED = 0x84799c, CLOCK = 0x800740;
    private static final int FIND = 0x505ec, ADD = 0x50634, AGE = 0x50a90;
    private static final int SOURCE = 0x1234, HOP = 0x2345, SEQ = 0x67;
    private int pool;

    @Override protected int clusterId() { return 6; }

    @Override protected boolean useFactoryEventBuffers() { return true; }

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        callUntil(0x24d2e, 0x24d34);
        pool = read(0x8434c0, 4) + 8; // Each 26-address witness list uses one 52-byte block.
        equal("configured records", read(0x843472, 1), 12);
        equal("configured witness limit", read(0x84347c, 1), 26);
        equal("witness collection enabled", read(0x843497, 1), 1);
        call(0x505c4);
        call(0x4e930, 1); // Install the stock NWK information base.
        equal("factory delivery window in milliseconds", read(0x847e58, 4), 5000);
    }

    private void capacity() throws Exception {
        initialize();
        write(0x847e58, 4, 2500); // Check how a fractional second is rounded.
        for (int i = 0; i < 12; i++) {
            int ptr = call(ADD, 0, SOURCE, i);
            equal("first free slot", ptr, TABLE + i * 20);
            equal("slot accessor", call(0x308f0, i), ptr);
            equal("new lifetime", read(ptr + 17, 1), 3);
            equal("fresh lookup", call(FIND, SOURCE, i), ptr);
        }
        equal("occupied count", read(USED, 1), 12);
        equal("witness pool exhausted", read(pool + 6, 1), 0);
        equal("full table", call(ADD, 0, SOURCE, 12), 0);
        equal("oldest preserved", call(FIND, SOURCE, 0), TABLE);
        call(0x5058c, TABLE + 100);
        equal("one record released", read(USED, 1), 11);
        equal("one buffer returned", read(pool + 6, 1), 1);
        equal("cleared source sentinel", read(TABLE + 112, 2), 0xfffe);
        call(0x5058c, TABLE + 100);
        equal("double release ignored", read(USED, 1), 11);
        equal("free slot reused", call(ADD, 0, SOURCE, 12), TABLE + 100);
    }

    private void expiry() throws Exception {
        initialize();
        int first = call(ADD, 0, SOURCE, SEQ);
        int held = call(ADD, BUFFER, SOURCE + 1, SEQ);
        equal("factory lifetime", read(first + 17, 1), 6);
        call(0x36674); // Register the original one-second dispatch table.
        for (int sec = 1; sec <= 6; sec++) {
            write(CLOCK, 4, sec * 16000000);
            call(0x2b53c);
            equal("expires on sixth maintenance tick", call(FIND, SOURCE, SEQ), sec == 6 ? 0 : first);
            equal("packet reference keeps entry", call(FIND, SOURCE + 1, SEQ), held);
            equal("remaining ticks", read(held + 17, 1), 6 - sec);
        }
        equal("reference still held", read(held, 4), BUFFER);
        write(held, 4, 0); // Isolate the release gate from transmit completion.
        call(AGE);
        equal("expired released after reference cleared", call(FIND, SOURCE + 1, SEQ), 0);
        equal("empty table", read(USED, 1), 0);
        equal("all witness buffers returned", read(pool + 6, 1), 12);
    }

    private void lightCommandWindow(int mode, int destination, boolean shortened) throws Exception {
        initialize();
        startup("c", 0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        int previous = call(ADD, 0, SOURCE, SEQ);
        equal("record created with default window", read(previous + 17, 1), 6);
        int msg = prepareIndication(mode, destination, 0x11, 0);
        if (shortened) {
            callUntil(0x3f754, 0x232f8, msg);
            equal("window before application override", read(0x847e58, 4), 5000);
            resumeUntil(RETURN);
        } else call(0x3f754, msg);
        int expected = shortened ? 2000 : 5000;
        equal("window after light command", read(0x847e58, 4), expected);
        indicateTo(2, 0x1234, 0x11, 0);
        equal("later unicast preserves window", read(0x847e58, 4), expected);
        int next = call(ADD, 0, SOURCE, SEQ + 1);
        equal("new broadcast lifetime", read(next + 17, 1), shortened ? 3 : 6);
        equal("older lifetime preserved", read(previous + 17, 1), 6);
        call(0x36674);
        for (int tick = 1; tick <= 6; tick++) {
            write(CLOCK, 4, tick * 16000000);
            call(0x2b53c);
            equal("new key lifetime on timer", call(FIND, SOURCE, SEQ + 1),
                  tick < (shortened ? 3 : 6) ? next : 0);
            equal("prior key lifetime on timer", call(FIND, SOURCE, SEQ), tick < 6 ? previous : 0);
        }
    }

    private int packet(int source, int sequence) throws Exception {
        int p = call(0x133c), frame = BUFFER + 0x200;
        write(p + 4, 4, frame);
        write(p + 0x14, 2, HOP);
        write(p + 0x1d, 1, 10);
        write(frame, 2, 0x08); // NWK data, protocol version 2.
        write(frame + 2, 2, 0xffff);
        write(frame + 4, 2, source);
        write(frame + 6, 1, 4);
        write(frame + 7, 1, sequence);
        return p;
    }

    private void received() throws Exception {
        initialize();
        write(0x847dac + 0x31, 1, 4);
        int address = 0x84b9b8, node = 0x849664;
        write(0x84b9b0, 4, address);
        write(address + 0x10, 2, HOP);
        write(address + 0x13, 1, 1);
        write(0x84965c, 4, node);
        write(0x849661, 1, 1);
        write(node + 0x22, 1, 0xa3);
        int original = packet(SOURCE, SEQ);
        callUntil(0x5142c, 0x51886, original);
        int record = reg("r0");
        equal("new network frame creates a record", record, TABLE);
        resumeUntil(0x515d0);
        equal("original sender recorded", call(0x5077c, HOP, record), 1);
        call(0x32698, original); // End the fixture's first reception before APS dispatch.
        for (int i = 0; i < 2; i++) {
            int p = packet(SOURCE, SEQ);
            callUntil(0x5142c, 0x516f8, p);
            resumeUntil(RETURN);
            equal("duplicate packet released", read(p + 0xc3, 1) & 1, 0);
            equal("neighbor counted once", read(record + 16, 1), 1);
            equal("observed neighboring sender", call(0x5077c, HOP, record), 1);
            equal("originator does not become a witness", call(0x5077c, SOURCE, record), 0);
        }
        int otherHop = HOP + 1;
        // Model a second known neighbor relaying the same originator's frame.
        write(address + 0x10, 2, otherHop);
        int relayed = packet(SOURCE, SEQ);
        write(relayed + 0x14, 2, otherHop);
        callUntil(0x5142c, 0x516f8, relayed);
        resumeUntil(RETURN);
        equal("both relays recorded", read(record + 16, 1), 2);
        equal("second relay lookup", call(0x5077c, otherHop, record), 1);
        equal("first relay still recorded", call(0x5077c, HOP, record), 1);
        equal("duplicate did not consume another slot", read(USED, 1), 1);
        for (int[] key : new int[][]{{SOURCE + 1, SEQ}, {SOURCE, SEQ + 1}}) {
            int p = packet(key[0], key[1]);
            callUntil(0x5142c, 0x5157c, p);
            equal("fresh broadcast reaches normal processing", read(p + 0xc3, 1) & 1, 1);
            call(0x32698, p);
        }
        for (int tick = 0; tick < 6; tick++) call(AGE);
        equal("original key aged out", call(FIND, SOURCE, SEQ), 0);
        int again = packet(SOURCE, SEQ);
        callUntil(0x5142c, 0x51886, again);
        equal("identical key accepted again after aging", reg("r0"), TABLE);
        resumeUntil(0x515d0);
        call(0x32698, again);
    }

    @Override public void run() throws Exception {
        try {
            lightCommandWindow(2, 0x1234, false);
            lightCommandWindow(2, 0xfffc, true);
            lightCommandWindow(2, 0xffff, true);
            lightCommandWindow(1, 0x1234, true);
            capacity();
            expiry();
            received();
            println("PASS factory network broadcast tracking");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
