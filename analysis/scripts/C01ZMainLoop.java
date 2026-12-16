// Execute application startup clock/watchdog setup and idle iterations of the stock main loop.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZMainLoop extends C01ZEndpointFixture {
    private static final int IRQ = 0x800643, CONTROL = 0x800620, STATUS = 0x800623;

    private void setupClockAndWatchdog() throws Exception {
        equal("factory clock selector", read(0x843324, 1), 4);
        callUntil(0x24c00, 0x24c08);
        equal("system clock selector register", read(0x800066, 1), 0x20);
        equal("clock MHz used by watchdog", read(0x8434c4, 4), 48);
        write(CONTROL, 4, 0x00820001);
        write(0x800638, 4, 52);
        callUntil(0x24ce6, 0x325d4);
        equal("watchdog disabled while programming", read(CONTROL, 4), 0x20001);
        equal("requested watchdog interval in milliseconds", reg("r0"), 6000);
        resumeUntil(0x24d08);
        equal("programmed threshold", read(0x847940, 2), 1098);
        equal("timer 2 tick reset", read(0x800638, 4), 0);
        equal("watchdog and timer 2 enabled", read(CONTROL, 4), 0x800041 | (1098 << 9));
    }

    private void idleLoop() throws Exception {
        callUntil(0x24d2e, 0x24d34);
        write(IRQ, 1, 0);
        int previousPolls = read(0x847808, 4);
        callUntil(0x24d48, 0x24d50);
        for (int iteration = 1; iteration <= 2; iteration++) {
            write(STATUS, 1, 0);
            resumeUntil(0x24d52);
            equal("main loop watchdog clear write", read(STATUS, 1), 8);
            resumeUntil(0x24d5e);
            equal("hardware timer poll count", read(0x847808, 4), previousPolls + iteration);
            equal("IRQ enabled at loop tail", read(IRQ, 1), 1);
            equal("IRQ recovery key recorded once", read(0x843ff8, 4), 1);
            equal("IRQ recovery key", read(0x843ffc, 4), 0xffffff01);
            if (iteration < 2) resumeUntil(0x24d50);
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            setupClockAndWatchdog();
            idleLoop();
            println("PASS factory application watchdog and idle loop");
        } finally { cpu.dispose(); }
    }
}
