// Follow the stock many-to-one request builder and its periodic discovery timer.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZPeriodicDiscovery extends C01ZEndpointFixture {
    private static final int CLOCK = 0x800740, LOCAL = 0x1234, ROUTERS = 0xfffc;
    private static final int PERIOD = 0x847e56, TIMER = 0x8479c0, ELAPSED = 0x8479c6;

    private void request(int id, int radius, int option) throws Exception {
        int header = reg("r1"), data = reg("r2");
        equal("NWK destination", read(header, 2), ROUTERS);
        equal("NWK source", read(header + 2, 2), LOCAL);
        equal("NWK radius", read(header + 6, 1), radius);
        equal("request length at forwarding", reg("r3"), 6);
        equal("route request command", read(data, 1), 1);
        equal("many-to-one option", read(data + 1, 1), option);
        equal("route request ID", read(data + 2, 1), id);
        equal("route request destination", read(data + 3, 2), ROUTERS);
        equal("initial path cost", read(data + 5, 1), 0);
        // Capture before the radio handoff. No RF confirmations or airtime are modeled.
        cpu.writeRegister("pc", reg("lr"));
        resumeUntil(RETURN);
    }

    private void runTimer(int radius, int mode, int period) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            call(0x32618);
            write(0x847e66, 2, LOCAL);
            write(0x847e55, 1, radius);
            write(0x847e78, 1, 8);
            write(PERIOD, 1, period);
            write(0x8479c4, 1, 0xfe);
            write(BUFFER + 4, 1, mode);
            equal("no local discovery yet", call(0x55bb8), 0);
            callUntil(0x5636c, 0x5103c, BUFFER);
            int expectedRadius = radius == 0 ? 16 : radius;
            int option = mode == 0 ? 8 : 16;
            request(0xfe, expectedRadius, option);
            int row = call(0x55bb8);
            equal("first discovery record", row, 0x84d770);
            int timer = read(TIMER, 4);
            equal("timer callback", read(timer, 4), 0x561a9);
            equal("one-second interval", read(timer + 8, 4), 16000000);
            for (int second = 1; second <= 2 * period; second++) {
                write(CLOCK, 4, second * 16000000);
                if (second % period == 0) {
                    callUntil(0x2b53c, 0x5103c);
                    int id = second == period ? 0xff : 0;
                    request(id, expectedRadius, option);
                    equal("record reused", call(0x55bb8), row);
                    equal("fresh request ID in record", read(row + 0x10, 1), id);
                    equal("discovery timeout refreshed", read(row + 0xe, 2), 10);
                } else {
                    call(0x2b53c);
                }
                equal("seconds since request", read(ELAPSED, 1), second % period);
            }
            write(PERIOD, 1, 0);
            write(CLOCK, 4, (2 * period + 1) * 16000000);
            call(0x2b53c);
            equal("disabled discovery cleared timer handle", read(TIMER, 4), 0);
            equal("periodic callback released", read(0x848008, 4), 0);
        } finally { cpu.dispose(); }
    }

    private void concentratorSetting() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            call(0x32618);
            int flags = 0x847e79;
            // The ordinary NLME-SET request table has no handler in this image.
            equal("factory NLME-SET request ID", read(0x5a309, 1), 0x8c);
            equal("factory NLME-SET handler", read(0x5a30a, 4), 0);
            int normal = call(0x14c8);
            write(normal, 4, 1);
            write(normal + 6, 1, 0x9d);
            write(flags, 1, 0xa5);
            equal("posted normal request", call(0x32c14, 3, 0x8c, normal), 0);
            call(0x4f5e8);
            equal("queued request leaves flag untouched", read(flags, 1), 0xa5);
            call(0x32698, normal);
            for (int attribute : new int[]{0x9d, 0x9e}) {
                for (int initial : new int[]{0xa5, 0xb5}) {
                    for (int value : new int[]{0, 1, 0x100, 0x80000000}) {
                        int p = call(0x14c8);
                        if (p == 0) throw new IllegalStateException("missing attribute buffer");
                        write(p, 4, value);
                        write(p + 6, 1, attribute);
                        write(flags, 1, initial);
                        call(0x54c6c, p);
                        int expected = attribute == 0x9d ? (initial & ~0x10) | (value == 0 ? 0 : 0x10) : initial;
                        equal("only IsConcentrator updates flag", read(flags, 1), expected);
                        equal("attribute buffer released", read(p + 0xc3, 1) & 1, 0);
                    }
                }
            }
        } finally { cpu.dispose(); }
    }

    private void cachedRelayRetries() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            call(0x32618);
            int record = BUFFER + 0x100, header = BUFFER + 0x180, fields = BUFFER + 0x200;
            int packet = call(0x14c8);
            write(header, 2, ROUTERS);
            write(header + 2, 2, LOCAL);
            write(header + 4, 2, 9);
            write(header + 6, 1, 4);
            write(fields + 8, 1, 0);
            write(fields + 9, 1, 0x31);
            write(fields + 10, 2, 0x2468);
            int cached = call(0x55ff4, packet, header, fields);
            write(record, 4, cached);
            write(record + 0x11, 1, 3);
            equal("factory relay retry limit", read(0x843470, 1), 2);
            for (int attempt = 0; attempt < 3; attempt++) {
                callUntil(0x55d20, 0x5103c, record);
                int data = reg("r2"), copy = reg("r0");
                equal("fresh copy for relay", copy == cached ? 1 : 0, 0);
                equal("retry command", read(data, 1), 1);
                equal("same route request ID", read(data + 2, 1), 0x31);
                equal("same sought destination", read(data + 3, 2), 0x2468);
                equal("forward path cost from record", read(data + 5, 1), 3);
                cpu.writeRegister("pc", reg("lr"));
                resumeUntil(RETURN);
                equal("retry delay in microseconds", reg("r0"), 254000);
                call(0x32698, copy);
            }
            equal("stop relay timer", call(0x55d20, record), -1);
            equal("cache cleared", read(record, 4), 0);
            equal("cached packet released", read(cached + 0xc3, 1) & 1, 0);
        } finally { cpu.dispose(); }
    }

    @Override public void run() throws Exception {
        runTimer(0, 0, 120);
        runTimer(5, 1, 3);
        concentratorSetting();
        cachedRelayRetries();
        println("PASS factory periodic many-to-one discovery");
    }
}
