// Replay the stock application reset vector and interrupt entry using emulated SRAM and MMIO.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZApplicationReset extends C01ZEndpointFixture {
    private void fill(int base, int length, int value) {
        byte[] data = new byte[length];
        Arrays.fill(data, (byte)value);
        cpu.writeMemory(toAddr(base), data);
    }

    private void uniform(String field, int base, int length, int value) {
        byte[] bytes = cpu.readMemory(toAddr(base), length);
        for (int i = 0; i < length; i++)
            if ((bytes[i] & 255) != value) equal(field + " at " + Integer.toHexString(base+i), bytes[i] & 255, value);
    }

    private void step() throws Exception {
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
    }

    private void reset(int analogValue) throws Exception {
        final int data = 0x842400, dataSize = 0x116c, bss = 0x843570;
        fill(0x8419fc, 0x108, 0xa5);
        fill(data - 4, 0x84e308 - data + 4, 0xa5);
        write(0x8000b9, 1, analogValue);
        cpu.writeRegister("pc", 0);
        step();
        equal("reset vector", reg("pc"), 0x86);
        resumeUntil(0xa4);
        equal("watchdog preset", read(0x800620, 4), 0x816e40);
        equal("IRQ mode request", reg("r0"), 0x12);
        // Ghidra does not implement the privileged mode switches. The stack loads execute.
        cpu.writeRegister("pc", 0xa6);
        resumeUntil(0xac);
        equal("IRQ stack top", reg("sp"), 0x843770);
        equal("supervisor mode request", reg("r0"), 0x13);
        cpu.writeRegister("pc", 0xae);
        resumeUntil(0x10e);
        equal("supervisor stack top", reg("sp"), 0x84e300);
        equal("analog result at main call", reg("r2"), analogValue);
        equal("flash wake opcode", read(0x80000c, 1), 0xab);
        equal("flash chip-select released", read(0x80000d, 1), 1);
        equal("cache tag base and next page", read(0x80060c, 2), 0x1b1a);
        uniform("cache tags", 0x841a00, 256, 0);
        equal("tag left guard", read(0x8419fc, 4), 0xa5a5a5a5);
        equal("tag right guard", read(0x841b00, 4), 0xa5a5a5a5);
        uniform("stack fill interior", 0x84dad8, 0x820, 255);
        equal("data before main", read(data, 4), 0xa5a5a5a5);
        step();
        equal("application main entry", reg("pc"), 0x24be8);
        resumeUntil(0x70);
        resumeUntil(0x50);
        uniform("cleared BSS", bss, 0x84dad2 - bss, 0);
        equal("last BSS word extends to aligned end", read(0x84dad0, 4), 0);
        equal("initialized data still dirty", read(data, 4), 0xa5a5a5a5);
        resumeUntil(0x24bf2);
        if (!Arrays.equals(cpu.readMemory(toAddr(data), dataSize), cpu.readMemory(toAddr(0x5a468), dataSize)))
            throw new IllegalStateException("initialized data differs from ROM");
        equal("data left guard", read(data-4, 4), 0xa5a5a5a5);
        equal("data-to-BSS gap", read(data + dataSize, 4), 0xa5a5a5a5);
        equal("supervisor stack at main prologue", reg("sp"), 0x84e2f0);
    }

    private void irq() throws Exception {
        // Simultaneous RF flags, three timers, three GPIO classes and both UART DMA flags.
        write(0x800f20, 2, 3);
        int sources = 0x740007;
        write(0x800648, 4, sources);
        write(0x800c26, 1, 3);
        write(0x847874, 4, BUFFER);
        write(BUFFER, 1, 0); // Empty RX record.
        write(0x847e46, 1, 15); // Radio channel.
        String[] registers = {"r0","r1","r2","r3","r4","r5","r6","r7","r8","r9","sl","fp","ip"};
        for (int i = 0; i < registers.length; i++) cpu.writeRegister(registers[i], 0x5050 + i);
        cpu.writeRegister("sp", STACK);
        cpu.writeRegister("lr", RETURN);
        cpu.writeRegister("pc", 0x10);
        step();
        equal("IRQ vector", reg("pc"), 0x190);
        resumeUntil(0x194);
        // Model the privileged saved-status register read and check its matching restore below.
        cpu.writeRegister("r0", 0x1234);
        cpu.writeRegister("pc", 0x196);
        resumeUntil(0x1028);
        int irqStack = reg("sp");
        equal("interrupt frame size", STACK - irqStack, 60);
        resumeUntil(0xf8c);
        resumeUntil(0x1960);
        resumeUntil(0x32f08);
        equal("TX state-machine event", reg("r0"), 3);
        resumeUntil(0xc54);
        equal("radio TX counter", read(0x847da1, 1), 1);
        equal("radio back in receive mode", read(0x847938, 1), 1);
        resumeUntil(0x2bae0);
        equal("radio RX counter", read(0x847da2, 1), 1);
        equal("empty receive rejected", read(0x847d54, 4), 1);
        resumeUntil(0x2bac8);
        resumeUntil(0x2bad4);
        resumeUntil(0x3127c);
        equal("IRQ snapshot passed to empty hook", reg("r0"), sources);
        for (int type = 1; type <= 3; type++) {
            resumeUntil(0x31278);
            equal("GPIO hook class", reg("r0"), type);
            resumeUntil(0x2be98);
            equal("GPIO dispatch class", reg("r0"), type);
        }
        resumeUntil(0x2c020);
        resumeUntil(0x1b2);
        equal("saved status recovered", reg("r0"), 0x1234);
        equal("DMA RX acknowledged first", read(0x800c26, 1), 1);
        cpu.writeRegister("pc", 0x1b4);
        resumeUntil(0x1b6);
        for (int i = 0; i < registers.length; i++) equal("restored " + registers[i], reg(registers[i]), 0x5050+i);
        equal("IRQ return word on stack", read(reg("sp"), 4), RETURN);
        // Feed the remaining TX flag as the peripheral would present it on the next IRQ.
        write(0x800f20, 2, 0);
        write(0x800648, 4, 0);
        write(0x800c26, 1, 2);
        callUntil(0x1028, 0x2c038);
        resumeUntil(RETURN);
        equal("DMA TX acknowledged", read(0x800c26, 1), 2);
        equal("UART TX state", read(0x8433ac, 1), 2);
    }

    private void rebootTimer(boolean cancel) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            // The factory registration site at 0x21eba supplies these three arguments.
            call(0x20be8, 23, 1000, 0x21009);
            equal("reboot slot armed", call(0x20af8, 23), 1);
            if (cancel) {
                call(0x20f20);
                equal("reboot slot canceled", call(0x20af8, 23), 0);
            }
            write(0x800740, 4, 16);
            call(0x2b53c);
            write(0x800740, 4, 16000015);
            call(0x2b53c);
            equal("no early reboot", read(0x80006f, 1), 0);
            write(0x800740, 4, 16000016);
            if (cancel) call(0x2b53c);
            else {
                callUntil(0x2b53c, 0x20d48);
                equal("reboot callback at indirect branch", reg("r3"), 0x21009);
                step();
                equal("reboot callback entry", reg("pc"), 0x21008);
                resumeUntil(0x24bc4);
                resumeUntil(0x11bc);
                resumeUntil(RETURN);
            }
            equal("reboot register at deadline", read(0x80006f, 1), cancel ? 0 : 0x20);
        } finally { cpu.dispose(); }
    }

    @Override public void run() throws Exception {
        for (int analog : new int[]{0, 0x80}) {
            cpu = new EmulatorHelper(currentProgram);
            try { reset(analog); } finally { cpu.dispose(); }
        }
        cpu = new EmulatorHelper(currentProgram);
        try {
            call(0x20, 0, 0, 0x1234, 0x5678);
            equal("suspend command", read(0x80006f, 1), 0x81);
            equal("suspend preserves r2", reg("r2"), 0x1234);
            equal("suspend preserves r3", reg("r3"), 0x5678);
            irq();
        } finally { cpu.dispose(); }
        rebootTimer(false);
        rebootTimer(true);
        println("PASS factory application reset and IRQ");
    }
}
