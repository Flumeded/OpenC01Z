// Replay the stock 20 ms input scanner with the recovered profile and a virtual button.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class C01ZPanelInputs extends C01ZZclFixture {
    protected int cluster;
    @Override protected int clusterId() { return cluster; }
    @Override protected boolean useFactoryNvDriver() { return true; }
    private static final int INPUTS = 0x845d80, IN_TABLE = 0x845d7c, IN_STATE = 0x845d84;
    private static final int OUTPUTS = 0x845d78, OUT_TABLE = 0x845ed4, OUT_STATE = 0x845d90;
    private static final int ACTIVE = 0x845104, RECORD = 0x845250;
    private static final int IN_PIN = 0x800580, OUT_LATCH = 0x80059b; // A2 and D3.
    private static final int INPUT_ROW = BUFFER + 0x100, INPUT_HISTORY = BUFFER + 0x120;
    private static final int OUTPUT_ROW = BUFFER + 0x140, OUTPUT_HISTORY = BUFFER + 0x160;
    private byte[] profile;

    @Override protected byte[] readFlash(int address, int size) {
        if (address == 0xfd000) {
            byte[] erased = new byte[size];
            Arrays.fill(erased, (byte)0xff);
            return erased;
        }
        if (address != 0xf8000) return super.readFlash(address, size);
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0xdeadbeef).putInt(0).putShort((short)profile.length).put(profile).array();
    }

    @Override protected void programFlash(int address, byte[] bytes) {
        if (address >= 0xfc000 && address < 0xfd000) {
            equal("single journal byte", bytes.length, 1);
            equal("erased journal byte", read(address, 1), 255);
            write(address, 1, bytes[0]);
            return;
        }
        super.programFlash(address, bytes);
    }

    protected byte[] initialJournal() {
        byte[] sector = new byte[4096];
        Arrays.fill(sector, (byte)0xff);
        return sector;
    }

    protected void startLightEngine() throws Exception {
        resumeUntil(0x1aee0);
    }

    protected byte[] boardProfile() throws Exception {
        StringBuilder fields = new StringBuilder("{");
        for (String line : Files.readAllLines(Path.of(getScriptArgs()[0]))) {
            String[] row = line.split("\t", -1);
            if (!row[0].equals("flash_descriptor") && !row[5].isEmpty())
                fields.append(row[1]).append(':').append(row[5]).append(',');
        }
        return fields.append('}').toString().getBytes(StandardCharsets.US_ASCII);
    }

    protected void initialize(boolean factoryNew) throws Exception {
        initialize(factoryNew, 500);
    }

    protected void initialize(boolean factoryNew, int pwmFrequency) throws Exception {
        profile = boardProfile();
        equal("factory board profile parsed", call(0x1dc9c), 0);
        equal("saved single-white profile", call(0x1dc58), 0);
        callUntil(0xd6d2, 0xd6ee, 0); // Copy the parsed module name and select its pin map.
        equal("saved ZT3L map", read(0x842774, 1), 0x15);
        startup("c", 0);
        call(0x265a8);
        call(0x269e4);
        initializeErasedNetworkFlash();
        cpu.writeMemory(toAddr(0xfc000), initialJournal());
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x361dc, factoryNew ? 1 : 0);
        equal("startup pending", read(0x843370, 1), 1);
        callUntil(0x251b0, 0x10a20);
        startLightEngine();
        equal("startup network classification", read(0x8437a4, 1), factoryNew ? 0 : 1);
        resumeUntil(0x1af42); // Saved dmod=0 selects the PWM driver descriptor.
        resumeUntil(0x25188);
        resumeUntil(RETURN);
        equal("startup flag consumed", read(0x843370, 1), 0);
        equal("PWM descriptor installed", read(0x843da9, 1), 1);
        equal("installed PWM frequency", read(0x843d4c + 16, 2), pwmFrequency);
        equal("installed white pin", read(0x843d4c + 23, 1), 4);
        equal("no scanned inputs after profile and GPIO setup", read(INPUTS, 1), 0);
        equal("no scanner receiver installed", read(0x845d74, 4), 0);
        equal("initialized threshold", read(0x843374, 4), 50);
        equal("input and output timer dispatcher", read(RECORD, 4), 0x260bd);
        equal("output dispatcher", read(RECORD + 8, 4), 0x260bd);
        equal("scanner wake timer ID", read(0x843378, 1), 0);
        equal("second GPIO setup argument", read(0x843373, 1), 1);
        equal("idle polling policy", call(0x26964), 0);
        equal("saved idle polling policy", read(0x845d81, 1), 0);
        equal("factory-new listener state at startup", read(0x845f18, 1), factoryNew ? 1 : 0);
    }

    private void pump(int ms) throws Exception {
        write(0x800740, 4, ms * 16000);
        call(0x2b53c);
    }

    private void button(int activeLevel, int start) throws Exception {
        write(INPUTS, 1, 1);
        write(IN_TABLE, 4, INPUT_ROW);
        write(IN_STATE, 4, INPUT_HISTORY);
        write(INPUT_ROW, 4, 0x0200); // Port A, bit 2.
        write(INPUT_ROW + 4, 1, activeLevel);
        write(OUTPUTS, 1, 1);
        write(OUT_TABLE, 4, OUTPUT_ROW);
        write(OUTPUT_ROW, 4, 0x020303); // Port D, bit 3, output initially low.
        write(OUTPUT_ROW + 4, 1, 1);
        write(OUT_STATE, 4, OUTPUT_HISTORY);
        write(0x845d74, 4, 0x26b15); // Fixture observer uses the stock logical-output setter.
        // Connect the stock wake callback to the virtual input via a registered IRQ slot.
        int slot = 0x845d94;
        write(slot, 4, 0x26579);
        write(slot + 8, 4, 0x0200);
        write(slot + 12, 1, 2);
        write(slot + 17, 1, 0);
        write(slot + 18, 1, 1);
        write(IN_PIN, 1, (1 - activeLevel) << 2);
        write(0x80059a, 1, 0xff);
        callUntil(0x269e4, 0x26988);
        resumeUntil(0x2679c);
        resumeUntil(0x26764);
        resumeUntil(RETURN);
        equal("restored D3 output enable", read(0x80059a, 1) & 8, 0);
        write(IN_PIN, 1, activeLevel << 2);
        callUntil(0x2be98, 0x26578, 1);
        resumeUntil(RETURN);
        equal("wake from idle", read(ACTIVE, 1), 1);
        equal("initial scan delay", read(RECORD + 4, 4) - read(0x845144, 4), 10);
        int first = -1;
        for (int ms = start; ms <= start + 200; ms++) {
            pump(ms);
            if (read(INPUT_HISTORY, 1) == 1 && first < 0) first = ms;
            if (first < 0) continue;
            int elapsed = ms - first;
            if (elapsed % 20 != 0) continue;
            equal("accumulated held time", read(INPUT_HISTORY + 8, 4), elapsed);
            equal("held callback after threshold", read(OUT_LATCH, 1) & 8, elapsed > 50 ? 8 : 0);
            if (elapsed == 60) write(OUT_LATCH, 1, 0); // The next held sample should notify again.
            if (elapsed == 80) break;
        }
        if (first < 0 || read(INPUT_HISTORY + 8, 4) != 80)
            throw new IllegalStateException("missing five scheduled samples");
        write(IN_PIN, 1, (1 - activeLevel) << 2);
        for (int ms = first + 81; ms <= first + 110; ms++) pump(ms);
        equal("release notification", read(OUT_LATCH, 1) & 8, 0);
        equal("release clears history", read(INPUT_HISTORY + 8, 4), 0);
        equal("idle scanner disarmed", read(ACTIVE, 1), 0);
        shortTap(first + 111, activeLevel);
    }

    private void indicator(boolean inverted) throws Exception {
        int ticks = read(0x800740, 4), now = call(0x20bd8);
        write(OUTPUT_ROW + 4, 1, inverted ? 0 : 1);
        write(OUTPUT_HISTORY, 4, now + 40);
        write(OUTPUT_HISTORY + 4, 2, 40);
        write(OUTPUT_HISTORY + 6, 2, 60);
        write(OUTPUT_HISTORY + 8, 2, 3); // Three transitions, then restore the final level.
        write(OUTPUT_HISTORY + 10, 1, 0);
        write(OUTPUT_HISTORY + 11, 1, 0);
        for (int[] test : new int[][]{{0,0,3}, {39,0,3}, {40,1,2}, {79,1,2},
                                      {80,0,1}, {139,0,1}, {140,0,0}, {200,0,0}}) {
            write(0x800740, 4, ticks + test[0] * 16000);
            call(0x26c84);
            int high = inverted ? 1 - test[1] : test[1];
            equal("indicator polarity at " + test[0], read(OUT_LATCH, 1) & 8, high << 3);
            equal("remaining transitions", read(OUTPUT_HISTORY + 8, 2), test[2]);
        }
        write(OUTPUT_HISTORY, 4, now + 220);
        write(OUTPUT_HISTORY + 8, 2, 0xffff);
        write(OUTPUT_HISTORY + 10, 1, 0);
        for (int[] test : new int[][]{{220,1}, {260,0}, {320,1}}) {
            write(0x800740, 4, ticks + test[0] * 16000);
            call(0x26c84);
            int high = inverted ? 1 - test[1] : test[1];
            equal("repeating indicator", read(OUT_LATCH, 1) & 8, high << 3);
            equal("continuous transition count", read(OUTPUT_HISTORY + 8, 2), 0xffff);
        }
    }

    private void shortTap(int start, int activeLevel) throws Exception {
        write(IN_PIN, 1, activeLevel << 2);
        call(0x26578);
        int first = -1;
        for (int ms = start; ms < start + 100; ms++) {
            pump(ms);
            if (read(INPUT_HISTORY, 1) == 1 && first < 0) first = ms;
            if (first < 0 || ms - first < 40) continue;
            equal("short press accumulated time", read(INPUT_HISTORY + 8, 4), 40);
            equal("no active notification for a tap", read(OUT_LATCH, 1) & 8, 0);
            write(OUT_LATCH, 1, 8); // A release notification would clear this marker.
            write(IN_PIN, 1, (1 - activeLevel) << 2);
            for (int end = ms + 1; end <= ms + 25; end++) pump(end);
            equal("tap released", read(INPUT_HISTORY, 1), 0);
            equal("no release notification for a tap", read(OUT_LATCH, 1) & 8, 8);
            equal("tap leaves scanner idle", read(ACTIVE, 1), 0);
            return;
        }
        throw new IllegalStateException("short press was never sampled");
    }

    @Override public void run() throws Exception {
        for (int polarity : new int[]{0, 1}) {
            cpu = new EmulatorHelper(currentProgram);
            try {
                initialize(polarity == 1);
                for (int ms = 1; ms <= 350; ms++) pump(ms);
                equal("empty scanner goes idle", read(ACTIVE, 1), 0);
                equal("settled scanner input count", read(INPUTS, 1), 0);
                equal("settled scanner callback", read(0x845d74, 4), 0);
                equal("serial window closed", read(0x845f18, 1), 0);
                button(polarity, 351);
                indicator(polarity == 0);
            } finally { cpu.dispose(); }
        }
        println("PASS factory panel input scanner");
    }
}
