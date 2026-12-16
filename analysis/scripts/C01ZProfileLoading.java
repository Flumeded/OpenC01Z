// Compare the saved factory board settings, absent provisioning, and the application's template.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

public class C01ZProfileLoading extends C01ZPanelInputs {
    private static final int TEMPLATE = 0x5a898, TEXT = 0x842830, READY = 0x843fdd;
    private int reads;
    private static final int PROFILE_SECTOR = 0xf8000;
    private byte[] profileSector = new byte[4096];

    private void supplyProfile(byte[] payload) {
        Arrays.fill(profileSector, (byte)0xff);
        if (payload != null) {
            CRC32 crc = new CRC32();
            crc.update(payload);
            ByteBuffer.wrap(profileSector).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0xdeadbeef).putInt((int)crc.getValue()).putShort((short)payload.length).put(payload);
        }
    }

    @Override protected byte[] readFlash(int address, int size) {
        if (address != PROFILE_SECTOR) return super.readFlash(address, size);
        reads++;
        return Arrays.copyOf(profileSector, size);
    }

    @Override protected void eraseFlashSector(int address) {
        if (address == PROFILE_SECTOR) Arrays.fill(profileSector, (byte)0xff);
        else super.eraseFlashSector(address);
    }

    @Override protected void programFlash(int address, byte[] bytes) {
        if (address < PROFILE_SECTOR || address >= PROFILE_SECTOR + profileSector.length) {
            super.programFlash(address, bytes);
            return;
        }
        for (int i = 0; i < bytes.length; i++) profileSector[address - PROFILE_SECTOR + i] &= bytes[i];
    }

    private void coldBoot() {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        reads = 0;
        equal("initialized RAM starts with template", read(TEXT, 4), read(TEMPLATE, 4));
        equal("factory template begins with opening brace", read(TEXT, 1), '{');
    }

    private void profileFieldSearch() throws Exception {
        int needle = BUFFER + 64;
        for (String text : new String[]{"", "ababa", "aaaaab", "Power", "single"}) {
            cpu.writeMemory(toAddr(BUFFER), (text + "\0").getBytes(StandardCharsets.US_ASCII));
            for (String field : new String[]{"", "aba", "aab", "b", "power", "single", "longer string"}) {
                cpu.writeMemory(toAddr(needle), (field + "\0").getBytes(StandardCharsets.US_ASCII));
                int offset = field.isEmpty() ? -1 : text.indexOf(field);
                equal("field match in " + text + " for " + field, call(0x2d130, BUFFER, needle),
                    offset < 0 ? 0 : BUFFER + offset);
            }
        }
        callUntil(0x1da60, 0x2d130, BUFFER);
        equal("parser searches active profile text", reg("r0"), TEXT);
        int key = reg("r1");
        resumeUntil(0x1da9e);
        int found = reg("r0");
        if (found < TEXT || found >= TEXT + 1024) throw new IllegalStateException("first template field missing");
        for (int i = 0; read(key + i, 1) != 0; i++) {
            equal("first descriptor matched profile", read(found + i, 1), read(key + i, 1));
        }
    }

    private void unavailable() throws Exception {
        int before = reads;
        equal("loader reports missing profile", call(0x1dc9c), 2);
        equal("one flash read", reads, before + 1);
        equal("profile remains uninitialized", read(READY, 1), 0);
        equal("RAM template text was cleared", read(TEXT, 4), 0);
        equal("channel mode unavailable", call(0x1dc58), 255);
        equal("PWM frequency unavailable", call(0x1e2b4), -1);
        equal("output profile setup fails", call(0x1aee0), 1);
        equal("uninitialized loader retries", reads, before + 2);
        equal("output descriptor remains uninstalled", read(0x843da9, 1), 0);
    }

    private void settings(int mode, int threshold, int frequency, int pin, int fade) throws Exception {
        equal("loader success", call(0x1dc9c), 0);
        equal("profile ready", read(READY, 1), 1);
        equal("channel mode", call(0x1dc58), mode);
        equal("counted starts", call(0x1df54), threshold);
        equal("PWM frequency", call(0x1e2b4), frequency);
        equal("logical white pin", call(0x1e340), pin);
        equal("configured on/off time", call(0x1e73c), fade);
    }

    @Override protected void startLightEngine() throws Exception {
        resumeUntil(0x16a54);
        boolean white = read(0x843f82, 1) == 'c';
        equal("single-white channel mode at validation", reg("r0"), 0);
        equal("commissioning color presented to validator", reg("r1"), white ? 0 : 255);
        resumeUntil(0x16a58);
        equal("validator status", reg("r0"), white ? 0 : 1);
        resumeUntil(0xd806);
        equal("profile installation status", reg("r0"), white ? 0 : 1);
        super.startLightEngine();
    }

    private void commissioningColor(boolean present) throws Exception {
        coldBoot();
        String board = new String(boardProfile(), StandardCharsets.US_ASCII);
        if (!board.contains(",rstcor:c,")) throw new IllegalStateException("missing control field");
        supplyProfile((present ? board : board.replace(",rstcor:c,", ",")).getBytes(StandardCharsets.US_ASCII));
        initialize(false);
        equal("profile parser returned ready", read(READY, 1), 1);
        equal("read commissioning color", call(0x1dff4), present ? 0 : 255);
        equal("output driver installed", read(0x843da9, 1), 1);
        equal("light engine ready", read(0x843bc8, 1), present ? 1 : 0);
        verifyWhiteOutput(present ? 30240 : 0);
    }

    private void verifyWhiteOutput(int expectedCompare) throws Exception {
        cluster = 8;
        indicate(0x01, 4, 160, 0, 0); // Move to Level with On/Off, requesting 160/254.
        response(0x0b, 4, 0);
        int clock = read(0x800740, 4);
        for (int ms = 5; ms <= 1600; ms += 5) {
            write(0x800740, 4, clock + ms * 16000);
            call(0x2b53c);
        }
        equal("resulting white PWM compare", read(0x8007a4, 2), expectedCompare);
    }

    private void saveThenBoot() throws Exception {
        coldBoot();
        byte[] original = boardProfile();
        supplyProfile(original);
        String text = new String(original, StandardCharsets.US_ASCII);
        if (!text.contains("pwmhz:500,")) throw new IllegalStateException("unexpected PWM frequency");
        byte[] updated = text.replace("pwmhz:500,", "pwmhz:400,").getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(updated);
        write(BUFFER, 2, 0x0700);
        write(BUFFER + 2, 2, updated.length);
        write(BUFFER + 4, 4, BUFFER + 0x100);
        cpu.writeMemory(toAddr(BUFFER + 0x100), updated);
        callUntil(0x22b4c, 0x22a24, BUFFER);
        byte[] beforeHeader = profileSector.clone();
        for (int i = 0; i < 10; i++) equal("header still erased", beforeHeader[i] & 255, 255);
        if (!Arrays.equals(updated, Arrays.copyOfRange(beforeHeader, 10, 10 + updated.length)))
            throw new IllegalStateException("profile text differs before header write");
        resumeUntil(0x21440);
        equal("verified CRC passed to reply", reg("r1"), (int)crc.getValue());
        equal("one sector read for verification", reads, 1);
        ByteBuffer header = ByteBuffer.wrap(profileSector).order(ByteOrder.LITTLE_ENDIAN);
        equal("record marker", header.getInt(), 0xdeadbeef);
        equal("stored CRC", header.getInt(), (int)crc.getValue());
        equal("stored length", header.getShort() & 0xffff, updated.length);
        resumeUntil(0x21040);
        String reply = new String(cpu.readMemory(toAddr(reg("r2")), reg("r3")), StandardCharsets.US_ASCII);
        String expected = String.format("{\"ret\":true,\"crc32\":\"%X\"}", crc.getValue());
        if (!reply.equals(expected)) throw new IllegalStateException("unexpected checksum reply: " + reply);
        coldBoot();
        initialize(false, 400);
        equal("saved PWM frequency after restart", call(0x1e2b4), 400);
        verifyWhiteOutput(37800);
        equal("updated PWM period", read(0x8007a6, 2), 60000);
        profileSector = beforeHeader;
        coldBoot();
        unavailable();
    }

    @Override public void run() throws Exception {
        try {
            coldBoot();
            profileFieldSearch();
            coldBoot();
            // Keep the ROM copy as an explicit positive control before the loader runs.
            byte[] template = getBytes(toAddr(TEMPLATE), 1024);
            int length = 0;
            while (length < template.length && template[length] != 0) length++;
            if (length == template.length) throw new IllegalStateException("template missing terminator");
            template = Arrays.copyOf(template, length);
            supplyProfile(null);
            unavailable();
            supplyProfile(new byte[0]);
            unavailable();

            supplyProfile(boardProfile());
            int previousReads = reads;
            settings(0, 4, 500, 4, 800);
            equal("successful retry reads the board record", reads, previousReads + 1);
            supplyProfile(template);
            settings(0, 4, 500, 4, 800);
            equal("successful initialization is cached", reads, previousReads + 1);

            coldBoot();
            settings(1, 3, 1000, 9, 1000);
            equal("one read after cold boot", reads, 1);
            commissioningColor(false);
            commissioningColor(true);
            saveThenBoot();
        } finally { if (cpu != null) cpu.dispose(); }
        println("PASS factory board profile selection and retry");
    }
}
