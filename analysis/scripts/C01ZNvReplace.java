// Recover OTA namespace records at the boundaries between completed flash operations.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class C01ZNvReplace extends C01ZNetworkFlashFixture {
    private static final int OTA_BANKS = 0xe2000, TWO_BANKS = 8192, SIZE = 19;
    private final List<byte[]> boundaries = new ArrayList<>();
    private boolean capturing, erased;

    private void capture() {
        if (capturing) boundaries.add(cpu.readMemory(toAddr(OTA_BANKS), TWO_BANKS));
    }
    @Override protected void programFlash(int address, byte[] bytes) {
        super.programFlash(address, bytes);
        if (address >= OTA_BANKS && address < OTA_BANKS + TWO_BANKS) capture();
    }
    @Override protected void eraseFlashSector(int address) {
        super.eraseFlashSector(address);
        if (address >= OTA_BANKS && address < OTA_BANKS + TWO_BANKS) {
            erased = true;
            capture();
        }
    }

    private byte[] payload(int generation, int length) {
        byte[] result = new byte[length];
        for (int i = 0; i < length; i++) result[i] = (byte)(generation + i * 17);
        return result;
    }
    private void put(int item, byte[] bytes) throws Exception {
        cpu.writeMemory(toAddr(BUFFER), bytes);
        equal("save test record", call(0x2c694, 1, 5, item, bytes.length, BUFFER), 0);
    }
    private byte[] get(int item, int length) throws Exception {
        int result = call(0x2ca8c, 1, 5, item, length, BUFFER);
        if (result == 3) return null;
        equal("load test record", result, 0);
        return cpu.readMemory(toAddr(BUFFER), length);
    }
    private void open(byte[] banks) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        if (banks != null) cpu.writeMemory(toAddr(OTA_BANKS), banks);
        startup("c", 0);
    }

    private void checkBoundaries(int newest, byte[] header, boolean rollover) throws Exception {
        capturing = false;
        byte[] oldValue = payload(newest - 1, SIZE), newValue = payload(newest, SIZE);
        // The ordinary update commits in five operations. A bank switch copies both
        // items, retires the old bank, then publishes the new bank on the last write.
        int count = rollover ? 11 : 5;
        equal("number of completed flash operations", boundaries.size(), count);
        for (int i = 0; i < count; i++) {
            cpu.dispose();
            open(boundaries.get(i));
            byte[] checkpoint = get(10, SIZE);
            byte[] retainedHeader = get(9, header.length);
            if (rollover && i == 9) {
                if (checkpoint != null || retainedHeader != null)
                    throw new IllegalStateException("expected both records to be unavailable between banks");
            } else {
                byte[] expected = i < (rollover ? 10 : 3) ? oldValue : newValue;
                if (!Arrays.equals(expected, checkpoint) || !Arrays.equals(header, retainedHeader))
                    throw new IllegalStateException("record mismatch at flash boundary " + (i + 1));
            }
        }
    }

    private void indexedReadAndRemove(byte[] expected, byte[] header) throws Exception {
        equal("find checkpoint index", call(0x2ca8c, 0, 5, 10, SIZE, BUFFER), 0);
        int index = read(BUFFER, 2), bank = read(BUFFER + 2, 1);
        int pointer = call(0x2c4e0, 5, 10, bank, index, SIZE);
        if (!Arrays.equals(expected, cpu.readMemory(toAddr(pointer), SIZE)))
            throw new IllegalStateException("indexed payload address differs");
        equal("indexed payload length must match", call(0x2c4e0, 5, 10, bank, index, SIZE + 1), 0);
        equal("indexed read", call(0x2c54c, 5, 10, bank, index, SIZE, BUFFER), 0);
        if (!Arrays.equals(expected, cpu.readMemory(toAddr(BUFFER), SIZE)))
            throw new IllegalStateException("indexed read returned different content");
        equal("remove only the selected index", call(0x2c584, 5, 10, bank, index), 0);
        if (get(10, SIZE) != null || !Arrays.equals(header, get(9, header.length)))
            throw new IllegalStateException("indexed deletion affected the wrong record");
    }

    private void completedUpdateCleanup(byte[] header) throws Exception {
        // Place markers on both sides of the OTA pair, and in its inactive bank.
        int left = OTA_BANKS - 4, right = OTA_BANKS + TWO_BANKS;
        write(left, 4, 0x11223344);
        write(right, 4, 0x55667788);
        write(OTA_BANKS + 4096 + 32, 1, 0x81);
        byte[] before = cpu.readMemory(toAddr(OTA_BANKS), TWO_BANKS);
        call(0x2e110, 0x95);
        if (!Arrays.equals(before, cpu.readMemory(toAddr(OTA_BANKS), TWO_BANKS)))
            throw new IllegalStateException("status 0x95 changed OTA banks");
        callUntil(0x2e110, 0x2ce3c, 0);
        equal("OTA cleanup namespace", reg("r0"), 5);
        resumeUntil(RETURN);
        byte[] erasedBanks = new byte[TWO_BANKS];
        Arrays.fill(erasedBanks, (byte)0xff);
        if (!Arrays.equals(erasedBanks, cpu.readMemory(toAddr(OTA_BANKS), TWO_BANKS)))
            throw new IllegalStateException("OTA banks survived completion");
        equal("previous namespace retained", read(left, 4), 0x11223344);
        equal("next namespace retained", read(right, 4), 0x55667788);
        if (get(9, header.length) != null) throw new IllegalStateException("header remained readable");
        for (int ns = 8; ns <= 11; ns++) {
            int address = NETWORK_FLASH + ns * TWO_BANKS;
            write(address + 4, 4, ns);
            write(address + 4096 + 4, 4, ns);
            call(0x2ce3c, ns);
            equal("excluded namespace first bank", read(address + 4, 4), ns);
            equal("excluded namespace second bank", read(address + 4096 + 4, 4), ns);
        }
    }

    @Override public void run() throws Exception {
        open(null);
        try {
            byte[] header = payload(117, 84);
            put(9, header);
            put(10, payload(1, SIZE));
            for (int generation = 2; generation <= 150; generation++) {
                boundaries.clear();
                capturing = true;
                erased = false;
                put(10, payload(generation, SIZE));
                boolean rollover = erased;
                if (generation == 2 || rollover) {
                    checkBoundaries(generation, header, rollover);
                    if (rollover) {
                        indexedReadAndRemove(payload(generation, SIZE), header);
                        completedUpdateCleanup(header);
                        println("PASS factory NV checkpoint replacement and sector rollover");
                        return;
                    }
                }
            }
            throw new IllegalStateException("OTA namespace never switched sector");
        } finally {
            cpu.dispose();
        }
    }
}
