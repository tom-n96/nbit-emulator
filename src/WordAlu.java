/** Fixed-width ALU. Little-endian limbs, with zero padding in the last limb.
 * Output may alias either input. All workspaces belong to this CPU. */
final class WordAlu {
    private static final byte[] PINS = new byte[16384];
    static {
        for (int i=0; i<PINS.length; i++)
            PINS[i] = (byte)Alu74181.gates(i&15, (i>>>4)&15, (i>>>8)&15,
                    (i&4096)!=0, (i&8192)!=0);
    }

    final int bits, limbs;
    final long mask, sign;
    final Engine engine;
    final Lookahead tree;

    WordAlu(int bits, Engine engine, boolean lookahead) {
        this.bits = bits;
        this.engine = engine;
        limbs = (bits+63)/64;
        mask = -1L >>> ((64-bits) & 63);
        sign = 1L << ((bits-1)&63);
        tree = engine == Engine.OPTIMIZED && lookahead ? new Lookahead(bits/4) : null;
    }

    static int lookup(int a, int b, int select, boolean cin, boolean logic) {
        return PINS[a | b<<4 | select<<8 | (cin ? 4096 : 0) | (logic ? 8192 : 0)] & 255;
    }

    // Return arithmetic carry. The CPU derives logical flags from F.
    boolean apply(long[] a, long[] b, long[] out, int op, boolean carry) {
        boolean logic = op >= 11;
        boolean sub = op >= 7 && op <= 9;
        if (engine == Engine.NATIVE && op != 10)
            return direct(a,b,out,op,carry,sub);
        int select = switch (op) {
            case 5,6,10,14 -> 9;
            case 7,8,9 -> 6;
            case 11,15 -> 14;
            case 12 -> 13;
            case 13 -> 11;
            default -> throw new IllegalArgumentException("Invalid ALU opcode");
        };
        if (tree != null && !logic && op != 10) return tree.add(a,b,out,select,carry);
        for (int i=0; i<limbs; i++) {
            long x = a[i], y = b[i], z = 0;
            int end = Math.min(64,bits-64*i);
            for (int shift=0; shift<end; shift+=4) {
                int u = (int)(x>>>shift)&15, v = (int)(y>>>shift)&15;
                int pins = switch (engine) {
                    case GATE -> Alu74181.gates(u,v,select,carry,logic);
                    case OPTIMIZED -> lookup(u,v,select,carry,logic);
                    case NATIVE -> u+v+(carry ? 1 : 0); // BCD only
                };
                int digit = pins & 15;
                carry = engine == Engine.NATIVE ? pins > 15 : pins >= 128;
                if (op == 10 && (carry || digit > 9)) {
                    digit = switch (engine) {
                        case GATE -> Alu74181.gates(digit,6,9,false,false);
                        case OPTIMIZED -> lookup(digit,6,9,false,false);
                        case NATIVE -> digit+6;
                    } & 15;
                    carry = true;
                }
                z |= (long)digit<<shift;
            }
            out[i] = z;
        }
        return !logic && carry;
    }

    private boolean direct(long[] a, long[] b, long[] out, int op, boolean carry, boolean sub) {
        for (int i=0; i<limbs; i++) {
            long x = a[i], y = b[i];
            if (op >= 11) {
                out[i] = switch (op) {
                    case 12 -> x & ~y;
                    case 13 -> x | y;
                    case 14 -> x ^ y;
                    default -> x & y;
                };
                continue;
            }
            long limit = i == limbs-1 ? mask : -1L;
            if (sub) y ^= limit;
            long sum = x+y;
            long z = sum + (carry ? 1 : 0);
            carry = limit != -1L ? (z & ~limit) != 0 :
                    Long.compareUnsigned(sum,x)<0 || (carry && z==0);
            out[i] = z & limit;
        }
        return op < 11 && carry;
    }

    /** Four-way 74182-style hierarchy. Unused leaves propagate without generating. */
    private static final class Lookahead {
        // Index: four two-bit (G,P) pairs and carry-in. Output: C0..C3, G, P.
        static final byte[] GROUP = new byte[512];
        static {
            for (int i=0; i<512; i++) {
                int g0=i&1, g1=i>>2&1, g2=i>>4&1, g3=i>>6&1;
                int p0=i>>1&1, p1=i>>3&1, p2=i>>5&1, p3=i>>7&1;
                int c=i>>8;
                int c1=g0 | p0&c;
                int c2=g1 | p1&g0 | p1&p0&c;
                int c3=g2 | p2&g1 | p2&p1&g0 | p2&p1&p0&c;
                int g=g3 | p3&g2 | p3&p2&g1 | p3&p2&p1&g0;
                int p=p3&p2&p1&p0;
                GROUP[i]=(byte)(c | c1<<1 | c2<<2 | c3<<3 | g<<4 | p<<5);
            }
        }
        final int slices;
        final byte[][] pairs, inputs;

        Lookahead(int slices) {
            this.slices = slices;
            int depth=1;
            for (int n=slices; n>4; n=(n+3)/4) depth++;
            pairs = new byte[depth][];
            inputs = new byte[depth][];
            int n=slices;
            for (int level=0; level<depth; level++) {
                pairs[level]=new byte[(n+3)&~3];
                java.util.Arrays.fill(pairs[level],(byte)2);
                inputs[level]=new byte[n];
                n=(n+3)/4;
            }
        }

        boolean add(long[] a, long[] b, long[] out, int select, boolean carry) {
            for (int i=0; i<slices; i++) {
                int shift=(i&15)*4;
                int x=(int)(a[i>>4]>>>shift)&15, y=(int)(b[i>>4]>>>shift)&15;
                pairs[0][i]=(byte)(lookup(x,y,select,false,false)>>4&3);
            }
            boolean cout = resolve(0,carry);
            for (int i=0; i<out.length; i++) {
                long x=a[i], y=b[i], z=0;
                for (int j=0; j<16 && i*16+j<slices; j++) {
                    int shift=j*4;
                    int f=lookup((int)(x>>>shift)&15,(int)(y>>>shift)&15,select,inputs[0][i*16+j]!=0,false);
                    z |= (long)(f&15)<<shift;
                }
                out[i]=z;
            }
            return cout;
        }

        int group(byte[] p, int i) {
            return p[i] | p[i+1]<<2 | p[i+2]<<4 | p[i+3]<<6;
        }

        // Ascend with group signals, descend with independently resolved inputs.
        boolean resolve(int level, boolean cin) {
            byte[] p=pairs[level], in=inputs[level];
            boolean root=level==pairs.length-1;
            boolean cout;
            if (root) {
                int gp=GROUP[group(p,0)];
                cout=(gp&16)!=0 || (cin && (gp&32)!=0);
            } else {
                for (int i=0; i<p.length; i+=4)
                    pairs[level+1][i/4]=(byte)(GROUP[group(p,i)]>>4);
                cout=resolve(level+1,cin);
            }
            for (int i=0; i<p.length; i+=4) {
                int c=root ? (cin ? 1 : 0) : inputs[level+1][i/4];
                int value=GROUP[group(p,i) | c<<8];
                for (int j=0; j<4 && i+j<in.length; j++) in[i+j]=(byte)(value>>j&1);
            }
            return cout;
        }
    }
}
