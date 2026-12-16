// Compare vendor light reports with the engine state and the subsequent attribute refresh.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZVendorLight extends C01ZZclFixture {
    private static final int LIGHT = 0x847b28, PROFILE = 0x847c34, VECTOR = 0x847a98;
    private int cluster;
    @Override protected int clusterId() { return cluster; }

    private void boot(String mode, int selector) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup(mode, selector);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x1da20);
        write(PROFILE, 1, selector);
        write(PROFILE + 11, 1, 100);
        write(PROFILE + 12, 1, 1);
        write(PROFILE + 13, 1, 100);
        write(PROFILE + 14, 1, 1);
        write(0x843bc8, 1, 1);
        write(LIGHT, 1, 0);
        write(LIGHT + 2, 2, 500);
        write(LIGHT + 4, 2, 1000);
    }

    private void command(int clusterId, int command, int entry, int... bytes) throws Exception {
        cluster = clusterId;
        int msg = prepareIndication(2, 0x1234, 1, command, bytes);
        callUntil(0x3f754, entry, msg);
        resumeUntil(RETURN);
        response(0x0b, command, 0);
    }

    private int queued(int clusterId, int attribute) throws Exception {
        int queue = read(0x847fc0, 4); // Unicast commands select priority reports.
        int count = call(0x30ef0, queue);
        for (int i = count - 1; i >= 0; i--) {
            int pos = (read(queue + 5, 1) + i) % read(queue + 4, 1);
            int record = read(read(queue, 4) + 4 * pos, 4);
            if (read(record + 0x16, 2) == clusterId && read(record + 0x20, 2) == attribute) return record;
        }
        return 0;
    }

    private void report(int clusterId, int attribute, int type, int... payload) throws Exception {
        int record = queued(clusterId, attribute);
        if (record == 0) throw new IllegalStateException("missing queued report " + Integer.toHexString(attribute));
        equal("encode queued report", call(0x25538, record), 0);
        equal("transmit cluster", outboundCluster, clusterId);
        equal("report frame size", outboundFrame.length, 6 + payload.length);
        equal("report command", outboundFrame[2] & 255, 10);
        equal("report attribute", (outboundFrame[3] & 255) | ((outboundFrame[4] & 255) << 8), attribute);
        equal("report type", outboundFrame[5] & 255, type);
        for (int i = 0; i < payload.length; i++) equal("report field " + i, outboundFrame[6+i] & 255, payload[i]);
    }

    private void readUint16(int clusterId, int attribute, int expected) throws Exception {
        cluster = clusterId;
        indicate(0, 0, attribute & 255, attribute >>> 8);
        response(1, attribute & 255, attribute >>> 8, 0, 0x21, expected & 255, expected >>> 8);
    }

    private void brightness(int saved, int requested, int applied) throws Exception {
        boot("c", 0);
        write(LIGHT + 2, 2, saved);
        // Single white output, linear calibration and a 48000-tick PWM period.
        write(0x843a1c, 1, 1);
        write(0x843a15, 1, 1);
        write(0x843a17, 1, 255);
        write(0x8439a0, 1, 1);
        write(0x84385c, 1, 1);
        write(0x843848, 1, 8);
        write(0x843860, 4, 48000);
        write(0x843890, 1, 1);
        write(0x842776, 2, 0); // Instant On transition.
        equal("initial PWM compare", read(0x8007a4, 2), 0);
        command(8, 0xf0, 0xe9e0, requested & 255, requested >>> 8);
        equal("turns on", read(LIGHT, 1), 1);
        report(6, 0, 0x10, 1);
        report(8, 0xf000, 0x21, requested & 255, requested >>> 8);
        equal("immediate vendor attribute", stackAttribute(8, 0xf000, 2), requested);
        readUint16(8, 0xf000, requested);
        equal("engine brightness", read(LIGHT + 2, 2), applied);
        equal("queued apply callback", read(0x845250 + 45 * 8, 4), 0xddd5);
        for (int ms = 1; ms <= 101; ms += 5) {
            write(0x800740, 4, ms * 16000);
            call(0x2b53c);
        }
        equal("applied white shadow", read(0x847c80, 2), applied);
        equal("applied white PWM", read(0x8007a4, 2), applied * 48);
        equal("PWM period", read(0x8007a6, 2), 48000);
        readUint16(8, 0xf000, requested);
        command(8, 3, 0x174cc); // Standard Level Control Stop refreshes the applied level.
        equal("refreshed vendor brightness", stackAttribute(8, 0xf000, 2), applied);
        readUint16(8, 0xf000, applied);
        equal("packed brightness", read(VECTOR + 8, 2), applied);
        equal("PWM after Stop", read(0x8007a4, 2), applied * 48);
    }

    private void temperature(String mode, int selector, int expected) throws Exception {
        boot(mode, selector);
        command(0x300, 0xe0, 0xeaec, 0x2c, 1); // 300 internal units.
        report(6, 0, 0x10, 1);
        report(0x300, 0xe000, 0x21, 0x2c, 1);
        equal("temperature command turns on", read(LIGHT, 1), 1);
        equal("immediate vendor temperature", stackAttribute(0x300, 0xe000, 2), 300);
        readUint16(0x300, 0xe000, 300);
        equal("applied temperature", read(LIGHT + 4, 2), expected);
        call(0xe69c, 0);
        equal("refreshed vendor temperature", stackAttribute(0x300, 0xe000, 2), expected);
        readUint16(0x300, 0xe000, expected);
        report(0x300, 0xf102, 0x48, 12, 1,0, 0,0, 0,0, 0,0, 244,1, expected & 255,expected >>> 8);
    }

    private void groupTemperatureWhileOff(int source, boolean applies) throws Exception {
        boot("cw", 1);
        cluster = 0x300;
        int msg = prepareIndication(1, 0x1234, 0x11, 0xe0, 44, 1);
        write(msg + 0x14, 2, source);
        callUntil(0x3f754, 0x10e28, msg);
        equal("group delivery class", read(reg("r0"), 1), applies ? 2 : 5);
        resumeUntil(applies ? 0xeaec : 0x10ea0);
        resumeUntil(RETURN);
        equal("power after group temperature request", read(LIGHT, 1), applies ? 1 : 0);
        equal("temperature after group request", read(LIGHT + 4, 2), applies ? 300 : 1000);
    }

    private void operatingModes(String profile, int selector) throws Exception {
        boot(profile, selector);
        cluster = 0x300;
        for (int mode = 0; mode <= 2; mode++) {
            int message = prepareIndication(2, 0x1234, 1, 0xf0, mode);
            callUntil(0x3f754, 0x11372, message);
            if (mode == 0) resumeUntil(0x11c20);
            else resumeUntil(0x11382);
            if (mode == 1) resumeUntil(0x11c32);
            boolean allowed = mode == 2 || (mode == 0 ? selector != 2 : selector > 1);
            if (allowed) {
                resumeUntil(0x1138a);
                resumeUntil(0xe948);
                equal("mode passed to engine handler", reg("r1"), mode);
            } else {
                resumeUntil(0x10ea0);
            }
            resumeUntil(RETURN);
            response(0x0b, 0xf0, 0);
        }
    }

    private void hsv(String mode, int selector) throws Exception {
        boot(mode, selector);
        command(0x300, 0xe1, 0xec14, 120,0, 232,3, 244,1);
        equal("HSV profile gate", read(LIGHT, 1), selector == 0 ? 0 : 1);
        if (selector == 0) {
            equal("no color report on white board", queued(0x300, 0xe100), 0);
            return;
        }
        report(0x300, 0xe100, 0x25, 120,0, 232,3, 244,1);
        equal("hue", read(LIGHT + 20, 2), 120);
        equal("saturation", read(LIGHT + 22, 2), 1000);
        equal("value", read(LIGHT + 24, 2), 500);
    }

    @Override public void run() throws Exception {
        try {
            brightness(500, 400, 400);
            brightness(500, 0, 500);
            brightness(250, 0, 250);
            temperature("c", 0, 1000);
            temperature("cw", 1, 300);
            hsv("c", 0);
            hsv("rgb", 2);
            groupTemperatureWhileOff(0, true);
            groupTemperatureWhileOff(0x2345, false);
            operatingModes("c", 0);
            operatingModes("cw", 1);
            operatingModes("rgb", 2);
            println("PASS factory vendor light reports");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
