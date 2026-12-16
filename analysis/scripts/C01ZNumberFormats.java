// Exercise the numeric helpers and the read-only diagnostic response builders.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

public class C01ZNumberFormats extends C01ZEndpointFixture {
    private static final int FORMAT = BUFFER + 64, OUT = BUFFER + 128;
    private static final int DEVICE = BUFFER + 512, REQUEST = BUFFER + 640;

    private void string(int p, String s) {
        cpu.writeMemory(toAddr(p), (s + "\0").getBytes(StandardCharsets.US_ASCII));
    }

    private void crc16() throws Exception {
        int input = BUFFER + 1024;
        string(input, "123456789");
        equal("CRC-16/X-25 empty input", call(0x4816c, input, 0), 0);
        equal("CRC-16/X-25 check value", call(0x4816c, input, 9), 0x906e);
        for (int i = 0; i < 255; i++) write(input + i, 1, i);
        equal("CRC of 255 successive bytes", call(0x4816c, input, 255), 0x7859);
        callUntil(0x481d4, 0x4d964, input, OUT);
        equal("checksummed block length", reg("r1"), 18);
        equal("caller output forwarded", reg("r2"), OUT);
        for (int i = 0; i < 16; i++) equal("copied input", read(reg("r0") + i, 1), i);
        equal("little-endian appended CRC", read(reg("r0") + 16, 2), 0x13e9);
    }

    private void digestResult(int rounds, String expected) throws Exception {
        aesBlocks(rounds);
        resumeUntil(RETURN);
        String actual = HexFormat.of().formatHex(cpu.readMemory(toAddr(OUT), 16));
        if (!actual.equals(expected)) throw new IllegalStateException("digest mismatch: " + actual);
    }

    private void digestVectors() throws Exception {
        int input = BUFFER + 1024, key = input + 256;
        for (int i = 0; i < 255; i++) write(input + i, 1, i);
        for (int i = 0; i < 16; i++) write(key + i, 1, i);
        int[] lengths = {0, 13, 14, 15, 16, 17, 32, 255};
        String[] hashes = {
            "bad78e726c1ec02b7ebfe92b23d9ec34", "3ef02c344cb836f76abcfacdc80c5ed4",
            "d2d987af392a74aa2350be20253b9e18", "f688be4220fb747774fadf5f71cc0db2",
            "a85c3815c209171c854b4c3fc21af55b", "3afabac16363708e20aa1e04259e2248",
            "6229a71f6157ddb5deba002edaac3752", "821869ef908b923299db1bf755bdfb39"
        };
        for (int i = 0; i < lengths.length; i++) {
            callUntil(0x4d964, 0x4d7fc, input, lengths[i], OUT);
            digestResult((lengths[i] + 18) / 16, hashes[i]);
        }
        callUntil(0x4d94c, 0x4d8b4, input, key, OUT);
        equal("wrapper hashes a one-byte message", reg("r0"), 1);
        digestResult(5, "d2289c6febfedcb891da27dcd0b6885d");
        callUntil(0x4d8b4, 0x4d7fc, 4, input, key, OUT);
        digestResult(5, "f6c62e8494ff151af8e886956a3916d3");
        callUntil(0x4d8b4, 0x4d7fc, 112, input, key, OUT);
        digestResult(12, "5a08af7b9b7459489a65e3953a301563");
    }

    private void checkText(int p, String expected) {
        if (!expected.isEmpty()) {
            String actual = new String(cpu.readMemory(toAddr(p), expected.length()), StandardCharsets.US_ASCII);
            if (!expected.equals(actual)) throw new IllegalStateException("expected " + expected + ", got " + actual);
        }
        equal("text terminator", read(p + expected.length(), 1), 0);
    }

    private long pair(int low, int high) {
        return Integer.toUnsignedLong(low) | (long)high << 32;
    }

    private void decimalParts(double value) throws Exception {
        long bits = Double.doubleToRawLongBits(value);
        call(0x276b8, (int)bits, (int)(bits >>> 32), OUT);
        double integral = Double.longBitsToDouble(pair(read(OUT, 4), read(OUT + 4, 4)));
        double fractional = Double.longBitsToDouble(pair(reg("r0"), reg("r1")));
        double expectedInteger = (long)value;
        if (integral != expectedInteger || fractional != value - expectedInteger)
            throw new IllegalStateException("split " + value + " into " + integral + " and " + fractional);
    }

    private void checkRoundingHelper(double value, double expected) throws Exception {
        long bits = Double.doubleToRawLongBits(value);
        call(0xa678, (int)bits, (int)(bits >>> 32));
        if (pair(reg("r0"), reg("r1")) != Double.doubleToRawLongBits(expected))
            throw new IllegalStateException("unexpected rounding result for " + value);
    }

    private void powerRangeCheck(float base, int exponent, double expectedRounded, int comparison) throws Exception {
        equal("factory math mode", read(0x842400, 1), 1);
        callUntil(0x9b10, 0xa678, Float.floatToRawIntBits(base), Float.floatToRawIntBits(exponent));
        double half = exponent / 2.0;
        if (pair(reg("r0"), reg("r1")) != Double.doubleToRawLongBits(half))
            throw new IllegalStateException("power wrapper passed a different exponent");
        equal("range check return address", reg("lr") & ~1, 0x9dd6);
        resumeUntil(0x9dd6);
        double rounded = Double.longBitsToDouble(pair(reg("r0"), reg("r1")));
        if (rounded != expectedRounded) throw new IllegalStateException("rounded half exponent " + rounded);
        resumeUntil(0x9de2);
        equal("half exponent differs from rounded value", reg("r0"), comparison);
    }

    private void decimalFormat(double value, String fmt, String expected) throws Exception {
        long bits = Double.doubleToRawLongBits(value);
        string(FORMAT, fmt);
        callUntil(0x28188, 0x277c4, OUT, 24, FORMAT, (int)bits, (int)(bits >>> 32));
        resumeUntil(0x276b8);
        resumeUntil(RETURN);
        equal("decimal text length", reg("r0"), expected.length());
        checkText(OUT, expected);
    }

    private void curveAtHalfCounts() throws Exception {
        for (int input : new int[]{1, 3, 5, 127, 253, 255}) {
            callUntil(0x1ed40, 0xa918, input, Float.floatToRawIntBits(1f), Float.floatToRawIntBits(0.5f));
            if (pair(reg("r0"), reg("r1")) != Double.doubleToRawLongBits(input * 0.5)
                    || pair(reg("r2"), reg("r3")) != Double.doubleToRawLongBits(0.5))
                throw new IllegalStateException("unexpected RGB curve accumulator at " + input);
            resumeUntil(0xbd2c);
            if (pair(reg("r0"), reg("r1")) != Double.doubleToRawLongBits((input + 1) * 0.5))
                throw new IllegalStateException("unexpected conversion input at " + input);
            resumeUntil(RETURN);
            equal("linear curve half-count rounds up", reg("r0"), (input + 1) / 2);
        }
    }

    private void integerFormat(String fmt, int value, int capacity, String expected, int length) throws Exception {
        string(FORMAT, fmt);
        write(OUT + capacity, 1, 0xa5);
        callUntil(0x28188, 0x274f0, OUT, capacity, FORMAT, value);
        equal("value passed to integer formatter", reg("r3"), value);
        resumeUntil(RETURN);
        equal("untruncated length", reg("r0"), length);
        checkText(OUT, expected);
        equal("byte after declared capacity", read(OUT + capacity, 1), 0xa5);
    }

    private void diagnosticReply(int entry, String expected, int... args) throws Exception {
        write(REQUEST, 2, 0x3201);
        callUntil(entry, 0x21040, args);
        equal("response header byte", reg("r0"), 1);
        equal("response command byte", reg("r1"), 0x32);
        equal("response payload length", reg("r3"), expected.length());
        checkText(reg("r2"), expected);
    }

    private void versionReports() throws Exception {
        write(0x847fbc, 4, DEVICE);
        string(DEVICE + 64, "desk-strip");
        write(DEVICE + 16, 4, DEVICE + 64);
        write(DEVICE + 20, 1, 0x65);
        write(0x845cb2, 1, 0);
        diagnosticReply(0x2152c, "{\"ret\":true,\"firmName\":\"desk-strip\",\"firmVer\":\"1.2.5\"}", REQUEST);
        write(0x845cb2, 1, 1);
        diagnosticReply(0x2152c, "{\"ret\":true,\"N\":\"desk-strip\",\"V\":\"1.2.5\"}", REQUEST);
    }

    private void versionThroughUart() throws Exception {
        write(0x847ddd, 1, 1);
        write(0x847ff0, 1, 0);
        write(0x842774, 1, 0x15);
        call(0x22850, 0, 0);
        write(0x80009e, 1, 1); // Ready UART peripheral in the emulator.
        write(0x845cb2, 1, 0);
        String expected = "{\"ret\":true,\"firmName\":\"desk-strip\",\"firmVer\":\"1.2.5\"}";
        call(0x2152c, REQUEST);
        int tx = read(0x847810, 4);
        if (tx == 0) throw new IllegalStateException("no diagnostic frame queued for UART");
        equal("DMA frame length", read(tx, 4), expected.length() + 7);
        equal("frame header and echoed request fields", read(tx + 4, 4), 0x3201aa55);
        equal("big-endian payload length", read(tx + 8, 2), expected.length() << 8);
        int sum = 0;
        for (int i = 0; i < expected.length(); i++)
            equal("version payload byte", read(tx + 10 + i, 1), expected.charAt(i));
        for (int i = 0; i < 6 + expected.length(); i++) sum += read(tx + 4 + i, 1);
        equal("UART frame checksum", read(tx + 10 + expected.length(), 1), sum & 255);
    }

    private void productIdReports() throws Exception {
        String manufacturer = "LAMP_testunit";
        write(FORMAT, 1, manufacturer.length());
        string(FORMAT + 1, manufacturer);
        equal("set fixture Basic manufacturer", call(0x20804, 1, 0, 4, FORMAT, 0x42), 0);
        write(0x847fbc, 4, DEVICE);
        for (String prefix : new String[]{"LAMP_", "", manufacturer}) {
            string(DEVICE + 96, prefix);
            write(DEVICE + 8, 4, prefix.isEmpty() ? 0 : DEVICE + 96);
            String expected = manufacturer.substring(prefix.length());
            equal("PID length", call(0x20ea8, OUT), expected.length());
            checkText(OUT, expected);
            diagnosticReply(0x213d4, expected.isEmpty() ? "{\"ret\":false}"
                : "{\"PID\":\"" + expected + "\"}", REQUEST);
        }
    }

    private void modeReplies() throws Exception {
        diagnosticReply(0x214d0, "{\"ret\":true,\"cu\":true}", 0, REQUEST);
        diagnosticReply(0x214d0, "{\"ret\":false}", 1, REQUEST);
        write(0x845cb2, 1, 1);
        diagnosticReply(0x212d8, "{\"ret\":-30}", REQUEST);
        for (int mode : new int[]{1, 3}) {
            write(0x845cb0, 1, 1);
            write(0x845cb2, 1, mode);
            write(OUT, 1, 0xff);
            equal("active production mode", call(0x22b70, OUT), 1);
            equal("mode copied to caller", read(OUT, 1), mode);
            callUntil(0x21298, 0x21040, REQUEST);
            equal("request fields echoed", reg("r0") | (reg("r1") << 8), 0x3201);
            equal("acknowledgment length", reg("r3"), 1);
            equal("acknowledgment byte", read(reg("r2"), 1), 0);
            resumeUntil(0x20be8);
            equal("restart timer slot", reg("r0"), 18);
            equal("restart delay ms", reg("r1"), mode == 3 ? 500 : 2000);
            equal("production timer callback", reg("r2"), 0x23035);
            resumeUntil(RETURN);
            write(OUT, 1, 0xff);
            equal("production mode indicator cleared", call(0x22b70, OUT), 0);
            equal("inactive query preserves caller byte", read(OUT, 1), 0xff);
            int handler = read(0x845250 + 18 * 8, 4) & ~1;
            callUntil(handler, 0x11bc, 18);
        }
    }

    private boolean profileHeaderPresent = true;

    @Override protected byte[] readFlash(int address, int length) {
        if (address == 0xf8000 && length == 10) {
            if (!profileHeaderPresent) return new byte[10];
            return new byte[]{(byte)0xef,(byte)0xbe,(byte)0xad,(byte)0xde,0x45,0x23,1,0,4,0};
        }
        return super.readFlash(address, length);
    }

    private void productionCallbackSelectors() throws Exception {
        // Start at the factory caller as it installs its two UART window callbacks.
        callUntil(0x251ce, 0x2285a);
        equal("registered diagnostic callback", read(0x845cc0, 4), 0x10bc5);
        write(0x842414, 1, 0);
        for (int selector = 0; selector <= 8; selector++) {
            int entry, branch;
            if (selector < 3) {
                entry = 0x21244; branch = 0x21294;
            } else if (selector < 6) {
                entry = 0x211f0; branch = 0x21240;
            } else {
                entry = new int[]{0x211c8, 0x211a0, 0x21178}[selector - 6];
                branch = entry + 0x24;
            }
            write(REQUEST + 2, 2, 4);
            write(REQUEST + 4, 4, FORMAT);
            write(FORMAT, 1, selector % 3);
            write(0x8437a6, 1, 0);
            callUntil(entry, branch, REQUEST);
            equal("production action selector", reg("r0"), selector);
            equal("forwarded data", reg("r1"), selector < 6 ? 0 : FORMAT);
            equal("forwarded length", reg("r2"), selector < 6 ? 0 : 4);
            equal("selected callback", reg("r3"), 0x10bc5);
            resumeUntil(0x10bc4);
            resumeUntil(0x21040);
            equal("commissioning guard after callback", read(0x8437a6, 1), 1);
            checkText(reg("r2"), "{\"ret\":true}");
        }
    }

    private void hexPairs() throws Exception {
        string(FORMAT, "01aBcDEF");
        write(OUT + 4, 1, 0xa5);
        equal("decoded octets", call(0x29ac4, FORMAT, OUT), 4);
        equal("decoded mixed-case bytes", read(OUT, 4), 0xefcdab01);
        equal("byte after decoded output", read(OUT + 4, 1), 0xa5);
        string(FORMAT, "");
        equal("empty hex string", call(0x29ac4, FORMAT, OUT), 0);
        equal("empty hex string leaves output alone", read(OUT, 4), 0xefcdab01);
    }

    private void identifiers() throws Exception {
        int reversed = BUFFER + 256, text = BUFFER + 320;
        write(0x847e0c, 4, 0x67452301);
        write(0x847e10, 4, 0xefcdab89);
        call(0x29a14, 0x847e0c, reversed, 8);
        equal("reversed address first half", read(reversed, 4), 0x89abcdef);
        equal("reversed address second half", read(reversed + 4, 4), 0x01234567);
        for (int lowerCase : new int[]{0, 1}) {
            write(text + 16, 1, 0xa5);
            call(0x29a38, lowerCase, reversed, 8, text);
            String expected = lowerCase == 1 ? "efcdab8967452301" : "EFCDAB8967452301";
            String actual = new String(cpu.readMemory(toAddr(text), 16), StandardCharsets.US_ASCII);
            if (!expected.equals(actual)) throw new IllegalStateException("address encoding " + actual);
            equal("no extra byte after sixteen digits", read(text + 16, 1), 0xa5);
        }
        diagnosticReply(0x215b4, "{\"mac\":\"efcdab8967452301\"}", REQUEST);
        diagnosticReply(0x21498, "{\"ret\":true,\"crc32\":\"12345\"}", REQUEST);
        profileHeaderPresent = false;
        diagnosticReply(0x21498, "{\"ret\":false}", REQUEST);
        diagnosticReply(0x21124, "{\"ret\":true}", 0, REQUEST);
        diagnosticReply(0x21440, "{\"ret\":true,\"crc32\":\"1ABCD\"}", REQUEST, 0x1abcd);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            crc16();
            digestVectors();
            for (double[] test : new double[][]{{-2.5,-2.5}, {-1.5,-1.5}, {-0.5,-0.5}, {0.25,0},
                    {0.5,1}, {1.5,2}, {2.5,3}, {2.75,3}, {1234.75,1235}})
                checkRoundingHelper(test[0], test[1]);
            powerRangeCheck(-4, 65, 33, 1);
            powerRangeCheck(-0.25f, -65, -32.5, 0);
            curveAtHalfCounts();
            decimalFormat(1.5, "%.1f", "1.5");
            decimalFormat(-12.375, "%.3f", "-12.375");
            for (double x : new double[]{0, -0.75, 1.5, -2.25, 12345.625, 4294967296.125})
                decimalParts(x);
            integerFormat("%02x", 7, 3, "07", 2);
            integerFormat("%04x", 1000, 5, "03e8", 4);
            integerFormat("%08X", 0xabcd, 5, "0000", 8);
            integerFormat("%d", -25, 8, "-25", 3);
            versionReports();
            identifiers();
            hexPairs();
            versionThroughUart();
            call(0x2c038);
            productIdReports();
            modeReplies();
            productionCallbackSelectors();
            println("PASS factory number formats");
        } finally { cpu.dispose(); }
    }
}
