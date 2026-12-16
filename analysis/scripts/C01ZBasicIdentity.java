// Trace factory 101 Basic cluster identity setup through the endpoint read path.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class C01ZBasicIdentity extends C01ZZclFixture {
    private String suffix;
    private int suffixReads;
    private byte[] syntheticRecord;
    @Override protected int clusterId() { return 0; }
    @Override protected byte[] readFlash(int address, int length) {
        if (address != 0xfb000) return super.readFlash(address, length);
        suffixReads++;
        if (syntheticRecord != null) return Arrays.copyOf(syntheticRecord, length);
        byte[] record = new byte[length];
        Arrays.fill(record, (byte)0xff);
        if (suffix != null) {
            byte[] bytes = (suffix + "\0").getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(bytes, 0, record, 0, bytes.length);
        }
        return record;
    }

    private void readName(int attribute, String expected) throws Exception {
        indicate(0x10, 0, attribute, 0);
        byte[] text = expected.getBytes(StandardCharsets.US_ASCII);
        int[] value = new int[5 + text.length];
        value[0] = attribute;
        value[3] = 0x42;
        value[4] = text.length;
        for (int i = 0; i < text.length; i++) value[i + 5] = text[i];
        if (outboundFrame == null) throw new IllegalStateException("missing Basic response");
        response(1, value);
    }

    private void setName(int attribute, String name) throws Exception {
        byte[] text = name.getBytes(StandardCharsets.US_ASCII);
        write(BUFFER, 1, text.length);
        cpu.writeMemory(toAddr(BUFFER + 1), text);
        equal("initialize Basic name", call(0x20804, 1, 0, attribute, BUFFER, 0x42), 0);
    }

    private void trial(String mode, int selector, String storedName, String boardSuffix, String expectedName, int expectedReads) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        suffix = boardSuffix;
        suffixReads = 0;
        try {
            startup(mode, selector);
            call(0x250bc);
            if (storedName != null) setName(4, storedName);
            setName(5, "OLD");
            // The endpoint is already installed. Re-enter the identity part of its startup routine.
            callUntil(0x251ec, 0x251fa);
            cpu.writeRegister("pc", 0x25214);
            resumeUntil(0xd684);
            resumeUntil(0x25a64);
            resumeUntil(RETURN);
            equal("product record reads", suffixReads, expectedReads);
            callUntil(0x253f6, 0x25400);
            readName(4, expectedName);
            readName(5, "TS0505B");
            callUntil(0x10a54, 0x10ab2); // Just after the profile-specific Basic Model ID write.
            equal("profile model write status", reg("r0"), 0);
            readName(5, "TS050" + (selector + 1) + "B");
            readName(4, expectedName);
        } finally { cpu.dispose(); }
    }

    private void boardTextFields() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            syntheticRecord = new byte[0x120];
            byte[] first = "example".getBytes(StandardCharsets.US_ASCII);
            byte[] second = "test".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(first, 0, syntheticRecord, 0x14, first.length);
            System.arraycopy(second, 0, syntheticRecord, 0x68, second.length);
            for (int field = 0; field < 2; field++) {
                int reader = field == 0 ? 0x21c00 : 0x2195c;
                byte[] expected = field == 0 ? first : second;
                for (int limit : new int[]{0, 2, expected.length, 16}) {
                    byte[] fill = new byte[17];
                    Arrays.fill(fill, (byte)0xa5);
                    cpu.writeMemory(toAddr(BUFFER), fill);
                    int count = Math.min(expected.length, limit);
                    equal("field byte count", call(reader, BUFFER, limit), count);
                    for (int i = 0; i < count; i++)
                        equal("field text", read(BUFFER + i, 1), expected[i]);
                    equal("byte after copied field", read(BUFFER + count, 1), 0xa5);
                }
            }
        } finally {
            syntheticRecord = null;
            cpu.dispose();
        }
    }

    @Override public void run() throws Exception {
        trial("c", 0, "", null, "_TZ3210_4diksdlb", 1);
        String[] modes = {"c", "cw", "rgb", "rgbc", "rgbcw"};
        for (int i = 0; i < modes.length; i++)
            trial(modes[i], i, "", "demo1234", "_TZ3210_demo1234", 1);
        trial("c", 0, "SavedMaker", "demo1234", "SavedMaker", 0);
        nv.clear();
        trial("c", 0, null, "agjx0pxt", "_TZ3210_agjx0pxt", 1);
        // Rebuild the endpoint with fresh RAM and the manufacturer record saved by the prior boot.
        trial("c", 0, null, "demo1234", "_TZ3210_agjx0pxt", 0);
        boardTextFields();
        println("PASS factory Basic identity selection");
    }
}
