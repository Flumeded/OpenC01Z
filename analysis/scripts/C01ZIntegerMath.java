// Replay the factory byte-array and finite-field arithmetic against Java reference values.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;
import java.math.BigInteger;

public class C01ZIntegerMath extends C01ZEndpointFixture {
    private static final int LEFT = BUFFER, RIGHT = BUFFER + 40, MOD = BUFFER + 80, OUT = BUFFER + 128;
    private static final int FIELD = 0x5979c;
    private static final BigInteger ONE = BigInteger.ONE;
    private static final BigInteger PRIME = ONE.shiftLeft(160).subtract(ONE.shiftLeft(31)).subtract(ONE);

    private void integerByteArrays() throws Exception {
        int left = BUFFER, right = BUFFER + 8;
        long[] values = {0, 1, 0xff, 0x100, 0x10000, 0x1234abcdL, 0x80000000L, 0xffffffffL};
        for (long a : values) {
            write(left, 4, (int)a);
            equal("unsigned bit length", call(0x28748, left, 4), 64 - Long.numberOfLeadingZeros(a));
            for (long b : values) {
                write(right, 4, (int)b);
                equal("unsigned comparison", call(0x287ac, left, right, 4), Long.compare(a, b));
                equal("carry", call(0x28800, OUT, left, right, 4), (int)((a + b) >>> 32));
                equal("sum", read(OUT, 4), (int)(a + b));
                equal("borrow", call(0x28830, OUT, left, right, 4), a < b ? 1 : 0);
                equal("difference", read(OUT, 4), (int)(a - b));
                write(OUT + 8, 1, 0xa5);
                call(0x28860, OUT, left, right, 4);
                equal("low product", read(OUT, 4), (int)(a * b));
                equal("high product", read(OUT + 4, 4), (int)((a * b) >>> 32));
                equal("byte following product", read(OUT + 8, 1), 0xa5);
            }
        }
    }

    private void put(int address, int size, BigInteger value) {
        for (int i = 0; i < size; i++) write(address + i, 1, value.shiftRight(i * 8).intValue() & 255);
    }

    private void expect(int address, int size, BigInteger value) {
        for (int i = 0; i < size; i++)
            equal("result byte " + i, read(address + i, 1), value.shiftRight(i * 8).intValue() & 255);
    }

    private void modularArithmetic() throws Exception {
        for (long modulus : new long[]{251, 65521, 4294967291L}) {
            int size = modulus == 251 ? 1 : modulus == 65521 ? 2 : 4;
            BigInteger m = BigInteger.valueOf(modulus);
            put(MOD, size, m);
            for (long a : new long[]{0, 1, 2, modulus / 2, modulus - 2, modulus - 1}) {
                BigInteger x = BigInteger.valueOf(a);
                put(LEFT, size, x);
                call(0x28bf4, LEFT, MOD, size);
                expect(LEFT, size, (x.testBit(0) ? x.add(m) : x).shiftRight(1));
                put(LEFT, size, x);
                call(0x28c44, OUT, LEFT, MOD, size);
                expect(OUT, size, a == 0 ? BigInteger.ZERO : x.modInverse(m));
                for (long b : new long[]{0, 1, modulus / 2, modulus - 1}) {
                    BigInteger y = BigInteger.valueOf(b);
                    put(RIGHT, size, y);
                    call(0x289a0, OUT, LEFT, RIGHT, MOD, size);
                    expect(OUT, size, x.add(y).mod(m));
                    call(0x289d8, OUT, LEFT, RIGHT, MOD, size);
                    expect(OUT, size, x.subtract(y).mod(m));
                    call(0x289fc, OUT, LEFT, RIGHT, MOD, size);
                    expect(OUT, size, x.multiply(y).mod(m));
                }
            }
        }
    }

    private void fieldProducts() throws Exception {
        equal("factory arithmetic descriptor", call(0x29540), FIELD);
        equal("field width", read(FIELD, 1), 20);
        expect(FIELD + 4, 20, PRIME);
        BigInteger high = ONE.shiftLeft(159);
        for (BigInteger a : new BigInteger[]{BigInteger.ZERO, ONE, high, PRIME.subtract(ONE)}) {
            put(LEFT, 20, a);
            put(OUT, 24, BigInteger.ZERO);
            call(0x28e44, OUT, LEFT);
            expect(OUT, 24, a.shiftLeft(31).add(a));
            BigInteger b = PRIME.subtract(BigInteger.TWO);
            put(RIGHT, 20, b);
            callUntil(0x29018, 0x29034, OUT, LEFT, RIGHT, 20, FIELD + 0xb0);
            equal("stock reduction callback", reg("r3"), 0x28ea1);
            equal("reduction destination", reg("r0"), OUT);
            expect(reg("r1"), 40, a.multiply(b));
            resumeUntil(0x28ea0);
            resumeUntil(RETURN);
            expect(OUT, 20, a.multiply(b).mod(PRIME));
            call(0x29038, OUT, LEFT, FIELD);
            expect(OUT, 20, a.multiply(a).mod(PRIME));
        }
    }

    private static final BigInteger GX = new BigInteger("4a96b5688ef573284664698968c38bb913cbfc82", 16);
    private static final BigInteger GY = new BigInteger("23a628553168947d59dcc912042351377ac5fb32", 16);
    private static final BigInteger B = new BigInteger("1c97befc54bd7a8b65acf89f81d4d4adc565fa45", 16);

    private void pointArithmetic() throws Exception {
        expect(FIELD + 0x44, 20, GX);
        expect(FIELD + 0x58, 20, GY);
        expect(FIELD + 0x84, 20, B);
        BigInteger three = BigInteger.valueOf(3);
        for (BigInteger x : new BigInteger[]{BigInteger.ZERO, GX, PRIME.subtract(ONE)}) {
            put(LEFT, 20, x);
            call(0x2925c, OUT, LEFT, FIELD);
            expect(OUT, 20, x.pow(3).subtract(three.multiply(x)).add(B).mod(PRIME));
            expect(LEFT, 20, x);
        }

        // Affine tangent at G, calculated independently from the factory projective formulas.
        BigInteger slope = GX.pow(2).subtract(ONE).multiply(three)
            .multiply(GY.shiftLeft(1).modInverse(PRIME)).mod(PRIME);
        BigInteger doubleX = slope.pow(2).subtract(GX.shiftLeft(1)).mod(PRIME);
        BigInteger doubleY = slope.multiply(GX.subtract(doubleX)).subtract(GY).mod(PRIME);
        for (BigInteger z : new BigInteger[]{BigInteger.ZERO, ONE, three, PRIME.subtract(ONE)}) {
            put(LEFT, 20, GX);
            put(RIGHT, 20, GY);
            put(MOD, 20, z);
            call(0x293d8, LEFT, RIGHT, MOD, FIELD);
            BigInteger x = GX.multiply(z.pow(2)).mod(PRIME);
            BigInteger y = GY.multiply(z.pow(3)).mod(PRIME);
            expect(LEFT, 20, x);
            expect(RIGHT, 20, y);
            expect(MOD, 20, z);
            if (z.signum() == 0) {
                // Give the infinity branch nonzero X/Y so an accidental clear is visible.
                put(LEFT, 20, GX);
                put(RIGHT, 20, GY);
                call(0x29050, LEFT, RIGHT, MOD, FIELD);
                expect(LEFT, 20, GX);
                expect(RIGHT, 20, GY);
                expect(MOD, 20, z);
                continue;
            }
            int resultX = LEFT;
            if (z.equals(ONE)) {
                // Enter the actual caller at the descriptor load and run through its return site.
                int descriptor = call(0x29540);
                int frame = STACK - 0x300;
                resultX = frame + 0x168;
                put(resultX, 20, x);
                cpu.writeRegister("sp", frame);
                cpu.writeRegister("r9", descriptor);
                cpu.writeRegister("sl", RIGHT);
                cpu.writeRegister("fp", MOD);
                cpu.writeRegister("pc", 0x29888);
                resumeUntil(0x299d4);
                equal("descriptor doubling callback", reg("r5"), 0x29051);
                resumeUntil(0x29050);
                resumeUntil(0x2989a);
            } else {
                call(0x29050, LEFT, RIGHT, MOD, FIELD);
            }
            BigInteger newZ = y.multiply(z).mod(PRIME);
            expect(MOD, 20, newZ);
            expect(resultX, 20, doubleX.multiply(newZ.pow(2)).mod(PRIME));
            expect(RIGHT, 20, doubleY.multiply(newZ.pow(3)).mod(PRIME));
        }

        // G and 2G initially have the same Z=1. Compare both returned points with G and 3G.
        slope = doubleY.subtract(GY).multiply(doubleX.subtract(GX).modInverse(PRIME)).mod(PRIME);
        BigInteger tripleX = slope.pow(2).subtract(GX).subtract(doubleX).mod(PRIME);
        BigInteger tripleY = slope.multiply(GX.subtract(tripleX)).subtract(GY).mod(PRIME);
        put(LEFT, 20, GX);
        put(RIGHT, 20, GY);
        put(MOD, 20, doubleX);
        put(OUT, 20, doubleY);
        call(0x29434, LEFT, RIGHT, MOD, OUT, FIELD);
        BigInteger sharedZ = doubleX.subtract(GX).mod(PRIME);
        expect(LEFT, 20, GX.multiply(sharedZ.pow(2)).mod(PRIME));
        expect(RIGHT, 20, GY.multiply(sharedZ.pow(3)).mod(PRIME));
        expect(MOD, 20, tripleX.multiply(sharedZ.pow(2)).mod(PRIME));
        expect(OUT, 20, tripleY.multiply(sharedZ.pow(3)).mod(PRIME));
    }

    private void squareRootExponent() throws Exception {
        BigInteger exponent = PRIME.add(ONE).shiftRight(2);
        for (BigInteger input : new BigInteger[]{GY.pow(2).mod(PRIME), PRIME.subtract(ONE)}) {
            put(LEFT, 20, input);
            write(LEFT + 20, 1, 0xa5);
            // Stop on the stock loop edges to keep each emulator run within its instruction budget.
            callUntil(0x292d8, 0x2936a, LEFT, FIELD);
            for (int bit = exponent.bitLength() - 1; bit >= 0; bit--) {
                equal("exponent bit in p+1", reg("r7"), bit + 2);
                resumeUntil(0x29374);
                resumeUntil(bit == 0 ? RETURN : 0x2936a);
            }
            expect(LEFT, 20, input.modPow(exponent, PRIME));
            equal("byte after root", read(LEFT + 20, 1), 0xa5);
        }
    }

    private void importOrderInteger() throws Exception {
        int bits = read(FIELD + 2, 2);
        equal("order bits", bits, 161);
        BigInteger order = BigInteger.ZERO;
        for (int i = 20; i >= 0; i--)
            order = order.shiftLeft(8).add(BigInteger.valueOf(read(FIELD + 0x24 + i, 1)));
        for (int length : new int[]{0, 1, 20, 21, 24}) {
            for (int first : new int[]{0x31, 0xff}) {
                BigInteger prefix = BigInteger.ZERO;
                for (int i = 0; i < length; i++) {
                    int value = i == 0 ? first : (0xff - i);
                    write(LEFT + i, 1, value);
                    if (i < 21) prefix = prefix.shiftLeft(8).add(BigInteger.valueOf(value));
                }
                int shift = Math.max(0, 8 * Math.min(21, length) - bits);
                put(OUT, 21, BigInteger.valueOf(-1));
                write(OUT + 21, 1, 0xa5);
                call(0x28f50, OUT, LEFT, length, FIELD);
                expect(OUT, 21, prefix.shiftRight(shift).mod(order));
                equal("byte after imported integer", read(OUT + 21, 1), 0xa5);
            }
        }
    }

    private void signatureVerification() throws Exception {
        // Independent secp160r1 vector checked with OpenSSL pkeyutl.
        byte[] pub = java.util.HexFormat.of().parseHex(
                "02f997f33c5ed04c55d3edf8675d3e92e8f46686f083a323482993e9440e817e21cfb7737df8797b");
        byte[] digest = java.util.HexFormat.of().parseHex("7b76ff541ef363f2df13de1650bd48daa958bc59");
        int publicKey = BUFFER, hash = BUFFER + 48, signature = BUFFER + 80;
        cpu.writeMemory(toAddr(publicKey), pub);
        cpu.writeMemory(toAddr(hash), digest);
        cpu.writeMemory(toAddr(signature), digest);
        cpu.writeMemory(toAddr(signature + 20), digest);
        for (int expected : new int[]{1, 0}) {
            if (expected == 0) cpu.writeMemory(toAddr(hash), new byte[20]);
            // Both vectors reach the final comparison. Stop at each arithmetic call
            // so its instruction budget is independent of the preceding operations.
            callUntil(0x29548, 0x296b0, publicKey, hash, 20, signature, FIELD);
            for (int pc : new int[]{0x296c2, 0x296d2, 0x296e2, 0x2976e, 0x2977e,
                                    0x2978a, 0x29796, 0x297b0, 0x29956, 0x29962, RETURN})
                resumeUntil(pc);
            equal("signature verification result", reg("r0"), expected);
        }
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            integerByteArrays();
            modularArithmetic();
            fieldProducts();
            pointArithmetic();
            squareRootExponent();
            importOrderInteger();
            signatureVerification();
            println("PASS factory integer and modular arithmetic");
        } finally { cpu.dispose(); }
    }
}
