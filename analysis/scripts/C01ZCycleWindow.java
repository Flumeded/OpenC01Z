// Replay Color Control 0xF8 from the APS indication through local timed output and storage.
// @category C01Z
public class C01ZCycleWindow extends C01ZWindowFixture {
    private static final int HANDLE = 0x843c88, RUN = 0x843c8c, SETTINGS = 0x843ca4;
    private static final int LIGHT = 0x847b28, SAVE_SLOT = 61, CYCLE_SLOT = 62;

    private void boot() throws Exception {
        initializeClock();
        cluster = 0x0300;
        call(0x19b5c);
        int handle = read(HANDLE, 4);
        equal("minimum payload length", read(handle + 4, 4), 18);
        equal("row width", read(handle + 8, 4), 16);
        equal("start callback", read(handle + 28, 4), 0x1975d);
        equal("stop callback", read(handle + 32, 4), 0x19891);
        equal("decode callback", read(handle + 36, 4), 0x19a5d);
    }

    private int[] row(int mask) {
        // 08:00 to 08:10, two minutes on, three off, 70% white brightness.
        return new int[]{0,16,1,mask,1,224,1,234,0,2,0,3,0,0,0,0,70,0};
    }

    private int[] configure(int mask) throws Exception {
        int[] bytes = row(mask);
        int message = prepareIndication(2, 0x1234, 0x11, 0xf8, bytes);
        callUntil(0x3f754, 0x10334, message);
        resumeUntil(0x19ae4);
        resumeUntil(0x1ec08);
        equal("indirect decoder target", reg("sl") & ~1, 0x19a5c);
        resumeUntil(0x19a5c);
        resumeUntil(RETURN);
        equal("command stored in RAM", read(SETTINGS, 1), bytes.length);
        int handle = read(HANDLE, 4);
        equal("one compiled row", read(handle + 12, 4), 1);
        int node = read(handle + 24, 4);
        equal("start minute", read(node + 6, 2), 480);
        equal("end minute", read(node + 8, 2), 490);
        equal("deferred save active", read(ACTIVE + SAVE_SLOT, 1), 1);
        equal("deferred save delay", read(TIMERS + 8 * SAVE_SLOT + 4, 4), 5000);
        checkReport(0xf00b, bytes);
        return bytes;
    }

    private void sample(int minute, int second, int expected) throws Exception {
        setTime(7, minute, second);
        equal("cycle timer callback", read(TIMERS + CYCLE_SLOT * 8, 4), 0x198dd);
        call(0x198dc);
        equal("OnOff at minute " + minute + " second " + second, read(LIGHT, 1), expected);
    }

    private void commit() throws Exception {
        equal("pending save", read(ACTIVE + SAVE_SLOT, 1), 1);
        equal("installed save callback", read(TIMERS + 8 * SAVE_SLOT, 4), 0x19651);
        call(0x19650);
        equal("save complete", read(ACTIVE + SAVE_SLOT, 1), 0);
        equal("marked settings slice readable", call(0x14b98, 0xbb, 68, BUFFER), 400);
    }

    private void cycle(boolean repeating, boolean initiallyOn) throws Exception {
        boot();
        setTime(7, 450);
        int[] bytes = configure(repeating ? 2 : 0);
        commit();
        boot();
        equal("restored configuration length", read(SETTINGS, 1), bytes.length);
        for (int i = 0; i < bytes.length; i++)
            equal("saved row byte", read(SETTINGS + 2 + i, 1), bytes[i]);
        equal("restored row count", read(read(HANDLE, 4) + 12, 4), 1);
        setTime(7, 450);
        tick(0x196d4);
        write(LIGHT, 1, initiallyOn ? 1 : 0);
        write(LIGHT + 2, 2, 420);
        setTime(7, 480);
        tick(0x1975c);
        equal("previous OnOff remembered", read(RUN + 5, 1), initiallyOn ? 1 : 0);
        equal("cycle active", read(RUN + 2, 1), 1);
        equal("initial on duration", read(RUN + 12, 2), 2);
        equal("initial off duration", read(RUN + 14, 2), 3);
        equal("cycle turns on", read(LIGHT, 1), 1);
        equal("preset white brightness", read(LIGHT + 2, 2), 700);
        sample(480, 0, 1);
        sample(481, 59, 1);
        sample(482, 0, 0);
        sample(482, 1, 0);
        sample(484, 59, 0);
        sample(485, 0, 1);
        sample(485, 1, 1);
        setTime(7, 490);
        tick(0x19890);
        equal("window restores previous OnOff", read(LIGHT, 1), initiallyOn ? 1 : 0);
        equal("window end retains cycle brightness", read(LIGHT + 2, 2), 700);
        equal("cycle timer stopped", read(ACTIVE + CYCLE_SLOT, 1), 0);
        equal("row enabled after end", read(SETTINGS + 4, 1) & 1, repeating ? 1 : 0);
        if (!repeating) {
            commit();
            boot();
            equal("one-shot disable persisted", read(SETTINGS + 4, 1) & 1, 0);
        }
    }

    private void interruptedEdit() throws Exception {
        boot();
        setTime(7, 450);
        configure(2);
        commit();
        configure(4); // A Tuesday replacement has reached RAM and its report queue.
        boot(); // Lose power before the pending callback.
        equal("previous Monday row retained", read(SETTINGS + 5, 1), 2);
        setTime(7, 450);
        tick(0x196d4);
        write(LIGHT, 1, 0);
        setTime(7, 480);
        tick(0x1975c);
        cluster = 8;
        int message = prepareIndication(2, 0x1234, 0x11, 4, 192, 0, 0);
        callUntil(0x3f754, 0x19c0c, message);
        resumeUntil(0x195c8);
        resumeUntil(RETURN);
        equal("manual brightness accepted", read(LIGHT + 2, 2), 756);
        equal("cycle interrupted", read(RUN + 2, 1), 0);
        equal("cycle timer cancelled", read(ACTIVE + CYCLE_SLOT, 1), 0);
        setTime(7, 490);
        tick(0);
        equal("window end preserves manual OnOff", read(LIGHT, 1), 1);
        equal("window end preserves manual brightness", read(LIGHT + 2, 2), 756);
    }

    private void saveDeadline() throws Exception {
        boot();
        setTime(7, 450);
        configure(2);
        commit();
        configure(4);
        for (int millis : new int[]{1, 4999}) {
            write(0x800740, 4, millis * 16000);
            call(0x2b53c);
        }
        equal("read before save deadline", call(0x14b98, 0xbb, 68, BUFFER), 400);
        equal("Monday survives until save", read(BUFFER + 5, 1), 2);
        for (int millis = 5000; millis <= 5010; millis++) {
            write(0x800740, 4, millis * 16000);
            call(0x2b53c);
        }
        equal("scheduled settings save finished", read(ACTIVE + SAVE_SLOT, 1), 0);
        boot();
        equal("Tuesday survives after scheduled commit", read(SETTINGS + 5, 1), 4);
    }

    private void fourRows() throws Exception {
        boot();
        int[] bytes = new int[66];
        bytes[1] = 16;
        for (int i = 0; i < 4; i++) {
            int[] row = row(2 << i);
            row[16] = 40 + i * 10;
            System.arraycopy(row, 2, bytes, 2 + i * 16, 16);
        }
        indicate(0x11, 0xf8, bytes);
        checkReport(0xf00b, bytes);
        commit();
        boot();
        int handle = read(HANDLE, 4);
        equal("four restored rows", read(handle + 12, 4), 4);
        int node = read(handle + 24, 4);
        for (int i = 0; i < 4; i++) {
            equal("row weekday bit", read(node + 5, 1), 2 << i);
            equal("row brightness", read(node + 18, 1), 40 + i * 10);
            node = read(node, 4);
        }
        equal("end of row list", node, 0);
    }

    private void callbackCadence() throws Exception {
        boot();
        setTime(7, 450);
        configure(2);
        tick(0x196d4);
        setTime(7, 480);
        tick(0x1975c);
        equal("first phase check delay", read(TIMERS + 8 * CYCLE_SLOT + 4, 4) - call(0x20bd8), 1000);
        for (int elapsed = 1; elapsed <= 311; elapsed += 10) {
            int on = elapsed < 121 || elapsed >= 301 ? 1 : 0;
            sample(480 + elapsed / 60, elapsed % 60, on);
            equal("subsequent check delay", read(TIMERS + 8 * CYCLE_SLOT + 4, 4) - call(0x20bd8), 10000);
        }
    }

    private void backwardClock() throws Exception {
        boot();
        setTime(7, 450);
        configure(2);
        tick(0x196d4);
        setTime(7, 480);
        tick(0x1975c);
        sample(480, 0, 1);
        sample(478, 1, 1); // The absolute difference is still one second short.
        sample(478, 0, 0);
    }

    private void restartDuringWindow() throws Exception {
        boot();
        setTime(7, 450);
        configure(2);
        commit();
        tick(0x196d4);
        setTime(7, 480);
        tick(0x1975c);
        sample(480, 0, 1);
        sample(482, 0, 0); // Power cut while the scheduled output is off.
        boot();
        setTime(7, 483);
        tick(0x196d4);
        equal("saved weekly row still enabled", read(SETTINGS + 4, 1) & 1, 1);
        equal("phase after first clock sync mid-window", read(RUN + 2, 1), 0);
        equal("phase timer after resync", read(ACTIVE + CYCLE_SLOT, 1), 0);
        setTime(7, 485);
        tick(0);
        equal("second on phase skipped after reboot", read(RUN + 2, 1), 0);
        setTime(7, 490);
        tick(0);
        equal("end of missed window", read(ACTIVE + CYCLE_SLOT, 1), 0);
        setTime(14, 480);
        tick(0x1975c);
        equal("following Monday starts normally", read(RUN + 2, 1), 1);
    }

    @Override public void run() throws Exception {
        try {
            cycle(true, false);
            cycle(false, true);
            interruptedEdit();
            restartDuringWindow();
            saveDeadline();
            backwardClock();
            callbackCadence();
            fourRows();
        } finally { if (cpu != null) cpu.dispose(); }
        println("PASS factory repeating on/off window");
    }
}
