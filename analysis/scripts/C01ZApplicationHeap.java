// Replay the original application's heap and measure the lifetime of a queued Off report.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.ArrayList;

public class C01ZApplicationHeap extends C01ZZclFixture {
    private static final int ALLOC = 0x27390, FREE = 0x274a4, BASE = 0x845f4c;
    private static final int AVAILABLE = 0x845f3c, LOW_WATER = 0x847754;

    @Override protected boolean useFactoryApplicationHeap() { return true; }
    @Override protected int clusterId() { return 6; }

    private void allocations() throws Exception {
        equal("configured arena size", read(0x84337a, 2), 6144);
        equal("zero request", call(ALLOC, 0), 0);
        equal("initial free bytes", read(AVAILABLE, 4), 6136);
        equal("end sentinel", read(0x845f40, 4), BASE + 6136);
        write(0x800643, 1, 1);
        int a = call(0x24f94, 13), b = call(ALLOC, 64);
        int c = call(ALLOC, 29), d = call(ALLOC, 8);
        equal("first payload", a, BASE + 8);
        equal("second payload", b, a + 24);
        equal("third payload", c, b + 72);
        equal("fourth payload", d, c + 40);
        equal("allocated flag and aligned size", read(a - 4, 4), 0x80000018);
        equal("minimum free bytes", read(LOW_WATER, 4), 5984);
        call(0x24fa0, a);
        call(0x24f88, c);
        int small = call(ALLOC, 12);
        equal("first-fit reuse", small, a);
        equal("short remainder kept inside block", read(small - 4, 4), 0x80000018);
        call(FREE, small);
        call(FREE, b);
        int joined = call(ALLOC, 128);
        equal("three adjacent releases coalesced", joined, a);
        equal("size of joined region", read(joined - 4, 4), 0x80000088);
        call(FREE, joined);
        call(FREE, d);
        call(0x24f88, 0);
        equal("available after all releases", read(AVAILABLE, 4), 6136);
        equal("historical minimum retained", read(LOW_WATER, 4), 5984);
        equal("IRQ enable preserved", read(0x800643, 1), 1);
    }

    private void reportLifetime() throws Exception {
        startup("c", 0);
        call(0x32618);
        write(0x847ddd, 1, 4);
        call(0x36674);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        write(0x847b28, 1, 1);
        int priority = read(0x847fc0, 4);
        int before = read(AVAILABLE, 4);
        indicateTo(2, 0, 0x11, 0);
        equal("Off applied", read(0x847b28, 1), 0);
        equal("one pending report", call(0x30ef0, priority), 1);
        int report = call(0x30edc, priority);
        equal("report header", read(report - 4, 4), 0x8000009c);
        equal("bytes held by pending report", before - read(AVAILABLE, 4), 156);
        write(0x800740, 4, 16000);
        call(0x2b53c);
        equal("queue drained", call(0x30ef0, priority), 0);
        equal("report reached APS boundary", outboundCluster, 6);
        equal("OnOff report command", outboundFrame[2], 10);
        equal("reported value", outboundFrame[6], 0);
        equal("bytes returned after dispatch", read(AVAILABLE, 4), before);
        reportWithOccupiedHeap(priority, before);
    }

    private void reportWithOccupiedHeap(int priority, int before) throws Exception {
        ArrayList<Integer> held = new ArrayList<>();
        for (int pointer = call(ALLOC, 148); pointer != 0; pointer = call(ALLOC, 148)) {
            held.add(pointer);
            if (held.size() > 39) throw new IllegalStateException("allocations exceed arena capacity");
        }
        int remaining = read(AVAILABLE, 4);
        write(0x847b28, 1, 1);
        outboundFrame = null;
        indicateTo(2, 0, 0x11, 0);
        equal("Off applied with application heap occupied", read(0x847b28, 1), 0);
        if (outboundFrame != null) throw new IllegalStateException("unexpected frame before dispatch");
        equal("report omitted with no suitable block", call(0x30ef0, priority), 0);
        equal("free bytes unchanged", read(AVAILABLE, 4), remaining);
        int released = held.remove(0);
        call(FREE, released);
        equal("release alone leaves queue empty", call(0x30ef0, priority), 0);
        call(0xe3bc, 2, 0, 0);
        equal("next report queued", call(0x30ef0, priority), 1);
        equal("next report owns released block", call(0x30edc, priority), released);
        call(0x25738, 0, 0); // Application queue cleanup releases the outstanding record.
        for (int pointer : held) call(FREE, pointer);
        equal("available after cleanup", read(AVAILABLE, 4), before);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try { allocations(); } finally { cpu.dispose(); }
        cpu = new EmulatorHelper(currentProgram);
        try { reportLifetime(); } finally { cpu.dispose(); }
        println("PASS factory application heap and OnOff report lifetime");
    }
}
