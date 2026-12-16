// Exercise factory status transitions with synthetic identities and the original NV record driver.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZNetworkStatus extends C01ZNetworkFlashFixture {
    private static final int OPTIONS = 0x847fe8, JOURNAL = 0x847f18, CLOCK = 0x800740;
    private static final int[][] RECORDS = {{2, 5}, {8, 0x24}, {3, 0x20}, {2, 6}, {9, 0x60}};

    private void initialize() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        startup("c", 0);
        call(0x32618);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
    }

    private int fetch(int namespace, int id, int length) throws Exception {
        return call(0x2ca8c, 1, namespace, id, length, BUFFER);
    }

    private void save(int namespace, int id, int length) throws Exception {
        equal("save test record", call(0x2c694, 1, namespace, id, length, BUFFER), 0);
    }

    private void statusOutput() throws Exception {
        int output = 0x845ed8, current = 0x847f02;
        equal("no character sink at fixture startup", read(output, 4), 0);
        write(current, 1, 2);
        callUntil(0x236f4, 0x26ddc, 3);
        equal("status stored before output", read(current, 1), 3);
        equal("raw status byte", reg("r0"), 3);
        resumeUntil(0x26dee);
        resumeUntil(0x2370e);

        // Install a return-only observer and compare repeated and changed status.
        write(output, 4, 0x2bf49);
        callUntil(0x236f4, 0x23704, 3);
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        equal("duplicate goes directly to epilogue", (int)cpu.getExecutionAddress().getOffset(), 0x23754);
        resumeUntil(RETURN);
        callUntil(0x236f4, 0x26df4, 5);
        equal("status observer pointer", reg("r3"), 0x2bf49);
        resumeUntil(0x2bf48);
        equal("single byte received by observer", reg("r0"), 5);
        resumeUntil(0x2370e);
        write(output, 4, 0);
    }

    private void commissioningResetAction(boolean cleanup) throws Exception {
        initialize();
        try {
            write(read(0x2636c, 4), 1, cleanup ? 1 : 0);
            write(0x847ddd, 1, (read(0x847ddd, 1) & ~1) | 4);
            callUntil(0x26338, cleanup ? 0x25738 : 0x23890);
            if (cleanup) {
                equal("clear send queue selector", reg("r0"), 0);
                equal("clear send queue argument", reg("r1"), 0);
                resumeUntil(0x234ac);
                resumeUntil(0x23890);
            }
            resumeUntil(cleanup ? 0x26360 : 0x26348);
            equal("requested status after commissioning preparation", reg("r0"), 12);
            if (cleanup) {
                resumeUntil(0x26334);
                equal("post-reset hook returns directly", read(0x26334, 2), 0x0770);
            }
            resumeUntil(RETURN);
            equal("stored status after returning", read(0x847f02, 1), 12);
        } finally { cpu.dispose(); }
    }

    private void commissioningRecordAccess() throws Exception {
        int[][] records = {{1, 2}, {2, 5}, {7, 8}, {7, 9}, {9, 0x60}};
        int state = 0x847ef4, settings = 0x847fc4, gate = 0x847814;
        byte[] initial = cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH);
        for (int[] record : records) {
            write(BUFFER, 4, 256 * record[0] + record[1]);
            save(record[0], record[1], 4);
            equal("seeded commissioning record readable", fetch(record[0], record[1], 4), 0);
        }
        byte[] seeded = cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH);
        write(settings + 0x16, 1, 1);
        write(OPTIONS + 1, 1, 2);
        write(state + 0x14, 4, 12000);
        write(state + 0x18, 4, call(0x20bd8));
        write(state + 0x1d, 1, 1);
        write(state + 0x10, 4, 6500);
        write(state + 0xf, 1, 0);
        callUntil(0x23c84, 0x23cda);
        equal("commissioning poll enables NV read filter", read(gate, 1), 1);
        for (int[] record : records) {
            write(BUFFER, 4, 0x55667788);
            boolean hidden = record[0] != 9;
            equal("filtered record read", fetch(record[0], record[1], 4), hidden ? 3 : 0);
            equal("read result bytes", read(BUFFER, 4), hidden ? 0x55667788 : 256 * record[0] + record[1]);
        }
        if (!java.util.Arrays.equals(seeded, cpu.readMemory(toAddr(NETWORK_FLASH), seeded.length)))
            throw new IllegalStateException("filter changed stored bytes");
        // Feed the next poll its second phase and follow the real clear and timer paths.
        write(state + 0xf, 1, 1);
        write(state + 0xe, 1, 3);
        callUntil(0x23c84, 0x2c108);
        resumeUntil(RETURN);
        equal("next phase restores normal access", read(gate, 1), 0);
        equal("next phase selects channel 11", read(0x847e46, 1), 11);
        for (int[] record : records) {
            equal("record accessible again", fetch(record[0], record[1], 4), 0);
            equal("original value", read(BUFFER, 4), 256 * record[0] + record[1]);
        }
        // The alternate branch consumes a separate one-shot record deletion flag.
        write(settings + 0x16, 1, 0);
        write(settings + 0x18, 1, 1);
        callUntil(0x23c84, 0x2cea8);
        resumeUntil(0x23cb0);
        equal("deletion flag consumed", read(settings + 0x18, 1), 0);
        if (fetch(7, 8, 4) == 0) throw new IllegalStateException("selected record still present");
        equal("adjacent record preserved", fetch(7, 9, 4), 0);
        equal("adjacent value preserved", read(BUFFER, 4), 0x709);
        if (java.util.Arrays.equals(initial, seeded)) throw new IllegalStateException("fixture did not write flash");
    }

    private void startupStatusClass() throws Exception {
        int peer = read(0x4de28, 4), flags = read(0x847ddd, 1);
        int option = read(OPTIONS + 2, 1);
        byte[] previous = cpu.readMemory(toAddr(peer), 8);
        for (int sentinel : new int[]{0, 1}) {
            for (int i = 0; i < 8; i++) write(peer + i, 1, 255);
            if (sentinel == 0) write(peer + 7, 1, 254);
            equal("eight-byte all-ones predicate", call(0x24070), sentinel);
            for (int local : new int[]{0, 1}) {
                write(OPTIONS + 2, 1, local);
                write(0x847ddd, 1, flags | 1);
                equal("factory-new class takes precedence", call(0xe34c), 2);
                write(0x847ddd, 1, flags & ~1);
                equal("underlying status class", call(0x2408c), local);
                equal("application startup class", call(0xe34c), sentinel == 1 ? 3 : local);
            }
        }
        cpu.writeMemory(toAddr(peer), previous);
        write(OPTIONS + 2, 1, option);
        write(0x847ddd, 1, flags);
    }

    private void basicStatusFields() throws Exception {
        int source = read(0x23f48, 4), original = read(source, 1);
        int version = stackAttribute(0, 1, 1);
        for (int flag : new int[]{0, 1}) {
            write(source, 1, flag);
            callUntil(0x23e20, 0x23e1c);
            resumeUntil(0x23e36);
            equal("optional Basic string absent", reg("r0"), 0);
            resumeUntil(0x25910);
            int row = reg("r0");
            equal("report attribute count", read(row + 28, 1), 3);
            int[] ids = {1, 0xffe2, 0xffe4}, values = {version, 0x35, flag};
            for (int i = 0; i < ids.length; i++) {
                int field = row + 32 + i * 12;
                equal("Basic report ID", read(field, 2), ids[i]);
                equal("Basic report type", read(field + 2, 1), 0x20);
                equal("Basic report length", read(field + 3, 1), 1);
                equal("Basic report value", read(field + 4, 1), values[i]);
            }
            equal("selected callback", reg("r1"), flag == 1 ? 0x23245 : 0x231d5);
            equal("selected queue interval", reg("r2"), flag == 1 ? 1000 : 3000);
            resumeUntil(RETURN);
        }
        write(source, 1, original);
    }

    private void persistedOptions() throws Exception {
        call(0x233f4);
        equal("initial signature", read(OPTIONS, 1), 0xaa);
        equal("default flags", read(OPTIONS + 8, 1), 0);
        write(OPTIONS + 8, 1, 3);
        call(0x233cc);
        equal("persisted options", fetch(11, 1, 12), 0);
        equal("complement of flags", read(BUFFER + 4, 1), 0xfc);
        write(0x847fdf, 1, 1);
        write(OPTIONS + 8, 1, 0);
        call(0x233f4);
        equal("restored flags", read(OPTIONS + 8, 1), 3);
        equal("bit one clears runtime flag", read(0x847fdf, 1), 0);
        call(0x239cc);
        equal("bit zero cleared independently", read(OPTIONS + 8, 1), 2);
        equal("updated options persisted", fetch(11, 1, 12), 0);
        equal("updated flag byte", read(BUFFER + 8, 1), 2);
        call(0x239a8);
        equal("15-minute mark timer active", read(0x845104 + 28, 1), 1);
        equal("mark deadline in milliseconds", read(0x845250 + 28 * 8 + 4, 4), 900000);
        write(CLOCK, 4, 16000);
        call(0x260bc, 28); // Dispatch the registered slot explicitly.
        equal("mark set by callback", read(OPTIONS + 8, 1), 3);
        equal("mark persisted", fetch(11, 1, 12), 0);
        equal("both bits on disk", read(BUFFER + 8, 1), 3);
        call(0x239cc);
        call(0x23468);
        equal("journal disabled", read(OPTIONS + 2, 1), 1);
        equal("suppressed journal result", call(0x25c2c, 0x16), 1);
        equal("no journal row while disabled", read(JOURNAL + 4, 1), 0);
        call(0x23480);
        equal("journal enabled", read(OPTIONS + 2, 1), 0);
    }

    private void seedRecords() throws Exception {
        for (int[] key : RECORDS) {
            write(BUFFER, 4, key[0] * 256 + key[1]);
            save(key[0], key[1], 4);
            equal("read seeded record", fetch(key[0], key[1], 4), 0);
        }
        write(0x848eec, 2, 0x2345); // First group and scene records.
        write(0x848534, 2, 0x3412);
    }

    private void verifyRecords(boolean broad) throws Exception {
        for (int i = 0; i < RECORDS.length; i++) {
            int[] key = RECORDS[i];
            boolean removed = i < 2 || (broad && key[0] != 9);
            int status = fetch(key[0], key[1], 4);
            if (removed && status == 0) throw new IllegalStateException("record still present: " + i);
            if (!removed) {
                equal("unselected record present", status, 0);
                equal("unselected value intact", read(BUFFER, 4), key[0] * 256 + key[1]);
            }
        }
        equal("group RAM cleared", read(0x848eec, 2), 0xffff);
        equal("scene RAM cleared", read(0x848534, 2), 0xfe00);
        equal("identity still readable", call(0x23320, BUFFER), 1);
        equal("invalid PAN marker in identity", read(BUFFER, 2), 0xffff);
    }

    private void transition(int status, int second) throws Exception {
        write(CLOCK, 4, second * 16000000);
        call(0x236f4, status);
        equal("current status", read(0x847f02, 1), status);
    }

    private void transitions() throws Exception {
        transition(6, 1);
        transition(6, 2);
        transition(9, 3);
        equal("commissioning marker", read(OPTIONS + 1, 1), 2);
        seedRecords();
        write(CLOCK, 4, 4 * 16000000);
        call(0x234fc, 8); // Isolate cleanup before the light callback opens a new window.
        equal("loss marker", read(OPTIONS + 1, 1), 1);
        verifyRecords(false);
        seedRecords();
        write(CLOCK, 4, 5 * 16000000);
        call(0x234fc, 10);
        equal("alternate loss marker", read(OPTIONS + 1, 1), 0);
        verifyRecords(true);
        equal("read persisted journal", fetch(11, 2, 100), 0);
        int[] seconds = {1, 3, 4}, codes = {0x11, 0x12, 0x13};
        for (int i = 0; i < codes.length; i++) {
            equal("event time", read(BUFFER + 5 * i, 4), seconds[i]);
            equal("event code", read(BUFFER + 5 * i + 4, 1), codes[i]);
        }
        equal("no extra journal row", read(BUFFER + 19, 1), 0);
        equal("options survived cleanup", fetch(11, 1, 12), 0);
        equal("persisted loss marker", read(BUFFER + 1, 1), 0);
    }

    private void joinedIdentity() throws Exception {
        write(0x847ddd, 1, 4);
        write(0x847e64, 2, 0x1234);
        write(0x847e66, 2, 0x4567);
        write(0x847e46, 1, 15);
        write(0x847e5c, 4, 0x12345678);
        write(0x847e60, 4, 0x10203040);
        call(0x235e8, 1);
        write(OPTIONS + 1, 1, 2);
        equal("restoration branch enabled", call(0x23340), 1);
        call(0x23a30); // No saved identity yet.
        equal("network identity saved", call(0x23320, BUFFER), 1);
        equal("PAN ID", read(BUFFER, 2), 0x1234);
        equal("initial short address", read(BUFFER + 2, 2), 0x4567);
        call(0x487b4);
        write(0x848eec, 2, 0x2345);
        call(0x484e0); // Save a group and a scene with the real record layouts.
        write(0x848534, 2, 0x0101);
        call(0x2dcb4);
        write(0x8483e8, 1, 1);
        write(0x8483f5, 2, 100);
        write(0x848409, 4, 0x12121212);
        call(0x2dc2c);
        call(0x410f8);
        call(0x487b4);
        write(0x8483f5, 2, 0);
        write(0x847e66, 2, 0x6789);
        call(0x23a30);
        equal("group restored on same PAN", read(0x848eec, 2), 0x2345);
        equal("scene restored on same PAN", read(0x848534, 2), 0x0101);
        equal("report configuration count before enabling slot", call(0x3f9c0), 0);
        write(0x848411, 1, 1);
        equal("active reporting configuration count", call(0x3f9c0), 1);
        equal("report configuration restored", read(0x8483f5, 2), 100);
        equal("per-report runtime field cleared", read(0x848409, 4), 0);
        equal("saved identity still present", call(0x23320, BUFFER), 1);
        equal("saved short address after same-PAN join", read(BUFFER + 2, 2), 0x4567);
        int[][] joinRecords = {{1, 2}, {1, 3}, {2, 6}};
        for (int[] key : joinRecords) {
            write(BUFFER, 4, key[0] * 256 + key[1]);
            save(key[0], key[1], 4);
            equal("join record present before PAN change", fetch(key[0], key[1], 4), 0);
        }
        call(0x236a4, 1);
        write(CLOCK, 4, 16000 * 300);
        call(0x23458); // Successful full Basic interview.
        equal("full interview recorded before PAN change", read(0x845ce0, 4), 300);
        write(0x847e64, 2, 0x5678);
        call(0x23a30);
        equal("identity saved after PAN change", call(0x23320, BUFFER), 1);
        equal("completed interview keeps readiness across changed PAN", read(OPTIONS + 8, 1) & 2, 2);
        equal("updated PAN", read(BUFFER, 2), 0x5678);
        equal("updated short address", read(BUFFER + 2, 2), 0x6789);
        equal("group cleared on new PAN", read(0x848eec, 2), 0xffff);
        equal("scene cleared on new PAN", read(0x848534, 2), 0xfe00);
        for (int[] key : joinRecords) {
            if (fetch(key[0], key[1], 4) == 0)
                throw new IllegalStateException("join record survived PAN change: " + key[0] + "/" + key[1]);
        }
        call(0x2dd20);
        call(0x3f990); // No saved reporting configuration remains.
        equal("empty reporting table", read(0x8483e8, 1), 0);
        for (int i = 0; i < 8 * 41; i++)
            equal("cleared reporting slot", read(0x8483e9 + i, 1), 0);
        equal("new commissioning window", call(0x23578, 60000), 1);
        equal("window clears interview timestamp", read(0x845ce0, 4), 0);
        write(0x847e64, 2, 0x789a);
        call(0x23a30);
        equal("new PAN before interview clears readiness", read(OPTIONS + 8, 1) & 2, 0);
        equal("updated option available in flash", fetch(11, 1, 12), 0);
        equal("cleared readiness persisted", read(BUFFER + 8, 1) & 2, 0);
    }

    private void identifyOnTransition() throws Exception {
        int config = read(0x847fb8, 4);
        if (config == 0) throw new IllegalStateException("missing board configuration");
        int mask = read(0x845d44, 4);
        equal("Identify registered by light startup", mask & 2, 2);
        int previous = read(config, 1);
        for (int[] trial : new int[][]{{2,0,0}, {2,2,2}, {2,2,0}, {5,2,0}}) {
            int status = trial[0], bit = trial[1], kind = trial[2];
            write(0x847f02, 1, 0);
            write(0x845d44, 4, (mask & ~2) | bit);
            write(config, 1, kind);
            callUntil(0x236f4, 0x24618, status);
            equal("network status tests Identify enable bit", reg("r0"), 2);
            resumeUntil(0x23798);
            equal("Identify enabled", reg("r0"), bit == 0 ? 0 : 1);
            boolean identify = bit != 0 && kind != 2;
            if (identify) {
                resumeUntil(0x24fa8);
                equal("requested Identify duration", reg("r0"), 180);
            }
            resumeUntil(0x2373c);
            equal("Identify countdown in endpoint", stackAttribute(3, 0, 2), identify ? 180 : 0);
            if (identify) call(0x24fa8, 0);
        }
        write(config, 1, previous);
        write(0x845d44, 4, mask);
    }

    private int diagnosticCount(int key) {
        int base = read(0x1fbb8, 4);
        for (int i = 0; i < 16; i++)
            if (read(base + i * 8 + 4, 4) == key) return read(base + i * 8, 4);
        return 0;
    }

    private void postLocalStatus(int peer, int status, boolean observed) throws Exception {
        int p = call(0x14c8);
        int key = (peer << 16) | status;
        int before = diagnosticCount(key);
        if (observed) {
            callUntil(0x4d440, 0x4d490, p, peer, status);
            equal("registered stack observer", reg("r3"), 0x24e39);
            equal("observer receives a stack copy", reg("r0"), reg("sp"));
            equal("copied peer", read(reg("r0"), 2), peer);
            equal("copied reason", read(reg("r0") + 2, 1), status);
            resumeUntil(0x1fb70);
            equal("peer and status form the diagnostic key", reg("r0"), key);
            resumeUntil(RETURN);
        } else call(0x4d440, p, peer, status);
        equal("single count per observed status", diagnosticCount(key), before + (observed ? 1 : 0));
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing deferred status");
        equal("deferred device-object callback", read(BUFFER, 4), 0x3798d);
        equal("same packet queued", read(BUFFER + 4, 4), p);
        equal("short address", read(p, 2), peer);
        equal("reason carried in packet", read(p + 2, 1), status);
        call(0x3798c, p);
        equal("status packet released", read(p + 0xc3, 1) & 1, 0);
    }

    private void stackStatusObserver() throws Exception {
        postLocalStatus(0x1234, 0x11, false);
        // Run the part of the application initializer that installs its stock callback table.
        callUntil(0x2543e, 0x25444);
        equal("application observer table", read(0x847a20, 4), 0x593fc);
        for (int[] event : new int[][]{{0x1234,0x11}, {0x1234,0x11}, {0x1234,0x12}, {0x5678,0x11}})
            postLocalStatus(event[0], event[1], true);
        equal("same peer and reason combined", diagnosticCount(0x12340011), 2);
        equal("different reason separate", diagnosticCount(0x12340012), 1);
        equal("different peer separate", diagnosticCount(0x56780011), 1);
    }

    private void commissioningHelpers() throws Exception {
        for (int flags : new int[]{0, 0xa0, 0xa1}) {
            // Use the adjacent stock clear/set operations on the emulated flags.
            call(0x36be0, 0xff);
            call(0x36bcc, flags);
            equal("stored flag pattern", read(0x84781a, 1), flags);
            for (int mask : new int[]{0, 1, 0x80, 0xff})
                equal("queried flags", call(0x36bf4, mask), flags & mask);
            equal("join indication flag predicate", call(0x4de08), flags & 1);
            equal("flag reads preserve the register", read(0x84781a, 1), flags);
        }

        // Exercise the optional local trust-center initializer on a fresh fixture.
        byte[] identity = new byte[]{2, 17, 34, 51, 68, 85, 102, 119};
        cpu.writeMemory(toAddr(0x847e0c), identity);
        int networkFlags = read(0x847ddd, 1), securityFlags = read(0x84da1e, 1);
        call(0x4e0cc);
        if (!java.util.Arrays.equals(identity, cpu.readMemory(toAddr(0x8479fe), 8)))
            throw new IllegalStateException("trust center address differs from the local address");
        equal("network mode flags", read(0x847ddd, 1), networkFlags | 0x10);
        equal("security mode flags", read(0x84da1e, 1), securityFlags | 2);

        // Follow the callback lookup and call used after an accepted Update Device indication.
        write(BUFFER + 9, 2, 0x1234);
        cpu.writeMemory(toAddr(BUFFER + 32), identity);
        cpu.writeRegister("r5", BUFFER);
        cpu.writeRegister("r6", BUFFER + 32);
        cpu.writeRegister("pc", 0x4d10e);
        resumeUntil(0x4d154);
        equal("initialized proxy observer", reg("r3"), 0x355d9);
        resumeUntil(0x355d8);
        equal("observer short address", reg("r0"), 0x1234);
        equal("observer extended address argument", reg("r1"), BUFFER + 32);
        resumeUntil(0x4d128);

        byte[] saved = new byte[59];
        for (int i = 0; i < saved.length; i++) saved[i] = (byte)(0x31 + i);
        cpu.writeMemory(toAddr(BUFFER), saved);
        callUntil(0x538e8, 0x53604, BUFFER);
        equal("original buffer for saved command", reg("r0"), BUFFER);
        equal("saved leave request handle", reg("r3"), 0xc6);
        for (int i = 0; i < saved.length; i++) {
            int offset = i < 32 ? reg("r1") + i : reg("r2") + i - 32;
            equal("copied saved command byte", read(offset, 1), saved[i] & 255);
        }
    }

    @Override public void run() throws Exception {
        initialize();
        try {
            commissioningHelpers();
        } finally { cpu.dispose(); }
        commissioningResetAction(false);
        commissioningResetAction(true);
        initialize();
        try {
            commissioningRecordAccess();
        } finally { cpu.dispose(); }
        initialize();
        try {
            startupStatusClass();
            basicStatusFields();
            persistedOptions();
            transitions();
            statusOutput();
        } finally { cpu.dispose(); }
        initialize();
        try {
            stackStatusObserver();
            identifyOnTransition();
            joinedIdentity();
            println("PASS factory network status, journal and persisted records");
        } finally { cpu.dispose(); }
    }
}
