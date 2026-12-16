// Persist OTA progress with the factory NV driver and restart with only the flash retained.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZOtaCheckpoint extends C01ZNetworkFlashFixture {
    // Synthetic Zigbee envelope around the beginning of the stock application.
    private static final int BODY_SIZE = 341476, IMAGE_SIZE = BODY_SIZE + 62, IMAGE_VERSION = 102;
    private static final int STAGING = 0x70000;
    private final byte[] staging = new byte[(IMAGE_SIZE + 4095) & ~4095];
    private static final int INFO = 0x848cdc, FILE_OFFSET = 0x843440, OTA_STATE = 0x847870;
    private static final int METADATA = BUFFER, SCRATCH = BUFFER + 128;

    private void start(byte[] flash) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        if (flash == null) initializeErasedNetworkFlash();
        else cpu.writeMemory(toAddr(NETWORK_FLASH), flash);
        startup("c", 0);
        call(0x1fc3c);
    }

    private byte[] snapshot() {
        return cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH);
    }

    private void reopen(byte[] flash) throws Exception {
        cpu.dispose();
        start(flash);
    }

    @Override protected void eraseFlashSector(int address) {
        if (address >= STAGING && address < STAGING + staging.length)
            Arrays.fill(staging, address - STAGING, address - STAGING + 4096, (byte)0xff);
        else super.eraseFlashSector(address);
    }
    @Override protected void programFlash(int address, byte[] bytes) {
        if (address >= STAGING && address <= STAGING + staging.length - bytes.length) {
            for (int i = 0; i < bytes.length; i++) staging[address - STAGING + i] &= bytes[i];
        } else super.programFlash(address, bytes);
    }
    @Override protected byte[] readFlash(int address, int size) {
        if (address >= STAGING && address <= STAGING + staging.length - size)
            return Arrays.copyOfRange(staging, address - STAGING, address - STAGING + size);
        return super.readFlash(address, size);
    }

    private void acceptHeader() throws Exception {
        int source = SCRATCH, reply = SCRATCH + 32, ieeeReply = SCRATCH + 96;
        write(source, 2, 0x104);
        write(source + 2, 2, 0x1234);
        write(source + 6, 1, 3);
        write(source + 7, 1, 1);
        write(source + 8, 1, 1);
        write(reply, 1, 0);
        write(reply + 1, 2, 0x1141);
        write(reply + 3, 2, 0xd3a3);
        write(reply + 5, 4, IMAGE_VERSION);
        write(reply + 9, 4, IMAGE_SIZE);
        callUntil(0x2edac, 0x1618, source, 2, reply);
        equal("query dispatch asks for the server IEEE address", reg("r0"), 0x2dda1);
        write(ieeeReply + 7, 4, ieeeReply + 16);
        write(ieeeReply + 17, 1, 0);
        write(ieeeReply + 18, 4, 0x01020304);
        write(ieeeReply + 22, 4, 0x05060708);
        call(0x2eb64, ieeeReply);
        equal("first block requested at offset zero", read(FILE_OFFSET, 4), 0);

        write(METADATA, 4, 0x0beef11e);
        write(METADATA + 4, 2, 0x0100);
        write(METADATA + 6, 2, 56);
        write(METADATA + 10, 2, 0x1141);
        write(METADATA + 12, 2, 0xd3a3);
        write(METADATA + 14, 4, IMAGE_VERSION);
        write(METADATA + 18, 2, 2);
        write(METADATA + 52, 4, IMAGE_SIZE);
        int offset = 0;
        for (int size : new int[]{17, 20, 19}) {
            receiveBlock(source, reply, METADATA + offset, offset, size);
            offset += size;
        }
        equal("accepted header stored", call(0x2ca8c, 1, 5, 9, 84, BUFFER + 400), 0);
        equal("stored image size", read(BUFFER + 400 + 52, 4), IMAGE_SIZE);
    }

    private void receiveBlock(int source, int reply, int data, int offset, int size) throws Exception {
        write(reply, 1, 0);
        write(reply + 1, 2, 0x1141);
        write(reply + 3, 2, 0xd3a3);
        write(reply + 5, 4, IMAGE_VERSION);
        write(reply + 9, 4, offset);
        write(reply + 13, 1, size);
        write(reply + 14, 4, data);
        equal("active download", read(OTA_STATE, 1), 1);
        callUntil(0x2edac, 0x2e338, source, 5, reply);
        equal("incoming block length", reg("r0"), size);
        equal("incoming block data", reg("r1"), data);
        int returnAddress = reg("lr") & ~1;
        resumeUntil(returnAddress);
        equal("parser status at offset " + offset, reg("r0"), 0);
        resumeUntil(0x1618);
        equal("accepted block posts checkpoint task", reg("r0"), 0x2ddcd);
        equal("file offset advances", read(FILE_OFFSET, 4), offset + size);
        resumeUntil(0x2da80);
        int frame = read(reg("sp"), 4);
        equal("requests more data", read(frame + 2, 1), 3);
        equal("next offset", read(frame + 12, 4), offset + size);
        call(0x2ddcc); // Execute the task whose address was observed above.
    }

    private void restoreChecks(int expectedOffset) {
        equal("pending version", read(0x843434, 4), IMAGE_VERSION);
        equal("server stack version", read(0x843450, 2), 2);
        equal("manufacturer", read(0x84786c, 2), 0x1141);
        equal("image type", read(0x843444, 2), 0xd3a3);
        equal("image size", read(0x848c9c, 4), IMAGE_SIZE);
        equal("server IEEE address", read(0x843448, 4), 0x01020304);
        equal("server profile", read(0x848ca8, 2), 0x104);
        equal("server endpoint", read(0x848caf, 1), 3);
        equal("restored file offset", read(FILE_OFFSET, 4), expectedOffset);
    }

    private void confirmNextBlock(int offset) throws Exception {
        int source = SCRATCH, reply = SCRATCH + 32;
        write(source, 2, 0x104);
        write(source + 2, 2, 0x1234);
        write(source + 6, 1, 3);
        write(source + 7, 1, 1);
        write(source + 8, 1, 1);
        write(reply, 1, 0);
        write(reply + 1, 2, 0x1141);
        write(reply + 3, 2, 0xd3a3);
        write(reply + 5, 4, IMAGE_VERSION);
        write(reply + 9, 4, IMAGE_SIZE);
        callUntil(0x2edac, 0x2da80, source, 2, reply);
        int frame = read(reg("sp"), 4);
        equal("server address", read(reg("r1"), 2), 0x1234);
        equal("OTA cluster", reg("r2"), 0x19);
        equal("Image Block Request", read(frame + 2, 1), 3);
        equal("version on resumed request", read(frame + 8, 4), IMAGE_VERSION);
        equal("first request after restart", read(frame + 12, 4), offset);
        equal("requested size", read(frame + 16, 1), 64);
    }

    private void bodyBlock(int offset) throws Exception {
        // This replay only needs the first 7 KiB. The factory maps the first 0x1970
        // bytes at zero and maps the subsequent application bytes at offset + 0x8000.
        int pos = offset - 62, data = BUFFER + 256;
        for (int i = 0; i < 64; i++) {
            int address = pos + i;
            write(data + i, 1, read(address < 0x1970 ? address : address + 0x8000, 1));
        }
        receiveBlock(SCRATCH, SCRATCH + 32, data, offset, 64);
    }

    @Override public void run() throws Exception {
        start(null);
        try {
            equal("stock application length in header", read(24, 4), BODY_SIZE);
            acceptHeader();
            byte[] headerOnly = snapshot();
            // Three header fragments and the sub-element header make four accepted blocks.
            write(METADATA, 2, 0);
            write(METADATA + 2, 4, BODY_SIZE);
            receiveBlock(SCRATCH, SCRATCH + 32, METADATA, 56, 6);
            int offset = 62, savedOffset = 0;
            byte[] firstCheckpoint = null;
            for (int block = 5; block <= 99; block++) {
                bodyBlock(offset);
                offset += 64;
                equal("checkpoint task count", read(0x847860, 1), block % 49);
                if (block == 48 && call(0x2ca8c, 1, 5, 10, 19, METADATA) == 0)
                    throw new IllegalStateException("checkpoint saved early");
                if (block == 49 || block == 98) {
                    equal("persisted checkpoint", call(0x2ca8c, 1, 5, 10, 19, METADATA), 0);
                    savedOffset = read(METADATA, 4);
                    equal("checkpoint file offset", savedOffset, offset);
                    if (block == 49) firstCheckpoint = snapshot();
                }
            }
            byte[] progress = snapshot();
            byte[] staged = staging.clone();
            reopen(headerOnly);
            restoreChecks(62);
            confirmNextBlock(0);
            reopen(firstCheckpoint);
            restoreChecks(2942);
            confirmNextBlock(0);
            // The small-offset replay starts a new download and erases staging.
            System.arraycopy(staged, 0, staging, 0, staging.length);
            reopen(progress);
            restoreChecks(savedOffset);
            confirmNextBlock(savedOffset);
            bodyBlock(savedOffset);
            equal("retransmitted block restores live offset", read(FILE_OFFSET, 4), offset);
            for (int pos = 128; pos < 6000; pos++)
                equal("received application byte in staging", staging[pos] & 255, read(pos, 1));
            if (!Arrays.equals(staged, staging))
                throw new IllegalStateException("retransmission changed staged data");
            // Separately exercise the checkpoint task's download-complete branch.
            write(OTA_STATE, 1, 2);
            call(0x2ddcc);
            equal("completion forces immediate save", call(0x2ca8c, 1, 5, 10, 19, METADATA), 0);
            equal("forced checkpoint offset", read(METADATA, 4), offset);
            equal("checkpoint counter reset", read(0x847860, 1), 0);
            println("PASS factory OTA checkpoint persistence and resume");
        } finally {
            cpu.dispose();
        }
    }
}
