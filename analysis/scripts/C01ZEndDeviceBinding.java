// Replay normal ZDO end-device binding requests with two synthetic endpoints.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZEndDeviceBinding extends C01ZEndpointFixture {
    private static final int FIRST = 0x2345, SECOND = 0x3456, CLOCK = 0x800740;
    private static final int TIMER = 0x84da58, PENDING = 0x84da5c, MATCHES = 0x84da8c;

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        call(0x32618);
        call(0x4f9d0);
        write(0x847a64, 1, 0x44);
        outboundFrame = null;
    }

    private int low(int peer) { return 0x44550000 | peer; }
    private int endpoint(int peer) { return peer == FIRST ? 1 : 2; }

    private int indication(int cluster, int source, byte[] wire) throws Exception {
        int message = call(0x14c8);
        if (message == 0) throw new IllegalStateException("no indication buffer");
        write(message + 8, 2, cluster);
        write(message + 10, 2, wire.length);
        write(message + 12, 4, message + 0x60);
        write(message + 20, 2, source);
        cpu.writeMemory(toAddr(message + 0x60), wire);
        return message;
    }

    private int request(int peer, int profile, int[] inputs, int[] outputs) throws Exception {
        int descriptor = BUFFER + 0x100, frame = BUFFER + 0x180;
        write(descriptor, 2, peer);
        write(descriptor + 2, 2, profile);
        write(descriptor + 4, 4, low(peer));
        write(descriptor + 8, 4, 0x02112233);
        equal("known synthetic peer", call(0x4fda0, peer, descriptor + 4, BUFFER), 0);
        write(descriptor + 44, 1, endpoint(peer));
        write(descriptor + 45, 1, inputs.length);
        write(descriptor + 46, 1, outputs.length);
        for (int i = 0; i < inputs.length; i++) write(descriptor + 12 + 2*i, 2, inputs[i]);
        for (int i = 0; i < outputs.length; i++) write(descriptor + 28 + 2*i, 2, outputs[i]);
        callUntil(0x394e4, 0x2da80, descriptor, frame);
        equal("end-device bind request", reg("r2"), 0x20);
        int n = 16 + 2*(inputs.length + outputs.length);
        equal("cluster list payload length", reg("r3"), n);
        int p = read(reg("sp"), 4);
        equal("binding target", read(p + 1, 2), peer);
        equal("source endpoint", read(p + 11, 1), endpoint(peer));
        equal("requested profile", read(p + 12, 2), profile);
        equal("input count", read(p + 14, 1), inputs.length);
        for (int i = 0; i < inputs.length; i++) equal("input cluster", read(p + 15 + 2*i, 2), inputs[i]);
        int pos = p + 15 + 2*inputs.length;
        equal("output count", read(pos, 1), outputs.length);
        for (int i = 0; i < outputs.length; i++) equal("output cluster", read(pos + 1 + 2*i, 2), outputs[i]);
        byte[] wire = cpu.readMemory(toAddr(p), n);
        resumeUntil(RETURN);
        return indication(0x20, peer, wire);
    }

    private int holdFirst(int[] inputs, int[] outputs) throws Exception {
        int p = request(FIRST, 0x0104, inputs, outputs);
        outboundFrame = null;
        callUntil(0x3a120, 0x2b3cc, p);
        equal("binding timeout callback", reg("r0"), 0x37edd);
        equal("timeout argument", reg("r1"), p);
        equal("twenty-second window", reg("r2"), 20000000);
        resumeUntil(RETURN);
        equal("pending request retained", read(PENDING, 4), p);
        if (outboundFrame != null) throw new IllegalStateException("premature reply to first endpoint");
        return p;
    }

    private void pairReply(int peer, int seq, int status) throws Exception {
        resumeUntil(0x37e7c);
        resumeUntil(0x2da80);
        equal("end-device bind response", reg("r2"), 0x8020);
        equal("response destination", read(reg("r1"), 2), peer);
        equal("two-byte response", reg("r3"), 2);
        equal("original sequence and status", read(read(reg("sp"), 4), 2), seq | (status << 8));
    }

    private void timeout() throws Exception {
        initialize();
        int p = holdFirst(new int[]{6}, new int[]{8});
        int due = read(CLOCK, 4) + 320000000;
        write(CLOCK, 4, due - 1);
        call(0x2b53c);
        equal("still waiting one clock tick before expiry", read(PENDING, 4), p);
        write(CLOCK, 4, due);
        callUntil(0x2b53c, 0x37edc);
        pairReply(FIRST, 0x44, 0x85);
        resumeUntil(RETURN);
        equal("pending request cleared", read(PENDING, 4), 0);
        equal("binding timer cleared", read(TIMER, 4), 0);
    }

    private void comparePair(boolean sameProfile, boolean hasMatch, boolean alreadyBound) throws Exception {
        initialize();
        int first = holdFirst(new int[]{8}, new int[]{6,3});
        int second = request(SECOND, sameProfile ? 0x0104 : 0x0109, new int[]{hasMatch ? 6 : 4},
                new int[]{hasMatch ? 8 : 5});
        int status = sameProfile && hasMatch ? 0 : 0x86;
        callUntil(0x3a120, 0x3967c, second);
        if (sameProfile) {
            resumeUntil(0x37c64);
            equal("first output list length", reg("r0"), 2);
            equal("other input list length", reg("r2"), 1);
        }
        pairReply(SECOND, 0x45, status);
        pairReply(FIRST, 0x44, status);
        resumeUntil(RETURN);
        equal("first message released", read(first + 0xc3, 1) & 1, 0);
        equal("second message released", read(second + 0xc3, 1) & 1, 0);
        if (status != 0) {
            equal("no pending pair", read(PENDING, 4), 0);
            equal("no deferred work", call(0x32a74, 0, BUFFER), 0);
            return;
        }
        equal("two complementary cluster matches", read(MATCHES, 1), 2);
        equal("OnOff first", read(0x84da6c, 2), 6);
        equal("Level Control second", read(0x84da6e, 2), 8);
        if (call(0x32a74, 0, BUFFER) == 0) throw new IllegalStateException("no deferred binding");
        equal("initial unbind callback", read(BUFFER, 4), 0x392e1);
        callUntil(0x392e0, 0x39254, read(BUFFER + 4, 4));
        int seq = checkBindingFrame(0x22, FIRST, SECOND, 6);
        handleReply(0x22, FIRST, seq, alreadyBound ? 0 : 0x88, 0x39490);
        resumeUntil(0x39398);
        equal("selected create or remove", reg("r0"), alreadyBound ? 0 : 1);
        int command = alreadyBound ? 0x22 : 0x21;
        int callback = alreadyBound ? 0x394c4 : 0x394d4;
        equal("next response callback", reg("r1"), callback | 1);
        resumeUntil(0x39254);
        seq = checkBindingFrame(command, SECOND, FIRST, 8);
        handleReply(command, SECOND, seq, 0, callback);
        resumeUntil(0x39398);
        if (!alreadyBound) {
            resumeUntil(0x39254);
            seq = checkBindingFrame(command, FIRST, SECOND, 6);
            handleReply(command, FIRST, seq, 0, callback);
        }
        outboundFrame = null;
        resumeUntil(RETURN);
        if (outboundFrame != null) throw new IllegalStateException("unexpected additional bind or unbind");
        equal("pairing state released", read(PENDING, 4), 0);
        equal("cluster list exhausted", read(MATCHES, 1), 0);
    }

    private int checkBindingFrame(int command, int from, int to, int cluster) throws Exception {
        resumeUntil(0x2da80);
        equal("bind or unbind cluster", reg("r2"), command);
        equal("addressed source device", read(reg("r1"), 2), from);
        equal("extended-address request size", reg("r3"), 22);
        int p = read(reg("sp"), 4), seq = read(p, 1);
        equal("source IEEE low", read(p + 1, 4), low(from));
        equal("source IEEE high", read(p + 5, 4), 0x02112233);
        equal("source endpoint", read(p + 9, 1), endpoint(from));
        equal("binding cluster", read(p + 10, 2), cluster);
        equal("IEEE destination mode", read(p + 12, 1), 3);
        equal("destination IEEE low", read(p + 13, 4), low(to));
        equal("destination IEEE high", read(p + 17, 4), 0x02112233);
        equal("destination endpoint", read(p + 21, 1), endpoint(to));
        resumeUntil(RETURN);
        return seq;
    }

    private void handleReply(int command, int peer, int seq, int status, int callback) throws Exception {
        int msg = indication(0x8000 | command, peer, new byte[]{(byte)seq, (byte)status});
        callUntil(0x3a120, 0x37d88, msg);
        equal("binding response callback", reg("r3"), callback | 1);
        resumeUntil(callback);
    }

    @Override public void run() throws Exception {
        try {
            timeout();
            comparePair(false, true, false);
            comparePair(true, false, false);
            comparePair(true, true, true);
            comparePair(true, true, false);
            println("PASS factory end-device binding");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
