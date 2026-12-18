import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.*;
import static java.math.BigInteger.*;

/** Experimental single-core 128-bit platform. Legacy CPUs do not instantiate it. */
public final class Board128 {
    static final BigInteger MASK=ONE.shiftLeft(128).subtract(ONE);
    static final BigInteger PAGE=MASK.shiftRight(12).shiftLeft(12);
    static final BigInteger UART=valueOf(0x10000000);
    static final List<String> CSR=List.of("STATUS","VBR","EPC","CAUSE","BADADDR","TIMER","TIMECMP","PTBR","KSP","SAVED","USP","IRQ");
    static final List<String> SIMPLE=List.of("SYSCALL","IRET","HALT","WFI","FENCE");
    static final int STATUS=0,VBR=1,EPC=2,CAUSE=3,BAD=4,TIMER=5,CMP=6,PTBR=7,KSP=8,SAVED=9,USP=10,IRQ=11;
    static final int USER=1,IE=2,MMU=4;
    final BigInteger[] csr=new BigInteger[CSR.size()];
    public final Cpu cpu;
    final long[][] snapshot=new long[16][2];
    final ByteArrayOutputStream serial=new ByteArrayOutputStream();
    final ArrayDeque<Integer> input=new ArrayDeque<>();
    boolean waiting,handling;

    static boolean assemble(String name,String args,ByteArrayOutputStream out) {
        int op=SIMPLE.indexOf(name);
        if (op>=0) {
            if (!args.isEmpty()) throw new IllegalArgumentException("Unexpected system operands");
            out.write(8); out.write(op); return true;
        }
        if (name.equals("CAS")) {
            String[] fields=args.split(",",-1);
            if (fields.length!=3) throw new IllegalArgumentException("CAS address,expected,new");
            out.write(11); out.write(reg(fields[0])); out.write(reg(fields[1])); out.write(reg(fields[2]));
            return true;
        }
        if (!name.equals("MFSR") && !name.equals("MTSR")) return false;
        String[] fields=args.split(",",-1);
        if (fields.length!=2 || !CSR.contains(fields[0])) throw new IllegalArgumentException("Expected CSR,Rn");
        out.write(name.equals("MFSR") ? 9 : 10);
        out.write(CSR.indexOf(fields[0])*16+reg(fields[1]));
        return true;
    }

    private static int reg(String s) {
        if (!s.matches("R([4-9]|1[0-5])")) throw new IllegalArgumentException("Expected R4..R15");
        return Integer.parseInt(s.substring(1));
    }

    static BigInteger number(long[] a) {
        return valueOf(a[1]).shiftLeft(64).or(valueOf(a[0]).and(MASK.shiftRight(64))).and(MASK);
    }
    static long[] limbs(BigInteger n) { return new long[]{n.longValue(),n.shiftRight(64).longValue()}; }
    private void set(int reg,BigInteger n) { cpu.r[reg]=limbs(n); }

    public Board128(byte[] image,BigInteger entry,BigInteger stack) {
        if (entry.signum()<0 || entry.add(valueOf(image.length-1)).bitLength()>128 ||
                stack.signum()<0 || stack.bitLength()>128) throw new IllegalArgumentException("Invalid boot address");
        cpu=new Cpu(128,image,Engine.OPTIMIZED,false,128,64,entry);
        cpu.board=this;
        Arrays.fill(csr,ZERO);
        csr[KSP]=stack;
        set(2,entry); set(0,stack);
    }

    public void receive(byte b) { input.add(b&255); csr[IRQ]=ONE; }
    public byte[] output() { return serial.toByteArray(); }

    private static final class Fault extends RuntimeException {
        private static final long serialVersionUID=1L;
        final int cause;
        final BigInteger address;
        Fault(int cause,BigInteger address) { this.cause=cause; this.address=address; }
    }

    // Fifteen radix-256 levels. Each 4 KiB table contains 256 big-endian
    // 128-bit descriptors. Only four index bits are needed at the root.
    private BigInteger translate(BigInteger va,int access) {
        boolean user=csr[STATUS].testBit(0);
        if (!csr[STATUS].testBit(2)) {
            if (user) throw new Fault(access,va);
            return va;
        }
        BigInteger table=csr[PTBR].and(PAGE);
        for (int shift=124;shift>=12;shift-=8) {
            int index=va.shiftRight(shift).intValue()&255;
            BigInteger pte=cpu.read(table.add(valueOf(16L*index)),16);
            if (!pte.testBit(0) || (shift==12 && (!pte.testBit(access) || (user && !pte.testBit(4)))))
                throw new Fault(access,va);
            table=pte.and(PAGE);
        }
        return table.or(valueOf(va.intValue()&4095));
    }

    private BigInteger access(BigInteger va,int size,int kind,BigInteger value) {
        int first=Math.min(size,4096-(va.intValue()&4095));
        BigInteger pa=translate(va,kind);
        BigInteger second=first==size ? null : translate(va.add(valueOf(first)).and(MASK),kind);
        if (second==null) return physical(pa,size,kind,value);
        int low=(size-first)*8;
        return physical(pa,first,kind,value.shiftRight(low)).shiftLeft(low)
                .or(physical(second,size-first,kind,value));
    }

    private BigInteger physical(BigInteger pa,int size,int kind,BigInteger value) {
        if (pa.equals(UART) && size==1) {
            if (kind==2) serial.write(value.intValue());
            else if (kind==1 && !input.isEmpty()) {
                int b=input.remove();
                if (input.isEmpty()) csr[IRQ]=ZERO;
                return valueOf(b);
            }
            return ZERO;
        }
        if (kind!=2) return cpu.read(pa,size);
        cpu.memory.transfer(limbs(pa),size,limbs(value),true);
        return ZERO;
    }

    void extension(long[] pc,long[] data) {
        BigInteger v=access(number(pc),16,3,ZERO);
        data[0]=v.longValue(); data[1]=v.shiftRight(64).longValue();
    }

    int fetch(long[] pc) { return access(number(pc),2,3,ZERO).intValue(); }
    void transfer(long[] addr,int size,long[] data,boolean write) {
        BigInteger v=access(number(addr),size,write ? 2 : 1,write ? number(data) : ZERO);
        if (!write) { data[0]=v.longValue(); data[1]=v.shiftRight(64).longValue(); }
    }

    private void trap(int cause,BigInteger pc,BigInteger bad) {
        if (handling || csr[VBR].signum()==0)
            throw new IllegalStateException("Unhandled trap "+cause+" at 0x"+pc.toString(16)+" address 0x"+bad.toString(16));
        handling=true; waiting=false;
        csr[SAVED]=csr[STATUS]; csr[EPC]=pc; csr[CAUSE]=valueOf(cause); csr[BAD]=bad;
        if (csr[STATUS].testBit(0)) { csr[USP]=cpu.register(0); set(0,csr[KSP]); }
        csr[STATUS]=ZERO; // physical supervisor vector with interrupts masked
        set(2,csr[VBR]);
    }

    void step() {
        csr[TIMER]=csr[TIMER].add(ONE).and(MASK);
        if (csr[STATUS].testBit(1) && (csr[IRQ].signum()!=0 ||
                (csr[CMP].signum()!=0 && csr[TIMER].compareTo(csr[CMP])>=0))) {
            cpu.cycles++;
            trap(csr[IRQ].signum()!=0 ? 7 : 6,cpu.register(2),ZERO); return;
        }
        if (waiting) { cpu.cycles++; return; }
        for (int i=0;i<16;i++) System.arraycopy(cpu.r[i],0,snapshot[i],0,2);
        long tick=cpu.cycles;
        try { cpu.execute(); }
        catch (Fault | IllegalArgumentException ex) {
            cpu.cycles=tick+1;
            for (int i=0;i<16;i++) System.arraycopy(snapshot[i],0,cpu.r[i],0,2);
            Fault f=ex instanceof Fault fault ? fault : new Fault(4,cpu.register(2));
            trap(f.cause,cpu.register(2),f.address);
        }
    }

    boolean instruction(int word) {
        if (word==0x800) { trap(5,cpu.register(2),ZERO); return true; }
        if (word==0x804) { java.lang.invoke.VarHandle.fullFence(); return true; }
        if ((word&0xfff0)==0xb00) {
            int addr=word&15, args=cpu.fetch(), expected=args>>>8, update=args&255;
            if (addr<4 || expected<4 || expected>15 || update<4 || update>15)
                throw new Fault(4,ZERO);
            BigInteger va=cpu.register(addr);
            if ((va.intValue()&15)!=0) throw new Fault(2,va);
            translate(va,2);
            BigInteger old=access(va,16,1,ZERO);
            if (old.equals(cpu.register(expected))) access(va,16,2,cpu.register(update));
            set(expected,old);
            return true;
        }
        if (word!=Cpu.STOP && (word<0x800 || word>=0xb00)) return false;
        if (csr[STATUS].testBit(0)) throw new Fault(4,ZERO);
        if (word==0x801) {
            if (!handling) throw new Fault(4,ZERO);
            csr[STATUS]=csr[SAVED];
            if (csr[STATUS].testBit(0)) { csr[KSP]=cpu.register(0); set(0,csr[USP]); }
            set(2,csr[EPC]); handling=false;
        } else if (word==0x802 || word==Cpu.STOP) cpu.halted=true;
        else if (word==0x803) waiting=true;
        else if ((word>>>8)==9 || (word>>>8)==10) {
            int id=(word>>>4)&15, r=word&15;
            if (id>=csr.length || r<4) throw new Fault(4,ZERO);
            if ((word>>>8)==9) set(r,csr[id]);
            else csr[id]=cpu.register(r);
        } else throw new Fault(4,ZERO);
        return true;
    }
}
