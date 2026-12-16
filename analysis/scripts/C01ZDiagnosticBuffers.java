// Replay the factory diagnostic transport's buffer ownership, cache and maintenance timer.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.util.Arrays;

public class C01ZDiagnosticBuffers extends C01ZEndpointFixture {
    private static final int SLOT = 22, ACTIVE = 0x845104 + SLOT, TIMER = 0x845250 + 8 * SLOT;
    private static final int CACHE = 0x84c574, CONTEXT = 0x847ed4;
    @Override protected boolean useFactoryApplicationHeap() { return true; }

    private void install() throws Exception {
        startup("c", 0);
        for (int i = 0; i < 8; i++) write(0x847e0c + i, 1, i + 0x31);
        callUntil(0x22f4c, 0x24078, 20);
        int address = reg("r0");
        resumeUntil(0x22f5c);
        for (int i = 0; i < 8; i++)
            equal("local extended address in native order", read(address + i, 1), i + 0x31);
        resumeUntil(0x2ab70);
        equal("allocation callback", read(reg("r0"), 4), 0x24f95);
        equal("release callback", read(reg("r0") + 4, 4), 0x24fa1);
        resumeUntil(0x2ae7c);
        equal("descriptor initializer", reg("r2"), 0x2afdd);
        resumeUntil(0x2afdc);
        resumeUntil(0x2b060);
        resumeUntil(0x2b05c);
        equal("initial arm callback", reg("r3"), 0x20be9);
        resumeUntil(0x20be8);
        equal("initial slot", reg("r0"), SLOT);
        equal("initial delay", reg("r1"), 15);
        resumeUntil(RETURN);
        equal("transport setup result", reg("r0"), 0);
        equal("active transport", call(0x2ae98), CONTEXT);
        equal("registered address width", read(CONTEXT + 18, 1), 8);
        for (int i = 0; i < 8; i++)
            equal("diagnostic descriptor reverses local address", read(CONTEXT + 19 + i, 1), 0x38 - i);
        equal("descriptor signature", read(CONTEXT + 29, 2), 0x475a);
        equal("transport by ID", call(0x2aea4, read(CONTEXT + 28, 1)), CONTEXT);
        equal("transport by address", call(0x2aec4, CONTEXT + 19), CONTEXT);
        equal("unknown transport ID", call(0x2aea4, read(CONTEXT + 28, 1) ^ 0x80), 0);
        for (int i = 0; i < 8; i++) write(BUFFER + i, 1, read(CONTEXT + 19 + i, 1));
        write(BUFFER + 7, 1, read(BUFFER + 7, 1) ^ 1);
        equal("different eighth address byte", call(0x2aec4, BUFFER), 0);
        equal("timer installed", read(ACTIVE, 1), 1);
        equal("timer callback", read(TIMER, 4), 0x2b009);
    }

    private int sample(int length, boolean broadcast, boolean ack, int id) {
        int body = BUFFER + 0x201;
        write(body - 1, 1, length);
        for (int i = 0; i < length; i++) write(body + i, 1, 0);
        for (int i = 0; i < 8; i++) {
            write(body + i, 1, broadcast ? 255 : read(CONTEXT + 19 + i, 1));
            write(body + 8 + i, 1, 0x60 + i);
        }
        write(body + 16, 1, ack ? 4 : 0);
        write(body + 18, 2, id);
        write(body + 22, 2, length);
        for (int i = 24; i < length; i++) write(body + i, 1, i - 24);
        int sum = 0;
        for (int i = 0; i < length; i++) sum += read(body + i, 1);
        write(body + 17, 1, sum & 255);
        return body;
    }

    private void receiveFilter() throws Exception {
        equal("factory transport frame limit", read(CONTEXT + 27, 1), 124);
        int body = sample(24, false, false, 1);
        int baseline = read(0x845f3c, 4);
        for (int n : new int[]{0, 23, 125}) {
            write(body + 22, 2, n);
            callUntil(0x2af68, n < 24 ? 0x2af76 : 0x2af7e, body - 1);
            if (!cpu.step(monitor)) throw new IllegalStateException(cpu.getLastError());
            equal("rejection branches straight to return", (int)cpu.getExecutionAddress().getOffset(), 0x2af80);
            resumeUntil(RETURN);
            equal("length rejection leaves heap unchanged", read(0x845f3c, 4), baseline);
        }
        write(body + 22, 2, 24);
        write(body + 7, 1, read(body + 7, 1) ^ 1);
        callUntil(0x2af68, 0x2afa2, body - 1);
        if (reg("r0") == 0) throw new IllegalStateException("unexpected broadcast match");
        resumeUntil(RETURN);
        for (int n : new int[]{24, 25, 124}) {
            boolean broadcast = n == 124;
            body = sample(n, broadcast, false, n);
            if (n == 25) {
                // Deliver via the stock deferred observer.
                call(0x304, body, n + 2, 60);
                callUntil(0x20d4c, 0x20da8);
                equal("observer branch target", reg("r3"), 0x2af69);
                resumeUntil(0x2af68);
                resumeUntil(0x2af64);
            } else {
                callUntil(0x2af68, 0x2af64, body - 1);
            }
            equal("stock input callback", reg("r3"), 0x29fed);
            int segment = reg("r0"), copy = read(segment + 4, 4);
            equal("receiving descriptor", reg("r1"), CONTEXT);
            equal("copied length", read(segment + 10, 2), n);
            for (int i = 0; i < n; i++) equal("copied frame byte", read(copy + i, 1), read(body + i, 1));
            resumeUntil(0x29fec);
            if (n > 24) {
                resumeUntil(0x2a192);
                equal("application callback", reg("r6"), 0x227c5);
                equal("source address", reg("r0"), copy + 8);
                equal("broadcast flag", reg("r1"), broadcast ? 1 : 0);
                equal("application data", reg("r2"), copy + 24);
                equal("application length", reg("r3"), n - 24);
                resumeUntil(0x227c4);
            }
            resumeUntil(0x2ac14);
            equal("release uses received segment", reg("r0"), segment);
            resumeUntil(0x24fa0);
            equal("return segment to factory allocator", reg("r0"), segment);
            resumeUntil(RETURN);
        }
        baseline = read(0x845f3c, 4);
        body = sample(25, false, false, 44);
        write(body + 17, 1, read(body + 17, 1) ^ 1);
        byte[] savedCache = cpu.readMemory(toAddr(CACHE), 20 * 16);
        callUntil(0x2af68, 0x2ac14, body - 1);
        equal("no header stripped after checksum mismatch", read(reg("r0") + 10, 2), 25);
        resumeUntil(RETURN);
        equal("failed checksum releases segment", read(0x845f3c, 4), baseline);
        if (!Arrays.equals(savedCache, cpu.readMemory(toAddr(CACHE), savedCache.length)))
            throw new IllegalStateException("checksum failure changed duplicate cache");
        write(body + 17, 1, read(body + 17, 1) ^ 1);
        callUntil(0x2af68, 0x227c4, body - 1);
        resumeUntil(RETURN);
        callUntil(0x2af68, 0x30ff4, body - 1);
        int afterLookup = reg("lr") & ~1;
        resumeUntil(afterLookup);
        equal("repeat detected", reg("r0"), -5);
        resumeUntil(0x2ac14);
        equal("duplicate discarded before header stripping", read(reg("r0") + 10, 2), 25);
        resumeUntil(RETURN);
    }

    private void acknowledgment() throws Exception {
        int segment = BUFFER, body = sample(24, false, true, 55);
        equal("missing descriptor rejected", call(0x2af08, 0, segment), -11);
        equal("missing segment rejected", call(0x2af08, CONTEXT, 0), -11);
        write(segment + 10, 2, 125);
        equal("above transport limit rejected", call(0x2af08, CONTEXT, segment), -11);
        equal("empty direct send", call(0x22ed8, 19, 20, 0, body), 0);
        equal("absent direct payload", call(0x22ed8, 19, 20, 24, 0), 0);

        callUntil(0x2af68, 0x2a190, body - 1);
        equal("acknowledgment output callback", reg("r3"), 0x2af09);
        equal("same diagnostic descriptor", reg("r0"), CONTEXT);
        int reply = read(reg("r1") + 4, 4);
        equal("header-only response", read(reg("r1") + 10, 2), 24);
        for (int i = 0; i < 8; i++) {
            equal("reply destination is sender", read(reply + i, 1), read(body + 8 + i, 1));
            equal("reply source is receiver", read(reply + 8 + i, 1), read(body + i, 1));
        }
        equal("reply type", read(reply + 16, 1), 0x40);
        equal("original identifier retained", read(reply + 18, 2), 55);
        resumeUntil(0x2af08);
        resumeUntil(0x2aef0);
        resumeUntil(0x22ed8);
        equal("descriptor power", reg("r0"), read(CONTEXT + 16, 1));
        equal("descriptor channel", reg("r1"), 20);
        equal("payload length", reg("r2"), 24);
        equal("payload address", reg("r3"), reply);
        resumeUntil(0x22c6c);
        int frame = reg("r0");
        equal("length prefix", read(frame, 1), 24);
        resumeUntil(0x22c3c);
        equal("radio excludes prefix", reg("r0"), frame + 1);
        equal("radio uses prefix as length", reg("r1"), 24);
        resumeUntil(0xbf6);
        int clock = read(0xc48, 4);
        write(clock, 4, read(clock, 4) + 2049);
        resumeUntil(0x1318);
        int dma = reg("r0");
        equal("DMA length", read(dma, 4), 25);
        equal("PHY length includes FCS", read(dma + 4, 1), 26);
        for (int i = 0; i < 24; i++) equal("DMA byte", read(dma + 5 + i, 1), read(reply + i, 1));
        resumeUntil(RETURN);
    }

    private void buffers() throws Exception {
        int freeBefore = read(0x845f3c, 4);
        callUntil(0x2aba8, 0x2ac10, 3, 5);
        equal("first segment allocation size", reg("r0"), 28);
        equal("allocation destination", reg("r3"), 0x24f95);
        resumeUntil(0x24f94);
        resumeUntil(RETURN);
        int head = reg("r0"), tail = call(0x2aba8, 0, 4);
        equal("aligned payload start", read(head + 4, 4), head + 20);
        equal("initial reference", read(head + 13, 1), 1);
        equal("prepend into headroom", call(0x2ac9c, head, 2), 0);
        equal("new payload pointer", read(head + 4, 4), head + 18);
        equal("drop prepended bytes", call(0x2acf0, head, 2), 0);
        equal("restored pointer", read(head + 4, 4), head + 20);
        call(0x2ac68, head, tail);
        equal("chain segment count", call(0x2ac50, head), 2);
        equal("head total length", read(head + 8, 2), 9);
        equal("head local length", read(head + 10, 2), 5);
        for (int i = 0; i < 9; i++) write(BUFFER + i, 1, 0x21 + i);
        equal("chain write", call(0x2ad34, head, BUFFER, 9), 0);
        equal("read across boundary", call(0x2ad98, head, BUFFER + 64, 5, 3), 5);
        for (int i = 0; i < 5; i++) equal("chain read byte", read(BUFFER + 64 + i, 1), 0x24 + i);
        write(tail + 13, 1, 2);
        callUntil(0x2ac14, 0x2ac4c, head);
        equal("release destination", reg("r3"), 0x24fa1);
        equal("released head", reg("r0"), head);
        resumeUntil(0x24fa0);
        resumeUntil(RETURN);
        equal("one segment released", reg("r0"), 1);
        equal("shared tail still referenced", read(tail + 13, 1), 1);
        equal("final tail release", call(0x2ac14, tail), 1);

        callUntil(0x2ab94, 0x2aba4, 16);
        equal("raw allocation callback", reg("r3"), 0x24f95);
        resumeUntil(0x24f94);
        resumeUntil(RETURN);
        int raw = reg("r0");
        callUntil(0x2ab80, 0x2ab90, raw);
        equal("raw release callback", reg("r3"), 0x24fa1);
        equal("raw allocation returned for release", reg("r0"), raw);
        resumeUntil(0x24fa0);
        resumeUntil(RETURN);
        equal("all segment and raw allocations released", read(0x845f3c, 4), freeBefore);
    }

    private void cache() throws Exception {
        int record = BUFFER + 128, header = BUFFER + 160;
        write(record + 4, 4, header);
        write(header + 8, 4, 0x12345678);
        write(header + 12, 4, 0x11223344);
        write(header + 20, 2, 3);
        for (int id = 0; id < 20; id++) {
            write(header + 18, 2, id);
            equal("distinct record admitted", call(0x30ff4, record), 0);
        }
        write(header + 18, 2, 20);
        equal("full cache", call(0x30ff4, record), -2);
        write(header + 18, 2, 0);
        equal("duplicate record", call(0x30ff4, record), -5);
        for (int tick = 1; tick <= 11; tick++) {
            int due = read(TIMER + 4, 4);
            write(0x800740, 4, due * 16000);
            callUntil(0x20ca8, 0x20d48);
            equal("timer dispatcher destination", reg("r3"), 0x2b009);
            resumeUntil(0x2b008);
            resumeUntil(0x30ef4);
            resumeUntil(0x2b038);
            equal("recurring arm callback", reg("r3"), 0x20be9);
            int delay = reg("r1");
            if (delay < 15 || delay > 19) throw new IllegalStateException("timer delay " + delay);
            resumeUntil(0x20be8);
            resumeUntil(RETURN);
            equal("armed again", read(ACTIVE, 1), 1);
            equal("entry active", read(CACHE, 1), tick <= 10 ? 1 : 0);
            equal("entry age", read(CACHE + 1, 1), tick);
            equal("same record after tick", call(0x30ff4, record), tick <= 10 ? -5 : 0);
        }
        write(header + 20, 2, 0xe003);
        equal("upper three field bits ignored", call(0x30ff4, record), -5);
        write(header + 20, 2, 4);
        equal("different low field bit admitted", call(0x30ff4, record), 0);
        write(header + 20, 2, 3);
        write(header + 15, 1, read(header + 15, 1) ^ 1);
        equal("different eighth key byte admitted", call(0x30ff4, record), 0);
    }

    private int fragment(int id, int offsetField, int data) throws Exception {
        int segment = call(0x2aba8, 0, 28), header = read(segment + 4, 4);
        write(header, 4, 0x12345678);
        write(header + 8, 4, 0x87654321);
        write(header + 18, 2, id);
        write(header + 20, 2, offsetField);
        write(header + 22, 2, 28);
        write(header + 24, 4, data);
        return segment;
    }

    private void reassembly() throws Exception {
        int count = read(0x2ab68, 4), list = read(0x2ab6c, 4);
        int first = fragment(17, 0x2000, 0x44332211);
        equal("first fragment pending", call(0x2a96c, first), 0);
        equal("one retained fragment", read(count, 1), 1);
        equal("first fragment in context", read(read(list, 4) + 4, 4), first);
        int last = fragment(17, 1, 0x88776655);
        callUntil(0x2a96c, 0x2a884, last);
        resumeUntil(RETURN);
        int joined = reg("r0");
        if (joined == 0) throw new IllegalStateException("missing joined buffer");
        int payload = read(joined + 4, 4);
        equal("reassembled total length", read(joined + 8, 2), 32);
        equal("first segment length copied to result", read(joined + 10, 2), 28);
        equal("updated header length", read(payload + 22, 2), 32);
        equal("reassembled first word", read(payload + 24, 4), 0x44332211);
        equal("reassembled last word", read(payload + 28, 4), 0x88776655);
        equal("completed context unlinked", read(list, 4), 0);
        equal("completed fragments uncounted", read(count, 1), 0);
        call(0x2ac14, joined);

        first = fragment(18, 0x2000, 0);
        call(0x2a96c, first);
        int oldest = read(list, 4);
        for (int tick = 1; tick <= 21; tick++) call(0x2a788);
        equal("pending after 21 maintenance calls", read(oldest + 34, 1), 21);
        int other = fragment(19, 0x2000, 0);
        call(0x2a96c, other);
        int newest = read(list, 4);
        equal("two independent assemblies", read(newest, 4), oldest);
        call(0x2a788);
        equal("older assembly unlinked on call 22", read(newest, 4), 0);
        equal("newer assembly retained", read(list, 4), newest);
        equal("one pending fragment after expiry", read(count, 1), 1);
        for (int tick = 2; tick <= 22; tick++) call(0x2a788);
        equal("last assembly expired", read(list, 4), 0);
        equal("no retained fragments", read(count, 1), 0);
    }

    private void queuedProbe(boolean requestAck, boolean receiveAck) throws Exception {
        int freeBytes = read(0x845f3c, 4);
        int list = read(0x2a750, 4), cursor = read(0x2a74c, 4);
        int peer = BUFFER + 64, payload = BUFFER + 96, descriptor = BUFFER + 112;
        int[] probe = {0x55, 0xaa, 0, 0x1a, 0, 0, 0x19};
        for (int i = 0; i < probe.length; i++) write(payload + i, 1, probe[i]);
        for (int i = 0; i < 8; i++) write(peer + i, 1, 0x60 + i);
        write(descriptor, 4, 0);
        write(descriptor + 2, 1, 7);
        write(descriptor + 3, 1, requestAck ? 1 : 0);
        write(descriptor + 4, 2, probe.length);
        write(descriptor + 8, 4, payload);
        callUntil(0x2a244, 0x2a194, peer, 0, descriptor);
        int segment = reg("r0");
        equal("active descriptor chosen", reg("r1"), CONTEXT);
        resumeUntil(0x2a758);
        int body = read(segment + 4, 4);
        int length = 24 + probe.length;
        equal("total length", read(body + 22, 2), length);
        for (int i = 0; i < 8; i++) {
            equal("destination in queued header", read(body + i, 1), 0x60 + i);
            equal("sender in queued header", read(body + 8 + i, 1), 0x38 - i);
        }
        for (int i = 0; i < probe.length; i++) equal("queued probe", read(body + 24 + i, 1), probe[i]);
        equal("type and request flags", read(body + 16, 1), requestAck ? 0xe4 : 0xe0);
        int id = read(body + 18, 2);
        resumeUntil(0x2a4d4);
        resumeUntil(RETURN);
        equal("accepted for scheduling", reg("r0"), 0);
        int queue = read(list, 4);
        equal("current peer", read(cursor, 4), queue);
        equal("queued segment", read(queue + 4, 4), segment);
        equal("one identifier", read(queue + 8, 1), 1);
        int attempts = receiveAck || !requestAck ? 1 : 10;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            callUntil(0x2b008, 0x2a6cc);
            resumeUntil(0x2a42c);
            resumeUntil(0x29fc8);
            equal("checksum covers full frame", reg("r1"), length);
            equal("checksum field cleared", read(body + 17, 1), 0);
            int sum = 0;
            for (int i = 0; i < length; i++) sum += read(body + i, 1);
            resumeUntil(0x2a754);
            equal("stock send callback", reg("r3"), 0x2af09);
            equal("queued segment retained for send", reg("r1"), segment);
            equal("wire sum", read(body + 17, 1), sum & 255);
            equal("same id on each send", reg("r2"), id);
            resumeUntil(0x2af08);
            resumeUntil(0xbf6);
            int clock = read(0xc48, 4);
            write(clock, 4, read(clock, 4) + 2049);
            resumeUntil(0x1318);
            int dma = reg("r0");
            equal("wire length", read(dma, 4), length + 1);
            for (int i = 0; i < length; i++) equal("wire bytes", read(dma + 5 + i, 1), read(body + i, 1));
            resumeUntil(RETURN);
            equal("send count or immediate retirement", read(queue + 9, 1), requestAck ? attempt : 10);
        }
        if (receiveAck) {
            int unrelated = sample(24, false, false, id);
            write(unrelated + 16, 1, 0x40);
            write(unrelated + 15, 1, read(unrelated + 15, 1) + 1);
            write(unrelated + 17, 1, (read(unrelated + 17, 1) + 0x41) & 255);
            callUntil(0x2af68, 0x2a604, unrelated - 1);
            resumeUntil(RETURN);
            equal("another peer cannot retire this probe", read(queue + 4, 4), segment);
            for (int replyId : new int[]{id ^ 1, id}) {
                int reply = sample(24, false, false, replyId);
                write(reply + 16, 1, 0x40);
                write(reply + 17, 1, (read(reply + 17, 1) + 0x40) & 255);
                callUntil(0x2af68, 0x2a604, reply - 1);
                resumeUntil(0x2a2e0);
                equal("lookup queued identifier", reg("r1"), replyId);
                if (replyId == id) resumeUntil(0x2a3a8);
                resumeUntil(RETURN);
                if (replyId != id) equal("different id leaves original queued", read(queue + 4, 4), segment);
            }
        } else {
            callUntil(0x2b008, 0x2a2e0);
            equal("retiring original identifier", reg("r1"), id);
            resumeUntil(0x2a3a8);
            resumeUntil(RETURN);
        }
        equal("peer queue unlinked", read(list, 4), 0);
        equal("send cursor cleared", read(cursor, 4), 0);
        equal("all transport allocations released", read(0x845f3c, 4), freeBytes);
    }

    private void diagnosticProbe(boolean enabled) throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        int options = read(0x23028, 4), state = read(0x2302c, 4);
        write(options, 1, enabled ? 1 : 0);
        write(options + 1, 1, 15);
        callUntil(0x22fe8, 0x21e78);
        equal("diagnostic-open hook argument", reg("r0"), 0);
        equal("open hook returns immediately", read(0x21e78, 2), 0x0770);
        resumeUntil(RETURN);
        equal("selected diagnostic transport", read(state + 6, 1), 3);
        if (read(state + 12, 4) == 0) throw new IllegalStateException("missing transport work buffer");
        int slot = 23, flag = 0x845104 + slot, record = 0x845250 + 8 * slot;
        equal("probe timer enabled", read(flag, 1), enabled ? 1 : 0);
        if (!enabled) return;
        int counter = read(0x21664, 4);
        for (int attempt = 1; attempt <= 3; attempt++) {
            int callback = read(record, 4) & ~1;
            equal("scheduled probe callback", callback, 0x21628);
            callUntil(callback, 0x21018);
            equal("attempt number", read(counter, 1), attempt);
            int frame = reg("r0");
            equal("empty diagnostic frame size", reg("r1"), 7);
            equal("framed request", read(frame, 4), 0x1a00aa55);
            equal("empty frame length", read(frame + 4, 2), 0);
            equal("frame checksum", read(frame + 6, 1), 0x19);
            resumeUntil(0x20be8);
            equal("probe timer slot", reg("r0"), slot);
            int delay = reg("r1");
            if (delay < 500 || delay > 799) throw new IllegalStateException("probe delay " + delay);
            resumeUntil(RETURN);
        }
        call(read(record, 4) & ~1);
        equal("no fourth attempt", read(counter, 1), 3);
        equal("probe timer cancelled", read(flag, 1), 0);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            install();
            buffers();
            cache();
            reassembly();
            receiveFilter();
            acknowledgment();
            queuedProbe(false, false);
            queuedProbe(true, true);
            queuedProbe(true, false);
            diagnosticProbe(false);
            diagnosticProbe(true);
            println("PASS factory diagnostic buffers and maintenance");
        } finally { cpu.dispose(); }
    }
}
