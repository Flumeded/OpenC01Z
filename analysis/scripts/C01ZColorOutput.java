// Exercise the shared color engine using factory white and RGB profile selectors.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;

public class C01ZColorOutput extends C01ZEndpointFixture {
    private static final int SETTINGS = 0x847ca4, READY = 0x843fdd, BYPASS = 0x843fdc;
    private static final int[] CURVES = {0x842c30, 0x843210, 0x8430e8};
    private static final int[] GETTERS = {0x1e5fc, 0x1e628, 0x1e654};

    private void hsv(int hue, int saturation, int value, int red, int green, int blue) throws Exception {
        call(0x1ef00, hue, saturation, value, BUFFER, BUFFER + 2, BUFFER + 4);
        expectTriplet(BUFFER, red, green, blue);
    }

    private void expectTriplet(int address, int red, int green, int blue) {
        equal("red", read(address, 2), red);
        equal("green", read(address + 2, 2), green);
        equal("blue", read(address + 4, 2), blue);
    }

    private void curves() throws Exception {
        for (int channel = 0; channel < 3; channel++) {
            write(READY, 1, 0);
            equal("unloaded curve", call(GETTERS[channel], 128), 255);
            write(READY, 1, 1);
            for (int input = 0; input <= 255; input++) {
                write(BYPASS, 1, 0);
                equal("factory curve", call(GETTERS[channel], input), read(CURVES[channel] + input, 1));
                write(BYPASS, 1, 1);
                equal("uncorrected byte", call(GETTERS[channel], input), input);
            }
        }
        for (int bypass : new int[]{0, 1}) {
            write(BYPASS, 1, bypass);
            for (int channel = 0; channel < 5; channel++) {
                for (int level : new int[]{0, 1, 128, 500, 950, 999, 1000}) {
                    int expected = level;
                    if (bypass == 0 && channel >= 2) {
                        int index = (int)(level * 0.255);
                        expected = (int)(read(CURVES[channel - 2] + index, 1) * 1000 * (1.0 / 255));
                    }
                    equal("channel level", call(0x15418, channel, level), expected);
                }
            }
        }
    }

    private void setProfile(String mode, int limit) throws Exception {
        cpu.writeMemory(toAddr(0x843f5b), (mode + "\0").getBytes(StandardCharsets.US_ASCII));
        write(0x843fcc, 1, limit); // colormaxp
        write(0x843f92, 1, limit); // cwmaxp
        write(0x843f97, 1, 19);    // dmod
        call(0x19dec);
        equal("driver mode", read(SETTINGS, 1), 19);
        equal("profile selector", read(SETTINGS + 1, 1), mode.equals("c") ? 0 : 2);
        equal("ready profile status", read(SETTINGS + 2, 1), 0);
        int clamped = Math.max(100, Math.min(200, limit));
        equal("color power", read(SETTINGS + 4, 2), clamped);
        equal("CW power", read(SETTINGS + 6, 1), clamped);
    }

    private void powerLimit() throws Exception {
        write(READY, 1, 0);
        equal("missing profile status", call(0x1e728), 255);
        write(READY, 1, 1);
        write(BYPASS, 1, 1);
        for (String mode : new String[]{"c", "rgb"}) {
            for (int limit : new int[]{80, 100, 150, 200, 225}) {
                setProfile(mode, limit);
                for (int enabled : new int[]{0, 1}) {
                    write(0x843fcb, 1, enabled);
                    write(BUFFER, 2, 1000);
                    write(BUFFER + 2, 2, 700);
                    write(BUFFER + 4, 2, 300);
                    call(0x15490, BUFFER, BUFFER + 16);
                    float ratio = mode.equals("rgb") && enabled == 1
                            ? Math.min(1f, read(SETTINGS + 4, 2) * 10f / 2000f) : 1f;
                    expectTriplet(BUFFER + 16, (int)(1000 * ratio + .499f),
                                  (int)(700 * ratio + .499f), (int)(300 * ratio + .499f));
                }
            }
        }
    }

    private void levelRange() throws Exception {
        for (int[] range : new int[][]{{1, 100}, {10, 100}, {20, 75}, {30, 30}}) {
            write(0x847c41, 1, range[1]);
            write(0x847c42, 1, range[0]);
            for (int value : new int[]{0, 1, 9, 10, 11, 250, 500, 700, 999, 1000}) {
                double fraction = Math.max(0, value - 10) * (1.0 / 990);
                int expected = (int)(10 * range[0] + fraction * (10 * (range[1] - range[0])));
                equal("scaled internal color level", call(0x14c64, value), expected);
            }
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            hsv(0, 1000, 1000, 1000, 0, 0);
            hsv(30, 1000, 1000, 1000, 500, 0);
            hsv(60, 1000, 1000, 1000, 1000, 0);
            hsv(120, 1000, 1000, 0, 1000, 0);
            hsv(180, 1000, 1000, 0, 1000, 1000);
            hsv(240, 1000, 1000, 0, 0, 1000);
            hsv(300, 1000, 1000, 1000, 0, 1000);
            hsv(360, 500, 1000, 1000, 500, 500);
            hsv(420, 1000, 1000, 1000, 0, 0);
            hsv(25, 0, 500, 500, 500, 500);
            hsv(0, 0, 1200, 1000, 1000, 1000);
            curves();
            powerLimit();
            levelRange();
            println("PASS factory color output");
        } finally { cpu.dispose(); }
    }
}
