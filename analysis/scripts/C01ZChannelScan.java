// Execute a factory network-discovery request through MAC scan completion.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZChannelScan extends C01ZEndpointFixture {
    protected static final int CLOCK = 0x800740, CHANNEL = 0x847e46, STATE = 0x84d679;
    private static final int RING = 0x849a74, FLAGS = 0xc3;
    protected static final int HOME_CHANNEL = 20;
    private int tx;

    protected void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618); // Factory buffer pool.
        write(0x847974, 4, RING);
        tx = call(0x14c8);
        write(0x84d680, 4, tx); // Reserved MAC command buffer, as at 0x45480.
        call(0x4539c, HOME_CHANNEL);
        write(0x847980, 1, 1); // Observe frames in the TX ring before injecting radio completion.
    }

    protected void tunedTo(int channel) {
        equal("current radio channel", read(CHANNEL, 1), channel);
        equal("MAC channel attribute", read(0x84d67a, 1), channel);
        int frequency = 2405 + 5 * (channel - 11);
        equal("channel tuning register", read(0x801244, 2) & 0x3fff, (frequency * 4 + 1) & 0x3fff);
    }

    protected void beacon(int count, boolean complete) throws Exception {
        equal("number of requests queued for radio", read(0x847979, 1), count);
        int slot = call(0x46fc4);
        equal("ring slot", slot, RING + ((count - 1) & 15) * 16);
        equal("reserved buffer", read(slot + 4, 4), tx);
        equal("beacon request length", read(slot + 1, 1), 8);
        int frame = read(slot + 8, 4);
        equal("MAC command header", read(frame, 2), 0x0803);
        equal("broadcast PAN and destination", read(frame + 3, 4), -1);
        equal("beacon request command", read(frame + 7, 1), 7);
        equal("reserved frame in use", read(tx + FLAGS, 1) & 8, 8);
        if (complete) {
            write(slot + 2, 1, 0);
            call(0x32e48, slot);
            equal("reserved frame available", read(tx + FLAGS, 1) & 8, 0);
            write(0x847980, 1, 1);
        }
    }

    protected void tick(int ticks) throws Exception {
        write(CLOCK, 4, ticks);
        call(0x2b53c);
    }

    private void configuredScanDuration() throws Exception {
        initialize();
        startup("c", 0);
        int configuration = read(0x847fb8, 4);
        if (configuration == 0) throw new IllegalStateException("missing application configuration");
        callUntil(0x109b0, 0x25a48);
        int source = reg("r0");
        equal("stock scan duration selector", read(source + 0x20, 1), 3);
        byte[] prepared = cpu.readMemory(toAddr(source), 36);
        resumeUntil(0x109cc);
        for (int i = 0; i < prepared.length; i++)
            equal("configuration byte " + i, read(configuration + i, 1), prepared[i] & 255);
        equal("configured interval field 0x1c", read(configuration + 0x1c, 2), 200);
        equal("configured interval field 0x1e", read(configuration + 0x1e, 2), 300);
        for (int duration : new int[]{3, 1}) {
            if (duration != 3) write(configuration + 0x20, 1, duration);
            callUntil(0x2510c, 0x262f4);
            resumeUntil(0x25142);
            equal("scan setting read from configuration", reg("r0"), duration);
            resumeUntil(0x47e00);
            equal("commissioning receives scan setting", read(0x847eb9, 1), duration);
            call(0x48418, 1 << 15, read(0x847eb9, 1));
            equal("scan budget for one channel", call(0x36cc0), 200 + ((1 << duration) + 1) * 15360 / 1000);
        }
    }

    private void scan(int[] channels, int duration, boolean completeTx) throws Exception {
        initialize();
        int mask = 0;
        for (int ch : channels) mask |= 1 << ch;
        write(0x847eb9, 1, duration);
        call(0x48418, mask, duration);
        int budgetChannels = Integer.bitCount(mask & 0x03fff800); // Channels 11 through 25.
        equal("ZDO scan spacing in ms", call(0x36cc0),
              200 + budgetChannels * ((1 << duration) + 1) * 15360 / 1000);
        int request = call(0x14c8);
        write(request, 4, mask);
        write(request + 4, 1, duration);
        equal("queued network discovery", call(0x32c14, 3, 0x73, request), 0);
        call(0x4f5e8);
        call(0x45528);
        int timer = read(0x84d68f, 4);
        if (timer == 0) throw new IllegalStateException("missing scan timer");
        equal("timer callback", read(timer, 4), 0x46b69);
        int interval = ((1 << duration) + 1) * 15360 * 16;
        equal("dwell in 16 MHz ticks", read(timer + 8, 4), interval);
        for (int i = 0; i < channels.length; i++) {
            if (i != 0) tick(i * interval);
            tunedTo(channels[i]);
            equal("scan in progress", read(STATE, 1), 2);
            if (completeTx || i == 0) beacon(i + 1, completeTx);
            else equal("busy buffer suppresses later beacon", read(0x847979, 1), 1);
            tick((i + 1) * interval - 1);
            tunedTo(channels[i]);
        }
        tick(channels.length * interval);
        tunedTo(channels[channels.length - 1]);
        equal("end-of-mask cursor", read(0x84353c, 1), 27);
        int end = (channels.length + 1) * interval;
        tick(end - 1);
        equal("no early confirmation", read(STATE, 1), 2);
        tick(end);
        tunedTo(HOME_CHANNEL);
        equal("scan idle", read(STATE, 1), 0);
        equal("timer released", read(0x84d68f, 4), 0);
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing scan result");
        equal("returned request buffer", read(BUFFER + 4, 4), request);
        equal("MAC scan confirm", read(request + 0xc0, 1), 0x56);
        equal("no beacon status", read(request, 1), 0xea);
        equal("active scan type", read(request + 1, 1), 1);
        equal("no scan results", read(request + 3, 1), 0);
    }

    protected void receive(int p, int frame, int length, int rssi) throws Exception {
        int offset = read(0x84347f, 1);
        call(0x18a8, p + offset, frame, length + 2, 0, 0x1020304, rssi & 255);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing receive callback");
        int callback = read(BUFFER, 4);
        equal("factory receive callback", callback, 0x46ea5);
        equal("original receive buffer", read(BUFFER + 4, 4), p);
        equal("frame length without FCS", read(p + 9, 1), length);
        call(callback & ~1, p);
    }

    private void receiveData(boolean scanning) throws Exception {
        int p = call(0x14c8), frame = p + 0x38;
        write(frame, 2, 0x8841); // MAC data, short addresses, one PAN ID.
        write(frame + 2, 1, 0x24);
        write(frame + 3, 2, 0x2345);
        write(frame + 5, 2, 0x6789);
        write(frame + 7, 2, 0x2222);
        write(frame + 9, 2, 0x0108);
        receive(p, frame, 11, -70);
        if (scanning) {
            equal("ordinary data released during active scan", read(p + FLAGS, 1) & 1, 0);
            equal("no MAC indication for data", call(0x32a74, 1, BUFFER), 0);
        } else {
            if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing idle data indication");
            equal("idle MAC data indication", read(p + 0xc0, 1), 0x42);
            equal("same data buffer", read(BUFFER + 4, 4), p);
            equal("destination", read(p + 0x1e, 2), 0x6789);
            equal("sender", read(p + 0x14, 2), 0x2222);
            equal("payload size", read(p + 0x1d, 1), 2);
            equal("payload", read(read(p + 4, 4), 2), 0x0108);
            call(0x32698, p);
        }
    }

    private void receiveBeacon(int sender, int pan, int rssi) throws Exception {
        receiveBeacon(sender, pan, rssi, 1, false);
    }

    protected void receiveBeacon(int sender, int pan, int rssi, int depth, boolean open) throws Exception {
        int p = call(0x14c8), frame = p + 0x38;
        write(frame, 2, 0x8000); // Beacon with short source and no destination.
        write(frame + 2, 1, 0x24);
        write(frame + 3, 2, 0x2345);
        write(frame + 5, 2, sender);
        write(frame + 7, 2, (open ? 0x8000 : 0) | 0x0fff); // Association permit in the superframe.
        write(frame + 9, 2, 0); // No GTS or pending addresses.
        write(frame + 11, 1, 0);
        write(frame + 12, 1, 0x22);
        write(frame + 13, 1, 4 | (depth << 3)); // Router capacity and advertised depth.
        write(frame + 14, 4, pan);
        write(frame + 18, 4, 0x10203040);
        write(frame + 22, 4, 0x00ffffff);
        receive(p, frame, 26, rssi);
        equal("beacon notification for network layer", read(p + 0xc0, 1), 0x4c);
        equal("reported channel", read(p + 0x1c, 1), 15);
        equal("network-visible link quality", read(p + 0x1f, 1), (rssi + 99) * 255 / 84);
        call(0x4f5e8);
    }

    private void rejoin(boolean matchingRouter) throws Exception {
        initialize();
        call(0x33c1c);
        write(0x847ddd, 1, 4);
        write(0x847e75, 1, 2);
        write(0x847e66, 2, 0x6789);
        write(0x847e16, 2, 0x3456); // Former parent, absent from this scan.
        write(0x847e18, 2, 0x2345);
        write(0x847e5c, 4, 0x12345678);
        write(0x847e60, 4, 0x10203040);
        write(0x847eb9, 1, 3);
        call(0x48418, 0x07fff800, 3);
        receiveData(false);
        equal("start saved-network rejoin", call(0x372d4, 2, 1 << 15), 0);
        call(0x4f5e8);
        call(0x45528);
        tunedTo(15);
        beacon(1, true);
        receiveData(true);
        receiveBeacon(0x3333, 0x22334455, -30);
        equal("foreign beacon counted at MAC", read(0x84d68d, 1), 1);
        equal("foreign beacon excluded from candidates", call(0x5489c), 0);
        if (matchingRouter) {
            receiveBeacon(0x2222, 0x12345678, -70);
            equal("second beacon counted at MAC", read(0x84d68d, 1), 2);
            equal("one matching candidate", call(0x5489c), 1);
        }
        int request = read(0x84d693, 4), timer = read(0x84d68f, 4);
        int dwell = read(timer + 8, 4);
        equal("factory rejoin dwell", dwell, 138240 * 16);
        tick(dwell);
        tick(2 * dwell);
        tunedTo(HOME_CHANNEL);
        equal("scan success including foreign-only case", read(request, 1), 0);
        equal("number of MAC beacon results", read(request + 3, 1), matchingRouter ? 2 : 1);
        if (matchingRouter) {
            callUntil(0x4f5e8, 0x50f3c);
            equal("rejoin command", read(read(reg("sp"), 4), 1), 6);
            equal("addressed to matching router", reg("r2"), 0x2222);
            tunedTo(15);
        } else {
            call(0x4f5e8);
            if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing join result");
            equal("foreign-only join result handler", read(BUFFER, 4), 0x37821);
            equal("same result buffer", read(BUFFER + 4, 4), request);
            equal("no suitable network", read(request + 2, 1), 0xc3);
            tunedTo(HOME_CHANNEL);
            receiveData(false);
        }
    }

    private void repeatedDiscovery(boolean full) throws Exception {
        initialize();
        int mask = full ? 0x07fff800 : 1 << 15;
        int count = full ? 16 : 1;
        int dwell = 138240 * 16;
        call(0x33c1c); // Factory ZDO defaults supply two attempts.
        write(0x847eb9, 1, 3);
        call(0x48418, mask, 3);
        equal("attempts configured", call(0x36ca8), 2);
        int spacing = call(0x36cc0) * 16000;
        equal("interval between discovery attempts", spacing, (full ? 2273 : 338) * 16000);
        write(BUFFER, 4, mask);
        write(BUFFER + 4, 1, 3);
        call(0x37a6c, BUFFER, 0x3092d); // Callback installed by factory network steering.
        call(0x4f5e8);
        call(0x45528);
        int original = read(0x84d693, 4);
        for (int i = 0; i < count; i++) {
            if (i != 0) tick(i * dwell);
            tunedTo(full ? 11 + i : 15);
            beacon(i + 1, true);
        }
        tick(count * dwell); // End of mask. One final dwell remains.
        int firstEnd = (count + 1) * dwell;
        if (!full) {
            tick(firstEnd);
            tunedTo(HOME_CHANNEL);
            call(0x4f5e8);
            if (read(0x84da34, 4) == 0) throw new IllegalStateException("early retry cancellation");
        }
        tick(spacing - 1);
        equal("retry not posted early", read(0x84da49, 1), 0);
        tick(spacing);
        equal("retry counted", read(0x84da49, 1), 1);
        call(0x4f5e8); // ZDO retry becomes a second MAC scan request.
        callUntil(0x45528, 0x46d68);
        int retry = reg("r0");
        equal("retry uses original mask", read(retry, 4), mask);
        resumeUntil(RETURN);
        if (full) {
            equal("second scan refused while first is active", read(retry, 1), 0xfc);
            equal("busy scan confirmation", read(retry + 0xc0, 1), 0x56);
            equal("original scan still selected", read(0x84d693, 4), original);
            call(0x4f5e8);
            equal("retry confirmation released", read(retry + FLAGS, 1) & 1, 0);
            equal("original request still live", read(original + FLAGS, 1) & 1, 1);
            tick(firstEnd);
        } else {
            tunedTo(15);
            beacon(2, true);
            tick(spacing + dwell);
            tick(spacing + 2 * dwell);
        }
        tunedTo(HOME_CHANNEL);
        int finalRequest = full ? original : retry;
        equal("final MAC no-beacon status", read(finalRequest, 1), 0xea);
        call(0x4f5e8);
        equal("ZDO attempt counter cleared", read(0x84da49, 1), 0);
        equal("ZDO timer stopped", read(0x84da34, 4), 0);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing final discovery event");
        equal("device-object completion callback", read(BUFFER, 4), 0x36d79);
        equal("final discovery result buffer", read(BUFFER + 4, 4), finalRequest);
        equal("device-object status without candidates", read(finalRequest, 1), 0xca);
        equal("beacon requests queued for transmission", read(0x847979, 1), full ? 16 : 2);
    }

    private void linkQuality() throws Exception {
        initialize();
        for (int rssi = -128; rssi <= 127; rssi++) {
            int expected = Math.min(84, Math.max(0, rssi + 99)) * 255 / 84;
            equal("LQI at signed signal level " + rssi, call(0x2f628, rssi), expected);
        }
    }

    private void channelShift() throws Exception {
        initialize();
        nv.clear();
        for (int ignored : new int[]{0, 10, 27, 255}) {
            call(0x370d0, ignored);
            tunedTo(HOME_CHANNEL);
            equal("no save queued for out-of-band channel", call(0x32bcc), 0);
        }
        for (int channel = 11; channel <= 26; channel++) {
            call(0x370d0, channel);
            tunedTo(channel);
            if (channel == 11) {
                if (nv.containsKey(1)) throw new IllegalStateException("channel saved inline");
            } else {
                equal("previous channel before queued save", nv.get(1)[0x46] & 255, channel - 1);
            }
            callUntil(0x32be8, 0x32958);
            resumeUntil(RETURN);
            equal("network record size", nv.get(1).length, 192);
            equal("saved channel", nv.get(1)[0x46] & 255, channel);
            equal("queue drained", call(0x32bcc), 0);
        }
        call(0x370d0, 11);
        call(0x370d0, 15);
        tunedTo(15);
        equal("two pending shifts leave saved channel intact", nv.get(1)[0x46] & 255, 26);
        call(0x32be8);
        equal("first callback saves the current channel", nv.get(1)[0x46] & 255, 15);
    }

    private void managementChannelUpdate() throws Exception {
        initialize();
        nv.clear();
        int message = call(0x14c8);
        write(message + 0xc, 4, BUFFER);
        write(BUFFER + 1, 4, 1 << 15);
        write(BUFFER + 5, 1, 0xfe); // Mgmt_NWK_Update_req channel change.
        write(BUFFER + 6, 1, 9);
        write(0x847e6a, 2, 55);
        write(0x847e6c, 2, 3);
        write(CLOCK, 4, 0);
        callUntil(0x39a0c, 0x2b3cc, message);
        equal("delayed channel switch", reg("r0"), 0x37065);
        equal("requested channel", reg("r1"), 15);
        equal("delay in microseconds", reg("r2"), 46080);
        resumeUntil(RETURN);
        equal("network update ID changed immediately", read(0x847e74, 1), 9);
        tick(46080 * 16 - 1);
        tunedTo(HOME_CHANNEL);
        equal("transmissions before retune", read(0x847e6a, 2), 55);
        equal("failures before retune", read(0x847e6c, 2), 3);
        tick(46080 * 16);
        tunedTo(15);
        equal("transmissions after retune", read(0x847e6a, 2), 0);
        equal("failures after retune", read(0x847e6c, 2), 0);
        if (nv.containsKey(1)) throw new IllegalStateException("management update saved inline");
        call(0x32be8);
        equal("persisted new channel", nv.get(1)[0x46] & 255, 15);
        equal("persisted update ID", nv.get(1)[0x74] & 255, 9);
    }

    private void restartAfterChannelShift(boolean runSave) throws Exception {
        initialize();
        nv.clear();
        call(0x32958); // Seed the saved network with channel 20.
        call(0x370d0, 15);
        tunedTo(15);
        if (runSave) call(0x32be8);
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        call(0x32618);
        callUntil(0x329dc, 0x45480); // Factory startup has loaded the saved record.
        equal("existing network selected at startup", reg("r0"), 0);
        equal("channel from saved network after restart", read(CHANNEL, 1), runSave ? 15 : HOME_CHANNEL);
    }

    @Override public void run() throws Exception {
        try {
            configuredScanDuration();
            channelShift();
            managementChannelUpdate();
            restartAfterChannelShift(false);
            restartAfterChannelShift(true);
            repeatedDiscovery(true);
            repeatedDiscovery(false);
            linkQuality();
            scan(new int[]{15}, 0, true);
            scan(new int[]{15}, 3, true);
            scan(new int[]{11, 15, 26}, 3, true);
            scan(new int[]{11, 15, 26}, 3, false);
            scan(new int[]{11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26}, 3, true);
            rejoin(false);
            rejoin(true);
            println("PASS factory channel scan");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
