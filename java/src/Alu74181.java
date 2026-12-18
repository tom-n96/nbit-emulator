import java.math.BigInteger;

/** Gate equations from LogicUnits.cs with the emulator's external signal polarity. */
public final class Alu74181 {
    private Alu74181() {}

    public static final int ADD = 0x9, SUB = 0x6;
    public static final int OR = 0xb, XOR = 0x9, AND = 0xe, AND_NOT = 0xd;

    // After alu74181's output inversion, pin 4 is group generate and pin 5
    // is group propagate. The C# aluCpu loop inverts pin 7 again for chaining.
    public record Slice(int f, boolean generate, boolean propagate,
                        boolean comparator, boolean notCarryOut) {
        public boolean carry() { return !notCarryOut; }
    }

    public record Result(BigInteger value, boolean carry) {}

    private static boolean bit(int value, int index) {
        return (value & (1 << index)) != 0;
    }

    /**
     * One 4-bit device. Inputs and F use normal nibble order, bit 0 is LSB.
     * Select is S3..S0. carryIn is the original NotCn argument.
     */
    public static Slice slice(int a, int b, int select, boolean carryIn, boolean logic) {
        if (((a | b | select) & ~15) != 0) throw new IllegalArgumentException("Expected four-bit inputs");

        int pins = gates(a,b,select,carryIn,logic);
        return new Slice(pins & 15, bit(pins,4), bit(pins,5), bit(pins,6), !bit(pins,7));
    }

    // Packed as C, comparator, P, G, F3..F0. No per-slice object on the CPU path.
    static int gates(int a, int b, int select, boolean carryIn, boolean logic) {
        // Four parallel logicUnit74181 gates. The input buffers invert A and B.
        int x = ~a & 15, y = ~b & 15;
        int p = ~(x | (bit(select,0) ? y : 0) | (bit(select,1) ? ~y : 0)) & 15;
        int g = ~((bit(select,2) ? x & ~y : 0) | (bit(select,3) ? x & y : 0)) & 15;

        // Keep the original carryChain74181 p/g names. Here p produces
        // a carry and g passes one through. Expand each carry independently.
        boolean p0 = bit(p,0), p1 = bit(p,1), p2 = bit(p,2), p3 = bit(p,3);
        boolean g0 = bit(g,0), g1 = bit(g,1), g2 = bit(g,2), g3 = bit(g,3);
        boolean c1 = p0 | (g0 & carryIn);
        boolean c2 = p1 | (p0 & g1) | (carryIn & g0 & g1);
        boolean c3 = p2 | (p1 & g2) | (p0 & g1 & g2) | (carryIn & g0 & g1 & g2);
        boolean generate = p3 | (p2 & g3) | (p1 & g2 & g3) | (p0 & g1 & g2 & g3);
        boolean propagate = g0 & g1 & g2 & g3;
        // Output inversion cancels the NOR/NAND inversion at each F gate.
        // M disables the carry terms in F only, leaving group signals live.
        int carries = (carryIn ? 1 : 0) | (c1 ? 2 : 0) | (c2 ? 4 : 0) | (c3 ? 8 : 0);
        int f = p ^ g ^ (logic ? 0 : carries);
        return f | (generate ? 16 : 0) | (propagate ? 32 : 0) | (f != 0 ? 64 : 0)
                | ((generate | (propagate & carryIn)) ? 128 : 0);
    }

    public static Result execute(BigInteger a, BigInteger b, int bytes, int select,
                                 boolean carry, boolean logic) {
        return chain(a,b,bytes,select,carry,logic,false);
    }

    public static Result decimalAdd(BigInteger a, BigInteger b, int bytes, boolean carry) {
        return chain(a,b,bytes,ADD,carry,false,true);
    }

    private static Result chain(BigInteger a, BigInteger b, int bytes, int select,
                                boolean carry, boolean logic, boolean decimal) {
        if (bytes <= 0) throw new IllegalArgumentException("Empty ALU");
        byte[] left = a.toByteArray(), right = b.toByteArray(), out = new byte[bytes];
        for (int i = 0; i < bytes; i++) {
            int x = i < left.length ? left[left.length-1-i] : a.signum() < 0 ? -1 : 0;
            int y = i < right.length ? right[right.length-1-i] : b.signum() < 0 ? -1 : 0;
            for (int shift = 0; shift <= 4; shift += 4) {
                Slice s = slice((x >>> shift) & 15, (y >>> shift) & 15, select, carry, logic);
                carry = s.carry();
                int digit = s.f();
                // Packed BCD correction is external to the original chip.
                if (decimal && (carry || digit > 9)) {
                    digit = slice(digit, 6, ADD, false, false).f();
                    carry = true;
                }
                out[bytes-1-i] |= (byte)(digit << shift);
            }
        }
        return new Result(new BigInteger(1,out), carry);
    }
}
