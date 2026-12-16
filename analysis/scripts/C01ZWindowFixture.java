// Shared clock, scheduler and report checks for the factory local lighting windows.
import ghidra.app.emulator.EmulatorHelper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

public abstract class C01ZWindowFixture extends C01ZZclFixture {
    protected static final int ACTIVE = 0x845104, TIMERS = 0x845250, CLOCK_SLOT = 60;
    protected int cluster;
    @Override protected int clusterId() { return cluster; }

    protected void initializeClock() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
        write(0x847ff0, 1, 2);
        equal("ready for local scheduler", call(0x10d94), 1);
    }

    protected void setTime(int day, int minute) throws Exception {
        setTime(day, minute, 0);
    }

    protected void setTime(int day, int minute, int second) throws Exception {
        LocalDateTime epoch = LocalDateTime.of(2000, 1, 1, 0, 0);
        LocalDateTime now = LocalDateTime.of(2019, 1, day, minute / 60, minute % 60, second);
        write(BUFFER, 2, 7);
        write(BUFFER + 2, 1, 0);
        write(BUFFER + 3, 1, 0x23);
        write(BUFFER + 4, 4, (int)ChronoUnit.SECONDS.between(epoch, now));
        call(0x24760, 10, BUFFER, 8);
    }

    protected void tick(int callback) throws Exception {
        equal("scheduler armed", read(ACTIVE + CLOCK_SLOT, 1), 1);
        equal("scheduler callback", read(TIMERS + CLOCK_SLOT * 8, 4), 0x1e789);
        if (callback == 0) call(0x1e788);
        else {
            callUntil(0x1e788, 0x1ea24);
            equal("scheduler callback target", reg("r3") & ~1, callback);
            resumeUntil(callback);
            resumeUntil(RETURN);
        }
    }

    protected void checkReport(int attribute, int[] payload) throws Exception {
        int queue = read(0x847fc0, 4);
        int count = call(0x30ef0, queue);
        for (int i = 0; i < count; i++) {
            int pos = (read(queue + 5, 1) + i) % read(queue + 4, 1);
            int report = read(read(queue, 4) + 4 * pos, 4);
            if (read(report + 0x20, 2) != attribute) continue;
            // A prior boot can queue an older report. Match the full payload.
            if (read(report + 0x24, 1) != payload.length) continue;
            boolean matches = true;
            for (int j = 0; j < payload.length; j++)
                if (read(report + 0x25 + j, 1) != payload[j]) matches = false;
            if (!matches) continue;
            equal("encode window report", call(0x25538, report), 0);
            equal("report cluster", outboundCluster, 0x0300);
            equal("reported attribute low byte", outboundFrame[3] & 255, attribute & 255);
            equal("reported attribute high byte", outboundFrame[4] & 255, attribute >>> 8);
            equal("report type", outboundFrame[5] & 255, 0x48);
            equal("window payload length", outboundFrame[6] & 255, payload.length);
            for (int j = 0; j < payload.length; j++)
                equal("reported window byte", outboundFrame[7 + j] & 255, payload[j]);
            return;
        }
        throw new IllegalStateException("window report missing");
    }
}
