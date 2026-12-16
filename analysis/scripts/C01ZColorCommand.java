// Replay the factory color command, XY conversion and scene temperature estimate.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZColorCommand extends C01ZZclFixture {
    private static final int LIGHT = 0x847b28, CONFIG = 0x847c60, PROFILE = 0x847c34;
    private static final int DIRTY = 0x843c64, TRANSITION = 0x843c16;

    @Override protected int clusterId() { return 0x0300; }

    private void moveTo(int x, int y, int time) throws Exception {
        indicate(0x11, 7, x & 255, x >>> 8, y & 255, y >>> 8, time & 255, time >>> 8);
    }

    private void near(String field, int got, int expected, int tolerance) {
        if (Math.abs(got - expected) > tolerance) equal(field, got, expected);
    }

    private void checkState(int x, int y, int duration) throws Exception {
        call(0x174b8, BUFFER + 32);
        equal("stored x", read(BUFFER + 32, 2), x);
        equal("stored y", read(BUFFER + 34, 2), y);
        equal("shadow x", read(CONFIG + 60, 2), x);
        equal("shadow y", read(CONFIG + 62, 2), y);
        equal("transition", read(TRANSITION, 2), duration);
    }

    private void command() throws Exception {
        startup("rgb", 2);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x1da20);
        write(LIGHT, 1, 1);
        write(LIGHT + 2, 2, 800);
        write(PROFILE, 1, 2);
        for (int[] test : new int[][]{
                {0, 20000, 0x1eb9, 20000}, {0xb400, 0x6666, 0xb332, 0x4ccb},
                {20000, 60000, 20000, 0xd1e9}, {0xb400, 12000, 0xb332, 12000}}) {
            write(DIRTY, 1, 0);
            moveTo(test[0], test[1], 7);
            checkState(test[2], test[3], 7);
            equal("applied flag", read(DIRTY, 1), 1);
            equal("attribute x", stackAttribute(0x300, 3, 2), test[0]);
            equal("attribute y", stackAttribute(0x300, 4, 2), test[1]);
            equal("color mode", stackAttribute(0x300, 8, 1), 1);
            equal("pending update", read(CONFIG + 1, 1), 7);
        }
        write(DIRTY, 1, 0);
        for (int[] ignored : new int[][]{{0xb332,12000}, {0xff00,18000}, {20000,0xffff}}) {
            moveTo(ignored[0], ignored[1], 88);
            checkState(0xb332, 12000, 7);
            equal("no dirty flag", read(DIRTY, 1), 0);
        }
        // With the light off, the optional mask and override can explicitly allow this command.
        write(LIGHT, 1, 0);
        moveTo(19000, 21000, 10);
        checkState(0xb332, 12000, 7);
        indicate(0x11, 7, 0x38, 0x4a, 0x08, 0x52, 10, 0, 1, 1);
        checkState(19000, 21000, 10);
        equal("still off", read(LIGHT, 1), 0);
        write(LIGHT, 1, 1);

        // Move Color uses signed rates to set a target and a duration for both axes.
        indicate(0x11, 8, 100, 0, 200, 0);
        int duration = Math.max((19000 - 0x1c28) * 10 / 100, (0xd1ea - 21000) * 10 / 200);
        checkState(0x1eb9, 0xd1e9, duration);
        equal("x before engine clamp", stackAttribute(0x300, 3, 2), 0x1c28);
        indicate(0x11, 8, 0, 0, 0, 0);
        checkState(0x1eb9, 0xd1e9, duration);

        equal("RGB read", call(0x16dc8, BUFFER + 32), 0);
        for (int i = 0; i < 3; i++)
            equal("RGB component", read(BUFFER + 32 + 2*i, 2), read(LIGHT + 8 + 2*i, 2));
        write(PROFILE, 1, 0);
        moveTo(19000, 21000, 10);
        checkState(0x1eb9, 0xd1e9, duration);
        equal("single-white RGB read", call(0x16dc8, BUFFER), 2);
    }

    private void colorRequest(int command, int handler, int setter, int... payload) throws Exception {
        int msg = prepareIndication(2, 0x1234, 1, command, payload);
        callUntil(0x3f754, handler, msg);
        resumeUntil(setter);
        resumeUntil(RETURN);
        response(0x0b, command, 0);
    }

    private void bootColorProfile(String mode, int selector) throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup(mode, selector);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x1da20);
        write(PROFILE, 1, selector);
        write(LIGHT, 1, 1);
        write(0x843bc8, 1, 1); // Initialized output engine, already On.
        write(0x843c48, 1, 1);
    }

    private void serviceTimers(int ms) throws Exception {
        write(0x800740, 4, ms * 16000);
        call(0x2b53c);
    }

    private void hueArc(int wireHue, int direction, int degrees, int reverse) throws Exception {
        bootColorProfile("rgb", 2);
        write(LIGHT + 1, 1, 1); // Already in color mode before the request.
        write(LIGHT + 22, 2, 1000);
        write(LIGHT + 24, 2, 500);
        int msg = prepareIndication(2, 0x1234, 1, 0, wireHue, direction, 7, 0);
        callUntil(0x3f754, 0x11624, msg);
        if (direction == 1) resumeUntil(0x11bc2);
        resumeUntil(0xdd18);
        equal("starting hue used for direction", reg("r1"), 0);
        equal("requested hue used for direction", reg("r2"), wireHue);
        resumeUntil(0x171a8);
        equal("target converted to degrees", reg("r0"), degrees);
        equal("selected direction", reg("r1"), reverse);
        resumeUntil(RETURN);
        response(0x0b, 0, 0);
        equal("stored direction", read(0x843c18, 1), reverse);
        equal("queued color apply", read(0x845250 + 45 * 8, 4), 0xddd5);
        int traveled = 0, previous = 0;
        for (int ms = 1; ms < 1500 && previous != degrees; ms += 5) {
            serviceTimers(ms);
            int hue = read(CONFIG + 0x24, 2);
            if (hue != previous)
                equal("registered hue callback", read(0x845250 + 35 * 8, 4), 0x16015);
            int step = (360 + (reverse == 1 ? previous - hue : hue - previous)) % 360;
            traveled += step;
            previous = hue;
        }
        equal("final applied hue", previous, degrees);
        equal("arc traversed in degrees", traveled, reverse == 1 ? 360 - degrees : degrees);
    }

    private void hueAndSaturation() throws Exception {
        bootColorProfile("rgb", 2);
        write(LIGHT + 24, 2, 500);
        colorRequest(0, 0xf1e0, 0x171a8, 127, 2, 7, 0);
        equal("reported hue", stackAttribute(0x300, 0, 1), 127);
        equal("target hue in degrees", read(CONFIG + 0x34, 2), 180);
        equal("directed hue fade", read(CONFIG + 1, 1), 6);
        equal("hue transition time", read(TRANSITION, 2), 7);
        colorRequest(3, 0xf374, 0x172dc, 127, 8, 0);
        equal("reported saturation", stackAttribute(0x300, 1, 1), 127);
        equal("target saturation", read(CONFIG + 0x36, 2), 500);
        equal("saturation fade", read(CONFIG + 1, 1), 4);
        equal("saturation transition time", read(TRANSITION, 2), 8);
        colorRequest(6, 0xf474, 0x1735c, 64, 254, 9, 0);
        equal("combined hue", stackAttribute(0x300, 0, 1), 64);
        equal("combined saturation", stackAttribute(0x300, 1, 1), 254);
        equal("combined target hue", read(CONFIG + 0x34, 2), 91);
        equal("combined target saturation", read(CONFIG + 0x36, 2), 1000);
        equal("combined fade", read(CONFIG + 1, 1), 7);
        equal("combined transition time", read(TRANSITION, 2), 9);
        colorRequest(1, 0xf304, 0x17274, 1, 10);
        equal("continuous hue fade", read(CONFIG + 1, 1), 6);
        equal("upward hue direction", read(0x843c18, 1), 0);
        colorRequest(1, 0xf304, 0x17274, 3, 10);
        equal("downward hue direction", read(0x843c18, 1), 1);
    }

    private void sequencedHue(int source, int sequence, int requested, int expected, int marker) throws Exception {
        int msg = prepareIndication(2, 0x1234, 1, 6, requested, 200, 7, 0);
        write(msg + 0x14, 2, source);
        write(msg + 0x26, 1, sequence);
        call(0x3f754, msg);
        if (outboundFrame == null) throw new IllegalStateException("missing hue response");
        equal("response sequence", outboundFrame[1] & 255, sequence);
        equal("command response", outboundFrame[2], 0x0b);
        equal("hue request acknowledged", outboundFrame[3], 6);
        equal("status for sequenced hue request", outboundFrame[4] & 255, 0);
        equal("readable hue after sequenced request", stackAttribute(0x300, 0, 1), expected);
        equal("sequence reached light dispatcher", read(0x843771, 1), sequence);
        equal("hue sequence marker", read(0x84382d, 1), marker);
    }

    private void hueSequenceWindow() throws Exception {
        bootColorProfile("rgb", 2);
        write(LIGHT + 24, 2, 500);
        sequencedHue(0, 200, 20, 20, 200);
        sequencedHue(0, 200, 30, 30, 200);
        sequencedHue(0x2345, 199, 40, 30, 200);
        sequencedHue(0, 101, 50, 30, 200);
        sequencedHue(0, 100, 60, 60, 200);
        sequencedHue(0, 201, 70, 70, 201);
        sequencedHue(0, 99, 80, 80, 99);
        sequencedHue(0, 250, 90, 90, 250);
        int message = prepareIndication(2, 0x1234, 1, 1); // Ordinary On in a different cluster.
        write(message + 8, 2, 6);
        write(message + 0x26, 1, 3);
        call(0x3f754, message);
        equal("sequence rollover in another cluster clears hue marker", read(0x84382d, 1), 0);
        sequencedHue(0, 4, 100, 100, 4);
    }

    private void optionalColorCommand(int command, int branch, int handler, int... data) throws Exception {
        bootColorProfile("rgb", 2);
        write(LIGHT, 1, 0);
        write(LIGHT + 24, 2, 500);
        int initialSaturation = stackAttribute(0x300, 1, 1);
        int[] payload = java.util.Arrays.copyOf(data, data.length + 2);
        payload[data.length] = 1;
        for (int execute = 0; execute <= 1; execute++) {
            payload[data.length + 1] = execute;
            int msg = prepareIndication(2, 0x1234, 1, command, payload);
            callUntil(0x3f754, branch, msg);
            resumeUntil(0xe374);
            equal("Color Control option cluster", reg("r0"), 0x300);
            equal("command OptionsMask", reg("r1"), 1);
            equal("command OptionsOverride", reg("r2"), execute);
            resumeUntil(execute == 0 ? 0x11048 : handler);
            resumeUntil(RETURN);
            response(0x0b, command, 0);
            equal("color command preserves Off", read(LIGHT, 1), 0);
            if (command == 3) equal("saturation readback", stackAttribute(0x300, 1, 1), execute == 0 ? initialSaturation : 127);
        }
    }

    private void offStateColorCommands() throws Exception {
        optionalColorCommand(0, 0x11a64, 0xf1e0, 127, 2, 7, 0);
        optionalColorCommand(1, 0x11a6c, 0xf304, 1, 25);
        optionalColorCommand(2, 0x11a3a, 0xf1e0, 1, 25, 7);
        optionalColorCommand(3, 0x11a42, 0xf374, 127, 7, 0);
        optionalColorCommand(4, 0x11a2a, 0xf374, 1, 25);
        optionalColorCommand(5, 0x11a32, 0xf374, 1, 25, 7);
        optionalColorCommand(6, 0x11a80, 0xf474, 127, 180, 7, 0);
        optionalColorCommand(7, 0x11a88, 0xf5ac, 0x20, 0x4e, 0x10, 0x27, 7, 0);
        optionalColorCommand(8, 0x11a54, 0xf650, 10, 0, 20, 0);
    }

    private void signedSteps() throws Exception {
        for (int dy : new int[]{1000, -30000}) {
            bootColorProfile("rgb", 2);
            moveTo(20000, 20000, 0);
            call(0x174b8, BUFFER);
            int startX = read(BUFFER, 2), startY = read(BUFFER + 2, 2);
            int dx = -30000;
            if (startX + dx >= 0) throw new IllegalStateException("fixture X did not cross zero");
            int msg = prepareIndication(2, 0x1234, 1, 9, dx & 255, dx >>> 8 & 255,
                                        dy & 255, dy >>> 8 & 255, 7, 0);
            callUntil(0x3f754, 0x11bea, msg);
            resumeUntil(0x11aac);
            resumeUntil(0xf5ac);
            equal("X floor in command handler", reg("r1"), 0);
            equal("signed Y step", reg("r2"), Math.max(0, startY + dy));
            equal("XY step duration", reg("r3"), 7);
            resumeUntil(RETURN);
            response(0x0b, 9, 0);
        }
        bootColorProfile("rgb", 2);
        indicate(1, 3, 180, 0, 0);
        equal("initial saturation", stackAttribute(0x300, 1, 1), 180);
        int msg = prepareIndication(2, 0x1234, 1, 4, 3, 25);
        callUntil(0x3f754, 0x11bfa, msg);
        resumeUntil(0xf374);
        equal("downward saturation target", reg("r1"), 0);
        equal("downward saturation duration", reg("r2"), 72);
        resumeUntil(RETURN);
        response(0x0b, 4, 0);
    }

    private void xyStepWhileOff(int stored, int duration, boolean extraOptions, boolean applies) throws Exception {
        bootColorProfile("rgb", 2);
        moveTo(20000, 20000, 0);
        call(0x174b8, BUFFER);
        int startX = read(BUFFER, 2), startY = read(BUFFER + 2, 2);
        int oldX = stackAttribute(0x300, 3, 2);
        indicate(0x10, 2, 15, 0, 0x18, stored);
        response(4, 0);
        write(LIGHT, 1, 0);
        int[] base = {10, 0, 20, 0, duration & 255, duration >>> 8};
        int[] payload = extraOptions ? java.util.Arrays.copyOf(base, 8) : base;
        if (extraOptions) { payload[6] = 1; payload[7] = 1; }
        int msg = prepareIndication(2, 0x1234, 1, 9, payload);
        callUntil(0x3f754, 0x116b4, msg);
        equal("parsed Step Color payload length", read(reg("r6") + 3, 1), payload.length);
        resumeUntil(extraOptions ? 0x116bc : 0x11a5c);
        resumeUntil(0xe374);
        equal("Step Color mask from duration or zero", reg("r1"), extraOptions ? 0 : base[4]);
        equal("Step Color override from duration or zero", reg("r2"), extraOptions ? 0 : base[5]);
        if (applies) {
            resumeUntil(0xf5ac);
            equal("Step Color X target", reg("r1"), startX + 10);
            equal("Step Color Y target", reg("r2"), startY + 20);
            equal("Step Color duration unchanged", reg("r3"), duration);
        } else {
            resumeUntil(0x11048);
        }
        resumeUntil(RETURN);
        response(0x0b, 9, 0);
        equal("Step Color X readback", stackAttribute(0x300, 3, 2), applies ? startX + 10 : oldX);
        equal("Step Color keeps switch off", read(LIGHT, 1), 0);
    }

    private void whiteColorRequests() throws Exception {
        bootColorProfile("c", 0);
        int previousMode = read(CONFIG + 1, 1);
        int hue = read(LIGHT + 20, 2);
        int saturation = read(LIGHT + 22, 2);
        int[][] commands = {{0,127,2,7,0}, {1,1,10}, {3,127,8,0}, {6,64,254,9,0}};
        for (int[] request : commands) {
            indicate(1, request[0], java.util.Arrays.copyOfRange(request, 1, request.length));
            response(0x0b, request[0], 0);
            equal("single-white transition mode", read(CONFIG + 1, 1), previousMode);
            equal("single-white hue", read(LIGHT + 20, 2), hue);
            equal("single-white saturation", read(LIGHT + 22, 2), saturation);
        }
    }

    private void continuousHue(int moveMode, int rate, int expectedDegrees) throws Exception {
        bootColorProfile("rgb", 2);
        write(LIGHT + 1, 1, 1);
        write(LIGHT + 22, 2, 1000);
        write(LIGHT + 24, 2, 500);
        int request = prepareIndication(2, 0x1234, 1, 1, moveMode, rate);
        callUntil(0x3f754, 0x1101a, request);
        resumeUntil(0x119ee);
        if (moveMode == 1) resumeUntil(0x11c02);
        resumeUntil(0xf304);
        equal("engine hue direction", reg("r0"), moveMode == 1 ? 0 : 1);
        equal("engine hue rate", reg("r1"), rate);
        resumeUntil(0x17274);
        resumeUntil(RETURN);
        response(0x0b, 1, 0);
        equal("continuous hue enabled", read(0x843c50, 1), 1);
        for (int ms = 1; ms <= 1031; ms += 5) serviceTimers(ms);
        equal("registered continuous callback", read(0x845250 + 35 * 8, 4), 0x16015);
        near("applied hue after one second of motion", read(CONFIG + 0x24, 2), expectedDegrees, 1);
        indicate(1, 1, 0, 0);
        response(0x0b, 1, 0);
        equal("zero-rate Stop leaves callback armed", read(0x845104 + 35, 1), 1);
        int before = read(CONFIG + 0x24, 2);
        for (int ms = 1036; ms <= 1231; ms += 5) serviceTimers(ms);
        if (read(CONFIG + 0x24, 2) == before)
            throw new IllegalStateException("hue stopped after zero-rate Stop");
        int msg = prepareIndication(2, 0x1234, 1, 1, 0, 1);
        callUntil(0x3f754, 0x174cc, msg);
        resumeUntil(RETURN);
        response(0x0b, 1, 0);
        equal("nonzero-rate Stop disarms callback", read(0x845104 + 35, 1), 0);
        int stopped = read(CONFIG + 0x24, 2);
        equal("stopped hue copied to state", read(LIGHT + 20, 2), stopped);
        for (int ms = 1236; ms <= 1431; ms += 5) serviceTimers(ms);
        equal("hue holds after Stop", read(CONFIG + 0x24, 2), stopped);
    }

    private void hsvState() throws Exception {
        write(PROFILE, 1, 2);
        write(0x847c41, 1, 100); // RGB maximum and minimum percentages.
        write(0x847c42, 1, 1);
        write(BUFFER, 2, 120);
        write(BUFFER + 2, 2, 1000);
        write(BUFFER + 4, 2, 1000);
        equal("new HSV accepted", call(0x16df4, BUFFER), 0);
        equal("HSV selected", read(LIGHT + 6, 1), 1);
        equal("HSV readback", call(0x16ef4, BUFFER + 16), 0);
        equal("hue", read(BUFFER + 16, 2), 120);
        equal("saturation", read(BUFFER + 18, 2), 1000);
        equal("value", read(BUFFER + 20, 2), 1000);
        equal("derived red", read(LIGHT + 8, 2), 0);
        equal("derived green", read(LIGHT + 10, 2), 1000);
        equal("derived blue", read(LIGHT + 12, 2), 0);
        write(BUFFER + 4, 2, 500);
        call(0x16df4, BUFFER);
        equal("brightness-only update", read(CONFIG + 1, 1), 5);
        for (int i = 0; i < 3; i++) write(BUFFER + 2*i, 2, 1200);
        call(0x16df4, BUFFER);
        equal("hue capped", read(LIGHT + 20, 2), 360);
        equal("saturation capped", read(LIGHT + 22, 2), 1000);
        equal("value capped", read(LIGHT + 24, 2), 1000);
        write(PROFILE, 1, 0);
        equal("white profile rejects HSV", call(0x16df4, BUFFER), 1);
        equal("white profile rejects color mode", call(0x16bc8, 1), 1);
        write(PROFILE, 1, 2);
        equal("RGB profile rejects white mode", call(0x16bc8, 0), 1);
        equal("select scene mode", call(0x16bc8, 2), 0);
        equal("scene mode stored", read(LIGHT + 1, 1), 2);
        equal("select color mode", call(0x16bc8, 1), 0);
        equal("already in color mode", call(0x16bc8, 1), 1);
    }

    private void stepAcrossHueBoundary(int startHue, int mode, int expected) throws Exception {
        bootColorProfile("rgb", 2);
        indicate(1, 0, startHue, 2, 7, 0);
        response(0x0b, 0, 0);
        equal("starting hue for relative step", stackAttribute(0x300, 0, 1), startHue);
        int msg = prepareIndication(2, 0x1234, 1, 2, mode, 25, 7, 1, 1);
        callUntil(0x3f754, 0x11a3a, msg);
        if (mode == 1) resumeUntil(0x11b12);
        resumeUntil(0xf1e0);
        equal("direction at hue setter", reg("r1"), mode == 1 ? 0 : 1);
        equal("wrapped hue at setter", reg("r2"), expected);
        resumeUntil(RETURN);
        response(0x0b, 2, 0);
        equal("wrapped hue on endpoint", stackAttribute(0x300, 0, 1), expected);
    }

    private void temperatureCommand() throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("cw", 1);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(PROFILE, 1, 1);
        write(LIGHT, 1, 1);
        // At startup the applied white-temperature slot is zero. Request cool then warm
        // before servicing any output timer and compare the pending target with the attribute.
        equal("initial applied temperature", read(CONFIG + 0x22, 2), 0);
        indicate(0x11, 10, 153, 0, 5, 0);
        equal("cool request visible", stackAttribute(0x300, 7, 2), 153);
        indicate(0x11, 10, 0xf4, 1, 5, 0);
        equal("warm target recorded", read(LIGHT + 4, 2), 0);
        equal("attribute after immediate reversal", stackAttribute(0x300, 7, 2), 153);
        for (int[] test : new int[][]{{80,153,1000}, {500,500,0}, {326,326,501}, {600,500,0}}) {
            write(CONFIG + 0x22, 2, 333); // Each target differs from this applied level.
            int mireds = test[0];
            indicate(0x11, 10, mireds & 255, mireds >>> 8, 5, 0);
            equal("temperature attribute", stackAttribute(0x300, 7, 2), test[1]);
            equal("temperature mode", stackAttribute(0x300, 8, 1), 2);
            near("internal white temperature", read(LIGHT + 4, 2), test[2], 1);
        }
    }

    private void startAtTemperature326() throws Exception {
        bootColorProfile("cw", 1);
        indicate(1, 10, 0x46, 1, 5, 0);
        response(0x0b, 10, 0);
        equal("starting temperature", stackAttribute(0x300, 7, 2), 326);
    }

    private void temperatureMotion(int command, int[] payload, int target, int tenths, int... path)
            throws Exception {
        startAtTemperature326();
        int message = prepareIndication(2, 0x1234, 1, command, payload);
        callUntil(0x3f754, path[0], message);
        for (int i = 1; i < path.length; i++) resumeUntil(path[i]);
        resumeUntil(0xf754);
        equal("temperature setter target", reg("r1"), target);
        equal("temperature setter duration", reg("r2"), tenths);
        resumeUntil(RETURN);
        response(0x0b, command, 0);
        equal("temperature reported by endpoint", stackAttribute(0x300, 7, 2), target);
        equal("engine duration", read(TRANSITION, 2), tenths);
    }

    private void boundedTemperatureCommands() throws Exception {
        // Move rate is in mireds per second. Step carries a duration in tenths.
        temperatureMotion(0x4b, new int[]{1,25,0,200,0,0x90,1}, 400, 29,
                0x1118e, 0x11b3e, 0x1120a, 0x11220);
        temperatureMotion(0x4b, new int[]{3,25,0,200,0,0x90,1}, 200, 50,
                0x1118e, 0x11af6, 0x1120a, 0x11220);
        temperatureMotion(0x4b, new int[]{3,0,0,0,0,0,0,1,1}, 153, 1,
                0x11a20, 0x1118e, 0x1120a, 0x11ae2, 0x11220);
        temperatureMotion(0x4c, new int[]{1,100,0,7,0,200,0,0x90,1}, 400, 7,
                0x110c0, 0x11b72, 0x11152);
        temperatureMotion(0x4c, new int[]{3,25,0,7,0,200,0,0x90,1}, 301, 7,
                0x110c0, 0x1114e, 0x11152);
        temperatureMotion(0x4c, new int[]{3,200,0,7,0,200,0,0x90,1,1,1}, 200, 7,
                0x11a4a, 0x110c0, 0x11152);
    }

    private void temperatureWhileOff(int command, int[] arguments, int optionsBranch, int gate,
            int expectedTarget, boolean execute) throws Exception {
        startAtTemperature326();
        write(LIGHT, 1, 0);
        int[] payload = java.util.Arrays.copyOf(arguments, arguments.length + 2);
        payload[arguments.length] = 1;
        payload[arguments.length + 1] = execute ? 1 : 0;
        int msg = prepareIndication(2, 0x1234, 1, command, payload);
        callUntil(0x3f754, optionsBranch, msg);
        resumeUntil(gate);
        equal("ExecuteIfOff mask", reg("r1"), 1);
        equal("ExecuteIfOff override", reg("r2"), execute ? 1 : 0);
        resumeUntil(execute ? 0xf754 : 0x11048);
        resumeUntil(RETURN);
        response(0x0b, command, 0);
        equal("temperature while Off", stackAttribute(0x0300, 7, 2), execute ? expectedTarget : 326);
        equal("changing temperature leaves switch off", read(LIGHT, 1), 0);
    }

    private void stopTemperatureMotion() throws Exception {
        startAtTemperature326();
        for (int ms = 1; ms <= 1001; ms += 5) serviceTimers(ms);
        int start = read(CONFIG + 0x22, 2);
        indicate(1, 0x4b, 3, 25, 0, 200, 0, 0x90, 1);
        response(0x0b, 0x4b, 0);
        int target = read(LIGHT + 4, 2);
        for (int ms = 1006; ms <= 1601; ms += 5) serviceTimers(ms);
        int reached = read(CONFIG + 0x22, 2);
        if (reached <= start || reached >= target)
            throw new IllegalStateException("expected intermediate temperature " + start + "/" + reached + "/" + target);
        int msg = prepareIndication(2, 0x1234, 1, 0x4b, 0, 0, 0, 0, 0, 0, 0);
        callUntil(0x3f754, 0x11c3e, msg);
        resumeUntil(0x174cc);
        resumeUntil(RETURN);
        response(0x0b, 0x4b, 0);
        equal("Stop captures applied temperature", read(LIGHT + 4, 2), reached);
        for (int ms = 1606; ms <= 2201; ms += 5) {
            serviceTimers(ms);
            equal("temperature holds after Stop", read(CONFIG + 0x22, 2), reached);
        }
    }

    private void encodingHelpers() throws Exception {
        for (String digits : new String[]{"", "0", "255", "256", "65535", "65536", "16777215", "16777216"}) {
            cpu.writeMemory(toAddr(BUFFER), (digits + "\0").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            int value = digits.isEmpty() ? 0 : Integer.parseInt(digits);
            int width = value <= 255 ? 1 : value <= 65535 ? 2 : value <= 16777215 ? 3 : 4;
            equal("profile number width", call(0x1ee04, BUFFER, digits.length(), BUFFER + 20), width);
            equal("profile number", read(BUFFER + 20, 4), value);
        }
        for (char ch : "0123456789abcdefABCDEF?".toCharArray())
            equal("effect hex digit", call(0x1ee90, ch), Math.max(0, Character.digit(ch, 16)));
        equal("packed byte", call(0x1eed0, 11, 12), 0xbc);
        equal("packed field", call(0x1eee4, 1, 9, 10, 15), 0x19af);
    }

    private void levelConversions() throws Exception {
        call(0x1f0c8, 1000, 0, 0, BUFFER, BUFFER + 2);
        int redX = read(BUFFER, 2), redY = read(BUFFER + 2, 2);
        near("red x", redX, 45874, 2);
        near("red y", redY, 19660, 2);
        for (int level : new int[]{0, 100, 800, 1000}) {
            equal("red coordinate converted", call(0x1f158, redX, redY, level,
                    BUFFER + 8, BUFFER + 10, BUFFER + 12), 1);
            near("red level", read(BUFFER + 8, 2), level, 1);
            equal("green level", read(BUFFER + 10, 2), 0);
            equal("blue level", read(BUFFER + 12, 2), 0);
        }
        write(BUFFER + 8, 2, 123);
        equal("invalid xy", call(0x1f158, 0, 0, 1000, BUFFER + 8, BUFFER + 10, BUFFER + 12), 0);
        equal("red retained", read(BUFFER + 8, 2), 123);
    }

    private void sceneTemperature() throws Exception {
        for (int[] test : new int[][]{{39321,500}, {31457,454}, {23265,222},
                                      {19700,153}, {19600,125}, {13107,125}}) {
            for (int y : new int[]{5000, 25000}) {
                call(0x1d024, test[0], y, 200, BUFFER);
                near("scene temperature at x " + test[0], read(BUFFER, 2), test[1], 1);
            }
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            command();
            levelConversions();
            sceneTemperature();
            hsvState();
            offStateColorCommands();
            signedSteps();
            xyStepWhileOff(0, 7, true, false);
            xyStepWhileOff(1, 7, true, true);
            xyStepWhileOff(0, 0x0101, false, true);
            xyStepWhileOff(1, 1, false, false);
            hueAndSaturation();
            hueSequenceWindow();
            hueArc(150, 0, 213, 0);
            hueArc(150, 1, 213, 1);
            hueArc(200, 0, 283, 1);
            stepAcrossHueBoundary(245, 1, 16);
            stepAcrossHueBoundary(4, 3, 233);
            continuousHue(1, 10, 10);
            continuousHue(3, 100, 260);
            whiteColorRequests();
            temperatureCommand();
            boundedTemperatureCommands();
            for (boolean execute : new boolean[]{false, true}) {
                temperatureWhileOff(0x0a, new int[]{200,0,7,0}, 0x11a76, 0x11064, 200, execute);
                temperatureWhileOff(0x4b, new int[]{1,25,0,200,0,0x90,1}, 0x11a20, 0x1118e, 400, execute);
                temperatureWhileOff(0x4c, new int[]{3,25,0,7,0,200,0,0x90,1}, 0x11a4a, 0x110c0, 301, execute);
            }
            stopTemperatureMotion();
            encodingHelpers();
            println("PASS factory XY command and scene temperature");
        } finally { cpu.dispose(); }
    }
}
