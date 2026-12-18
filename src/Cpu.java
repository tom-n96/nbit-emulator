import java.math.BigInteger;
import java.util.Arrays;

public final class Cpu {
    static final int BASE = 46500, PREFIX = 0x0f00, STOP = 0x0555;
    final long[][] r;
    final WordAlu alu;
    private final Operand source, destination;
    private final long[] result;
    final AddressUnit agu;
    final PagedMemory memory;
    private final long[] offset;
    final int width;
    long cycles;
    boolean halted;
    Board128 board;

    static int bytes(int bits) {
        if (bits < 16 || bits > 65528 || bits % 8 != 0)
            throw new IllegalArgumentException("Use a multiple of 8 from 16 to 65528 bits");
        return bits / 8;
    }

    public Cpu(int bits, byte[] image) {
        this(bits,image,Engine.OPTIMIZED,false);
    }

    public Cpu(int bits, byte[] image, Engine engine) {
        this(bits,image,engine,false);
    }

    public Cpu(int bits, byte[] image, Engine engine, boolean lookahead) {
        this(bits,image,engine,lookahead,bits,64);
    }

    public Cpu(int bits, byte[] image, Engine engine, boolean lookahead, int addressBits, int busBits) {
        this(bits,image,engine,lookahead,addressBits,busBits,BigInteger.valueOf(BASE));
    }

    Cpu(int bits,byte[] image,Engine engine,boolean lookahead,int addressBits,int busBits,BigInteger origin) {
        width = bytes(bits);
        agu = new AddressUnit(bits,addressBits);
        memory = new PagedMemory(agu,busBits);
        alu = new WordAlu(bits,engine,lookahead);
        r = new long[16][alu.limbs];
        source = new Operand(alu.limbs);
        destination = new Operand(alu.limbs);
        result = new long[alu.limbs];
        offset = new long[alu.limbs];
        memory.image(image,origin);
        r[0][0] = 40000;
        for (int i=0;i<agu.limbs;i++) r[2][i]=origin.shiftRight(i*64).longValue();
    }

    public int allocatedPages() { return memory.count(); }

    public BigInteger read(int address, int size) {
        return read(BigInteger.valueOf(address),size);
    }

    public BigInteger read(BigInteger address, int size) {
        return memory.read(address,size);
    }

    // Convert only for the debugger and external callers.
    public BigInteger register(int index) {
        byte[] data = new byte[width];
        for (int i=0; i<width; i++) data[width-1-i] = getByte(r[index],i);
        return new BigInteger(1,data);
    }

    private static byte getByte(long[] a, int i) {
        return (byte)(a[i/8] >>> ((i%8)*8));
    }

    int fetch() {
        if (board==null) return memory.fetch(r[2]);
        int word=board.fetch(r[2]);
        agu.advance(r[2],2);
        return word;
    }

    private void transfer(long[] address,int size,long[] data,boolean write) {
        if (board==null) memory.transfer(address,size,data,write);
        else board.transfer(address,size,data,write);
    }

    private static final class Operand {
        int reg, size;
        boolean indirect;
        final long[] value, address;
        Operand(int limbs) {
            value = new long[limbs];
            address = new long[limbs];
        }
    }

    private void decode(Operand target, int reg, int mode, int size, boolean wide,boolean read) {
        target.reg = reg;
        target.size = size;
        target.indirect = mode != 0;
        if (mode == 0) {
            System.arraycopy(r[reg],0,target.value,0,alu.limbs);
            return;
        }
        int delta = 0;
        if (wide) {
            if (board==null) transfer(r[2],width,offset,false);
            else board.extension(r[2],offset);
            agu.advance(r[2],width);
        } else if (mode==1) {
            delta=fetch();
            if (reg==2) delta=(short)delta;
        }
        agu.copy(r[reg],target.address);
        if (wide) agu.add(target.address,offset);
        else if (delta!=0) agu.advance(target.address,delta);
        if (read) transfer(target.address,size,target.value,false);
        if (mode==3 && reg!=3) {
            agu.normalize(r[reg]);
            agu.advance(r[reg],size);
        }
    }

    private void write(Operand dst, long[] value) {
        if (dst.indirect) transfer(dst.address,dst.size,value,true);
        else if (dst.reg != 3) {
            System.arraycopy(value,0,r[dst.reg],0,alu.limbs);
            if (dst.reg==0 || dst.reg==2) agu.normalize(r[dst.reg]);
        }
    }

    boolean flag(int bit) { return (r[1][0] & (1L<<bit)) != 0; }
    private boolean negative(long[] a) { return (a[alu.limbs-1] & alu.sign) != 0; }

    void jump(int word) {
        boolean take = switch ((word >> 10) & 7) {
            case 0 -> !flag(1);
            case 1 -> flag(1);
            case 2 -> !flag(0);
            case 3 -> flag(0);
            case 4 -> flag(2);
            case 5 -> flag(2) == flag(8);
            case 6 -> flag(2) != flag(8);
            default -> true;
        };
        if (take) agu.advance(r[2],(word & 511) * ((word & 512) == 0 ? 1 : -1));
    }

    public void step() {
        if (halted) return;
        if (board!=null) board.step();
        else execute();
    }

    void execute() {
        int word = fetch();
        cycles++;
        if (board!=null && board.instruction(word)) return;
        if (word == STOP) { halted = true; return; }
        if ((word >>> 13) == 1) { jump(word); return; }
        int extensions = 0;
        if ((word & 0xfffc)==PREFIX && (word&3)!=0) {
            extensions = word & 3;
            word = fetch();
            if (word<0x1000 || (word>=0x2000 && word<0x4000))
                throw new IllegalArgumentException("Invalid wide instruction");
        }
        boolean single = word < 0x2000;
        if (single && (word < 0x1000 || word >= 0x1380))
            throw new IllegalArgumentException("Invalid opcode %04x before PC 0x%x".formatted(word,register(2)));
        int mode = word >> 4 & 3;
        int destMode = single ? 0 : word >> 7 & 1;
        if (((extensions&1)!=0 && mode!=1) || ((extensions&2)!=0 && destMode!=1))
            throw new IllegalArgumentException("Invalid wide operand");
        // Register-only instructions omit the length word. The ALU always runs full width.
        int size = (word & 64) != 0 ? 1 : (mode | destMode) == 0 ? width : fetch();
        if (size < 1 || size > width) throw new IllegalArgumentException("Invalid operand size before PC " + register(2));
        decode(source,single ? word & 15 : word >> 8 & 15,mode,size,(extensions&1)!=0,true);
        if (single) unary(word >> 7 & 7,source);
        else {
            decode(destination,word & 15,destMode,size,(extensions&2)!=0,(word>>>12)!=4);
            binary(word >>> 12,source.value,destination);
        }
    }

    private void push(long[] value) {
        agu.advance(r[0],-width);
        transfer(r[0],width,value,true);
    }

    private void unary(int op, Operand dst) {
        long[] a = dst.value;
        int last = alu.limbs-1;
        switch (op) {
            case 0, 2 -> {
                boolean high = op == 0 ? flag(0) : negative(a);
                r[1][0] = (r[1][0]&~1L) | (a[0]&1);
                for (int i=0; i<last; i++) result[i] = a[i]>>>1 | a[i+1]<<63;
                result[last] = a[last]>>>1 | (high ? alu.sign : 0);
            }
            case 1 -> {
                Arrays.fill(result,0);
                for (int i=0; i<dst.size; i++)
                    result[i/8] |= (getByte(a,dst.size-1-i)&255L)<<((i%8)*8);
            }
            case 3 -> {
                byte low = (byte)a[0];
                Arrays.fill(result,low < 0 ? -1L : 0);
                result[0] = low;
                result[last] &= alu.mask;
            }
            case 4 -> { push(a); return; }
            case 5 -> { push(r[2]); agu.copy(a,r[2]); return; }
            case 6 -> {
                for (int reg=1; reg<=2; reg++) {
                    transfer(r[0],width,r[reg],false);
                    if (reg==2) agu.normalize(r[reg]);
                    agu.advance(r[0],width);
                }
                return;
            }
            default -> throw new IllegalArgumentException("Invalid unary opcode");
        }
        write(dst,result);
    }

    private void binary(int op, long[] src, Operand dst) {
        long[] a = dst.value;
        if (op == 4) { write(dst,src); return; }
        boolean cin = switch (op) {
            case 6, 7, 10 -> flag(0);
            case 8, 9 -> true; // A + complement(B) + 1
            default -> false;
        };
        boolean carry = alu.apply(a,src,result,op,cin);
        if (op != 12 && op != 13) {
            boolean left = negative(a), right = negative(src), sign = negative(result);
            boolean overflow = switch (op) {
                case 5, 6 -> left == right && left != sign;
                case 7, 8, 9 -> left != right && left != sign;
                case 14 -> left && right;
                default -> false;
            };
            long any = 0;
            for (long part : result) any |= part;
            if (op >= 11) carry = any != 0;
            r[1][0] = (r[1][0]&~263L) | (carry ? 1 : 0) | (any == 0 ? 2 : 0)
                    | (sign ? 4 : 0) | (overflow ? 256 : 0);
        }
        if (op != 9 && op != 11) write(dst,result);
    }

    public String dump(int address) { return dump(BigInteger.valueOf(address)); }

    public String dump(BigInteger address) {
        StringBuilder out = new StringBuilder("Cycles " + cycles + (halted ? "   STOP" : "") + "\n");
        for (int i = 0; i < r.length; i++)
            out.append("R%-2d  0x%x%n".formatted(i, register(i)));
        BigInteger value = read(address,width);
        out.append("Pages allocated: ").append(allocatedPages()).append("\n");
        return out.append("Memory[%d]  0x%x (%d)".formatted(address,value,value)).toString();
    }
}
