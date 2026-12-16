// Replay the stock parent poll timer and its MAC request and confirmation.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZParentPoll extends C01ZEndpointFixture {
    private static final int TIMER = 0x84da30, CLOCK = 0x800740, PARENT = 0x1234;
    @Override protected byte[] readFlash(int address, int size) {
        if (address == 0xff000 && size == 8) return new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        return super.readFlash(address, size);
    }

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x32618);
        call(0x453bc, 1);
        write(0x847974, 4, 0x849a74); // Factory transmit ring, held until the injected radio result.
        write(0x847980, 1, 1);
        call(0x4f9d0);
        call(0x53b58);
        write(BUFFER, 4, 0x12345678);
        write(BUFFER + 4, 4, 0x02445566);
        equal("map synthetic parent", call(0x4fda0, PARENT, BUFFER, BUFFER + 8), 0);
        int input = BUFFER + 0x80;
        write(input + 0x1a, 2, read(BUFFER + 8, 2));
        write(input + 0x22, 1, 3);
        write(input + 0x26, 1, 100);
        if (call(0x545a4, input, 0) == 0) throw new IllegalStateException("no parent");
        write(0x847e18, 2, 0x4321);
        call(0x36e3c, 0x59324); // Table registered by factory router startup.
    }

    private void advance(int milliseconds) throws Exception {
        write(CLOCK, 4, read(CLOCK, 4) + milliseconds * 16000);
        call(0x2b53c);
    }

    private void responseDeadline(int timer) throws Exception {
        equal("poll receive timeout callback", read(timer, 4), 0x46259);
        equal("stock receive wait in ticks", read(timer + 8, 4), 176128 * 16);
        int due = read(timer + 4, 4);
        write(CLOCK, 4, due - 1);
        call(0x2b53c);
        equal("still waiting one tick early", read(0x84d67c, 4), timer);
        equal("no early deferred work", call(0x32a74, 0, BUFFER), 0);
        write(CLOCK, 4, due);
        call(0x2b53c);
        equal("receive wait cleared at expiry", read(0x84d67c, 4), 0);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing transmit continuation");
        equal("resume queued transmissions", read(BUFFER, 4), 0x47011);
        equal("no callback argument", read(BUFFER + 4, 4), 0);
    }

    private void finishPoll(int radioStatus) throws Exception {
        callUntil(0x4f5e8, 0x54c0c);
        int request = reg("r0");
        equal("poll current parent", read(request, 1), 0);
        resumeUntil(RETURN);
        if (call(0x32a74, 2, BUFFER) == 0) throw new IllegalStateException("missing MAC poll");
        equal("original request buffer", read(BUFFER + 4, 4), request);
        equal("MAC poll primitive", read(request + 0xc0, 1), 0x5d);
        equal("parent PAN", read(request, 2), 0x4321);
        equal("parent short address", read(request + 2, 2), PARENT);
        equal("short-address mode", read(request + 10, 1), 2);
        call(0x46934, request);
        equal("public poll transmit handle", read(request + 0xc1, 1), 0xe8);
        int slot = call(0x46fc4);
        equal("queued poll packet", read(slot + 4, 4), request);
        int frame = read(slot + 8, 4);
        equal("poll addressed to parent on wire", read(frame + 5, 2), PARENT);
        equal("data request MAC command", read(frame + read(slot + 1, 1) - 1, 1), 4);
        if (radioStatus == 0x20) write(slot, 1, read(slot, 1) | 0x10); // ACK Frame Pending.
        write(slot + 2, 1, radioStatus == 0x20 ? 0 : radioStatus);
        call(0x32e48, slot);
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing MAC confirmation");
        equal("confirmation uses same packet", read(BUFFER + 4, 4), request);
        equal("MLME-POLL.confirm", read(request + 0xc0, 1), 0x5e);
        int status = radioStatus == 0 ? 0xeb : radioStatus;
        equal("confirmation status", read(request, 1), status);
        int timer = read(0x84d67c, 4);
        if (radioStatus == 0x20) {
            if (timer == 0) throw new IllegalStateException("missing receive window");
        } else {
            equal("no receive window", timer, 0);
        }
        write(0x84da48, 1, 7);
        call(0x54cc4, request);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing poll completion");
        equal("completion callback", read(BUFFER, 4), 0x374e1);
        callUntil(0x374e0, 0x3752c, request);
        equal("registered application callback", reg("r3"), 0x231b1);
        resumeUntil(0x231b0);
        equal("callback argument is a stack copy", reg("r0"), reg("sp"));
        equal("copied status byte", read(reg("r0"), 1), status);
        int caller = reg("lr") & ~1;
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        equal("application poll callback returns on its first instruction",
              (int)cpu.getExecutionAddress().getOffset(), caller);
        resumeUntil(RETURN);
        equal("completion released original buffer", read(request + 0xc3, 1) & 1, 0);
        equal("preserved byte for no-ACK only", read(0x84da48, 1), status == 0xe9 ? 7 : 0);
        int waiting = call(0x32a74, 0, BUFFER);
        if (status == 0xe9) {
            if (waiting == 0) throw new IllegalStateException("missing local network status");
            equal("network status callback", read(BUFFER, 4), 0x3798d);
            int event = read(BUFFER + 4, 4);
            equal("status names parent", read(event, 2), PARENT);
            equal("parent link failure status", read(event + 2, 1), 9);
            call(0x32698, event);
        } else {
            equal("no failure event after success", waiting, 0);
        }
        if (timer != 0) responseDeadline(timer);
    }

    private void interval(int requested, int firstTick, int ticks, int status) throws Exception {
        initialize();
        call(0x37580, requested);
        equal("default idle reception suppresses parent polling", read(TIMER, 4), 0);
        write(0x847e47, 1, 0); // Exercise the stack's polling mode.
        if (requested == 30000) call(0x37630); else call(0x37580, requested);
        equal("requested poll interval in ms", call(0x36c18), requested);
        int handle = read(TIMER, 4);
        if (handle == 0) throw new IllegalStateException("poll timer unarmed");
        call(0x37580, requested);
        equal("identical setting reuses timer", read(TIMER, 4), handle);
        for (int i = 0; i < ticks; i++) {
            advance(firstTick - 1);
            equal("no early poll", call(0x32a74, 3, BUFFER), 0);
            advance(1);
            if (i + 1 < ticks) equal("partial interval", call(0x32a74, 3, BUFFER), 0);
        }
        finishPoll(status);
        call(0x37580, 0);
        equal("timer cancelled", read(TIMER, 4), 0);
        equal("disabled interval", call(0x36c18), 0);
        advance(firstTick);
        equal("no poll after cancellation", call(0x32a74, 3, BUFFER), 0);
    }

    private void stopTimer() throws Exception {
        initialize();
        write(0x847e47, 1, 0);
        call(0x37580, 500);
        if (read(TIMER, 4) == 0) throw new IllegalStateException("missing poll timer");
        call(0x37744);
        call(0x37744);
        equal("timer handle cleared", read(TIMER, 4), 0);
        equal("saved polling interval retained", call(0x36c18), 500);
        advance(500);
        equal("no scheduled poll at former deadline", call(0x32a74, 3, BUFFER), 0);
    }

    @Override public void run() throws Exception {
        try {
            stopTimer();
            interval(500, 500, 1, 0);
            interval(30000, 30000, 1, 0xe9);
            interval(90000, 45000, 2, 0x20);
            interval(125000, 60000, 2, 0);
            println("PASS factory parent polling");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
