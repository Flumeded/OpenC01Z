// Trace the factory Time-cluster exchange into stored network journal timestamps.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

public class C01ZTimeSync extends C01ZZclFixture {
    private static final int ACTIVE = 0x845104, TIMERS = 0x845250, JOURNAL = 0x847f18;
    private static final LocalDateTime EPOCH = LocalDateTime.of(2000, 1, 1, 0, 0);
    @Override protected int clusterId() { return 10; }

    private void timer(int slot, int lower, int upper) {
        equal("active timer " + slot, read(ACTIVE + slot, 1), 1);
        int ms = read(TIMERS + slot * 8 + 4, 4);
        if (ms < lower || ms >= upper)
            throw new IllegalStateException("slot " + slot + " armed for " + ms + " ms");
    }

    private void request() throws Exception {
        equal("period in initialized RAM", read(0x843320, 4), 3600000);
        for (int[] test : new int[][]{{2, 15000, 20000}, {5, 5000, 7000}, {7, 3000, 5000}}) {
            call(0x24704, test[0]);
            timer(25, test[1], test[2]);
            equal("periodic read suspended", read(ACTIVE + 26, 1), 0);
        }
        call(0x24b9c);
        int queue = read(0x847f14, 4);
        equal("queued read", call(0x30ef0, queue), 1);
        int record = call(0x30edc, queue);
        equal("completion callback", read(record + 0x80, 4), 0x246c9);
        equal("request timeout", read(record + 0x88, 4) - read(record + 0x84, 4), 3000);
        equal("encode read", call(0x25538, record), 0);
        equal("outgoing Time cluster", outboundCluster, 10);
        equal("ZCL frame length", outboundFrame.length, 5);
        equal("Read Attributes command", outboundFrame[2] & 255, 0);
        equal("LocalTime attribute", (outboundFrame[3] & 255) | ((outboundFrame[4] & 255) << 8), 7);
        timer(26, 3600000, 3800000);
        call(0x246f0, Integer.MAX_VALUE);
        equal("period clamped by setter", read(0x843320, 4), 0x40000000);
        call(0x246f0, 3600000);
        call(0x24b8c);
        equal("immediate refresh cancels first-read timer", read(ACTIVE + 25, 1), 0);
        equal("second refresh enqueued", call(0x30ef0, queue), 2);
    }

    private int seconds(LocalDateTime date) { return (int)ChronoUnit.SECONDS.between(EPOCH, date); }

    private void calendar(LocalDateTime date) throws Exception {
        int[] fields = {date.getMonthValue(), date.getDayOfMonth(), date.getHour(),
                        date.getMinute(), date.getSecond()};
        call(0x24944, seconds(date), BUFFER);
        equal("calendar year", read(BUFFER, 2), date.getYear());
        for (int i = 0; i < fields.length; i++) equal("calendar field " + i, read(BUFFER + 2 + i, 1), fields[i]);
        equal("round trip to seconds", call(0x24810, BUFFER), seconds(date));
    }

    private void scheduleDates() throws Exception {
        int earlier = BUFFER, later = BUFFER + 16;
        for (int year : new int[]{2000, 2024, 2100}) {
            LocalDateTime february = LocalDateTime.of(year, 2, 28, 12, 0);
            LocalDateTime march = february.plusMonths(1).withDayOfMonth(1);
            write(earlier, 2, year);
            write(earlier + 2, 2, (28 << 8) | 2);
            write(earlier + 4, 4, 12);
            write(later, 2, year);
            write(later + 2, 2, (1 << 8) | 3);
            write(later + 4, 4, 12);
            equal("days across February in " + year, call(0x29bb8, later, earlier),
                  (int)ChronoUnit.SECONDS.between(february, march));
            equal("same instant", call(0x29bb8, later, later), 0);
            equal("backward interval", call(0x29bb8, earlier, later), -1);
        }
        // The converter accepts a day from 1 to 31 irrespective of the month.
        write(earlier + 3, 1, 29);
        equal("February 29 in 2100 compares equal to March 1", call(0x29bb8, earlier, later), 0);
        write(earlier + 3, 1, 0);
        equal("zero day rejected on the left", call(0x29bb8, earlier, later), -1);
        equal("zero day rejected on the right", call(0x29bb8, later, earlier), -1);
    }

    private void timestamps() throws Exception {
        LocalDateTime date = LocalDateTime.of(2000, 3, 1, 12, 34, 56);
        int epochSeconds = seconds(date);
        write(0x800740, 4, 16000000);
        call(0x25c2c, 0x16);
        equal("before synchronization", read(JOURNAL, 4), 1);
        indicateTo(2, 0, 0x18, 1, 7, 0, 0x86);
        equal("unsupported attribute leaves time unchanged", call(0x24800), 1);
        indicateTo(2, 0, 0x18, 1, 7, 0, 0, 0x23, epochSeconds, epochSeconds >>> 8,
                   epochSeconds >>> 16, epochSeconds >>> 24);
        equal("clock after successful read", call(0x24800), epochSeconds);
        call(0x24a50, BUFFER);
        equal("March 1, 2000 weekday", read(BUFFER + 7, 1), 2);
        write(0x800740, 4, 32000000);
        call(0x25c2c, 0x16);
        equal("old journal timestamp", read(JOURNAL, 4), 1);
        equal("new journal timestamp", read(JOURNAL + 5, 4), epochSeconds + 1);
        calendar(EPOCH);
        calendar(date.minusDays(1));
        calendar(date);
        calendar(date.plusYears(1));
    }

    private void scheduledLight() throws Exception {
        // Compile the first factory lighting schedule with an all-days mask and a 12:35 action.
        write(0x843e6f, 1, 0);
        write(0x843e71, 1, 12);
        write(0x843e72, 1, 35);
        call(0xe14c, 1, 0);
        equal("installed schedule count", read(0x8477b0, 1), 1);
        int entry = read(0x84779c, 4);
        equal("all weekdays selected", read(entry + 8, 1), 0x7f);
        equal("first light callback", read(entry + 12, 4), 0xe115);
        equal("clock observer", read(0x8477a0, 4), 0x29d81);
        equal("no scheduled action with year 2000", read(0x8477ac, 4), -1);

        int t = seconds(LocalDateTime.of(2020, 1, 6, 12, 34, 56));
        write(BUFFER, 2, 7);
        write(BUFFER + 2, 1, 0);
        write(BUFFER + 3, 1, 0x23);
        write(BUFFER + 4, 4, t);
        callUntil(0x24760, 0x247ec, 10, BUFFER, 8);
        equal("sync callback destination", reg("r3"), 0x29d81);
        resumeUntil(RETURN);
        equal("four seconds until scheduled action", read(0x8477ac, 4), 4);
        timer(29, 6500, 6501); // Deadline is 4500 ms after the current 2000 ms clock.
        write(0x800740, 4, 104000000); // Advance to the timer deadline.
        callUntil(0x299d8, 0x299ec);
        equal("timer callback destination", reg("r3"), 0x29d81);
        resumeUntil(0x29f30);
        equal("first daily action destination", reg("r3"), 0xe115);
        resumeUntil(RETURN);
        equal("last action date saved", read(entry + 16, 2), 2020);
        equal("same-day action consumed", read(0x8477ac, 4), 11 * 3600 + 25 * 60);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x250bc);
            callUntil(0x253f6, 0x25400);
            request();
            timestamps();
            scheduleDates();
            scheduledLight();
            println("PASS factory time synchronization and journal timestamps");
        } finally { cpu.dispose(); }
    }
}
