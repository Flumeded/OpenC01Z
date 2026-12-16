// Build the reporting rules selected by the stock light profile and read them through ZCL.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZReportingDefaults extends C01ZZclFixture {
    private int cluster;
    private byte[] persistedFlash;
    @Override protected boolean useFactoryNvDriver() { return true; }
    @Override protected int clusterId() { return cluster; }
    @Override protected boolean useFactoryApplicationHeap() { return true; }

    private void start(String mode, int selector, int profileCount) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        if (persistedFlash == null) initializeErasedNetworkFlash();
        else cpu.writeMemory(toAddr(NETWORK_FLASH), persistedFlash);
        startup(mode, selector);
        // Continue the profile selector exactly where the common fixture stops it.
        equal("profile rule count passed by the selector", reg("r6"), profileCount);
        callUntil(0x1227a, 0x12286);
        equal("staged rules predicate", call(0x243ec), 1);
        equal("staged rule count", read(0x845cfd, 1), profileCount + 1);
        equal("rules enabled", read(0x847fdf, 1), 1);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x25104);
        equal("temporary table released", read(0x845cf8, 4), 0);
    }

    private void check(int clusterId, int attribute, int type, int min, int max, int change) throws Exception {
        cluster = clusterId;
        int slot = call(0x3fa0c, 1, clusterId, attribute);
        if (slot == 0) throw new IllegalStateException("missing reporting rule " + clusterId + "/" + attribute);
        equal("endpoint profile", read(slot, 2), 0x104);
        indicate(0, 8, 0, attribute & 255, attribute >>> 8);
        int lo = min & 255, hi = min >>> 8, lmax = max & 255, hmax = max >>> 8;
        if (type == 0x10) response(9, 0, 0, attribute, 0, type, lo, hi, lmax, hmax);
        else if (type == 0x21) response(9, 0, 0, attribute, 0, type, lo, hi, lmax, hmax, change, 0);
        else response(9, 0, 0, attribute, 0, type, lo, hi, lmax, hmax, change);
    }

    private void stockDefaults() throws Exception {
        check(6, 0, 0x10, 1, 65534, 0);
        check(8, 0, 0x20, 1, 65534, 1);
        check(0, 1, 0x20, 1, 150, 0);
    }

    private void singleChannel() throws Exception {
        start("c", 0, 2);
        try {
            equal("factory single-channel occupied slots", read(0x8483e8, 1), 3);
            stockDefaults();
            cluster = 8;
            indicate(0, 6, 0, 0, 0, 0x20, 2, 0, 5, 0, 10);
            response(7, 0, 0, 0, 0);
            check(8, 0, 0x20, 2, 5, 10);
            persistedFlash = cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH);
        } finally { cpu.dispose(); }
        start("c", 0, 2); // Preserve emulated NV across a CPU reboot.
        try {
            check(8, 0, 0x20, 2, 5, 10);
            call(0x245b8);
            equal("occupied slots after reporting reset", read(0x8483e8, 1), 3);
            stockDefaults();
        } finally { cpu.dispose(); }
    }

    @Override public void run() throws Exception {
        singleChannel();
        String[] modes = {"cw", "rgb", "rgbc", "rgbcw"};
        int[] counts = {3, 6, 7, 7};
        for (int i = 0; i < modes.length; i++) {
            persistedFlash = null;
            start(modes[i], i + 1, counts[i]);
            try {
                equal("occupied profile slots", read(0x8483e8, 1), counts[i] + 1);
                stockDefaults();
                if (i != 1) check(0x300, 7, 0x21, 1, 65534, 1);
                if (i != 0) {
                    for (int attr : new int[]{0, 1}) check(0x300, attr, 0x20, 1, 65534, 1);
                    for (int attr : new int[]{3, 4}) check(0x300, attr, 0x21, 1, 65534, 1);
                }
            } finally { cpu.dispose(); }
        }
        println("PASS factory reporting defaults");
    }
}
