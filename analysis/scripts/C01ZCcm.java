// Replay factory CCM and Green Power authentication against synthetic known-answer vectors.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;
import java.util.HexFormat;

public class C01ZCcm extends C01ZEndpointFixture {
    // Expected ciphertext and tag are independent Python cryptography AESCCM outputs.
    private void ccmVector(int length, int headerLength, int tagLength, String expected) throws Exception {
        int message = BUFFER + 1024, key = message + 128, nonce = key + 16, header = nonce + 16;
        int tag = message + length, guard = tag + tagLength;
        for (int i = 0; i < length; i++) write(message + i, 1, i);
        for (int i = 0; i < 16; i++) write(key + i, 1, i);
        for (int i = 0; i < 13; i++) write(nonce + i, 1, 48 + i);
        for (int i = 0; i < headerLength; i++) write(header + i, 1, 80 + i);
        write(guard, 1, 0xa5);
        int dataBlocks = (length + 15) / 16;
        int macBlocks = 1 + (headerLength + 2 + 15) / 16 + dataBlocks;
        if (tagLength == 4) {
            callUntil(0x4dc64, 0x4d970, key, nonce, headerLength, header, length, message);
            aesBlocks(macBlocks);
            resumeUntil(0x4dc38);
        } else {
            callUntil(0x4d970, 0x4d970, tagLength, key, nonce, message, length, header, headerLength, tag);
            aesBlocks(macBlocks);
            resumeUntil(RETURN);
            equal("computed authentication tag", reg("r0"), 0);
            callUntil(0x4dc38, 0x4dc38, tagLength, key, nonce, message, length, header, headerLength, tag);
        }
        resumeUntil(0x4db38);
        aesBlocks(1 + dataBlocks);
        resumeUntil(RETURN);
        if (tagLength == 4) equal("encoded length includes tag", reg("r0"), length + tagLength);
        String actual = HexFormat.of().formatHex(cpu.readMemory(toAddr(message), length + tagLength));
        if (!expected.equals(actual)) throw new IllegalStateException("CCM vector mismatch: " + actual);
        equal("end guard preserved", read(guard, 1), 0xa5);

        if (tagLength == 4) {
            callUntil(0x4dd68, 0x4dcd4, key, nonce, headerLength, header, length + tagLength, message);
        } else {
            callUntil(0x4dcd4, 0x4dcd4, tagLength, key, nonce, message, length, header, headerLength, tag);
        }
        resumeUntil(0x4db38);
        aesBlocks(1 + dataBlocks);
        if (tagLength == 4) {
            resumeUntil(0x4dd00);
        } else {
            resumeUntil(RETURN);
            callUntil(0x4dd00, 0x4dd00, tagLength, key, nonce, message, length, header, headerLength, tag);
        }
        aesBlocks(macBlocks);
        resumeUntil(RETURN);
        equal("authentic message accepted", reg("r0"), 0);
        for (int i = 0; i < length; i++) equal("recovered plaintext", read(message + i, 1), i);
        equal("decoder preserved end guard", read(guard, 1), 0xa5);
    }

    private void greenPowerVector(int addressMode, int level, String headerHex, String wireHex,
                                  boolean damagedTag) throws Exception {
        int request = BUFFER + 64, message = BUFFER + 256, key = message + 16;
        cpu.writeMemory(toAddr(request), new byte[40]);
        for (int i = 0; i < 16; i++) write(key + i, 1, i);
        write(request, 4, message);
        write(request + 4, 4, 0x11223344);
        write(request + 8, 4, 0x12345678);
        write(request + 16, 4, 0x11223344);
        write(request + 20, 4, 0x50607080);
        write(request + 33, 1, addressMode);
        write(request + 34, 1, level);
        write(request + 36, 1, 7);
        write(request + 38, 1, 3);
        byte[] wire = HexFormat.of().parseHex(wireHex);
        cpu.writeMemory(toAddr(message), Arrays.copyOf(wire, 3));
        cpu.writeMemory(toAddr(request + 12), Arrays.copyOfRange(wire, 3, 7));
        if (damagedTag) write(request + 15, 1, read(request + 15, 1) ^ 1);
        callUntil(0x346b0, 0x34508, request, key);
        int nonce = read(reg("sp") + 4, 4);
        resumeUntil(0x34594);
        equal("nonce source address", read(nonce, 4), 0x11223344);
        equal("nonce source upper bytes", read(nonce + 4, 4), addressMode == 2 ? 0x50607080 : 0x11223344);
        equal("nonce frame counter", read(nonce + 8, 4), 0x12345678);
        equal("nonce security control", read(nonce + 12, 1), 5);
        resumeUntil(0x4dcd4);
        int authenticated = read(reg("sp") + 4, 4), bytes = read(reg("sp") + 8, 4);
        String actual = HexFormat.of().formatHex(cpu.readMemory(toAddr(authenticated), bytes));
        if (!actual.equals(headerHex)) throw new IllegalStateException("authenticated data: " + actual);
        int dataBlocks = level == 3 ? 1 : 0;
        aesBlocks(1 + dataBlocks);
        resumeUntil(0x4dd00);
        aesBlocks(1 + (bytes + 17) / 16 + dataBlocks);
        resumeUntil(RETURN);
        equal("Green Power verification result", reg("r0"), damagedTag ? 1 : 0);
        if (!damagedTag) equal("received payload", read(message, 3), 0x302021);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            ccmVector(0, 8, 4, "47d25cb0");
            ccmVector(15, 14, 4, "ee3252db9f6df8935bf57ba989c205e3b52f1e");
            ccmVector(16, 15, 4, "ee3252db9f6df8935bf57ba989c205ed2bae4819");
            ccmVector(17, 23, 4, "ee3252db9f6df8935bf57ba989c205ed2a09c2dd9a");
            ccmVector(35, 22, 8, "ee3252db9f6df8935bf57ba989c205ed2ad0580e26e885b535240cbd9ccf0313d6697e2091fae8cd9fa4b2");
            ccmVector(16, 14, 16, "ee3252db9f6df8935bf57ba989c205ed783dd1cd99fe2bb9f2385ca558d48f31");
            for (boolean damaged : new boolean[]{false, true}) {
                greenPowerVector(0, 2, "8c104433221178563412212030", "212030827a4051", damaged);
                greenPowerVector(0, 3, "8c184433221178563412", "f49ad58c2a03b5", damaged);
                greenPowerVector(2, 2, "8c120778563412212030", "21203003ff7a41", damaged);
                greenPowerVector(2, 3, "8c1a0778563412", "49a218e288afa8", damaged);
            }
            println("PASS factory CCM and Green Power vectors");
        } finally { cpu.dispose(); }
    }
}
