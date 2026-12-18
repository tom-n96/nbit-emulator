import java.util.Arrays;

/** Unsigned address bus. All calculations are modulo 2^bits and preserve flags. */
final class AddressUnit {
    final int bits, limbs;
    final long mask;

    AddressUnit(int registerBits, int bits) {
        Cpu.bytes(bits);
        if (bits > registerBits) throw new IllegalArgumentException("Address width exceeds register width");
        this.bits = bits;
        limbs = (bits+63)/64;
        mask = -1L >>> ((64-bits)&63);
    }

    void normalize(long[] a) {
        a[limbs-1] &= mask;
        if (limbs < a.length) Arrays.fill(a,limbs,a.length,0);
    }

    void copy(long[] src, long[] dst) {
        System.arraycopy(src,0,dst,0,limbs);
        normalize(dst);
    }

    // Common PC, SP, auto-increment and short displacement path.
    void advance(long[] a, int delta) {
        long old = a[0], next = old+delta;
        a[0] = next;
        if (limbs == 1) {
            a[0] &= mask;
        } else if (delta < 0 ? Long.compareUnsigned(next,old)>0 : Long.compareUnsigned(next,old)<0) {
            long step = delta < 0 ? -1 : 1;
            for (int i=1; i<limbs; i++) {
                a[i] += step;
                if (a[i] != (step < 0 ? -1L : 0L)) break;
            }
            a[limbs-1] &= mask;
        }
    }

    void add(long[] base, long[] offset) {
        boolean carry = false;
        for (int i=0; i<limbs; i++) {
            long x=base[i], sum=x+offset[i];
            base[i]=sum+(carry ? 1 : 0);
            carry=Long.compareUnsigned(sum,x)<0 || (carry && base[i]==0);
        }
        normalize(base);
    }
}
