// Exercise factory channel assessment, energy measurements and MAC completion deadlines.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZRadioTiming extends C01ZEndpointFixture {
    private static final int CLOCK = 0x800740, RSSI = 0x800441, FLAGS = 0x847879;
    private static final int TX = 0x84797c, PENDING = 0x84d698;

    private void initialize() throws Exception {
        if (cpu != null) cpu.dispose();
        cpu = new EmulatorHelper(currentProgram);
        write(0x847e46, 1, 15);
        write(0x800643, 1, 1);
    }

    @Override protected byte[] readFlash(int address, int size) {
        // Supply a synthetic eight-byte MAC address for the factory identity read.
        if (size == 8 && address == read(0x8433b4, 4)) return new byte[]{1,2,3,4,5,6,7,8};
        return super.readFlash(address, size);
    }

    private void startRadio() throws Exception {
        call(0x32618);
        callUntil(0x45480, 0x44d6c, 1);
        equal("factory radio hook table", reg("r0"), 0x59f44);
        resumeUntil(0x2f5a8);
        int dma = reg("r0");
        equal("first RX area", dma, 0x849c6c + read(0x84347f, 1));
        resumeUntil(0x44e30);
        equal("saved RX pointer", read(0x847874, 4), dma);
        equal("programmed DMA address", read(0x800c08, 2), dma & 0xffff);
        equal("factory TX ring", read(0x847974, 4), 0x849a74);
        resumeUntil(0x44e64);
        equal("PHY setup hook", reg("r3"), 0x44d45);
        resumeUntil(0x44d44);
        resumeUntil(0x44f08);
        equal("second PHY setup hook", reg("r3"), 0x44d65);
        resumeUntil(0x44d64);
        resumeUntil(0x44d44);
        resumeUntil(RETURN);
        equal("reserved MAC packet", read(0x84d680, 4), 0x849c6c+0xd0);
        equal("MAC startup leaves receive filters unregistered", read(0x847968, 4), 0);
        equal("factory ACK retries", read(0x847e3c, 1), 3);
        equal("factory channel assessment limit", read(0x847e3e, 1), 4);
        equal("ACK DMA length", read(0x848d10, 4), 4);
        equal("ACK PHY length and frame type", read(0x848d14, 4), 0x205);
        equal("RX and TX IRQs unmasked", read(0x800f1c, 2) & 3, 3);
        equal("RX and TX DMA enabled", read(0x800c20, 1) & 12, 12);
        equal("registered energy callback", read(0x8477e8, 4), 0x2f541);
        equal("energy poll initially off", read(0x8477e4, 4), 0);
    }

    // Supply the peripheral inputs. Every sample and clock comparison executes in the ROM.
    private int assess(int... dbm) throws Exception {
        int start = read(CLOCK, 4);
        int[] ticks = {512, 1024, 2048, 2049};
        equal("number of RSSI samples", dbm.length, ticks.length);
        for (int i = 0; i < ticks.length; i++) {
            if (i > 0) resumeUntil(0x32248);
            write(RSSI, 1, dbm[i] + 110);
            write(CLOCK, 4, start + ticks[i]);
            resumeUntil(i == 0 ? 0xbf6 : 0xc0e);
            equal("signed radio RSSI", reg("r0"), dbm[i]);
        }
        resumeUntil(0x9974);
        equal("samples at the inclusive deadline", reg("r1"), ticks.length);
        int sum = 0;
        for (int value : dbm) sum += value;
        equal("RSSI sum", reg("r0"), sum);
        resumeUntil(0xc42);
        return reg("r0");
    }

    private void assessmentThreshold() throws Exception {
        initialize();
        equal("factory threshold dBm", (byte)read(0x843452, 1), -60);
        for (int[] v : new int[][]{{-60,-60,-60,-60,4},{-59,-59,-59,-59,0},
                {-81,-41,-81,-40,4},{-81,-39,-80,-39,0}}) {
            write(CLOCK, 4, 0xffffff00);
            callUntil(0xbe8, 0x32248);
            equal("CCA result", assess(v[0],v[1],v[2],v[3]), v[4]);
            resumeUntil(RETURN);
        }
        write(FLAGS, 1, 2);
        callUntil(0xbe8, 0x32248);
        equal("locally busy transmitter", assess(-95,-95,-95,-95), 0);
        resumeUntil(RETURN);
    }

    private void confirmation(int status, int threshold, boolean pendingReport) throws Exception {
        write(BUFFER + 10, 1, 1);
        write(BUFFER + 11, 1, status);
        write(0x847848, 4, pendingReport ? 1 : 0);
        callUntil(0x2d9e8, 0x2da44, BUFFER);
        equal("registered endpoint confirmation callback", reg("r3"), 0x1fbbd);
        resumeUntil(0x1fbbc);
        equal("confirmation record", reg("r0"), BUFFER);
        if (pendingReport && status != 0) {
            resumeUntil(0x23f5c);
            equal("report service delay", reg("r0"), 1000);
            resumeUntil(0x20be8);
            equal("framework timer slot", reg("r0"), 13);
            equal("service callback", reg("r2"), 0x260bd);
        }
        resumeUntil(0x311b0);
        equal("CCA threshold after confirmation", (byte)read(0x843452, 1), threshold);
        equal("pending timestamp cleared", read(0x847848, 4), 0);
    }

    private void assessAtMinus55(int expected) throws Exception {
        callUntil(0xbe8, 0x32248);
        equal("assessment at -55 dBm", assess(-55, -55, -55, -55), expected);
        resumeUntil(RETURN);
    }

    private void adaptiveThreshold() throws Exception {
        initialize();
        startup("c", 0);
        call(0x1fc3c);
        assessAtMinus55(0);
        confirmation(0xe1, -50, true);
        assessAtMinus55(4);
        confirmation(0xe1, -40, false);
        confirmation(0xe1, -30, false);
        confirmation(0xe1, -30, false);
        confirmation(0xa9, -30, false);
        confirmation(0xe9, -30, false);
        confirmation(0, -40, false);
        confirmation(0, -50, false);
        confirmation(0, -60, true);
        confirmation(0, -60, false);
        assessAtMinus55(0);
    }

    private void takeEvent(int code) throws Exception {
        if (call(0x32a74, 0, BUFFER+0x80) == 0) throw new IllegalStateException("missing MAC event");
        equal("state machine callback", read(BUFFER+0x80, 4), 0x32f09);
        equal("event code", read(BUFFER+0x84, 4), code);
    }

    private void deadline(boolean txComplete) throws Exception {
        int until = read(PENDING + 4, 4);
        for (int at : new int[]{until-1, until}) {
            write(CLOCK, 4, at);
            call(0x32dc8);
            equal("deadline still armed", read(PENDING + 8, 1), txComplete ? 2 : 1);
            equal("no early callback", call(0x32bcc), 0);
        }
        write(CLOCK, 4, until+1);
        callUntil(0x32dc8, 0x32e08);
        int callback = txComplete ? 0x46e91 : 0x46e69;
        equal("armed callback address", reg("r3"), callback);
        resumeUntil(callback & ~1);
        resumeUntil(RETURN);
        equal("deadline disarmed", read(PENDING + 8, 1), 0);
        equal("interrupt mask restored", read(0x800643, 1), 1);
        takeEvent(txComplete ? 6 : 4);
        call(0x32dc8);
        equal("no repeat completion", call(0x32bcc), 0);
    }

    private enum Outcome { BUSY, TX_TIMEOUT, ACK_TIMEOUT, ACK_RECEIVED }

    private void attempt(Outcome outcome) throws Exception {
        boolean busy = outcome == Outcome.BUSY;
        boolean txComplete = outcome == Outcome.ACK_TIMEOUT || outcome == Outcome.ACK_RECEIVED;
        initialize();
        startRadio();
        write(CLOCK, 4, 0xffffc000);
        write(BUFFER+0x100, 4, 0x248821);
        write(0x847e6a, 2, 55);
        write(0x847e6c, 2, 3);
        write(0x847e3e, 1, busy ? 1 : 3);
        write(0x847e3c, 1, 0); // No ACK retries for the terminal-status test.
        int packet = call(0x14c8);
        callUntil(0x47050, 0x47010, packet, BUFFER+0x100, 3, 1, 0);
        resumeUntil(0x32f08);
        equal("selected ring head", read(TX, 4), 0x849a74);
        resumeUntil(0x32d00);
        equal("staged payload bytes", read(0x848d21, 2), 0x8821);
        equal("staged sequence", read(0x848d23, 1), 0x24);
        equal("first attempt", read(TX+6, 1), 1);
        resumeUntil(0x32248);
        int dbm = busy ? -50 : -80;
        equal("channel assessment before TX", assess(dbm,dbm,dbm,dbm), busy ? 0 : 4);
        if (busy) {
            resumeUntil(RETURN);
            takeEvent(2);
            equal("no TX deadline on busy channel", read(PENDING+8, 1), 0);
            equal("no TX DMA command", read(0x800c24, 1) & 8, 0);
            finalStatus(2, 0xe1);
            return;
        }
        resumeUntil(0xbc4);
        resumeUntil(0x1318);
        equal("staged radio TX record", reg("r0"), 0x848d1c);
        resumeUntil(RETURN);
        equal("TX DMA command", read(0x800c24, 1) & 8, 8);
        equal("transmit deadline ticks", read(PENDING+4, 4)-read(CLOCK, 4), 160000);
        if (txComplete) {
            write(0x800f20, 2, 2);
            call(0x1028);
            equal("ACK wait state", read(TX+4, 1), 3);
            equal("ACK deadline ticks", read(PENDING+4, 4)-read(CLOCK, 4), 32000);
        }
        if (outcome == Outcome.ACK_RECEIVED) {
            receiveAck(0x25);
            equal("other sequence leaves ACK timer armed", read(PENDING+8, 1), 2);
            receiveAck(0x24);
            equal("matching ACK canceled timeout", read(PENDING+8, 1), 0);
            equal("success result", read(0x849a74+2, 1), 0);
            equal("ring advanced after ACK", read(0x847978, 1), 1);
            equal("matching ACK RSSI stored", (byte)read(packet+0xc2, 1), -70);
            return;
        }
        deadline(txComplete);
        finalStatus(txComplete ? 6 : 4, txComplete ? 0xe9 : 0x1d);
    }

    private void defaultRetries(boolean busy) throws Exception {
        initialize();
        startRadio();
        call(0x2baf8, 3, 0);
        int packet = call(0x14c8);
        write(CLOCK, 4, 0xffffc000);
        write(BUFFER+0x100, 4, 0x248821);
        callUntil(0x47050, 0x32248, packet, BUFFER+0x100, 3, 1, 0);
        for (int attempt = 1; attempt <= 4; attempt++) {
            int dbm = busy ? -50 : -80;
            equal("assessment on attempt " + attempt, assess(dbm,dbm,dbm,dbm), busy ? 0 : 4);
            if (!busy) {
                resumeUntil(0x1318);
                equal("same frame sequence on every send", read(0x848d23, 1), 0x24);
            }
            resumeUntil(RETURN);
            if (busy) {
                takeEvent(2);
                equal("busy channel keeps TX DMA idle", read(0x800c24, 1) & 8, 0);
                equal("CCA attempts used", read(TX+6, 1), attempt);
                if (attempt < 4) {
                    call(0x32f08, 2);
                    equal("backoff registered", read(0x84824c+68, 4), 0x32d01);
                    write(CLOCK, 4, read(0x800744, 4));
                    callUntil(0x2bae0, 0x32248);
                }
            } else {
                write(0x800f20, 2, 2);
                call(0x1028);
                deadline(true);
                if (attempt < 4) {
                    call(0x32f08, 6);
                    equal("ACK retries scheduled", read(TX+8, 1), attempt);
                    takeEvent(0);
                    callUntil(0x32f08, 0x32248, 0);
                }
            }
        }
        finalStatus(busy ? 2 : 6, busy ? 0xe1 : 0xe9);
    }

    private void receiveAck(int sequence) throws Exception {
        int dma = read(0x847874, 4);
        write(dma, 1, 14);
        write(dma+4, 1, 5); // Three-byte IEEE 802.15.4 ACK plus two-byte FCS.
        write(dma+5, 2, 2);
        write(dma+7, 1, sequence);
        write(dma+16, 1, 40);
        write(dma+17, 1, 0x10);
        write(0x800f20, 2, 1);
        call(0x1028);
    }

    private void finalStatus(int event, int status) throws Exception {
        callUntil(0x32f08, 0x32e48, event);
        equal("TX completion status", read(reg("r0") + 2, 1), status);
        equal("terminal TX state", read(TX+4, 1), 6);
        resumeUntil(0x454a8);
        equal("completion status passed upward", reg("r1"), status);
        equal("TX ring advances", read(0x847978, 1), 1);
        equal("MAC ready for next transmit", read(TX+4, 1), 0);
        equal("no remaining timeout", read(PENDING+8, 1), 0);
    }

    private void frontEndPins() throws Exception {
        initialize();
        int latch = 0x80058b; // Synthetic port B front-end pins.
        write(latch, 1, 0xbf);
        call(0xa7c);
        equal("external front end disabled", read(latch, 1), 0xbf);
        write(0x80058a, 1, 0xff);
        write(0x80058e, 1, 0);
        call(0x44da4, 0x0110, 0x0120);
        equal("saved transmit pin", read(0x848cf8, 4), 0x0110);
        equal("saved receive pin", read(0x848cf0, 4), 0x0120);
        equal("both pins in GPIO mode", read(0x80058e, 1), 0x30);
        equal("both pins enabled for output", read(0x80058a, 1), 0xcf);
        equal("receive selected initially", read(latch, 1), 0xaf);
        equal("front end enabled", read(0x848d0e, 1), 1);
        for (int[] sample : new int[][]{{0,0x10,0},{1,0x20,1},{2,0x20,1},{3,0,3}}) {
            call(0xac4, sample[0]);
            equal("front-end pins", read(latch, 1), 0x8f | sample[1]);
            equal("radio mode", read(0x847938, 1), sample[2]);
        }
    }

    private void energy(int expected, int... samples) throws Exception {
        initialize();
        startRadio();
        call(0x2f654);
        equal("energy poll enabled", read(0x8477e4, 4), 1);
        equal("RF mode for energy scan", read(0x847938, 1), 1);
        for (int value : samples) {
            write(RSSI, 1, value + 110);
            callUntil(0x2b53c, 0x2b6f8);
            equal("poll dispatch to energy sampler", reg("r3"), 0x2f541);
            resumeUntil(0x2f540);
            resumeUntil(RETURN);
        }
        equal("energy sample count", read(0x843454, 4), samples.length);
        equal("energy result", call(0x2f680), expected);
        equal("energy poll disabled", read(0x8477e4, 4), 0);
    }

    @Override public void run() throws Exception {
        try {
            assessmentThreshold();
            adaptiveThreshold();
            frontEndPins();
            for (Outcome outcome : Outcome.values()) {
                attempt(outcome);
                equal("NWK management totals after " + outcome, read(0x847e6a, 4), 0x00030037);
            }
            defaultRetries(false);
            defaultRetries(true);
            energy(0, -106);
            energy(117, -80, -40); // Mean -60 dBm, measured on the energy scale.
            energy(255, -6);
            energy(255); // The empty accumulator produces a mean of zero.
            println("PASS factory radio assessment and deadlines");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
