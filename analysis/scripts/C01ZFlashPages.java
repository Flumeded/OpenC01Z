// Exercise stock settings transfers across a page boundary on an emulated SPI port.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZFlashPages extends C01ZEndpointFixture {
    private static final int DATA = 0x80000c, CS = 0x80000d, IRQ = 0x800643;
    private static final int ADDRESS = 0xf90fe;

    private void step() throws Exception {
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
    }

    private void command(int expected) throws Exception {
        resumeUntil(0x3e0);
        equal("selected SPI opcode", read(DATA, 1), expected);
        equal("chip select", read(CS, 1), 0);
        step();
    }

    private void address(int value) throws Exception {
        resumeUntil(0x390);
        equal("address high", read(DATA, 1), value >>> 16);
        resumeUntil(0x3a2);
        equal("address middle", read(DATA, 1), value >>> 8 & 255);
        resumeUntil(0x3b4);
        equal("address low", read(DATA, 1), value & 255);
    }

    private void ready() throws Exception {
        command(5);
        resumeUntil(0x416);
        write(DATA, 1, 0);
        step();
    }

    private void supplySample() throws Exception {
        // Supply measurement itself has a separate ADC replay in C01ZSupplyVoltage.
        resumeUntil(0x26c90);
        cpu.writeRegister("r0", 3300);
        cpu.writeRegister("pc", reg("lr"));
    }

    private void transfer(boolean program) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            write(IRQ, 1, 1);
            for (int i = 0; i < 5; i++) write(BUFFER + i, 1, program ? 0x51 + i : 0);
            // Enter at the wrapper then step over its prologue so the shared
            // fixture's configuration-store shortcut does not intercept this test.
            int entry = program ? 0x2bc50 : 0x2bca0;
            callUntil(entry, entry, ADDRESS, 5, BUFFER);
            step();
            if (program) supplySample();
            int offset = 0;
            for (int length : new int[]{2, 3}) {
                if (program) {
                    command(5);
                    resumeUntil(0x6b0);
                    write(DATA, 1, 0);
                    command(6);
                }
                command(program ? 2 : 3);
                address(ADDRESS + offset);
                for (int i = 0; i < length; i++) {
                    resumeUntil(program ? 0x4dc : 0x572);
                    int sample = 0x51 + offset++;
                    if (program) equal("programmed byte", read(DATA, 1), sample);
                    else write(DATA, 1, sample);
                    step();
                }
                if (program) ready();
            }
            resumeUntil(RETURN);
            equal("final chip select", read(CS, 1), 1);
            equal("restored interrupt enable", read(IRQ, 1), 1);
            for (int i = 0; i < 5; i++) equal("RAM data", read(BUFFER + i, 1), 0x51 + i);
        } finally { cpu.dispose(); }
    }

    private void erase() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            write(IRQ, 1, 1);
            callUntil(0x2bcb4, 0x2bcb4, 0xf9000);
            step();
            supplySample();
            command(5);
            resumeUntil(0x6b0);
            write(DATA, 1, 0);
            command(6);
            command(0x20);
            address(0xf9000);
            ready();
            resumeUntil(RETURN);
            equal("erase released chip", read(CS, 1), 1);
            equal("erase restored IRQ", read(IRQ, 1), 1);
        } finally { cpu.dispose(); }
    }

    private void statusByte(int value) throws Exception {
        command(5);
        resumeUntil(0x6b0);
        write(DATA, 1, value);
        step();
    }

    private void statusPayload(int expected, boolean clear) throws Exception {
        command(6);
        command(1);
        resumeUntil(clear ? 0x662 : 0x61a);
        equal("status register payload", read(DATA, 1), expected);
        equal("interrupts masked during transfer", read(IRQ, 1), 0);
        ready();
    }

    private void armStatusTimer(int previous) throws Exception {
        callUntil(0x27314, 0x690);
        statusByte(previous);
        if (previous != 0) {
            statusPayload(0, true);
        } else {
            resumeUntil(0x2731e);
            step();
            equal("zero status skips redundant clear", reg("pc"), 0x27326);
        }
        resumeUntil(0x20be8);
        equal("timer slot", reg("r0"), 32);
        equal("timer duration in milliseconds", reg("r1"), 5000);
        equal("status callback", reg("r2"), 0x27305);
        resumeUntil(RETURN);
        equal("timer armed", read(0x845104 + 32, 1), 1);
        equal("IRQ restored after setup", read(IRQ, 1), 1);
    }

    private void delayedStatus(int initial, int atExpiry) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            write(IRQ, 1, 1);
            armStatusTimer(initial);
            call(0x27304, 31);
            equal("unrelated slot leaves timer armed", read(0x845104 + 32, 1), 1);
            write(0x800740, 4, 4999 * 16000);
            call(0x2b53c);
            equal("still armed at 4999 ms", read(0x845104 + 32, 1), 1);
            write(0x800740, 4, 5000 * 16000);
            callUntil(0x2b53c, 0x27304);
            equal("slot delivered by factory scheduler", reg("r0"), 32);
            resumeUntil(0x690);
            statusByte(atExpiry);
            if ((atExpiry & 0x1c) != 0x1c) {
                statusPayload(atExpiry | 0x1c, false);
            } else {
                resumeUntil(0x272f2);
                step();
                equal("already set skips status write", reg("pc"), 0x27302);
            }
            resumeUntil(RETURN);
            equal("timer cleared after expiry", read(0x845104 + 32, 1), 0);
            equal("restored IRQ after expiry", read(IRQ, 1), 1);
            equal("flash deselected", read(CS, 1), 1);
        } finally { cpu.dispose(); }
    }

    private int imageMarkers;

    @Override protected void programFlash(int address, byte[] bytes) {
        if (address != 0x70008 && address != 0x8008) {
            super.programFlash(address, bytes);
            return;
        }
        equal("marker address in completion order", address, imageMarkers == 0 ? 0x70008 : 0x8008);
        equal("marker byte count", bytes.length, 1);
        equal("image marker", bytes[0], imageMarkers == 0 ? 0x4b : 0);
        imageMarkers++;
    }

    private void otaBootRecord() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            // Start at the factory OTA completion callback with an initialized journal.
            write(read(0x25d00, 4) + 0x1a, 1, 1);
            callUntil(0x30ca8, 0x2de20, 2, 0);
            resumeUntil(0x25d18);
            equal("both image markers submitted before journal", imageMarkers, 2);
            resumeUntil(0x27314);
            equal("OTA completion journal event", read(read(0x25d04, 4) + 4, 1), 3);
            statusByte(0);
            resumeUntil(0x438);
            equal("boot record sector", reg("r0"), 0xf7000);
            command(6);
            command(0x20);
            address(0xf7000);
            ready();
            resumeUntil(0x48c);
            equal("boot record destination", reg("r0"), 0xf7000);
            equal("boot record size", reg("r1"), 12);
            int record = reg("r2");
            equal("staged image address", read(record + 4, 4), 0x70000);
            equal("next boot state", read(record + 8, 1), 1);
            equal("loader checksum", read(record, 4), read(record + 4, 4) + read(record + 8, 1));
            command(6);
            command(2);
            address(0xf7000);
            for (int i = 0; i < 12; i++) {
                resumeUntil(0x4dc);
                equal("record byte on emulated SPI port", read(DATA, 1), read(record + i, 1));
                step();
            }
            ready();
            resumeUntil(0x11bc);
        } finally { cpu.dispose(); }
    }

    @Override public void run() throws Exception {
        transfer(false);
        transfer(true);
        erase();
        delayedStatus(0x1c, 0xa0);
        delayedStatus(0, 0xbc);
        otaBootRecord();
        println("PASS factory flash page boundaries");
    }
}
