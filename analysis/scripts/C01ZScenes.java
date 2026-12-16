// Replay factory Scenes commands using the callbacks registered on endpoint 1.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZScenes extends C01ZEndpointFixture {
    private int prepareSceneCommand(int cmd, int... payload) throws Exception {
        final int message = 0x880300, addressing = 0x880400, body = 0x880500;
        int cluster = call(0x3c8cc, 1, 5);
        equal("registered scene handler", read(cluster + 4, 4), 0x41b81);
        write(message, 4, read(cluster + 8, 4));  // Registered application callback.
        write(message + 4, 4, addressing);
        write(message + 8, 1, 1); // Cluster-specific, client to server.
        write(message + 11, 1, 0x38);
        write(message + 12, 1, cmd);
        write(message + 13, 4, body);
        write(message + 17, 2, payload.length);
        write(addressing, 1, 2);
        write(addressing + 1, 1, 1);
        write(addressing + 2, 2, 0x1234);
        write(addressing + 5, 1, 1);
        write(addressing + 6, 2, 0x104);
        write(addressing + 8, 2, 5);
        for (int i = 0; i < payload.length; i++) write(body + i, 1, payload[i]);
        outboundFrame = null;
        return message;
    }

    private int sceneCommand(int cmd, int... payload) throws Exception {
        return call(0x41b80, prepareSceneCommand(cmd, payload));
    }

    private int sceneCommandWithObserver(int command, int scene) throws Exception {
        int message = prepareSceneCommand(command, 0, 0, scene);
        callUntil(0x41b80, 0x42558, message);
        equal("scene callback selected from endpoint 1", reg("r3"), 0x1f7b9);
        equal("command passed to the callback", reg("r1"), command);
        int afterObserver = reg("lr") & ~1;
        resumeUntil(0x1f7b8);
        resumeUntil(afterObserver);
        equal("default scene observer returns zero", reg("r0"), 0);
        resumeUntil(RETURN);
        return reg("r0");
    }

    private void response(int cmd, int... payload) {
        if (outboundFrame == null) throw new IllegalStateException("missing scene response " + cmd);
        equal("response cluster", outboundCluster, 5);
        equal("response length", outboundFrame.length, payload.length + 3);
        equal("response sequence", outboundFrame[1] & 255, 0x38);
        equal("response command", outboundFrame[2] & 255, cmd);
        for (int i = 0; i < payload.length; i++)
            equal("response byte " + i, outboundFrame[3 + i] & 255, payload[i]);
    }

    private void sceneStore() throws Exception {
        write(0x847b28, 1, 1);
        write(0x847b29, 1, 0);
        write(0x847b2a, 2, 700);
        equal("empty scene count", stackAttribute(5, 0, 1), 0);
        equal("Store Scene", sceneCommandWithObserver(4, 11), 255);
        response(4, 0, 0, 0, 11);
        int record = call(0x41144, 1, 0, 11);
        equal("first scene slot", record, 0x848534);
        equal("native state size", read(record + 25, 1), 17);
        equal("captured OnOff", read(record + 26, 1), 1);
        equal("captured level high byte", read(record + 35, 1), 2);
        equal("captured level low byte", read(record + 36, 1), 188);
        equal("saved record bytes", nv.get(0x824).length, 32 * 59);
        equal("stored scene count", stackAttribute(5, 0, 1), 1);
    }

    private void sceneRecall() throws Exception {
        equal("reloaded scene count", stackAttribute(5, 0, 1), 1);
        equal("scene membership", sceneCommand(6, 0, 0), 255);
        response(6, 0, 31, 0, 0, 1, 11);
        write(0x847b28, 1, 1);
        write(0x847b2a, 2, 100);
        // Enable the real single-channel PB4 backend for the scene recall.
        write(0x8439a3, 1, 0);
        write(0x843a1c, 1, 1);
        write(0x843a15, 1, 1);
        write(0x843a17, 1, 255);
        write(0x8439a0, 1, 1);
        write(0x84385c, 1, 1);
        write(0x843848, 1, 8);
        write(0x843860, 4, 48000);
        write(0x843890, 1, 1);
        write(0x847c3f, 1, 100);
        write(0x847c40, 1, 1);
        write(0x843bc8, 1, 1);
        write(0x843c48, 1, 1);
        equal("Recall Scene", sceneCommandWithObserver(5, 11), 0);
        equal("restored light engine level", read(0x847b2a, 2), 700);
        equal("restored CurrentLevel", stackAttribute(8, 0, 1), 178);
        equal("Current Scene after recall", stackAttribute(5, 1, 1), 11);
        equal("Scene Valid after recall", stackAttribute(5, 3, 1), 1);
        equal("queued output delay", read(0x845250 + 45 * 8 + 4, 4) - read(0x845144, 4), 30);
        equal("queued output callback", read(0x845250 + 45 * 8, 4), 0xddd5);
        write(0x800740, 4, 30 * 16000);
        call(0x2b53c);
        for (int ms = 31; ms <= 2030 && read(0x8007a4, 2) != 33600; ms++) {
            write(0x800740, 4, ms * 16000);
            call(0x2b53c);
        }
        equal("scene PWM compare", read(0x8007a4, 2), 33600);
        equal("scene PWM period", read(0x8007a6, 2), 48000);
        equal("Remove Scene", sceneCommand(2, 0, 0, 11), 255);
        response(2, 0, 0, 0, 11);
        equal("empty after remove", stackAttribute(5, 0, 1), 0);
        equal("absent recall", sceneCommand(5, 0, 0, 11), 0x8b);
    }

    private void addedScene() throws Exception {
        // Enhanced Add, group zero, ID 22, 17 tenths, empty name. OnOff and CurrentLevel extensions.
        equal("Enhanced Add", sceneCommand(0x40, 0, 0, 22, 17, 0, 0,
                6, 0, 1, 1, 8, 0, 1, 127), 255);
        response(0x40, 0, 0, 0, 22);
        int record = call(0x41144, 1, 0, 22);
        equal("normalized extension size", read(record + 25, 1), 10);
        equal("added scene level high", read(record + 32, 1), 1);
        equal("added scene level low", read(record + 33, 1), 244);
        equal("standard View", sceneCommand(1, 0, 0, 22), 255);
        equal("standard view whole seconds", outboundFrame[7] & 255, 1);
        equal("Enhanced View", sceneCommand(0x41, 0, 0, 22), 255);
        equal("enhanced view tenths", outboundFrame[7] & 255, 17);
        equal("view header and data length", outboundFrame.length, 20);
        for (int i = 0; i < 10; i++)
            equal("view normalized extension " + i, outboundFrame[10 + i] & 255, read(record + 26 + i, 1));
        write(0x847b2a, 2, 100);
        equal("recall added scene", sceneCommand(5, 0, 0, 22, 25, 0), 0);
        equal("added level reached engine", read(0x847b2a, 2), 500);
        equal("added level reached attribute", stackAttribute(8, 0, 1), 127);
        equal("remove all scenes", sceneCommand(3, 0, 0), 255);
        response(3, 0, 0, 0);
        equal("no scene after Remove All", stackAttribute(5, 0, 1), 0);
    }

    private void copyScene() throws Exception {
        call(0x487b4); // Factory APS group-table initialization.
        for (int group : new int[]{1, 2}) {
            equal("add nonzero-group scene", sceneCommand(0, group, group, 10 + group, 0, 0, 0), 255);
            response(0, 0, group, group, 10 + group);
            if (call(0x48688, group * 257, 1) == 0)
                throw new IllegalStateException("missing group membership");
        }
        equal("copy single scene", sceneCommand(0x42, 0, 1, 1, 11, 2, 2, 33), 255);
        response(0x42, 0, 1, 1, 11);
        equal("count after copy", stackAttribute(5, 0, 1), 3);
        equal("lookup destination", call(0x41144, 1, 0x0202, 33), 0);
        equal("destination membership", sceneCommand(6, 2, 2), 255);
        response(6, 0, 29, 2, 2, 1, 12);
        equal("source membership", sceneCommand(6, 1, 1), 255);
        response(6, 0, 29, 1, 1, 2, 11, 11);
    }

    private void capacity() throws Exception {
        for (int id = 0; id < 32; id++) {
            equal("add scene " + id, sceneCommand(0, 0, 0, id, 0, 0, 0), 255);
            response(0, 0, 0, 0, id);
        }
        equal("table full", stackAttribute(5, 0, 1), 32);
        equal("new scene on full table", sceneCommand(0, 0, 0, 32, 0, 0, 0), 255);
        response(0, 0x89, 0, 0, 32);
        equal("replace scene on full table", sceneCommand(0, 0, 0, 31, 2, 0, 0), 255);
        response(0, 0, 0, 0, 31);
        equal("replacement preserves count", stackAttribute(5, 0, 1), 32);
    }

    private void bootWithGroupTable() throws Exception {
        startup("c", 0);
        call(0x1fc3c);
        callUntil(0x4bf80, 0x4b344);
    }

    private void saveQueuedRecords() throws Exception {
        for (int i = 0; call(0x32bcc) != 0; i++) {
            if (i == 32) throw new IllegalStateException("callbacks still queued");
            call(0x32be8);
        }
    }

    private void groupedSceneAcrossReboot(boolean saveFirst) throws Exception {
        final int group = 0x1234;
        nv.clear();
        cpu = new EmulatorHelper(currentProgram);
        try {
            bootWithGroupTable();
            int message = prepareSceneCommand(6, 0x34, 0x12);
            callUntil(0x41b80, 0x423ae, message);
            resumeUntil(RETURN);
            response(6, 0x85, 32, 0x34, 0x12);

            write(0x847b28, 1, 1);
            write(0x847b2a, 2, 700);
            message = prepareSceneCommand(4, 0x34, 0x12, 9);
            callUntil(0x41b80, 0x42450, message);
            resumeUntil(0x2dd30);  // Store creates the missing APS membership.
            equal("group passed to add", reg("r1"), group);
            resumeUntil(RETURN);
            response(4, 0, 0x34, 0x12, 9);
            equal("scene persisted inline", nv.get(0x824).length, 32 * 59);
            if (nv.containsKey(0x205)) throw new IllegalStateException("group saved inline");
            if (saveFirst) saveQueuedRecords();
            if (saveFirst != nv.containsKey(0x205)) throw new IllegalStateException("group save state");
        } finally { cpu.dispose(); }

        cpu = new EmulatorHelper(currentProgram);
        try {
            bootWithGroupTable();
            equal("reloaded scene count", stackAttribute(5, 0, 1), 1);
            if (call(0x41144, 1, group, 9) == 0) throw new IllegalStateException("scene was lost");
            equal("group restored", call(0x48688, group, 1) == 0 ? 0 : 1, saveFirst ? 1 : 0);
            sceneCommand(6, 0x34, 0x12);
            if (saveFirst) response(6, 0, 31, 0x34, 0x12, 1, 9);
            else response(6, 0x85, 31, 0x34, 0x12);
            write(0x843bc8, 1, 1);
            write(0x843c48, 1, 1);
            write(0x847b28, 1, 1);
            write(0x847b2a, 2, 100);
            equal("unicast recall by group and scene ID", sceneCommand(5, 0x34, 0x12, 9), 0);
            equal("recalled engine level", read(0x847b2a, 2), 700);
            equal("recalled CurrentLevel", stackAttribute(8, 0, 1), 178);
            equal("recall preserves APS membership", call(0x48688, group, 1) == 0 ? 0 : 1,
                  saveFirst ? 1 : 0);
            int message = prepareSceneCommand(2, 0x34, 0x12, 10);
            callUntil(0x41b80, 0x424e0, message);
            resumeUntil(RETURN);
            response(2, saveFirst ? 0x8b : 0x85, 0x34, 0x12, 10);

            // Add the same scene again, then ask the endpoint to enumerate it.
            message = prepareSceneCommand(0, 0x34, 0x12, 9, 0, 0, 0);
            callUntil(0x41b80, 0x42270, message);
            resumeUntil(0x2dd2c);
            resumeUntil(0x42324);
            equal("factory hook allows scene insertion", reg("r0"), 0);
            resumeUntil(RETURN);
            response(0, 0, 0x34, 0x12, 9);
            sceneCommand(6, 0x34, 0x12);
            response(6, 0, 31, 0x34, 0x12, 1, 9);

            // Exercise the optional-callback branch separately from normal registration.
            message = prepareSceneCommand(4, 0x34, 0x12, 10);
            write(message, 4, 0);
            callUntil(0x41b80, 0x424dc, message);
            resumeUntil(RETURN);
            response(4, 1, 0x34, 0x12, 10);
            equal("failed store leaves count", stackAttribute(5, 0, 1), 1);
        } finally { cpu.dispose(); }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x1fc3c);
            sceneStore();
        } finally { cpu.dispose(); }
        // Keep the NV map across the reboot, drop all previous CPU and RAM state.
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x1fc3c);
            sceneRecall();
            addedScene();
            capacity();
            equal("clear group zero", sceneCommand(3, 0, 0), 255);
            response(3, 0, 0, 0);
            copyScene();
        } finally { cpu.dispose(); }
        groupedSceneAcrossReboot(false);
        groupedSceneAcrossReboot(true);
        println("PASS factory scenes");
    }
}
