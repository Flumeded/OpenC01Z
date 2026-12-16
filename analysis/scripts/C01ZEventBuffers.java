// Execute the factory event-buffer pool and the ZCL report encoder in emulated RAM.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZEventBuffers extends C01ZEndpointFixture {
    private static final int ALLOC = 0x310bc, FREE = 0x311b0, MAX = 0x3124c;
    private static final int[] CAPACITY = {16, 52, 172}, COUNT = {8, 12, 12};
    private static final int[] START = {0x84c6b4, 0x84c790, 0x84ca64};
    private static final int IRQ = 0x800643, COUNTERS = 0x843ff8;
    private int descriptors;

    @Override protected boolean useFactoryEventBuffers() { return true; }

    private void initialize() throws Exception {
        // Execute main's cold initializer call, stopping before profile registration.
        callUntil(0x24d2e, 0x24d34);
        descriptors = read(0x8434c0, 4);
        for (int g = 0; g < COUNT.length; g++) {
            int d = descriptors + 8 * g;
            equal("initial free count", read(d + 6, 1), COUNT[g]);
            equal("block stride", read(d + 4, 2), CAPACITY[g] + 8);
            equal("first free block", read(read(d, 4), 4), START[g]);
        }
        equal("largest available payload", call(MAX), 172);
    }

    private void stackInitialization() throws Exception {
        int event = call(ALLOC, 12), packet = call(0x133c);
        equal("separate packet arena size", call(0x3090c), 8 + 36 * 208);
        equal("first packet pointer", packet, 0x849c6c);
        equal("packet class", call(0x32a54, packet), 0);
        equal("event class", call(0x32a54, event), 1);
        equal("scratch class", call(0x32a54, BUFFER), 2);
        write(packet + 0xc0, 4, 0x01020304);
        write(packet + 0xc3, 1, 1);
        call(0x328dc, packet);
        equal("packet metadata cleared with ownership retained", read(packet + 0xc0, 4), 0x01000000);
        equal("posted callback", call(0x1618, 0x4a415, event), 0);
        call(0x32a3c, 1);
        equal("retained event ownership", read(descriptors + 6, 1), 7);
        equal("retained packet ownership", read(0x849c68, 4), 1);
        equal("retained callback slot", call(0x32a74, 0, BUFFER), 0x84d574);
        equal("callback address", read(BUFFER, 4), 0x4a415);
        equal("callback argument", read(BUFFER + 4, 4), event);
        equal("valid packet release", call(0x32698, packet), 0);
        equal("valid event release", call(FREE, event), 0);
    }

    private int counter(int key) {
        for (int i = 0; i < 16; i++) {
            int slot = COUNTERS + 8 * i;
            if (read(slot + 4, 4) == key) return read(slot, 4);
        }
        return 0;
    }

    private void boundaries() throws Exception {
        int[] sizes = {1, 16, 17, 52, 53, 172};
        for (int size : sizes) {
            int g = size <= 16 ? 0 : size <= 52 ? 1 : 2;
            write(IRQ, 1, 1);
            int pointer = call(ALLOC, size);
            equal("first fitting pool", pointer, START[g] + 8);
            equal("IRQ after allocation", read(IRQ, 1), 1);
            equal("pool tag", read(pointer - 4, 4), g);
            equal("recognized event buffer", call(0x3116c, pointer), 1);
            equal("count after allocation", read(descriptors + 8 * g + 6, 1), COUNT[g] - 1);
            equal("release result", call(FREE, pointer), 0);
            equal("count after release", read(descriptors + 8 * g + 6, 1), COUNT[g]);
            equal("IRQ after release", read(IRQ, 1), 1);
        }
        equal("scratch RAM is outside pools", call(0x3116c, BUFFER), 0);
    }

    private int report() throws Exception {
        int payload = BUFFER + 32;
        write(payload, 4, 0x01100000); // OnOff attribute 0, boolean, on.
        outboundFrame = null;
        return call(0x3cd78, 1, BUFFER, 6, 10, 0, 1, 1, 0, 0x56, 4, payload);
    }

    private void checkReport() throws Exception {
        equal("report result", report(), 0);
        equal("report cluster", outboundCluster, 6);
        byte[] expected = {0x18, 0x56, 10, 0, 0, 0x10, 1};
        if (!Arrays.equals(expected, outboundFrame)) throw new IllegalStateException("unexpected APS payload");
    }

    private void transactionExpiry(boolean cancel) throws Exception {
        int state = read(0x4c890, 4), timerSlot = read(0x4c894, 4);
        int count = descriptors + 8 + 6; // A 36-byte context belongs to the middle pool.
        int request = call(0x133c);
        write(request + 8, 1, 4);
        write(state, 4, 50); // Synthetic 50 ms timeout.
        call(0x4de30, request);
        int context = read(state + 12, 4), timer = read(timerSlot, 4);
        if (context == 0 || timer == 0) throw new IllegalStateException("transaction not armed");
        equal("one retained event", read(count, 1), COUNT[1] - 1);
        equal("registered expiry callback", read(timer, 4), 0x4c85d);
        equal("configured expiry in ticks", read(timer + 8, 4), 50 * 16000);
        int due = read(timer + 4, 4);
        write(0x800740, 4, due - 1);
        call(0x2b53c);
        equal("context retained one tick early", read(state + 12, 4), context);
        if (cancel) {
            callUntil(0x4c898, 0x2b4bc);
            equal("cancels the timer via its handle slot", reg("r0"), timerSlot);
            resumeUntil(FREE);
            equal("cancellation releases the retained context", reg("r0"), context);
            resumeUntil(RETURN);
            equal("event returned before the deadline", read(count, 1), COUNT[1]);
            equal("timer handle cleared before expiry", read(timerSlot, 4), 0);
        }
        write(0x800740, 4, due);
        if (cancel) {
            call(0x2b53c);
        } else {
            callUntil(0x2b53c, 0x4c85c);
            resumeUntil(FREE);
            equal("expiry releases the retained context", reg("r0"), context);
            resumeUntil(RETURN);
        }
        equal("timer handle cleared", read(timerSlot, 4), 0);
        equal("context cleared", read(state + 12, 4), 0);
        equal("middle pool restored", read(count, 1), COUNT[1]);
        call(0x4c898);
        equal("second cleanup preserves pool count", read(count, 1), COUNT[1]);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing deferred indication");
        equal("original indication retained separately", read(BUFFER + 4, 4), request);
        call(0x32698, request);
    }

    private void unhandledTransportIndication() throws Exception {
        int request = call(0x133c), state = read(0x4c890, 4);
        write(request + 8, 1, 0xff);
        callUntil(0x4de30, 0x32698, request);
        equal("unhandled type releases incoming packet", reg("r0"), request);
        resumeUntil(RETURN);
        equal("unhandled type allocates no transaction", read(state + 12, 4), 0);
        equal("no pending timer", read(read(0x4c894, 4), 4), 0);
        equal("no deferred indication", call(0x32a74, 0, BUFFER), 0);
    }

    private void normalAllocationCycle() throws Exception {
        int[][] held = new int[3][];
        // Short requests can use all three groups. Each successful call owns a distinct block.
        for (int g = 0; g < COUNT.length; g++) {
            held[g] = new int[COUNT[g]];
            for (int i = 0; i < COUNT[g]; i++) {
                int pointer = call(ALLOC, 9);
                equal("block order", pointer, START[g] + 8 + i * (CAPACITY[g] + 8));
                held[g][i] = pointer;
            }
        }
        equal("maximum with all blocks held", call(MAX), 0);
        for (int attempt = 1; attempt <= 2; attempt++) {
            equal("unavailable report", report(), 0x89);
            if (outboundFrame != null) throw new IllegalStateException("report reached APS without storage");
            equal("pool unavailability counter", counter(0xfffcff02), attempt);
            equal("ZCL allocation failure counter", counter(0xfffcfe89), attempt);
        }
        for (int g = 0; g < COUNT.length; g++) {
            for (int i = 0; i < held[g].length; i++) {
                equal("released valid block", call(FREE, held[g][i]), 0);
                if (g == 0 && i == 0) {
                    checkReport();
                    equal("one released block suffices", read(descriptors + 6, 1), 1);
                }
            }
            equal("largest available after release", call(MAX), CAPACITY[g]);
            checkReport();
            equal("report released its own block", read(descriptors + g * 8 + 6, 1), COUNT[g]);
        }
        equal("successful sends preserve failure count", counter(0xfffcfe89), 2);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            initialize();
            stackInitialization();
            boundaries();
            checkReport();
            normalAllocationCycle();
            transactionExpiry(false);
            transactionExpiry(true);
            unhandledTransportIndication();
            println("PASS factory event buffers and ZCL report allocation");
        } finally { cpu.dispose(); }
    }
}
