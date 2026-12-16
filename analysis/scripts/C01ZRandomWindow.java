// Replay Color Control 0xF7 and the local timer that applies its lighting windows.
// @category C01Z
public class C01ZRandomWindow extends C01ZWindowFixture {
    private static final int HANDLE = 0x843dfc, SETTINGS = 0x847cc0, ON = 0x847b28;
    private static final int SAVE_SLOT = 63;
    private void boot() throws Exception {
        initializeClock();
        call(0x1b728);
        int handle = read(HANDLE, 4);
        equal("minimum command payload", read(handle + 4, 4), 14);
        equal("row size", read(handle + 8, 4), 12);
        equal("start callback", read(handle + 28, 4), 0x1b3c9);
        equal("stop callback", read(handle + 32, 4), 0x1b4cd);
        equal("row decoder", read(handle + 36, 4), 0x1b511);
    }

    private int[] row(int mask, int start, int end) {
        return new int[]{0,12,1,mask,start >>> 8,start & 255,end >>> 8,end & 255,0,0,0,0,70,0};
    }

    private void configure(int[] payload) throws Exception {
        cluster = 0x0300;
        int message = prepareIndication(2, 0x1234, 0x11, 0xf7, payload);
        callUntil(0x3f754, 0x10244, message);
        resumeUntil(0x1ec08);
        resumeUntil(0x1b510);
        resumeUntil(RETURN);
        equal("accepted payload length", read(SETTINGS, 1), payload.length);
        equal("deferred save armed", read(ACTIVE + SAVE_SLOT, 1), 1);
        equal("save delay", read(TIMERS + SAVE_SLOT * 8 + 4, 4), 5000);
    }

    private void inRange(String name, int value, int low, int high) {
        if (value < low || value > high)
            throw new IllegalStateException(name + " got " + value + " outside " + low + ".." + high);
    }

    private void commitWindow() throws Exception {
        equal("pending settings save", read(ACTIVE + SAVE_SLOT, 1), 1);
        equal("save callback", read(TIMERS + SAVE_SLOT * 8, 4), 0x1b2bd);
        call(0x1b2bc);
        equal("save timer stopped", read(ACTIVE + SAVE_SLOT, 1), 0);
        equal("saved settings slice", call(0x14b98, 0x100, 53, BUFFER), 400);
    }

    private void scheduled(boolean recurring, boolean manual) throws Exception {
        boot();
        setTime(7, 450); // Monday, before any eligible window.
        int[] payload = row(recurring ? 2 : 0, 480, 600);
        configure(payload);
        checkReport(0xf00a, payload);
        commitWindow();
        equal("settings store original start high byte", read(BUFFER + 7, 1), 1);
        equal("settings store original start low byte", read(BUFFER + 8, 1), 224);
        int handle = read(HANDLE, 4);
        equal("one installed window", read(handle + 12, 4), 1);
        int node = read(handle + 24, 4);
        int onMinute = read(node + 6, 2), offMinute = read(node + 8, 2);
        inRange("random start", onMinute, 482, 509);
        inRange("random end", offMinute, 570, 597);
        equal("stored white level", read(node + 14, 1), 70);
        equal("weekly mask", read(node + 5, 1), recurring ? 2 : 0);
        tick(0x1b1f4);
        setTime(7, 0);
        tick(0x1b1f0);
        equal("midnight retains computed start", read(node + 6, 2), onMinute);
        equal("midnight retains computed end", read(node + 8, 2), offMinute);
        write(ON, 1, 0);
        setTime(7, onMinute - 1);
        tick(0);
        equal("off before due", read(ON, 1), 0);
        setTime(7, onMinute);
        tick(0x1b3c8);
        equal("turns on", read(ON, 1), 1);
        equal("requested white level", read(ON + 2, 2), 700);
        if (manual) {
            cluster = 8;
            int message = prepareIndication(2, 0x1234, 1, 4, 192, 0, 0);
            callUntil(0x3f754, 0x1b7e4, message);
            resumeUntil(0x1b234);
            resumeUntil(RETURN);
            response(0x0b, 4, 0);
            equal("manual white level", read(ON + 2, 2), 756);
        }
        setTime(7, offMinute);
        tick(manual ? 0 : 0x1b4cc);
        equal("on/off at end of window", read(ON, 1), manual ? 1 : 0);
        if (manual) equal("manual brightness retained", read(ON + 2, 2), 756);
        equal("enable flag after stop", read(SETTINGS + 5, 1) & 1, recurring ? 1 : 0);
        if (!recurring) commitWindow();
        boot();
        equal("restored window length", read(SETTINGS, 1), 14);
        equal("enable after settings reload", read(SETTINGS + 5, 1) & 1, recurring ? 1 : 0);
        equal("restored requested minute", (read(SETTINGS + 7, 1) << 8) | read(SETTINGS + 8, 1), 480);
    }

    private void skippedMinute() throws Exception {
        boot();
        setTime(7, 450);
        configure(row(2, 480, 600));
        int node = read(read(HANDLE, 4) + 24, 4);
        int start = read(node + 6, 2), end = read(node + 8, 2);
        tick(0x1b1f4);
        write(ON, 1, 0);
        setTime(7, start - 1);
        tick(0);
        setTime(7, start + 1);
        tick(0);
        equal("clock correction past start leaves light off", read(ON, 1), 0);
        setTime(14, start);
        tick(0x1b3c8);
        setTime(14, end - 1);
        tick(0);
        setTime(14, end + 1);
        tick(0);
        equal("clock correction past end leaves light on", read(ON, 1), 1);
        setTime(15, end);
        tick(0);
        equal("Tuesday cannot finish a Monday row", read(ON, 1), 1);
        setTime(21, end);
        tick(0x1b4cc);
        equal("following Monday end can still finish", read(ON, 1), 0);
    }

    private void overlappingWindows() throws Exception {
        boot();
        setTime(7, 450);
        int[] first = row(2, 480, 600), second = row(2, 525, 660);
        second[12] = 40;
        int[] both = java.util.Arrays.copyOf(first, 26);
        System.arraycopy(second, 2, both, first.length, 12);
        configure(both);
        int handle = read(HANDLE, 4);
        equal("two windows installed", read(handle + 12, 4), 2);
        int a = read(handle + 24, 4), b = read(a, 4);
        int startA = read(a + 6, 2), endA = read(a + 8, 2);
        int startB = read(b + 6, 2), endB = read(b + 8, 2);
        if (!(startA < startB && startB < endA && endA < endB))
            throw new IllegalStateException("expected overlapping test windows");
        tick(0x1b1f4);
        write(ON, 1, 0);
        setTime(7, startA);
        tick(0x1b3c8);
        equal("first row sets brightness", read(ON + 2, 2), 700);
        setTime(7, startB);
        tick(0);
        equal("second start leaves brightness unchanged", read(ON + 2, 2), 700);
        setTime(7, endA);
        tick(0x1b4cc);
        equal("first end switches off during second window", read(ON, 1), 0);
        setTime(7, endB);
        tick(0);
        equal("second end leaves the light off", read(ON, 1), 0);
    }

    private void windowBounds() throws Exception {
        boot();
        setTime(7, 450);
        java.util.Set<Integer> starts = new java.util.HashSet<>();
        for (int seed = 1; seed <= 5; seed++) {
            write(0x84792c, 4, seed);
            write(0x847930, 4, 13 + seed);
            configure(row(2, 480, 510));
            int node = read(read(HANDLE, 4) + 24, 4);
            int start = read(node + 6, 2);
            inRange("thirty-minute window start", start, 482, 492);
            inRange("thirty-minute window end", read(node + 8, 2), 497, 507);
            starts.add(start);
        }
        if (starts.size() < 2) throw new IllegalStateException("different seeds gave only one start");
        configure(row(2, 1439, 119));
        int node = read(read(HANDLE, 4) + 24, 4);
        int start = read(node + 6, 2), end = read(node + 8, 2);
        inRange("start wraps to next day", start, 1, 28);
        inRange("end wraps to next day", end, 89, 116);
        equal("Monday moves to Tuesday", read(node + 5, 1), 4);
        write(ON, 1, 0);
        setTime(7, start);
        tick(0);
        equal("no action at Monday's matching minute", read(ON, 1), 0);
        setTime(8, start);
        tick(0x1b3c8);
        equal("Tuesday starts the light", read(ON, 1), 1);
        setTime(8, end);
        tick(0x1b4cc);
        equal("Tuesday stops the light", read(ON, 1), 0);
    }

    @Override public void run() throws Exception {
        try {
            for (boolean recurring : new boolean[]{false, true}) {
                scheduled(recurring, false);
                scheduled(recurring, true);
            }
            windowBounds();
            overlappingWindows();
            skippedMinute();
            println("PASS factory randomized lighting window");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
