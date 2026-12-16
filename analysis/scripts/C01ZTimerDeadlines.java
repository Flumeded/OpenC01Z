// Run the stock software-event pump and four hardware timer records against virtual clock ticks.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZTimerDeadlines extends C01ZEndpointFixture {
    private static final int CLOCK = 0x800740, MATCH = 0x800744, IRQ_MASK = 0x800640;
    private static final int TIMER = 0x84824c, EVENT_COUNT = 0x848008;
    // This stock callback sets a light-engine byte and preserves its integer argument in r0.
    private static final int CALLBACK = 0x16bbd, FLAG = 0x843c08;
    private static final int SOFTWARE = 0x2b53c, POLL = 0x2bb08;

    private void resetCpu() {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        write(0x800643, 1, 1);
    }

    private void at(int handler, int time) throws Exception {
        write(CLOCK, 4, time);
        call(handler);
    }

    private void softwareWindow() throws Exception {
        int[] lateTicks = {-1, 0, 16 * 1000000, 480000000 - 1, 480000000, 480000001};
        for (int offset : lateTicks) {
            resetCpu();
            int start = 0xffffff80, due = start + 200 * 16;
            write(CLOCK, 4, start);
            int event = call(0x2b3cc, CALLBACK, -1, 200);
            equal("wrapped deadline", read(event + 4, 4), due);
            at(SOFTWARE, due + offset);
            boolean fired = offset >= 0 && offset < 480000000;
            equal("software callback at offset " + offset, read(FLAG, 1), fired ? 1 : 0);
            equal("negative callback releases node", read(EVENT_COUNT, 4), fired ? 0 : 1);
            if (offset == 480000000) {
                for (int sec : new int[]{31, 100, 200, 268}) {
                    at(SOFTWARE, (int)(due + 16000000L * sec));
                    equal("stale event still pending", read(EVENT_COUNT, 4), 1);
                }
                at(SOFTWARE, due - 1);
                equal("last tick before a full turn", read(FLAG, 1), 0);
                at(SOFTWARE, due); // One complete 32-bit tick revolution after the original due time.
                equal("event eligible again", read(FLAG, 1), 1);
                equal("recovered event released", read(EVENT_COUNT, 4), 0);
            }
        }

        for (int result : new int[]{0, 75}) {
            resetCpu();
            int node = call(0x2b3cc, CALLBACK, result, 200);
            at(SOFTWARE, 16000000);
            equal("late callback fired", read(FLAG, 1), 1);
            int interval = (result == 0 ? 200 : result) * 16;
            equal("interval after callback", read(node + 8, 4), interval);
            equal("next deadline starts at service time", read(node + 4, 4), 16000000 + interval);
            write(FLAG, 1, 0);
            at(SOFTWARE, 16000000);
            equal("no catch-up burst", read(FLAG, 1), 0);
            at(SOFTWARE, 16000000 + interval);
            equal("next regular callback", read(FLAG, 1), 1);
        }
    }

    private void poll32(int now, int expected) throws Exception {
        write(CLOCK, 4, now);
        equal("returned wait", call(0x244), expected);
        equal("published wait", read(0x845450, 4), expected);
        equal("IRQ restored", read(0x800643, 1), 1);
    }

    private void ramTimerSlots() throws Exception {
        resetCpu();
        int now = 0xfffffff0;
        int flags = 0x845458, records = 0x845150, periods = 0x84507c;
        poll32(now, -1);
        // Slot 31 expires across rollover. Its repeat period is 160 ticks.
        write(flags + 31, 1, 1);
        write(records + 8 * 31 + 4, 4, now + 32);
        write(records + 8 * 31, 4, CALLBACK);
        write(periods + 4 * 31, 4, 160);
        poll32(now, 2);
        poll32(now + 17, 50);
        equal("future slot retained", read(FLAG, 1), 0);
        // Slot 2 is further overdue. Only one slot may run per poll.
        write(flags + 2, 1, 2);
        write(records + 8 * 2 + 4, 4, now + 16);
        poll32(now + 64, 100);
        equal("one-shot cleared without a callback", read(flags + 2, 1), 0);
        equal("repeating callback still pending", read(FLAG, 1), 0);
        poll32(now + 64, 100);
        equal("seeded callback fired", read(FLAG, 1), 1);
        equal("repeat scheduled from service", read(records + 8 * 31 + 4, 4), now + 224);
        poll32(now + 64, 10);
    }

    private void stockTimerTargets() throws Exception {
        resetCpu();
        write(0x800643, 1, 1);
        call(0x1a47c); // Factory light-test entry arms slot 38 at 10 ms.
        write(CLOCK, 4, 160000);
        callUntil(SOFTWARE, 0x2b6f8);
        equal("event wake pointer", reg("r3"), 0x20ca9);
        resumeUntil(0x20ca8);
        resumeUntil(0x20d48);
        equal("light-test callback pointer", reg("r3"), 0x1a759);
        resumeUntil(0x1a758);
        equal("light-test slot", reg("r0"), 38);

        for (boolean poll : new boolean[]{false, true}) {
            resetCpu();
            int start = 0xfffffff0;
            write(CLOCK, 4, start);
            call(0x2baf8, 3, 0);
            write(0x84797c, 4, BUFFER); // In-flight MAC context.
            write(0x84797c + 4, 1, 1);
            write(0x84797c + 6, 1, 1); // A previous attempt, backoff exponent zero.
            write(0x84797c + 7, 1, 0);
            write(0x847e00 + 0x3e, 1, 3);
            callUntil(0x32f08, 0x32f84, 2);
            equal("request accepted", reg("r0"), 0);
            equal("attempt count advanced", read(0x84797c + 6, 1), 2);
            resumeUntil(RETURN);
            equal("stored MAC timer callback", read(TIMER + 68, 4), 0x32d01);
            equal("stored MAC context", read(TIMER + 72, 4), BUFFER);
            write(CLOCK, 4, start + 3200 + (poll ? 16000001 : 0));
            callUntil(poll ? POLL : 0x2bae0, 0x2b8fc);
            equal("MAC callback pointer", reg("r3"), 0x32d01);
            resumeUntil(0x32d00);
            equal("MAC context at callback", reg("r0"), BUFFER);
        }
    }

    private void installStockDiagnostic() throws Exception {
        callUntil(0x251ec, 0x25200);
        equal("startup installed the event diagnostic", read(0x847804, 4), 0x24dcd);
    }

    private void diagnosticStop(int branch, int line, int event) throws Exception {
        equal("diagnostic line", read(0x8477dc, 2), line);
        equal("diagnostic event", read(0x8477de, 2), event);
        equal("stock diagnostic branch", (int)cpu.getExecutionAddress().getOffset(), branch);
        equal("registered destination", reg("r3"), 0x24dcd);
        resumeUntil(0x24dcc);
        resumeUntil(0x24dd4);
        equal("diagnostic disables interrupts", read(0x800643, 1), 0);
        for (int i = 0; i < 3; i++) {
            if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
            equal("diagnostic jumps to itself", (int)cpu.getExecutionAddress().getOffset(), 0x24dd4);
        }
    }

    private void startupDiagnosticPaths() throws Exception {
        resetCpu();
        installStockDiagnostic();
        callUntil(0x2b1c8, 0x2b2e8, 0, 100);
        diagnosticStop(0x2b2e8, 0xab, 1);

        resetCpu();
        installStockDiagnostic();
        callUntil(0x2b2ec, 0x2b3c8, 0);
        diagnosticStop(0x2b3c8, 0xb6, 1);

        resetCpu();
        installStockDiagnostic();
        equal("stock event capacity", read(0x84348d, 1), 24);
        for (int i = 0; i < 24; i++) {
            int node = call(0x2b3cc, CALLBACK, i, 1000000);
            if (node == 0) throw new IllegalStateException("early exhaustion at " + i);
        }
        equal("zero-delay allocation skipped even at capacity", call(0x2b3cc, CALLBACK, 0, 0), 0);
        equal("zero-delay did not post a diagnostic", read(0x8477dc, 4), 0);
        // Arm the normal light timer, which needs a wake in the shared event pool.
        callUntil(0x14b14, 0x2b4b8, 0, 5, CALLBACK);
        equal("failed allocation recorded the framework wake", read(0x8477d4, 4), 0x20ca9);
        equal("failed allocation recorded the wake context", read(0x8477d8, 4), 0);
        equal("light slot marked active before allocation", read(0x845104 + 35, 1), 1);
        diagnosticStop(0x2b4b8, 0x115, 0x14);

        resetCpu();
        installStockDiagnostic();
        callUntil(0x2b504, 0x2b52c, 0x123, 0x45);
        diagnosticStop(0x2b52c, 0x123, 0x45);
    }

    private void hardwareTimers() throws Exception {
        for (int slot = 0; slot < 4; slot++) {
            resetCpu();
            call(0x2baf8, slot, 0);
            int record = TIMER + 20 * slot;
            equal("fresh record", read(record + 16, 1), 0);
            equal("sub-10 us request", call(0x2baec, slot, 9, CALLBACK, 123), 0);
            equal("synchronous callback", read(FLAG, 1), 1);
            equal("synchronous record released", read(record + 16, 1), 0);
            write(FLAG, 1, 0);
            equal("arm at 10 us", call(0x2baec, slot, 10, CALLBACK, -1), 0);
            equal("armed record", read(record + 16, 1), 2);
            equal("occupied timer", call(0x2baec, slot, 20, CALLBACK, 75), 1);
            equal("first context retained", read(record + 12, 4), -1);
            int[] handlers = {0x2bac8, 0x2bad4, 0x2b7d4, 0x2bae0};
            call(handlers[slot], slot);
            equal("hardware callback ran", read(FLAG, 1), 1);
            equal("negative return clears record", read(record + 16, 1), 0);
        }
        equal("invalid timer number", call(0x2baec, 4, 20, CALLBACK, 0), 2);
    }

    private void replaceLateWake() throws Exception {
        resetCpu();
        call(0x1a47c);
        at(SOFTWARE, 16);
        int handle = read(0x845148, 4);
        int due = read(handle + 4, 4);
        equal("ten-ms light wake", due, 160016);
        at(SOFTWARE, due + 480000000);
        equal("overdue light slot remains armed", read(0x845104 + 38, 1), 1);
        equal("original wake still installed", read(0x845148, 4), handle);
        call(0x20be8, 0, 1000, CALLBACK);
        int newDeadline = read(read(0x845148, 4) + 4, 4);
        equal("new wake in one us", newDeadline, due + 480000016);
        write(CLOCK, 4, newDeadline);
        callUntil(SOFTWARE, 0x1a758);
        equal("original light slot recovered", reg("r0"), 38);
        equal("light slot consumed", read(0x845104 + 38, 1), 0);
    }

    private void overdueSystemCompare() throws Exception {
        for (int result : new int[]{-1, 0, 25}) {
            resetCpu();
            int start = 0xfffffff0, due = start + 3200;
            write(CLOCK, 4, start);
            call(0x2baf8, 3, 0);
            equal("system timer", call(0x2baec, 3, 200, CALLBACK, result), 0);
            equal("wrapped compare", read(MATCH, 4), due);
            at(POLL, due);
            at(POLL, due + 16000000);
            equal("poll waits through exactly one second", read(FLAG, 1), 0);
            at(POLL, due + 16000001);
            equal("one tick beyond one second", read(FLAG, 1), 1);
            equal("poll count", read(0x847808, 4), 3);
            if (result < 0) {
                equal("system timer interrupt disabled", read(IRQ_MASK, 4) & 0x100000, 0);
                equal("period cleared", read(TIMER + 60, 4), 0);
            } else {
                int delta = (result == 0 ? 200 : result) * 16;
                equal("new compare from current tick", read(MATCH, 4), due + 16000001 + delta);
            }
        }
    }

    @Override public void run() throws Exception {
        try {
            softwareWindow();
            ramTimerSlots();
            hardwareTimers();
            replaceLateWake();
            overdueSystemCompare();
            stockTimerTargets();
            startupDiagnosticPaths();
            println("PASS factory timer deadline windows");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
