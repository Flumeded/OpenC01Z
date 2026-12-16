// Exercise normal Green Power pending requests against the original router stack.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZGreenPower extends C01ZZclFixture {
    private static final int PENDING = 0x84dacc;
    private static final int DEVICE = 0x11223344, OTHER = 0x22334455;

    @Override protected int clusterId() { return 0x21; }
    @Override protected boolean useFactoryNvDriver() { return true; }

    private int proxyMessage(int control, int command, int... payload) {
        int packet = prepareIndication(2, 0x1234, control, command, payload);
        write(packet + 1, 1, 242);
        write(packet + 5, 1, 242);
        write(packet + 6, 2, 0xa1e0);
        write(packet + 0x14, 2, 0x4321);
        return packet;
    }

    private void proxyRegistration(boolean applicationFirst) throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        call(0x32618);
        startup("c", 0);
        if (applicationFirst) callUntil(0x253f6, 0x25400);
        else call(0x3c840, 0x24f4d);
        call(0x2f7b8);
        int row = call(0x3c8cc, 242, 0x21);
        if (row == 0) throw new IllegalStateException("missing Green Power cluster");
        equal("registered handler", read(row + 4, 4), applicationFirst ? 0x25eb1 : 0x44811);
        equal("registered callback", read(row + 8, 4), applicationFirst ? 0x1f7b9 : 0x2fb25);
        write(0x8483e4, 1, 0x72); // Distinguish a locally allocated sequence from the incoming one.
        int packet = proxyMessage(0x19, 0x0b, 8, 3);
        write(packet + 0x26, 1, 0x39);
        callUntil(0x3f754, 0x3f97c, packet);
        int handler = applicationFirst ? 0x25eb0 : 0x44810;
        equal("receiver selected registered handler", reg("r3"), handler | 1);
        resumeUntil(handler);
        if (applicationFirst) {
            resumeUntil(reg("lr") & ~1);
            equal("generic handler returned success", reg("r0"), 0);
            resumeUntil(RETURN);
            if (outboundFrame != null) throw new IllegalStateException("unexpected reply from generic handler");
        } else {
            resumeUntil(0x44d40);
            equal("proxy query callback", reg("r7"), 0x2fb25);
            resumeUntil(0x2fb24);
            equal("proxy table request", reg("r1"), 11);
            resumeUntil(RETURN);
            if (outboundFrame == null) throw new IllegalStateException("missing proxy table reply");
            equal("locally allocated response sequence", outboundFrame[1] & 255, 0x72);
            equal("proxy table response size", outboundFrame.length, 7);
            equal("proxy table response cluster", outboundCluster, 0x21);
            int[] fields = {0x0b, 0, 0, 3, 0};
            for (int i = 0; i < fields.length; i++)
                equal("proxy table response field", outboundFrame[2 + i] & 255, fields[i]);
            queryCallbacks(outboundFrame);
            sinkCommands();
            commissioningWindow();
            optionalProxyObservers();
            notificationTimer();
            channelResponse();
        }
    }

    private void queryCallbacks(byte[] responseFrame) throws Exception {
        int packet = proxyMessage(0x11, 0x0a, 8, 0x44, 0x33, 0x22, 0x11, 2);
        callUntil(0x3f754, 0x4462c, packet);
        resumeUntil(0x4474e);
        equal("sink table request callback", reg("r3"), 0x2fb25);
        equal("decoded sink table request", reg("r1"), 0x0a);
        equal("decoded sink Source ID", read(reg("r2"), 4), DEVICE);
        equal("request by index", read(reg("r2") + 8, 1), 8);
        equal("requested sink index", read(reg("r2") + 10, 1), 2);
        resumeUntil(RETURN);

        // Feed back the empty table response just emitted by the stock encoder.
        packet = proxyMessage(responseFrame[0] & 255, 0x0b, 0, 0, 0, 0);
        cpu.writeMemory(toAddr(packet + 0x25), responseFrame);
        callUntil(0x3f754, 0x44750, packet);
        resumeUntil(0x4480e);
        equal("proxy table response callback", reg("r3"), 0x2fb25);
        equal("decoded proxy table response", reg("r1"), 0x0b);
        equal("returned index", read(reg("r2") + 7, 1), 3);
        equal("empty decoded response", read(reg("r2") + 8, 1), 0);
        resumeUntil(RETURN);
    }

    private int enterSinkCommand(int command, int decoder, int branch, int... payload) throws Exception {
        outboundFrame = null;
        int packet = proxyMessage(0x11, command, payload);
        callUntil(0x3f754, decoder, packet);
        resumeUntil(branch);
        equal("registered proxy callback", reg("r3"), 0x2fb25);
        equal("decoded command", reg("r1"), command);
        int context = reg("r0");
        equal("profile", read(context, 2), 0xa1e0);
        equal("source", read(context + 2, 2), 0x4321);
        equal("destination", read(context + 4, 2), 0x1234);
        equal("source endpoint", read(context + 6, 1), 242);
        equal("destination endpoint", read(context + 7, 1), 242);
        equal("client-to-server direction", read(context + 8, 1), 0);
        return reg("r2");
    }

    private void finishSinkCommand(int command) throws Exception {
        resumeUntil(0x2fb24);
        resumeUntil(reg("lr") & ~1);
        equal("proxy reports unsupported command", reg("r0"), 0x81);
        resumeUntil(RETURN);
        response(0x0b, command, 0x81);
    }

    private void sinkCommands() throws Exception {
        for (int command : new int[]{0, 4}) {
            boolean commissioning = command == 4;
            int decoder = commissioning ? 0x441e4 : 0x440a0;
            int branch = commissioning ? 0x44344 : 0x441e2;
            int options = commissioning ? 20 : 16;
            int data = enterSinkCommand(command, decoder, branch,
                    0, 0, 0x44, 0x33, 0x22, 0x11, 0x78, 0x56, 0x34, 0x12, 0x21, 0);
            equal("notification Source ID", read(data, 4), DEVICE);
            equal("notification counter", read(data + 12, 4), 0x12345678);
            equal("notification options", read(data + options, 2), 0);
            equal("embedded On command", read(data + options + 5, 1), 0x21);
            equal("empty On payload", read(data + options + 6, 1), 0);
            finishSinkCommand(command);

            int flags = commissioning ? 8 : 0x40;
            data = enterSinkCommand(command, decoder, branch, 2, flags,
                    0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 7,
                    0x78, 0x56, 0x34, 0x12, 0x30, 1, 0x23, 0xcd, 0xab, 0x81);
            equal("source address low", read(data, 4), 0x44332211);
            equal("source address high", read(data + 4, 4), 0x88776655);
            equal("source endpoint", read(data + options + 4, 1), 7);
            equal("proxy address", read(data + options + 2, 2), 0xabcd);
            equal("proxy link", read(data + options + 7, 1), 0x81);
            equal("embedded Move Up", read(data + options + 5, 1), 0x30);
            equal("embedded payload length", read(data + options + 6, 1), 1);
            equal("embedded rate", read(read(data + 8, 4), 1), 0x23);
            finishSinkCommand(command);
        }

        int data = enterSinkCommand(5, 0x44348, 0x443ee, 1, 0x45, 0x23, 0x56, 0x34, 7);
        equal("manager address for security", read(data, 2), 0x2345);
        equal("manager address for pairing", read(data + 2, 2), 0x3456);
        equal("mode options", read(data + 4, 1), 1);
        equal("sink endpoint", read(data + 5, 1), 7);
        finishSinkCommand(5);

        data = enterSinkCommand(9, 0x443f0, 0x44628, 0, 0x10, 1,
                0x44, 0x33, 0x22, 0x11, 2, 1, 0x34, 0x12, 0x67, 0x45,
                0x45, 0x23, 5, 2, 1, 7);
        equal("configuration action", read(data + 0x3c, 1), 0);
        equal("configuration Source ID", read(data + 0x2c, 4), DEVICE);
        equal("configuration options", read(data + 0x34, 2), 0x110);
        equal("assigned alias", read(data + 0x36, 2), 0x2345);
        int groups = read(data, 4);
        equal("group count", read(groups, 1), 1);
        equal("group and alias", read(groups + 1, 4), 0x45671234);
        equal("groupcast radius", read(data + 0x40, 1), 5);
        equal("paired endpoint count", read(data + 0x42, 1), 2);
        equal("paired endpoints", read(read(data + 4, 4), 2), 0x0701);
        finishSinkCommand(9);
    }

    private void commissioningWindow() throws Exception {
        int handle = 0x84354c, active = 0x843557, clock = 0x800740;
        for (boolean closeEarly : new boolean[]{false, true}) {
            int open = proxyMessage(0x19, 2, 3, 3, 0);
            callUntil(0x3f754, 0x44d3e, open);
            equal("commissioning command callback", reg("r3"), 0x2fb25);
            resumeUntil(RETURN);
            equal("proxy window open", read(active, 1), 1);
            int timer = read(handle, 4);
            if (timer == 0) throw new IllegalStateException("missing proxy timer");
            equal("proxy window tick", read(timer, 4), 0x2f71d);
            equal("tick period", read(timer + 8, 4), 16000000);
            for (int tick = 1; tick <= 3; tick++) {
                write(clock, 4, read(clock, 4) + 16000000);
                call(0x2b53c);
                if (closeEarly && tick == 1) {
                    int close = proxyMessage(0x19, 2, 0);
                    callUntil(0x3f754, 0x2f788, close);
                    resumeUntil(RETURN);
                }
                boolean expired = closeEarly || tick == 3;
                equal("proxy window state", read(active, 1), expired ? 0 : 1);
                equal("proxy elapsed seconds", read(0x847880, 2), expired ? 0 : tick);
                equal("proxy timer handle", read(handle, 4), expired ? 0 : timer);
            }
        }
    }

    private void optionalProxyObservers() throws Exception {
        // Factory startup leaves this optional application table unset. Install two
        // observer stand-ins only in emulated RAM to identify the callback contracts.
        int pointer = read(0x2f77c, 4), table = BUFFER + 0x380;
        equal("stock observer registration", read(pointer, 4), 0);
        write(table, 4, 0x21011);     // Constant-zero return for a declined channel request.
        write(table + 4, 4, 0x21e7d); // Return-only stub for a mode notification.
        write(pointer, 4, table);
        for (boolean closeEarly : new boolean[]{true, false}) {
            int open = proxyMessage(0x19, 2, 3, 1, 0);
            callUntil(0x3f754, 0x30064, open);
            equal("mode observer target", reg("r3"), read(table + 4, 4));
            equal("entered commissioning", reg("r0"), 1);
            resumeUntil(RETURN);
            if (closeEarly) {
                int packet = call(0x14c8), slot = call(0x33f80, packet);
                int data = BUFFER + 0x280;
                write(data, 1, 0x11);
                write(packet, 4, data);
                write(packet + 0x25, 1, 0xe3); // Green Power Channel Request.
                write(packet + 0x26, 1, 1);
                write(packet + 0x27, 1, 1); // Maintenance frame.
                int originalChannel = call(0x2f600);
                callUntil(0x33f4c, 0x35fb8, slot);
                equal("channel permission observer", reg("r3"), read(table, 4));
                resumeUntil(0x21010);
                resumeUntil(reg("lr") & ~1);
                equal("channel request declined by observer", reg("r0"), 0);
                resumeUntil(RETURN);
                equal("declined request preserves operating channel", call(0x2f600), originalChannel);
                callUntil(0x3f754, 0x30064, proxyMessage(0x19, 2, 0));
            } else {
                write(0x800740, 4, read(0x800740, 4) + 16000000);
                callUntil(0x2b53c, 0x2f784);
            }
            equal("same observer on close or expiry", reg("r3"), read(table + 4, 4));
            equal("left commissioning", reg("r0"), 0);
            resumeUntil(RETURN);
        }
        write(pointer, 4, 0);
    }

    private void notificationTimer() throws Exception {
        call(0x3f754, proxyMessage(0x19, 2, 3, 60, 0));
        equal("notification window open", read(0x843557, 1), 1);
        call(0x354ac);
        for (int quality : new int[]{0, 1}) {
            int packet = call(0x14c8), slot = call(0x33f80, packet);
            int data = BUFFER + 0x280;
            write(data, 1, 0x52);
            write(packet, 4, data);
            write(packet + 4, 4, DEVICE);
            write(packet + 0x1e, 1, quality);
            write(packet + 0x21, 1, 0);
            write(packet + 0x25, 1, 0x21);
            write(packet + 0x26, 1, 1);
            int now = read(0x800740, 4);
            callUntil(0x33f4c, 0x35dca, slot);
            equal("factory notification timer", reg("r0"), 0x350c5);
            int message = reg("r1");
            equal("prepared Source ID", read(message + 0x12, 4), DEVICE);
            equal("prepared command", read(message + 0x2b, 1), 0x21);
            int delay = reg("r2");
            equal("notification forwarding delay", delay, quality == 0 ? 101000 : 37000);
            resumeUntil(RETURN);
            write(0x800740, 4, now + 16 * delay - 1);
            outboundFrame = null;
            call(0x2b53c);
            if (outboundFrame != null) throw new IllegalStateException("notification sent before deadline");
            write(0x800740, 4, now + 16 * delay);
            int sequence = read(0x8483e4, 1);
            callUntil(0x2b53c, 0x350c4);
            equal("timer retained message", reg("r0"), message);
            resumeUntil(0x4382c);
            equal("notification endpoint", reg("r0"), 242);
            equal("notification sequence", reg("r3"), sequence);
            equal("advanced ZCL sequence", read(0x8483e4, 1), (sequence + 1) & 255);
            resumeUntil(0x350e2); // Return from the notification encoder.
            resumeUntil(0x311b0);
            equal("release deferred message", reg("r0"), message);
            resumeUntil(RETURN);
            if (outboundFrame == null) throw new IllegalStateException("missing commissioning notification");
            equal("notification cluster", outboundCluster, 0x21);
            equal("ZCL command", outboundFrame[2] & 255, 4);
            equal("ZCL sequence on captured frame", outboundFrame[1] & 255, sequence);
        }
        call(0x3f754, proxyMessage(0x19, 2, 0));
    }

    private void channelResponse() throws Exception {
        int local = 0x2345;
        write(0x847e66, 2, local);
        call(0x4539c, 20);
        for (int step = 0; step < 3; step++) {
            if (step == 1) call(0x3f754, proxyMessage(0x19, 2, 3, 60, 0));
            int master = step == 1 ? local + 1 : local;
            int packet = proxyMessage(0x19, 6, 0, master & 255, master >> 8, 4,
                                      0x44, 0x33, 0x22, 0x11, 0xf3, 1, 9);
            call(0x3f754, packet);
            boolean accepted = step == 2;
            equal("proxy response transmit channel", call(0x2f600), accepted ? 15 : 20);
            boolean queued = call(0x32a74, 0, BUFFER) != 0;
            if (accepted != queued) throw new IllegalStateException("unexpected queued channel response");
            if (queued) {
                equal("proxy request callback", read(BUFFER, 4), 0x35025);
                int request = read(BUFFER + 4, 4);
                equal("source id", read(request + 8, 4), DEVICE);
                equal("channel configuration command", read(request + 0x14, 1), 0xf3);
                equal("proxy channel confirmation handle", read(request + 0x16, 1), 0xbf);
                equal("copied payload length", read(request + 0x15, 1), 1);
                write(packet + 0x28 + 10, 1, 0x7e);
                equal("independently owned payload", read(read(request, 4), 1), 9);
                equal("queued pointer in request buffer", read(request, 4), call(0x328c4, request, 1));
                call(0x32698, request);
            }
        }
        // Other response commands get a rolling handle. 0xbf is reserved for channel configuration.
        int counter = read(0x341cc, 4);
        write(counter, 1, 0xbd);
        for (int expected : new int[]{0xbe, 0x70, 0x71}) {
            int packet = proxyMessage(0x19, 6, 0, local & 255, local >> 8, 4,
                                      0x44, 0x33, 0x22, 0x11, 0x21, 0);
            call(0x3f754, packet);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing proxy request");
            int request = read(BUFFER + 4, 4);
            equal("rolling response handle", read(request + 0x16, 1), expected);
            equal("empty payload pointer", read(request, 4), 0);
            call(0x32698, request);
        }
    }

    private void reopenProxyTable(boolean restore) throws Exception {
        byte[] flash = restore ? cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH) : null;
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        if (flash != null) cpu.writeMemory(toAddr(NETWORK_FLASH), flash);
        call(0x32618);
        call(0x308b8);
    }

    private void pairGroup(int group, int alias, boolean add) throws Exception {
        int context = BUFFER, command = BUFFER + 128;
        write(context + 7, 1, 242);
        write(context + 8, 1, 1);
        write(0x847e66, 2, 0x1357);
        write(command, 4, DEVICE);
        write(command + 0x10, 1, add ? 0x48 : 0x40);
        write(command + 0x12, 1, alias == 0 ? 0 : 1);
        write(command + 0x2a, 2, group);
        write(command + 0x2c, 2, alias);
        callUntil(0x2fb24, 0x2f828, context, 1, command);
        equal("proxy row for this source", reg("r0"), 0x848da4);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x30068);
        resumeUntil(RETURN);
    }

    private void savedProxyTable() throws Exception {
        int table = 0x848da4;
        reopenProxyTable(false);
        equal("empty table count", call(0x300d0), 0);
        pairGroup(0x2345, 0, true);
        equal("one proxy", call(0x300d0), 1);
        equal("derived alias and first group", read(table + 0x38, 4), 0x33442345);
        pairGroup(0x2345, 0x7766, true);
        equal("one group after alias update", read(table + 0x40, 1), 9);
        pairGroup(0x3456, 0, true);
        reopenProxyTable(true);
        equal("restored proxy table count", call(0x300d0), 1);
        equal("restored proxy Source ID", read(table, 4), DEVICE);
        equal("restored two groups and occupied flag", read(table + 0x40, 1), 17);
        equal("restored replacement alias", read(table + 0x38, 4), 0x77662345);
        equal("restored second group", read(table + 0x3c, 4), 0x33443456);
        pairGroup(0x2345, 0, false);
        equal("remaining group moved into first slot", read(table + 0x38, 4), 0x33443456);
        equal("one group remains", read(table + 0x40, 1), 9);
        pairGroup(0x3456, 0, false);
        reopenProxyTable(true);
        equal("last removal persisted", call(0x300d0), 0);
        equal("cleared source ID", read(table, 4), 0);
    }

    private void aliases() throws Exception {
        for (int appId : new int[]{0, 2}) {
            equal("alias from low word", call(0x35564, appId, DEVICE, 0x12345678), 0x3344);
            equal("alias from folded words", call(0x35564, appId, 0x12340000, 0), 0x1234);
            equal("zero alias fallback", call(0x35564, appId, 0, 0), 7);
            equal("reserved alias fallback", call(0x35564, appId, 0x0000ffff, 0), 0xfff7);
        }
    }

    private int request(int device, int handle, boolean add, int status, int confirmedHandle) throws Exception {
        int packet = call(0x14c8);
        if (packet == 0) throw new IllegalStateException("no Zigbee request buffer");
        write(packet + 8, 4, device);
        write(packet + 0x10, 1, 1); // Use the Green Power transmit queue.
        write(packet + 0x11, 1, add ? 1 : 0);
        write(packet + 0x12, 1, 0); // Source ID addressing.
        write(packet + 0x16, 1, handle);
        callUntil(0x35024, 0x34ef8, packet);
        equal("registered confirmation callback", reg("r2"), 0x354f9);
        resumeUntil(0x354f8);
        equal("confirmation status and handle", reg("r0") & 0xffff, status | confirmedHandle << 8);
        resumeUntil(RETURN);
        return packet;
    }

    private void macConfirmation() throws Exception {
        call(0x4539c, 20);
        call(0x35518, 9, 4);
        int active = request(DEVICE, 0xbf, true, 2, 0xbf);
        for (int handle : new int[]{0x70, 0xbf}) {
            int packet = handle == 0xbf ? active : call(0x14c8);
            write(packet + 0x19, 1, handle);
            call(0x45f1c, packet, 0);
            callUntil(0x32be8, 0x33d90);
            equal("MAC completion buffer", reg("r0"), packet);
            if (handle == 0xbf) {
                resumeUntil(0x354f8);
                equal("proxy completion and handle", reg("r0") & 0xffff, 0xbf05);
            }
            resumeUntil(RETURN);
            equal("completed buffer released", read(packet + 0xc3, 1) & 1, 0);
            equal("channel after MAC completion", call(0x2f600), handle == 0xbf ? 20 : 15);
            if (handle == 0xbf) pending(0, 0);
            else pending(active, 0xbf);
        }
    }

    private void indicationSlots() throws Exception {
        int[] packets = new int[4], slots = new int[4], handles = new int[4];
        for (int i = 0; i < slots.length; i++) {
            packets[i] = call(0x14c8);
            slots[i] = call(0x33f80, packets[i]);
            equal("allocated indication slot", slots[i], 0x84dab0 + 7 * i);
            equal("slot owns buffer", read(slots[i], 4), packets[i]);
            handles[i] = read(slots[i] + 5, 1);
            equal("lookup by indication handle", call(0x33fe8, handles[i]), slots[i]);
        }
        equal("four indication slots occupied", call(0x33f80, BUFFER), 0);
        equal("unassigned handle", call(0x33fe8, 0xff), 0);
        // Non-forwarded indication still traverses the registered handler and ages out.
        write(packets[1] + 0x1c, 1, 3);
        int start = read(0x800740, 4);
        callUntil(0x33f4c, 0x33f7c, slots[1]);
        equal("registered indication callback", reg("r3"), 0x3577d);
        resumeUntil(0x3577c);
        resumeUntil(RETURN);
        int seconds = read(slots[1] + 4, 1);
        equal("factory indication timeout", seconds, 2);
        write(0x800740, 4, start + seconds * 16000000 - 1);
        call(0x2b53c);
        equal("before indication expiry", call(0x33fe8, handles[1]), slots[1]);
        write(0x800740, 4, start + seconds * 16000000);
        callUntil(0x2b53c, 0x350f4);
        equal("timer carries the allocated slot", reg("r0"), slots[1]);
        resumeUntil(RETURN);
        equal("expired indication", call(0x33fe8, handles[1]), 0);
        equal("expired buffer released", read(packets[1] + 0xc3, 1) & 1, 0);
        for (int i : new int[]{0, 2, 3}) equal("other slot retained", call(0x33fe8, handles[i]), slots[i]);
        int reuse = call(0x14c8);
        equal("expired slot reused", call(0x33f80, reuse), slots[1]);
        write(0x847a68, 4, 0); // Missing callback table exercises the immediate cleanup path.
        call(0x33f4c, slots[1]);
        equal("unhandled indication released", read(reuse + 0xc3, 1) & 1, 0);
        equal("unhandled slot free", read(slots[1] + 6, 1), 0);
        call(0x354ac);
    }

    private void inputFilter() throws Exception {
        int data = BUFFER + 256;
        int[][] headers = {
            {0x0c, 0, 0}, {0x0d, 0, 0}, {0x0e, 0, 1}, {0x08, 0, 1},
            {0x8c, 0, 0}, {0x8c, 2, 0}, {0x8c, 3, 1}, {0x8d, 0, 1}, {0x8c, 0x80, 1}
        };
        for (int[] header : headers) {
            write(data, 1, header[0]);
            write(data + 1, 1, header[1]);
            equal("Green Power receive filter", call(0x33c5c, data), header[2]);
        }
        for (boolean valid : new boolean[]{false, true}) {
            int packet = call(0x14c8);
            write(data, 1, valid ? 0x0c : 0x08);
            write(packet + 4, 4, data);
            write(packet + 0x10, 2, 0x2323);
            write(packet + 0x12, 2, 0x4646);
            write(packet + 0xc2, 1, 9);
            call(0x33c9c, packet);
            if (valid) {
                if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing deferred Green Power input");
                equal("deferred input callback", read(BUFFER, 4), 0x34d01);
                equal("forwarded input buffer", read(BUFFER + 4, 4), packet);
                equal("retained data pointer", read(packet, 4), data);
                equal("first PAN field", read(packet + 4, 2), 0x2323);
                equal("second PAN field", read(packet + 6, 2), 0x4646);
                equal("received length", read(packet + 0x1a, 1), 9);
                call(0x32698, packet);
            } else {
                equal("rejected input released", read(packet + 0xc3, 1) & 1, 0);
                equal("rejected input did not queue work", call(0x32a74, 0, BUFFER), 0);
            }
        }
    }

    private void receivedDataFrame(boolean extended) throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        call(0x354ac);
        int packet = call(0x14c8), data = BUFFER + 256;
        int[] frame = extended ? new int[]{0x8c, 2, 7, 0x30, 0x23}
                               : new int[]{0x0c, 0x44, 0x33, 0x22, 0x11, 0x21};
        int command = extended ? 0x30 : 0x21;
        for (int i = 0; i < frame.length; i++) write(data + i, 1, frame[i]);
        write(packet + 4, 4, data);
        write(packet + 0x10, 2, 0x2323);
        write(packet + 0x14, 4, DEVICE);
        write(packet + 0x18, 4, 0x12345678);
        write(packet + 0x1c, 1, extended ? 3 : 2);
        write(packet + 0x1d, 1, frame.length);
        write(packet + 0x28, 1, 42);
        write(packet + 0xc2, 1, frame.length);
        call(0x33c9c, packet);
        callUntil(0x32be8, 0x34d00);
        equal("input packet", reg("r0"), packet);
        resumeUntil(0x34ad4);
        equal("input address format", reg("r2"), extended ? 2 : 0);
        equal("command from on-air header", read(reg("r3"), 1), command);
        resumeUntil(0x33f80);
        equal("original packet retained in indication", reg("r0"), packet);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x33e58);
        int request = reg("r0"), handle = read(request + 16, 1);
        equal("lookup address format", read(request + 12, 1), extended ? 2 : 0);
        equal("request counter from MAC sequence", read(request + 8, 4), 42);
        equal("source address", read(request, 4), DEVICE);
        if (extended) {
            equal("upper source address", read(request + 4, 4), 0x12345678);
            equal("source endpoint", read(request + 13, 1), 7);
        }
        resumeUntil(0x33e88);
        equal("stock lookup callback", reg("r3"), 0x3510d);
        resumeUntil(0x3510c);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x3482c);
        equal("lookup returned same buffer", reg("r0"), request);
        equal("normal unprotected frame accepted", read(request + 12, 1), 1);
        equal("result for retained packet", read(request + 13, 1), handle);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x33f4c);
        int slot = reg("r0");
        equal("delivery slot", read(slot, 4), packet);
        equal("original handle", read(slot + 5, 1), handle);
        equal("decoded command", read(packet + 0x25, 1), command);
        equal("command payload size", read(packet + 0x26, 1), extended ? 1 : 0);
        if (extended) equal("Move Up rate", read(read(packet, 4), 1), 0x23);
        resumeUntil(0x3577c);
        int start = read(0x800740, 4);
        resumeUntil(RETURN);
        equal("indication lifetime in seconds", read(slot + 4, 1), 2);
        write(0x800740, 4, start + 32000000);
        call(0x2b53c);
        equal("unlisted source released on expiry", read(packet + 0xc3, 1) & 1, 0);
        if (outboundFrame != null) throw new IllegalStateException("unlisted source produced a ZCL notification");
        // With no stack lookup table, the dispatcher returns its work buffer.
        write(0x847a68, 4, 0);
        int orphan = call(0x14c8);
        callUntil(0x33e58, 0x32698, orphan);
        equal("unhandled lookup released", reg("r0"), orphan);
        resumeUntil(RETURN);
        equal("unhandled buffer free", read(orphan + 0xc3, 1) & 1, 0);
    }

    private void matchedTransmission(int appId, int endpoint, boolean maintenance) throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        call(0x354ac);
        int packet = request(DEVICE, 0x73, true, 2, 0x73);
        int payload = BUFFER + 256;
        int high = 0x12345678, kind = maintenance ? 1 : 0;
        write(packet, 4, payload);
        write(packet + 12, 4, high);
        write(packet + 0x10, 1, 7);
        write(packet + 0x12, 1, appId);
        write(packet + 0x13, 1, 7);
        write(packet + 0x14, 1, maintenance ? 0xf3 : 0x21);
        write(packet + 0x15, 1, 2);
        write(payload, 2, 0x4253);
        call(0x34484, kind, appId, DEVICE + 1, high, endpoint);
        if (appId == 2) {
            call(0x34484, kind, appId, DEVICE, high ^ 1, endpoint);
            call(0x34484, kind, appId, DEVICE, high, 9);
        }
        equal("mismatches preserve request pointer", read(packet, 4), payload);
        equal("mismatches preserve pending flags", read(packet + 0x10, 1), 7);
        callUntil(0x34484, 0x342fc, kind, appId, DEVICE, high, endpoint);
        equal("matched the pending entry", reg("r0"), PENDING);
        equal("matched request flags consumed", read(packet + 0x10, 1), 1);
        resumeUntil(0x34054);
        resumeUntil(0x341d0);
        resumeUntil(0x2b3cc);
        equal("deferred MAC request callback", reg("r0"), 0x33d99);
        equal("scheduled packet", reg("r1"), packet);
        equal("MAC request delay in microseconds", reg("r2"), 20000);
        resumeUntil(RETURN);
        int[] expected = maintenance ? new int[]{0x0d, 0xf3, 0x53, 0x42}
            : appId == 0 ? new int[]{0x8c, 0x80, 0x44, 0x33, 0x22, 0x11, 0x21, 0x53, 0x42}
                         : new int[]{0x8c, 0x82, 7, 0x21, 0x53, 0x42};
        int frame = read(packet, 4);
        equal("serialized Green Power length", read(packet + 0x1a, 1), expected.length);
        for (int i = 0; i < expected.length; i++) equal("serialized byte", read(frame + i, 1), expected[i]);
        int start = read(0x800740, 4);
        write(0x800740, 4, start + 320000 - 1);
        call(0x2b53c);
        equal("packet still waiting", read(packet, 4), frame);
        write(0x800740, 4, start + 320000);
        callUntil(0x2b53c, 0x33d98);
        resumeUntil(0x45fac);
        equal("MAC gets original request buffer", reg("r0"), packet);
        equal("MAC gets encoded length", read(packet + 0x14, 1), expected.length);
        equal("MAC gets encoded payload", read(packet + 0x15, 4), frame);
        equal("MAC gets request handle", read(packet + 0x19, 1), 0x73);
    }

    private void pending(int packet, int handle) {
        equal("pending buffer", read(PENDING, 4), packet);
        equal("pending handle", read(PENDING + 4, 1), handle);
        equal("pending entry in use", read(PENDING + 5, 1), packet == 0 ? 0 : 1);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            aliases();
            call(0x32618); // Stock buffer pools.
            call(0x354ac); // Install the factory callback table.
            equal("registered table", read(0x847a68, 4), 0x843560);
            pending(0, 0);
            int first = request(DEVICE, 0x11, true, 2, 0x11);
            pending(first, 0x11);
            int replacement = request(DEVICE, 0x22, true, 1, 0x11);
            pending(replacement, 0x22);
            equal("replaced buffer freed", read(first + 0xc3, 1) & 1, 0);
            int rejected = request(OTHER, 0x33, true, 0, 0x33);
            pending(replacement, 0x22);
            equal("unaccepted buffer freed", read(rejected + 0xc3, 1) & 1, 0);
            request(DEVICE, 0x44, false, 4, 0x22);
            pending(0, 0);
            equal("removed buffer freed", read(replacement + 0xc3, 1) & 1, 0);
            inputFilter();
            macConfirmation();
            indicationSlots();
            savedProxyTable();
            proxyRegistration(false);
            proxyRegistration(true);
            receivedDataFrame(false);
            receivedDataFrame(true);
            matchedTransmission(0, 0xff, false);
            matchedTransmission(2, 7, false);
            matchedTransmission(2, 0xff, false);
            matchedTransmission(0, 0xff, true);
            println("PASS factory Green Power queue and aliases");
        } finally { cpu.dispose(); }
    }
}
