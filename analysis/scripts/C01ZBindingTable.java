// Replay factory binding table changes with normal ZDO commands and synthetic addresses.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZBindingTable extends C01ZNetworkFlashFixture {
    private static final int FIRST = 0x2345, SECOND = 0x3456;
    private static final int HIGH_IEEE = 0x02112233;

    private int low(int peer) { return 0x44550000 | peer; }

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        startup("c", 0);
        call(0x32618);
        call(0x4f9d0);
    }

    private static final int GROUP = 0x1357;
    private static final int DESTINATIONS = BUFFER + 0x240;

    private int mapAddress(int shortAddress) throws Exception {
        int ieee = BUFFER + 0x200;
        write(ieee, 4, low(shortAddress));
        write(ieee + 4, 4, HIGH_IEEE);
        equal("map synthetic device", call(0x4fda0, shortAddress, ieee, BUFFER), 0);
        return read(BUFFER, 2);
    }

    private void bindingCommand(int command, int cluster, int destination, int expectedStatus) throws Exception {
        int wire = BUFFER + 0x100;
        boolean group = destination == GROUP;
        write(wire, 1, 0x6a);
        write(wire + 1, 4, low(FIRST));
        write(wire + 5, 4, HIGH_IEEE);
        write(wire + 9, 1, 1);
        write(wire + 10, 2, cluster);
        write(wire + 12, 1, group ? 1 : 3);
        if (group) {
            write(wire + 13, 2, destination);
        } else {
            write(wire + 13, 4, low(destination));
            write(wire + 17, 4, HIGH_IEEE);
            write(wire + 21, 1, 2);
        }
        int msg = call(0x14c8);
        if (msg == 0) throw new IllegalStateException("no indication buffer");
        int length = group ? 15 : 22;
        write(msg + 8, 2, command);
        write(msg + 10, 2, length);
        write(msg + 12, 4, msg + 0x60);
        write(msg + 20, 2, SECOND);
        cpu.writeMemory(toAddr(msg + 0x60), cpu.readMemory(toAddr(wire), length));
        callUntil(0x3a120, 0x395c0, msg);
        resumeUntil(0x2da80);
        equal("ZDO reply cluster", reg("r2"), 0x8000 | command);
        equal("two-byte status response", reg("r3"), 2);
        equal("ZDO response destination", read(reg("r1"), 2), SECOND);
        equal("ZDO echoed sequence and status", read(read(reg("sp"), 4), 2), 0x6a | (expectedStatus << 8));
        resumeUntil(RETURN);
    }

    private void destinations(int cluster, int... expected) throws Exception {
        int query = BUFFER + 0x200;
        write(query + 6, 2, cluster);
        write(query + 8, 1, 1);
        cpu.writeMemory(toAddr(DESTINATIONS), new byte[48]);
        equal("bound destination lookup", call(0x4b790, query, DESTINATIONS), expected.length == 0 ? 0xa8 : 0);
        equal("destination count", read(DESTINATIONS + 5, 1), expected.length);
        int row = DESTINATIONS + 8;
        for (int peer : expected) {
            if (peer == GROUP) {
                equal("group address", read(row, 2), GROUP);
                equal("group endpoint", read(row + 8, 1), 0xff);
                equal("group mode", read(row + 9, 1), 1);
            } else {
                equal("destination IEEE low", read(row, 4), low(peer));
                equal("destination IEEE high", read(row + 4, 4), HIGH_IEEE);
                equal("destination endpoint", read(row + 8, 1), 2);
                equal("unicast mode", read(row + 9, 1), 3);
            }
            row += 10;
        }
    }

    private int neighbor(int slot, int relationship, int lqi) throws Exception {
        int input = BUFFER + 0x400;
        write(input + 0x1a, 2, slot);
        write(input + 0x22, 1, (relationship << 4) | 2);
        write(input + 0x26, 1, lqi);
        return call(0x545a4, input, 0);
    }

    private void removeNeighbor(int slot, int row) throws Exception {
        callUntil(0x54310, 0x54258, slot);
        equal("selected neighbor", reg("r0"), row);
        resumeUntil(0x53a84);
        equal("unlink from active list", reg("r0"), 0);
        equal("row being unlinked", reg("r1"), row);
        resumeUntil(RETURN);
        equal("row recycled", call(0x53c2c), row);
    }

    private void neighborRetention(int peerSlot) throws Exception {
        int base = 0x8495b0, firstRow = 0x849664, stride = 40;
        int tableSize = call(0x3091c);
        equal("neighbor storage boundary", tableSize, 0x4c4);
        write(base + tableSize, 1, 0x71);
        call(0x53b58);
        equal("next byte untouched", read(base + tableSize, 1), 0x71);
        equal("initial free row", call(0x53c2c), firstRow);
        int capacity = read(0x84347c, 1);
        equal("factory neighbor capacity", capacity, 26);
        for (int i = 0; i < capacity; i++) {
            int row = firstRow + i * stride;
            equal("next free row", read(row, 4), i + 1 < capacity ? row + stride : 0);
        }
        equal("initial active count", call(0x53cc8), 0);
        equal("no parent address", call(0x53fdc), 0xfffe);
        int other = 0x4567, otherSlot = mapAddress(other);
        int threshold = read(0x843480, 1);
        equal("factory neighbor LQI threshold", threshold, 69);
        equal("below-threshold child skipped", neighbor(otherSlot, 1, threshold - 1), 0);
        equal("below-threshold parent accepted", neighbor(peerSlot, 0, threshold - 1), firstRow);
        equal("parent row", call(0x53e9c), firstRow);
        equal("parent address", call(0x53fdc), SECOND);
        equal("no child relationship", call(0x53e38), 0);
        int child = neighbor(otherSlot, 1, threshold);
        equal("child accepted at threshold", child, firstRow + stride);
        equal("has child relationship", call(0x53e38), 1);
        equal("one child", call(0x53cbc), 1);
        equal("same child refreshed in place", neighbor(otherSlot, 1, threshold + 1), child);
        equal("refreshed link quality", read(child + 0x26, 1), threshold + 1);
        equal("duplicate preserved active count", call(0x53cc8), 2);
        equal("duplicate preserved child count", call(0x53cbc), 1);
        equal("lookup by address-map slot", call(0x53c5c, peerSlot), firstRow);
        int ieee = BUFFER + 0x440, address = ieee + 8, slot = ieee + 10;
        equal("lookup by short address", call(0x54068, SECOND, ieee, slot), firstRow);
        equal("resolved IEEE low", read(ieee, 4), low(SECOND));
        equal("resolved IEEE high", read(ieee + 4, 4), HIGH_IEEE);
        equal("resolved slot", read(slot, 2), peerSlot);
        write(slot, 2, 0xffff);
        equal("lookup by IEEE", call(0x53ffc, address, ieee, slot), firstRow);
        equal("resolved short", read(address, 2), SECOND);
        equal("slot from IEEE lookup", read(slot, 2), peerSlot);
        equal("parent behind child", call(0x53fdc), SECOND);
        removeNeighbor(peerSlot, firstRow);
        equal("former parent absent from neighbor list", call(0x53c5c, peerSlot), 0);
        equal("parent address no longer available", call(0x53fdc), 0xfffe);
        equal("bound address still resolves", call(0x4fcb0, slot, SECOND), 0);
        equal("bound address still has original slot", read(slot, 2), peerSlot);
        equal("address-only entry has no neighbor", call(0x54068, SECOND, ieee, slot), 0);
        destinations(6, SECOND, GROUP);
        destinations(8, SECOND);
        removeNeighbor(otherSlot, child);
        equal("unbound address was released", call(0x4fcb0, slot, other), 0xff);
        equal("child count after removal", call(0x53cbc), 0);
        equal("child relationship after removal", call(0x53e38), 0);
        equal("empty neighbor table", call(0x53cc8), 0);
    }

    private void fullNeighborTable() throws Exception {
        initialize();
        call(0x53b58);
        int capacity = read(0x84347c, 1);
        equal("spare capacity reported", call(0x53d94), 1);
        int[] slots = new int[capacity];
        int[] rows = new int[capacity];
        for (int i = 0; i < capacity; ++i) {
            slots[i] = mapAddress(0x5000 + i);
            rows[i] = neighbor(slots[i], i == 0 ? 0 : 1, 130);
            if (rows[i] == 0) throw new IllegalStateException("neighbor insertion failed at " + i);
        }
        equal("all slots occupied", call(0x53cc8), capacity);
        equal("free list empty", call(0x53c2c), 0);
        equal("parent and children protected", call(0x53d94), 0);
        int candidate = mapAddress(0x5100);
        equal("strong candidate cannot displace parent or child", neighbor(candidate, 2, 220), 0);
        int victim = capacity - 1;
        removeNeighbor(slots[victim], rows[victim]);
        slots[victim] = mapAddress(0x5000 + victim);
        equal("ordinary neighbor occupies freed row", neighbor(slots[victim], 2, 130), rows[victim]);
        equal("full table with replaceable row", call(0x53d94), 1);
        int route = 0x84c3b8;
        write(route, 2, 0x5000 + victim);
        write(route + 2, 2, 0x5000 + victim);
        write(route + 4, 1, 0);
        write(route + 5, 1, 2);
        equal("route flag protects remaining candidate", call(0x53d94), 0);
        equal("stronger peer cannot replace route-protected neighbor", neighbor(candidate, 2, 220), 0);
        write(route + 5, 1, 0);
        equal("clearing route flag permits replacement", call(0x53d94), 1);
        equal("equal LQI does not displace ordinary neighbor", neighbor(candidate, 2, 130), 0);
        equal("weaker LQI does not displace ordinary neighbor", neighbor(candidate, 2, 129), 0);
        equal("old row remains", call(0x53c5c, slots[victim]), rows[victim]);
        equal("stronger candidate takes its slot", neighbor(candidate, 2, 131), rows[victim]);
        equal("old neighbor removed", call(0x53c5c, slots[victim]), 0);
        equal("new neighbor reachable", call(0x540d8, 0x5100), rows[victim]);
        equal("full table remains full", call(0x53cc8), capacity);
        equal("parent retained", call(0x53fdc), 0x5000);
    }

    private void departedPeer(int peerSlot) throws Exception {
        int row = neighbor(peerSlot, 0, 120);
        if (row == 0) throw new IllegalStateException("peer could not return to neighbor table");
        int update = call(0x14c8);
        if (update == 0) throw new IllegalStateException("no update buffer");
        write(update + 8, 4, low(SECOND));
        write(update + 12, 4, HIGH_IEEE);
        write(update + 16, 2, SECOND);
        write(update + 18, 1, 2);
        call(0x36e3c, 0x59324); // Factory callback table registered at startup.
        callUntil(0x4e3b0, 0x4e484, update);
        equal("registered application leave handler", reg("r3"), 0x231ad);
        int notice = reg("r0");
        equal("departing IEEE low", read(notice, 4), low(SECOND));
        equal("departing IEEE high", read(notice + 4, 4), HIGH_IEEE);
        equal("rejoin flag", read(notice + 8, 1), 0);
        resumeUntil(0x231ac);
        equal("factory leave handler returns immediately", read(0x231ac, 2), 0x0770);
        resumeUntil(0x4b888);
        equal("clean bindings for departing peer", reg("r0"), peerSlot);
        resumeUntil(0x54310);
        equal("remove departed neighbor", reg("r0"), peerSlot);
        resumeUntil(RETURN);
        equal("update buffer released", read(update + 0xc3, 1) & 1, 0);
        equal("departed neighbor gone", call(0x53c5c, peerSlot), 0);
        equal("departed address gone", call(0x4fcb0, BUFFER, SECOND), 0xff);
    }

    private void bindingTable() throws Exception {
        initialize();
        write(0x847ddd, 1, 4);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x4b2f8);
        write(0x847e1a, 2, FIRST);
        write(0x847e0c, 4, low(FIRST));
        write(0x847e10, 4, HIGH_IEEE);
        int sourceSlot = mapAddress(FIRST), peerSlot = mapAddress(SECOND);
        equal("unused address", call(0x4b608, peerSlot), 0);
        bindingCommand(0x22, 6, SECOND, 0x88);
        bindingCommand(0x21, 6, SECOND, 0);
        bindingCommand(0x21, 8, SECOND, 0);
        bindingCommand(0x21, 6, GROUP, 0);
        bindingCommand(0x21, 6, GROUP, 0);
        equal("three distinct bindings", read(0x84926e, 1), 3);
        equal("source slot is referenced", call(0x4b608, sourceSlot), 1);
        equal("peer slot is referenced", call(0x4b608, peerSlot), 1);
        destinations(6, SECOND, GROUP);
        destinations(8, SECOND);
        bindingCommand(0x22, 8, SECOND, 0);
        destinations(8);
        bindingCommand(0x21, 8, SECOND, 0);
        neighborRetention(peerSlot);
        departedPeer(peerSlot);
        destinations(8);
        destinations(6, GROUP);
        equal("peer released", call(0x4b608, peerSlot), 0);
        equal("local source still in use", call(0x4b608, sourceSlot), 1);
        equal("one binding retained", read(0x84926e, 1), 1);
        bindingCommand(0x22, 6, SECOND, 0x88);
        peerSlot = mapAddress(SECOND);
        bindingCommand(0x21, 8, SECOND, 0);
        int size = call(0x30914), record = BUFFER + 0x800;
        call(0x4b310, 0);
        equal("read occupied binding table", call(0x2ca8c, 1, 2, 6, size, record), 0);
        equal("two persisted bindings before clear", read(record + 2, 1), 2);
        call(0x4b49c);
        destinations(6);
        destinations(8);
        equal("source released after table clear", call(0x4b608, sourceSlot), 0);
        equal("peer released after table clear", call(0x4b608, peerSlot), 0);
        equal("read persisted binding table", call(0x2ca8c, 1, 2, 6, size, record), 0);
        for (byte b : cpu.readMemory(toAddr(record), size)) equal("persisted empty binding table", b, 0);
    }

    private void localIdentity() {
        write(0x847e1a, 2, FIRST);
        write(0x847e66, 2, FIRST);
        for (int address : new int[]{0x847e0c, 0x847e7c}) {
            write(address, 4, low(FIRST));
            write(address + 4, 4, HIGH_IEEE);
        }
    }

    private void saveBind(int cluster, int destination) throws Exception {
        bindingCommand(0x21, cluster, destination, 0);
        for (int i = 0; call(0x32bcc) != 0; i++) {
            if (i == 32) throw new IllegalStateException("binding callbacks did not drain");
            call(0x32be8);
        }
    }

    private void restoreBindings() throws Exception {
        initialize();
        equal("no binding record on first start", call(0x4b344), 3);
        write(0x847ddd, 1, 4);
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        call(0x4b2f8);
        localIdentity();
        mapAddress(FIRST);
        int previousPeerSlot = mapAddress(SECOND);
        int third = 0x4567;
        mapAddress(third);
        saveBind(6, SECOND);
        saveBind(8, SECOND);
        saveBind(6, GROUP);
        saveBind(8, third);
        destinations(6, SECOND, GROUP);
        destinations(8, SECOND, third);
        int record = BUFFER + 0x800;
        equal("find binding address records", call(0x2ca8c, 0, 1, 0xff, 10, record), 0);
        int last = read(record, 2), bank = read(record + 2, 1), found = 0;
        for (int i = 0; i <= last; i++) {
            if (call(0x2c54c, 1, 3, bank, i, 10, record) != 0) continue;
            int peer = read(record + 2, 4);
            if (peer == low(SECOND) || peer == low(third)) {
                int mask = peer == low(SECOND) ? 1 : 4;
                equal("persisted destination-slot mask", read(record, 2), mask);
                equal("extended address high word", read(record + 6, 4), HIGH_IEEE);
                found |= mask;
            }
        }
        equal("both unicast peers persisted", found, 5);
        bindingCommand(0x21, 5, GROUP, 0);
        destinations(5, GROUP);
        if (call(0x32bcc) == 0) throw new IllegalStateException("missing deferred binding save");
        byte[] saved = cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH);

        for (boolean known : new boolean[]{false, true}) {
            initialize();
            cpu.writeMemory(toAddr(NETWORK_FLASH), saved);
            localIdentity();
            // Shift the address table so persisted slot numbers cannot work by accident.
            mapAddress(0x4100);
            mapAddress(0x4101);
            int knownSlot = known ? mapAddress(SECOND) : -1;
            callUntil(0x4bf80, 0x4b344);
            equal("binding table still empty", read(0x84926e, 1), 0);
            resumeUntil(0x4fd2c);
            resumeUntil(RETURN);
            equal("restored binding count", read(0x84926e, 1), 4);
            destinations(5);
            destinations(6, SECOND, GROUP);
            destinations(8, SECOND, third);
            write(BUFFER, 4, low(SECOND));
            write(BUFFER + 4, 4, HIGH_IEEE);
            equal("restored peer lookup by IEEE", call(0x4fd2c, BUFFER + 8, BUFFER), 0);
            int slot = read(BUFFER + 8, 2);
            if (slot == previousPeerSlot) throw new IllegalStateException("original slot reused");
            if (known) equal("existing map entry reused", slot, knownSlot);
            int flags = read(0x4ffc0, 4) + 20 * slot + 0x1f;
            if (!known) equal("restore flagged the new address-map entry", read(flags, 1) & 8, 8);
            int old = read(flags, 1);
            call(0x4ff88, 0, slot);
            equal("clear one map bit", read(flags, 1), old & ~8);
            call(0x4ff88, 1, slot);
            equal("set one map bit", read(flags, 1), old | 8);
        }
    }

    @Override public void run() throws Exception {
        try {
            bindingTable();
            restoreBindings();
            fullNeighborTable();
            println("PASS factory binding table and neighbor cleanup");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
