// Replay Find and Bind with the factory endpoint and callback table.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZFindingBinding extends C01ZZclFixture {
    @Override protected int clusterId() { return 3; }
    @Override protected boolean useFactoryNvDriver() { return true; }
    private static final int BDB = 0x8478f8, ATTR = 0x847e00, CLOCK = 0x800740;
    private int resultCallback;

    private void registeredEndpoint() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        initializeErasedNetworkFlash();
        call(0x32618);
        startup("c", 0);
        call(0x1fc3c);
        callUntil(0x2510c, 0x47e00);
        write(BDB, 4, reg("r0"));
        write(BDB + 4, 4, reg("r1"));
        write(BDB + 12, 4, reg("r2"));
        resultCallback = read(reg("r2") + 4, 4) & ~1;
        equal("application result callback", resultCallback, 0x30ce0);
        write(ATTR + 0xb6, 1, 1);
        write(ATTR + 0x66, 2, 0x2345);
        write(CLOCK, 4, 0);
    }

    private void setup(int role) throws Exception {
        registeredEndpoint();
        call(0x47dcc, role);
        equal("find and bind mode requested", read(ATTR + 0x9a, 1) & 15, 8);
        equal("commissioning start queued", read(ATTR + 0x9b, 1), 1);
    }

    private void result(int status) throws Exception {
        callUntil(0x32be8, resultCallback);
        equal("application commissioning status", reg("r0"), status);
        resumeUntil(RETURN);
        equal("idle after commissioning", read(BDB + 0x27, 1), 0);
        equal("cleared commissioning timer", read(BDB + 8, 4), 0);
    }

    private int offerCandidate(int index) throws Exception {
        int address = 0x4560 + index, endpoint = 8 + index;
        return call(0x47efc, address | (endpoint << 16));
    }

    private void initiator(int candidates) throws Exception {
        setup(1);
        callUntil(0x32be8, 0x2da80);
        equal("Identify sender endpoint", reg("r0"), 1);
        equal("Identify broadcast destination", read(reg("r1"), 2), 0xffff);
        equal("Identify broadcast endpoint", read(reg("r1") + 15, 1), 0xff);
        equal("Identify cluster", reg("r2"), 3);
        equal("Identify Query command", read(read(reg("sp"), 4) + 2, 1), 1);
        resumeUntil(RETURN);
        equal("active commissioning phase", read(BDB + 0x27, 1), 5);
        for (int i = 0; i < Math.min(candidates, 4); i++)
            equal("queued Identify candidate", offerCandidate(i), 1);
        if (candidates > 4)
            equal("fifth candidate waits for a free slot", offerCandidate(4), 0);
        for (int i = 0; i <= candidates; i++) {
            write(CLOCK, 4, (i + 1) * 5000 * 16000);
            call(0x2b53c);
            if (candidates > 0) {
                callUntil(0x32be8, 0x47418);
                resumeUntil(RETURN); // One deferred task per stock pump iteration.
            }
            if (candidates > 4 && i == 0)
                equal("freed slot accepts fifth candidate", offerCandidate(4), 1);
            if (i == candidates) {
                result(candidates == 0 ? 6 : 0);
            } else {
                callUntil(0x32be8, 0x2da80);
                int frame = read(reg("sp"), 4);
                equal("Simple Descriptor request", reg("r2"), 4);
                equal("candidate short address", read(reg("r1"), 2), 0x4560 + i);
                equal("requested descriptor address", read(frame + 1, 2), 0x4560 + i);
                equal("candidate endpoint", read(frame + 3, 1), 8 + i);
                resumeUntil(RETURN);
            }
        }
    }

    private void receivedIdentifyResponse(int seconds) throws Exception {
        setup(1);
        call(0x32be8);
        equal("initiator sent Identify Query", outboundFrame[2] & 255, 1);
        int sequence = outboundFrame[1] & 255;
        equal("no local identify before peer response", stackAttribute(3, 0, 2), 0);
        int msg = prepareIndication(2, 0x2345, 0x19, 0, seconds, 0);
        write(msg + 5, 1, 8);
        write(msg + 0x14, 2, 0x4560);
        write(msg + 0x26, 1, sequence);
        callUntil(0x3f754, 0x410d0, msg);
        equal("Identify response callback", reg("r3"), 0x1f95d);
        equal("server-to-client direction", read(reg("r0") + 8, 1), 1);
        equal("response timeout", read(reg("r2"), 2), seconds);
        resumeUntil(0x24fa8);
        equal("response timeout passed to local countdown", reg("r0"), seconds);
        resumeUntil(RETURN);
        equal("Identify response sets local IdentifyTime", stackAttribute(3, 0, 2), seconds);
        equal("no peer queued by the registered handler", read(BDB + 0x10, 4), 0);
        write(CLOCK, 4, 5000 * 16000);
        call(0x2b53c);
        result(6);
    }

    private void target(boolean keepIdentifying) throws Exception {
        setup(2);
        callUntil(0x32be8, 0x473d0);
        equal("registered identify callback", reg("r3"), 0x30ca1);
        equal("target endpoint", reg("r0"), 1);
        equal("target network address", reg("r1"), 0x2345);
        equal("requested identify seconds", reg("r2"), 180);
        equal("factory callback returns immediately", read(0x30ca0, 2), 0x0770);
        resumeUntil(RETURN);
        equal("identify time after callback", stackAttribute(3, 0, 2), 0);
        equal("active target phase", read(BDB + 0x27, 1), 5);
        equal("target role ignores peer queue input", offerCandidate(0), 0);
        equal("target has no candidate queue", read(BDB + 0x10, 4), 0);
        write(BUFFER, 2, keepIdentifying ? 180 : 0);
        equal("set registered IdentifyTime", call(0x3cb84, 1, 3, 0, BUFFER), 0);
        int checks = keepIdentifying ? 37 : 1;
        for (int tick = 1; tick <= checks; tick++) {
            write(CLOCK, 4, tick * 5000 * 16000);
            call(0x2b53c);
            if (tick < checks) {
                equal("target continues polling", read(0x8478f4, 4), tick);
                equal("no early result", read(BDB + 0x27, 1), 5);
            }
        }
        result(0);
    }

    private int response(int cluster, byte[] bytes) throws Exception {
        int msg = call(0x14c8), data = msg + 0x60;
        if (msg == 0) throw new IllegalStateException("no ZDO indication");
        write(msg + 8, 2, cluster);
        write(msg + 10, 2, bytes.length);
        write(msg + 12, 4, data);
        write(msg + 20, 2, 0x4560);
        cpu.writeMemory(toAddr(data), bytes);
        return msg;
    }

    private void matchingDescriptor() throws Exception {
        setup(1);
        call(0x4f9d0);
        write(ATTR + 0x1a, 2, 0x2345);
        write(ATTR + 0xc, 4, 0x44552345);
        write(ATTR + 0x10, 4, 0x02112233);
        equal("map own IEEE address", call(0x4fda0, 0x2345, ATTR + 0xc, BUFFER), 0);
        call(0x32be8);
        write(ATTR + 0x98, 2, 0xffff); // Unicast binding.
        equal("queued matching descriptor candidate", offerCandidate(0), 1);
        write(BDB + 0x14, 4, BUFFER + 32);
        write(BDB + 0x24, 1, 2);
        write(BUFFER + 32, 2, 6);
        write(BUFFER + 34, 2, 8);
        write(CLOCK, 4, 5000 * 16000);
        call(0x2b53c);
        call(0x32be8); // Pop the peer from the queue.
        call(0x32be8); // Send its descriptor request.
        equal("first request is Simple Descriptor", outboundCluster, 4);
        byte seq = outboundFrame[0];
        byte[] descriptor = {seq, 0, 0x60, 0x45, 14, 8, 4, 1, 1, 1, 0, 3, 8, 0, 5, 0, 6, 0, 0};
        callUntil(0x3a120, 0x477d0, response(0x8004, descriptor));
        resumeUntil(0x2da80);
        equal("address request for matched peer", reg("r2"), 1);
        equal("queried peer", read(read(reg("sp"), 4) + 1, 2), 0x4560);
        resumeUntil(RETURN);
        equal("two matching clusters", read(BDB + 0x25, 1), 2);
        byte[] address = {outboundFrame[0], 0, 0x60, 0x45, 0x55, 0x44, 0x33, 0x22, 0x11, 2, 0x60, 0x45};
        callUntil(0x3a120, 0x47654, response(0x8001, address));
        resumeUntil(0x47510);
        equal("binding destination mode", read(reg("r0"), 1), 3);
        equal("bound endpoint", read(reg("r0") + 9, 1), 8);
        for (int cluster : new int[]{6, 8}) {
            resumeUntil(0x36340);
            equal("add binding operation", reg("r0"), 1);
            equal("matched source cluster", read(reg("r1") + 9, 2), cluster);
            resumeUntil(0x36328);
        }
        resumeUntil(0x47650);
        equal("binding notification callback", reg("r3"), 0x30ca5);
        equal("notified peer short address", read(reg("r0"), 2), 0x4560);
        equal("notified peer endpoint", read(reg("r0") + 2, 1), 8);
        resumeUntil(RETURN);
        for (int cluster : new int[]{5, 6, 8}) {
            int lookup = BUFFER + 80, dest = BUFFER + 128;
            write(lookup + 6, 2, cluster);
            write(lookup + 8, 1, 1);
            equal("destination lookup", call(0x4b790, lookup, dest), cluster == 5 ? 0xa8 : 0);
            if (cluster != 5) {
                equal("one bound destination", read(dest + 5, 1), 1);
                equal("bound peer low", read(dest + 8, 4), 0x44554560);
                equal("bound peer high", read(dest + 12, 4), 0x02112233);
                equal("bound peer endpoint", read(dest + 16, 1), 8);
            }
        }
        // Binding inserts can also queue persistence work before the next peer task.
        for (int i = 0; i < 16 && read(BDB + 0x27, 1) != 0; i++) call(0x32be8);
        equal("binding completed", read(BDB + 0x27, 1), 0);
        equal("binding result status", read(ATTR + 0x9b, 1), 0);
    }

    private void remoteBindingRequests() throws Exception {
        setup(1);
        call(0x4f9d0);
        int req = BUFFER + 128;
        write(req, 4, 0x44554560);
        write(req + 4, 4, 0x02112233);
        equal("map binding source", call(0x4fda0, 0x4560, req, BUFFER), 0);
        write(req + 8, 1, 8);
        write(req + 9, 2, 6);
        write(req + 11, 1, 3);
        write(req + 12, 4, 0x44552345);
        write(req + 16, 4, 0x02112233);
        write(req + 20, 1, 1);
        for (int add : new int[]{1, 0}) {
            callUntil(0x36340, 0x2da80, add, req, BUFFER, 0);
            equal("remote bind or unbind cluster", reg("r2"), add == 1 ? 0x21 : 0x22);
            equal("binding source is APS destination", read(reg("r1"), 2), 0x4560);
            equal("extended unicast request length", reg("r3"), 22);
            int wire = read(reg("sp"), 4);
            for (int i = 0; i < 21; i++) equal("binding request byte", read(wire + 1 + i, 1), read(req + i, 1));
            resumeUntil(RETURN);
            equal("returned request sequence", read(BUFFER, 1), outboundFrame[0] & 255);
        }
    }

    private void combinedCommissioningRequest(boolean busy) throws Exception {
        registeredEndpoint();
        write(ATTR + 0x9a, 1, 0xac);
        write(BDB + 0x29, 1, 0x7e);
        write(BDB + 0x27, 1, busy ? 3 : 0);
        call(0x47d98, 2);
        equal("combined mode retains upper flags", read(ATTR + 0x9a, 1), 0xa3);
        equal("role copied only when idle", read(BDB + 0x29, 1), busy ? 0x7e : 2);
        equal("start pending only when idle", read(ATTR + 0x9b, 1), busy ? 0 : 1);
        int queued = call(0x32a74, 0, BUFFER);
        if (busy) equal("no start event while busy", queued, 0);
        else {
            if (queued == 0) throw new IllegalStateException("missing commissioning start");
            equal("commissioning dispatcher", read(BUFFER, 4), 0x30931);
            equal("start event", read(BUFFER + 4, 4), 2);
        }
    }

    private void steeringSuccessDelay(boolean matches) throws Exception {
        registeredEndpoint();
        int peer = read(0x47ce4, 4), reference = read(0x47ce8, 4);
        call(0x2d05c, peer, reference, 8);
        if (!matches) write(peer, 1, read(peer, 1) ^ 1);
        write(BDB + 0x27, 1, 3); // Steering phase.
        write(BUFFER, 1, 0);     // Successful network result.
        callUntil(0x47b64, 0x2b3cc, BUFFER);
        int event = matches ? 5 : 6;
        equal("steering completion timer", reg("r0"), 0x472f5);
        equal("selected continuation", reg("r1"), event);
        equal("delay in microseconds", reg("r2"), 200000);
        resumeUntil(RETURN);
        write(CLOCK, 4, 200000 * 16 - 1);
        call(0x2b53c);
        equal("no early continuation", call(0x32a74, 0, BUFFER), 0);
        write(CLOCK, 4, 200000 * 16);
        callUntil(0x2b53c, 0x472f4);
        equal("timer retains event", reg("r0"), event);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x30930);
        equal("commissioning loop receives event", reg("r0"), event);
        if (matches) {
            resumeUntil(0x363d8);
            equal("permit destination", reg("r0"), 0xfffc);
            equal("permit duration", reg("r1"), 180);
        } else {
            resumeUntil(0x2b3cc);
            equal("coordinator check callback", reg("r0"), 0x47a15);
            equal("additional delay in microseconds", reg("r2"), 1000000);
            resumeUntil(RETURN);
            write(CLOCK, 4, 1200000 * 16 - 1);
            call(0x2b53c);
            write(CLOCK, 4, 1200000 * 16);
            callUntil(0x2b53c, 0x47a14);
        }
    }

    private void formationDispatch() throws Exception {
        registeredEndpoint();
        write(ATTR + 0xb6, 1, 0);
        write(ATTR + 0xb9, 1, 4);
        write(0x84da0c, 4, 1 << 15);
        call(0x47d0c);
        equal("network formation mode selected", read(ATTR + 0x9a, 1) & 15, 4);
        callUntil(0x32be8, 0x473d4);
        resumeUntil(0x36550);
        equal("formation channel mask", reg("r0"), 1 << 15);
        equal("formation scan duration", reg("r1"), 4);
        resumeUntil(0x32c14);
        equal("network queue", reg("r0"), 3);
        equal("network formation primitive", reg("r1"), 0x75);
        equal("queued channel mask", read(reg("r2"), 4), 1 << 15);
        equal("queued scan duration", read(reg("r2") + 8, 1), 4);
        resumeUntil(RETURN);
        equal("formation phase", read(BDB + 0x27, 1), 4);
    }

    private void formationSuccess() throws Exception {
        formationDispatch();
        write(BUFFER, 1, 0);
        callUntil(0x47b64, 0x47d08, BUFFER);
        equal("formation completion calls registered result callback", reg("r3"), resultCallback | 1);
        equal("formation result code", reg("r0"), 13);
        resumeUntil(resultCallback);
        resumeUntil(RETURN);
        callUntil(0x32be8, 0x30930);
        equal("success queues event eight", reg("r0"), 8);
        resumeUntil(0x363d8);
        equal("permit destination after formation", reg("r0"), 0xfffc);
        equal("permit duration after formation", reg("r1"), 180);
        resumeUntil(0x37938);
        equal("broadcast also requests a local permit", reg("r0"), 180);
        resumeUntil(0x2da80);
        equal("management permit-joining request", reg("r2"), 0x36);
        equal("outbound permit destination", read(reg("r1"), 2), 0xfffc);
        int payload = read(reg("sp"), 4);
        equal("permit payload length", reg("r3"), 3);
        equal("broadcast duration", read(payload + 1, 1), 180);
        equal("trust center significance", read(payload + 2, 1), 1);
        resumeUntil(RETURN);
    }

    private void permitAfterCommissioning(int phase) throws Exception {
        registeredEndpoint();
        write(BDB + 0x27, 1, phase);
        write(BDB + 0x28, 1, 9);
        write(ATTR + 0xb6, 1, 0); // Isolate the permit request from the persistence path.
        int handler = read(0x30bfc, 4) & ~1;
        equal("registered post-commissioning continuation", handler, 0x47780);
        callUntil(handler, 0x3620c);
        equal("permit duration in seconds", reg("r0"), 180);
        resumeUntil(0x32c14);
        equal("local NWK queue", reg("r0"), 3);
        equal("local permit request primitive", reg("r1"), 0x77);
        equal("duration in request", read(reg("r2"), 1), 180);
        resumeUntil(RETURN);
        equal("cleared pending result", read(BDB + 0x28, 1), 0);
        callUntil(0x32be8, 0x30930);
        equal("next commissioning event", reg("r0"), phase == 3 ? 7 : 9);
    }

    private void addressedPermit(boolean self) throws Exception {
        registeredEndpoint();
        int dest = self ? 0x2345 : 0x4567;
        write(BUFFER, 1, 0xad);
        if (self) {
            callUntil(0x363d8, 0x37938, dest, 15, 0, BUFFER, 0);
            equal("self-addressed request duration", reg("r0"), 15);
            resumeUntil(RETURN);
            if (call(0x32a74, 3, BUFFER + 4) == 0) throw new IllegalStateException("missing local permit request");
            equal("local request primitive", read(read(BUFFER + 8, 4) + 0xc0, 1), 0x77);
            equal("self request leaves sequence output alone", read(BUFFER, 1), 0xad);
        } else {
            callUntil(0x363d8, 0x2da80, dest, 15, 0, BUFFER, 0);
            equal("unicast permit recipient", read(reg("r1"), 2), dest);
            equal("unicast management cluster", reg("r2"), 0x36);
            int payload = read(reg("sp"), 4);
            int seq = read(payload, 1);
            equal("unicast duration", read(payload + 1, 1), 15);
            equal("unicast significance", read(payload + 2, 1), 0);
            resumeUntil(RETURN);
            equal("caller receives transmitted sequence", read(BUFFER, 1), seq);
            equal("unicast has no local permit request", call(0x32a74, 3, BUFFER + 4), 0);
        }
    }

    private void deviceObjectBuffers() throws Exception {
        registeredEndpoint();
        for (int length : new int[]{2, 5, 22}) {
            equal("allocate device-object frame", call(0x36ee8, BUFFER, BUFFER + 4, length), 0);
            int packet = read(BUFFER, 4);
            equal("allocated protocol packet", read(packet + 0xc3, 1) & 1, 1);
            equal("aligned frame within packet", read(BUFFER + 4, 4), packet + ((192 - 8 - length) & ~3));
            call(0x32698, packet);
        }
    }

    private void enterResult(int phase, int status) throws Exception {
        write(BDB + 0x27, 1, phase);
        write(BDB + 0x28, 1, status);
        callUntil(0x476a8, 0x4772c);
        equal("registered commissioning result target", reg("r3"), resultCallback | 1);
        equal("forwarded result", reg("r0"), status);
        resumeUntil(resultCallback);
    }

    private void commissioningResults() throws Exception {
        registeredEndpoint();
        for (int status : new int[]{1, 2, 4, 5, 6, 7, 9, 11, 12, 14, 15, 16, 17}) {
            enterResult(3, status);
            // Follow the callback itself. The stack can still act after it returns.
            for (int instructions = 0; ; instructions++) {
                int pc = (int)cpu.getExecutionAddress().getOffset();
                if (pc == 0x30cfa) break;
                if (pc < resultCallback || pc >= 0x30d28 || instructions > 40)
                    throw new IllegalStateException("unexpected result path " + status + " at " + pc);
                if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
            }
            resumeUntil(RETURN);
        }

        write(0x847f12, 1, 7);
        enterResult(2, 8); // Touchlink scan timed out.
        resumeUntil(0x2638c);
        equal("scan result byte cleared", read(0x847f12, 1), 0);
        equal("empty no-scan-response hook", read(0x2638c, 2), 0x0770);
        resumeUntil(RETURN);

        for (int status : new int[]{0, 3, 10}) {
            registeredEndpoint();
            int settings = read(BDB + 4, 4), endpoint = read(BDB, 4), callbacks = read(BDB + 12, 4);
            enterResult(3, status);
            if (status != 0) {
                resumeUntil(0x4807c);
                resumeUntil(0x47e00);
                equal("retained BDB endpoint", reg("r0"), endpoint);
                equal("retained BDB settings", reg("r1"), settings);
                equal("retained BDB callbacks", reg("r2"), callbacks);
                equal("reinit flag", reg("r3"), 1);
            }
            resumeUntil(0x24010);
            equal("one millisecond commissioning timer", reg("r0"), 1);
            resumeUntil(0x30cfa);
            equal("slot two armed", read(0x845104 + 2, 1), 1);
            equal("slot two callback", read(0x845250 + 16, 4), 0x260bd);
            resumeUntil(RETURN);
        }

        registeredEndpoint();
        call(0x4539c, 20);
        write(ATTR + 0x64, 2, 0x2345);
        enterResult(2, 0);
        resumeUntil(0x23c2c);
        equal("channel-dependent power request", reg("r0"), 1);
        resumeUntil(0x26310);
        equal("Touchlink completion PAN", reg("r0"), 0x2345);
        equal("empty PAN hook", read(0x26310, 2), 0x0770);
        equal("Touchlink application status", read(0x847f02, 1), 11);
        resumeUntil(RETURN);
        equal("read persisted application network options", call(0x2ca8c, 1, 11, 1, 12, BUFFER), 0);
        equal("persisted inhibit flag", read(BUFFER + 2, 1), 1);

        enterResult(4, 13); // Formation complete.
        resumeUntil(0x4539c);
        equal("formation channel", reg("r0"), 11);
        resumeUntil(0x30cfa);
        equal("radio channel selected", read(0x84d67a, 1), 11);
        resumeUntil(RETURN);
    }

    @Override public void run() throws Exception {
        try {
            deviceObjectBuffers();
            commissioningResults();
            initiator(0);
            initiator(2);
            initiator(5);
            receivedIdentifyResponse(12);
            receivedIdentifyResponse(30);
            target(false);
            target(true);
            matchingDescriptor();
            remoteBindingRequests();
            combinedCommissioningRequest(false);
            combinedCommissioningRequest(true);
            steeringSuccessDelay(true);
            steeringSuccessDelay(false);
            formationSuccess();
            permitAfterCommissioning(3);
            permitAfterCommissioning(4);
            addressedPermit(true);
            addressedPermit(false);
            println("PASS factory finding and binding");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
