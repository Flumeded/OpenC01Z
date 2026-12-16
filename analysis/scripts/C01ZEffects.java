// Execute the factory effect codec, scene player and PWM backend on a single-white profile.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class C01ZEffects extends C01ZZclFixture {
    private static final int LIGHT = 0x847b28, EFFECT = LIGHT + 0x1c, DRIVER = 0x847c60;
    private static final int ACTIVE = 0x845104, RECORD = 0x845250, PWM = 0x8007a4;
    // Effect 7. First row jumps to full white, second jumps to zero.
    private static final int[] JUMPS = {7,0, 0xe4,90,0,12,0,0,232,0, 0xda,100,0,0,0,0,0,0};
    private static final String JUMP_TEXT = "07645a0100000000000003e800005a640100000000000000000000";
    @Override protected int clusterId() { return 0x300; }

    private String ascii(int at, int length) {
        return new String(cpu.readMemory(toAddr(at), length), StandardCharsets.US_ASCII);
    }
    private void put(int at, int[] data) {
        for (int i = 0; i < data.length; i++) write(at + i, 1, data[i]);
    }
    private int due(int slot) { return read(RECORD + 8 * slot + 4, 4); }
    private int ms;
    private void time(int end) throws Exception {
        while (ms < end) {
            write(0x800740, 4, ++ms * 16000);
            call(0x2b53c);
        }
    }
    private void awaitPwm(int value, int deadline) throws Exception {
        while (read(PWM, 2) != value && ms < deadline) time(ms + 1);
        equal("PWM compare by " + deadline, read(PWM, 2), value);
    }
    private void install() throws Exception {
        ms = 0;
        startup("c", 0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(LIGHT, 1, 1);
        write(0x843a1c, 1, 1);
        write(0x843a15, 1, 1);
        write(0x843a17, 1, 255);
        write(0x8439a0, 1, 1);
        write(0x84385c, 1, 1);
        write(0x843848, 1, 8);
        write(0x843860, 4, 48000);
        write(0x843890, 1, 1);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
    }
    private void codec(int[] payload, String expected) throws Exception {
        put(BUFFER, payload);
        equal("wire to text", call(0x1f538, BUFFER, payload.length, BUFFER+100), 0);
        String actual = ascii(BUFFER+100, expected.length());
        if (!actual.equals(expected)) throw new IllegalStateException("effect text " + actual);
        equal("text terminator", read(BUFFER+100+expected.length(), 1), 0);
        equal("text to wire", call(0x1f3c8, BUFFER+100, BUFFER+400, BUFFER+500), 0);
        equal("encoded length", read(BUFFER+500, 4), payload.length);
        equal("effect ID survives conversion", read(BUFFER+400, 1), payload[0]);
        // The factory scanner accepts %d but the effect formatter asks it to read %02x.
        // Check that this known scene fails to round-trip without assuming the output padding.
        boolean same = true;
        for (int i = 2; i < payload.length; i++) same &= read(BUFFER+400+i, 1) == payload[i];
        if (same) throw new IllegalStateException("unexpected exact effect round trip");
    }
    private boolean effectAttributeMatches() throws Exception {
        equal("read stored effect", call(0x20828, 1, 0x300, 0xf003, BUFFER+600, 67), 0);
        equal("attribute length", read(BUFFER+600, 1), JUMPS.length);
        for (int i=0; i<JUMPS.length; i++)
            if (read(BUFFER+601+i, 1) != JUMPS[i]) return false;
        return true;
    }

    private void reported(int attribute, int type, int... value) throws Exception {
        int queue = read(0x847fc0,4);
        int count = call(0x30ef0,queue);
        for (int i = 0; i < count; i++) {
            int slot = (read(queue+5,1) + i) % read(queue+4,1);
            int candidate = read(read(queue,4) + 4*slot,4);
            if (read(candidate+0x20,2) != attribute) continue;
            equal("encode effect report",call(0x25538,candidate),0);
            equal("effect report cluster",outboundCluster,0x300);
            equal("effect report command",outboundFrame[2]&255,10);
            equal("reported attribute low byte",outboundFrame[3]&255,attribute&255);
            equal("reported attribute high byte",outboundFrame[4]&255,attribute>>>8);
            equal("reported attribute type",outboundFrame[5]&255,type);
            equal("effect report frame length",outboundFrame.length,6+value.length);
            for (int j=0; j<value.length; j++) equal("reported value",outboundFrame[6+j]&255,value[j]);
            return;
        }
        throw new IllegalStateException("missing report " + attribute);
    }

    private void sync() throws Exception {
        int identity = BUFFER+600;
        call(0x239ec, identity);
        int own = read(identity+2, 2);
        indicate(0x11, 0xf3, own & 255, own >>> 8, 1);
        equal("own step ignored", read(PWM,2), 48000);
        int peer = own ^ 1;
        indicate(0x11, 0xf3, peer & 255, peer >>> 8, 1);
        equal("peer selected second step immediately", read(PWM,2), 0);
        equal("second step wraps", read(DRIVER+65,1), 0);
        indicate(0x11, 0xf3, peer & 255, peer >>> 8, 0);
        equal("peer selected first step", read(PWM,2), 48000);
        int delay = due(46) - read(0x845144, 4);
        if (delay < 120000 || delay >= 130000)
            throw new IllegalStateException("effect sync timer delay " + delay);
        equal("sync callback", read(RECORD+8*46,4), 0xdd85);
        call(0xdd84);
        equal("sync enabled", read(0x843772,1), 1);
        equal("sync pending", read(0x843773,1), 1);
        equal("sync interval", due(46) - read(0x845144,4), 30000);
        write(BUFFER,2,0x1234);
        equal("effect group", call(0x20804,1,0x300,0xf004,BUFFER,0x21),0);
        call(0xf924, 1);
        equal("sync opportunity consumed", read(0x843773,1),0);
        int message=0x8437ac;
        equal("sync destination",read(message+0x14,2),0x1234);
        equal("sync cluster",read(message+0x18,2),0x300);
        equal("sync command",read(message+5,1),0xf3);
        equal("sync sender",read(message+0x1d,2),own);
        equal("sync row",read(message+0x1f,1),1);
        call(0xddac,6,message);
        equal("successful local sync selects second row",read(PWM,2),0);
        call(0xddac,4,message);
        equal("no pending retry on status four",read(0x843773,1),0);
        call(0xddac,3,message);
        equal("pending retry on status three",read(0x843773,1),1);
    }

    private void jumps() throws Exception {
        indicate(0x11, 0xf1, JUMPS);
        int[] lengthAndData = new int[JUMPS.length+1];
        lengthAndData[0] = JUMPS.length;
        System.arraycopy(JUMPS,0,lengthAndData,1,JUMPS.length);
        reported(0xf003,0x48,lengthAndData);
        equal("selected effect mode", stackAttribute(0x300, 0xf000, 1), 2);
        if (!ascii(EFFECT,JUMP_TEXT.length()).equals(JUMP_TEXT)) throw new IllegalStateException("installed effect text");
        equal("delay before applying effect", due(45), 30);
        if (!effectAttributeMatches()) throw new IllegalStateException("uploaded attribute differs");
        equal("engine remains in white mode", read(LIGHT+1,1), 0);
        time(40);
        equal("upload alone did not start row timer", read(ACTIVE+38,1), 0);
        indicate(0x11, 0xf0, 2);
        reported(0xf000,0x20,2);
        equal("engine selected effect mode", read(LIGHT+1,1), 2);
        awaitPwm(48000, 80);
        equal("PB4 PWM period",read(PWM+2,2),48000);
        int initialSync = due(46) - read(0x845144,4);
        if (initialSync < 10000 || initialSync >= 60000)
            throw new IllegalStateException("effect sync start delay " + initialSync);
        equal("effect has two rows", read(DRIVER+0x40,1), 2);
        equal("next row index", read(DRIVER+0x41,1), 1);
        int firstDue = due(38);
        equal("first dwell", firstDue - read(0x845144,4), 500);
        time(firstDue-1);
        equal("first dwell still active", read(PWM,2), 48000);
        awaitPwm(0, firstDue+3);
        equal("wrap to first row", read(DRIVER+0x41,1), 0);
        int secondDue = due(38);
        equal("second dwell", secondDue - read(0x845144,4), 1500);
        awaitPwm(48000, secondDue+3);
        call(0x104ec);
        if (effectAttributeMatches()) throw new IllegalStateException("unexpected exact rebuilt attribute");
        if (!ascii(EFFECT,JUMP_TEXT.length()).equals(JUMP_TEXT)) throw new IllegalStateException("refresh changed effect");
        sync();
        // Apply a remembered white state immediately, through the same path used by restoration.
        equal("select white",call(0x16bc8,0),0);
        write(LIGHT+2,2,1000);
        equal("apply white directly",call(0x17dd0),0);
        equal("direct white compare",read(PWM,2),48000);
        equal("effect row timer cancelled",read(ACTIVE+38,1),0);
        equal("sync timer cancelled",read(ACTIVE+46,1),0);
        equal("saved applied white level",read(DRIVER+0x20,2),1000);
    }
    private void transitionRow() throws Exception {
        int[] payload = Arrays.copyOf(JUMPS, JUMPS.length);
        payload[1] = 1;     // Row zero: gradual. Row one: immediate.
        payload[2] = 100;
        indicate(0x11, 0xf1, payload);
        indicate(0x11, 0xf0, 2);
        time(45);
        equal("gradual row scheduled", read(ACTIVE + 38, 1), 1);
        int end = due(38);
        if (end < 1030 || end > 1035) throw new IllegalStateException("unexpected gradual deadline " + end);
        int previous = read(PWM, 2), max = previous, changes = 0, half = -1;
        for (int t = ms + 1; t < end; t++) {
            time(t);
            int output = read(PWM, 2);
            if (output < previous) throw new IllegalStateException("falling PWM during rise at " + t);
            if (t == end - 500) half = output;
            if (output != previous) changes++;
            previous = output;
            max = Math.max(max, output);
        }
        if (half < 22000 || half > 25500 || changes < 90 || max < 47000 || max > 48000)
            throw new IllegalStateException("rise steps=" + changes + " half=" + half + " max=" + max);
        awaitPwm(0, end+5);
        // Exit the running effect so the static-row test starts without a pending row timer.
        indicate(0x11, 0xf0, 0);
        time(ms + 45);
        // A static row uses the fade machinery for its output but does not schedule a following row.
        payload[1] = 0;
        indicate(0x11, 0xf1, payload);
        indicate(0x11, 0xf0, 2);
        time(ms + 45);
        equal("static row reached", read(DRIVER+65,1), 1);
        equal("no automatic next static row", read(ACTIVE + 38,1), 0);
    }

    private void peerCommandGates() throws Exception {
        int[] commands = {0xe0, 0xe1, 0xf0, 0xf1, 0xf2, 0xf3};
        int[] gates = {0x119b6, 0x119e0, 0x11a9e, 0x119d2, 0x11a90, 0x119c4};
        int[] admitted = {0x113e2, 0x113a2, 0x11372, 0x1134c, 0x112f8, 0x1127e};
        int[][] payloads = {{44, 1}, {120, 0, 232, 3, 244, 1}, {0}, JUMPS,
                            "000000000000003e80000".chars().toArray(), {0x67, 0x45, 0}};
        for (boolean group : new boolean[]{false, true}) {
            for (int i = 0; i < commands.length; i++) {
                for (int on : new int[]{0, 1}) {
                    write(LIGHT, 1, on);
                    int msg = prepareIndication(group ? 1 : 2, group ? 0x1234 : 0xfffd,
                                                0x11, commands[i], payloads[i]);
                    write(msg + 0x14, 2, 0x2345);
                    callUntil(0x3f754, 0x10e28, msg);
                    equal("peer delivery class", read(reg("r0"), 1), group ? 5 : 4);
                    resumeUntil(gates[i]);
                    resumeUntil(on == 0 ? 0x10ea0 : admitted[i]);
                    resumeUntil(RETURN);
                    if (on == 0) equal("ignored vendor command leaves lamp off", read(LIGHT, 1), 0);
                }
            }
        }
    }

    private void sequencedFrame(int source, int sequence, String frame, int gate,
                                String expected, int marker) throws Exception {
        int msg = prepareIndication(2, 0x1234, 1, 0xf2, frame.chars().toArray());
        write(msg + 0x14, 2, source);
        write(msg + 0x26, 1, sequence);
        callUntil(0x3f754, gate, msg);
        resumeUntil(RETURN);
        if (outboundFrame == null) throw new IllegalStateException("missing live frame reply");
        equal("live frame reply length", outboundFrame.length, 5);
        equal("reply sequence", outboundFrame[1] & 255, sequence);
        equal("default response", outboundFrame[2] & 255, 0x0b);
        equal("command in reply", outboundFrame[3] & 255, 0xf2);
        equal("live frame status", outboundFrame[4] & 255, 0);
        equal("last accepted live sequence", read(0x84382c, 1), marker);
        if (!ascii(LIGHT + 0xf4, 21).equals(expected)) throw new IllegalStateException("live frame data");
        equal("live frame PWM", read(PWM, 2), expected.endsWith("3e80000") ? 48000 : 0);
    }

    private void liveSequenceWindow() throws Exception {
        String light = "000000000000003e80000", dark = "000000000000000000000";
        equal("live frame sequence initially unset", read(0x8437a5, 1), 0);
        sequencedFrame(0, 200, light, 0x119aa, light, 200);
        equal("live sequence tracking enabled", read(0x8437a5, 1), 1);
        sequencedFrame(0x2345, 199, dark, 0x11314, light, 200);
        sequencedFrame(0, 80, dark, 0x11314, light, 200);
        sequencedFrame(0, 79, dark, 0x11316, dark, 79);
        sequencedFrame(0, 79, light, 0x11316, light, 79);
    }

    private void liveFrame() throws Exception {
        String white = "000000000000003e80000";
        equal("live effect field length", white.length(), 21);
        int[] frame = white.chars().toArray();
        indicate(0x11, 0xf2, frame);
        equal("live white PWM", read(PWM,2), 48000);
        if (!ascii(LIGHT+0xf4,21).equals(white)) throw new IllegalStateException("stored live frame");
        equal("timed player stopped",read(ACTIVE+38,1),0);
        String dark = "000000000000000000000";
        indicate(0x11, 0xf2, dark.chars().toArray());
        equal("live zero PWM", read(PWM,2), 0);
        cpu.writeMemory(toAddr(BUFFER), (dark+"\0").getBytes(StandardCharsets.US_ASCII));
        equal("identical live frame skipped",call(0x185dc,0,BUFFER),1);
        cpu.writeMemory(toAddr(BUFFER), (white+"\0").getBytes(StandardCharsets.US_ASCII));
        equal("changed live frame stored",call(0x185dc,0,BUFFER),0);
        String half = "100000000000001f40000";
        indicate(0x11, 0xf2, half.chars().toArray());
        boolean intermediate = false;
        for (int i = 0; i < 1500 && read(PWM,2) < 24000; i++) {
            time(ms + 1);
            int output = read(PWM,2);
            intermediate |= output > 0 && output < 24000;
        }
        if (!intermediate) throw new IllegalStateException("missing live fade");
        // White level 500 is scaled through the profile’s minimum and maximum.
        if (Math.abs(read(PWM,2)-24000) > 480) throw new IllegalStateException("live half PWM " + read(PWM,2));
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            install();
            codec(JUMPS, JUMP_TEXT);
            // Maximum eight rows. Nonzero high bits in every packed 10-bit field.
            int[] largest = new int[66];
            largest[0] = 0x53;
            largest[1] = 255;
            int[] row = {100, 0x80 | 75, 44, 0xe6, 232, 188, 144, 88};
            for (int i = 0; i < 8; i++) System.arraycopy(row,0,largest,2+8*i,8);
            codec(largest, "53" + "644b02012c03e802bc01900258".repeat(8));
            equal("eight rows accepted", call(0x16f20, BUFFER+100), 0);
            equal("unchanged effect skipped", call(0x16f20, BUFFER+100), 1);
            jumps();
            cpu.dispose();
            cpu = new EmulatorHelper(currentProgram);
            install();
            transitionRow();
            cpu.dispose();
            cpu = new EmulatorHelper(currentProgram);
            install();
            liveFrame();
            cpu.dispose();
            cpu = new EmulatorHelper(currentProgram);
            install();
            liveSequenceWindow();
            peerCommandGates();
            println("PASS factory effect playback");
        } finally { cpu.dispose(); }
    }
}
