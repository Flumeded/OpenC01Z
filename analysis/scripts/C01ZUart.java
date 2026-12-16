// Exercise the factory UART DMA callback through its initialized driver pointer.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZUart extends C01ZEndpointFixture {
    private void modulePinTables() throws Exception {
        final int config = 0x843774;
        for (int[] row : new int[][]{
            {3, 0x58368, 0x0008, 0x0010},
            {6, 0x583a0, 0x0520, 0x0504},
            {0x15, 0x58384, 0x0102, 0x0180},
            {0xff, 0x58384, 0x0102, 0x0180}
        }) {
            write(0x842774, 1, row[0]);
            for (int i = 0; i < 28; i += 4) write(config + i, 4, 0x55555555);
            callUntil(0x12682, 0x12686, 0xef, 0xfe);
            equal("endpoint setup receives refreshed UART table", reg("r0"), config);
            for (int i = 0; i < 28; i += 4)
                equal("configuration word at " + i, read(config + i, 4), read(row[1] + i, 4));
            callUntil(0x228b2, 0x26eec);
            equal("listener configuration", reg("r0"), config);
            equal("listener RX consumer", read(config + 24, 4), 0x227f1);
            resumeUntil(0x26e70);
            equal("TX pin passed to mux", reg("r0"), row[2]);
            resumeUntil(0x26f44);
            resumeUntil(0x26e70);
            equal("RX pin passed to mux", reg("r0"), row[3]);
            resumeUntil(0x26f4a);
        }
    }

    private void skippedListener(boolean joined) throws Exception {
        write(0x847ddd, 1, joined ? 4 : 1);
        write(0x847ff0, 1, joined ? 0 : 1);
        write(0x845f18, 1, 0);
        callUntil(0x251ce, joined ? 0x22906 : 0x22904);
        equal("startup passes commissioning callback", reg(joined ? "r3" : "r0"), 0x24e79);
        equal("listener stayed closed", read(0x845f18, 1), 0);
        resumeUntil(0x24e78);
        equal("return to startup after continuation", reg("lr") & ~1, joined ? 0x22888 : 0x22872);
    }
    private void padConfiguration() throws Exception {
        // Use the board's startup clock selector and the same register-programming routine as open.
        callUntil(0x24c00, 0x24c08);
        equal("system clock in MHz", read(0x8434c4, 4), 48);
        for (int[] settings : new int[][]{{9600, 0, 0}, {57600, 1, 0x10}, {115200, 2, 0x20}}) {
            write(0x800097, 1, 0x80);
            call(0x322c4, settings[0], settings[1], settings[2]);
            int clocks = (read(0x800096, 1) & 15) + 1;
            int divider = read(0x800094, 2);
            equal("UART clock enabled", divider >>> 15, 1);
            int baud = 48000000 / (clocks * ((divider & 0x7fff) + 1));
            if (Math.abs(baud - settings[0]) > settings[0] / 100)
                throw new IllegalStateException("baud outside 1 percent: " + baud);
            int parity = settings[1] == 0 ? 0 : settings[1] == 1 ? 4 : 12;
            equal("parity and stop fields", read(0x800097, 1), 0x80 | parity | settings[2]);
            equal("receive timeout", read(0x80009a, 1), 12 * clocks);
        }
        // GPIO input enables on bank A are digital. Keep an unrelated bit set throughout.
        write(0x800581, 1, 0x40);
        call(0x31884, 0x04, 1);
        equal("enable PA2 input", read(0x800581, 1), 0x44);
        call(0x31884, 0x04, 0);
        equal("disable PA2 input", read(0x800581, 1), 0x40);
        write(0x80058e, 1, 0xff);
        write(0x8005aa, 1, 0xff);
        write(0x8005ab, 1, 0xff);
        call(0x31940, 0x102, 3);
        call(0x31940, 0x180, 3);
        equal("PB1 UART TX mux", read(0x8005aa, 1), 0xf7);
        equal("PB7 UART RX mux", read(0x8005ab, 1), 0xbf);
        equal("peripheral owns TX and RX", read(0x80058e, 1), 0x7d);
    }

    private void transmitAcrossBusyWindow() throws Exception {
        final int pending = 0x847810, state = 0x8433ac, open = 0x845f18;
        final int txStatus = 0x80009e, dmaAddress = 0x800c04;
        int previousOpen = read(open, 1);
        write(open, 1, 1);
        write(txStatus, 1, 0);
        write(dmaAddress, 2, 0x1234);
        for (int i = 0; i < 129; i++) write(BUFFER + i, 1, i);
        callUntil(0x27090, 0x3255c, 0, BUFFER, 129);
        int first = read(pending, 4);
        equal("first chunk size", read(first, 4), 128);
        for (int i = 0; i < 128; i++) equal("first chunk byte", read(first + 4 + i, 1), i);
        for (int attempt = 0; attempt < 3; attempt++) {
            equal("same pending buffer on retry", reg("r0"), first);
            resumeUntil(0x2c0d8);
            equal("peripheral still busy", reg("r0"), 0);
            equal("DMA address unchanged", read(dmaAddress, 2), 0x1234);
            resumeUntil(0x3255c);
        }
        write(txStatus, 1, 1);
        resumeUntil(0x2c084);
        equal("first chunk submitted", read(dmaAddress, 2), first & 0xffff);
        equal("second chunk waits for completion", read(state, 1), 1);
        resumeUntil(0x2c08e);
        resumeUntil(0x2c084);
        equal("first chunk still pending", read(pending, 4), first);

        // Run the real TX completion handler on the current stack. The wait loop
        // reloads r3 and compares it before using flags. Preserve the interrupted LR.
        int savedLink = reg("lr");
        cpu.writeRegister("lr", 0x2c084);
        cpu.writeRegister("pc", 0x2c038);
        resumeUntil(0x2c084);
        cpu.writeRegister("lr", savedLink);
        equal("completed chunk released", read(pending, 4), 0);
        equal("driver marked complete", read(state, 1), 2);

        resumeUntil(0x3255c);
        int last = read(pending, 4);
        equal("tail passed to callback", reg("r0"), last);
        equal("tail chunk size", read(last, 4), 1);
        equal("tail chunk byte", read(last + 4, 1), 128);
        resumeUntil(RETURN);
        equal("tail submitted", read(dmaAddress, 2), last & 0xffff);
        equal("sender returned with final chunk pending", read(state, 1), 1);
        call(0x2c038);
        equal("final chunk released", read(pending, 4), 0);
        write(open, 1, previousOpen);
    }

    private void receive() throws Exception {
        final int driver = 0x8433a4, enabled = 0x845f18, rxBuffer = 0x845f1c;
        final int networkFlags = 0x847ddd, startupFlags = 0x847ff0;
        final int slot = 14, slotCallback = 0x845250 + 8 * slot;
        final int dmaControl = 0x800096;
        write(networkFlags, 1, 0);
        write(startupFlags, 1, 0);
        call(0x22850, 0, 0);
        equal("previously joined path leaves UART closed", read(enabled, 1), 0);
        write(networkFlags, 1, 1);
        write(startupFlags, 1, 1);
        call(0x22850, 0, 0);
        equal("startup flag bypasses serial initialization", read(rxBuffer, 4), 0);
        write(startupFlags, 1, 0);
        write(0x842774, 1, 0x15); // ZT3L selector from the C01Z stock profile.
        write(0x80058e, 1, 0xff);
        write(0x8005aa, 1, 0xff);
        write(0x8005ab, 1, 0xff);
        call(0x22850, 0, 0);
        equal("factory-new serial path opened", read(enabled, 1), 1);
        equal("baud requested by application", read(0x845f30, 4), 115200);
        equal("first port and bit pair", read(0x845f24, 2), 0x0101);
        equal("second port and bit pair", read(0x845f28, 2), 0x0701);
        equal("open selects PB1 UART TX", read(0x8005aa, 1), 0xf7);
        equal("open selects PB7 UART RX", read(0x8005ab, 1), 0xbf);
        equal("open gives both pins to UART", read(0x80058e, 1), 0x7d);
        equal("factory parity and stop", read(0x800097, 1) & 0x34, 0);
        equal("factory baud divider", read(0x800094, 2) & 0x7fff, 25);
        equal("factory clocks per bit field", read(0x800096, 1) & 15, 15);
        equal("installed receive IRQ callback", read(driver, 4), 0x26e55);
        equal("installed receive consumer", read(0x845f38, 4), 0x227f1);
        int packet = read(rxBuffer, 4);
        if (packet == 0) throw new IllegalStateException("missing RX buffer");
        equal("RX DMA address", read(0x800c00, 2), packet & 0xffff);
        equal("both DMA directions enabled", read(dmaControl, 1) & 0x30, 0x30);
        equal("no pending transmission", read(0x847810, 4), 0);
        write(0x80009e, 1, 1); // Supply the transmit-ready peripheral status.
        write(BUFFER, 1, 0x2a);
        call(0x21040, 0, 1, BUFFER, 1);
        int tx = read(0x847810, 4);
        if (tx == 0) throw new IllegalStateException("no encoded frame");
        equal("encoded length", read(tx, 4), 8);
        equal("frame header and fields", read(tx + 4, 4), 0x0100aa55);
        equal("length, payload and checksum", read(tx + 8, 4), 0x2b2a0100);
        call(0x2c038);
        write(packet, 4, 2);
        write(packet + 4, 2, 0xaa55);
        call(0x2c020);
        equal("receive DMA paused in IRQ", read(dmaControl, 1) & 0x30, 0x20);
        equal("deferred RX callback", read(slotCallback, 4), 0x26e1d);
        equal("interrupt deferred one millisecond", read(slotCallback + 4, 4) - read(0x845144, 4), 1);
        equal("sync bytes unconsumed inside IRQ", read(0x845ca5, 1), 0);
        for (int millisecond = 1; millisecond <= 10; millisecond++) {
            write(0x800740, 4, millisecond * 16000);
            call(0x2b53c);
        }
        equal("receive DMA re-enabled after callback", read(dmaControl, 1) & 0x30, 0x30);
        equal("parser consumed both sync bytes", read(0x845ca5, 1), 2);
        equal("parser byte count", read(0x84547c, 2), 2);
        equal("parser received the DMA payload", read(read(0x845cd0, 4), 2), 0xaa55);
        int closeSlot = 0x845250 + 8 * 16;
        equal("startup schedules window close", read(closeSlot, 4), 0x23035);
        equal("initial window in milliseconds", read(closeSlot + 4, 4), 300);
        for (int millisecond = 11; millisecond <= 310; millisecond++) {
            write(0x800740, 4, millisecond * 16000);
            call(0x2b53c);
            if (millisecond == 290) equal("still open before scheduled close", read(enabled, 1), 1);
            if (millisecond == 120) equal("partial frame timed out", read(0x845ca5, 1), 0);
        }
        equal("window close released parser storage", read(STORAGE, 4), 0);
        equal("closed serial port", read(enabled, 1), 0);
        equal("close returns both pins to GPIO", read(0x80058e, 1), 0xff);
        equal("closed port released RX buffer", read(rxBuffer, 4), 0);
        equal("both DMA directions disabled", read(dmaControl, 1) & 0x30, 0);
    }
    private static final int PARSER = 0x845cac, PARSER_STATE = 0x845ca5, STORAGE = 0x845cd0;

    private void inputSources() throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        final int identity = BUFFER + 32, savedIdentity = 0x847ecb;
        write(identity, 4, 0x11223344);
        write(identity + 4, 4, 0x02102030);
        write(BUFFER, 1, 0x55);
        write(BUFFER + 1, 1, 0xaa);
        call(0x227f0, BUFFER, 1);
        int storage = read(STORAGE, 4);
        if (storage == 0) throw new IllegalStateException("missing parser buffer");
        equal("UART starts a partial frame", read(PARSER_STATE, 1), 1);
        call(0x22804, BUFFER + 1, 1);
        equal("changed source", read(PARSER + 6, 1), 1);
        equal("new source cannot finish the UART sync", read(PARSER_STATE, 1), 0);
        call(0x22804, BUFFER, 1);
        call(0x22804, BUFFER + 1, 1);
        equal("same source can complete sync in two calls", read(PARSER_STATE, 1), 2);
        int callback = read(0x22fdc, 4) & ~1;
        equal("factory input callback pointer", callback, 0x227c4);
        equal("nonzero status return", call(callback, identity, 1, BUFFER, 1), 0);
        equal("nonzero status preserves previous source", read(PARSER + 6, 1), 1);
        equal("nonzero status preserves previous progress", read(PARSER_STATE, 1), 2);
        equal("nonzero status leaves identity alone", read(savedIdentity, 4), 0);
        callUntil(callback, 0x227b0, identity, 0, BUFFER, 1);
        equal("saved sender low word", read(savedIdentity, 4), 0x11223344);
        equal("saved sender high word", read(savedIdentity + 4, 4), 0x02102030);
        resumeUntil(0x2249c);
        equal("third source ID", reg("r0"), 3);
        equal("original payload", reg("r1"), BUFFER);
        equal("original payload length", reg("r2"), 1);
        resumeUntil(RETURN);
        equal("third source starts its own frame", read(PARSER_STATE, 1), 1);
        call(0x227b0, BUFFER + 1, 1);
        equal("third source completes sync", read(PARSER_STATE, 1), 2);
        equal("same allocation across source changes", read(STORAGE, 4), storage);
        callUntil(0x22818, 0x24fa0);
        equal("release correct parser storage", reg("r0"), storage);
        resumeUntil(RETURN);
        equal("stored pointer cleared", read(STORAGE, 4), 0);
        call(0x22818);
        equal("repeat cleanup leaves pointer clear", read(STORAGE, 4), 0);
        call(0x227f0, BUFFER, 1);
        if (read(STORAGE, 4) == 0 || read(STORAGE, 4) == storage)
            throw new IllegalStateException("fixture allocator did not assign fresh storage");
    }

    private void replyFraming() throws Exception {
        write(PARSER + 6, 1, 0);
        write(PARSER + 8, 1, 2);
        write(BUFFER, 2, 0x1234);
        callUntil(0x21ee4, 0x21040, 4, 2, BUFFER);
        equal("stored response version", reg("r0"), 2);
        equal("caller-supplied response type", reg("r1"), 4);
        equal("data pointer", reg("r2"), BUFFER);
        equal("data length", reg("r3"), 2);
        resumeUntil(0x27090);
        int frame = reg("r1");
        equal("encoded response length", reg("r2"), 9);
        equal("response header, version and type", read(frame, 4), 0x0402aa55);
        equal("response length and data", read(frame + 4, 4), 0x12340200);
        equal("response checksum", read(frame + 8, 1), 0x4d);
        resumeUntil(RETURN);
    }

    private void readVersionFrame() throws Exception {
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        write(0x847ddd, 1, 1);
        write(0x847ff0, 1, 0);
        write(0x842774, 1, 0x15);
        call(0x22850, read(0x251e4, 4), read(0x251e8, 4)); // Both callbacks from factory startup.
        write(0x80009e, 1, 1);
        write(0x842414, 1, 0); // No pending commissioning action in this replay.
        // Isolate a normal read-only query in an already active application parser session.
        write(PARSER + 4, 1, 1);
        int device = BUFFER + 0x100;
        write(0x847fbc, 4, device);
        write(device + 16, 4, device + 64);
        write(device + 64, 4, 0x0064656c);
        write(device + 20, 1, 101);
        int versionCommand = read(0x5926c, 1);
        equal("version handler in stock table", read(0x59270, 4), 0x2152d);
        int[] bytes = {0x55, 0xaa, 0, versionCommand, 0, 0, (0xff + versionCommand) & 255};
        int rx = read(0x845f1c, 4);
        if (rx == 0) throw new IllegalStateException("expected DMA receive buffer");
        write(rx, 4, bytes.length);
        for (int i = 0; i < bytes.length; i++) write(rx + 4 + i, 1, bytes[i]);
        call(0x2c020);
        int deferred = read(0x845250 + 8 * 14, 4);
        equal("IRQ installed stock deferred receive callback", deferred, 0x26e1d);
        callUntil(deferred & ~1, 0x227f0, 14);
        equal("DMA callback passes the whole version request", reg("r1"), bytes.length);
        resumeUntil(0x227ac);
        equal("completed query selects version handler", reg("r3"), 0x2152d);
        resumeUntil(0x2152c);
        resumeUntil(0x21040);
        equal("version reply echoes command", reg("r1"), versionCommand);
        int payload = reg("r2"), size = reg("r3");
        String reply = new String(cpu.readMemory(toAddr(payload), size),
                                  java.nio.charset.StandardCharsets.US_ASCII);
        if (!reply.contains("led") || !reply.contains("1.2.5"))
            throw new IllegalStateException("unexpected version response " + reply);
        resumeUntil(0x227ac);
        equal("application callback installed by startup", reg("r3"), 0x10bc5);
        resumeUntil(0x10bc4);
        resumeUntil(RETURN);
        equal("callback set commissioning guard", read(0x8437a6, 1), 1);
        int packet = read(0x847810, 4);
        if (packet == 0) throw new IllegalStateException("missing UART response");
        equal("reply queued for UART DMA", read(packet, 4), size + 7);
        equal("DMA version response", read(packet + 7, 1), versionCommand);
        for (int i = 0; i < size; i++)
            equal("DMA reply payload byte " + i, read(packet + 10 + i, 1), reply.charAt(i));
    }

    private void endParserSession() throws Exception {
        // Enter the callback from its factory table with an allocated partial-frame buffer.
        cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        startup("c", 0);
        write(BUFFER, 1, 0x55);
        call(0x227f0, BUFFER, 1);
        int entry = read(0x59308, 4) & ~1;
        equal("session cleanup table entry", entry, 0x22830);
        int storage = read(STORAGE, 4);
        if (storage == 0) throw new IllegalStateException("expected active parser allocation");
        write(BUFFER, 2, 0x0702);
        write(PARSER + 4, 1, 1);
        callUntil(entry, 0x24fa0, BUFFER);
        equal("session releases parser storage", reg("r0"), storage);
        resumeUntil(0x21124);
        equal("session inactive before replying", read(PARSER + 4, 1), 0);
        equal("session pointer cleared", read(STORAGE, 4), 0);
        equal("success response", reg("r0"), 0);
        equal("response for original request", reg("r1"), BUFFER);
        resumeUntil(0x23558);
        resumeUntil(RETURN);
        equal("alternate status timer armed", read(0x845104 + 12, 1), 1);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            int driver = 0x8433a4;
            int send = read(driver + 4, 4);
            equal("factory send pointer", send, 0x3255d);
            int packet = 0x843080;
            int dmaAddress = 0x800c04, dmaSize = 0x800c06;
            int dmaEnable = 0x800c20, dmaReady = 0x800c24;
            for (int status : new int[]{0x80, 0x81}) {
                write(0x80009e, 1, status);
                write(dmaAddress, 2, 0x4560);
                write(dmaSize, 1, 0x19);
                write(dmaEnable, 1, 0x84);
                write(dmaReady, 1, 0x20);
                int result = call(send & ~1, packet);
                boolean available = (status & 1) != 0;
                equal("send result", result, available ? 1 : 0);
                equal("DMA address", read(dmaAddress, 2), available ? packet & 0xffff : 0x4560);
                equal("ready bits", read(dmaReady, 1), available ? 0x22 : 0x20);
                equal("size register", read(dmaSize, 1), 0x19);
                equal("channel enable", read(dmaEnable, 1), 0x84);
            }
            startup("c", 0);
            int pending = 0x847810;
            equal("driver starts idle", read(driver + 8, 1), 0);
            write(BUFFER, 4, 0x44332211);
            equal("transmit request", call(0x2c05c, BUFFER, 4), 1);
            int allocated = read(pending, 4);
            if (allocated == 0) throw new IllegalStateException("missing transmit buffer");
            equal("DMA length prefix", read(allocated, 4), 4);
            equal("DMA payload", read(allocated + 4, 4), 0x44332211);
            equal("hardware buffer address", read(dmaAddress, 2), allocated & 0xffff);
            equal("transmission in progress", read(driver + 8, 1), 1);
            call(0x2c038); // Deliver one transmit-complete interrupt.
            equal("buffer released", read(pending, 4), 0);
            equal("transmission done", read(driver + 8, 1), 2);
            transmitAcrossBusyWindow();
            padConfiguration();
            receive();
            modulePinTables();
            skippedListener(true);
            skippedListener(false);
            inputSources();
            replyFraming();
            readVersionFrame();
            endParserSession();
            println("PASS factory UART DMA callback");
        } finally { cpu.dispose(); }
    }
}
