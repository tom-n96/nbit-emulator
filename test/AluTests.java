import java.math.BigInteger;
import java.util.Random;

final class AluTests {
    // Independent serial model of the original inverted logic units. The
    // production implementation uses parallel gates and expanded lookahead.
    static void checkSlice(int a, int b, int select, boolean cin, boolean logic) {
        boolean s3 = (select & 8) != 0, s2 = (select & 4) != 0;
        boolean s1 = (select & 2) != 0, s0 = (select & 1) != 0;
        boolean carry = cin, generate = false, propagate = true;
        int expected = 0;
        for (int i = 0; i < 4; i++) {
            boolean x = (a & (1 << i)) == 0, y = (b & (1 << i)) == 0;
            boolean p = !(x || (y && s0) || (s1 && !y));
            boolean g = !((!y && s2 && x) || (x && s3 && y));
            boolean beforeInversion = !(carry && !logic) ^ (p ^ g);
            if (!beforeInversion) expected |= 1 << i;
            carry = p || (g && carry);
            generate = p || (g && generate);
            propagate &= g;
        }
        var actual = Alu74181.slice(a,b,select,cin,logic);
        int packed = expected | (generate ? 16 : 0) | (propagate ? 32 : 0)
                | (expected != 0 ? 64 : 0) | (carry ? 128 : 0);
        if (WordAlu.lookup(a,b,select,cin,logic) != packed) throw new AssertionError("Lookup mismatch");
        if (actual.f() != expected || actual.carry() != carry || actual.generate() != generate
                || actual.propagate() != propagate || actual.comparator() != (expected != 0))
            throw new AssertionError("Slice A=%x B=%x S=%x C=%b M=%b".formatted(a,b,select,cin,logic));
    }

    static void checkWord(BigInteger a, BigInteger b, int bits, boolean cin, boolean sub) {
        BigInteger mask = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE);
        BigInteger expected = a.add(sub ? mask.xor(b) : b).add(cin ? BigInteger.ONE : BigInteger.ZERO);
        var result = Alu74181.execute(a,b,bits/8,sub ? Alu74181.SUB : Alu74181.ADD,cin,false);
        if (!expected.and(mask).equals(result.value()) || result.carry() != expected.testBit(bits))
            throw new AssertionError("Carry chain at " + bits + " bits");
    }

    static void run() {
        int slices = 0, words = 0;
        for (int input = 0; input < (1 << 14); input++) {
            checkSlice(input & 15, input >> 4 & 15, input >> 8 & 15,
                    (input & 4096) != 0, (input & 8192) != 0);
            slices++;
        }
        Random rng = new Random(74181);
        for (int bits : new int[]{16,24,32,64,128,256,1024,65528}) {
            BigInteger max = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE);
            checkWord(max,BigInteger.ZERO,bits,true,false);
            checkWord(BigInteger.ZERO,BigInteger.ZERO,bits,false,true);
            words += 2;
            for (int i = 0; i < 64; i++) {
                checkWord(new BigInteger(bits,rng),new BigInteger(bits,rng),bits,(i&1)!=0,(i&2)!=0);
                words++;
            }
        }
        System.out.println(slices + " slice cases and " + words + " carry chains passed");
    }
}
