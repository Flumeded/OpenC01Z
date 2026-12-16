// Replay the stock Groups cluster and its deferred APS persistence across fresh CPU instances.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZGroups extends C01ZZclFixture {
    private static final int GROUP_NV = 0x205;
    private int cluster = 4;
    @Override protected int clusterId() { return cluster; }

    private void boot() throws Exception {
        startup("c", 0);
        call(0x32618); // Initialize the factory APS buffer pool.
        call(0x250bc);
        callUntil(0x253f6, 0x25400);
        equal("registered lighting indication callback", read(0x8482b0, 4), 0x3cf09);
        call(0x3668c); // Register the device-object endpoint.
        equal("registered endpoint-zero indication callback", read(0x8483c4, 4), 0x3a121);
        // Endpoint zero, profile zero: check dispatch before entering the ZDO handler.
        callUntil(0x49394, 0x49664, BUFFER);
        equal("endpoint-zero callback selected", reg("r3"), 0x3a121);
        // Stop when APS initialization moves on from the group table to the binding table.
        callUntil(0x4bf80, 0x4b344);
    }

    private void command(int id, int... payload) throws Exception { indicate(0x11, id, payload); }

    private void drain() throws Exception {
        int calls = 0;
        while (call(0x32bcc) != 0) {
            if (++calls > 32) throw new IllegalStateException("callback queue did not drain");
            call(0x32be8);
        }
    }

    private void list(int... expected) throws Exception {
        command(2, 0);
        response(2, expected);
    }
    private void groupLightCommand(int group, int cmd) throws Exception {
        int buffer = call(0x14c8);
        if (buffer == 0) throw new IllegalStateException("no APS buffer");
        write(buffer, 1, 1); // Group delivery, before endpoint selection.
        write(buffer + 2, 2, group);
        write(buffer + 5, 1, 1);
        write(buffer + 6, 2, 0x104);
        write(buffer + 8, 2, 6);
        write(buffer + 10, 2, 3);
        write(buffer + 12, 4, buffer + 0x30);
        write(buffer + 0x1f, 1, 1);
        write(buffer + 0x30, 1, 0x11);
        write(buffer + 0x31, 1, 7);
        write(buffer + 0x32, 1, cmd);
        call(0x48ba0, buffer);
        drain();
    }
    private void add(int lo, int hi, int status) throws Exception {
        command(0, lo, hi, 0); // Zero-length group name.
        response(0, status, lo, hi);
    }
    private void view(int lo, int hi, int status) throws Exception {
        command(1, lo, hi);
        response(1, status, lo, hi, 0);
    }

    private void identify(int seconds) throws Exception {
        cluster = 3;
        command(0, seconds, 0);
        cluster = 4;
        equal("IdentifyTime", stackAttribute(3, 0, 2), seconds);
    }

    private void conditionalMembership() throws Exception {
        command(5, 0x34, 0x12, 0);
        list(32, 0);
        identify(1);
        command(5, 0x34, 0x12, 0);
        list(31, 1, 0x34, 0x12);
        call(0x24ef0); // Run the factory one-second Identify countdown callback.
        equal("expired IdentifyTime", stackAttribute(3, 0, 2), 0);
        command(5, 0x78, 0x56, 0);
        view(0x78, 0x56, 0x8b);
        identify(30);
        command(5, 0x78, 0x56, 0);
        identify(0);
        command(5, 0xbc, 0x9a, 0);
        list(30, 2, 0x34, 0x12, 0x78, 0x56);
        command(2, 3, 0x78, 0x56, 0xbc, 0x9a, 0x34, 0x12);
        response(2, 30, 2, 0x78, 0x56, 0x34, 0x12);
        indicateTo(1, 0x1234, 0x11, 2, 0);
        if (outboundFrame != null) throw new IllegalStateException("group-addressed membership reply");
        drain();
    }

    private void membershipMessages() throws Exception {
        int groupIds = BUFFER + 0x80;
        write(groupIds, 2, 0x5678);
        write(groupIds + 2, 2, 0x1234);
        equal("membership request send status", call(0x40608, 1, BUFFER, 1, 0x37, 2, groupIds), 0);
        equal("request cluster", outboundCluster, 4);
        int[] expected = {0x11, 0x37, 2, 2, 0x78, 0x56, 0x34, 0x12};
        equal("membership request length", outboundFrame.length, expected.length);
        for (int i = 0; i < expected.length; i++)
            equal("membership request byte " + i, outboundFrame[i] & 255, expected[i]);

        int message = prepareIndication(2, 0x1234, 0x19, 2, 30, 2, 0x78, 0x56, 0x34, 0x12);
        int seq = read(message + 0x26, 1);
        callUntil(0x3f754, 0x408e0, message);
        resumeUntil(0x25450);
        equal("response sequence", reg("r0"), seq);
        equal("response destination endpoint", reg("r1"), 1);
        equal("response cluster", reg("r2"), 4);
        equal("transmission status", reg("r3"), 0);
        resumeUntil(RETURN);
        list(30, 2, 0x34, 0x12, 0x78, 0x56);
    }

    private void firstBoot() throws Exception {
        boot();
        list(32, 0);
        add(0x11, 0x11, 0);
        view(0x11, 0x11, 0);
        if (nv.containsKey(GROUP_NV)) throw new IllegalStateException("group saved inline");
        drain();
        equal("NV image size", nv.get(GROUP_NV).length, 32 * 28);
        add(0x11, 0x11, 0x8a);
        add(0x22, 0x22, 0);
        list(30, 2, 0x11, 0x11, 0x22, 0x22);
        command(2, 2, 0x22, 0x22, 0x33, 0x33);
        response(2, 30, 1, 0x22, 0x22);
        // Discard emulated RAM before the second add's save callback runs.
    }
    private void secondBoot() throws Exception {
        boot();
        list(31, 1, 0x11, 0x11);
        view(0x22, 0x22, 0x8b);
        add(0x22, 0x22, 0);
        drain();
        command(3, 0x11, 0x11);
        response(3, 0, 0x11, 0x11);
        drain();
    }
    private void thirdBoot() throws Exception {
        boot();
        list(31, 1, 0x22, 0x22);
        view(0x11, 0x11, 0x8b);
        write(0x843bc8, 1, 1); // Light engine ready.
        write(0x843c48, 1, 1);
        write(0x847b28, 1, 0);
        groupLightCommand(0x1111, 1);
        equal("removed group leaves engine off", read(0x847b28, 1), 0);
        groupLightCommand(0x2222, 1);
        equal("restored group turns engine on", read(0x847b28, 1), 1);
        command(4);
        list(32, 0);
        drain();
    }

    @Override public void run() throws Exception {
        for (int pass = 1; pass <= 5; pass++) {
            cpu = new EmulatorHelper(currentProgram);
            try {
                switch (pass) {
                    case 1 -> firstBoot();
                    case 2 -> secondBoot();
                    case 3 -> thirdBoot();
                    case 4 -> { boot(); list(32, 0); conditionalMembership(); membershipMessages(); }
                    case 5 -> { boot(); list(30, 2, 0x34, 0x12, 0x78, 0x56); }
                }
            } finally { cpu.dispose(); }
        }
        println("PASS factory groups");
    }
}
