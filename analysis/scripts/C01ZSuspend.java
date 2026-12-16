// Observe the power-control, analog and SPI register writes around a suspend request.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZSuspend extends C01ZEndpointFixture {
    private static final int DATA = 0x80000c, CS = 0x80000d, IRQ = 0x800643;

    private void analog(int address, int value) throws Exception {
        resumeUntil(0x119e);
        equal("analog write command", read(0x8000ba, 1), 0x60);
        equal("analog address", read(0x8000b8, 1), address);
        equal("analog value", read(0x8000b9, 1), value);
        resumeUntil(0x11ac);
    }

    private void selected(int command) {
        equal("flash selected", read(CS, 1), 0);
        equal("SPI data", read(DATA, 1), command);
    }

    private void suspend(int bank, int irq) throws Exception {
        int word = 0x840058 + 256 * bank;
        write(0x80060d, 1, bank);
        write(word, 4, 0x13579bdf);
        write(word + 4, 4, 0xdeadbeef);
        write(IRQ, 1, irq);
        callUntil(0x874, 0x117c);
        analog(0x34, 0x87);
        resumeUntil(0x88c);
        selected(0xb9);
        analog(0x0b, 0x38);
        analog(0x82, 0x0c);
        resumeUntil(0x28);
        equal("flash deselected for suspend", read(CS, 1), 1);
        equal("suspend request", read(0x80006f, 1), 0x81);
        equal("temporary instructions", read(word, 4), 0x06c006c0);
        equal("suspend port state", read(0x8005a1, 1), 0);
        resumeUntil(0x8d2);
        equal("saved RAM word restored", read(word, 4), 0x13579bdf);
        analog(0x82, 0x64);
        analog(0x0b, 0x3b);
        resumeUntil(0x908);
        selected(0xab);
        analog(0x34, 0x80);
        resumeUntil(RETURN);
        equal("wake port state", read(0x8005a1, 1), 15);
        equal("adjacent RAM guard", read(word + 4, 4), 0xdeadbeef);
        equal("flash released", read(CS, 1), 1);
        equal("interrupt state", read(IRQ, 1), irq);
    }

    private void standaloneFlashPower(int irq) throws Exception {
        write(IRQ, 1, irq);
        callUntil(0x5a8, 0x3e0);
        selected(0xb9);
        equal("IRQ masked during transaction", read(IRQ, 1), 0);
        resumeUntil(0x5c0);
        equal("settle delay in microseconds", reg("r0"), 1);
        resumeUntil(RETURN);
        equal("power-down restores IRQ", read(IRQ, 1), irq);
        callUntil(0x5d0, 0x3e0);
        selected(0xab);
        resumeUntil(0x3f4);
        equal("release command completed before status poll", read(CS, 1), 1);
        resumeUntil(0x3e0);
        selected(5);
        resumeUntil(0x416);
        write(DATA, 1, 0);
        resumeUntil(RETURN);
        equal("ready flash released", read(CS, 1), 1);
        equal("release restores IRQ", read(IRQ, 1), irq);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            suspend(0, 0);
            suspend(3, 1);
            standaloneFlashPower(0);
            standaloneFlashPower(1);
            println("PASS factory suspend and flash wake");
        } finally {
            cpu.dispose();
        }
    }
}
