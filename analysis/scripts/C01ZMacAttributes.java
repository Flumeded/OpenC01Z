// Run the stock MAC start, reset and attribute readback paths on synthetic state.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZMacAttributes extends C01ZEndpointFixture {
    private static final int PIB = 0x847e00, DESCRIPTORS = 0x59f50;

    @Override protected byte[] readFlash(int address, int size) {
        if (address == 0xff000 && size == 8) return new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        return super.readFlash(address, size);
    }

    private void readAttributes() throws Exception {
        int out = BUFFER, length = BUFFER + 32;
        // A different byte at each offset distinguishes adjacent attributes with equal defaults.
        for (int i = 0; i < 0x4c; i++) write(PIB + i, 1, i + 1);
        for (int id = 0x40; id <= 0x5f; id++) {
            int descriptor = DESCRIPTORS + 4 * (id - 0x40);
            int offset = read(descriptor, 1), width = read(descriptor + 1, 1);
            for (int i = 0; i <= width; i++) write(out + i, 1, 0xaa);
            write(length, 1, 0xff);
            equal("attribute read status " + id, call(0x44f6c, id, out, length), 0);
            equal("returned width " + id, read(length, 1), width);
            for (int i = 0; i < width; i++)
                equal("copied byte " + id, read(out + i, 1), offset + i + 1);
            equal("byte after value " + id, read(out + width, 1), 0xaa);
        }
        write(length, 1, 0x55);
        equal("channel query", call(0x44f6c, 0, out, length), 0);
        equal("channel value", read(out, 1), 0x47);
        equal("channel query preserves length", read(length, 1), 0x55);
        for (int id : new int[]{1, 0x3f, 0x60, 0xff}) {
            write(out, 1, 0xaa);
            equal("unsupported attribute", call(0x44f6c, id, out, length), 0xe8);
            equal("unsupported value untouched", read(out, 1), 0xaa);
            equal("unsupported length untouched", read(length, 1), 0x55);
        }
        call(0x45468);
        equal("association permit cleared", read(PIB + 0x34, 1), 0);
        equal("short address reset", read(PIB + 0x1a, 2), 0xffff);
        equal("response wait recalculated", read(PIB + 0x20, 2), 11008);
        equal("synthetic extended address reloaded", read(PIB + 0xc, 4), 0x04030201);
    }

    private void start(int pan, int channel, int order, int superframe, int expected) throws Exception {
        int oldPan = read(PIB + 0x18, 2), oldChannel = read(PIB + 0x46, 1);
        int oldOrder = read(PIB + 0x39, 1), oldSuperframe = read(PIB + 0x1c, 2);
        int p = call(0x14c8);
        write(p + 4, 2, pan);
        write(p + 6, 1, channel);
        write(p + 7, 1, 0);
        write(p + 8, 1, order);
        write(p + 9, 1, superframe);
        write(p + 0x17, 1, 0); // Start without coordinator realignment.
        call(0x46a0c, p);
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing start confirmation");
        equal("start confirmation buffer", read(BUFFER + 4, 4), p);
        equal("MLME-START.confirm", read(p + 0xc0, 1), 0x5b);
        equal("start status", read(p, 1), expected);
        equal("PAN after start", read(PIB + 0x18, 2), expected == 0 ? pan : oldPan);
        equal("channel after start", read(PIB + 0x46, 1), expected == 0 ? channel : oldChannel);
        equal("beacon order", read(PIB + 0x39, 1), expected == 0 ? order : oldOrder);
        int acceptedOrder = order == 15 ? 15 : superframe;
        equal("superframe order", read(PIB + 0x1c, 2), expected == 0 ? acceptedOrder : oldSuperframe);
        call(0x32698, p);
    }

    private void realign(boolean individual, int txStatus) throws Exception {
        int p = call(0x14c8);
        int oldPan = read(PIB + 0x18, 2), oldChannel = read(PIB + 0x46, 1);
        int newPan = 0x4321, newChannel = 19;
        write(0x847980, 1, 1); // Inspect the wire frame before local transmit completion.
        if (individual) {
            write(p, 4, 0x12345678);
            write(p + 4, 4, 0x02123456);
            write(p + 8, 2, 0x6789);
            write(p + 10, 1, 1);
            call(0x45ebc, p); // MLME-ORPHAN.response.
        } else {
            write(p + 4, 2, newPan);
            write(p + 6, 1, newChannel);
            write(p + 7, 1, 0);
            write(p + 8, 1, 15);
            write(p + 9, 1, 15);
            write(p + 0x17, 1, 1); // Start with coordinator realignment.
            call(0x46a0c, p);
        }
        int slot = call(0x46fc4);
        equal("realignment queued", read(slot + 4, 4), p);
        equal("address-specific TX handle", read(p + 0xc1, 1), individual ? 0xe5 : 0xe6);
        int frame = read(slot + 8, 4);
        equal("request ACK for individual only", read(frame, 1) & 0x20, individual ? 0x20 : 0);
        equal("realignment destination PAN", read(frame + 3, 2), 0xffff);
        if (individual) {
            equal("orphan EUI low", read(frame + 5, 4), 0x12345678);
            equal("orphan EUI high", read(frame + 9, 4), 0x02123456);
        } else equal("broadcast realignment address", read(frame + 5, 2), 0xffff);
        int body = frame + read(slot + 1, 1) - 9;
        equal("coordinator realignment command", read(body, 1), 8);
        equal("announced PAN", read(body + 1, 2), individual ? oldPan : newPan);
        equal("coordinator short address", read(body + 3, 2), 0x3344);
        equal("announced channel", read(body + 5, 1), individual ? oldChannel : newChannel);
        equal("assigned short address", read(body + 6, 2), individual ? 0x6789 : 0xffff);
        equal("channel page", read(body + 8, 1), 0);
        equal("PAN before TX confirmation", read(PIB + 0x18, 2), oldPan);
        write(slot + 2, 1, txStatus);
        call(0x32e48, slot);
        int queued = call(0x32a74, 1, BUFFER);
        if (individual && txStatus != 0) {
            equal("unsuccessful orphan reply released", read(p + 0xc3, 1) & 1, 0);
            equal("no communication status on failure", queued, 0);
            return;
        }
        if (queued == 0) throw new IllegalStateException("missing realignment completion");
        equal("original packet returned", read(BUFFER + 4, 4), p);
        equal("completion primitive", read(p + 0xc0, 1), individual ? 0x57 : 0x5b);
        if (individual) {
            equal("communication status", read(p + 20, 1), 0);
            equal("extended address mode", read(p + 10, 1), 3);
            equal("short address mode", read(p + 19, 1), 2);
            equal("short address in indication", read(p + 11, 2), 0x6789);
        } else {
            equal("start transmit status", read(p, 1), txStatus);
            equal("PAN after transmit", read(PIB + 0x18, 2), txStatus == 0 ? newPan : oldPan);
            equal("channel after transmit", read(PIB + 0x46, 1), txStatus == 0 ? newChannel : oldChannel);
        }
        call(0x32698, p);
    }

    private void leaveParent(int mode, boolean sameParent, boolean samePan) throws Exception {
        int request = call(0x14c8);
        int pan = read(PIB + 0x18, 2);
        write(PIB + 0x16, 2, 0x1234);
        write(PIB + 4, 4, 0x12345678);
        write(PIB + 8, 4, 0x24681357);
        write(request, 2, samePan ? pan : pan ^ 1);
        int shortDestination = sameParent ? 0x1234 : 0x1235;
        write(request + 2, 4, mode == 3 ? 0x12345678 : shortDestination);
        write(request + 6, 4, sameParent ? 0x24681357 : 0x24681356);
        write(request + 10, 1, mode);
        write(request + 11, 1, 2); // Local device requests departure from its parent.
        if (samePan && sameParent) {
            write(0x847980, 1, 1); // Hold the local transmit completion.
            callUntil(0x45944, 0x458a0, request);
            equal("sender gets original request", reg("r0"), request);
            resumeUntil(RETURN);
            int slot = call(0x46fc4);
            equal("leave request queued", read(slot + 4, 4), request);
            equal("disassociation completion handle", read(request + 0xc1, 1), 0xe2);
            equal("no early leave confirmation", call(0x32a74, 1, BUFFER), 0);
            int frame = read(slot + 8, 4);
            equal("address format of parent", (read(frame, 2) >>> 10) & 3, mode);
            equal("address of parent", read(frame + 5, mode == 3 ? 4 : 2),
                    mode == 3 ? 0x12345678 : 0x1234);
            if (mode == 3) equal("upper parent address", read(frame + 9, 4), 0x24681357);
            write(slot + 2, 1, 0xe9); // Model a missed ACK entirely inside the emulator.
            call(0x32e48, slot);
        } else {
            call(0x45944, request);
        }
        if (call(0x32a74, 1, BUFFER) == 0) throw new IllegalStateException("missing leave confirmation");
        equal("same request returned", read(BUFFER + 4, 4), request);
        equal("local disassociation confirmation", read(request + 0xc0, 1), 0x4a);
        equal("local disassociation status", read(request + 11, 1), samePan && sameParent ? 0xe9 : 0xe8);
        equal("saved PAN after leave failure", read(PIB + 0x18, 2), pan);
        equal("saved short parent after leave failure", read(PIB + 0x16, 2), 0x1234);
        equal("saved extended parent low", read(PIB + 4, 4), 0x12345678);
        equal("saved extended parent high", read(PIB + 8, 4), 0x24681357);
        call(0x32698, request);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            call(0x32618);
            readAttributes();
            start(0x1234, 15, 7, 4, 0xec); // Short address still unassigned.
            write(PIB + 0x1a, 2, 0x3344);
            start(0x1234, 15, 7, 4, 0);
            start(0x2345, 20, 7, 8, 0xe8);
            start(0x2345, 20, 16, 15, 0xe8);
            start(0x2345, 20, 15, 4, 0);
            write(0x847974, 4, 0x849a74);
            realign(true, 0xe9);
            realign(true, 0);
            realign(false, 0xe1);
            realign(false, 0);
            for (int mode : new int[]{2, 3}) {
                leaveParent(mode, true, false);
                leaveParent(mode, false, true);
                leaveParent(mode, true, true);
            }
            println("PASS factory MAC start and attribute readback");
        } finally { cpu.dispose(); }
    }
}
