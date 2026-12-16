// Replay the factory application's oscillator calibration and radio register setup.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZRadioStartup extends C01ZEndpointFixture {
    private void step() throws Exception {
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
    }

    private void analogRead(int address, int result) throws Exception {
        resumeUntil(0x115e);
        equal("analog address", read(0x8000b8, 1), address);
        write(0x8000b9, 1, result);
        step();
    }

    private void analogWrite(int address, int value) throws Exception {
        resumeUntil(0x119c);
        equal("analog destination", read(0x8000b8, 1), address);
        equal("analog data", read(0x8000b9, 1), value);
        step();
    }

    private void clockStartup(int coarse, int fine) throws Exception {
        write(0x800c20, 2, 0xffff);
        callUntil(0x24bf8, 0x2d994);
        analogWrite(0x30, 0x60);
        analogWrite(0xc6, 0xf6);
        analogWrite(0xc6, 0xf7);
        analogRead(0xcf, 0);
        analogRead(0xcf, 0x80);
        analogRead(0xcf, 0x40);
        analogRead(0xc9, coarse);
        analogWrite(0x32, coarse);
        analogRead(0xca, fine);
        analogWrite(0x31, fine);
        analogWrite(0xc6, 0xf6);
        analogWrite(0x30, 0x20);
        resumeUntil(0x24bfc);
        equal("DMA channels disabled after clock startup", read(0x800c20, 2), 0);
    }

    private void aesBlockIo(boolean decrypt) throws Exception {
        int mode = decrypt ? 1 : 0;
        int control = 0x800540, data = 0x800548;
        int key = BUFFER, input = BUFFER + 32, output = BUFFER + 64;
        for (int i = 0; i < 16; i++) {
            write(key + i, 1, 0x40 + i);
            write(input + i, 1, 0xf0 - i);
        }
        int afterStore = decrypt ? 0x315aa : 0x3152a;
        int loadResult = decrypt ? 0x315c2 : 0x31542;
        write(control, 1, 0x82 | (mode ^ 1));
        callUntil(decrypt ? 0x31568 : 0x314ec, afterStore, key, input, output);
        equal("AES operation and preserved control bits", read(control, 1), 0x82 | mode);
        for (int i = 0; i < 16; i++) equal("test key byte", read(0x800550 + i, 1), 0x40 + i);
        for (int i = 0; i < 4; i++) {
            equal("input word supplied to peripheral", read(data, 4), read(input + 4*i, 4));
            step();
            if (i < 3) resumeUntil(afterStore);
        }
        write(control, 1, 0x84 | mode);
        for (int i = 0; i < 4; i++) {
            resumeUntil(loadResult);
            write(data, 4, 0xab891234 + i);
            step();
        }
        resumeUntil(RETURN);
        equal("driver return", reg("r0"), 0);
        for (int i = 0; i < 4; i++)
            equal("output from emulated peripheral", read(output + 4*i, 4), 0xab891234 + i);
    }

    private void registerTable(int table, int count) throws Exception {
        equal("table address", reg("r0"), table);
        equal("table length", reg("r1"), count);
        for (int i = 0; i < count; i++) {
            int record = table + 4 * i;
            equal("digital register command", read(record + 3, 1), 0xc3);
            resumeUntil(0x3163e);
            equal("store address", reg("r3"), 0x1000000 + read(record, 2));
            equal("store data", reg("r1"), read(record + 2, 1));
            step();
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            aesBlockIo(false);
            aesBlockIo(true);
            clockStartup(0x35, 0xa1);
            clockStartup(0xc4, 0x29);
            write(0x800c20, 1, 0xa1);
            callUntil(0x24cd0, 0x32164);
            equal("Zigbee mode from application main", reg("r0"), 8);
            resumeUntil(0x315e8);
            registerTable(0x5a1e4, 7);
            resumeUntil(0x315e8);
            registerTable(0x8434cc, 27);
            resumeUntil(0x24cd6);
            equal("RX and TX DMA enabled, other bits preserved", read(0x800c20, 1), 0xad);
            equal("saved radio mode", read(0x84d2de, 2), 8);
        } finally { cpu.dispose(); }
        println("PASS factory oscillator and radio startup");
    }
}
