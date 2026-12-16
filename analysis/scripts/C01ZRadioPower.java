// Replay stock radio power selection and observe its peripheral register writes.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class C01ZRadioPower extends C01ZEndpointFixture {
    private static final int CONFIG = 0xfb000, MARKER = CONFIG + 0xc4, REG = 0x801225;
    private static final int SELECT = 0x23c2c, CHANNEL = 0x847e46;
    private static final int PRESET = 0xd3b5ec;
    private int configReads;

    @Override protected byte[] readFlash(int address, int size) {
        if (address != CONFIG) return super.readFlash(address, size);
        equal("radio record read size", size, 0x120);
        configReads++;
        return cpu.readMemory(toAddr(CONFIG), size);
    }

    private int erases, programs;
    private static final int REQUEST = BUFFER + 32, JSON = BUFFER + 96;
    private static final String POWER_LIST = "10,20,30,40,50,60,70,80,90,100,90,80,70,60,-10,30";

    @Override protected void eraseFlashSector(int address) {
        if (address != CONFIG) { super.eraseFlashSector(address); return; }
        byte[] sector = new byte[4096];
        Arrays.fill(sector, (byte)0xff);
        cpu.writeMemory(toAddr(address), sector);
        erases++;
    }

    @Override protected void programFlash(int address, byte[] bytes) {
        if (address != CONFIG) { super.programFlash(address, bytes); return; }
        equal("factory settings block length", bytes.length, 0x120);
        for (int i = 0; i < bytes.length; i++)
            write(address + i, 1, read(address + i, 1) & bytes[i]);
        programs++;
    }

    private void reply(int entry, String expected) throws Exception {
        callUntil(entry, 0x21040, REQUEST);
        equal("diagnostic response mode", reg("r0"), 1);
        equal("diagnostic response identifier", reg("r1"), 0x32);
        equal("diagnostic response length", reg("r3"), expected.length());
        String text = new String(cpu.readMemory(toAddr(reg("r2")), reg("r3")), StandardCharsets.US_ASCII);
        if (!text.equals(expected)) throw new IllegalStateException("unexpected radio information: " + text);
    }

    private void configureRadio(String json, boolean accepted) throws Exception {
        cpu.writeMemory(toAddr(JSON), (json + "\0").getBytes(StandardCharsets.US_ASCII));
        write(REQUEST, 2, 0x3201);
        write(REQUEST + 2, 2, json.length());
        write(REQUEST + 4, 4, JSON);
        int previous = programs;
        reply(0x21d44, accepted ? "{\"ret\":true}" : "{\"ret\":false}");
        equal("accepted configuration programmed once", programs - previous, accepted ? 1 : 0);
    }

    private String options(int mode, String list, int ble) {
        return "{\"country\":\"AM\",\"mode_type\":" + mode + ",\"zg_ch\":\"" + list + "\",\"ble_ch\":" + ble + "}";
    }

    private void readBackRadio(int mode, String list, int ble) throws Exception {
        String escaped = options(mode, list, ble).replace("\"", "\\\"");
        reply(0x21a0c, "{\"ret\":true,\"info\":\"" + escaped + "\"}");
    }

    private void diagnosticFields() throws Exception {
        String sample = options(2, "10,20", 7);
        cpu.writeMemory(toAddr(JSON), (sample + "\0").getBytes(StandardCharsets.US_ASCII));
        int parser = BUFFER + 320, tokens = BUFFER + 352, key = BUFFER + 608;
        call(0x285ac, parser);
        equal("initial parser position", read(parser, 4), 0);
        equal("initial token count", read(parser + 4, 4), 0);
        equal("no open enclosing token", read(parser + 8, 4), -1);
        equal("object with four key and value pairs", call(0x28224, parser, JSON, sample.length(), tokens, 16), 9);
        equal("object token", read(tokens, 1), 1);
        equal("keys in object", read(tokens + 12, 4), 4);
        cpu.writeMemory(toAddr(key), new byte[]{'m','o','d','e','_','t','y','p','e',0});
        int value = call(0x2166c, JSON, key, tokens, 16);
        equal("located number token", value, tokens + 4 * 16);
        equal("number token type", read(value, 1), 4);
        equal("decimal field accepted", call(0x21c68, JSON, value, key + 32), 0);
        equal("parsed mode", read(key + 32, 4), 2);
        cpu.writeMemory(toAddr(key), new byte[]{'c','o','u','n','t','r','y',0});
        equal("bounded country string", call(0x216fc, JSON, key, key + 32, 3), 0);
        equal("country including terminator", read(key + 32, 3), 0x4d41);
        for (int bool = 0; bool <= 1; bool++) {
            String input = "{\"enabled\":" + (bool == 0 ? "false" : "true") + "}";
            cpu.writeMemory(toAddr(JSON), (input + "\0").getBytes(StandardCharsets.US_ASCII));
            cpu.writeMemory(toAddr(key), new byte[]{'e','n','a','b','l','e','d',0});
            equal("accepted boolean", call(0x21cbc, JSON, key, key + 32), 0);
            equal("boolean value", read(key + 32, 4), bool);
        }
    }

    private void restartWithRadioRecord() throws Exception {
        byte[] persisted = cpu.readMemory(toAddr(CONFIG), 0x120);
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        cpu.writeMemory(toAddr(CONFIG), persisted);
        startup("c", 0);
        write(REQUEST, 2, 0x3201);
        readBackRadio(2, POWER_LIST, 0);
        for (int channel : new int[]{15, 20}) {
            write(CHANNEL, 1, channel);
            write(REG, 3, PRESET);
            call(SELECT, 1);
            if (channel == 15) expectCode(31);
            else equal("channel 20 retains its previous code", read(REG, 3), PRESET);
        }
    }

    private void persistedDiagnosticSettings() throws Exception {
        byte[] empty = new byte[0x120];
        Arrays.fill(empty, (byte)0xff);
        cpu.writeMemory(toAddr(CONFIG), empty);
        write(CONFIG + 4, 4, 0x12345678); // Unrelated synthetic data in the same block.
        write(REQUEST, 2, 0x3201);
        reply(0x21a0c, "{\"ret\":false}");
        configureRadio(options(2, POWER_LIST, 0), true);
        equal("first update needs no erase", erases, 0);
        equal("radio marker", read(MARKER, 4), 0xaaaaaaaa);
        equal("Zigbee list mode", read(MARKER + 20, 4), 2);
        readBackRadio(2, POWER_LIST, 0);
        write(CHANNEL, 1, 15);
        write(REG, 3, PRESET);
        call(SELECT, 1);
        expectCode(31);
        restartWithRadioRecord();
        configureRadio(options(4, POWER_LIST, 9), true);
        readBackRadio(4, POWER_LIST, 9);
        equal("overwriting existing record erases once", erases, 1);
        configureRadio(options(1, "", 7), true);
        readBackRadio(1, "1", 7);
        configureRadio(options(1, "", 0), false);
        configureRadio(options(2, "", 7), false);
        configureRadio(options(4, POWER_LIST, 0), false);
        configureRadio(options(4, "", 7), false);
        configureRadio(options(3, POWER_LIST, 7), false);
        readBackRadio(1, "1", 7);
        equal("unrelated settings preserved", read(CONFIG + 4, 4), 0x12345678);
    }

    private void requestBody(String json) {
        cpu.writeMemory(toAddr(JSON), (json + "\0").getBytes(StandardCharsets.US_ASCII));
        write(REQUEST, 2, 0x3201);
        write(REQUEST + 2, 2, json.length());
        write(REQUEST + 4, 4, JSON);
    }

    private void expectText(int address, String expected) {
        byte[] bytes = cpu.readMemory(toAddr(address), expected.length() + 1);
        if (!Arrays.equals(bytes, (expected + "\0").getBytes(StandardCharsets.US_ASCII)))
            throw new IllegalStateException("text differs at " + Integer.toHexString(address));
    }

    private void productConfiguration() throws Exception {
        int device = BUFFER + 512, prefix = device + 96, output = BUFFER + 320;
        write(0x847fbc, 4, device);
        cpu.writeMemory(toAddr(prefix), new byte[]{'L','A','M','P','_',0});
        for (boolean prefixed : new boolean[]{false, true}) {
            String pid = prefixed ? "desk0002" : "desk0001";
            String manufacturer = prefixed ? "LAMP_" + pid : pid;
            write(device + 8, 4, prefixed ? prefix : 0);
            requestBody(prefixed ? "{\"pid\":\"desk0002\"}" : "{\"PID\":\"desk0001\"}");
            int previous = programs;
            reply(0x21864, "{\"ret\":true}");
            equal("PID saved once", programs, previous + 1);
            expectText(CONFIG, pid);
            equal("read Basic Manufacturer Name", call(0x20828, 1, 0, 4, output, 33), 0);
            equal("manufacturer length", read(output, 1), manufacturer.length());
            for (int i = 0; i < manufacturer.length(); i++)
                equal("manufacturer byte", read(output + 1 + i, 1), manufacturer.charAt(i));
            equal("read back PID", call(0x20ea8, output), pid.length());
            expectText(output, pid);
        }
        // The callback table used by the diagnostic parser also installs a GPIO test.
        requestBody("{\"G\":[\"1,2\"]}");
        int gpioHandler = read(0x592a0, 4) & ~1;
        equal("diagnostic GPIO handler", gpioHandler, 0x21f00);
        callUntil(gpioHandler, 0x21010, REQUEST);
        resumeUntil(reg("lr") & ~1);
        equal("GPIO test entry gate permits processing", reg("r0"), 0);
        resumeUntil(0x2cfa8);
        equal("GPIO handler began matching command", reg("r0"), JSON);
        equal("GPIO key length", reg("r2"), 6);

        // Only the matching product is selected for the production radio test.
        int options = read(0x22d84, 4), active = read(0x22d90, 4);
        write(active, 1, 0);
        write(0x84547f, 1, 1); // Snapshot of an active observer before the request.
        for (String pid : new String[]{"desk9999", "desk0002"}) {
            requestBody("{\"pid\":\"" + pid + "\",\"mode\":1,\"ch\":20,\"mac\":\"0123456789ABCDEF\"}");
            call(0x22cb4, REQUEST);
            boolean match = pid.equals("desk0002");
            equal("product match enables diagnostic state", read(active, 1), match ? 1 : 0);
            equal("matching configuration disables the current observer", read(0x84547f, 1), match ? 0 : 1);
        }
        equal("requested test mode", read(options, 1), 1);
        equal("requested test channel", read(options + 1, 1), 20);
        for (int i = 0; i < 8; i++) equal("test peer address byte", read(options + 11 + i, 1), 0x01 + i * 0x22);
    }

    private void reloadProductRecord() throws Exception {
        byte[] saved = cpu.readMemory(toAddr(CONFIG), 0x120);
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        nv.clear(); // Exercise the startup path with no previously saved Basic name.
        cpu.writeMemory(toAddr(CONFIG), saved);
        startup("c", 0);
        call(0x250bc);
        int output = BUFFER + 320;
        write(output, 1, 0);
        equal("empty manufacturer at registration", call(0x20804, 1, 0, 4, output, 0x42), 0);
        callUntil(0x251ec, 0x251fa);
        cpu.writeRegister("pc", 0x25214); // Resume the identity portion after endpoint registration.
        resumeUntil(0x21b90);
        resumeUntil(RETURN);
        equal("fresh endpoint can read restored name", call(0x20828, 1, 0, 4, output, 33), 0);
        String expected = "_TZ3210_desk0002";
        equal("rebuilt manufacturer length", read(output, 1), expected.length());
        for (int i = 0; i < expected.length(); i++)
            equal("rebuilt manufacturer byte", read(output + 1 + i, 1), expected.charAt(i));
    }

    private void diagnosticResult() throws Exception {
        int flags = read(0x21edc, 4) + 8, state = read(0x21ee0, 4);
        int slot = 23, timer = 0x845250 + 8 * slot;
        for (int result : new int[]{0, 1, 2}) {
            call(0x20acc, slot);
            nv.remove(0xb01);
            write(flags, 1, 0x20);
            write(state + 4, 1, 3);
            requestBody("{\"result\":" + result + "}");
            reply(0x21e80, "{\"ret\":true}");
            resumeUntil(0x21e7c);
            equal("post-result hook value", read(reg("r0"), 4), result);
            equal("return-only post-result hook", read(0x21e7c, 2), 0x0770);
            if (result != 0) {
                resumeUntil(0x20be8);
                equal("result timer slot", reg("r0"), slot);
                equal("result reboot delay in ms", reg("r1"), 1000);
                equal("result reboot callback", reg("r2"), 0x21009);
            }
            resumeUntil(RETURN);
            equal("timer armed for nonzero result", read(0x845104 + slot, 1), result == 0 ? 0 : 1);
            if (result != 0) equal("installed reboot callback", read(timer, 4), 0x21009);
            equal("factory flags", read(flags, 1), result == 1 ? 0x28 : 0x20);
            equal("factory state byte", read(state + 4, 1), result == 1 ? 0 : 3);
            byte[] record = nv.get(0xb01);
            if (result == 1) {
                if (record == null) throw new IllegalStateException("missing persisted options");
                equal("saved result flags", record[8] & 255, 0x28);
            } else if (record != null) throw new IllegalStateException("unexpected saved options");
        }
    }

    private void diagnosticAddressString() throws Exception {
        int device = BUFFER + 512, dest = read(0x2867c, 4), size = read(0x28688, 4);
        write(0x847fbc, 4, device);
        for (int i = 0; i < 8; i++) write(0x847e0c + i, 1, 0xa1 + i);
        write(size, 1, 0);
        write(device + 0x15, 1, 0);
        call(0x2861c);
        equal("disabled address formatting", read(size, 1), 0);
        write(device + 0x15, 1, 1);
        call(0x2861c);
        String expected = "a8a7a6a5a4a3a2a1tuya_zigbee";
        expectText(dest, expected);
        equal("formatted address string length", read(size, 1), expected.length());
    }

    private void expectCode(int code) {
        int value = (PRESET & ~0x1f8040) | ((code & 0x80) >> 1)
                   | ((code & 0x3f) << 15);
        equal("radio registers including preserved bits", read(REG, 3), value);
    }

    private void sweepPowerTable() throws Exception {
        int[] levels = {29, 25, 22, 18, 17, 15, 13, 11, 7, 4, 0};
        for (int value = -20; value <= 120; value++) {
            int band = Math.max(0, Math.min(10, value / 10));
            equal("power request " + value, call(0x23bf4, value), levels[band]);
        }
        for (int index = 0; index <= 255; index++) {
            write(REG, 3, PRESET);
            int expected = index < 60 ? read(0x5a200 + index, 1) : 0;
            call(0x321f8, index);
            expectCode(expected);
        }
    }

    private void radioBuffers() throws Exception {
        for (int alternate = 0; alternate <= 1; alternate++) {
            call(0x32214, 0x90, alternate);
            equal("RF receive buffer size in 16-byte units", read(0x800c0a, 1), 9);
            equal("RF receive buffer mode", read(0x800c0b, 1), alternate == 0 ? 1 : 3);
            equal("saved alternating-buffer flag", read(0x84d2dc, 1), alternate);
        }
        write(0x800c24, 1, 0x41);
        call(0x1318, 0x84abcd);
        equal("RF transmit DMA channel selection", read(0x800c43, 1), 4);
        equal("RF transmit DMA address", read(0x800c0c, 2), 0xabcd);
        equal("RF transmit trigger", read(0x800c24, 1), 0x49);
    }

    private void channelOverrides() throws Exception {
        cpu.writeMemory(toAddr(CONFIG), new byte[0x120]);
        write(CHANNEL, 1, 15);
        write(REG, 3, PRESET);
        call(SELECT, 1);
        equal("absent record retains radio settings", read(REG, 3), PRESET);
        write(MARKER, 4, 0xaaaaaaaa);
        write(MARKER + 20, 4, 1);
        byte[] text = POWER_LIST.getBytes(StandardCharsets.US_ASCII);
        cpu.writeMemory(toAddr(MARKER + 24), Arrays.copyOf(text, text.length + 1));
        call(SELECT, 1);
        equal("unrecognized record type retains settings", read(REG, 3), PRESET);
        for (int type : new int[]{2, 4}) {
            write(MARKER + 20, 4, type);
            call(SELECT, 0);
            expectCode(172); // Minimum of all sixteen entries is -10, selecting index 29.
            int[] codes = {180, 187, 25, 27, 31, 35};
            for (int channel = 11; channel <= 26; channel++) {
                write(REG, 3, PRESET);
                write(CHANNEL, 1, channel);
                int before = configReads;
                call(SELECT, 1);
                equal("per-channel record access", configReads - before, channel <= 16 ? 1 : 0);
                if (channel <= 16) expectCode(codes[channel - 11]);
                else equal("channel outside override range", read(REG, 3), PRESET);
            }
        }
        for (int index : new int[]{0, 10, 11, 12, 59}) {
            write(BUFFER, 1, index);
            write(REG, 3, PRESET);
            equal("MAC attribute response", call(0x44f0c, 0x5f, BUFFER, 1), 0);
            equal("MAC attribute index ceiling", read(BUFFER, 1), Math.min(11, index));
            expectCode(read(0x5a200 + Math.min(11, index), 1));
        }
        write(0x848d0e, 1, 1);
        write(CHANNEL, 1, 15);
        write(REG, 3, PRESET);
        call(SELECT, 1);
        expectCode(169); // Forced index 30 in the final wrapper.
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            radioBuffers();
            sweepPowerTable();
            diagnosticFields();
            persistedDiagnosticSettings();
            channelOverrides();
            productConfiguration();
            diagnosticResult();
            diagnosticAddressString();
            reloadProductRecord();
        } finally { cpu.dispose(); }
        println("PASS factory radio power selection");
    }
}
