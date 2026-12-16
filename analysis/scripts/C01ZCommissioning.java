// Reboot the factory code with a synthetic persistent journal and a controlled clock.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZCommissioning extends C01ZNetworkFlashFixture {
    private static final int JOURNAL = 0xfc000, ACTIVE = 0x845104, RECORD = 0x845250;
    private static final int CLEAR = 36, COMMISSION = 43, CLOCK = 0x800740, PUMP = 0x2b53c;
    private final byte[] journal = new byte[4096];
    private int erasures;
    private int threshold = 3; // Lower bound used for journal and transport edge cases.

    @Override protected void eraseFlashSector(int address) {
        if (address != JOURNAL) { super.eraseFlashSector(address); return; }
        Arrays.fill(journal, (byte)0xff);
        cpu.writeMemory(toAddr(JOURNAL), journal);
        erasures++;
    }
    @Override protected void programFlash(int address, byte[] bytes) {
        if (address < JOURNAL || address >= JOURNAL + journal.length) {
            super.programFlash(address, bytes);
            return;
        }
        equal("one-byte journal append", bytes.length, 1);
        equal("erased destination", read(address, 1), 255);
        journal[address - JOURNAL] = bytes[0];
        write(address, 1, bytes[0]);
    }

    private void boot(boolean factoryNew) throws Exception {
        boot(factoryNew, 0xd6c6);
    }

    private void boot(boolean factoryNew, int stop) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        cpu.writeMemory(toAddr(JOURNAL), journal);
        initializeErasedNetworkFlash();
        // Compiled commissioning settings and the NWK factory-new / joined bits.
        write(0x843fdd, 1, 1);
        write(0x843f7c, 1, 0);
        write(0x843f7e, 1, 10);
        write(0x847c44, 1, threshold);
        write(0x847c45, 1, 1);
        write(0x847ddd, 1, factoryNew ? 1 : 4);
        call(0x32618);
        call(0x250bc);
        if (factoryNew) {
            call(0x36818); // Initialize the device-object settings as in full stack startup.
            startup("c", 0);
            call(0x2510c);
            call(0x32be8); // Deliver the initialization-complete callback.
            equal("initial boot journal from BDB startup", call(0x272c4), 1);
            equal("commission timer waits during UART startup", read(ACTIVE + COMMISSION, 1), 0);
            equal("factory UART listening", read(0x845f18, 1), 1);
            for (int millis = 1; millis < 300; millis++) pump(millis);
            write(CLOCK, 4, 300 * 16000);
            callUntil(PUMP, 0x231a8);
            equal("normal close callback pointer", reg("r3"), 0x24e79);
            resumeUntil(0x24e78);
            resumeUntil(RETURN);
            for (int millis = 301; millis <= 310; millis++) pump(millis);
            equal("factory UART closed", read(0x845f18, 1), 0);
            equal("commission timer armed after UART close", read(RECORD + COMMISSION * 8 + 4, 4), 1300);
            return;
        }
        callUntil(0xd6c2, stop);
        if (stop != 0xd6c6) return; // A simulated cut inside the original startup count.

        callUntil(0x10a80, 0x10a92);
    }
    private void pump(int millis) throws Exception {
        write(CLOCK, 4, millis * 16000);
        call(PUMP);
    }
    private void checkStart(int count, int commissioned) throws Exception {
        equal("retained count", call(0x272c4), count);
        equal("five-second callback armed", read(ACTIVE + CLEAR, 1), 1);
        equal("clear callback", read(RECORD + 8 * CLEAR, 4), 0x15921);
        equal("commission decision", read(ACTIVE + COMMISSION, 1), commissioned);
    }
    private void joinedRestarts() throws Exception {
        Arrays.fill(journal, (byte)0xff);
        for (int start = 1; start <= threshold; start++) {
            boot(false);
            checkStart(start, start == threshold ? 1 : 0);
            pump(1);
            pump(999);
            equal("window still closed", read(0x847efd, 1), 0);
        }
        write(CLOCK, 4, 1001 * 16000);
        callUntil(PUMP, 0x32c14);
        equal("queued on upper-to-network queue", reg("r0"), 3);
        equal("leave primitive", reg("r1"), 0x82);
        for (int i = 0; i < 10; i++) equal("local leave arguments", read(reg("r2") + i, 1), 0);
        resumeUntil(RETURN);
        equal("configured join window", read(0x847f08, 4), 600000);
        equal("commissioning enabled", read(0x847efd, 1), 1);
        equal("pending leave state", read(0x847efc, 1), 1);
        equal("application status", read(0x847f02, 1), 9);
        // The stack has accepted the request; it still has the old joined bit here.
        equal("joined flag at handoff", read(0x847ddd, 1) & 4, 4);
        callUntil(0x4f5e8, 0x53730);
        equal("leave broadcast", reg("r2"), 0xfffd);
        equal("local leave handle", read(reg("sp"), 4), 0xc6);
    }
    private void leaveRetries() throws Exception {
        Arrays.fill(journal, (byte)0xff);
        journal[0] = 2;
        boot(false);
        pump(1);
        pump(1001);
        // Queue 3 stays undrained. No lower-layer completion reaches the application.
        int queue = 0x84d360 + 2 * 0x84;
        equal("initial leave posted", read(queue, 1), 1);
        for (int attempt = 1; attempt <= 4; attempt++) {
            int due = read(RECORD + 27 * 8 + 4, 4);
            equal("next leave retry", due, 1001 + attempt * 1500);
            // Deliver the registered watchdog at its recorded deadline in isolation.
            write(CLOCK, 4, due * 16000);
            int callback = read(RECORD + 27 * 8, 4);
            equal("watchdog dispatch", callback, 0x260bd);
            call(callback & ~1, 27);
            equal("one additional request", read(queue, 1), attempt + 1);
            int request = read(0x84d2e0 + 2 * 0x84 + attempt * 8 + 4, 4);
            equal("retry primitive", read(request + 0xc0, 1), 0x82);
            equal("still waiting to leave", read(0x847efc, 1), 1);
            equal("original window start", read(0x847f0c, 4), 1001);
        }
        // Simulate a delayed callback after the window deadline, sampling the
        // hardware counter often enough for its 32-bit wraps to be unambiguous.
        for (int now = 101001; now <= 601001; now += 100000) {
            write(CLOCK, 4, now * 16000);
            equal("elapsed wall clock", call(0x20bd8), now);
        }
        write(CLOCK, 4, 601002 * 16000);
        call(0x260bc, 2);
        equal("poll keeps window while joined in phase 1", read(0x847efd, 1), 1);
        call(0x260bc, 27);
        equal("late watchdog posts another leave", read(queue, 1), 6);
        equal("retry beyond nominal window", read(RECORD + 27 * 8 + 4, 4), 602502);
    }
    private void unjoinedWindow() throws Exception {
        firstBoot();
        call(0x32be8); // Dispatch the new BDB initialization after reset.
        int start = read(0x847f0c, 4);
        equal("window started on the one-second callback", start, read(RECORD + COMMISSION * 8 + 4, 4));
        int mask = read(0x84da0c, 4);
        int duration = read(0x847eb9, 1);
        equal("default channels 11 through 26", mask, 0x07fff800);
        equal("default scan duration exponent", duration, 3);
        write(CLOCK, 4, (start + 100) * 16000);
        call(0x260bc, 2);
        equal("steering status after first poll", read(0x847f02, 1), 3);
        equal("window still active", read(0x847efd, 1), 1);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("no steering callback");
        equal("queued commissioning task", read(BUFFER, 4), 0x30931);
        equal("network steering mode", read(BUFFER + 4, 4), 2);
        call(read(BUFFER, 4) & ~1, read(BUFFER + 4, 4));
        call(0x4f5e8);
        callUntil(0x45528, 0x46d68);
        int scan = reg("r0");
        equal("steering passed channel mask to MAC", read(scan, 4), mask);
        equal("active MAC scan", read(scan + 4, 1), 1);
        equal("requested scan duration", read(scan + 5, 1), duration);
        equal("commissioning scan attempts", call(0x36ca8), 2);
        int retry = read(0x84da34, 4);
        if (retry == 0) throw new IllegalStateException("missing steering discovery timer");
        equal("commissioning scan retry callback", read(retry, 4), 0x37a21);
        equal("commissioning scan retry interval", read(retry + 8, 4), 2273000 * 16);
        for (int elapsed = 100000; elapsed < 600000; elapsed += 100000) {
            int now = start + elapsed;
            write(CLOCK, 4, now * 16000);
            equal("software milliseconds", call(0x20bd8), now);
        }
        write(CLOCK, 4, (start + 599999) * 16000);
        call(0x260bc, 2);
        equal("window open one ms before deadline", read(0x847efd, 1), 1);
        write(CLOCK, 4, (start + 600000) * 16000);
        call(0x260bc, 2);
        equal("expired at exact deadline", read(0x847efd, 1), 0);
        equal("expiry status", read(0x847f02, 1), 4);
        equal("channel on expiry", read(0x847e46, 1), 11);
        for (int slot : new int[]{2, 27}) equal("timer cancelled", read(ACTIVE + slot, 1), 0);
    }
    private void leaveConfirmation(int status) throws Exception {
        Arrays.fill(journal, (byte)0xff);
        boot(false);
        // Load the factory default NWK timing record, then model an already-joined router.
        call(0x4e930, 1);
        write(0x847ddd, 1, 4);
        write(0x847e66, 2, 0x1234);
        equal("factory default broadcast timing field", read(0x847e4c, 4), 500000);
        equal("local leave posted", call(0x36478, BUFFER + 0x200), 0);
        callUntil(0x4f5e8, 0x45fac);
        int message = reg("r0");
        equal("MAC broadcast destination", read(message + 11, 2), 0xffff);
        equal("broadcast does not request an ACK", read(message + 26, 1) & 1, 0);
        equal("local leave handle at MAC", read(message + 25, 1), 0xc6);
        int frame = read(message + 21, 4);
        equal("NWK leave broadcast", read(frame + 2, 2), 0xfffd);
        equal("our NWK source", read(frame + 4, 2), 0x1234);
        // Supply only the local transmit result. Factory code builds the confirmation
        // from the same packet and dispatches it through the normal NWK queue.
        call(0x45f1c, message, status);
        equal("MAC confirm primitive", read(message + 0xc0, 1), 0x41);
        call(0x4f5e8);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("no leave confirmation");
        int callback = read(BUFFER, 4);
        equal("leave confirmation callback", callback, 0x37235);
        equal("retains message", read(BUFFER + 4, 4), message);
        equal("local leave address low", read(message, 4), 0);
        equal("local leave address high", read(message + 4, 4), 0);
        equal("copied MAC status", read(message + 8, 1), status);
        call(callback & ~1, message);
        equal("stack leaving substate", read(0x847ddf, 1) & 15, 3);
        equal("joined until delayed cleanup", read(0x847ddd, 1) & 4, 4);
        int event = read(0x8477fc, 4);
        equal("delayed local cleanup", read(event, 4), 0x37641);
        equal("default delay in hardware ticks", read(event + 8, 4), 32000000);
        equal("leave without rejoin", read(event + 12, 4), 0);
        pump(1999);
        equal("still joined one ms before deadline", read(0x847ddd, 1) & 4, 4);
        write(CLOCK, 4, 2000 * 16000);
        callUntil(PUMP, 0x37580);
        equal("cleanup cleared joined flag", read(0x847ddd, 1) & 4, 0);
        resumeUntil(RETURN);
        equal("cleanup restored factory-new bit", read(0x847ddd, 1) & 1, 1);
        equal("synthetic device identity survives network reset", read(0x847e0c, 4), 2);
        equal("synthetic device identity high word", read(0x847e10, 4), 0x02000000);
        equal("leave substate cleared", read(0x847ddf, 1) & 15, 0);
    }
    private void leaveApplicationCallback(boolean timer27Active) throws Exception {
        Arrays.fill(journal, (byte)0xff);
        boot(false);
        call(0x36604, 0x59324);
        write(0x847ddd, 1, 4);
        if (timer27Active) call(0x20be8, 27, 5000, 0x260bd);
        equal("preexisting slot 27", call(0x20af8, 27), timer27Active ? 1 : 0);
        callUntil(0x37640, 0x37740, 0);
        equal("registered leave confirmation", reg("r3"), 0x24031);
        resumeUntil(0x24030);
        resumeUntil(0x4807c);
        equal("factory-new flag set before commissioning restart", read(0x847ddd, 1) & 1, 1);
        resumeUntil(0x2404e);
        equal("factory-new flag after commissioning restart", read(0x847ddd, 1) & 1, 1);
        equal("commissioning phase", read(0x847efc, 1), 2);
        resumeUntil(0x20be8);
        int slot = timer27Active ? 27 : 2;
        equal("selected timer", reg("r0"), slot);
        equal("leave poll delay", reg("r1"), 200);
        equal("framework callback", reg("r2"), 0x260bd);
        resumeUntil(RETURN);
        equal("timer active after leave", read(ACTIVE + slot, 1), 1);
        equal("timer deadline", read(RECORD + slot * 8 + 4, 4), read(0x845144, 4) + 200);
        int deadline = read(RECORD + slot * 8 + 4, 4);
        pump(deadline - 1);
        equal("still pending one ms before deadline", read(ACTIVE + slot, 1), 1);
        write(CLOCK, 4, deadline * 16000);
        callUntil(PUMP, timer27Active ? 0x23f88 : 0x23d38);
    }

    private void networkUpdateCallback() throws Exception {
        Arrays.fill(journal, (byte)0xff);
        boot(false);
        call(0x36604, 0x59324);
        int message = call(0x14c8);
        if (message == 0) throw new IllegalStateException("no network buffer");
        callUntil(0x54ff8, 0x55144, message, 0x3456);
        equal("registered network update callback", reg("r3"), 0x24025);
        resumeUntil(0x24024);
        resumeUntil(0x20be8);
        equal("update polling slot", reg("r0"), 2);
        equal("update polling delay", reg("r1"), 1);
        resumeUntil(0x55106);
        equal("update callback handled", reg("r0"), 1);
        resumeUntil(0x32698);
        equal("handled update releases its buffer", reg("r0"), message);
        resumeUntil(RETURN);
        equal("update timer deadline", read(RECORD + 2 * 8 + 4, 4), read(0x845144, 4) + 1);
        equal("update buffer free", read(message + 0xc3, 1) & 1, 0);
        equal("proposed PAN ID retained", read(0x847de2, 2), 0x3456);

        // Control for the callback's return value: the stack without an application table.
        call(0x36604, 0);
        message = call(0x14c8);
        callUntil(0x54ff8, 0x54f9c, message, 0x3457);
        equal("update sender receives original buffer", reg("r0"), message);
        equal("NWK update command", read(reg("r2"), 1), 10);
        equal("proposed PAN ID in command", read(reg("r2") + 12, 2), 0x3457);
    }

    private static final int NWK = 0x847e00, PAN_STATE = 0x847dac;
    private static final int EXT_LOW = 0x12345678, EXT_HIGH = 0x02102030;

    private void conflictSetup(int manager) throws Exception {
        Arrays.fill(journal, (byte)0xff);
        boot(false);
        call(0x4f9d0);
        call(0x36604, 0x59324);
        write(NWK + 0x5c, 4, EXT_LOW);
        write(NWK + 0x60, 4, EXT_HIGH);
        write(NWK + 0x64, 2, 0x3456);
        write(NWK + 0x66, 2, 0x1212);
        write(NWK + 0x68, 2, manager);
        write(NWK + 0x74, 1, 7);
        write(PAN_STATE + 0x33, 1, 0);
    }

    private int conflictBeacon(int shortPan, int extendedLow) throws Exception {
        int message = call(0x14c8), payload = message + 0x60;
        if (message == 0) throw new IllegalStateException("no beacon buffer");
        write(message + 4, 2, shortPan);
        write(message + 6, 2, 0x0fff);
        write(message + 8, 2, 0x2121);
        write(message + 0x10, 1, 2);
        write(message + 0x1c, 1, 15);
        write(message + 0x1f, 1, 150);
        write(message + 0x28, 4, payload);
        write(payload, 2, 0x2200);
        write(payload + 3, 4, extendedLow);
        write(payload + 7, 4, EXT_HIGH);
        write(payload + 11, 4, 0x07ffffff);
        return message;
    }

    private void routerReportsConflict() throws Exception {
        conflictSetup(0x0101);
        for (int pan : new int[]{0x2222, 0x2222, 0x3456}) {
            int message = conflictBeacon(pan, EXT_LOW);
            call(0x51cbc, message);
            equal("ordinary beacon released", read(message + 0xc3, 1) & 1, 0);
        }
        equal("distinct observed PAN count", read(PAN_STATE + 0x32, 1) & 15, 2);
        equal("no conflict for matching extended PAN", read(PAN_STATE + 0x31, 1) & 0x40, 0);
        int message = conflictBeacon(0x3456, EXT_LOW + 1);
        callUntil(0x51cbc, 0x5518c, message);
        equal("report pending", read(PAN_STATE + 0x31, 1) & 0x40, 0x40);
        resumeUntil(0x5103c);
        equal("report buffer", reg("r0"), message);
        int header = reg("r1"), payload = reg("r2");
        equal("report destination is configured manager", read(header, 2), 0x0101);
        equal("report source is local router", read(header + 2, 2), 0x1212);
        equal("encoded report length", reg("r3"), 14);
        equal("network report command and PAN count", read(payload, 2), 0x0209);
        equal("report extended PAN low", read(payload + 2, 4), EXT_LOW);
        equal("report extended PAN high", read(payload + 6, 4), EXT_HIGH);
        equal("first observed PAN", read(payload + 10, 2), 0x2222);
        equal("second observed PAN", read(payload + 12, 2), 0x3456);
        equal("router keeps update sequence", read(NWK + 0x74, 1), 7);
        call(0x32698, message); // End at the NWK submission boundary.
        message = conflictBeacon(0x3456, EXT_LOW + 1);
        call(0x51cbc, message);
        equal("repeated conflict beacon released", read(message + 0xc3, 1) & 1, 0);
    }

    private void managerSelectsPan(boolean receivedReport) throws Exception {
        conflictSetup(0x1212);
        write(PAN_STATE + 0x32, 1, 2);
        write(PAN_STATE + 0x38, 2, 0x2222);
        write(PAN_STATE + 0x3a, 2, 0x3456);
        int header = BUFFER + 0x100, report = BUFFER + 0x140, list = BUFFER + 0x180;
        write(header, 2, 0x1212);
        write(report, 1, 9);
        write(report + 4, 4, EXT_LOW);
        write(report + 8, 4, EXT_HIGH);
        write(report + 12, 4, list);
        write(report + 16, 1, 2);
        write(list, 2, 0x4567);
        write(list + 2, 2, 0x5678);
        int message = call(0x14c8);
        if (receivedReport) {
            callUntil(0x4f258, 0x55308, message, header, report);
            resumeUntil(0x32a48);
        } else {
            callUntil(0x552a0, 0x32a48, message);
        }
        int accepted = 0x6789;
        int[] draws = receivedReport ? new int[]{0, 0x2222, 0x3456, 0x4567, 0x5678, accepted}
                                     : new int[]{0, 0x2222, 0x3456, accepted};
        for (int draw : draws) {
            // Supply just the PRNG result. All rejection loops execute factory instructions.
            cpu.writeRegister("r0", draw);
            cpu.writeRegister("pc", reg("lr") & ~1);
            resumeUntil(draw == accepted ? 0x54ff8 : 0x32a48);
        }
        equal("chosen PAN", reg("r1"), accepted);
        resumeUntil(0x24024);
        int update = reg("r0");
        equal("update command", read(update, 1), 10);
        equal("update extended PAN low", read(update + 4, 4), EXT_LOW);
        equal("update extended PAN high", read(update + 8, 4), EXT_HIGH);
        equal("proposed PAN in update", read(update + 12, 2), accepted);
        equal("incremented update sequence", read(update + 15, 1), 8);
        resumeUntil(RETURN);
        equal("update accepted by application", read(message + 0xc3, 1) & 1, 0);
        equal("application timer armed", read(ACTIVE + 2, 1), 1);
        if (receivedReport) {
            message = call(0x14c8);
            call(0x4f258, message, header, report);
            equal("second report released", read(message + 0xc3, 1) & 1, 0);
            equal("update sequence unchanged", read(NWK + 0x74, 1), 8);
            write(header, 2, 0x0101);
            message = call(0x14c8);
            call(0x4f258, message, header, report);
            equal("zero-radius transit report released", read(message + 0xc3, 1) & 1, 0);
            write(header + 6, 1, 3);
            message = call(0x14c8);
            callUntil(0x4f258, 0x54f24, message, header, report);
            equal("transit report passed on for serialization", reg("r2"), report);
        }
    }

    private void applyNetworkUpdate() throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        int header = BUFFER + 0x100, update = BUFFER + 0x140;
        int network = 0x847e5c, state = 0x847dac, timer = 0x8479b0;
        int low = 0x87654321, high = 0x12344321, oldPan = 0x2233, newPan = 0x3344;
        write(network, 4, low);
        write(network + 4, 4, high);
        write(network + 8, 2, oldPan);
        write(network + 12, 2, 0x1201);
        write(update + 4, 4, 0);
        write(update + 8, 4, 0);
        equal("same short PAN and unspecified extended PAN conflicts", call(0x55148, oldPan, update + 4), 1);
        write(update + 4, 4, low);
        write(update + 8, 4, high ^ 1);
        equal("same short PAN and different extended PAN conflicts", call(0x55148, oldPan, update + 4), 1);
        equal("different short PAN has no conflict", call(0x55148, newPan, update + 4), 0);
        write(update + 12, 2, newPan);
        write(update + 15, 1, 7);
        write(header + 2, 2, 0x1201);
        write(0x847e58, 4, 40); // Synthetic network broadcast delivery time in milliseconds.
        write(0x84d67a, 1, 15);
        write(state + 0x36, 2, oldPan);
        for (int trial = 0; trial < 3; trial++) {
            write(update + 8, 4, trial == 0 ? high ^ 1 : high);
            write(update + 14, 1, trial == 1 ? 0x20 : 0);
            int message = call(0x14c8);
            if (message == 0) throw new IllegalStateException("no PAN update buffer");
            call(0x5549c, message, header, update);
            equal("PAN update message released", read(message + 0xc3, 1) & 1, 0);
            equal("pending PAN", read(state + 0x36, 2), trial == 2 ? newPan : oldPan);
            if (trial < 2) equal("rejected update leaves timer idle", read(timer, 4), 0);
        }
        equal("own extended PAN and short PAN agree", call(0x55148, oldPan, update + 4), 0);
        equal("update sequence accepted", read(network + 0x18, 1), 7);
        int handle = read(timer, 4), start = read(CLOCK, 4);
        if (handle == 0) throw new IllegalStateException("missing PAN update timer");
        write(update + 12, 2, oldPan);
        int duplicate = call(0x14c8);
        call(0x5549c, duplicate, header, update);
        equal("second proposal cannot replace pending PAN", read(state + 0x36, 2), newPan);
        call(0x553d8);
        equal("original timer preserved", read(timer, 4), handle);
        write(CLOCK, 4, start + 40 * 16000 - 1);
        call(PUMP);
        equal("one clock tick before deadline", read(timer, 4), handle);
        equal("no early MAC start", call(0x32a74, 2, BUFFER), 0);
        write(CLOCK, 4, start + 40 * 16000);
        callUntil(PUMP, 0x54eb0);
        resumeUntil(RETURN);
        equal("restart timer cleared", read(timer, 4), 0);
        equal("network start state", read(state + 0x33, 1) >> 4, 10);
        if (call(0x32a74, 2, BUFFER) == 0) throw new IllegalStateException("missing MAC start request");
        int request = read(BUFFER + 4, 4);
        equal("MLME start request", read(request + 0xc0, 1), 0x5a);
        equal("requested new PAN", read(request + 4, 2), newPan);
        equal("retains current channel", read(request + 6, 1), 15);
        equal("non-beacon mode", read(request + 8, 2), 0x0f0f);
        call(0x32698, request);
        equal("single restart", call(0x32a74, 2, BUFFER), 0);
    }

    private void preparePeerDeparture(int packet, int peer, int header, int command) {
        write(header, 2, 0xfffd);
        write(header + 2, 2, peer);
        write(header + 25, 1, 8);
        write(packet + 29, 1, 10);
        write(command, 1, 4);
        write(command + 4, 1, 0x20); // Peer announces its own departure with intent to rejoin.
    }

    private void peerLeaveIndication(int peer) throws Exception {
        Arrays.fill(journal, (byte)0xff);
        boot(false);
        call(0x36604, 0x59324);
        call(0x4f9d0);
        call(0x53b58);
        fillNeighborTableWithChildren(2);
        int id = BUFFER + 0x100;
        write(id, 4, peer);
        write(id + 4, 4, 0x02111111);
        equal("peer initially known", call(0x54154, id) != 0 ? 1 : 0, peer == 1 ? 1 : 0);
        int p = call(0x14c8);
        if (p == 0) throw new IllegalStateException("missing leave indication buffer");
        write(p, 4, peer);
        write(p + 4, 4, 0x02111111);
        write(p + 8, 1, 1); // Peer indicated that it intends to rejoin.
        if (peer == 1) {
            int header = BUFFER + 0x180, command = header + 0x40;
            preparePeerDeparture(p, peer, header, command);
            callUntil(0x53930, 0x1618, p, header, command);
            equal("peer departure task", reg("r0"), 0x37155);
            equal("same event buffer", reg("r1"), p);
            equal("mapped peer IEEE low", read(p, 4), peer);
            equal("mapped peer IEEE high", read(p + 4, 4), 0x02111111);
            equal("announced rejoin", read(p + 8, 1), 1);
            resumeUntil(RETURN);
            callUntil(0x32be8, 0x37154);
            resumeUntil(0x36fc0);
            equal("cleanup receives leaving peer", read(reg("r0"), 4), peer);
            resumeUntil(0x37230);
        } else {
            // Contrast a decoded announcement from an unmapped source with a
            // notification delivered directly to the higher-level observer.
            int unmapped = call(0x14c8), header = BUFFER + 0x180, command = header + 0x40;
            preparePeerDeparture(unmapped, peer, header, command);
            int pending = call(0x32bcc);
            call(0x53930, unmapped, header, command);
            equal("unmapped source buffer released", read(unmapped + 0xc3, 1) & 1, 0);
            equal("unmapped source queues no callback", call(0x32bcc), pending);
            callUntil(0x37154, 0x37230, p);
        }
        equal("registered leave indication", reg("r3"), 0x231ad);
        resumeUntil(0x231ac);
        equal("original peer address in callback", read(reg("r0"), 4), peer);
        equal("rejoin flag preserved", read(reg("r0") + 8, 1), 1);
        resumeUntil(RETURN);
        equal("leaving peer absent", call(0x54154, id), 0);
        write(id, 4, 2);
        equal("unrelated child retained", call(0x54154, id) != 0 ? 1 : 0, 1);
        equal("local router remains joined", read(0x847ddd, 1) & 4, 4);
    }

    private void quietInterval() throws Exception {
        Arrays.fill(journal, (byte)0xff);
        boot(false);
        pump(1);
        pump(4999);
        equal("still counted", call(0x272c4), 1);
        pump(5001);
        equal("cleared at uptime deadline", call(0x272c4), 0);
        equal("clear recorded next to start", read(JOURNAL, 2), 1);
        boot(false);
        checkStart(1, 0);
        equal("journal 1,0,1", read(JOURNAL, 4), 0xff010001);
    }
    private void journalBounds() throws Exception {
        Arrays.fill(journal, (byte)0xff);
        journal[0] = 20;
        boot(false);
        checkStart(20, 1);
        equal("counter saturation skips append", read(JOURNAL + 1, 1), 255);
        Arrays.fill(journal, (byte)0);
        boot(false);
        checkStart(1, 0);
        equal("rollover erase count", erasures, 1);
        equal("new sector head", read(JOURNAL, 4), 0xffffff01);
        equal("new sector tail", read(JOURNAL + 4092, 4), -1);
    }
    private void interruptedCounterRollover() throws Exception {
        // Cold boot again at three boundaries of the original append routine.
        // Flash operations are atomic in the fixture; no partial erase is modeled.
        for (int cut : new int[]{0x2bcb4, 0x2bc50, 0x272a4}) {
            Arrays.fill(journal, (byte)0);
            journal[journal.length - 2] = 1;
            journal[journal.length - 1] = (byte)0xff;
            int before = erasures;
            boot(false); // Second counted start occupies the final byte.
            checkStart(2, 0);
            equal("second start fits without erase", erasures, before);
            equal("last two journal bytes", read(JOURNAL + 4094, 2), 0x0201);
            boot(false, cut); // Fresh CPU for the interrupted third start.
            if (cut == 0x2bcb4) {
                equal("erase destination", reg("r0"), JOURNAL);
                equal("counter before erase", journal[4095], 2);
            } else if (cut == 0x2bc50) {
                equal("write after erase", reg("r0"), JOURNAL);
                equal("pending third start", read(reg("r2"), 1), 3);
                for (byte value : journal) equal("sector erased before append", value & 255, 255);
            } else {
                equal("third start committed", journal[0], 3);
                equal("old last slot erased", journal[4095] & 255, 255);
            }
            boot(false);
            int expected = cut == 0x2bcb4 ? 3 : cut == 0x2bc50 ? 1 : 4;
            checkStart(expected, expected >= 3 ? 1 : 0);
            equal("exactly one erase across the restart", erasures, before + 1);
        }
    }

    private void firstBoot() throws Exception {
        Arrays.fill(journal, (byte)0xff);
        boot(true);
        checkStart(1, 1);
        int due = read(RECORD + COMMISSION * 8 + 4, 4);
        write(CLOCK, 4, due * 16000);
        // Check the initializer boundary and then finish the timer callback.
        callUntil(PUMP, 0x2ce70);
        equal("new device opens window", read(0x847efd, 1), 1);
        equal("configured window", read(0x847f08, 4), 600000);
        resumeUntil(RETURN);
        equal("factory-new steering phase", read(0x847efc, 1), 2);
        equal("factory-new status", read(0x847f02, 1), 9);
        equal("steering poll due after 100 ms", read(RECORD + 2 * 8 + 4, 4), due + 100);
    }
    private void serialCallback() throws Exception {
        for (int flag = 0; flag <= 1; flag++) {
            Arrays.fill(journal, (byte)0xff);
            journal[0] = 2;
            boot(false);
            checkStart(3, 1);
            write(0x842414, 1, flag);
            equal("callback result", call(0x10bc4), 0);
            equal("commissioning guard", read(0x8437a6, 1), 1);
            equal("commission timer after callback", read(ACTIVE + COMMISSION, 1), 1 - flag);
            equal("journal after callback", read(JOURNAL, 4), flag == 0 ? 0xffff0302 : 0x00000302);
            pump(1);
            pump(1001);
            equal("window stays closed", read(0x847efd, 1), 0);
        }
    }
    @Override public void run() throws Exception {
        try {
            threshold = 4; // Stored rstnum in the full C01Z board profile.
            joinedRestarts();
            threshold = 3;
            joinedRestarts();
            leaveRetries();
            leaveConfirmation(0);
            leaveConfirmation(0xe1); // Local channel access failure.
            leaveConfirmation(0xe9); // Injected no-ACK status for comparison.
            unjoinedWindow();
            quietInterval();
            journalBounds();
            interruptedCounterRollover();
            serialCallback();
            leaveApplicationCallback(false);
            leaveApplicationCallback(true);
            networkUpdateCallback();
            routerReportsConflict();
            managerSelectsPan(false);
            managerSelectsPan(true);
            applyNetworkUpdate();
            peerLeaveIndication(1);
            peerLeaveIndication(3);
            println("PASS factory commissioning");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
