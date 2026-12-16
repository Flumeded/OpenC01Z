// Inspect factory OTA requests at the APS boundary, before radio transmission.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZOtaTransfer extends C01ZEndpointFixture {
    private static final int OTA_CONTEXT = 0x848c94;
    private static final int DOWNLOAD_VERSION = 0x843434;
    private static final int FILE_OFFSET = 0x843440;
    private static final int ZCL_SEQUENCE = 0x8483e4;

    private void request(int offset, int expectedSize, int sequence) throws Exception {
        write(FILE_OFFSET, 4, offset);
        callUntil(0x2ea18, 0x2da80, 2, 0x1234, 0x104);
        int frame = read(reg("sp"), 4);
        equal("destination address", read(reg("r1"), 2), 0x1234);
        equal("OTA cluster", reg("r2"), 0x19);
        equal("block request frame length", reg("r3"), 19);
        equal("frame control", read(frame, 1), 1);
        equal("sequence", read(frame + 1, 1), sequence);
        equal("Image Block Request", read(frame + 2, 1), 3);
        equal("minimum period field present", read(frame + 3, 1), 2);
        equal("manufacturer", read(frame + 4, 2), 0x1141);
        equal("image type", read(frame + 6, 2), 0xd3a3);
        equal("download version", read(frame + 8, 4), 0x01020304);
        equal("requested offset", read(frame + 12, 4), offset);
        equal("maximum data size", read(frame + 16, 1), expectedSize);
        equal("minimum block period", read(frame + 17, 2), 25);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x1fc3c);
            write(OTA_CONTEXT + 8, 4, 150);
            write(DOWNLOAD_VERSION, 4, 0x01020304);
            write(0x84786e, 2, 25);
            write(ZCL_SEQUENCE, 1, 0x2a);
            request(0, 64, 0x2a);
            request(64, 64, 0x2b);
            request(64, 64, 0x2c);
            request(128, 22, 0x2d);
            request(149, 1, 0x2e);

            callUntil(0x2eb2c, 0x2b1c8);
            equal("25 ms minimum period", reg("r1"), 25000);
            equal("deferred block task", read(reg("r0"), 4), 0x2dd8d);
            write(0x84786e, 2, 0);
            callUntil(0x2eb2c, 0x2b1c8);
            equal("two-second response timeout", reg("r1"), 2000000);
            equal("timeout handler", read(reg("r0"), 4), 0x2ed2d);

            write(OTA_CONTEXT + 0x1e, 1, 0);
            for (int timeout = 1; timeout <= 9; timeout++) {
                callUntil(0x2ed2c, 0x1618);
                equal("timeout count", read(OTA_CONTEXT + 0x1e, 1), timeout);
                equal("scheduled retry callback", reg("r0"), 0x2eb2d);
            }
            callUntil(0x2ed2c, 0x2ec90);
            equal("terminal timeout count", read(OTA_CONTEXT + 0x1e, 1), 10);
            equal("Upgrade End abort status", read(reg("r0"), 1), 0x95);
            println("PASS factory OTA block requests and retry limit");
        } finally {
            cpu.dispose();
        }
    }
}
