// Replay factory Touchlink scan timing and its interaction with the commissioning poll.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZTouchlinkScan extends C01ZNetworkFlashFixture {
    private static final int ZLL = 0x8433dc, NET = 0x847ef4;
    private static final int CLOCK = 0x800740, ACTIVE = 0x845104, RECORD = 0x845250;

    private void resetFixture() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        startup("c", 0);
        call(0x32618);
        call(0x480e0); // Stock commissioning defaults, including channel masks.
        write(0x847e46, 1, 18);
        write(ZLL + 16, 4, 0x12345678); // Keep transaction bytes deterministic.
    }
    private void networkDefaults() throws Exception {
        resetFixture();
        int options = read(0x246ac, 4), network = read(0x48160, 4);
        for (int profileFlag : new int[]{0, 1}) {
            call(0x24698, profileFlag);
            equal("commissioning profile option stored", read(options + 0x1d, 1), profileFlag);
            write(network + 0xbc, 1, 0x55);
            callUntil(0x480e0, 0x246a4);
            resumeUntil(0x48148);
            equal("profile flag read during default setup", reg("r0"), profileFlag);
            if (profileFlag == 0) {
                resumeUntil(0x25174);
                resumeUntil(0x48152);
                equal("factory secondary default check", reg("r0"), 1);
            }
            resumeUntil(RETURN);
            equal("default primary mask", read(network + 0x90, 4), 0x02108800);
            equal("default secondary mask", read(network + 0x94, 4), 0x05ef7000);
            equal("alternate field remains zero", read(network + 0xbc, 1), 0);
            equal("scan duration exponent", read(network + 0xb9, 1), 3);
        }
    }

    private void discoveryChannel(int channel, int expectedMask) throws Exception {
        resetFixture();
        int state = read(0x364f8, 4) + 0x33;
        int initialFlags = read(state, 1);
        int duration = 3;
        if (channel >= 0) {
            write(ZLL + 0x48, 1, 0);
            call(0x3b6c0, channel);
            equal("first indication sets the pending bit", read(ZLL + 0x48, 1), 4);
            equal("first indication posts no discovery", call(0x32a74, 3, BUFFER), 0);
            callUntil(0x3b6c0, 0x2db94, channel);
            equal("follow-up channel mask", reg("r0"), expectedMask);
            resumeUntil(0x364a0);
        } else {
            // Exercise the zero-mask wrapper directly with a nondefault primary mask.
            int value = BUFFER + 32, size = value + 8;
            equal("read primary channel mask", call(0x48044, 0x60, value, size), 0);
            equal("default primary mask through attribute", read(value, 4), 0x02108800);
            equal("primary mask width", read(size, 1), 4);
            equal("read secondary channel mask", call(0x48044, 0x61, value, size), 0);
            equal("default secondary mask through attribute", read(value, 4), 0x05ef7000);
            write(value, 4, expectedMask);
            call(0x48018, 0x60, value);
            duration = 4;
            write(value, 1, duration);
            call(0x48018, 0x6c, value);
            equal("read configured duration", call(0x48044, 0x6c, value + 1, size), 0);
            equal("duration width", read(size, 1), 1);
            equal("duration returned", read(value + 1, 1), duration);
            equal("unknown configuration ID", call(0x48044, 0x71, value, size), 9);
            callUntil(0x2db94, 0x364a0, 0);
        }
        equal("requested mask retained", read(ZLL + 0x18, 4), channel < 0 ? 0 : expectedMask);
        equal("effective mask", read(reg("r0"), 4), expectedMask);
        equal("requested scan duration", read(reg("r0") + 4, 1), duration);
        equal("Touchlink discovery selector", reg("r1"), 12);
        resumeUntil(RETURN);
        equal("discovery selector and preserved low bits", read(state, 1), 0xc0 | (initialFlags & 15));
        callUntil(0x4f5e8, 0x51bb8);
        int request = reg("r0");
        equal("NWK discovery primitive", read(request + 0xc0, 1), 0x73);
        resumeUntil(RETURN);
        callUntil(0x45528, 0x46d68);
        equal("MAC receives the NWK buffer", reg("r0"), request);
        equal("mask delivered to MAC", read(request, 4), expectedMask);
        equal("active scan", read(request + 4, 1), 1);
        equal("MAC scan duration", read(request + 5, 1), duration);
    }

    private void targetWindow() throws Exception {
        resetFixture();
        callUntil(0x109f4, 0x235d8);
        equal("poll policy enabled at startup", reg("r0"), 1);
        equal("startup poll delay", reg("r1"), 6500);
        resumeUntil(0x10a06);
        int event = BUFFER, indication = BUFFER + 64;
        write(event + 4, 4, indication);
        write(event + 12, 1, 0xfe); // Unknown command: no command-specific action.
        for (int gate = 0; gate <= 1; gate++) {
            call(0x26370, gate);
            equal("target receive flag", call(0x26380), gate);
            for (int window = 0; window <= 1; window++) {
                write(NET + 9, 1, window);
                for (int policy = 0; policy <= 1; policy++) {
                    call(0x235d8, policy, 6500);
                    call(0x20acc, 2);
                    call(0x3bc0c, event);
                    equal("poll armed only when all three gates are active",
                          read(ACTIVE + 2, 1), gate & window & policy);
                    if ((gate & window & policy) == 1) {
                        equal("poll delay", read(RECORD + 20, 4), 6500);
                        write(CLOCK, 4, 120 * 16000);
                        call(0x3bc0c, event);
                        equal("second indication moves poll deadline", read(RECORD + 20, 4), 6620);
                    }
                }
            }
        }
        equal("elapsed across millisecond counter rollover", call(0x2f4, 0xfffffffe, 1), 2);
        equal("elapsed without rollover", call(0x2f4, 9, 12), 3);
    }
    private void registerTouchlink() throws Exception {
        resetFixture();
        call(0x1fc3c);
        write(0x847ddd, 1, 1);
        call(0x36818);
        callUntil(0x2510c, 0x36060);
        equal("Touchlink endpoint", reg("r0"), 1);
        resumeUntil(0x3c778);
        int selector = reg("r0"), value = reg("r1");
        resumeUntil(0x3c7ac);
        equal("registered selector", read(ZLL + 0x47, 1), selector);
        equal("registered word", read(read(0x3c79c, 4) + 0x44, 4), value);
        resumeUntil(0x3c518);
        resumeUntil(0x36e48);
        equal("leave callback table", read(reg("r0"), 4), 0x3b681);
        resumeUntil(0x33170);
        int hooks = reg("r0");
        equal("Touchlink channel selection hook", read(hooks, 4), 0x3b465);
        equal("second commissioning hook", read(hooks + 4, 4), 0x31311);
        resumeUntil(0x3c914);
        int installed = read(0x331a0, 4);
        equal("installed channel selection hook", read(installed, 4), read(hooks, 4));
        equal("installed second hook", read(installed + 4, 4), read(hooks + 4, 4));
        equal("saved leave table", read(read(0x36e50, 4), 4), read(0x3c604, 4));
        equal("registered cluster", reg("r1"), 0x1000);
        equal("registered handler", read(reg("sp"), 4), 0x3bc0d);
        resumeUntil(RETURN);
        equal("finish callback", read(read(0x8483d4, 4), 4), 0x471d1);
        write(0x847e46, 1, 18);
    }
    private void discoveryResult(int expected, int... channels) throws Exception {
        registerTouchlink();
        int request = call(0x14c8), network = read(0x4e834, 4);
        write(request + 1, 1, 1); // MAC active-scan confirmation.
        write(network + 0x33, 1, 0xc0); // Touchlink discovery selector.
        write(ZLL + 0x18, 4, (1 << 11) | (1 << 15) | (1 << 20));
        int rows = read(0x548b8, 4);
        write(read(0x548a4, 4) + 0xb0, 1, channels.length);
        for (int i = 0; i < channels.length; i++) {
            write(rows + 28 * i + 0x15, 1, channels[i]);
            write(rows + 28 * i + 0x12, 2, 0x1234 + i);
        }
        equal("MAC scan confirmation queued", call(0x32c14, 1, 0x56, request), 0);
        callUntil(0x4f5e8, 0x4e79c);
        equal("network dispatcher supplied MAC confirmation", reg("r0"), request);
        resumeUntil(0x4e840);
        equal("stock scan-result hook", reg("r3"), 0x3b465);
        resumeUntil(0x3b464);
        resumeUntil(0x54744);
        equal("least occupied eligible channel", read(ZLL + 0x44, 1), expected);
        resumeUntil(0x4e7fe);
        resumeUntil(RETURN);
        equal("confirmation packet released", read(request + 0xc3, 1) & 1, 0);
    }

    private void beginScan() throws Exception {
        registerTouchlink();
        callUntil(0x3c610, 0x36208);
        equal("scan preparation hook argument", reg("r0"), 0);
        equal("scan preparation hook returns immediately", read(0x36208, 2), 0x0770);
        resumeUntil(0x3a88c);
        equal("transaction active", read(ZLL + 0x42, 1), 1);
        resumeUntil(RETURN);
        int scan = read(ZLL + 12, 4), timeout = read(ZLL + 8, 4);
        equal("scan callback", read(scan, 4), 0x3a1f1);
        equal("first scan after five milliseconds", read(scan + 8, 4), 5000 * 16);
        equal("timeout callback", read(timeout, 4), 0x3c501);
        equal("eight second timeout", read(timeout + 8, 4), 8000000 * 16);
    }

    private void configuredWindow() throws Exception {
        resetFixture();
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(read(0xdf64, 4), 1, 0);
        write(read(0x1dfa8, 4), 1, 1);
        write(read(0x1dfac, 4) + 0x2e, 1, 3);
        callUntil(0xdf34, 0x2390c);
        equal("three-minute window request", reg("r0"), 180000);
        resumeUntil(0x234f0);
        equal("configured window in seconds", read(read(0xdf68, 4), 2), 180);
        equal("window request hook returns immediately", read(0x234f0, 2), 0x0770);
        resumeUntil(RETURN);
    }

    private void windowExpiry() throws Exception {
        resetFixture();
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(0x847ddd, 1, 1);
        equal("open steering window", call(0x238a4, 0, 12000), 1);
        equal("window duration", read(NET + 20, 4), 12000);
        equal("window active", read(NET + 9, 1), 1);
        equal("steering status", read(NET + 14, 1), 3);
        equal("repeated open ignored", call(0x238a4, 0, 500), 0);
        equal("original window retained", read(NET + 20, 4), 12000);
        write(CLOCK, 4, 12000 * 16000);
        callUntil(0x23c84, 0x23360);
        resumeUntil(RETURN);
        equal("expired window closed", read(NET + 9, 1), 0);
        equal("expiry status", read(NET + 14, 1), 4);
        int reboot = read(0x11c4, 4);
        int conditions = read(0x233b4, 4), options = read(0x233b8, 4);
        for (int mode = 0; mode < 5; mode++) {
            write(conditions + 22, 1, mode == 2 ? 0 : 1);
            write(options + 1, 1, mode == 3 ? 1 : 2);
            write(reboot, 1, 0);
            if (mode == 1 || mode == 2) {
                write(BUFFER, 2, mode == 1 ? 0xffff : 0x2345);
                call(0x23308, BUFFER);
            }
            if (mode == 4) {
                equal("open window for saved-network test", call(0x238a4, 0, 500), 1);
                write(CLOCK, 4, 12500 * 16000);
                callUntil(0x23c84, 0x23360);
                resumeUntil(0x2333c);
                resumeUntil(0x11bc);
                resumeUntil(RETURN); // Emulator records the reset request without resetting the CPU.
            } else {
                call(0x23360);
            }
            equal("reboot register", read(reboot, 1), mode == 4 ? 0x20 : 0);
            equal("recovery poll", read(ACTIVE + 2, 1), mode == 4 ? 1 : 0);
        }
        equal("recovery poll after 100 ms", read(RECORD + 20, 4), 12600);
    }
    private void targetScanReply() throws Exception {
        registerTouchlink();
        call(0x26370, 1);
        write(NET + 9, 1, 1);
        call(0x235d8, 1, 6500);
        int event = BUFFER, indication = BUFFER + 64, request = BUFFER + 128;
        int threshold = read(ZLL + 0x45, 1);
        if (threshold < 1) throw new IllegalStateException("uninitialized scan threshold");
        write(event + 4, 4, indication);
        write(event + 11, 1, 0x37);
        write(event + 12, 1, 0);
        write(event + 13, 4, request);
        write(request, 4, 0x33445566);
        write(indication + 32, 1, threshold - 1);
        outboundFrame = null;
        callUntil(0x3bc0c, 0x3bca4, event);
        int scanResult = reg("r7");
        resumeUntil(RETURN);
        equal("scan handler returned its status", reg("r0"), scanResult);
        equal("scan handler restored the stack", reg("sp"), STACK);
        if (outboundFrame != null) throw new IllegalStateException("response below threshold");
        equal("weak scan still arms commissioning poll", read(ACTIVE + 2, 1), 1);
        write(indication + 32, 1, threshold);
        callUntil(0x3bc0c, 0x3a980, event);
        resumeUntil(0x3ac80);
        equal("scan response cluster", outboundCluster, 0x1000);
        equal("scan response command", outboundFrame[2] & 255, 1);
        equal("echoed scan sequence", outboundFrame[1] & 255, 0x37);
        for (int i = 0; i < 4; i++)
            equal("echoed transaction ID", outboundFrame[3 + i] & 255, read(request + i, 1));
        equal("scan indication status", reg("r0"), 7);
        equal("registered scan indication callback", reg("r3"), 0x471d1);
        resumeUntil(0x471d0);
        resumeUntil(RETURN);
    }
    private static final int EVENT = BUFFER, INDICATION = BUFFER + 64, PAYLOAD = BUFFER + 128;

    private void touchlinkEvent(int command, boolean reply) {
        write(EVENT + 4, 4, INDICATION);
        write(EVENT + 8, 1, reply ? 8 : 0);
        write(EVENT + 11, 1, 0x37);
        write(EVENT + 12, 1, command);
        write(EVENT + 13, 4, PAYLOAD);
    }

    private int frameValue(int offset, int width) {
        int result = 0;
        for (int i = 0; i < width; i++) result |= (outboundFrame[offset + i] & 255) << (i * 8);
        return result;
    }

    private void deviceInformation() throws Exception {
        registerTouchlink();
        call(0x26370, 1);
        write(NET + 9, 1, 1);
        write(0x847e0c, 4, 0x23456789); // Synthetic address returned by the fixture.
        write(0x847e10, 4, 0x02001234);
        write(ZLL + 16, 4, 0x12345678);
        touchlinkEvent(2, false);
        write(PAYLOAD, 4, 0x12345678);
        int interoperability = read(0x3a744, 4);
        for (int mode : new int[]{0, 1}) {
            write(interoperability, 1, mode);
            for (int start : new int[]{0, 1, 2}) {
                write(PAYLOAD + 4, 1, start);
                callUntil(0x3bc0c, 0x3a550, EVENT);
                equal("requested device record index", reg("r1"), start);
                resumeUntil(RETURN);
                equal("Device Information Response cluster", outboundCluster, 0x1000);
                equal("Device Information Response command", frameValue(2, 1), 3);
                equal("device info transaction", frameValue(3, 4), 0x12345678);
                equal("matching endpoint count", frameValue(7, 1), 1);
                equal("device page start", frameValue(8, 1), start);
                equal("records on page", frameValue(9, 1), start == 0 ? 1 : 0);
                equal("device page length", outboundFrame.length, start == 0 ? 26 : 10);
                if (start == 0) {
                    equal("IEEE low", frameValue(10, 4), 0x23456789);
                    equal("IEEE high", frameValue(14, 4), 0x02001234);
                    equal("light endpoint", frameValue(18, 1), 1);
                    equal("advertised profile", frameValue(19, 2), mode == 0 ? 0xc05e : 0x0104);
                    equal("profile-specific light device", frameValue(21, 2), mode == 0 ? 0x0100 : 0x0101);
                    equal("group count and sort", frameValue(24, 2), 0);
                }
            }
        }
    }

    private void interPanReceive(int cluster, int mode, int expectedEndpoint) throws Exception {
        registerTouchlink();
        // Isolate the incoming frame from jobs already queued by commissioning startup.
        for (int i = 0; call(0x32a74, 0, BUFFER) != 0; i++)
            if (i >= 32) throw new IllegalStateException("startup queue did not drain");
        int p = call(0x14c8), frame = p + 0x50;
        write(p + 4, 4, frame);
        write(p + 0x10, 2, 0x3214); // Source PAN at the MAC indication boundary.
        write(p + 0x12, 2, 0xffff);
        write(p + 0x14, 4, 0x01234567);
        write(p + 0x18, 4, 0x02345678);
        write(p + 0x1c, 1, mode);
        int zclLength = cluster == 0x0003 ? 3 : 8;
        write(p + 0x1d, 1, 7 + zclLength);
        write(p + 0x26, 1, 2);
        write(p + 0x1e, 2, 0xffff);
        write(frame, 2, 0x000b);
        write(frame + 2, 1, 3);
        write(frame + 3, 2, cluster);
        write(frame + 5, 2, 0xc05e);
        write(frame + 7, 1, 0x11);
        write(frame + 8, 1, 0x37);
        write(frame + 9, 1, cluster == 0x0003 ? 1 : 2);
        write(frame + 10, 4, 0x12345678);
        write(frame + 14, 1, 0);
        callUntil(0x5142c, 0x50ce8, p);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x4a1b0);
        equal("inter-PAN deferred buffer", reg("r0"), p);
        resumeUntil(RETURN);
        equal("incoming source PAN cached", read(0x847a26, 2), 0x3214);
        int queued = call(0x32a74, 0, BUFFER);
        if (expectedEndpoint == 0) {
            equal("unregistered cluster yields no delivery", queued, 0);
            equal("unmatched buffer released", read(p + 0xc3, 1) & 1, 0);
            return;
        }
        if (queued == 0) throw new IllegalStateException("missing endpoint for cluster " + cluster);
        equal("endpoint delivery callback", read(BUFFER, 4), 0x49395);
        equal("original indication retained", read(BUFFER + 4, 4), p);
        equal("selected endpoint", read(p + 1, 1), expectedEndpoint);
        equal("source address mode", read(p + 4, 1), mode);
        equal("source address", read(p + 0x14, mode == 3 ? 4 : 2),
              mode == 3 ? 0x01234567 : 0x4567);
        if (mode == 3) equal("source address high word", read(p + 0x18, 4), 0x02345678);
        equal("indication profile", read(p + 6, 2), 0xc05e);
        equal("indication cluster", read(p + 8, 2), cluster);
        equal("remaining ZCL bytes", read(p + 10, 2), zclLength);
        equal("ZCL payload pointer", read(p + 12, 4), frame + 7);
    }

    private void interPanTransmit() throws Exception {
        registerTouchlink();
        int tx = BUFFER + 0x100, cachedPan = 0x3214;
        write(0x847a26, 2, cachedPan);
        for (int trial = 0; trial < 4; trial++) {
            int mode = trial < 2 ? 3 : 2;
            boolean useCachedPan = trial % 2 == 0;
            if (useCachedPan) write(0x847831, 1, 1);
            int request = call(0x14c8), frame = request + 0x60;
            write(tx + 8, 4, request);
            write(tx + 0x12, 1, 8); // APS inter-PAN option.
            write(request, 4, 0x01234567);
            write(request + 4, 4, 0x02345678);
            write(request + 0xb, 1, mode);
            write(request + 0xf, 1, 0x41);
            write(request + 0x10, 4, frame);
            write(request + 0x14, 1, 8);
            write(frame, 1, 3);
            write(frame + 1, 2, 0x1000);
            write(frame + 3, 2, 0xc05e);
            write(frame + 5, 1, 0x11);
            write(frame + 6, 1, 0x37);
            write(frame + 7, 1, 0x42);
            callUntil(0x4a040, 0x50c04, tx);
            int copy = reg("r0");
            if (copy == request) throw new IllegalStateException("APS reused original TX buffer");
            resumeUntil(0x45fac);
            equal("MAC receives owned buffer", reg("r0"), copy);
            equal("MAC uses extended source", read(copy + 8, 1), 3);
            equal("one-shot destination PAN", read(copy + 9, 2), useCachedPan ? cachedPan : 0xffff);
            equal("cached PAN consumed", read(0x847831, 1), 0);
            equal("destination mode", read(copy + 0x13, 1), mode);
            equal("destination address", read(copy + 0xb, mode == 3 ? 4 : 2),
                  mode == 3 ? 0x01234567 : 0xffff);
            equal("MAC ACK requested for extended peer", read(copy + 0x1a, 1) & 1, mode == 3 ? 1 : 0);
            equal("confirm handle retained", read(copy + 0x19, 1), 0x41);
            int data = read(copy + 0x15, 4);
            equal("NWK stub length plus APS", read(copy + 0x14, 1), 10);
            equal("NWK stub prefix", read(data, 2), 0x000b);
            for (int i = 0; i < 8; i++) equal("APS bytes unchanged", read(data + 2 + i, 1), read(frame + i, 1));
            call(0x32698, copy);
            call(0x32698, request);
        }
    }

    private void registeredEndpointList() throws Exception {
        registerTouchlink();
        call(0x26370, 1);
        write(NET + 9, 1, 1);
        write(0x847e66, 2, 0x2345);
        touchlinkEvent(0x42, false);
        write(PAYLOAD, 1, 0);
        call(0x3bc0c, EVENT);
        equal("Get Endpoint List cluster", outboundCluster, 0x1000);
        equal("Get Endpoint List response", frameValue(2, 1), 0x42);
        equal("registered endpoint total", frameValue(3, 1), 2);
        equal("start index", frameValue(4, 1), 0);
        equal("endpoint record count", frameValue(5, 1), 2);
        for (int i = 0; i < 2; i++) {
            int row = 6 + i * 8;
            equal("endpoint network address", frameValue(row, 2), 0x2345);
            equal("endpoint id", frameValue(row + 2, 1), i == 0 ? 1 : 242);
            equal("endpoint profile", frameValue(row + 3, 2), i == 0 ? 0x0104 : 0xa1e0);
            equal("endpoint device", frameValue(row + 5, 2), i == 0 ? 0x0101 : 0x0061);
        }
        for (int start : new int[]{1, 2, 3}) {
            write(PAYLOAD, 1, start);
            outboundFrame = null;
            call(0x3bc0c, EVENT);
            equal("endpoint total across pages", frameValue(3, 1), 2);
            equal("endpoint page start", frameValue(4, 1), start == 1 ? 1 : 0);
            equal("endpoint page record count", frameValue(5, 1), start == 1 ? 1 : 0);
            if (start == 1) equal("second endpoint alone", frameValue(8, 1), 242);
        }
    }

    private void expectGroupPage(int start, int... groups) throws Exception {
        touchlinkEvent(0x41, false);
        write(PAYLOAD, 1, start);
        outboundFrame = null;
        callUntil(0x3bc0c, 0x3b8cc, EVENT);
        equal("group page argument", reg("r0"), start);
        resumeUntil(RETURN);
        equal("group page cluster", outboundCluster, 0x1000);
        equal("group page response command", frameValue(2, 1), 0x41);
        equal("group page total", frameValue(3, 1), groups.length);
        equal("group page start", frameValue(4, 1), start < groups.length ? start : 0);
        equal("group page record count", frameValue(5, 1), Math.max(groups.length - start, 0));
        for (int i = start; i < groups.length; i++) {
            int row = 6 + (i - start) * 3;
            equal("group ID", frameValue(row, 2), groups[i]);
            equal("group type", frameValue(row + 2, 1), 0);
        }
    }

    private void groupPages() throws Exception {
        registerTouchlink();
        callUntil(0x4bf80, 0x4b344);
        call(0x26370, 1);
        write(NET + 9, 1, 1);
        expectGroupPage(0);
        int[] groups = {0x3456, 0x1234, 0x5678};
        int request = BUFFER + 192;
        for (int group : groups) {
            write(request, 2, group);
            write(request + 2, 1, 1);
            equal("APS group added", call(0x486b0, request), 0);
        }
        write(request, 2, groups[1]);
        write(request + 2, 1, 242);
        equal("second endpoint on existing group", call(0x486b0, request), 0);
        for (int start : new int[]{0, 1, 2, 3, 4}) expectGroupPage(start, groups);
    }

    private void localInformationSenders() throws Exception {
        registerTouchlink();
        write(ZLL + 0x1f, 1, 254);
        for (int command : new int[]{0x41, 0x42}) {
            int sender = command == 0x41 ? 0x3b9a8 : 0x3b9e4;
            call(sender, INDICATION, 0x103);
            equal("list request cluster", outboundCluster, 0x1000);
            equal("client direction", frameValue(0, 1) & 8, 0);
            equal("list request sequence", frameValue(1, 1), command == 0x41 ? 254 : 255);
            equal("list request command", frameValue(2, 1), command);
            equal("list request length", outboundFrame.length, 4);
            equal("requested starting index", frameValue(3, 1), 3);
        }
        write(0x847e0c, 4, 0x89abcdef);
        write(0x847e10, 4, 0x02102030);
        write(0x847e66, 2, 0x2468);
        call(0x3ba24, INDICATION);
        equal("endpoint information cluster", outboundCluster, 0x1000);
        equal("endpoint information sequence wrapped", frameValue(1, 1), 0);
        equal("endpoint information command", frameValue(2, 1), 0x40);
        equal("endpoint information length", outboundFrame.length, 19);
        equal("local IEEE low", frameValue(3, 4), 0x89abcdef);
        equal("local IEEE high", frameValue(7, 4), 0x02102030);
        equal("local short address", frameValue(11, 2), 0x2468);
        equal("light endpoint", frameValue(13, 1), 1);
        equal("light profile", frameValue(14, 2), 0x0104);
        equal("light device", frameValue(16, 2), 0x0101);
        int first = call(0x36ab0);
        equal("device version", frameValue(18, 1), read(read(first + 8, 4) + 5, 1) & 15);
    }

    private void informationCallback() throws Exception {
        registerTouchlink();
        equal("registered information callback", read(read(0x8483d4, 4) + 4, 4), 0x471cd);
        call(0x26370, 1);
        write(NET + 9, 1, 1);
        write(ZLL + 0x42, 1, 0);
        for (int command : new int[]{0x40, 0x41, 0x42}) {
            touchlinkEvent(command, true);
            int width = command == 0x40 ? 16 : command == 0x41 ? 3 : 8;
            write(PAYLOAD, 1, 1);
            write(PAYLOAD + 1, 1, 0);
            write(PAYLOAD + 2, 1, 1);
            for (int i = 0; i < width; i++) write(PAYLOAD + 3 + i, 1, 0x30 + i);
            callUntil(0x3bc0c, 0x3c4fc, EVENT);
            equal("received information command", reg("r0"), command);
            equal("callback branch target", reg("r3"), 0x471cd);
            int event = reg("r1");
            if (command == 0x40) {
                for (int i = 0; i < width; i++)
                    equal("endpoint information byte", read(event + i, 1), read(PAYLOAD + i, 1));
            } else {
                equal("list count", read(event + 2, 1), 1);
                int records = read(event + 3, 4);
                for (int i = 0; i < width; i++)
                    equal("received list record byte", read(records + i, 1), 0x30 + i);
            }
            int returnTo = reg("lr") & ~1;
            resumeUntil(0x471cc);
            equal("registered hook contains a return", read(0x471cc, 2), 0x0770);
            resumeUntil(returnTo);
            resumeUntil(RETURN);
        }
    }

    private void scanCandidate(int peer, int rssi, int subdevices, boolean retained, int expectedPeer) throws Exception {
        int state = read(ZLL, 4);
        touchlinkEvent(1, true);
        write(INDICATION + 20, 4, peer);
        write(INDICATION + 24, 4, 0x02112233);
        write(INDICATION + 33, 1, rssi);
        write(PAYLOAD, 4, 0x12345678);
        write(PAYLOAD + 4, 1, 0); // Advertised RSSI correction.
        write(PAYLOAD + 7, 2, 1 << read(ZLL + 0x47, 1)); // Compatible fixture peer.
        write(PAYLOAD + 9, 4, peer);
        write(PAYLOAD + 22, 1, peer == 0x44556677 ? 20 : 15);
        write(PAYLOAD + 27, 1, subdevices);
        callUntil(0x3bc0c, 0x3a770, EVENT);
        equal("local RSSI passed to candidate selection", read(reg("r0") + 4, 1), rssi & 255);
        resumeUntil(0x263b0);
        equal("scan observation peer", read(reg("r0"), 4), peer);
        equal("scan record width", reg("r2"), 49);
        equal("candidate retained in discovery table", reg("r1") == state + 8 ? 1 : 0, retained ? 1 : 0);
        resumeUntil(RETURN);
        equal("one retained candidate", read(state + 4, 1), 1);
        equal("retained peer", read(state + 0x1c, 4), expectedPeer);
        equal("signed comparison field after delivery", read(state + 0x38, 1), 0);
    }

    private void pageSelection(int subdevices) throws Exception {
        beginScan();
        int state = read(ZLL, 4);
        int task = BUFFER + 224;
        scanCandidate(0x44556670, subdevices == 1 ? -75 : -50, subdevices, true, 0x44556670);
        scanCandidate(0x44556677, subdevices == 1 ? -50 : -75, subdevices, true, 0x44556677);
        scanCandidate(0x44556678, 0, subdevices, false, 0x44556677);
        callUntil(0x3a2f0, 0x263b4);
        equal("sweep uses retained candidate", reg("r0"), state + 8);
        resumeUntil(RETURN);
        equal("selected peer channel", read(ZLL + 0x1c, 1), 20);
        equal("radio retuned to selected peer", read(0x847e46, 1), 20);
        equal("selected peer response ID", read(ZLL + 0x14, 4), 0x44556677);
        int first = subdevices == 1 ? 0x3a390 : 0x3a15c;
        // Ignore unrelated tasks queued by registration; the stock dispatcher runs
        // one task per pump. Exercise the selected callback with its queued argument.
        for (int i = 0; i < 32; i++) {
            if (call(0x32a74, 0, task) == 0 || read(task, 4) == (first | 1)) break;
        }
        equal("continuation selected from subdevice count", read(task, 4), first | 1);
        if (subdevices == 1) {
            callUntil(first, 0x2da80, read(task + 4, 4));
            int wire = read(reg("sp"), 4);
            equal("single subdevice skips paging", read(wire + 2, 1), 6);
            equal("Identify duration in seconds", read(wire + 7, 2), 3);
            return;
        }
        call(first, read(task + 4, 4));
        touchlinkEvent(3, true);
        write(INDICATION + 20, 4, 0x44556677);
        equal("first device page request", frameValue(2, 1), 2);
        equal("first index", frameValue(7, 1), 0);
        write(PAYLOAD, 4, 0x12345678);
        write(PAYLOAD + 4, 1, 7);
        for (int start : new int[]{0, 5}) {
            write(PAYLOAD + 5, 1, start);
            write(PAYLOAD + 6, 1, start == 0 ? 5 : 2);
            callUntil(0x3bc0c, 0x3a748, EVENT);
            resumeUntil(RETURN);
            if (call(0x32a74, 0, task) == 0) throw new IllegalStateException("no device-info continuation");
            int callback = read(task, 4) & ~1;
            equal("information or identify continuation", callback, start == 0 ? 0x3a15c : 0x3a390);
            outboundFrame = null;
            callUntil(callback, 0x2da80, read(task + 4, 4));
            int wire = read(reg("sp"), 4);
            equal("next request command", read(wire + 2, 1), start == 0 ? 2 : 6);
            equal("transaction retained across pages", read(wire + 3, 4), 0x12345678);
            if (start == 0) {
                equal("next page starts after five records", read(wire + 7, 1), 5);
                resumeUntil(RETURN);
            } else {
                equal("Identify duration in seconds", read(wire + 7, 2), 3);
            }
        }
    }

    private void networkStartResult(boolean successful, int channel, boolean networkBusy) throws Exception {
        registerTouchlink();
        int result = call(0x310bc, 17);
        if (result == 0) throw new IllegalStateException("no local start result");
        write(result + 4, 1, successful ? 0 : 1);
        write(result + 14, 1, channel);
        write(0x847e5c, 4, 0x11223344);
        write(0x847e60, 4, 0x55667788);
        write(ZLL + 0x1d, 1, 4);
        write(0x847e9a, 1, 0xaf);
        write(0x847e9b, 1, 7);
        write(NET + 14, 1, 3);
        if (networkBusy) write(0x847ddf, 1, 0x10);
        // Enter the original timer registration with an already decoded local result.
        cpu.writeRegister("r5", result);
        callUntil(0x3bdfe, 0x2b3cc);
        equal("network start result timer", reg("r0"), 0x3b701);
        equal("retains the local result", reg("r1"), result);
        equal("three-second delay in microseconds", reg("r2"), 3000000);
        resumeUntil(0x3be08);
        int due = read(reg("r0") + 4, 4);
        write(CLOCK, 4, due - 1);
        call(0x2b53c);
        equal("application state before result deadline", read(NET + 14, 1), 3);
        write(CLOCK, 4, due);
        callUntil(0x2b53c, 0x3b700);
        equal("timer receives original result", reg("r0"), result);
        if (successful) {
            resumeUntil(0x30c68);
            resumeUntil(0x23c78);
            equal("cleared lower four mode flags", read(0x847e9a, 1), 0xa0);
            equal("cleared adjacent counter", read(0x847e9b, 1), 0);
            resumeUntil(0x372d4);
            equal("application state after success", read(NET + 14, 1), 6);
            equal("receive-when-idle setting restored", read(0x847e47, 1), 1);
            equal("join method", reg("r0"), 2);
            equal("single channel selected", reg("r1"), 1 << channel);
            resumeUntil(0x3b744);
            equal("local join submission result", reg("r0"), networkBusy ? 0x8b : 0);
        } else {
            resumeUntil(0x3bac0);
            equal("failed result ends commissioning", reg("r0"), 2);
        }
        resumeUntil(0x311b0);
        equal("release local result", reg("r0"), result);
        resumeUntil(RETURN);
        if (networkBusy) {
            equal("state six retained after busy rejection", read(NET + 14, 1), 6);
            equal("busy stack queues no join", call(0x32a74, 3, BUFFER), 0);
        } else if (successful) {
            if (call(0x32a74, 3, BUFFER) == 0) throw new IllegalStateException("missing join request");
            int request = read(BUFFER + 4, 4);
            equal("queued network join primitive", read(request + 0xc0, 1), 0x7d);
            equal("queued channel mask", read(request + 8, 4), 1 << channel);
            equal("queued join method", read(request + 12, 1), 2);
            call(0x32698, request);
        } else {
            equal("stored failure reason", read(ZLL + 0x43, 1), 2);
            equal("no join request on failure", call(0x32a74, 3, BUFFER), 0);
        }
    }

    private void completionTimer(boolean timeout) throws Exception {
        beginScan();
        int due;
        if (timeout) {
            // Enter the timer-install block with its original transaction context.
            call(0x3b634);
            cpu.writeRegister("r4", ZLL);
            callUntil(0x3b0b6, 0x3b0ce);
            int handle = read(ZLL + 12, 4);
            equal("start or join timeout callback", read(handle, 4), 0x3ac85);
            equal("five-second timeout", read(handle + 8, 4), 5000000 * 16);
            due = read(handle + 4, 4);
        } else {
            callUntil(0x3c406, 0x2b3cc);
            equal("both discovery timers cancelled", read(ZLL + 8, 4) | read(ZLL + 12, 4), 0);
            equal("deferred success callback", reg("r0"), 0x3b82d);
            int delayUs = reg("r2");
            equal("two-second success delay", delayUs, 2000000);
            resumeUntil(0x3c414);
            due = read(CLOCK, 4) + delayUs * 16;
        }
        write(CLOCK, 4, due);
        callUntil(0x2b53c, 0x3bc08);
        equal("registered commissioning callback", reg("r3"), 0x471d1);
        equal("completion callback status", reg("r0"), timeout ? 6 : 0);
        resumeUntil(RETURN);
        equal("stored completion status", read(ZLL + 0x43, 1), timeout ? 6 : 0);
        equal("commissioning idle", read(ZLL + 0x42, 1), 0);
        equal("released transaction", read(ZLL + 16, 4), 0);
        equal("cleared timer handles", read(ZLL + 8, 4) | read(ZLL + 12, 4), 0);
    }

    private void deferredCommissioningResult() throws Exception {
        resetFixture();
        callUntil(0x2db84, 0x3bac0, 0x103);
        equal("timer forwards the low byte of the result", reg("r0"), 3);
        int mode = read(0x2dc18, 4) + 0x1d;
        int selector = read(0x2dc1c, 4) + 0x29;
        for (int status : new int[]{0, 7}) {
            for (int m = 0; m < 4; m++) {
                for (int s = 0; s < 3; s++) {
                    write(mode, 1, 0xf0 | m);
                    write(selector, 1, s);
                    if (status != 0 || m == 2) {
                        callUntil(0x2dbdc, 0x3bac0, status);
                        equal("immediate finish reason", reg("r0"), status == 0 ? 0 : 1);
                    } else {
                        callUntil(0x2dbdc, 0x1618, status);
                        equal("posted continuation", reg("r0"), s == 1 ? 0x3adc9 : 0x3b3ad);
                        equal("continuation argument", reg("r1"), 0);
                    }
                }
            }
        }
    }

    private void leaveBeforeStartOrJoin() throws Exception {
        resetFixture();
        int flags = read(0x4f704, 4) + 0x31;
        write(ZLL + 4, 4, 0);
        equal("no pending leave continuation", call(0x3b680), 0);
        write(ZLL + 4, 4, BUFFER);
        write(ZLL + 8, 4, 0);
        write(flags, 1, read(flags, 1) & ~1);
        callUntil(0x3b334, 0x36478);
        int request = reg("r0");
        equal("local leave address low", read(request, 4), 0);
        equal("local leave address high", read(request + 4, 4), 0);
        equal("leave options", read(request + 8, 2), 0);
        write(flags, 1, read(flags, 1) | 1);
        for (int op = 0; op < 3; op++) {
            write(BUFFER + 0x39, 1, op);
            if (op < 2) {
                int continuation = op == 0 ? 0x3b164 : 0x3b21c;
                callUntil(0x3b334, continuation);
                callUntil(0x3b680, continuation);
            } else {
                equal("unknown operation ends the timer", call(0x3b334), -1);
                equal("leave confirmation consumed with context", call(0x3b680), 1);
            }
        }
    }

    private void applyNetworkParameters(boolean join, int type, int channel) throws Exception {
        resetFixture();
        int network = read(0x3b214, 4), device = read(0x3b218, 4);
        int shift = join ? 1 : 0;
        int descriptor = read(0x2da7c, 4);
        write(descriptor, 1, (read(descriptor, 1) & 0xf8) | type);
        write(ZLL + 4, 4, BUFFER);
        write(BUFFER + 4, 4, 0x11335577);
        write(BUFFER + 8, 4, 0x02224466);
        write(BUFFER + 0x1d, 1, 0x53);
        write(BUFFER + 0x1d + shift, 1, channel);
        write(BUFFER + 0x1e + shift, 2, 0x2345);
        write(BUFFER + 0x20 + shift, 2, 0x4567);
        for (int i = 0; i < 4; i++)
            write(BUFFER + 0x26 + shift + 2 * i, 2, 0x6123 + i);
        callUntil(join ? 0x3b21c : 0x3b164, 0x4539c);
        equal("channel passed to the MAC", reg("r0"), channel);
        boolean rejoin = join && type == 2;
        int target = rejoin ? 0x372d4 : !join || type == 1 ? 0x364fc : RETURN;
        resumeUntil(target);
        equal("stored channel", read(network + 0x46, 1), channel);
        for (int offset : new int[]{0x18, 0x64})
            equal("PAN ID", read(network + offset, 2), 0x2345);
        for (int offset : new int[]{0x1a, 0x66})
            equal("network address", read(network + offset, 2), 0x4567);
        for (int offset = 0; offset < 8; offset += 4) {
            equal("extended PAN", read(network + 0x5c + offset, 4), read(BUFFER + 4 + offset, 4));
            equal("device-object extended PAN", read(device + 4 + offset, 4), read(BUFFER + 4 + offset, 4));
        }
        for (int i = 0; i < 4; i++)
            equal("allocation range boundary", read(network + 0x88 + 2 * i, 2), 0x6123 + i);
        if (join) {
            equal("saved channel", read(ZLL + 0x44, 1), channel);
            equal("network update ID", read(network + 0x74, 1), 0x53);
        }
        if (rejoin) {
            equal("saved network rejoin method", reg("r0"), 2);
            equal("rejoin uses only selected channel", reg("r1"), 1 << channel);
        }
    }

    private void targetStartResponse(int status) throws Exception {
        registerTouchlink();
        outboundFrame = null;
        write(ZLL + 4, 4, 0);
        call(0x3aca4, status);
        write(ZLL + 4, 4, BUFFER);
        write(BUFFER, 4, 0);
        call(0x3aca4, status);
        if (outboundFrame != null) throw new IllegalStateException("reply without a pending start");

        write(BUFFER, 4, 0x12345678);
        write(BUFFER + 4, 4, 0x11223344);
        write(BUFFER + 8, 4, 0x55667788);
        write(BUFFER + 0x1d, 1, 20);
        write(BUFFER + 0x1e, 2, 0x4321);
        write(BUFFER + 0x38, 1, 0x91);
        write(0x847e74, 1, 0x25);
        callUntil(0x3aca4, 0x3ce38, status);
        equal("Touchlink commissioning cluster", reg("r2"), 0x1000);
        equal("network start response command", reg("r3"), 0x11);
        equal("response sequence", read(reg("sp") + 16, 4), 0x91);
        equal("start response bytes", read(reg("sp") + 20, 4), 17);
        int payload = read(reg("sp") + 24, 4);
        equal("active transaction", read(payload, 4), 0x12345678);
        equal("start status", read(payload + 4, 1), status);
        equal("extended PAN low", read(payload + 5, 4), 0x11223344);
        equal("extended PAN high", read(payload + 9, 4), 0x55667788);
        equal("network update ID", read(payload + 13, 1), 0x25);
        equal("logical channel", read(payload + 14, 1), 20);
        equal("short PAN ID", read(payload + 15, 2), 0x4321);
        if (status == 0) {
            resumeUntil(0x2b3cc);
            equal("network start continuation", reg("r0"), 0x3b335);
            equal("delay in microseconds", reg("r2"), 100000);
        } else {
            resumeUntil(0x3bac0);
            equal("network start failure", reg("r0"), 1);
        }
    }

    private void targetJoinResponse(int command, int channel) throws Exception {
        registerTouchlink();
        write(ZLL + 4, 4, BUFFER);
        write(BUFFER + 0x38, 1, 0x91);
        write(BUFFER + 0x1e, 1, channel);
        callUntil(0x3b750, 0x3ce38, command);
        equal("commissioning response cluster", reg("r2"), 0x1000);
        equal("router or end device response", reg("r3"), command + 1);
        equal("request sequence echoed", read(reg("sp") + 16, 4), 0x91);
        equal("response length", read(reg("sp") + 20, 4), 5);
        int payload = read(reg("sp") + 24, 4);
        equal("transaction echoed", read(payload, 4), 0x12345678);
        equal("response status", read(payload + 4, 1), channel == 0 ? 1 : 0);
        if (channel == 0) {
            resumeUntil(0x3bac0);
            equal("invalid channel finish reason", reg("r0"), 4);
        } else {
            resumeUntil(0x2dc28);
            equal("join-response hook returns immediately", read(0x2dc28, 2), 0x0770);
            resumeUntil(0x2b3cc);
            equal("start or join follows response", reg("r0"), 0x3b335);
            equal("delay in microseconds", reg("r2"), 100000);
        }
    }

    private void directJoinAtCompletion(int operation, int address, boolean full) throws Exception {
        resetFixture();
        write(ZLL + 4, 4, BUFFER);
        write(ZLL + 0x42, 1, 1);
        write(BUFFER + 0x39, 1, operation);
        write(BUFFER + 0x36, 2, address);
        write(BUFFER + 0x2e, 4, 0x11335577);
        write(BUFFER + 0x32, 4, 0x02224466);
        if (full) {
            int allocated = 0;
            while (call(0x14c8) != 0)
                if (++allocated > 256) throw new IllegalStateException("unexpected pool size");
        }
        boolean directJoin = operation == 0 && address != 0;
        if (directJoin) {
            callUntil(0x3b3ac, 0x36520);
            equal("peer address low", reg("r0"), 0x11335577);
            equal("peer address high", reg("r1"), 0x02224466);
            equal("assigned short address", reg("r2") & 0xffff, address);
            resumeUntil(0x3bac0);
        } else {
            callUntil(0x3b3ac, 0x3bac0);
        }
        equal("commissioning finish reason", reg("r0"), directJoin && full ? 1 : 0);
        equal("direct join primitive queued", call(0x32a74, 3, BUFFER + 120) != 0 ? 1 : 0,
              directJoin && !full ? 1 : 0);
        if (directJoin && !full)
            equal("direct join request", read(read(BUFFER + 124, 4) + 0xc0, 1), 0x80);
    }

    private void initiator() throws Exception {
        beginScan();
        int[] expected = {11,11,11,15,15,15,20,20,20,25,25,25,12,13,14,16,17,18,19,21,22,23,24,26};
        int total = 0, timer = read(ZLL + 12, 4), origin = read(CLOCK, 4);
        for (int i = 0; i < expected.length; i++) {
            int ch = expected[i];
            int state = read(ZLL, 4);
            int due = origin + (5000 + total) * 16;
            equal("scheduled scan deadline", read(timer + 4, 4), due);
            write(CLOCK, 4, due);
            callUntil(0x2b53c, 0x2b6f8);
            equal("timer dispatcher destination", reg("r3"), 0x3a1f1);
            resumeUntil(0x3a1f0);
            resumeUntil(0x3ce38);
            equal("requested radio channel", read(state + 6, 1), ch);
            equal("retuned channel", read(0x847e46, 1), ch);
            equal("scan table position", read(state + 7, 1), i + 1);
            equal("Touchlink cluster", reg("r2"), 0x1000);
            resumeUntil(0x26390);
            equal("APS cluster", outboundCluster, 0x1000);
            equal("ZCL scan request", outboundFrame[2] & 255, 0);
            equal("ZCL sequence", outboundFrame[1] & 255, i);
            equal("transaction low byte", outboundFrame[3] & 255, 0x78);
            equal("channel passed to dwell selector", reg("r0"), ch);
            resumeUntil(RETURN);
            int delay = read(timer + 8, 4) / 16;
            equal("dwell in microseconds", delay, i < 12 || ch == 19 ? 50000 : 25000);
            total += delay;
        }
        equal("sum of scan dwells", total, 925000);
        write(CLOCK, 4, origin + (5000 + total) * 16);
        callUntil(0x2b53c, 0x1618);
        equal("discovery continuation posted", reg("r0"), 0x3a2f1);
        resumeUntil(RETURN);
        equal("scan timer cleared", read(ZLL + 12, 4), 0);
        callUntil(0x3a2f0, 0x3bac0);
        equal("no target selected", reg("r0"), 2);
        resumeUntil(0x3bc08);
        equal("finish dispatcher", reg("r3"), 0x471d1);
        resumeUntil(0x471d0);
        resumeUntil(0x1618);
        equal("BDB continuation", reg("r0"), 0x30931);
        resumeUntil(RETURN);
        equal("no target finish reason", read(ZLL + 0x43, 1), 2);
        equal("channel restored", read(0x847e46, 1), 18);
        equal("discovery inactive", read(ZLL + 0x42, 1), 0);
        equal("timeout cancelled", read(ZLL + 8, 4), 0);

        beginScan();
        callUntil(0x3c500, 0x3bac0);
        equal("timeout finish reason", reg("r0"), 5);
        resumeUntil(RETURN);
        equal("timeout released scan", read(ZLL + 12, 4), 0);
        equal("timeout result", read(ZLL + 0x43, 1), 5);

        beginScan();
        callUntil(0x3c610, 0x3c768);
        equal("second start reports busy", reg("r0"), 9);
        equal("busy callback", reg("r3"), 0x471d1);
        resumeUntil(0x471d0);
        resumeUntil(RETURN);
        equal("original discovery still active", read(ZLL + 0x42, 1), 1);
        call(0x3a914);
        equal("discovery stop clears scan timer", read(ZLL + 12, 4), 0);
        equal("discovery stop clears timeout", read(ZLL + 8, 4), 0);
        equal("discovery stop releases context", read(ZLL, 4), 0);
    }
    @Override public void run() throws Exception {
        try {
            networkDefaults();
            discoveryResult(11);
            discoveryResult(15, 11, 11, 20, 26);
            discoveryResult(15, 11);
            targetStartResponse(0);
            targetStartResponse(1);
            deferredCommissioningResult();
            leaveBeforeStartOrJoin();
            applyNetworkParameters(false, 1, 11);
            applyNetworkParameters(true, 0, 18);
            applyNetworkParameters(true, 1, 20);
            applyNetworkParameters(true, 2, 26);
            for (int command : new int[]{0x12, 0x14}) {
                targetJoinResponse(command, 0);
                targetJoinResponse(command, 20);
            }
            directJoinAtCompletion(0, 0x4321, false);
            directJoinAtCompletion(0, 0x4321, true);
            directJoinAtCompletion(1, 0x4321, false);
            directJoinAtCompletion(0, 0, false);
            for (int channel : new int[]{11, 18, 26}) discoveryChannel(channel, 1 << channel);
            discoveryChannel(0, 0x02108800);
            discoveryChannel(-1, 1 << 20);
            targetWindow();
            targetScanReply();
            deviceInformation();
            registeredEndpointList();
            groupPages();
            localInformationSenders();
            informationCallback();
            interPanReceive(0x1000, 3, 1);
            interPanReceive(0x0003, 2, 1);
            interPanReceive(0x4321, 3, 0);
            interPanTransmit();
            pageSelection(1);
            pageSelection(7);
            completionTimer(false);
            completionTimer(true);
            networkStartResult(true, 15, false);
            networkStartResult(true, 25, false);
            networkStartResult(false, 15, false);
            networkStartResult(true, 15, true);
            initiator();
            configuredWindow();
            windowExpiry();
            println("PASS factory Touchlink scan timing");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
