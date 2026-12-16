// Replay stock restart and counter checkpoints with synthetic, memory-backed flash.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZFrameCounter extends C01ZNetworkFlashFixture {
    private static final int BANK = 0xe0000, PAGE = 4096, STATE = 0x8479c8;
    private static final int COUNTER = STATE + 4, NETWORK = 0x847e00, BDB = 0x8478f8;

    private void open(byte[] savedFlash) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        if (savedFlash != null) cpu.writeMemory(toAddr(NETWORK_FLASH), savedFlash);
        startup("c", 0);
    }

    private byte[] flash() {
        return cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH);
    }

    private void stored(int value, int bank, int next) throws Exception {
        write(BUFFER, 4, -1);
        equal("read active counter bank", call(0x2ce08, BUFFER), 0);
        equal("factory loader returned saved value", read(BUFFER, 4), value);
        equal("scan populated bank", call(0x2cb4c, 4, bank, BUFFER, BUFFER + 4), 0);
        equal("latest value", read(BUFFER, 4), value);
        equal("next journal location", read(BUFFER + 4, 4), next);
    }

    private void materialSelection() throws Exception {
        // Model two entirely synthetic slots. Only presence and lookup order are observable here.
        for (int selector = 0; selector < 2; selector++) {
            int current = STATE + 0x10 + selector * 18;
            int alternate = STATE + 0x10 + (1 - selector) * 18;
            cpu.writeMemory(toAddr(current), new byte[18]);
            cpu.writeMemory(toAddr(alternate), new byte[18]);
            write(STATE + 0x3e, 1, 0x95 | selector << 5);
            write(current + 16, 1, 0xff);
            write(alternate + 16, 1, 0);
            write(alternate + 15, 1, 1);
            equal("entire current slot empty", call(0x4e5a4, current), 1);
            equal("populated alternate does not make current present", call(0x4e5c0), 0);
            for (int i = 0; i < 16; i++) {
                write(current + i, 1, 1);
                equal("one populated byte anywhere", call(0x4e5a4, current), 0);
                equal("current material is present", call(0x4e5c0), 1);
                write(current + i, 1, 0);
            }
            equal("current sequence", call(0x4e5f4, 255), current);
            equal("alternate sequence", call(0x4e5f4, 0), alternate);
            equal("unknown sequence", call(0x4e5f4, 1), 0);
            write(alternate + 16, 1, 255);
            equal("matching sequences prefer current", call(0x4e5f4, 255), current);
            equal("lookup leaves selector intact", read(STATE + 0x3e, 1), 0x95 | selector << 5);
        }
    }

    private void configureMaterial() throws Exception {
        int first = STATE + 0x10, second = first + 18;
        byte[] sample = new byte[16];
        sample[15] = 0x23;
        int configured = read(0x329b8, 4);
        cpu.writeMemory(toAddr(configured), sample);
        callUntil(0x32974, 0x4e4f0);
        equal("uses configured material", reg("r0"), configured);
        equal("initial slot index", reg("r1"), 0);
        resumeUntil(RETURN);
        if (!Arrays.equals(sample, cpu.readMemory(toAddr(first), 16)))
            throw new IllegalStateException("startup slot contents differ");
        equal("initial slot sequence and metadata", read(first + 16, 2), 0x0100);
        cpu.writeMemory(toAddr(configured), new byte[16]);
        callUntil(0x32974, 0x3211c);
        resumeUntil(0x4e4f0);
        equal("generated material goes to slot zero", reg("r1"), 0);
        resumeUntil(RETURN);

        sample[0] = 0x42;
        cpu.writeMemory(toAddr(BUFFER), sample);
        call(0x4e4f0, BUFFER, 1, 3);
        if (!Arrays.equals(sample, cpu.readMemory(toAddr(second), 16)))
            throw new IllegalStateException("alternate slot contents differ");
        equal("alternate sequence and metadata", read(second + 16, 2), 0x0301);
        write(STATE + 0x3e, 1, 0x95);
        write(COUNTER, 4, 12345);
        for (int index : new int[]{1, 0}) {
            call(0x4e56c, index);
            equal("selected slot", read(STATE + 0x3e, 1), 0x95 | index << 5);
            equal("selected sequence", read(STATE + 0x3f, 1), index);
            equal("startup selection preserves counter", read(COUNTER, 4), 12345);
        }

        byte[] alternateBefore = cpu.readMemory(toAddr(second), 18);
        call(0x4e56c, 1);
        write(first + 16, 1, 17);
        call(0x33a8c, BUFFER);
        if (!Arrays.equals(sample, cpu.readMemory(toAddr(first), 16)))
            throw new IllegalStateException("first slot replacement differs");
        equal("replacement sequence", read(first + 16, 1), 0);
        equal("replacement activates first slot", read(STATE + 0x3e, 1), 0x95);
        equal("active sequence after replacement", read(STATE + 0x3f, 1), 0);
        if (!Arrays.equals(alternateBefore, cpu.readMemory(toAddr(second), 18)))
            throw new IllegalStateException("replacement changed alternate slot");
    }

    private void securityMode() throws Exception {
        for (int mode : new int[]{1, 0, 1}) {
            call(0x4e744, mode);
            equal("mode flag", read(STATE + 0x43, 1), 1 - mode);
            equal("mode predicate", call(0x4de14), mode);
            for (int i = 0; i < 8; i++)
                equal("peer address after mode change", read(STATE + 0x36 + i, 1), mode == 1 ? 255 : 0);
        }
    }

    // Synthetic peers share the low 32 bits so a short-address comparison cannot pass.
    private void peerAddress(int at, int peer) {
        write(at, 4, 0x44000002);
        write(at + 4, 4, 0x22000000 + peer);
    }

    private void addPeer(int peer) throws Exception {
        peerAddress(BUFFER, peer);
        byte[] sample = new byte[16];
        Arrays.fill(sample, (byte)peer);
        cpu.writeMemory(toAddr(BUFFER + 32), sample);
        callUntil(0x4e534, 0x4cf84, BUFFER, BUFFER + 32, 2, 0);
        int record = reg("r0");
        equal("record status", read(record + 24, 1), 2);
        equal("record type", read(record + 25, 1), 0);
        equal("new outgoing counter", read(record + 28, 4), 0);
        equal("new incoming counter", read(record + 32, 4), 0);
        resumeUntil(RETURN);
    }

    private void checkPeer(int peer, boolean present) throws Exception {
        peerAddress(BUFFER, peer);
        int output = BUFFER + 128;
        equal("lookup result", call(0x4cfb8, BUFFER, output), present ? 0 : 3);
        if (present) {
            equal("peer upper address", read(output + 4, 4), 0x22000000 + peer);
            for (int i = 0; i < 16; i++)
                equal("peer-specific record", read(output + 8 + i, 1), peer);
        }
    }

    private void peerPage(int start, int limit, int total, int... peers) throws Exception {
        int count = BUFFER + 32, out = BUFFER + 128;
        write(count, 1, 99);
        write(out + peers.length * 8, 1, 0xa5);
        equal("enumeration returns total", call(0x4d370, start, limit, count, out), total);
        equal("addresses on page", read(count, 1), peers.length);
        for (int i = 0; i < peers.length; i++) {
            equal("enumerated low address", read(out + 8 * i, 4), 0x44000002);
            equal("enumerated high address", read(out + 8 * i + 4, 4), 0x22000000 + peers[i]);
        }
        equal("byte beyond address list", read(out + peers.length * 8, 1), 0xa5);
    }

    private void savedPeerRecords() throws Exception {
        open(null);
        equal("empty pair table", call(0x4d2c4), 0);
        for (int peer = 1; peer <= 3; peer++) {
            addPeer(peer);
            equal("save increments live count", read(STATE + 0x34, 2), peer);
        }
        // Factory 101 forces replacement semantics for module 7, item 8.
        // Its in-memory save count can therefore exceed the number of live records.
        checkPeer(1, false);
        checkPeer(2, false);
        checkPeer(3, true);
        peerPage(0, 3, 3, 3);
        open(flash());
        equal("recount after reboot", call(0x4d2c4), 1);
        checkPeer(1, false);
        checkPeer(2, false);
        checkPeer(3, true);
        peerPage(0, 3, 1, 3);
        peerPage(1, 1, 1);
        peerPage(0, 0, 1);
        peerAddress(BUFFER, 2);
        equal("replaced peer is absent", call(0x4d158, BUFFER), 3);
        equal("unsuccessful delete preserves count", read(STATE + 0x34, 2), 1);
        peerAddress(BUFFER, 3);
        equal("remove remaining peer", call(0x4d158, BUFFER), 0);
        equal("deletion updates live count", read(STATE + 0x34, 2), 0);
        equal("repeat deletion reports missing", call(0x4d158, BUFFER), 3);
        open(flash());
        equal("deletion survives reboot", call(0x4d2c4), 0);
        checkPeer(3, false);
    }

    private void stageSequence() throws Exception {
        for (int active = 0; active < 2; active++) {
            open(null);
            call(0x32618);
            int current = STATE + 0x10 + active * 18;
            int alternate = STATE + 0x10 + (1 - active) * 18;
            int sequence = active == 0 ? 17 : 255, next = (sequence + 1) & 255;
            write(STATE + 0x3e, 1, active << 5);
            write(STATE + 0x3f, 1, sequence);
            byte[] original = cpu.readMemory(toAddr(current), 18);
            int request = call(0x14c8);
            byte[] sample = new byte[16];
            Arrays.fill(sample, (byte)(0x23 + active));
            write(request + 8, 1, 1);
            cpu.writeMemory(toAddr(request + 9), sample);
            call(0x4e104, request);
            equal("next sequence in request", read(request + 26, 1), next);
            equal("next sequence in alternate slot", read(alternate + 16, 1), next);
            equal("alternate slot type", read(alternate + 17, 1), 1);
            if (!Arrays.equals(sample, cpu.readMemory(toAddr(alternate), 16))
                    || !Arrays.equals(original, cpu.readMemory(toAddr(current), 18)))
                throw new IllegalStateException("staging wrote the wrong slot");
            equal("staging preserves active sequence", read(STATE + 0x3f, 1), sequence);
            equal("staging preserves selector", read(STATE + 0x3e, 1), active << 5);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing staged request");
            equal("stock deferred handler", read(BUFFER, 4), 0x4c8b5);
            equal("deferred request is original", read(BUFFER + 4, 4), request);
            call(0x32698, request);
        }
    }

    private void changeSequence() throws Exception {
        open(null);
        write(STATE + 0x20, 1, 255);
        write(STATE + 0x32, 1, 0);
        write(STATE + 0x3f, 1, 255);
        write(STATE + 0x3e, 1, 0x15);
        write(COUNTER, 4, 12345);
        byte[] before = flash();
        call(0x4e310, 255);
        equal("repeat selection preserves counter", read(COUNTER, 4), 12345);
        if (!Arrays.equals(before, flash())) throw new IllegalStateException("repeat selection wrote flash");
        callUntil(0x4d434, 0x4e310, 0);
        equal("sequence forwarded by switch indication", reg("r0"), 0);
        resumeUntil(RETURN);
        equal("alternate slot selected on sequence wrap", read(STATE + 0x3e, 1), 0x35);
        equal("new sequence", read(STATE + 0x3f, 1), 0);
        equal("new outgoing counter", read(COUNTER, 4), 0);
        equal("first journal entry after a sequence change", read(BANK + 4, 4), 0);
        stored(1024, 0, BANK + 8);
        open(flash());
        equal("selection persisted", call(0x4c074), 0);
        equal("restored selector", read(STATE + 0x3e, 1), 0x35);
        equal("restored sequence", read(STATE + 0x3f, 1), 0);
    }

    private void startupState() throws Exception {
        write(BUFFER, 4, 0x12345678);
        equal("no counter bank", call(0x2ce08, BUFFER), 3);
        equal("no partial output on missing item", read(BUFFER, 4), 0x12345678);
        equal("missing security state", call(0x4c074), 3);
        equal("selector propagates missing item", call(0x4c090), 3);
        write(COUNTER, 4, -1);
        call(0x4e694, 1);
        equal("startup without journal initializes counter", read(COUNTER, 4), 0);
        equal("startup default word", read(STATE, 4), 5000);

        // Exercise just the nonsecret fields of an invented state record.
        for (int selector = 0; selector <= 1; selector++) {
            write(STATE + 0x3e, 1, 0x95 | selector << 5);
            write(COUNTER, 4, 0x1800);
            call(0x4c058);
            write(STATE + 0x3e, 1, 0);
            equal("saved material selector", call(0x4c090), selector);
            equal("selector leaves working state alone", read(STATE + 0x3e, 1), 0);
            equal("reload saved state", call(0x4c074), 0);
            equal("restored selector byte", read(STATE + 0x3e, 1), 0x95 | selector << 5);
        }

        call(0x2ccc0, 0x2400);
        stored(0x2400, 0, BANK + 8);
        open(flash());
        callUntil(0x4e694, 0x4c074, 1);
        resumeUntil(0x2ce08);
        resumeUntil(RETURN);
        equal("startup restores journal over older saved state counter", read(COUNTER, 4), 0x2400);
        equal("retained selector across restart", call(0x4c090), 1);

        callUntil(0x483c4, 0x2ccc0, 1);
        equal("repower checkpoint", reg("r0"), 0x2800);
        resumeUntil(RETURN);
        equal("live counter after repower", read(COUNTER, 4), 0x2800);
        stored(0x2800, 0, BANK + 12);
        byte[] saved = flash();
        int retained = 0x128a3456;
        callUntil(0x483c4, 0x2bf18, 0);
        for (int i = 3; i >= 0; i--) {
            resumeUntil(0x115c);
            equal("analog register read", read(read(0x1170, 4), 1), 0x36 + i);
            write(read(0x1178, 4), 1, retained >>> (8 * i));
            resumeUntil(0x1168);
        }
        resumeUntil(RETURN);
        equal("retained counter path", read(COUNTER, 4), retained);
        if (!Arrays.equals(saved, flash())) throw new IllegalStateException("unexpected flash change on retained path");
    }

    private void periodicCheckpoint() throws Exception {
        int next = BANK + 12;
        for (int[] sample : new int[][]{{0x2800, 0, 0}, {0x2800, 1, 1}, {0x2802, 1, 0},
                                        {0x2800, 1, 0}, {0x2801, 1, 0}}) {
            write(COUNTER, 4, sample[0]);
            write(NETWORK + 0xb6, 1, sample[1]);
            write(BDB + 0x27, 1, sample[2]);
            callUntil(0x32c08, 0x4e63c);
            resumeUntil(0x32c0c);
            boolean due = sample[0] == 0x2800 && sample[1] == 1 && sample[2] == 0;
            equal("idle checkpoint increment", read(COUNTER, 4), sample[0] + (due ? 1 : 0));
            if (due) next += 4;
            stored(next == BANK + 12 ? 0x2800 : 0x2801, 0, next);
        }
    }

    private void commissioningRestart() throws Exception {
        open(null);
        call(0x32618);
        write(COUNTER, 4, 0x2400);
        write(BDB + 0x2b, 1, 2);
        write(NETWORK + 0x9a, 1, 0);
        callUntil(0x47730, 0x2ccc0);
        equal("commissioning saves outgoing count", reg("r0"), 0x2400);
        resumeUntil(0x4c058);
        resumeUntil(0x32958);
        resumeUntil(0x500f8);
        resumeUntil(RETURN);
        equal("commissioning clears factory-new flag in BDB", read(BDB + 0x2b, 1) & 2, 0);
        equal("sets commissioning mode bit", read(NETWORK + 0x9a, 1) & 2, 2);
        stored(0x2400, 0, BANK + 8);

        open(flash());
        call(0x32618);
        call(0x1fc3c);
        call(0x361dc, 0); // Model an already commissioned device.
        callUntil(0x2510c, 0x47e00);
        equal("application requests repower path", reg("r3"), 1);
        resumeUntil(0x4e694);
        resumeUntil(0x483c4);
        equal("stack has restored the prior count", read(COUNTER, 4), 0x2400);
        resumeUntil(0x4834c);
        equal("advanced value before router start", read(COUNTER, 4), 0x2800);
        stored(0x2800, 0, BANK + 12);
    }

    private void bankSwitch() throws Exception {
        // Seed a full bank with ordinary sequential entries; exercise the actual rollover writer.
        int last = 0;
        for (int offset = 4; offset < PAGE; offset += 4) {
            last = 0x3000 + (offset / 4) * 1024;
            write(BANK + offset, 4, last);
        }
        stored(last, 0, BANK + PAGE);
        call(0x2ccc0, last + 1024);
        equal("previous checkpoint carried into new bank", read(BANK + PAGE + 4, 4), last);
        stored(last + 1024, 1, BANK + PAGE + 12);
        open(flash());
        stored(last + 1024, 1, BANK + PAGE + 12);
    }

    @Override public void run() throws Exception {
        try {
            open(null);
            configureMaterial();
            securityMode();
            materialSelection();
            open(null);
            startupState();
            periodicCheckpoint();
            bankSwitch();
            commissioningRestart();
            changeSequence();
            savedPeerRecords();
            stageSequence();
            println("PASS factory frame counter restart and bank rollover");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
