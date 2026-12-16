// Restore synthetic parent and child records in a new emulator using only saved flash.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZNeighborRestore extends C01ZNetworkFlashFixture {
    private static final int OLD_PARENT = 0x2101, PARENT = 0x2102, CHILD = 0x2103, ROUTER = 0x2104;
    private static final int WORK = BUFFER + 0x100, IEEE = BUFFER + 0x200, SLOT = IEEE + 8;
    private static final int HIGH = 0x02112233;

    private int low(int identity) { return 0x44550000 | identity; }
    private void ieee(int identity) throws Exception {
        write(IEEE, 4, low(identity));
        write(IEEE + 4, 4, HIGH);
    }
    private void boot(byte[] flash, int timeoutExponent) throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        if (flash != null) cpu.writeMemory(toAddr(NETWORK_FLASH), flash);
        startup("c", 0);
        call(0x32618);
        write(0x847e7b, 1, timeoutExponent);
        callUntil(0x4e9b0, 0x4fa6c, 0);
        resumeUntil(0x54950);
        resumeUntil(0x55594); // Neighbor restoration has returned to network initialization.
    }
    private byte[] flash() { return cpu.readMemory(toAddr(NETWORK_FLASH), NETWORK_END - NETWORK_FLASH); }

    private int add(int address, int flags, int depth) throws Exception {
        ieee(address);
        equal("map peer", call(0x4fda0, address, IEEE, SLOT), 0);
        cpu.writeMemory(toAddr(WORK), new byte[40]);
        write(WORK + 0x1a, 2, read(SLOT, 2));
        write(WORK + 0x22, 1, flags);
        write(WORK + 0x24, 1, depth);
        write(WORK + 0x26, 1, 125);
        write(WORK + 0x27, 1, 2);
        int row = call(0x545a4, WORK, 0);
        if (row == 0) throw new IllegalStateException("neighbor was not admitted");
        return row;
    }

    private void confirmChild(int child) throws Exception {
        cpu.writeMemory(toAddr(WORK), new byte[20]);
        write(WORK, 2, CHILD);
        write(WORK + 8, 1, 2); // Short-address confirmation.
        write(WORK + 16, 1, 0x41);
        callUntil(0x48e48, 0x1618, WORK);
        equal("scheduled neighbor writer", reg("r0"), 0x50031);
        resumeUntil(RETURN);
        equal("child relationship promoted", (read(child + 0x22, 1) >> 4) & 7, 1);
        if (call(0x32a74, 0, WORK) == 0) throw new IllegalStateException("missing child persistence event");
        equal("child callback", read(WORK, 4), 0x50031);
        int p = read(WORK + 4, 4);
        equal("persist child short address", read(p, 2), CHILD);
        equal("persist child IEEE", read(p + 2, 4), low(CHILD));
        equal("persist child depth", read(p + 10, 1), 4);
        call(0x50030, p);
    }

    private int restored(int address, int flags, int depth) throws Exception {
        int row = call(0x540d8, address);
        if (row == 0) throw new IllegalStateException("missing restored address " + address);
        ieee(address);
        equal("same row via IEEE", call(0x54154, IEEE), row);
        equal("restored type, relationship and receiver flag", read(row + 0x22, 1), 0x80 | flags);
        equal("restored depth", read(row + 0x24, 1), depth);
        equal("LQI starts empty", read(row + 0x26, 1), 0);
        equal("outgoing cost starts empty", read(row + 0x27, 1), 0);
        return row;
    }

    private void refreshLink() throws Exception {
        int header = WORK, command = WORK + 0x40, list = WORK + 0x60;
        int msg = call(0x14c8);
        if (msg == 0) throw new IllegalStateException("no link status buffer");
        write(header + 2, 2, PARENT);
        write(header + 0x19, 1, 8);
        write(msg + 0x1d, 1, 13);
        write(msg + 0x27, 1, 119);
        write(command + 4, 4, list);
        write(command + 8, 1, 0x61);
        write(list, 2, read(0x847e66, 2));
        write(list + 2, 1, 2);
        call(0x4f154, msg, header, command);
        equal("one advertised live link", call(0x4ec64, WORK, 8), 1);
        equal("advertised parent", read(WORK, 2), PARENT);
        equal("measured forward and reported reverse cost", read(WORK + 2, 1), 0x21);
    }

    private void removeChild(int flags, int expectedStatus) throws Exception {
        write(WORK, 2, CHILD);
        write(WORK + 2, 4, low(CHILD));
        write(WORK + 6, 4, HIGH);
        write(WORK + 11, 1, flags);
        equal("remove persisted neighbor by IEEE and relationship", call(0x50200, WORK), expectedStatus);
    }

    private void joinTimeout(byte[] saved, int state) throws Exception {
        boot(saved, 0);
        add(ROUTER, 0x23, 6);
        write(0x847ddf, 1, state << 4);
        boolean polling = state == 1;
        write(0x847e47, 1, polling ? 0 : 1);
        int result = call(0x14c8);
        if (result == 0) throw new IllegalStateException("no join result buffer");
        write(result, 2, 0x1234);
        write(result + 2, 1, 0);
        write(result + 3, 1, 15);
        int clock = 0x800740, start = read(clock, 4);
        callUntil(0x37820, 0x2b3cc, result);
        if (polling) {
            equal("periodic parent poll callback", reg("r0"), 0x37551);
            equal("parent polling interval", reg("r2"), 500000);
            if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
            resumeUntil(0x2b3cc);
        }
        equal("join deadline callback", reg("r0"), 0x36e55);
        equal("retained join result", reg("r1"), result);
        equal("factory join deadline in microseconds", reg("r2"), 5000000);
        resumeUntil(RETURN);
        if (polling) {
            write(clock, 4, start + 8000000);
            callUntil(0x2b53c, 0x37550);
            resumeUntil(0x37530);
            resumeUntil(RETURN);
            if (call(0x32a74, 3, WORK) == 0) throw new IllegalStateException("no join-time poll");
            int poll = read(WORK + 4, 4);
            equal("join-time sync primitive", read(poll + 0xc0, 1), 0x87);
            call(0x32698, poll);
        }
        write(clock, 4, start + 80000000 - 1);
        call(0x2b53c);
        equal("pending one clock tick before deadline", read(0x84da3c, 4), result);
        if (call(0x540d8, ROUTER) == 0) throw new IllegalStateException("volatile router removed early");
        write(clock, 4, start + 80000000);
        callUntil(0x2b53c, 0x36e54);
        resumeUntil(0x4fa6c);
        resumeUntil(0x54950);
        resumeUntil(RETURN);
        equal("timer cleared", read(0x84da2c, 4), 0);
        equal("result owner cleared", read(0x84da3c, 4), 0);
        equal("volatile router gone", call(0x540d8, ROUTER), 0);
        equal("volatile router address gone", call(0x4fcb0, SLOT, ROUTER), 0xff);
        restored(PARENT, 3, 2);
        restored(CHILD, 0x14, 4);
        if (call(0x32a74, 0, WORK) == 0) throw new IllegalStateException("missing join completion");
        equal("join completion callback", read(WORK, 4), 0x36d79);
        equal("original completion buffer", read(WORK + 4, 4), result);
        equal("reported timeout status", read(result, 1), 0xf3);
        equal("retained channel", read(result + 1, 1), 15);
        equal("retained join short address", read(result + 4, 2), 0x1234);
        call(0x36d78, result);
        equal("join state idle after callback", read(0x847ddf, 1) >> 4, 0);
    }

    private void saveChild(int address, int identity, int depth) throws Exception {
        int record = call(0x310bc, 12);
        write(record, 2, address);
        write(record + 2, 4, low(identity));
        write(record + 6, 4, HIGH);
        write(record + 10, 1, depth);
        write(record + 11, 1, 0x14);
        call(0x50030, record);
    }

    private void replaceRecords(byte[] saved) throws Exception {
        boot(saved, 0);
        saveChild(CHILD, CHILD, 9);
        boot(flash(), 0);
        restored(CHILD, 0x14, 4); // An unchanged address pair leaves the earlier depth intact.
        int nextShort = 0x2180, nextIdentity = 0x2181;
        saveChild(nextShort, CHILD, 5);
        boot(flash(), 0);
        equal("stale short address removed", call(0x540d8, CHILD), 0);
        ieee(CHILD);
        int row = call(0x54154, IEEE);
        if (row == 0) throw new IllegalStateException("child lost across address change");
        equal("new short address retained", call(0x540d8, nextShort), row);
        equal("updated metadata", read(row + 0x24, 1), 5);
        saveChild(nextShort, nextIdentity, 6);
        boot(flash(), 0);
        ieee(CHILD);
        equal("old IEEE removed on short-address reuse", call(0x54154, IEEE), 0);
        ieee(nextIdentity);
        row = call(0x54154, IEEE);
        if (row == 0) throw new IllegalStateException("replacement child missing");
        equal("short address points to replacement", call(0x540d8, nextShort), row);
        equal("replacement metadata", read(row + 0x24, 1), 6);
        equal("exactly parent and replacement", call(0x53cc8), 2);
        int parent = call(0x53e9c);
        call(0x54310, read(parent + 0x1a, 2));
        call(0x500f8);
        boot(flash(), 0);
        equal("no persisted parent after saving without one", call(0x53fdc), 0xfffe);
        equal("replacement child retained", call(0x53cc8), 1);
    }

    private void directJoinRequest() throws Exception {
        boot(null, 0);
        int address = 0x2710;
        for (int attempt = 0; attempt < 2; attempt++) {
            equal("direct join API accepted request", call(0x36520, low(address), HIGH,
                                                         address | (8 << 16)), 0);
            callUntil(0x4f5e8, 0x533c0);
            int p = reg("r0");
            equal("request IEEE low", read(p, 4), low(address));
            equal("request IEEE high", read(p + 4, 4), HIGH);
            equal("request short address", read(p + 8, 2), address);
            equal("request capability", read(p + 10, 1), 8);
            resumeUntil(RETURN);
            if (call(0x32a74, 0, WORK) == 0) throw new IllegalStateException("missing direct join confirmation");
            equal("direct join confirmation callback", read(WORK, 4), 0x377a1);
            equal("confirmation buffer", read(WORK + 4, 4), p);
            equal("direct join result", read(p + 8, 1), attempt == 0 ? 0 : 0xc5);
            call(0x377a0, p);
            equal("released direct join result", read(p + 0xc3, 1) & 1, 0);
            equal("exactly one child registered", call(0x53cc8), 1);
        }
    }

    private int postPoll(int mode, int address) throws Exception {
        int indication = call(0x14c8);
        if (indication == 0) throw new IllegalStateException("no MAC poll buffer");
        write(indication, 1, mode);
        write(indication + 1, 2, address);
        call(0x32c14, 1, 0x63, indication);
        return indication;
    }

    private void timeoutRequest(int peer, int code, int configuration, int expectedStatus, int support)
            throws Exception {
        // Begin at the Network Command dispatcher boundary with decoded NWK fields.
        int packet = call(0x14c8), header = WORK, command = WORK + 0x40;
        cpu.writeMemory(toAddr(header), new byte[32]);
        write(header + 2, 2, peer);
        write(header + 0x10, 4, low(peer));
        write(header + 0x14, 4, HIGH);
        write(command, 1, 0x0b);
        write(command + 4, 1, code);
        write(command + 5, 1, configuration);
        if (expectedStatus < 0) {
            callUntil(0x335f4, 0x32698, packet, header, command);
            equal("unhandled request buffer", reg("r0"), packet);
            resumeUntil(RETURN);
            equal("unhandled request released", read(packet + 0xc3, 1) & 1, 0);
            return;
        }
        callUntil(0x335f4, 0x335c4, packet, header, command);
        equal("response uses original buffer", reg("r0"), packet);
        equal("destination is requesting child", read(reg("r1"), 2), peer);
        equal("one-hop response", read(reg("r1") + 6, 1), 1);
        resumeUntil(0x5103c);
        equal("response command", read(reg("r2"), 1), 0x0c);
        equal("response status", read(reg("r2") + 1, 1), expectedStatus);
        equal("parent keepalive support", read(reg("r2") + 2, 1), support);
        equal("response length", reg("r3"), 3);
        equal("transmission confirmation handle", read(packet + 0xc1, 1), 0xce);
        call(0x32698, packet); // The fixture captured the serialized response at NWK output.
    }

    private void negotiatedTimeout(byte[] saved) throws Exception {
        boot(saved, 0);
        int child = restored(CHILD, 0x14, 4), parent = restored(PARENT, 3, 2);
        write(0x847ddd, 1, read(0x847ddd, 1) | 4);
        for (int code = 0; code <= 14; code++) {
            int options = (code & 1) == 0 ? 1 : 3;
            write(0x847e7a, 1, options);
            timeoutRequest(CHILD, code, 0, 0, options);
            int seconds = code == 0 ? 10 : 60 << code;
            equal("negotiated aging interval", read(child + 0x14, 4), seconds);
            equal("fresh countdown", read(child + 0x10, 4), seconds);
        }
        int period = read(child + 0x14, 4);
        timeoutRequest(CHILD, 15, 0, 1, 0);
        timeoutRequest(CHILD, 1, 1, 1, 0);
        equal("unsupported request preserves period", read(child + 0x14, 4), period);
        int parentSeconds = read(parent + 0x10, 4);
        timeoutRequest(PARENT, 0, 0, -1, 0);
        equal("router parent countdown untouched", read(parent + 0x10, 4), parentSeconds);
        timeoutRequest(0x2199, 0, 0, -1, 0);

        write(0x847e7a, 1, 1);
        timeoutRequest(CHILD, 1, 0, 0, 1);
        write(child + 0x10, 4, 3);
        postPoll(2, CHILD);
        call(0x4f5e8);
        equal("ordinary child poll reloads negotiated interval", read(child + 0x10, 4), 120);
        boot(flash(), 0);
        child = restored(CHILD, 0x14, 4);
        equal("cold restore reapplies default interval", read(child + 0x14, 4), 10);
    }

    private void childPoll(byte[] saved, int exponent) throws Exception {
        boot(saved, exponent);
        int row = restored(CHILD, 0x14, 4), period = exponent == 0 ? 10 : 240;
        equal("confirmed child eligible with zero link cost", call(0x541cc, CHILD), row);
        equal("restored parent needs link cost", call(0x541cc, PARENT), 0);
        int parent = call(0x540d8, PARENT), limit = read(0x84348c, 1);
        write(parent + 0x27, 1, limit);
        equal("parent excluded at cost limit", call(0x541cc, PARENT), 0);
        write(parent + 0x27, 1, limit - 1);
        equal("parent eligible below cost limit", call(0x541cc, PARENT), parent);

        int state = read(0x847ddd, 1), options = read(0x847e7a, 1);
        for (int trial = 0; trial < 4; trial++) {
            write(0x847ddd, 1, trial == 0 ? state & ~4 : state | 4);
            write(0x847e7a, 1, trial == 1 ? options | 2 : options & ~2);
            write(row + 0x10, 4, 3);
            write(row + 0x21, 1, 0);
            int indication = postPoll(trial == 2 ? 3 : 2, CHILD);
            callUntil(0x4f5e8, 0x54df4);
            equal("queued poll indication", reg("r0"), indication);
            resumeUntil(RETURN);
            equal("child timeout after poll", read(row + 0x10, 4), trial == 3 ? period : 3);
            equal("timeout period unchanged", read(row + 0x14, 4), period);
            equal("poll flag", read(row + 0x21, 1), trial == 3 ? 1 : 0);
            equal("poll indication released", read(indication + 0xc3, 1) & 1, 0);
        }

        call(0x4cc20, 1);
        equal("factory-installed poll handler", read(0x8479ac, 4), 0x4c751);
        equal("poll handler starts at first neighbor", read(0x84d84c, 2), 1);
        write(0x847ddd, 1, state & ~4);
        // Match the restored child via the real poll queue; stop at APS submission.
        int childIndex = -1;
        for (int i = 0; i < call(0x53cc8); i++) {
            if (call(0x54204, i) == row) childIndex = i;
        }
        if (childIndex < 0) throw new IllegalStateException("child absent from active neighbor list");
        postPoll(2, CHILD);
        callUntil(0x4f5e8, 0x4c750);
        equal("matched poll address", reg("r0"), CHILD);
        resumeUntil(0x4ad90);
        int descriptor = reg("r0");
        equal("response destination", read(descriptor + 8, 2), CHILD);
        equal("APS command ID", read(read(descriptor + 4, 4), 1), 5);
        equal("response length", read(descriptor + 17, 1), 35);
        equal("scan resumes after matched neighbor", read(0x84d84d, 1), childIndex + 1);
        // Model APS accepting ownership, then finish the original poll with no radio transmission.
        int responsePacket = read(descriptor, 4);
        cpu.writeRegister("pc", reg("lr"));
        resumeUntil(RETURN);
        call(0x32698, responsePacket);
        equal("callback retained after match", read(0x8479ac, 4), 0x4c751);
        int indication = postPoll(2, 0x2199);
        callUntil(0x4f5e8, 0x54eac);
        equal("poll callback short address", reg("r0"), 0x2199);
        equal("poll dispatch target", reg("r3"), 0x4c751);
        resumeUntil(0x4c750);
        resumeUntil(0x54d50);
        resumeUntil(RETURN);
        equal("no matching neighbor clears handler", read(0x8479ac, 4), 0);
        equal("scan state cleared", read(0x84d84c, 2), 0);
        equal("poll buffer released", read(indication + 0xc3, 1) & 1, 0);
    }

    private void pollAfterNeighborLoss(byte[] saved) throws Exception {
        boot(saved, 0);
        int tracker = read(0x54ea4, 4), missing = 0x2199;
        equal("empty poll tracker after boot", read(tracker, 2), 0xfffe);
        write(0x847ddd, 1, read(0x847ddd, 1) | 4);
        write(0x847e7a, 1, read(0x847e7a, 1) & ~2);
        int child = restored(CHILD, 0x14, 4);
        for (int attempt = 0; attempt < 2; attempt++) {
            int poll = postPoll(2, missing);
            callUntil(0x4f5e8, 0x54d5c);
            equal("selected unrecognized short address", reg("r1"), missing);
            equal("original poll buffer", reg("r0"), poll);
            equal("pending poll address", read(tracker, 2), missing);
            resumeUntil(0x50f3c);
            equal("local leave command buffer", reg("r0"), poll);
            equal("direct destination", reg("r2"), missing);
            int command = read(reg("sp"), 4);
            equal("rejoin requested in leave command", read(command, 2), 0x6004);
            // Stop at network output and recycle the captured buffer.
            call(0x32698, poll);

            write(child + 0x10, 4, 1);
            postPoll(2, CHILD);
            call(0x4f5e8);
            equal("known child renewed", read(child + 0x10, 4), 10);
            equal("known child leaves outstanding address intact", read(tracker, 2), missing);
            int other = postPoll(2, missing + 1);
            call(0x4f5e8);
            equal("second unknown peer does not replace the first", read(tracker, 2), missing);
            equal("other poll released", read(other + 0xc3, 1) & 1, 0);
            int same = postPoll(2, missing);
            call(0x4f5e8);
            equal("next poll from original peer clears tracker", read(tracker, 2), 0xfffe);
            equal("repeat poll released", read(same + 0xc3, 1) & 1, 0);
        }
    }

    private void clearNeighborWords(byte[] saved) throws Exception {
        boot(saved, 0);
        int first = read(0x53c20, 4) + 0xb4, count = read(0x84347c, 1);
        equal("word offset in neighbor row", read(0x5494c, 4) - first, 0x1c);
        int width = 0x28;
        for (int i = 0; i < count; i++) write(first + i * width + 0x1c, 4, 0x1000 + i);
        byte[] expected = cpu.readMemory(toAddr(first), count * width);
        for (int i = 0; i < count; i++) java.util.Arrays.fill(expected, i * width + 0x1c, i * width + 0x20, (byte)0);
        equal("clear returned normally", call(0x54918), 0);
        if (!java.util.Arrays.equals(expected, cpu.readMemory(toAddr(first), expected.length)))
            throw new IllegalStateException("neighbor row changed outside cleared field");
        equal("registered neighbors retained", call(0x53cc8), 2);
        equal("parent still selected", call(0x53fdc), PARENT);
        restored(CHILD, 0x14, 4);
    }

    private void existingParentIgnoresAssociation(byte[] saved) throws Exception {
        boot(saved, 0);
        int oldAddress = read(0x847e66, 2);
        call(0x33170, 0x5b438);
        write(0x847e88, 2, 0x6123);
        int p = call(0x14c8);
        write(p + 8, 2, 0x6677);
        write(p + 10, 1, 0);
        equal("successful MAC confirmation posted", call(0x32c14, 1, 0x46, p), 0);
        callUntil(0x4f5e8, 0x52bf0);
        resumeUntil(0x32698);
        equal("unused confirmation buffer", reg("r0"), p);
        resumeUntil(RETURN);
        equal("original parent retained", call(0x53fdc), PARENT);
        equal("local network address retained", read(0x847e66, 2), oldAddress);
        equal("allocation range retained", read(0x847e88, 2), 0x6123);
        equal("confirmation released", read(p + 0xc3, 1) & 1, 0);
    }

    private void childAging(byte[] saved) throws Exception {
        boot(saved, 0);
        int child = restored(CHILD, 0x14, 4), parent = restored(PARENT, 3, 2);
        int control = read(0x3377c, 4) + 0xb3;
        write(parent + 0x10, 4, 1);
        write(parent + 0x14, 4, 1);
        write(control, 1, 0);
        call(0x36674);
        int origin = read(0x800740, 4);
        write(0x800740, 4, origin + 16000000);
        call(0x2b53c);
        equal("aging disabled before confirmation", read(child + 0x10, 4), 10);
        int p = call(0x14c8), header = WORK + 0x300;
        write(header, 2, 8);
        write(header + 2, 2, CHILD);
        write(header + 4, 2, 0x2233);
        write(header + 6, 1, 1);
        write(p + 4, 4, header);
        write(p + 8, 1, 0xce);
        write(p + 9, 1, 0);
        write(p + 10, 2, CHILD);
        equal("successful local MAC completion", call(0x32c14, 1, 0x41, p), 0);
        callUntil(0x4f5e8, 0x3376c);
        resumeUntil(RETURN);
        equal("aging enabled by confirmation", read(control, 1), 1);
        equal("confirmation released", read(p + 0xc3, 1) & 1, 0);
        for (int tick = 1; tick <= 11; tick++) {
            write(0x800740, 4, origin + (tick + 1) * 16000000);
            callUntil(0x2b53c, 0x33780);
            resumeUntil(RETURN);
            if (tick < 10) {
                equal("child still registered", call(0x540d8, CHILD), child);
                equal("remaining child seconds", read(child + 0x10, 4), 10 - tick);
            } else equal("expired child absent", call(0x540d8, CHILD), 0);
            equal("sweep runs through last active tick", read(control, 1), tick <= 10 ? 1 : 0);
            equal("parent timeout unaffected", read(parent + 0x10, 4), 1);
        }
        equal("parent survives child expiry", call(0x53fdc), PARENT);
        boot(flash(), 0);
        equal("child absent after cold boot", call(0x540d8, CHILD), 0);
        equal("saved parent restored", call(0x53fdc), PARENT);
    }

    private void provisionalTimeout(byte[] saved, boolean confirmed) throws Exception {
        boot(saved, 0);
        int row = add(ROUTER, 0x54, 4);
        int handle = read(0x54740, 4) + 0x28, timer = read(handle, 4);
        if (timer == 0) throw new IllegalStateException("missing provisional child timer");
        equal("provisional timer callback", read(timer, 4), 0x33869);
        equal("provisional timeout in ticks", read(timer + 8, 4), 5000000 * 16);
        int deadline = read(timer + 4, 4);
        if (confirmed) {
            write(WORK, 2, ROUTER);
            write(WORK + 8, 1, 2);
            write(WORK + 16, 1, 0x41);
            call(0x48e48, WORK);
            equal("child promoted", (read(row + 0x22, 1) >> 4) & 7, 1);
        }
        write(0x800740, 4, deadline - 1);
        call(0x2b53c);
        equal("row exists one tick before expiry", call(0x540d8, ROUTER), row);
        write(0x800740, 4, deadline);
        callUntil(0x2b53c, 0x33868);
        equal("provisional timer still refers to original row", reg("r0"), row);
        resumeUntil(RETURN);
        equal("only confirmed child survives deadline", call(0x540d8, ROUTER), confirmed ? row : 0);
        equal("provisional timer released", read(handle, 4), 0);
        equal("saved parent unchanged", call(0x53fdc), PARENT);
    }

    private void neighborListLinks(byte[] saved) throws Exception {
        boot(saved, 0);
        int activeHead = 0x84965c, freeHead = 0x849658;
        int count = call(0x53cc8);
        for (int mode : new int[]{0, 1}) {
            int head = mode == 0 ? activeHead : freeHead;
            int other = mode == 0 ? freeHead : activeHead;
            int original = read(head, 4), untouched = read(other, 4);
            int link = mode == 0 ? 4 : 0, sentinel = 0x12345678;
            write(WORK + 4 - link, 4, sentinel);
            call(0x53a40, mode, WORK);
            equal("row becomes selected list head", read(head, 4), WORK);
            equal("previous head linked", read(WORK + link, 4), original);
            equal("unrelated row link preserved", read(WORK + 4 - link, 4), sentinel);
            equal("other head untouched", read(other, 4), untouched);
            equal("list link leaves occupancy unchanged", call(0x53cc8), count);
            call(0x53a84, mode, WORK);
            equal("unlink restores original head", read(head, 4), original);
        }
    }

    private void sweepChildren(byte[] saved) throws Exception {
        boot(saved, 0);
        int provisional = 0x2110, routerChild = 0x2111, otherEndDevice = 0x2112;
        add(provisional, 0x54, 4);
        int router = add(routerChild, 0x13, 3);
        int endDevice = add(otherEndDevice, 0x24, 3);
        byte[] before = flash();
        call(0x54374);
        for (int removed : new int[]{CHILD, provisional}) {
            equal("child removed from neighbor table", call(0x540d8, removed), 0);
            equal("child address mapping removed", call(0x4fcb0, SLOT, removed), 0xff);
        }
        equal("parent retained", call(0x53fdc), PARENT);
        equal("router child retained", call(0x540d8, routerChild), router);
        equal("other end device retained", call(0x540d8, otherEndDevice), endDevice);
        byte[] after = flash();
        if (!java.util.Arrays.equals(before, after)) throw new IllegalStateException("network flash changed");
        boot(after, 0);
        restored(CHILD, 0x14, 4);
        equal("unsaved child still absent after boot", call(0x540d8, provisional), 0);
    }

    private void macReset(byte[] saved, boolean withSubscriber) throws Exception {
        boot(saved, 0);
        add(ROUTER, 0x23, 3);
        call(0x36e3c, 0x59324);
        equal("stock reset notification slot empty", read(0x59324 + 4, 4), 0);
        if (withSubscriber) {
            int callbacks = BUFFER + 0x300;
            write(callbacks + 4, 4, 0x2bf49); // A return stub supplied by this fixture.
            call(0x36e3c, callbacks);
        }
        int result = call(0x14c8);
        if (result == 0) throw new IllegalStateException("no reset confirmation buffer");
        write(result, 1, 0);
        callUntil(0x54bd0, 0x54950, result);
        resumeUntil(RETURN);
        restored(PARENT, 3, 2);
        restored(CHILD, 0x14, 4);
        equal("unsaved neighbor dropped on MAC reset", call(0x540d8, ROUTER), 0);
        equal("address-map entry survives MAC reset confirmation", call(0x4fcb0, SLOT, ROUTER), 0);
        if (call(0x32a74, 0, WORK) == 0) throw new IllegalStateException("missing reset notification");
        equal("deferred reset confirmation", read(WORK, 4), 0x36eb1);
        equal("original reset buffer", read(WORK + 4, 4), result);
        equal("preserved MAC status", read(result, 1), 0);
        if (withSubscriber) {
            callUntil(0x36eb0, 0x36ee4, result);
            equal("optional reset subscriber", reg("r3"), 0x2bf49);
            resumeUntil(0x2bf48);
            equal("subscriber receives original confirmation", reg("r0"), result);
            equal("buffer live during callback", read(result + 0xc3, 1) & 1, 1);
            resumeUntil(RETURN);
        } else call(0x36eb0, result);
        equal("completion buffer released", read(result + 0xc3, 1) & 1, 0);
    }

    @Override public void run() throws Exception {
        try {
            boot(null, 0);
            equal("initially empty", call(0x53cc8), 0);
            int old = add(OLD_PARENT, 3, 1);
            call(0x500f8);
            call(0x54310, read(old + 0x1a, 2));
            add(PARENT, 3, 2);
            int child = add(CHILD, 0x54, 4);
            confirmChild(child);
            add(ROUTER, 0x23, 3); // Ordinary unsaved neighbor.
            call(0x500f8);
            equal("two live routers before restart", call(0x4ec64, WORK, 8), 2);

            byte[] saved = flash();
            clearNeighborWords(saved);
            existingParentIgnoresAssociation(saved);
            childAging(saved);
            negotiatedTimeout(saved);
            pollAfterNeighborLoss(saved);
            provisionalTimeout(saved, false);
            provisionalTimeout(saved, true);
            neighborListLinks(saved);
            sweepChildren(saved);
            for (int exponent : new int[]{0, 2}) {
                childPoll(saved, exponent);
                boot(saved, exponent);
                equal("only saved neighbors restored", call(0x53cc8), 2);
                equal("old parent omitted", call(0x540d8, OLD_PARENT), 0);
                equal("ordinary neighbor omitted", call(0x540d8, ROUTER), 0);
                equal("ordinary address omitted", call(0x4fcb0, SLOT, ROUTER), 0xff);
                equal("restored parent", call(0x53fdc), PARENT);
                restored(PARENT, 3, 2);
                int row = restored(CHILD, 0x14, 4);
                int timeout = exponent == 0 ? 10 : 240;
                equal("child aging countdown", read(row + 0x10, 4), timeout);
                equal("child aging interval", read(row + 0x14, 4), timeout);
                equal("no links advertised after restart", call(0x4ec64, WORK, 8), 0);
                refreshLink();
            }
            directJoinRequest();
            macReset(saved, false);
            macReset(saved, true);
            replaceRecords(saved);
            joinTimeout(saved, 1);
            joinTimeout(saved, 7);
            removeChild(0x20, 3);
            boot(flash(), 0);
            restored(CHILD, 0x14, 4);
            removeChild(0x10, 0);
            boot(flash(), 0);
            equal("removed child stayed absent after restart", call(0x540d8, CHILD), 0);
            equal("parent survived child removal", call(0x53fdc), PARENT);
            println("PASS factory saved neighbor restoration");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
