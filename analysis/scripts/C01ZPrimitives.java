// Replay the four internal protocol queues and one complete discovery-to-scan handoff.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZPrimitives extends C01ZEndpointFixture {
    private static final int POST = 0x32c14, MAC_PUMP = 0x45528, NWK_PUMP = 0x4f5e8;
    private static final int MAC_DISPATCH = 0x45584, NWK_DISPATCH = 0x4f6f0;

    private void post(int queue, int primitive, int message) throws Exception {
        equal("posted primitive", call(POST, queue, primitive, message), 0);
        equal("primitive in buffer", read(message + 0xc0, 1), primitive);
    }

    private void dispatchTable(int queue, int literal, int rows) throws Exception {
        int table = read(literal, 4);
        int pump = queue == 2 ? MAC_PUMP : NWK_PUMP;
        int branch = queue == 2 ? MAC_DISPATCH : NWK_DISPATCH;
        for (int i = 0; i < rows; i++) {
            int entry = table + i * 5;
            int primitive = read(entry, 1);
            int pointer = read(entry + 1, 4);
            post(queue, primitive, BUFFER);
            if (pointer == 0) {
                equal("null entries belong to queue 3", queue, 3);
                callUntil(pump, 0x4f642); // Reached the next queue without calling a handler.
            } else {
                callUntil(pump, branch);
                equal("selected callback for " + primitive, reg("r3"), pointer);
                equal("handler argument", reg("r0"), BUFFER);
            }
            equal("entry consumed from queue " + queue,
                  read(0x84d360 + (queue - 1) * 0x84, 1),
                  read(0x84d361 + (queue - 1) * 0x84, 1));
        }
    }

    private void discovery() throws Exception {
        write(BUFFER, 4, 1 << 15); // Request one channel.
        write(BUFFER + 4, 1, 3);
        post(3, 0x73, BUFFER);
        call(NWK_PUMP);
        equal("forwarded MAC scan primitive", read(BUFFER + 0xc0, 1), 0x55);
        callUntil(MAC_PUMP, MAC_DISPATCH);
        equal("scan handler", reg("r3"), 0x46d69);
        equal("same buffer", reg("r0"), BUFFER);
        equal("scan channel mask", read(BUFFER, 4), 1 << 15);
        equal("active scan", read(BUFFER + 4, 1), 1);
        equal("scan duration", read(BUFFER + 5, 1), 3);
    }

    private void routeClock() throws Exception {
        final int node = 0x847a6c, ticks = 0x800740, age = 0x84c3bf;
        write(ticks, 4, 0);
        write(0x84348a, 1, 1); // One active ordinary route.
        write(0x84c3bc, 1, 0);
        write(0x84c3bd, 1, 0);
        write(age, 1, 17);
        call(0x36674);
        equal("periodic callback", read(node, 4), 0x3661d);
        equal("one-second interval at 16 MHz", read(node + 8, 4), 16000000);
        for (int second = 1; second <= 2; second++) {
            write(ticks, 4, second * 16000000 - 1);
            call(0x2b53c);
            equal("age before deadline", read(age, 1), 16 + second);
            write(ticks, 4, second * 16000000);
            call(0x2b53c);
            equal("age at deadline", read(age, 1), 17 + second);
            equal("next deadline", read(node + 4, 4), (second + 1) * 16000000);
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            dispatchTable(2, 0x45580, 8);
            dispatchTable(3, 0x4f6e4, 14);
            dispatchTable(1, 0x4f6e8, 13);
            dispatchTable(4, 0x4f6ec, 2);
            discovery();
            cpu.dispose();
            cpu = new EmulatorHelper(currentProgram);
            routeClock();
            println("PASS factory protocol primitives");
        } finally { cpu.dispose(); }
    }
}
