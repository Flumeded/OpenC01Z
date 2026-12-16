// Follow a factory receive interrupt from its DMA record to the deferred MAC callback.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZRadioReceive extends C01ZEndpointFixture {
    private static final int DMA_POINTER = 0x847874, POOL = 0x849c6c;
    private static final int LOCAL_PAN = 0x2345, LOCAL_ADDRESS = 0x6789;
    private static final int LENGTH = 13, DMA_LENGTH = LENGTH + 9, TICKS = 0x10203040;

    private int populateDma(int dma, int pan, int destination, int sequence) {
        write(dma, 1, DMA_LENGTH);
        write(dma + 4, 1, LENGTH);
        int frame = dma + 5;
        write(frame, 2, 0x8841); // Data, short source and destination, compressed PAN.
        write(frame+2, 1, sequence);
        write(frame+3, 2, pan);
        write(frame+5, 2, destination);
        write(frame+7, 2, 0x2222);
        write(frame+9, 2, 0x0108);
        write(dma + DMA_LENGTH - 4, 4, TICKS);
        write(dma + DMA_LENGTH + 2, 1, 40); // Radio reports -70 dBm after offset.
        write(dma + DMA_LENGTH + 3, 1, 0x10);
        return frame;
    }

    private void receive(int pan, int destination, int reason, boolean capacity) throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            call(0x32618);
            int offset = read(0x84347f, 1);
            int dma = call(0x14d0);
            equal("first hardware RX buffer", dma, POOL + offset);
            write(DMA_POINTER, 4, dma);
            write(0x800c08, 2, dma);
            write(0x847e18, 2, LOCAL_PAN);
            write(0x847e1a, 2, LOCAL_ADDRESS);
            int frame = populateDma(dma, pan, destination, 0x24);
            if (!capacity) {
                int poolCapacity = read(0x843484, 1);
                for (int i = 1; i < poolCapacity; i++)
                    if (call(0x133c) == 0) throw new IllegalStateException("packet pool exhausted early");
                equal("all packet buffers reserved", read(0x849c68, 4), poolCapacity);
            }
            int previousExhaustion = read(0x847d96, 2);
            write(0x800f20, 2, 1);
            callUntil(0x1028, 0x1764);
            int resultByte = reg("r2");
            resumeUntil(0xcec);
            equal("receive filter result", read(resultByte, 1), reason);
            if (reason == 0) resumeUntil(0x14d0);
            resumeUntil(RETURN);
            equal("receive IRQ count", read(0x847da2, 1), 1);
            equal("DMA envelope checks passed", read(0x847d54, 4), 0);
            equal("DMA channel re-enabled", read(0x800c20, 1) & 4, 4);
            boolean delivered = reason == 0 && capacity;
            int queued = call(0x32a74, 0, BUFFER);
            equal("MAC callback queued", queued == 0 ? 0 : 1, delivered ? 1 : 0);
            if (delivered) {
                equal("next DMA buffer", read(DMA_POINTER, 4), dma + 0xd0);
                equal("hardware DMA destination", read(0x800c08, 2), (dma + 0xd0) & 0xffff);
                equal("MAC callback address", read(BUFFER, 4), 0x46ea5);
                equal("completed packet buffer", read(BUFFER+4, 4), POOL);
                equal("original frame pointer", read(POOL, 4), frame);
                equal("timestamp", read(POOL+4, 4), TICKS);
                equal("RSSI", (byte)read(POOL+8, 1), -70);
                equal("MAC length without FCS", read(POOL+9, 1), LENGTH - 2);
            } else {
                equal("existing DMA buffer retained", read(DMA_POINTER, 4), dma);
                equal("receive length cleared", read(dma, 1), 0);
                equal("frame length cleared", read(dma+4, 1), 0);
            }
            equal("DMA replacement failure count", read(0x847d9a, 2), capacity ? 0 : 1);
            equal("pool exhaustion during receive", read(0x847d96, 2) - previousExhaustion, capacity ? 0 : 1);
        } finally { cpu.dispose(); }
    }

    private void resumeAfterBufferRelease() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            call(0x32618);
            int dma = call(0x14d0);
            int offset = dma - POOL;
            write(DMA_POINTER, 4, dma);
            write(0x800c08, 2, dma);
            write(0x847e18, 2, LOCAL_PAN);
            write(0x847e1a, 2, LOCAL_ADDRESS);
            int capacity = read(0x843484, 1);
            int held = 0;
            for (int i = 1; i < capacity; i++) held = call(0x133c);
            equal("pool initially full", read(0x849c68, 4), capacity);

            populateDma(dma, LOCAL_PAN, LOCAL_ADDRESS, 1);
            write(0x800f20, 2, 1);
            call(0x1028);
            equal("first reception dropped", call(0x32a74, 0, BUFFER), 0);
            equal("DMA replacement failed once", read(0x847d9a, 2), 1);
            call(0x32698, held);
            equal("one available buffer", read(0x849c68, 4), capacity-1);
            equal("release alone posts nothing", call(0x32a74, 0, BUFFER), 0);

            for (int sequence = 2; sequence <= 4; sequence++) {
                int completed = read(DMA_POINTER, 4) - offset;
                int frame = populateDma(completed + offset, LOCAL_PAN, LOCAL_ADDRESS, sequence);
                write(0x800f20, 2, 1);
                call(0x1028);
                equal("free buffer becomes next DMA buffer", read(DMA_POINTER, 4), held + offset);
                if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("missing recovered MAC callback");
                equal("deferred RX callback", read(BUFFER, 4), 0x46ea5);
                equal("completed RX buffer", read(BUFFER+4, 4), completed);
                equal("new frame's sequence", read(frame+2, 1), sequence);
                call(0x46ea4, completed);
                if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing MAC indication");
                equal("upward indication uses completed buffer", read(BUFFER+4, 4), completed);
                equal("MAC data indication", read(completed+0xc0, 1), 0x42);
                equal("unchanged data payload", read(read(completed+4, 4), 2), 0x0108);
                call(0x32698, completed);
                equal("slot available again", read(0x849c68, 4), capacity-1);
                held = completed;
            }
            equal("four RX interrupts in same session", read(0x847da2, 1), 4);
            equal("no further DMA failures", read(0x847d9a, 2), 1);
            equal("no further pool failures", read(0x847d96, 2), 1);
        } finally { cpu.dispose(); }
    }

    @Override public void run() throws Exception {
        receive(LOCAL_PAN, LOCAL_ADDRESS, 0, true);
        receive(0xffff, 0xffff, 0, true);
        receive(LOCAL_PAN+1, LOCAL_ADDRESS, 5, true);
        receive(LOCAL_PAN, LOCAL_ADDRESS+1, 6, true);
        receive(LOCAL_PAN, LOCAL_ADDRESS, 0, false);
        resumeAfterBufferRelease();
        cpu = new EmulatorHelper(currentProgram);
        try {
            for (int dst : new int[]{0,2,3}) {
                for (int src : new int[]{0,2,3}) {
                    for (int compressed = 0; compressed <= 1; compressed++) {
                        int expected = 3 + (dst == 0 ? 0 : dst == 2 ? 4 : 10);
                        if (src != 0) expected += (src == 2 ? 2 : 8) + (compressed == 0 ? 2 : 0);
                        int flags = 1 | (dst << 10) | (src << 14) | (compressed << 6);
                        equal("MAC header size", call(0x166c, flags), expected);
                    }
                }
            }
        } finally { cpu.dispose(); }
        println("PASS factory radio receive interrupt");
    }
}
