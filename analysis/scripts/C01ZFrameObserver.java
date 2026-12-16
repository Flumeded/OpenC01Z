// Trace the factory's deferred frame observer with synthetic radio samples.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZFrameObserver extends C01ZEndpointFixture {
    private static final int ACTIVE = 0x84547f, FRAME = 0x845cc8, OBSERVER = 0x845ccc;
    private static final int SLOT = 19, CLOCK = 0x800740;

    @Override protected boolean useFactoryApplicationHeap() { return true; }

    private void register() throws Exception {
        // The stock commissioning routine loads its own observer pointer here.
        callUntil(0x22c06, 0x22c0c);
        equal("observer enabled", read(ACTIVE, 1), 1);
        equal("stock callback registered", read(OBSERVER, 4), 0x20dad);
    }

    private void qualitySamples() throws Exception {
        int state = read(0x20ea0, 4), measurement = BUFFER + 0x100, sample = BUFFER + 0x200;
        int config = BUFFER + 0x300, json = config + 32;
        write(state + 7, 1, 7);
        write(state + 12, 4, measurement);
        write(config + 4, 4, json);
        cpu.writeMemory(toAddr(json), "{\"send\":4}\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        write(measurement + 4, 4, 9);
        write(measurement + 14, 1, 18);
        call(0x22bc8, config);
        equal("stock measurement callback", read(OBSERVER, 4), 0x20dad);
        equal("sample count cleared", read(measurement + 4, 4), 0);
        equal("requested probe count", read(measurement + 8, 4), 4);
        equal("valid channel kept", read(measurement + 14, 1), 18);
        equal("stock sample prefix length", read(measurement + 16, 1), 12);
        equal("initial measurement interval", read(0x845250 + 17 * 8 + 4, 4) - call(0x20bd8), 20);
        int prefix = read(0x22c28, 4);
        cpu.writeMemory(toAddr(sample), cpu.readMemory(toAddr(prefix), 12));
        write(sample + 11, 1, read(prefix + 11, 1) ^ 1);
        call(0x304, sample, 14, 60);
        call(0x20d4c);
        equal("one mismatched prefix byte excludes the sample", read(measurement + 4, 4), 0);
        write(sample + 11, 1, read(prefix + 11, 1));
        for (int signal : new int[]{60, 61}) {
            call(0x304, sample, 14, signal);
            call(0x20d4c);
            equal("matching sample count", read(measurement + 4, 4), signal == 60 ? 1 : 2);
            equal("quality byte", read(measurement + 12, 1), signal == 60 ? 161 : 34);
            equal("signed signal byte", (byte)read(measurement + 13, 1), signal == 60 ? -50 : -49);
            equal("measurement callback rescheduled", read(0x845250 + 17 * 8 + 4, 4) - call(0x20bd8), 1);
        }
        // Supply the local sent count and run the factory result path without radio transmission.
        for (int observed : new int[]{2, 6}) {
            write(measurement, 4, 4);
            write(measurement + 4, 4, observed);
            callUntil(0x23034, 0x21040, 17);
            equal("measurement observer closed before reporting", read(OBSERVER, 4), 0);
            equal("received count capped at sent", read(measurement + 4, 4), Math.min(4, observed));
            equal("loss percentage", read(measurement + 15, 1), observed == 2 ? 50 : 0);
            String body = new String(cpu.readMemory(toAddr(reg("r2")), reg("r3")),
                                     java.nio.charset.StandardCharsets.US_ASCII);
            String expected = "{\"ret\":" + Math.min(4, observed) + "}";
            if (!expected.equals(body)) throw new IllegalStateException("measurement reply " + body);
        }
    }

    private void channelObserverLifecycle() throws Exception {
        int saved = read(0x22eb8, 4), baseline = read(0x845f3c, 4);
        call(0x2afb0, 11, 20, 1);
        equal("stored diagnostic channel", read(saved, 1), 20);
        equal("configuration receiver", read(saved + 4, 4), 0x2af69);
        equal("enabled receiver", read(OBSERVER, 4), 0x2af69);
        if (read(FRAME, 4) == 0) throw new IllegalStateException("missing monitor allocation");
        // Normal light startup configures channel 11 with no receiver and then tears it down.
        callUntil(0x10c2a, 0x22e9c);
        equal("previous receiver removed", read(OBSERVER, 4), 0);
        equal("previous allocation released", read(FRAME, 4), 0);
        resumeUntil(0x10c34);
        equal("startup channel", read(saved, 1), 11);
        equal("startup receiver", read(OBSERVER, 4), 0);
        if (read(FRAME, 4) == 0) throw new IllegalStateException("missing temporary buffer");
        resumeUntil(0x10c38);
        equal("startup leaves observer disabled", read(ACTIVE, 1), 0);
        equal("temporary buffer released", read(FRAME, 4), 0);
        equal("heap restored after startup cleanup", read(0x845f3c, 4), baseline);
    }

    private void channelStatusReply() throws Exception {
        int state = read(0x22e4c, 4), ctx = BUFFER + 0x100, profile = BUFFER + 0x200;
        int request = BUFFER + 0x300, payload = request + 8;
        write(state + 12, 4, ctx);
        write(0x847fbc, 4, profile);
        write(request, 1, 1);
        write(request + 1, 1, 7);
        write(request + 4, 4, payload);
        write(payload, 1, 18);
        for (int mode : new int[]{0, 1}) {
            for (int flags = 0; flags < 4; flags++) {
                write(state + 6, 1, mode);
                write(0x845ca4, 1, flags & 1);
                write(profile + 0x15, 1, flags >> 1);
                write(ctx + 14, 1, 11);
                callUntil(0x22d94, 0x21014, request);
                resumeUntil(0x22dec);
                equal("optional status flag disabled", reg("r0"), 0);
                resumeUntil(0x21040);
                equal("reply echoes input channel", read(reg("r2"), 1), 18);
                equal("mode and option flags", read(reg("r2") + 1, 1), 0x18 | mode | flags << 1);
                equal("two status bytes", reg("r3"), 2);
                equal("stored channel on mode zero path", read(ctx + 14, 1), mode == 0 ? 18 : 11);
            }
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            write(0x800643, 1, 1);
            call(0x304, BUFFER, 8, 60);
            equal("no scheduled delivery without observer", read(0x845104 + SLOT, 1), 0);
            register();
            int frame = read(FRAME, 4);
            equal("128-byte allocation", read(frame - 4, 4), 0x80000088);
            register();
            equal("registration reuses allocation", read(FRAME, 4), frame);
            call(0x304, BUFFER, 127, 60);
            equal("oversize sample ignored", read(0x845104 + SLOT, 1), 0);
            for (int i = 0; i < 126; i++) write(BUFFER + i, 1, i + 1);
            call(0x304, BUFFER, 126, 100);
            equal("stored payload length", read(frame, 1), 124);
            equal("last payload byte", read(frame + 124, 1), 124);
            equal("high signal saturates quality", read(0x84547e, 1), 255);
            call(0x304, BUFFER + 5, 8, 60);
            equal("second arrival replaces first", read(frame, 1), 6);
            equal("one armed delivery slot", read(0x845104 + SLOT, 1), 1);
            // Run the normal event pump at the one-millisecond deadline.
            write(CLOCK, 4, 16000);
            callUntil(0x2b53c, 0x20da8);
            equal("registered branch target", reg("r3"), 0x20dad);
            resumeUntil(0x20dac);
            int copy = reg("r0");
            equal("snapshot resides on stack", copy, reg("sp"));
            equal("snapshot length", read(copy, 1), 6);
            for (int i = 0; i < 6; i++) equal("snapshot byte", read(copy + i + 1, 1), i + 6);
            equal("scaled quality", reg("r1"), 60 * 255 / 95);
            equal("signed signal", reg("r2"), -50);
            equal("interrupts restored before observer", read(0x800643, 1), 1);
            resumeUntil(RETURN);
            equal("delivery consumed", read(0x845104 + SLOT, 1), 0);
            call(0x22c7c);
            equal("observer disabled", read(ACTIVE, 1), 0);
            equal("callback removed", read(OBSERVER, 4), 0);
            equal("buffer released", read(FRAME, 4), 0);
            equal("heap capacity restored", read(0x845f3c, 4), 6136);
            call(0x22c7c);
            qualitySamples();
            channelObserverLifecycle();
            channelStatusReply();
            println("PASS factory deferred frame observer");
        } finally {
            cpu.dispose();
        }
    }
}
