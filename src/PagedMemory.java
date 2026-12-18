import java.math.BigInteger;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** CPU-local, single-threaded sparse storage. Page keys contain aligned byte addresses. */
final class PagedMemory {
    static final int PAGE = 4096, MASK = PAGE-1;
    final AddressUnit agu;
    final int busBytes;
    private final long[] cursor;
    private final Map<Key,byte[]> wide = new HashMap<>();
    private final Key probe;

    // Unboxed map for every unsigned 64-bit address, including bit 63.
    private long[] keys = new long[16];
    private byte[][] pages = new byte[16][];
    private int used;
    private long recent = -1; // page numbers have at most 52 bits
    private byte[] cached;

    private static final class Key {
        final long[] value;
        Key(long[] value) { this.value=value; }
        public int hashCode() { return Arrays.hashCode(value); }
        public boolean equals(Object o) { return o instanceof Key k && Arrays.equals(value,k.value); }
    }

    PagedMemory(AddressUnit agu, int busBits) {
        this.agu=agu;
        if (busBits<8 || busBits>65528 || busBits%8!=0)
            throw new IllegalArgumentException("Bus width must be a multiple of eight from 8 to 65528");
        busBytes=busBits/8;
        cursor=new long[agu.limbs];
        probe=new Key(new long[agu.limbs]);
    }

    int count() { return used+wide.size(); }
    int wideCount() { return wide.size(); }

    private int slot(long key) {
        long mixed = key * 0x9e3779b97f4a7c15L;
        int i = (int)(mixed ^ (mixed>>>32)) & (pages.length-1);
        while (pages[i]!=null && keys[i]!=key) i=(i+1)&(pages.length-1);
        return i;
    }

    private void grow() {
        long[] oldKeys=keys;
        byte[][] old=pages;
        keys=new long[old.length*2];
        pages=new byte[keys.length][];
        for (int i=0; i<old.length; i++) if (old[i]!=null) {
            int j=slot(oldKeys[i]);
            keys[j]=oldKeys[i];
            pages[j]=old[i];
        }
    }

    private byte[] page(long[] address, boolean create) {
        for (int i=1; i<agu.limbs; i++) if (address[i]!=0) {
            System.arraycopy(address,0,probe.value,0,agu.limbs);
            probe.value[0] &= ~((long)MASK);
            byte[] data=wide.get(probe);
            if (data==null && create) {
                data=new byte[PAGE];
                wide.put(new Key(probe.value.clone()),data);
            }
            return data;
        }
        long key=address[0]>>>12;
        if (key==recent) return cached;
        int i=slot(key);
        if (pages[i]==null) {
            if (!create) return null;
            if (used>=pages.length/2) { grow(); i=slot(key); }
            keys[i]=key;
            pages[i]=new byte[PAGE];
            used++;
        }
        recent=key;
        return cached=pages[i];
    }

    void image(byte[] data, BigInteger base) {
        if (data.length==0 || base.add(BigInteger.valueOf(data.length-1)).bitLength()>agu.bits)
            throw new IllegalArgumentException("Empty image or image exceeds address space");
        Arrays.fill(cursor,0);
        for (int i=0;i<cursor.length;i++) cursor[i]=base.shiftRight(i*64).longValue();
        for (int pos=0; pos<data.length;) {
            int offset=(int)cursor[0]&MASK;
            int n=Math.min(data.length-pos,PAGE-offset);
            System.arraycopy(data,pos,page(cursor,true),offset,n);
            pos+=n;
            agu.advance(cursor,n);
        }
    }

    int fetch(long[] pc) {
        int offset=(int)pc[0]&MASK;
        byte[] data=page(pc,false);
        int high=data==null ? 0 : (data[offset]&255)<<8;
        if (offset==MASK || busBytes==1) {
            agu.advance(pc,1);
            data=page(pc,false);
            int low=data==null ? 0 : data[(int)pc[0]&MASK]&255;
            agu.advance(pc,1);
            return high|low;
        }
        agu.advance(pc,2);
        return high | (data==null ? 0 : data[offset+1]&255);
    }

    void transfer(long[] address, int size, long[] value, boolean write) {
        agu.copy(address,cursor);
        if (!write) Arrays.fill(value,0);
        for (int remaining=size; remaining>0;) {
            int offset=(int)cursor[0]&MASK;
            int n=Math.min(remaining,Math.min(PAGE-offset,busBytes));
            byte[] data=page(cursor,write);
            if (data!=null) for (int j=0; j<n; j++) {
                int i=remaining-1-j, shift=(i&7)*8;
                if (write) data[offset+j]=(byte)(value[i/8]>>>shift);
                else value[i/8] |= (data[offset+j]&255L)<<shift;
            }
            remaining-=n;
            if (remaining>0) agu.advance(cursor,n);
        }
    }

    BigInteger read(BigInteger address, int size) {
        if (address.signum()<0 || address.bitLength()>agu.bits || size<1)
            throw new IllegalArgumentException("Invalid address or read size");
        Arrays.fill(cursor,0);
        byte[] a=address.toByteArray(), out=new byte[size];
        for (int i=0; i<Math.min(a.length,agu.bits/8); i++)
            cursor[i/8] |= (a[a.length-1-i]&255L)<<((i&7)*8);
        for (int pos=0; pos<size;) {
            int offset=(int)cursor[0]&MASK;
            int n=Math.min(size-pos,PAGE-offset);
            byte[] data=page(cursor,false);
            if (data!=null) System.arraycopy(data,offset,out,pos,n);
            pos+=n;
            agu.advance(cursor,n);
        }
        return new BigInteger(1,out);
    }

    boolean sameContents(PagedMemory other) {
        if (used!=other.used || wide.size()!=other.wide.size()) return false;
        for (int i=0;i<pages.length;i++) if (pages[i]!=null &&
                !Arrays.equals(pages[i],other.pages[other.slot(keys[i])])) return false;
        for (var entry:wide.entrySet())
            if (!Arrays.equals(entry.getValue(),other.wide.get(entry.getKey()))) return false;
        return true;
    }
}
