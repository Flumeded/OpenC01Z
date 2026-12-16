// Exercise a known-network rejoin through an empty MAC scan and the ZDO retry timer.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZRejoin extends C01ZNetworkFlashFixture {
    private static final int NWK_PUMP = 0x4f5e8, TIMER = 0x84da38;
    private static final int CURRENT = 1 << 15, ALL = 0x07fff800;

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        call(0x33c1c); // Device-object endpoint and configuration defaults.
        write(0x847ddd, 1, 4);
        write(0x847e46, 1, 15);
        write(0x847e75, 1, 2); // Zigbee PRO stack profile.
        write(0x847e66, 2, 0x6789);
        write(0x847e16, 2, 0x3456); // Former parent.
        write(0x847e18, 2, 0x2345); // Known PAN.
        write(0x847e5c, 4, 0x12345678);
        write(0x847e60, 4, 0x10203040);
        write(0x84da0c, 4, ALL);
        equal("default retry interval", call(0x36c3c), 0);
        equal("default retry count", call(0x36c6c), 0);
        equal("default backoff", call(0x36c84), 0);
        equal("default maximum backoff", call(0x36c9c), 0);
    }

    @Override protected byte[] readFlash(int address, int size) {
        if (address == 0xfd000) {
            byte[] record = new byte[size];
            java.util.Arrays.fill(record, (byte)0xff);
            return record;
        }
        return super.readFlash(address, size);
    }

    @Override protected void programFlash(int address, byte[] bytes) {
        if (address >= 0xfc000 && address < 0xfd000) {
            equal("single boot journal append", bytes.length, 1);
            equal("erased journal destination", read(address, 1), 255);
            write(address, 1, bytes[0]);
            return;
        }
        super.programFlash(address, bytes);
    }

    private void setRetries(int interval, int count, int backoff, int cap) throws Exception {
        call(0x36c30, interval);
        call(0x36c60, count);
        call(0x36c78, backoff);
        call(0x36c90, cap);
        equal("setter interval", call(0x36c3c), interval);
        equal("setter burst count", call(0x36c6c), count);
        equal("setter backoff", call(0x36c84), backoff);
        equal("setter cap", call(0x36c9c), cap);
    }

    private void stackStartup(boolean saved, int macStatus) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        outboundFrame = null;
        initializeErasedNetworkFlash();
        byte[] journal = new byte[4096];
        java.util.Arrays.fill(journal, (byte)0xff);
        cpu.writeMemory(toAddr(0xfc000), journal);
        startup("c", 0);
        call(0x32618);
        if (saved) {
            byte[] record = new byte[0xc0];
            record[0x18] = 0x45; // Synthetic PAN and local short address.
            record[0x19] = 0x23;
            record[0x1a] = 0x34;
            record[0x1b] = 0x12;
            record[0x46] = 15;
            record[0x50] = 23; // Distinguish retained settings from new-network defaults.
            record[0x56] = 3;
            record[0x57] = 9;
            record[0x73] = 2;
            record[0x5c] = 0x56;
            record[0x5d] = 0x34;
            cpu.writeMemory(toAddr(BUFFER), record);
            equal("save synthetic network record", call(0x2c694, 1, 0, 1, record.length, BUFFER), 0);
        }
        setRetries(17, 3, 21, 60);
        write(0x800540, 1, 4); // Peripheral completion flag. No radio traffic is modeled.
        write(0x801225, 3, 0x000040); // Start with a distinct radio power code.
        callUntil(0x25410, 0x10964);
        cpu.writeRegister("pc", reg("lr")); // Single-white profile and endpoints already installed.
        resumeUntil(0x36818);
        equal("interval before ZDO defaults", read(0x8483b6, 2), 17);
        equal("burst before ZDO defaults", read(0x8483be, 1), 3);
        equal("backoff before ZDO defaults", read(0x8483ba, 2), 21);
        equal("cap before ZDO defaults", read(0x8483bc, 2), 60);
        resumeUntil(0x253ec); // Return from stack initialization to endpoint setup.
        equal("interval after ZDO defaults", read(0x8483b6, 2), 0);
        equal("burst after ZDO defaults", read(0x8483be, 1), 0);
        equal("backoff after ZDO defaults", read(0x8483ba, 2), 0);
        equal("cap after ZDO defaults", read(0x8483bc, 2), 0);
        resumeUntil(0x3c7e8);
        int registry = read(0x8483d8 + 8, 4), capacity = read(0x847844, 1);
        if (capacity < 11 || registry == 0) throw new IllegalStateException("uninitialized cluster storage");
        resumeUntil(0x3c848);
        equal("initial cluster count", read(0x8483df, 1), 0);
        for (int i = 0; i < capacity; i++) {
            int row = registry + i * 16;
            for (int j = 0; j < 12; j += 4) equal("empty cluster pointers", read(row + j, 4), 0);
            equal("unused cluster and endpoint", read(row + 12, 4), 0x00feffff);
        }
        resumeUntil(0x246b8);
        equal("empty post-registration startup hook", read(0x246b8, 2), 0x0770);
        equal("application registered eleven cluster rows", read(0x8483df, 1), 11);
        int gp = registry + 10 * 16;
        equal("application GP endpoint", read(gp + 14, 1), 242);
        equal("application GP cluster", read(gp + 12, 2), 0x21);
        equal("application GP handler", read(gp + 4, 4), 0x25eb1);
        resumeUntil(0x3c8ca);
        equal("GP registration function", reg("ip"), 0x436e9);
        equal("GP registration endpoint", reg("r0"), 242);
        equal("GP application callback offered", reg("r3"), 0x2fb25);
        resumeUntil(0x3c8be);
        equal("existing cluster registration retained", reg("r0"), 0x8a);
        resumeUntil(RETURN);
        int proxyCallbacks = read(0x847a68, 4);
        equal("installed GP stack callbacks", proxyCallbacks, 0x843560);
        equal("GP lookup callback at startup", read(proxyCallbacks + 8, 4), 0x3510d);
        int observer = read(0x2f77c, 4);
        equal("same observer for commissioning commands", read(0x2fed4, 4), observer);
        equal("same observer for channel requests", read(0x35fb4, 4), observer);
        equal("optional GP application observers at startup", read(observer, 4), 0);
        equal("GP handler at startup completion", read(gp + 4, 4), 0x25eb1);
        if (read(0x847fbc, 4) == 0) throw new IllegalStateException("missing application descriptor");
        equal("factory-new after startup", read(0x847ddd, 1) & 1, saved ? 0 : 1);
        equal("extended PAN restored or blank", read(0x847e5c, 2), saved ? 0x3456 : 0);
        equal("factory network scan duration", read(0x847eb9, 1), 3);
        equal("factory-new getter before MAC confirmation", call(0x4f6f4), saved ? 0 : 1);
        equal("factory scan spacing", call(0x36cc0), saved ? 200 : 2273);
        equal("factory scan attempts", call(0x36ca8), 2);
        equal("stack startup enables APS-initiated route discovery", read(0x847dde, 1) & 0x10, 0x10);
        equal("startup radio power state", read(0x801225, 3) & 0x1f8040, 0x1f8000);
        equal("factory router age limit", read(0x847e57, 1), 5);
        equal("many-to-one period at startup", read(0x847e56, 1), saved ? 3 : 120);
        equal("no periodic route discovery armed at startup", read(0x8479c0, 4), 0);
        equal("factory link-status period", read(0x847e50, 1), saved ? 23 : 15);
        equal("factory symmetric link costs", read(0x847e79, 1) & 2, saved ? 0 : 2);
        equal("factory address allocation mode", read(0x847e73, 1), 2);
        equal("startup retry interval", call(0x36c3c), 0);
        equal("startup burst count", call(0x36c6c), 0);
        equal("startup backoff base", call(0x36c84), 0);
        equal("startup backoff cap", call(0x36c9c), 0);
        equal("registered device-object callbacks", read(0x847a54, 4), 0x59324);
        equal("registered application callbacks", read(0x847a20, 4), 0x593fc);
        // Test registrations after application and network startup on each boot path.
        int deviceHooks = read(0x847a54, 4);
        equal("reset confirmation has no subscriber", read(deviceHooks + 4, 4), 0);
        equal("permit-join duration has no subscriber", read(deviceHooks + 24, 4), 0);
        equal("MAC beacon and association filter table", read(0x847968, 4), 0);
        equal("Identify registration hook", read(0x845cf4, 4), 0);
        equal("panel scanner notification hook", read(0x845d74, 4), 0);
        equal("battery report completion hook", read(0x845f14, 4), 0);
        equal("status byte output hook", read(0x845ed8, 4), 0);
        for (int event = 0; event < 5; event++)
            equal("application event subscriber " + event, read(0x843328 + event * 12 + 8, 4), 0);

        for (int slot = 0; slot < 16; slot++)
            equal("GPIO application observer " + slot, read(0x845d94 + slot * 20, 4), 0);
        for (int slot = 0; slot < 32; slot++) {
            equal("RAM timer enable " + slot, read(0x845458 + slot, 1), 0);
            equal("RAM timer callback " + slot, read(0x845150 + slot * 8, 4), 0);
        }
        int q = 0x84d360 + 2 * 0x84;
        equal("router start only with saved network", (read(q, 1) - read(q + 1, 1)) & 255, saved ? 1 : 0);
        if (saved) {
            confirmRouterStart(macStatus);
            equal("radio power after restored-network startup", read(0x801225, 3) & 0x1f8040, 0x1f8000);
        }
    }

    private void confirmRouterStart(int macStatus) throws Exception {
        callUntil(NWK_PUMP, 0x54a98);
        int p = reg("r0");
        equal("network start-router request", read(p + 0xc0, 1), 0x79);
        resumeUntil(RETURN);
        if (call(0x32a74, 2, BUFFER) == 0) throw new IllegalStateException("missing MAC start");
        equal("same MAC start buffer", read(BUFFER + 4, 4), p);
        equal("MAC start request", read(p + 0xc0, 1), 0x5a);
        equal("restored PAN for MAC start", read(p + 4, 2), 0x2345);
        equal("local joined bit before MAC reply", read(0x847ddd, 1) & 4, 0);
        write(p, 1, macStatus);
        equal("post MAC start confirmation", call(0x32c14, 1, 0x5b, p), 0);
        call(NWK_PUMP);
        for (int cb : new int[]{0x33c29, 0x36d79}) {
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing startup callback");
            equal("startup confirmation callback", read(BUFFER, 4), cb);
            equal("startup confirmation buffer", read(BUFFER + 4, 4), p);
            equal("MAC start result carried through", read(p, 1), macStatus);
            if (cb == 0x36d79) {
                callUntil(cb & ~1, 0x36e38, p);
                equal("registered BDB result handler", reg("r3"), 0x47b65);
                equal("same result passed to BDB", reg("r0"), p);
                resumeUntil(RETURN);
            } else call(cb & ~1, p);
        }
        equal("joined bit after MAC start result", read(0x847ddd, 1) & 4, macStatus == 0 ? 4 : 0);
        equal("saved configuration survives MAC start result", read(0x847ddd, 1) & 1, 0);
        equal("factory-new getter after MAC result", call(0x4f6f4), 0);
        equal("BDB startup status", read(0x847924, 1), macStatus == 0 ? 0 : 1);
        if (macStatus != 0) equal("diagnostic retains MAC status", read(0x8478f0, 4), macStatus);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing BDB event");
        equal("initialization completion event", read(BUFFER, 4), 0x30931);
        equal("event argument", read(BUFFER + 4, 4), 1);
        callUntil(0x30930, 0x30c20, 1);
        equal("application initialization callback", reg("r3"), 0x30d4d);
        equal("application receives startup result", reg("r0"), macStatus == 0 ? 0 : 1);
        equal("application receives configured flag", reg("r1"), 1);
        resumeUntil(RETURN);
        if (outboundFrame != null) throw new IllegalStateException("unexpected startup application frame");
        int delay = read(0x84da19, 1);
        if (macStatus == 0) {
            if (delay < 10 || delay > 19) throw new IllegalStateException("unexpected parent announcement delay " + delay);
        } else equal("no parent announcement after MAC failure", delay, 0);
        equal("success-only hook A", read(0x847a2c, 4), macStatus == 0 ? 0x30c99 : 0);
        equal("success-only hook B", read(0x8479a0, 4), macStatus == 0 ? 0x30c9d : 0);
        // Independently select the dispatcher's idle, no-mode completion branch.
        write(0x84791f, 1, 0);
        write(0x847e9a, 1, 0);
        callUntil(0x30930, 0x30c20, 2);
        equal("commissioning completion callback", reg("r3"), 0x30ce1);
        equal("no-mode completion status", reg("r0"), 3);
        equal("no-mode completion argument", reg("r1"), 0);
    }

    private int takeScan(int mask) throws Exception {
        call(NWK_PUMP);
        equal("rejoin substate", read(0x847ddf, 1) >>> 4, 7);
        if (call(0x32a74, 2, BUFFER) == 0) throw new IllegalStateException("missing MAC scan");
        int p = read(BUFFER + 4, 4);
        equal("MAC scan request", read(p + 0xc0, 1), 0x55);
        equal("requested channels", read(p, 4), mask);
        equal("active scan", read(p + 4, 1), 1);
        return p;
    }

    private void emptyScan(int mask) throws Exception {
        int p = takeScan(mask);
        // Radio boundary. Return the original buffer with an empty active scan.
        write(p, 1, 0xea); // MAC_NO_BEACON
        write(p + 1, 1, 1);
        equal("posted scan confirmation", call(0x32c14, 1, 0x56, p), 0);
        call(NWK_PUMP);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing join result");
        equal("join result callback", read(BUFFER, 4), 0x37821);
        equal("join result buffer", read(BUFFER + 4, 4), p);
        equal("no eligible network", read(p + 2, 1), 0xc3);
        call(0x37820, p);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing completion");
        equal("completion callback", read(BUFFER, 4), 0x36d79);
        equal("completion status", read(p, 1), 0xc3);
        call(0x36d78, p);
        equal("released scan buffer", read(p + 0xc3, 1) & 1, 0);
        equal("idle after confirmation", read(0x847ddf, 1) >>> 4, 0);
        equal("configuration retained and joined flag clear", read(0x847ddd, 1) & 5, 0);
    }

    private void tryRejoin(boolean configured) throws Exception {
        initialize();
        if (configured) {
            // Synthetic positive control for the timer. Units are seconds or attempts.
            setRetries(2, 2, 3, 5);
        }
        equal("posted initial rejoin", call(0x372d4, 2, CURRENT), 0);
        emptyScan(CURRENT);
        int timer = read(TIMER, 4);
        if (configured) {
            if (timer == 0) throw new IllegalStateException("retry timer missing");
            equal("retry callback", read(timer, 4), 0x37435);
            equal("retry tick interval", read(timer + 8, 4), 16000000);
        } else equal("no automatic retry timer at ZDO defaults", timer, 0);
        int q = 0x84d360 + 2 * 0x84; // Upper layer to NWK.
        int[] attempts = configured ? new int[]{2, 4, 9, 11, 16, 18, 25, 27} : new int[]{};
        int next = 0;
        for (int sec = 1; sec <= 30; sec++) {
            write(0x800740, 4, sec * 16000000);
            call(0x2b53c);
            boolean expected = next < attempts.length && sec == attempts[next];
            equal("queued retries at second " + sec, (read(q, 1) - read(q + 1, 1)) & 255, expected ? 1 : 0);
            if (expected) {
                emptyScan(next == 0 ? CURRENT : ALL);
                next++;
            }
        }
        equal("retry count", next, attempts.length);
    }

    private void beacon(int sender, int panLow, int depth, int quality) throws Exception {
        int p = call(0x14c8);
        if (p == 0) throw new IllegalStateException("no buffer for beacon");
        int body = p + 0x40;
        write(p + 4, 2, 0x2345);
        write(p + 6, 2, 0x0fff); // Beacon order 15. Permit joining is clear.
        write(p + 8, 2, sender);
        write(p + 0x10, 1, 2); // Short address.
        write(p + 0x1c, 1, 15);
        write(p + 0x1f, 1, quality);
        write(p + 0x28, 4, body);
        write(body, 1, 0);
        write(body + 1, 1, 0x22);
        write(body + 2, 1, 4 | (depth << 3)); // Router capacity and depth.
        write(body + 3, 4, panLow);
        write(body + 7, 4, 0x10203040);
        write(body + 11, 2, 0xffff);
        write(body + 13, 1, 0xff);
        equal("posted beacon", call(0x32c14, 1, 0x4c, p), 0);
        call(NWK_PUMP);
    }

    private void selectParent(boolean formerPresent) throws Exception {
        initialize();
        equal("posted single-channel rejoin", call(0x372d4, 2, CURRENT), 0);
        int scan = takeScan(CURRENT);
        beacon(0x3333, 0x22334455, 0, 245);
        equal("foreign extended PAN skipped", call(0x5489c), 0);
        beacon(0x2222, 0x12345678, 1, 48);
        if (formerPresent) beacon(0x3456, 0x12345678, 5, 15);
        equal("matching beacons", call(0x5489c), formerPresent ? 2 : 1);
        int entry = call(0x548a8, 0);
        equal("alternate eligible during closed joining", read(entry + 0x17, 1) & 3, 2);
        equal("alternate link quality", read(entry + 0x19, 1), 48);
        write(scan, 1, 0);
        write(scan + 1, 1, 1);
        equal("posted successful MAC scan", call(0x32c14, 1, 0x56, scan), 0);
        callUntil(NWK_PUMP, 0x50f3c);
        equal("outgoing rejoin command", read(read(reg("sp"), 4), 1), 6);
        equal("rejoin next hop", reg("r2"), formerPresent ? 0x3456 : 0x2222);
    }

    private void joinConfirmationFields() throws Exception {
        initialize();
        call(0x4539c, 20);
        for (int status : new int[]{0, 0xc3}) {
            byte[] blank = new byte[12];
            java.util.Arrays.fill(blank, (byte)0x88);
            cpu.writeMemory(toAddr(BUFFER), blank);
            call(0x534a0, BUFFER, status);
            equal("join confirmation status", read(BUFFER + 2, 1), status);
            equal("join short address", read(BUFFER, 2), status == 0 ? 0x6789 : 0x8888);
            equal("join channel", read(BUFFER + 3, 1), status == 0 ? 20 : 0x88);
            equal("joined extended PAN low", read(BUFFER + 4, 4), status == 0 ? 0x12345678 : 0x88888888);
            equal("joined extended PAN high", read(BUFFER + 8, 4), status == 0 ? 0x10203040 : 0x88888888);
        }
    }

    private void localNetworkRequests() throws Exception {
        initialize();
        write(0x847a5c, 1, 0x7f);
        call(0x364fc);
        equal("start router clears only status bit three", read(0x847a5c, 1), 0x77);
        if (call(0x32a74, 3, BUFFER) == 0) throw new IllegalStateException("missing start request");
        int message = read(BUFFER + 4, 4);
        equal("start router primitive", read(message + 0xc0, 1), 0x79);
        equal("start router parameters", read(message, 3), 15);
        call(0x32698, message);

        for (int mode : new int[]{0, 1}) {
            call(0x36f0c, mode);
            if (call(0x32a74, 3, BUFFER) == 0) throw new IllegalStateException("missing reset request");
            message = read(BUFFER + 4, 4);
            equal("reset primitive", read(message + 0xc0, 1), 0x85);
            equal("reset request mode", read(message, 1), mode);
            call(0x32698, message);
        }
    }

    private void deferredRejoin() throws Exception {
        initialize();
        int phase = read(0x37418, 4) + 0x33;
        int saved = read(phase, 1) & 15;
        write(phase, 1, saved | 0x30); // Simulate another network operation in progress.
        int clock = read(0x800740, 4);
        int slots = read(0x4e3a4, 4), flags = read(0x4e3a8, 4) + 0x31;
        write(slots + 0x20, 1, 8);
        write(slots + 0x32, 1, 9);
        int originalFlags = read(flags, 1);
        write(flags, 1, originalFlags | 0x10);
        call(0x4e310, 10);
        equal("missing sequence with flag set posts no rejoin", call(0x32bcc), 0);
        write(flags, 1, originalFlags & ~0x10);
        call(0x4e310, 10);
        equal("missing sequence with flag clear posts one rejoin", call(0x32bcc), 1);
        callUntil(0x32be8, 0x4ddc4);
        resumeUntil(0x4ddec);
        equal("rejoin rejected while network busy", reg("r0"), 0x8b);
        resumeUntil(RETURN);
        for (int i = 0; i < 2; i++) {
            equal("one scheduled retry", call(0x32bcc), 1);
            callUntil(0x32be8, 0x4ddc4);
            resumeUntil(0x4ddec);
            equal("scheduled task sees same busy status", reg("r0"), 0x8b);
            resumeUntil(RETURN);
        }
        write(phase, 1, saved);
        callUntil(0x32be8, 0x4ddc4);
        resumeUntil(0x4ddec);
        equal("first task after stack becomes idle starts rejoin", reg("r0"), 0);
        resumeUntil(RETURN);
        equal("no retry left after acceptance", call(0x32bcc), 0);
        equal("task retries need no elapsed timer ticks", read(0x800740, 4), clock);
        takeScan(CURRENT);
    }

    private void commissioningRejoin() throws Exception {
        final int flags = 0x84da1e, phase = 0x84791f;
        initialize();
        for (int bits = 0; bits < 4; bits++) {
            for (int mode : new int[]{0, 1, 2}) {
                write(flags, 1, 0xf0 | bits);
                call(0x365d8, mode);
                equal("device-object mode flags", read(flags, 1),
                        mode == 1 ? 0xf0 | (bits & 2) : 0xf1);
            }
        }
        write(flags, 1, 0xf1);
        write(0x847ddd, 1, 0x20);
        write(phase, 1, 3);
        call(0x4836c, 0);
        equal("zero path network flag", read(0x847ddd, 1), 0x24);
        equal("zero path mode flags", read(flags, 1), 0xf2);
        equal("zero path commissioning idle", read(phase, 1), 0);

        for (int channel : new int[]{11, 15, 26}) {
            initialize();
            write(0x847e46, 1, channel);
            write(flags, 1, 3);
            callUntil(0x4836c, 0x372d4, 1);
            equal("saved-network join method", reg("r0"), 2);
            equal("single saved channel", reg("r1"), 1 << channel);
            equal("rejoin mode flags", read(flags, 1), 2);
            resumeUntil(RETURN);
            takeScan(1 << channel);
        }
    }

    @Override public void run() throws Exception {
        try {
            joinConfirmationFields();
            localNetworkRequests();
            commissioningRejoin();
            deferredRejoin();
            stackStartup(false, 0);
            stackStartup(true, 0);
            stackStartup(true, 0xe1);
            tryRejoin(false);
            tryRejoin(true);
            selectParent(false);
            selectParent(true);
            println("PASS factory rejoin");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
