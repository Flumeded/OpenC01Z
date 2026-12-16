// Supply completed clock captures to the factory sampling routine.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZClockCapture extends C01ZEndpointFixture {
    private void sample(int expected, int... ticks) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            callUntil(0x944, 0x97a);
            equal("clock configuration", read(0x80074c, 1), 0x28);
            for (int i = 0; i < ticks.length; i++) {
                equal("capture requested", read(0x80074f, 1), 8);
                // Leave the peripheral busy for one full poll.
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
                resumeUntil(0x97a);
                write(0x800754, 4, ticks[i]);
                write(0x80074f, 1, 0);
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
                resumeUntil(i + 1 == ticks.length ? RETURN : 0x97a);
            }
            equal("selected capture", reg("r0"), expected);
        } finally {
            cpu.dispose();
        }
    }

    @Override public void run() throws Exception {
        sample(42, 42, 42);
        sample(42, 41, 42);
        sample(0, -1, 0);
        sample(43, 43, 42);
        sample(42, 42, 41, 42);
        sample(101, 10, 100, 101);
        println("PASS factory clock capture");
    }
}
