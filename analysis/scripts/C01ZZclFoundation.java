// Replay the factory request encoders and read a reporting rule through the light endpoint.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZZclFoundation extends C01ZZclFixture {
    private static final int PEER = BUFFER + 0x200, LIST = PEER + 0x40;
    private static final int VALUE = LIST + 0x40, IND = VALUE + 0x20, BODY = IND + 0x40;
    @Override protected int clusterId() { return 8; }
    @Override protected boolean useFactoryEventBuffers() { return true; }

    private void bytes(int address, int... data) {
        for (int i = 0; i < data.length; i++) write(address + i, 1, data[i]);
    }

    private void frame(int... expected) {
        if (outboundFrame == null) throw new IllegalStateException("missing outgoing ZCL frame");
        equal("cluster", outboundCluster, clusterId());
        equal("frame length", outboundFrame.length, expected.length);
        for (int i = 0; i < expected.length; i++)
            equal("frame byte " + i, outboundFrame[i] & 255, expected[i]);
    }

    private void deliverFrame() throws Exception {
        int[] data = new int[outboundFrame.length - 3];
        for (int i = 0; i < data.length; i++) data[i] = outboundFrame[i + 3] & 255;
        indicate(outboundFrame[0] & 255, outboundFrame[2] & 255, data);
    }

    private int decode(int entry, byte[] packet, int offset) throws Exception {
        int length = packet.length - offset;
        for (int i = 0; i < length; i++) write(BODY + i, 1, packet[offset + i]);
        write(IND + 13, 4, BODY);
        write(IND + 17, 2, length);
        int records = call(entry, IND);
        if (records == 0) throw new IllegalStateException("decoder allocation failed");
        return records;
    }

    private void reporting() throws Exception {
        bytes(LIST, 1, 0, 0, 0, 0x20, 3, 0, 0x2c, 1, 0, 0);
        write(VALUE, 1, 7);
        write(LIST + 11, 4, VALUE);
        call(0x3de08, 1, PEER, 8, 0, 0, 0x51, LIST);
        frame(0, 0x51, 6, 0, 0, 0, 0x20, 3, 0, 0x2c, 1, 7);
        deliverFrame();
        response(7, 0, 0, 0, 0);
        int configured = decode(0x3e7d0, outboundFrame, 3);
        equal("configure reply count", read(configured, 1), 1);
        equal("configure result and attribute", read(configured + 1, 4), 0);
        call(0x311b0, configured);

        int compact = decode(0x3e7d0, new byte[]{0}, 0);
        equal("one-byte success has no per-attribute records", read(compact, 1), 0);
        call(0x311b0, compact);

        bytes(LIST, 2, 0, 0, 0, 0, 0x34, 0x12);
        call(0x3e088, 1, PEER, 8, 0, 0, 0x52, LIST);
        frame(0, 0x52, 8, 0, 0, 0, 0, 0x34, 0x12);
        deliverFrame();
        response(9, 0, 0, 0, 0, 0x20, 3, 0, 0x2c, 1, 7, 0x86, 0, 0x34, 0x12);
        int settings = decode(0x3eab8, outboundFrame, 3);
        equal("read reply count", read(settings, 1), 2);
        equal("minimum seconds", read(settings + 6, 2), 3);
        equal("maximum seconds", read(settings + 8, 2), 300);
        equal("change", read(read(settings + 12, 4), 1), 7);
        equal("second status", read(settings + 16, 1), 0x86);
        equal("second attribute", read(settings + 18, 2), 0x1234);
        call(0x311b0, settings);

        bytes(LIST, 1, 1, 0x34, 0x12, 0, 0, 0, 0, 0, 0x78, 0x56);
        call(0x3de08, 1, PEER, 8, 0, 0, 0x53, LIST);
        frame(0, 0x53, 6, 1, 0x34, 0x12, 0x78, 0x56);
        int received = decode(0x3eab8, new byte[]{0, 1, 0x34, 0x12, 0x78, 0x56}, 0);
        equal("received direction", read(received + 2, 1), 1);
        equal("receive timeout", read(received + 10, 2), 0x5678);
        call(0x311b0, received);
    }

    private void attributes() throws Exception {
        bytes(LIST, 2, 0, 0, 0x12, 0x34);
        call(0x3cf18, 1, PEER, 8, 1, 0, 0x31, LIST);
        frame(0x10, 0x31, 0, 0, 0, 0x12, 0x34);
        call(0x3cfc4, 1, PEER, 8, 0x80001141, 1, 0, 0x32, LIST);
        frame(0x14, 0x41, 0x11, 0x32, 0, 0, 0, 0x12, 0x34);
        bytes(LIST, 1, 0x10, 0, 0x21);
        write(LIST + 4, 4, VALUE);
        write(VALUE, 2, 0x0123);
        call(0x3d5f4, 1, PEER, 8, 5, 1, 0, 0x33, LIST);
        frame(0x10, 0x33, 5, 0x10, 0, 0x21, 0x23, 1);
        call(0x3d72c, 1, PEER, 8, 0x80001141, 1, 0, 0x34, LIST);
        frame(0x14, 0x41, 0x11, 0x34, 2, 0x10, 0, 0x21, 0x23, 1);
        bytes(LIST, 0x10, 0, 3);
        call(0x3eef4, 1, PEER, 8, 0, 0, 0x35, LIST);
        frame(0, 0x35, 0x0c, 0x10, 0, 3);
        call(0x3effc, 1, PEER, 8, 0, 0, 0x36, LIST);
        frame(0, 0x36, 0x15, 0x10, 0, 3);

        int reports = decode(0x3ecb0, new byte[]{0, 0, 0x20, 53, 0x10, 0, 0x21, 0x23, 1}, 0);
        equal("attribute report count", read(reports, 1), 2);
        equal("first attribute", read(reports + 1, 2), 0);
        equal("second attribute", read(reports + 8, 2), 0x10);
        write(BODY + 3, 1, 99);
        equal("owned level value", read(read(reports + 4, 4), 1), 53);
        equal("owned transition value", read(read(reports + 11, 4), 2), 0x123);
        call(0x311b0, reports);
        int result = decode(0x3ee74, new byte[]{5, (byte)0x86}, 0);
        equal("default response command", read(result, 1), 5);
        equal("default response status", read(result + 1, 1), 0x86);
        call(0x311b0, result);
    }

    private void commandDiscovery() throws Exception {
        for (int command : new int[]{0x11, 0x13}) {
            int first = command == 0x11 ? 1 : 4, maximum = command == 0x11 ? 3 : 8;
            int parsed = decode(0x3f5e0, new byte[]{(byte)first, (byte)maximum}, 0);
            write(BODY, 2, 0xffff);
            equal("owned starting command", read(parsed, 1), first);
            equal("owned command limit", read(parsed + 1, 1), maximum);
            call(0x311b0, parsed);
            indicate(0, command, first, maximum);
            response(0x0b, command, 1);
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            callUntil(0x24d2e, 0x24d34);
            startup("c", 0);
            write(0x847ddd, 1, 4);
            call(0x250bc);
            callUntil(0x253f6, 0x25400);
            call(0x3f990);
            write(PEER, 2, 0x2345);
            write(PEER + 8, 2, 0x104);
            write(PEER + 15, 1, 1);
            write(PEER + 14, 1, 2);
            attributes();
            reporting();
            commandDiscovery();
        } finally { cpu.dispose(); }
        println("PASS factory ZCL attribute requests and reporting readback");
    }
}
