// Factory endpoint registration, attribute access and persistent value selection.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class C01ZEndpoints extends C01ZEndpointFixture {
    private final List<String> catalog = new ArrayList<>();

    private final List<String> handlers = new ArrayList<>();

    private void inspectHandlers(String mode) {
        int base = read(0x8483e0, 4), count = read(0x8483df, 1);
        for (int i = 0; i < count; i++) {
            int row = base + 16 * i;
            handlers.add(String.format("%s\t%d\t%04x\t%08x\t%08x", mode, read(row + 14, 1),
                    read(row + 12, 2), read(row + 4, 4), read(row + 8, 4)));
        }
    }
    private void inspect(String mode) {
        int eps = read(0x847da8, 4);
        for (int i = 0; i < 2; i++) {
            int ep = eps + i * 24;
            int id = read(ep + 4, 1), profile = read(ep, 2), device = read(ep + 2, 2);
            int inputs = read(ep + 6, 1), outputs = read(ep + 7, 1);
            equal("cluster count", read(ep + 16, 1), inputs + outputs);
            for (int j = 0; j < inputs + outputs; j++) {
                boolean input = j < inputs;
                int list = read(ep + (input ? 8 : 12), 4);
                int cluster = read(ep + 20, 4) + j * 16;
                int cid = read(cluster, 2);
                equal("descriptor agrees with table", cid, read(list + 2 * (input ? j : j - inputs), 2));
                String prefix = String.format("%s\t%d\t%04x\t%04x\t%s\t%04x", mode, id, profile,
                        device, input ? "in" : "out", cid);
                int count = read(cluster + 2, 2);
                if (count == 0) catalog.add(prefix + "\t\t\t");
                for (int k = 0; k < count; k++) {
                    int a = read(cluster + 4, 4) + k * 8;
                    catalog.add(prefix + String.format("\t%04x\t%02x\t%02x", read(a, 2),
                                read(a + 2, 1), read(a + 3, 1)));
                }
            }
        }
    }
    private void lightChecks() throws Exception {
        write(BUFFER, 1, 70);
        equal("write CurrentLevel", call(0x20804, 1, 8, 0, BUFFER, 0x20), 0);
        write(BUFFER, 1, 0);
        equal("read CurrentLevel", call(0x20828, 1, 8, 0, BUFFER, 1), 0);
        equal("CurrentLevel", read(BUFFER, 1), 70);
        equal("short buffer", call(0x20828, 1, 8, 0, BUFFER, 0), 1);
        equal("missing endpoint", call(0x20828, 93, 8, 0, BUFFER, 1), 1);
        equal("missing cluster", call(0x20828, 1, 0x1234, 0, BUFFER, 1), 1);
        equal("missing attribute", call(0x20828, 1, 8, 0x1234, BUFFER, 1), 1);
        equal("profile 1", call(0x209ec, 1), 0x104);
        equal("unknown endpoint profile fallback", call(0x209ec, 93), 0x104);
    }

    private void registeredLight() throws Exception {
        callUntil(0x1fc3c, 0x24648);
        equal("Identify server endpoint", reg("r0"), 1);
        int attributes = reg("r2");
        equal("Identify server attribute count", reg("r1"), 2);
        equal("IdentifyTime attribute", read(attributes, 2), 0);
        equal("cluster revision attribute", read(attributes + 8, 2), 0xfffd);
        resumeUntil(0x24664);
        equal("stock Identify server registration target", reg("r4"), 0x40d75);
        resumeUntil(0x24668);
        equal("second Identify registration endpoint", reg("r0"), 1);
        equal("second Identify registration attribute count", reg("r1"), 2);
        equal("same Identify attributes", reg("r2"), attributes);
        equal("second registration callback argument", reg("r3"), 0x1f7bd);
        equal("optional registration hook is empty", read(0x845cf4, 4), 0);
        int afterHook = reg("lr") & ~1;
        int handlerCount = read(0x8483df, 1);
        resumeUntil(afterHook);
        equal("empty hook leaves handler count alone", read(0x8483df, 1), handlerCount);
        resumeUntil(RETURN);
        equal("registered endpoint count", read(0x84781b, 1), 2);
        equal("level shared with stack", stackAttribute(8, 0, 1), 70);
        equal("image type stack read", stackAttribute(0x19, 8, 2), 0xffff);
        equal("current file version", stackAttribute(0x19, 2, 4), 101);
        int actual = call(0x3cac8, 1, 0x19, 8);
        equal("stack image type is uint16", read(actual + 2, 1), 0x21);
        equal("current scene starts at zero", stackAttribute(5, 1, 1), 0);
        write(BUFFER, 1, 7);
        equal("write current scene via stack", call(0x3cb84, 1, 5, 1, BUFFER), 0);
        equal("current scene", stackAttribute(5, 1, 1), 7);
        equal("endpoint zero lookup", call(0x1fae0, 0), 1);
        equal("endpoint one lookup", call(0x1fae0, 1), 242);
        equal("invalid endpoint index", call(0x1fae0, 2), 255);
        equal("Green Power cluster endpoint", call(0x1fb08, 0x21), 242);
    }

    private void queryNextImage() throws Exception {
        write(0x8483e4, 1, 0x2a);
        callUntil(0x2e84c, 0x2da80, 1, 0, 0x104);
        int frame = read(reg("sp"), 4);
        equal("source endpoint", reg("r0"), 1);
        equal("destination profile", read(reg("r1") + 8, 2), 0x104);
        equal("OTA cluster", reg("r2"), 0x19);
        equal("ZCL frame size", reg("r3"), 12);
        equal("client-to-server, cluster-specific", read(frame, 1), 1);
        equal("sequence number", read(frame + 1, 1), 0x2a);
        equal("Query Next Image command", read(frame + 2, 1), 1);
        equal("query field control", read(frame + 3, 1), 0);
        equal("query manufacturer", read(frame + 4, 2), 0x1141);
        equal("query image type", read(frame + 6, 2), 0xd3a3);
        equal("query file version", read(frame + 8, 4), 101);
    }

    private void identifyEffect() throws Exception {
        callUntil(0x109a8, 0x109b0);
        write(BUFFER + 2, 2, 3);
        write(BUFFER + 6, 1, 1);
        call(0x242c4, BUFFER);
        equal("Identify Query leaves effect idle", read(0x845104 + 37, 1), 0);
        for (int command : new int[]{0, 0x40}) {
            write(BUFFER + 6, 1, command);
            callUntil(0x242c4, 0x24314, BUFFER);
            equal("registered Identify destination", reg("r3"), 0xdf6d);
            resumeUntil(RETURN);
            equal("Identify light effect armed", read(0x845104 + 37, 1), 1);
            equal("Identify delay in ms", read(0x845250 + 37 * 8 + 4, 4), 5);
            call(0x20acc, 37);
        }
    }

    private void commissioningIdentify() throws Exception {
        int indication = BUFFER + 0x80;
        write(indication + 1, 1, 1);
        write(indication + 2, 2, 0x1248);
        write(indication + 5, 1, 9);
        write(indication + 6, 2, 0x0104);
        write(indication + 0x14, 2, 0x4321);
        callUntil(0x40d98, 0x40e14, indication, 30);
        int address = reg("r0");
        equal("profile", read(address, 2), 0x0104);
        equal("source short address", read(address + 2, 2), 0x4321);
        equal("destination short address", read(address + 4, 2), 0x1248);
        equal("source endpoint", read(address + 6, 1), 9);
        equal("destination endpoint", read(address + 7, 1), 1);
        equal("Identify command", reg("r1"), 0);
        equal("requested seconds", read(reg("r2"), 2), 30);
        equal("registered application callback", reg("r3"), 0x1f95d);
        resumeUntil(0x1f95c);
        resumeUntil(RETURN);
        equal("IdentifyTime set by commissioning callback", stackAttribute(3, 0, 2), 30);
        write(indication + 1, 1, 242); // Green Power endpoint has no Identify cluster.
        call(0x40d98, indication, 12);
        equal("unregistered destination leaves time alone", stackAttribute(3, 0, 2), 30);
    }

    private void outgoingIdentify(int manufacturer, int... expectedFrame) throws Exception {
        outboundFrame = null;
        equal("Identify sender status", call(0x40e18, 1, BUFFER, 1, 0x38, 0x1234, manufacturer), 0);
        equal("outgoing Identify cluster", outboundCluster, 3);
        equal("outgoing Identify frame length", outboundFrame.length, expectedFrame.length);
        for (int i = 0; i < expectedFrame.length; i++)
            equal("Identify frame byte " + i, outboundFrame[i] & 255, expectedFrame[i]);
    }

    private void optionalIdentifyHook() throws Exception {
        // Route a synthetic optional hook to an existing single-instruction return.
        // Its address is a fixture choice. The stock slot was empty at registration.
        write(0x845cf4, 4, 0x24695);
        callUntil(0x24668, 0x24684, 1, 2, BUFFER, 0x1f7bd);
        equal("optional branch uses the installed address", reg("r4"), 0x24695);
        resumeUntil(0x24694);
        equal("forwarded endpoint", reg("r0"), 1);
        equal("forwarded count", reg("r1"), 2);
        equal("forwarded attributes", reg("r2"), BUFFER);
        equal("forwarded callback", reg("r3"), 0x1f7bd);
        resumeUntil(RETURN);
        write(0x845cf4, 4, 0);
    }

    private void checkEmptyHook(int address, int returnTo) throws Exception {
        resumeUntil(address);
        equal("expected caller return address", reg("lr") & ~1, returnTo);
        int stack = reg("sp"), argument = reg("r0");
        if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
        equal("first instruction returns", reg("pc") & ~1, returnTo);
        equal("empty hook preserves stack", reg("sp"), stack);
        equal("empty hook preserves argument", reg("r0"), argument);
    }

    private void earlyStartupHooks() throws Exception {
        callUntil(0x251ec, 0x246b0);
        checkEmptyHook(0x246b0, 0x25208);
        checkEmptyHook(0x246b4, 0x2520c);
        resumeUntil(0x10964);
        // Exercise the tail of feature setup after the light profile has been installed.
        int flag = 0x847fdb;
        write(flag, 1, 0);
        callUntil(0x109a0, 0x25e5c);
        equal("profile passes enable argument", reg("r0"), 1);
        checkEmptyHook(0x25e5c, 0x109f4);
        resumeUntil(0x24688);
        equal("feature flag before setter", read(flag, 1), 0);
        int before = read(flag - 1, 1), after = read(flag + 1, 1);
        resumeUntil(0x109f8);
        equal("startup feature flag set", read(flag, 1), 1);
        equal("preceding option retained", read(flag - 1, 1), before);
        equal("following option retained", read(flag + 1, 1), after);
        callUntil(0x10a54, 0x24694);
        equal("first startup network-state argument", reg("r0"), 11);
        equal("second startup network-state argument", reg("r1"), 11);
        checkEmptyHook(0x24694, 0x10a6c);
    }

    private void reopenedLight() throws Exception {
        // A fresh emulator drops the previous endpoint arena but retains the mock NV records.
        startup("c", 0);
        call(0x1fc3c);
        equal("restored scene", stackAttribute(5, 1, 1), 7);
        equal("read current level after startup", call(0x20828, 1, 8, 0, BUFFER, 1), 0);
        equal("CurrentLevel descriptor default", read(BUFFER, 1), 1);
    }

    @Override public void run() throws Exception {
        catalog.add("mode\tendpoint\tprofile\tdevice\tdirection\tcluster\tattribute\ttype\tflags");
        handlers.add("mode\tendpoint\tcluster\thandler_pointer\tcallback_pointer");
        String[] modes = {"c", "cw", "rgb", "rgbc", "rgbcw"};
        for (int i = 0; i < modes.length; i++) {
            nv.clear();
            cpu = new EmulatorHelper(currentProgram);
            try {
                startup(modes[i], i);
                inspect(modes[i]);
                if (i == 0) {
                    lightChecks();
                    registeredLight();
                    optionalIdentifyHook();
                    queryNextImage();
                    identifyEffect();
                    commissioningIdentify();
                    outgoingIdentify(0, 0x11, 0x38, 0, 0x34, 0x12);
                    outgoingIdentify(0x80001234, 0x15, 0x34, 0x12, 0x38, 0, 0x34, 0x12);
                } else {
                    call(0x1fc3c);
                }
                inspectHandlers(modes[i]);
            } finally { cpu.dispose(); }
            if (i == 0) {
                cpu = new EmulatorHelper(currentProgram);
                try { reopenedLight(); earlyStartupHooks(); } finally { cpu.dispose(); }
            }
        }
        Files.write(Path.of(getScriptArgs()[0]), catalog, StandardCharsets.UTF_8);
        Files.write(Path.of(getScriptArgs()[1]), handlers, StandardCharsets.UTF_8);
        println("PASS factory endpoints");
    }
}
