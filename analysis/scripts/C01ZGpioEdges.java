// Follow stock GPIO interrupt registrations and sample both input levels.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZGpioEdges extends C01ZEndpointFixture {
    private static final int SLOTS = 0x845d94, IRQ_LIST = 0x84780c;
    private static final int INPUT = 0x800580, POLARITY = 0x800584;

    private void optionalStartupPin() throws Exception {
        write(0x847815, 2, 0xcccc);
        write(0x847818, 4, 0x55555555);
        callUntil(0x24d0c, 0x12238);
        equal("first option byte", reg("r0"), 0x847816);
        equal("second option byte", reg("r1"), 0x847815);
        int pin = reg("r2");
        write(pin, 2, 0xcccc);
        resumeUntil(0x2ceee);
        equal("startup pin gate", reg("r0"), 0);
        equal("option bytes", read(0x847815, 2), 0x0100);
        equal("port and bit", read(pin, 2), 0x0101);
        resumeUntil(0x2cef8);
        resumeUntil(0x24d10);
        equal("encoded pin untouched", read(0x847818, 4), 0x55555555);
    }

    private void receivePathPins() throws Exception {
        int txLatch = 0x80058b, rxLatch = 0x800593;
        write(0x848cf8, 2, 0x0110);
        write(0x848cf0, 2, 0x0220);
        write(txLatch, 1, 0xb7);
        write(rxLatch, 1, 0x45);
        write(0x848d0e, 1, 0);
        callUntil(0xd76, 0xd92);
        equal("disabled TX latch", read(txLatch, 1), 0xb7);
        equal("disabled RX latch", read(rxLatch, 1), 0x45);
        write(0x848d0e, 1, 1);
        callUntil(0xd76, 0x2f510);
        equal("TX pin", reg("r0"), 0x0110);
        equal("TX low", reg("r1"), 0);
        resumeUntil(0xd88);
        equal("only TX cleared", read(txLatch, 1), 0xa7);
        equal("RX unchanged", read(rxLatch, 1), 0x45);
        resumeUntil(0x2f510);
        equal("RX pin", reg("r0"), 0x0220);
        equal("RX high", reg("r1"), 1);
        resumeUntil(0xd92);
        equal("TX stays low", read(txLatch, 1), 0xa7);
        equal("only RX set", read(rxLatch, 1), 0x65);
    }

    private void inputPads() throws Exception {
        // Model the byte returned by the analog bus. The firmware selects the bank and mask.
        for (int[] pin : new int[][]{{0x102, 0xbd}, {0x180, 0xbd}, {0x208, 0xc0}}) {
            int mask = pin[0] & 255;
            for (int enable : new int[]{0, 1}) {
                int original = enable == 0 ? 0xff : 0x40;
                write(0x8000b9, 1, original);
                callUntil(0x31884, 0x113c, pin[0], enable);
                equal("analog read register", reg("r0"), pin[1]);
                resumeUntil(0x117c);
                equal("analog write register", reg("r0"), pin[1]);
                equal("input enable mask", reg("r1"), enable == 0 ? original & ~mask : original | mask);
                resumeUntil(RETURN);
            }
        }
        int[] pull = {0, 1, 3, 2, 0};
        for (int setting = 0; setting < pull.length; setting++) {
            callUntil(0x26664, 0x31818, 0x102, setting);
            equal("pull pin", reg("r0"), 0x102);
            equal("pull mode", reg("r1"), pull[setting]);
            resumeUntil(RETURN);
        }
    }

    private void diagnosticPinMap() throws Exception {
        int[] portAndBit = {0x0000, 0x0100, 0x0700, 0x0101, 0x0401, 0x0501, 0x0601, 0x0701,
                            0x0002, 0x0102, 0x0202, 0x0302, 0x0402, 0x0203, 0x0303, 0x0403, 0x0703};
        for (int i = 0; i < portAndBit.length; i++) {
            int fields = call(0x29ba0, i);
            equal("factory GPIO test ID", read(fields - 4, 4), i);
            equal("diagnostic pin port and bit", read(fields, 2), portAndBit[i]);
        }
        equal("out-of-range diagnostic ID", call(0x29ba0, 18), 0);
    }

    private void routeTable() throws Exception {
        // Fixture routing table: bank A bit 1 uses interrupt class 2, D3 uses class 3.
        write(0x845d88, 1, 2);
        write(0x845d8c, 4, BUFFER);
        write(BUFFER, 4, 0x00010002);
        write(BUFFER + 4, 4, 0x00030303);
        equal("matching first pin", call(0x263b8, 0, 1), 2);
        equal("matching second pin", call(0x263b8, 3, 3), 3);
        equal("unlisted pin", call(0x263b8, 0, 3), 1);
    }

    private void registerSlots() throws Exception {
        call(0x265a8);
        for (int i = 0; i < 16; i++) {
            int slot = SLOTS + i * 20;
            int wrapper = 0x2656c - 12 * i;
            equal("installed callback " + i, read(slot + 4, 4), wrapper | 1);
            equal("unknown initial level", read(slot + 16, 1), 2);
            int bank = i < 8 ? 0 : 3, bit = i % 8;
            write(slot + 8, 1, bank);
            write(slot + 9, 1, bit);
            write(slot + 12, 1, 2); // Admit both levels.
            call(0x2679c, 0, slot + 8, i);
            equal("opposite of initial low", read(slot + 16, 1), 1);
            equal("slot enabled", read(slot + 18, 1), 1);
            equal("one registration per pin", call(0x2cf84, IRQ_LIST), i + 1);
        }
    }

    private void sample(int i, boolean high) throws Exception {
        int slot = SLOTS + i * 20;
        int bank = read(slot + 8, 1), bit = read(slot + 9, 1);
        int pin = 1 << bit, input = INPUT + 8 * bank;
        int irqClass = call(0x263b8, bank, bit);
        int state = read(input, 1);
        write(input, 1, high ? state | pin : state & ~pin);
        callUntil(0x2be98, 0x2bf0c, irqClass);
        equal("registered target", reg("r3"), read(slot + 4, 4));
        resumeUntil(0x263f8);
        equal("callback slot argument", reg("r0"), i);
        resumeUntil(RETURN);
        equal("next expected level", read(slot + 16, 1), high ? 0 : 1);
        equal("rearmed polarity", read(POLARITY + 8 * bank, 1) & pin, high ? pin : 0);
    }

    private void notification(int slotNumber, int level, boolean deliver) throws Exception {
        int slot = SLOTS + 20 * slotNumber;
        int bank = read(slot + 8, 1), bit = read(slot + 9, 1);
        write(INPUT + 8 * bank, 1, level << bit);
        int irqClass = call(0x263b8, bank, bit);
        callUntil(0x2be98, 0x26470, irqClass);
        equal("application notification gate", reg("r7"), deliver ? 1 : 0);
        if (deliver) {
            resumeUntil(0x264b4);
            equal("application callback port", reg("r0"), bank);
            equal("application callback bit", reg("r1"), bit);
            equal("fixture callback", reg("r3"), 0x263b5);
        }
        resumeUntil(RETURN);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            inputPads();
            routeTable();
            diagnosticPinMap();
            registerSlots();
            // A1 belongs to class 2. An interrupt from class 1 must leave it armed for high.
            write(INPUT, 1, 2);
            call(0x2be98, 1);
            equal("other class ignored", read(SLOTS + 20 + 16, 1), 1);
            write(INPUT, 1, 0);
            for (int i = 0; i < 16; i++) {
                sample(i, true);
                sample(i, false);
            }
            equal("edge rearm reuses registrations", call(0x2cf84, IRQ_LIST), 16);
            int slot = SLOTS + 3 * 20;
            write(slot, 4, 0x263b5); // Use a return-only function as the test observer.
            write(slot + 12, 1, 1);
            notification(3, 1, true);
            notification(3, 0, false);
            write(slot + 12, 1, 0);
            notification(3, 1, false);
            notification(3, 0, true);
            write(slot + 12, 1, 2);
            notification(3, 1, true);
            notification(3, 0, true);
            optionalStartupPin();
            receivePathPins();
            println("PASS factory GPIO interrupt slots");
        } finally { cpu.dispose(); }
    }
}
