// Run the factory application's capacity check and read-only SPI transactions with a modeled flash bus.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZFlashIdentity extends C01ZEndpointFixture {
    private static final int DATA = 0x80000c, CONTROL = 0x80000d, IRQ = 0x800643;
    private static final int MAC_SECTOR = 0x8433b4, CONFIG_SECTOR = 0x8433b0;

    private void step() throws Exception {
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
    }

    private void command(int opcode) throws Exception {
        // Last write in flash_send_cmd has reached the emulated data register.
        equal("SPI opcode", read(DATA, 1), opcode);
        equal("chip selected", read(CONTROL, 1), 0);
    }

    private void capacity(int startMac, int startConfig, int vendor, int type, int density,
                          boolean accepted, int expectedMac, int expectedConfig) throws Exception {
        write(MAC_SECTOR, 4, startMac);
        write(CONFIG_SECTOR, 4, startConfig);
        write(IRQ, 1, 1);
        int initialTick = read(0x800740, 4);
        callUntil(0x24c18, 0x3e0);
        command(0x9f);
        equal("interrupts paused for ID read", read(IRQ, 1), 0);
        for (int value : new int[]{vendor, type, density}) {
            resumeUntil(0x706);
            write(DATA, 1, value);
            step();
        }
        resumeUntil(0x1024);
        equal("completion hook receives the initial tick", reg("r0"), initialTick);
        step();
        equal("completion hook returns directly to the ID reader", reg("pc"), 0x722);
        resumeUntil(0x2c124);
        equal("three JEDEC bytes in wire order", read(reg("r4"), 4), vendor | type << 8 | density << 16);
        equal("interrupts restored", read(IRQ, 1), 1);
        equal("chip deselected", read(CONTROL, 1), 1);
        if (accepted) {
            resumeUntil(0x24c1c);
        } else {
            resumeUntil(0x2c132);
            step();
            equal("startup stays in the mismatch loop", reg("pc"), 0x2c132);
        }
        equal("MAC sector after check", read(MAC_SECTOR, 4), expectedMac);
        equal("factory configuration sector after check", read(CONFIG_SECTOR, 4), expectedConfig);
    }

    private void readBytes(int length) throws Exception {
        int address = 0x0f8123;
        write(BUFFER, 4, 0xeeeeeeee);
        write(IRQ, 1, 0);
        callUntil(0x520, 0x3e0, address, length, BUFFER);
        command(0x03);
        resumeUntil(0x390);
        equal("high address byte", read(DATA, 1), 0x0f);
        resumeUntil(0x3a2);
        equal("middle address byte", read(DATA, 1), 0x81);
        resumeUntil(0x3b4);
        equal("low address byte", read(DATA, 1), 0x23);
        for (int n = 0; n < length; n++) {
            resumeUntil(0x572);
            write(DATA, 1, 0x31 + n);
            step();
        }
        resumeUntil(RETURN);
        for (int n = 0; n < 4; n++)
            equal("destination byte " + n, read(BUFFER + n, 1), n < length ? 0x31 + n : 0xee);
        equal("disabled IRQ preserved", read(IRQ, 1), 0);
        equal("read released flash", read(CONTROL, 1), 1);
    }

    private void uniqueId(int jedec, int opcode, int changeAt) throws Exception {
        final int out = BUFFER + 16;
        for (int i = -1; i <= 16; i++) write(out + i, 1, 0xee);
        callUntil(0x7e4, 0x3e0, BUFFER, out);
        command(0x9f);
        for (int shift : new int[]{0, 8, 16}) {
            resumeUntil(0x706);
            write(DATA, 1, jedec >>> shift & 255);
            step();
        }
        if (opcode != 0) {
            resumeUntil(0x3e0);
            command(opcode);
            resumeUntil(0x388);
            equal("UID address", reg("r0"), opcode == 0x5a ? 0x80 : 0);
            for (int i = 0; i < 16; i++) {
                resumeUntil(0x784);
                int sample = i % 2 == 0 ? 0x51 : 0x01;
                write(DATA, 1, i == changeAt ? sample ^ 1 : sample);
                step();
            }
        }
        resumeUntil(RETURN);
        equal("vendor and type only", read(BUFFER, 4), jedec & 0xffff);
        equal("UID recognized", reg("r0"), opcode != 0 && changeAt >= 0 ? 1 : 0);
        for (int i = 0; i < 16; i++) {
            int sample = i % 2 == 0 ? 0x51 : 0x01;
            int expected = i == changeAt ? sample ^ 1 : sample;
            equal("caller UID byte", read(out + i, 1), opcode == 0 ? 0xee : expected);
        }
        equal("leading guard", read(out - 1, 1), 0xee);
        equal("trailing guard", read(out + 16, 1), 0xee);
    }

    private void status() throws Exception {
        write(IRQ, 1, 1);
        callUntil(0x690, 0x3e0);
        command(5);
        resumeUntil(0x6b0);
        write(DATA, 1, 0xa6);
        resumeUntil(RETURN);
        equal("status reader returns peripheral byte", reg("r0"), 0xa6);
        equal("status reader restored IRQ", read(IRQ, 1), 1);

        callUntil(0x3f4, 0x3e0);
        command(5);
        for (int value : new int[]{1, 3, 2}) {
            resumeUntil(0x416);
            write(DATA, 1, value);
            step();
        }
        resumeUntil(RETURN);
        equal("flash released once busy bit cleared", read(CONTROL, 1), 1);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            int mac = read(MAC_SECTOR, 4), cfg = read(CONFIG_SECTOR, 4);
            equal("factory 101 initial MAC sector", mac, 0xff000);
            equal("factory 101 initial config sector", cfg, 0xfe000);
            capacity(mac, cfg, 0xc8, 0x60, 0x14, true, mac, cfg);
            capacity(mac, cfg, 0xef, 0x40, 0x14, true, mac, cfg);
            for (int density : new int[]{0x12, 0x13, 0x15, 0xff})
                capacity(mac, cfg, 0xc8, 0x60, density, false, mac, cfg);
            capacity(0x76000, 0x77000, 0xc8, 0x60, 0x13, true, 0x76000, 0x77000);
            capacity(0x76000, 0x77000, 0xc8, 0x60, 0x14, true, mac, cfg);
            readBytes(0);
            readBytes(3);
            status();
            for (int vendorType : new int[]{0x6085, 0x60c8, 0x4051, 0x40c8})
                uniqueId(0x140000 | vendorType, 0x4b, 15);
            uniqueId(0x13311c, 0x5a, 0);
            uniqueId(0x14311c, 0x5a, -1);
            uniqueId(0x1440ef, 0, -1);
        } finally { cpu.dispose(); }
        println("PASS factory flash identity and address selection");
    }
}
