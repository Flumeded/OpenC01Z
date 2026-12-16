// Replay vendor schedule configuration, local execution and clock corrections.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

public class C01ZLightSchedules extends C01ZZclFixture {
    private static final int DIM = 0x843e6c, WAKE = 0x843f08, ON = 0x847b28;
    private static final int DIM_RUN = 0x843ec4, WAKE_RUN = 0x843ee4, ACTIVE = 0x845104;
    private static final int[] HANDLERS = {0xe114, 0xe0dc, 0xe0a4, 0xe068, 0xe030, 0xdff8, 0xdfc0, 0xdf84};
    private static final LocalDateTime EPOCH = LocalDateTime.of(2000, 1, 1, 0, 0);
    private static final LocalDateTime MONDAY = LocalDateTime.of(2019, 1, 7, 8, 0);
    private int cluster;
    @Override protected int clusterId() { return cluster; }

    private void boot() throws Exception {
        if (cpu != null) cpu.dispose();
        cluster = 0x0300;
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
    }

    private int entry(int index) { return read(0x84779c, 4) + index * 28; }

    private int[] config(boolean wake, int count) {
        int width = wake ? 12 : 11;
        int[] message = new int[2 + width * count];
        message[1] = count;
        for (int i = 0; i < count; i++) {
            int p = 2 + width * i;
            message[p] = 1;
            message[p + 1] = i == 0 ? 2 : 0; // Monday, or all days for the other entries.
            message[p + 2] = 1; // Five minutes.
            message[p + 3] = 8 + i;
            message[p + 4] = wake ? 2 : 0;
            message[p + 9] = 80;
        }
        return message;
    }

    private void configure(boolean wake, int[] message) throws Exception {
        int base = wake ? WAKE : DIM;
        indicate(0x11, wake ? 0xf5 : 0xf4, message);
        for (int i = 0; i < message.length; i++) equal("applied command byte", read(base + i, 1), message[i]);
        checkReport(wake ? 0xf008 : 0xf007, message);
    }

    private void checkReport(int attribute, int[] message) throws Exception {
        int queue = read(0x847f14, 4);
        int report = 0;
        int count = call(0x30ef0, queue);
        for (int i = 0; i < count; i++) {
            int slot = (read(queue + 5, 1) + i) % read(queue + 4, 1);
            int candidate = read(read(queue, 4) + 4 * slot, 4);
            if (read(candidate + 0x20, 2) == attribute) report = candidate;
        }
        if (report == 0) throw new IllegalStateException("schedule report missing");
        equal("report type", read(report + 0x22, 1), 0x48);
        equal("report data size", read(report + 0x24, 1), message.length);
        for (int i = 0; i < message.length; i++) equal("report payload", read(report + 0x25 + i, 1), message[i]);
        equal("encode schedule report", call(0x25538, report), 0);
        equal("encoded wire attribute low byte", outboundFrame[3] & 255, attribute & 255);
        equal("encoded wire attribute high byte", outboundFrame[4] & 255, attribute >>> 8);
        equal("report wire length", outboundFrame.length, 7 + message.length);
        equal("length-prefixed schedule bytes", outboundFrame[6] & 255, message.length);
        for (int i = 0; i < message.length; i++) equal("encoded schedule byte", outboundFrame[7 + i] & 255, message[i]);
    }

    private void checkTables() {
        equal("eight compiled schedules", read(0x8477b0, 1), 8);
        for (int i = 0; i < 8; i++) {
            int slot = entry(i);
            equal("factory callback", read(slot + 12, 4), HANDLERS[i] + 1);
            equal("weekly schedule", read(slot, 1), 1);
            equal("converted weekday mask", read(slot + 8, 1), (i % 4 == 0) ? 1 : 127);
            equal("action hour", read(slot + 4, 1), (i < 4 ? 8 : 7) + i % 4);
            equal("action minute", read(slot + 5, 1), i < 4 ? 0 : 57);
        }
    }

    private void actions() throws Exception {
        for (int i = 0; i < 8; i++) {
            boolean wake = i >= 4;
            int run = wake ? WAKE_RUN : DIM_RUN;
            int timer = wake ? 52 : 50;
            int enabled = (wake ? WAKE : DIM) + 2 + (i % 4) * (wake ? 12 : 11);
            // A repeating entry keeps its enable flag when its action starts.
            write(enabled + 1, 1, 2);
            write(run + 3, 1, 255);
            write(ON, 1, wake ? 1 : 0);
            call(HANDLERS[i]);
            equal("opposite lamp state ignores action", read(run + 3, 1), 255);
            write(ON, 1, wake ? 0 : 1);
            call(HANDLERS[i]);
            equal("selected action index", read(run + 3, 1), i % 4);
            equal("action timer armed", read(ACTIVE + timer, 1), 1);
            equal("initial delay", read(0x845250 + timer * 8 + 4, 4), 1000);
            call(0x20acc, timer);
        }
    }

    private void coincidentRows(boolean initiallyOn) throws Exception {
        boot();
        for (boolean wake : new boolean[]{false, true}) {
            int[] message = config(wake, 4);
            int width = wake ? 12 : 11;
            for (int row = 0; row < 4; ++row) {
                int p = 2 + row * width;
                message[p + 1] = 2;  // All rows repeat on Monday.
                message[p + 3] = 8;
                message[p + 4] = wake ? 5 : 0; // Five-minute wake lead.
                message[p + 9] = 20 + 10 * row;
            }
            configure(wake, message);
        }
        write(ON, 1, initiallyOn ? 1 : 0);
        for (int i = 0; i < 8; ++i) {
            equal("coincident callback", read(entry(i) + 12, 4), HANDLERS[i] | 1);
            equal("coincident hour", read(entry(i) + 4, 1), 8);
            equal("coincident minute", read(entry(i) + 5, 1), 0);
        }
        setTime(MONDAY);
        for (int i = 0; i < 8; ++i)
            equal("recorded occurrence for row " + i, read(entry(i) + 16, 2), 2019);
        equal("dim timer after collision", read(ACTIVE + 50, 1), initiallyOn ? 1 : 0);
        equal("wake timer after collision", read(ACTIVE + 52, 1), initiallyOn ? 0 : 1);
        int runtime = initiallyOn ? DIM_RUN : WAKE_RUN;
        equal("last eligible row selected", read(runtime + 3, 1), 3);
        for (int i = 0; i < 31; ++i) call(initiallyOn ? 0x1c4d4 : 0x1cc20);
        equal("last row final brightness", read(runtime + 8, 2), initiallyOn ? 10 : 500);
        equal("lamp after coincident actions", read(ON, 1), initiallyOn ? 0 : 1);
    }

    private void longWakeLead(int finishHour, int compiledHour, boolean starts) throws Exception {
        boot();
        int[] message = config(true, 1);
        message[4] = 15;  // 75 minutes before the requested finish.
        message[5] = finishHour;
        message[6] = 45;
        configure(true, message);
        equal("long wake compiled hour", read(entry(0) + 4, 1), compiledHour);
        equal("long wake compiled minute", read(entry(0) + 5, 1), 90);
        write(ON, 1, 0);
        write(WAKE_RUN + 3, 1, 255);
        LocalDateTime expected = MONDAY.withHour(finishHour).withMinute(45).minusMinutes(75);
        setTime(expected.minusSeconds(1));
        equal("wake idle before intended start", read(ACTIVE + 52, 1), 0);
        setTime(expected);
        equal("long wake selected row", read(WAKE_RUN + 3, 1), starts ? 0 : 255);
        equal("long wake timer at intended start", read(ACTIVE + 52, 1), starts ? 1 : 0);
    }

    private void setTime(LocalDateTime when) throws Exception {
        write(BUFFER, 2, 7);
        write(BUFFER + 2, 1, 0);
        write(BUFFER + 3, 1, 0x23);
        write(BUFFER + 4, 4, (int)ChronoUnit.SECONDS.between(EPOCH, when));
        call(0x24760, 10, BUFFER, 8);
    }

    private void timedProfile() throws Exception {
        boot();
        configure(false, config(false, 1));
        configure(true, config(true, 1));
        // Three nine-byte phases, including two distinct records scheduled at the same minute.
        int[] phases = {0,1,0,127,3, 1,20,30,0,0,0,0,75,0, 1,6,15,0,0,0,0,35,0, 1,20,30,0,0,0,0,95,0};
        indicate(0x11, 0xf6, phases);
        checkReport(0xf009, phases);
        equal("saved daily profile", call(0x1bf4c, BUFFER), 0);
        equal("persisted phase count", read(BUFFER + 4, 1), 3);
        int[] hours = {6, 20, 20}, levels = {35, 75, 75};
        for (int i = 0; i < 3; i++) {
            equal("phase order", read(BUFFER + 6 + i * 9, 1), hours[i]);
            equal("first matching phase retained for duplicate minute", read(BUFFER + 12 + i * 9, 1), levels[i]);
        }
        equal("timed profile disabled dim row", read(DIM + 2, 1), 0);
        equal("timed profile disabled wake row", read(WAKE + 2, 1), 0);
        equal("dim table save scheduled", read(ACTIVE + 51, 1), 1);
        equal("wake table save scheduled", read(ACTIVE + 54, 1), 1);
        call(0x1c430);
        call(0x1cb6c);
        boot();
        call(0x1c8b4);
        call(0x1cfe0);
        call(0x1c214);
        equal("restored dim row disabled", read(DIM + 2, 1), 0);
        equal("restored wake row disabled", read(WAKE + 2, 1), 0);
        equal("restored phase schedule armed", read(ACTIVE + 57, 1), 1);
    }

    private void ramps(boolean wake) throws Exception {
        boot();
        int[] message = config(wake, 1);
        message[3] = 0; // One-shot row.
        if (wake) message[13] = 2; // Ten-minute hold before Off.
        configure(wake, message);
        int runtime = wake ? WAKE_RUN : DIM_RUN;
        int settings = wake ? WAKE : DIM;
        int tick = wake ? 0x1cc20 : 0x1c4d4;
        write(ON, 1, wake ? 0 : 1);
        call(HANDLERS[wake ? 4 : 0]);
        equal("one-shot is disabled as action starts", read(settings + 2, 1), 0);
        equal("read saved one-shot row", call(wake ? 0x1cb80 : 0x1c440, BUFFER), 0);
        equal("disabled flag persisted", read(BUFFER + 2, 1), 0);
        call(tick);
        equal("white target after first ramp step", read(runtime + 8, 2), wake ? 36 : 774);
        for (int i = 1; i <= 30; i++) call(tick);
        equal("white target after ramp", read(runtime + 8, 2), wake ? 800 : 10);
        equal("OnOff after ramp", read(ON, 1), wake ? 1 : 0);
        if (wake) {
            equal("hold timer active", read(ACTIVE + 53, 1), 1);
            equal("hold deadline in ms", read(0x845250 + 53 * 8 + 4, 4), 600000);
            call(0x1cabc);
            equal("off after hold", read(ON, 1), 0);
        }
    }

    private void interruptRecurringAction(boolean wake, boolean duringHold) throws Exception {
        boot();
        int[] row = config(wake, 1);
        if (duringHold) row[13] = 2;
        configure(wake, row);
        int timer = wake ? 52 : 50, tick = wake ? 0x1cc20 : 0x1c4d4;
        int schedule = wake ? WAKE : DIM;
        int runtime = wake ? WAKE_RUN : DIM_RUN;
        LocalDateTime occurrence = wake ? MONDAY.minusMinutes(3) : MONDAY;
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
        write(ON, 1, wake ? 0 : 1);
        setTime(occurrence);
        equal("weekly action started", read(ACTIVE + timer, 1), 1);
        for (int i = 0; i < (duringHold ? 31 : 1); i++) {
            equal("ramp tick scheduled", read(ACTIVE + timer, 1), 1);
            equal("registered ramp tick", read(0x845250 + timer * 8, 4), tick | 1);
            call(tick);
        }
        equal("hold state before manual command", read(ACTIVE + 53, 1), duringHold ? 1 : 0);
        cluster = 8;
        indicate(0x01, 4, 192, 0, 0);
        response(0x0b, 4, 0);
        equal("manual brightness applied", read(ON + 2, 2), 756);
        equal("ramp cancelled", read(ACTIVE + timer, 1), 0);
        equal("hold cancelled", read(ACTIVE + 53, 1), 0);
        equal("repeating row still enabled", read(schedule + 2, 1), 1);
        equal("weekly mask retained", read(schedule + 3, 1), 2);
        if (wake) {
            cluster = 6;
            indicate(0x01, 0);
            response(0x0b, 0, 0);
        }
        write(runtime + 3, 1, 255);
        setTime(occurrence.plusDays(1));
        equal("no action on Tuesday", read(runtime + 3, 1), 255);
        setTime(occurrence.plusWeeks(1));
        equal("same row starts next Monday", read(runtime + 3, 1), 0);
        equal("ramp rearmed", read(ACTIVE + timer, 1), 1);
    }

    private void resetDuringRamp(boolean wake) throws Exception {
        boot();
        int schedule = wake ? WAKE : DIM;
        int runtime = wake ? WAKE_RUN : DIM_RUN;
        int timer = wake ? 52 : 50;
        int tick = wake ? 0x1cc20 : 0x1c4d4;
        configure(wake, config(wake, 1));
        call(wake ? 0x1cb6c : 0x1c430);
        boot();
        call(wake ? 0x1cfe0 : 0x1c8b4);
        equal("weekly row survives reboot before reset", read(schedule + 2, 1), 1);
        write(ON, 1, wake ? 0 : 1);
        setTime(wake ? MONDAY.minusMinutes(3) : MONDAY);
        equal("scheduled ramp active before reset", read(ACTIVE + timer, 1), 1);
        call(tick);
        equal("initial ramp level", read(runtime + 8, 2), wake ? 36 : 774);
        cluster = 0;
        indicate(0x11, 0);
        equal("schedule count cleared", read(schedule + 1, 1), 0);
        equal("configured row cleared", read(schedule + 2, 1), 0);
        equal("ramp timer after reset", read(ACTIVE + timer, 1), 1);
        for (int n = 0; n < 30; n++) {
            equal("ramp callback armed", read(ACTIVE + timer, 1), 1);
            equal("ramp callback address", read(0x845250 + 8 * timer, 4), tick | 1);
            call(tick);
        }
        equal("level after reset and ramp", read(runtime + 8, 2), wake ? 800 : 10);
        equal("light after reset and ramp", read(ON, 1), wake ? 1 : 0);
        equal("ramp finished", read(ACTIVE + timer, 1), 0);
        // Arrange the light in the state required to start another weekly ramp.
        write(ON, 1, wake ? 0 : 1);
        write(runtime + 3, 1, 255);
        setTime((wake ? MONDAY.minusMinutes(3) : MONDAY).plusWeeks(1));
        equal("old row did not start next week", read(runtime + 3, 1), 255);
        equal("no new ramp", read(ACTIVE + timer, 1), 0);
        boot();
        call(0x1c8b4);
        call(0x1cfe0);
        equal("no configured row after reboot", read(schedule + 1, 1), 0);
        equal("no compiled schedule after reboot", read(0x8477b0, 1), 0);
    }

    private void midnight() throws Exception {
        boot();
        int[] message = config(true, 1);
        message[5] = 0; // Requested completion 00:02, five-minute ramp.
        configure(true, message);
        equal("start hour wrapped to previous evening", read(entry(0) + 4, 1), 23);
        equal("start minute", read(entry(0) + 5, 1), 57);
        equal("Monday bit retained across midnight", read(entry(0) + 8, 1), 1);
        write(ON, 1, 0);
        write(WAKE_RUN + 3, 1, 255);
        setTime(MONDAY.minusDays(1).withHour(23).withMinute(57));
        equal("Sunday evening skipped", read(WAKE_RUN + 3, 1), 255);
        setTime(MONDAY.withHour(23).withMinute(57));
        equal("Monday evening accepted", read(WAKE_RUN + 3, 1), 0);
    }

    private void corrections() throws Exception {
        boot();
        configure(false, config(false, 1));
        write(ON, 1, 1);
        write(DIM_RUN + 3, 1, 255);
        setTime(MONDAY.plusSeconds(5));
        equal("five seconds late on first evaluation", read(DIM_RUN + 3, 1), 255);
        equal("late first occurrence date remembered", read(entry(0) + 16, 2), 2019);
        setTime(MONDAY.plusSeconds(4));
        equal("correction into window after missed occurrence", read(DIM_RUN + 3, 1), 255);
        boot();
        configure(false, config(false, 1));
        write(ON, 1, 1);
        write(DIM_RUN + 3, 1, 255);
        setTime(MONDAY.plusSeconds(4));
        equal("four seconds late on first evaluation", read(DIM_RUN + 3, 1), 0);
        write(DIM_RUN + 3, 1, 255);
        setTime(MONDAY.minusMinutes(1));
        setTime(MONDAY);
        equal("revisiting the same scheduled minute", read(DIM_RUN + 3, 1), 255);
        setTime(MONDAY.plusDays(1));
        equal("Tuesday is outside Monday mask", read(DIM_RUN + 3, 1), 255);
        setTime(MONDAY.plusWeeks(1).plusHours(1));
        equal("overdue occurrence after a previously recorded date", read(DIM_RUN + 3, 1), 0);
    }

    @Override public void run() throws Exception {
        try {
            boot();
            for (int day = 0; day < 7; day++) {
                int bit = call(0x1ede0, day);
                equal("weekday mask position", bit, (day + 1) % 7);
                equal("day included", call(0x1edf4, 1 << bit, bit), 1);
                equal("day excluded", call(0x1edf4, 255 ^ (1 << bit), bit), 0);
            }
            equal("invalid day", call(0x1ede0, 7), 8);
            configure(false, config(false, 4));
            configure(true, config(true, 4));
            checkTables();
            boot();
            call(0x1c8b4);
            call(0x1cfe0);
            checkTables();
            actions();
            coincidentRows(false);
            coincidentRows(true);
            longWakeLead(8, 6, true);
            longWakeLead(1, 255, false);
            corrections();
            midnight();
            ramps(false);
            ramps(true);
            interruptRecurringAction(false, false);
            interruptRecurringAction(true, false);
            interruptRecurringAction(true, true);
            timedProfile();
            resetDuringRamp(false);
            resetDuringRamp(true);
            println("PASS factory local lighting schedules");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
