// Execute the factory color-profile loader, curve generator and color-space conversions.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public class C01ZColorMath extends C01ZEndpointFixture {
    private String profile;
    private static final int ACTIVE = 0x845104, CURSOR = 0x843fd0, BYPASS = 0x843fdc;
    private static final int[] TABLE = {0x842c30, 0x843210, 0x8430e8};
    private int f(float x) { return Float.floatToRawIntBits(x); }
    private void close(String label, int value, int want, int tolerance) {
        if (Math.abs((long)value - want) > tolerance) equal(label, value, want);
    }
    @Override protected byte[] readFlash(int address, int size) {
        if (address != 0xf8000) return super.readFlash(address, size);
        byte[] bytes = profile.getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0xdeadbeef).putInt(0).putShort((short)bytes.length).put(bytes).array();
    }
    private void loadProfile(String fields) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        profile = "{Jsonver:1.0.0,cmod:c," + fields + "}";
        equal("profile initialization", call(0x1dc9c), 0);
        equal("light profile ready", read(0x843fdd, 1), 1);
    }

    private void profileCurves() throws Exception {
        loadProfile("");
        equal("default profile uses built-in curves", read(BYPASS, 1), 0);
        equal("no curve rebuild for defaults", read(ACTIVE + 42, 1), 0);
        int[] midpoint = {108,57,61};
        for (int i = 0; i < 3; i++) equal("stock midpoint", read(TABLE[i] + 128, 1), midpoint[i]);
        loadProfile("gmkr:100,gmkg:100,gmkb:100,gmwr:100,gmwg:100,gmwb:100,");
        equal("unity coefficients bypass curves", read(BYPASS, 1), 1);
        equal("no timer when bypassed", read(ACTIVE + 42, 1), 0);
        loadProfile("gmkr:50,gmkg:100,gmkb:200,gmwr:100,gmwg:50,gmwb:80,");
        equal("custom curve timer active", read(ACTIVE + 42, 1), 1);
        equal("first update delay", read(0x845250 + 42 * 8 + 4, 4), 1000);
        // Execute each scheduled callback directly; test the table and rearm behavior independently.
        for (int i = 0; i < 256; i++) {
            equal("next curve index", read(CURSOR, 1), i);
            call(0x1db68);
            double x = i / 255.0;
            double[] expected = {255*x*x, 127.5*x, 204*Math.sqrt(x)};
            for (int k = 0; k < 3; k++) {
                int raw = read(TABLE[k] + i, 1);
                close("generated channel " + k + " at " + i, raw, (int)Math.round(expected[k]), 1);
            }
            if (i == 0) equal("subsequent update delay", read(0x845250 + 42 * 8 + 4, 4), 5);
        }
        equal("curve index wrapped", read(CURSOR, 1), 0);
        equal("timer stopped", read(ACTIVE + 42, 1), 0);
    }

    private void arithmetic() throws Exception {
        equal("wrapper power", call(0x9b10, f(3), f(4)), f(81));
        equal("core negative odd power", call(0x9e58, f(-2), f(3)), f(-8));
        equal("core fractional power", call(0x9e58, f(16), f(0.5f)), f(4));
        equal("square root", call(0xa5c0, f(6.25f)), f(2.5f));
        equal("square root retains negative zero", call(0xa5c0, f(-0f)), f(-0f));
        equal("absolute value", call(0xa7a0, f(-2.5f)), f(2.5f));
        equal("copy negative sign", call(0xa90c, f(3), f(-0f)), f(-3));
        equal("power-of-two scale", call(0xa848, f(3), -2), f(0.75f));
        int[] values = {0x7fc00000,0x7f800000,f(-0f),1,f(-2)};
        for (int i = 0; i < values.length; i++) {
            equal("float class", call(0xa7bc, values[i]), i);
            equal("finite", call(0xa7a8, values[i]), i > 1 ? 1 : 0);
        }
        equal("canonical NaN", call(0xa840), 0x7fc00000);
        equal("math error hook", call(0xa674, BUFFER), 0);
    }

    private void chromaticity() throws Exception {
        call(0x1da20);
        int[][] vectors = {{255,0,0,700,300},{0,255,0,110,820},{0,0,255,120,80},{255,255,255,330,330}};
        for (int[] v : vectors) {
            call(0x1d818, v[0],v[1],v[2],BUFFER,BUFFER+2);
            int x = read(BUFFER,2), y = read(BUFFER+2,2);
            close("x chromaticity", x, v[3]*65535/1000, 2);
            close("y chromaticity", y, v[4]*65535/1000, 2);
            equal("reverse xy accepted", call(0x1d96c, x,y,BUFFER+4,BUFFER+5,BUFFER+6), 1);
            for (int i=0; i<3; i++) close("normalized RGB", read(BUFFER+4+i,1), v[i], 1);
        }
        equal("undefined xy rejected", call(0x1d96c,0,0,BUFFER,BUFFER+1,BUFFER+2), 0);
        int[][] hsv = {{1000,0,0,0,1000,1000}, {0,800,0,120,1000,800},
                       {0,0,1000,240,1000,1000}, {500,500,500,300,0,500}, {0,0,0,300,0,0}};
        for (int[] v : hsv) {
            call(0x1f1f4,v[0],v[1],v[2],BUFFER,BUFFER+2,BUFFER+4);
            for (int i=0; i<3; i++) equal("reverse HSV field",read(BUFFER+i*2,2),v[i+3]);
        }
    }

    private static final int TRANSITION = 0x847c60, SLOT = 35, RECORD = 0x845250 + SLOT * 8;

    private void startTransition(int mode, int callback) throws Exception {
        write(TRANSITION + 1, 1, mode);
        call(0x14e8c);
        equal("transition armed", read(ACTIVE + SLOT, 1), 1);
        equal("registered callback", read(RECORD, 4), callback | 1);
        equal("initial transition delay", read(RECORD + 4, 4), 0);
    }

    private void channelTransition() throws Exception {
        loadProfile("");
        int[] from = {100, 0, 20, 0, 60}, to = {0, 100, 40, 80, 60};
        for (int i = 0; i < 5; i++) {
            write(TRANSITION + 8 + 2*i, 2, to[i]);
            write(TRANSITION + 20 + 2*i, 2, from[i]);
        }
        write(0x843c16, 2, 1); // One decisecond.
        call(0x14d48, 100, 100);
        startTransition(7, 0x15934);
        int ticks = 0;
        while (read(ACTIVE + SLOT, 1) == 1 && ticks < 40) {
            call(0x15934);
            ticks++;
            if (read(ACTIVE + SLOT, 1) == 1) equal("channel step interval", read(RECORD + 4, 4), 5);
            if (ticks == 10) {
                for (int i = 0; i < 5; i++)
                    equal("halfway channel " + i, read(TRANSITION + 20 + 2*i, 2), (from[i] + to[i])/2);
            }
        }
        equal("channel callback count including completion", ticks, 21);
        for (int i = 0; i < 5; i++)
            equal("completed channel " + i, read(TRANSITION + 20 + 2*i, 2), to[i]);
    }

    private void hueTransition(boolean reverse) throws Exception {
        loadProfile("");
        int from = reverse ? 10 : 350, to = reverse ? 350 : 10;
        write(TRANSITION + 0x24, 2, from);
        write(TRANSITION + 0x34, 2, to);
        write(0x843c18, 1, reverse ? 1 : 0);
        write(0x847b28 + 0x16, 2, 1000);
        write(0x847b28 + 0x18, 2, 1000);
        write(0x847c41, 1, 100);
        write(0x847c42, 1, 1);
        call(0x14d48, 20, 100);
        startTransition(6, 0x16014);
        int ticks = 0, prior = from;
        boolean wrapped = false;
        while (read(ACTIVE + SLOT, 1) == 1 && ticks < 60) {
            call(0x16014);
            int hue = read(TRANSITION + 0x24, 2);
            if (Math.abs(hue - prior) > 300) wrapped = true;
            if (hue > 10 && hue < 350) throw new IllegalStateException("hue took long path " + hue);
            if (read(ACTIVE + SLOT, 1) == 1) equal("hue step interval", read(RECORD + 4, 4), 5);
            prior = hue;
            ticks++;
        }
        equal("hue callback count including completion", ticks, 20);
        if (!wrapped) throw new IllegalStateException("hue wrap missing");
        equal("hue target reached", prior, to);
    }

    @Override public void run() throws Exception {
        try {
            profileCurves();
            arithmetic();
            chromaticity();
            channelTransition();
            hueTransition(false);
            hueTransition(true);
            println("PASS factory RGB calibration and color arithmetic");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
