// Exercise factory retuning and orphan-scan completion at the MAC boundary.
// @category C01Z
public class C01ZRadioRetune extends C01ZChannelScan {
    private static final int MODE = 0x847938, FREQUENCY = 0x801244;
    private static final int CONTROL = 0x800f02, RX_ENABLE = 0x800428;
    private static final int TX = 0, RX = 1, AUTO = 2, OFF = 3;

    private void sameChannel() throws Exception {
        initialize();
        for (int mode : new int[]{TX, RX, AUTO, OFF}) {
            // Exercise all four hardware modes at the low-level radio interface.
            call(0x1278, mode, 50);
            write(FREQUENCY, 2, 0xc000);
            write(CONTROL, 1, 0xff);
            write(RX_ENABLE, 1, 0xa0);
            call(0x4539c, HOME_CHANNEL);
            tunedTo(HOME_CHANNEL);
            equal("frequency register preserves top bits", read(FREQUENCY, 2) >>> 14, 3);
            equal("transceiver mode retained", read(MODE, 1), mode);
            int[] control = {0x55, 0x65, 0xcf, 0x45};
            equal("mode control reapplied", read(CONTROL, 1), control[mode]);
            equal("receive enable after retune", read(RX_ENABLE, 1), mode == RX ? 0xa1 : 0xa0);
        }
    }

    private void factoryNewChannel(boolean enable) throws Exception {
        initialize();
        call(0xac4, OFF);
        write(0x847e18, 2, 0x53ab);
        write(0x847e1a, 2, 0x27ce);
        write(0x847e64, 4, -1);
        for (int i = -1; i <= 8; i++) write(0x84da10 + i, 1, 0xa6);
        call(0x48490, enable ? 8 : 0, 16);
        equal("copied local PAN", read(0x847e64, 2), 0x53ab);
        equal("copied local address", read(0x847e66, 2), 0x27ce);
        for (int i = -1; i <= 8; i++)
            equal("eight-byte startup clear", read(0x84da10 + i, 1), i < 0 || i == 8 ? 0xa6 : 0);
        tunedTo(enable ? 16 : HOME_CHANNEL);
        equal("startup PHY mode", call(0x2f5c4), enable ? RX : OFF);
    }

    private void greenPowerChannel(boolean confirmEarly) throws Exception {
        initialize();
        int context = 0x843544;
        write(context + 0xe, 4, 0x12345678);
        write(context + 0x12, 2, 0x1234);
        call(0x354bc);
        equal("proxy destination default", read(context + 0xe, 2), 0xfffe);
        equal("proxy interval default", read(context + 0x10, 2), 180);
        equal("proxy flags cleared", read(context + 0x12, 2), 0);
        call(0x35518, HOME_CHANNEL - 11, HOME_CHANNEL - 11);
        equal("no timer on matching channel", read(context, 4), 0);
        int start = read(CLOCK, 4);
        call(0x35518, HOME_CHANNEL - 11, 4);
        tunedTo(15);
        int timer = read(context, 4);
        equal("proxy channel expiry", read(timer, 4), 0x36021);
        int period = 5 * 16000000;
        equal("channel excursion period", read(timer + 8, 4), period);
        call(0x35518, 0xa0 | (21 - 11), 12);
        tunedTo(15);
        equal("overlap keeps original timer", read(context, 4), timer);
        equal("latest return channel", read(context + 0x15, 1), 21);
        tick(start + period - 1);
        tunedTo(15);
        if (confirmEarly) {
            call(0x354f8, 0xbf04);
            tunedTo(15);
            call(0x354f8, 0xbf05);
            tunedTo(21);
        }
        tick(start + period);
        tunedTo(21);
        equal("timer handle cleared", read(context, 4), 0);
        boolean queued = call(0x32a74, 0, BUFFER) != 0;
        if (queued == confirmEarly) throw new IllegalStateException("unexpected Green Power queue state");
        if (queued) {
            equal("expiry posts queue handler", read(BUFFER, 4), 0x35025);
            int request = read(BUFFER + 4, 4);
            equal("expiry requests queue operation", read(request + 0x10, 1), 1);
            equal("expiry has empty payload", read(request + 0x15, 1), 0);
        }
    }

    private enum Tables { EMPTY, FULL_ADDRESS_MAP, ONE_NEIGHBOR_SLOT, FULL_NEIGHBORS }

    private void fillTables(Tables tables) throws Exception {
        if (tables == Tables.FULL_ADDRESS_MAP) {
            int status = 0;
            for (int i = 1; i <= 256 && status == 0; i++) status = mapFixturePeer(i);
            equal("address map exhausted", status, 0xc7);
        }
        if (tables == Tables.FULL_NEIGHBORS || tables == Tables.ONE_NEIGHBOR_SLOT) {
            int limit = read(0x84347c, 1);
            equal("factory neighbor limit", limit, 26);
            int count = tables == Tables.FULL_NEIGHBORS ? limit : limit - 1;
            fillNeighborTableWithChildren(count);
        }
    }

    private void applicationResult(int request, int networkStatus, boolean installed) throws Exception {
        // Restore the callback pointers installed by router startup and test the idle BDB phase.
        call(0x36e3c, 0x59324);
        write(0x847904, 4, 0x843498);
        write(0x84791f, 1, 0);
        write(0x847a5c, 1, 0x40);
        write(0x847922, 1, HOME_CHANNEL);
        nv.put(0x204, new byte[0x51]); // Stored and live stack settings agree for this case.
        boolean success = networkStatus == 0;
        call(0x37820, request);
        equal("orphan result forwarded to ZDO", read(request, 1), success ? 0 : 0x90);
        if (success) {
            equal("confirmed channel", read(request + 1, 1), HOME_CHANNEL);
            equal("local short address", read(request + 4, 2), 0x3333);
        }
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing ZDO completion");
        equal("ZDO completion target", read(BUFFER, 4), 0x36d79);
        equal("ZDO completion payload", read(BUFFER + 4, 4), request);
        if (success) {
            callUntil(0x36d78, 0x36ccc, request);
            resumeUntil(0x37938);
            equal("permit-join duration from configuration", reg("r0"), read(0x8483c0, 1));
            resumeUntil(0x36e38);
        } else {
            callUntil(0x36d78, 0x36e38, request);
        }
        equal("success sets ZDO flag and preserves other bits", read(0x847a5c, 1), success ? 0x48 : 0x40);
        equal("joined bit before BDB notification", read(0x847ddd, 1) & 4, success ? 4 : 0);
        equal("join substate cleared", read(0x847ddf, 1) & 0xf0, 0);
        equal("registered BDB handler", reg("r3"), 0x47b65);
        resumeUntil(RETURN);
        int commissioningStatus = success ? 0 : 0x0b;
        equal("BDB result", read(0x847920, 1), commissioningStatus);
        equal("BDB network flag", read(0x847eb6, 1), success ? 1 : 0);
        equal("result buffer released", read(request + 0xc3, 1) & 1, 0);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing BDB event");
        equal("commissioning event dispatcher", read(BUFFER, 4), 0x30931);
        equal("commissioning result event", read(BUFFER + 4, 4), 7);
        callUntil(0x30930, 0x4772c, 7);
        equal("application callback", reg("r3"), 0x30ce1);
        equal("application receives status", reg("r0"), commissioningStatus);
        resumeUntil(RETURN);
        equal("parent after application callback", call(0x53fdc), installed ? 0x2222 : 0xfffe);
        equal("commissioning poll armed", read(0x845104 + 2, 1), success ? 1 : 0);
        if (success) equal("poll dispatcher", read(0x845250 + 16, 4), 0x260bd);
    }

    private void orphanScan(int before, int during, boolean accepted, int exponent, Tables tables) throws Exception {
        initialize();
        // Load the response-wait setting from the same ROM defaults used by 0x453BC.
        write(0x847e3d, 1, read(0x5a0a8 + 0x3d, 1));
        equal("factory response-wait setting", read(0x847e3d, 1), 32);
        call(0xac4, before);
        int request = call(0x14c8);
        write(request + 8, 4, (1 << 15) | (1 << 19));
        write(request + 12, 1, 1); // Network join method 1 selects a MAC orphan scan.
        write(request + 13, 1, exponent);
        call(0x53b58); // Empty neighbor table.
        call(0x4f9d0); // Initialize the address map.
        fillTables(tables);
        write(0x847e04, 4, 0x23456789);
        write(0x847e08, 4, 0x02123456);
        write(0x847e16, 2, 0x2222);
        write(0x847e66, 2, 0x3333);
        int start = read(CLOCK, 4);
        equal("queued network join request", call(0x32c14, 3, 0x7d, request), 0);
        call(0x4f5e8);
        equal("network orphan-scan state", read(0x847ddf, 1) & 0xf0, 0x80);
        callUntil(0x45528, 0x46d68);
        equal("MAC scan type", read(request + 4, 1), 3);
        resumeUntil(RETURN);
        tunedTo(15);
        equal("saved PHY state", read(0x84d68e, 1), before);
        int timer = read(0x84d68f, 4);
        int period = 32 * 15360 * 16;
        equal("orphan timer period", read(timer + 8, 4), period);
        // Exercise scan cleanup with a known radio state at the end of the dwell.
        call(0xac4, during);
        if (accepted) call(0x46d5c); // Entry called after the MAC accepts realignment.
        tick(start + period - 1);
        tunedTo(15);
        equal("scan remains active until timer", read(STATE, 1), 3);
        tick(start + period);
        if (!accepted) {
            tunedTo(19);
            tick(start + 2 * period);
            tunedTo(19);
            equal("still scanning after cursor reaches end", read(STATE, 1), 3);
            tick(start + 3 * period);
        }
        tunedTo(HOME_CHANNEL);
        equal("scan finished", read(STATE, 1), 0);
        equal("timer released", read(0x84d68f, 4), 0);
        int expected = before == RX ? RX : during;
        equal("hardware mode after home-channel retune", read(MODE, 1), expected);
        equal("MAC-visible PHY state", call(0x2f5c4), expected);
        callUntil(0x4f5e8, 0x5328c);
        equal("network received scan confirmation", reg("r0"), request);
        equal("scan status", read(request, 1), accepted ? 0 : 0xea);
        if (tables == Tables.FULL_NEIGHBORS) {
            resumeUntil(0x53354); // Instruction immediately following neighbor insertion.
            equal("parent insertion failed", reg("r0"), 0);
            equal("protected children retained", read(0x849661, 1), 26);
        }
        resumeUntil(RETURN);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing join confirmation");
        equal("join completion callback", read(BUFFER, 4), 0x37821);
        equal("join completion buffer", read(BUFFER + 4, 4), request);
        int status = accepted ? 0 : 0xea;
        if (tables == Tables.FULL_ADDRESS_MAP) status = 0xc4;
        equal("network join status", read(request + 2, 1), status);
        boolean installed = accepted && (tables == Tables.EMPTY || tables == Tables.ONE_NEIGHBOR_SLOT);
        equal("installed parent", call(0x53fdc), installed ? 0x2222 : 0xfffe);
        applicationResult(request, status, installed);
    }

    @Override public void run() throws Exception {
        try {
            sameChannel();
            factoryNewChannel(false);
            factoryNewChannel(true);
            greenPowerChannel(false);
            greenPowerChannel(true);
            orphanScan(RX, OFF, true, 0, Tables.EMPTY);
            orphanScan(OFF, RX, true, 7, Tables.FULL_ADDRESS_MAP);
            orphanScan(TX, RX, false, 3, Tables.EMPTY);
            orphanScan(RX, RX, true, 3, Tables.ONE_NEIGHBOR_SLOT);
            orphanScan(RX, RX, true, 3, Tables.FULL_NEIGHBORS);
            println("PASS factory radio retune and orphan scan");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
