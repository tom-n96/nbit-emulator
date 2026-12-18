import java.math.BigInteger;
import java.nio.file.*;
import java.util.Random;
import static java.math.BigInteger.*;

final class MemoryTests {
    static int checks;
    static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    static Cpu execute(String source,int bits,int ab,int bus,Engine engine) {
        byte[] image=Assembler.assemble(source,bits);
        Cpu cpu=new Cpu(bits,Assembler.decode(Assembler.encode(image)),engine,false,ab,bus);
        while (!cpu.halted && cpu.cycles<100) cpu.step();
        check(cpu.halted,"halt");
        return cpu;
    }

    static void run() throws Exception {
        BigInteger boundary=ONE.shiftLeft(64);
        String wide=Files.readString(Path.of("examples/wide.vasm"));
        BigInteger pattern=new BigInteger("112233445566778899aabbccddeeff00",16);
        for (Engine engine:Engine.values()) for (int bus:new int[]{8,24,64,256}) {
            Cpu cpu=execute(wide,128,128,bus,engine);
            check(cpu.register(4).equals(pattern),"wide source and destination");
            check(cpu.read(boundary.subtract(valueOf(8)),16).equals(pattern),"split transfer");
            check(cpu.read(boundary,8).equals(new BigInteger("99aabbccddeeff00",16)),"high half");
            check(cpu.allocatedPages()==4 && cpu.memory.wideCount()==2,"unsigned fast path");
            check(cpu.read(ONE.shiftLeft(127),32).equals(ZERO) && cpu.allocatedPages()==4,"zero fill");
        }
        Cpu cpu=execute("""
                mov #0x10000000000000000,r0
                mov #0xffffffffffffffff,r5
                mov.w #0x1234,1(r5)
                mov.w 0x10000000000000000(r3),r6
                mov.w -1(r5),r7
                mov.b @r5+,r8
                mov.w @r5+,r9
                push r6
                pop r10
                stop
                """,128,128,64,Engine.GATE);
        check(cpu.register(5).equals(boundary.add(TWO)) && cpu.register(9).intValue()==0x1234,"auto increment");
        check(cpu.register(0).equals(boundary) && cpu.register(10).intValue()==0x1234,"SP carry");
        // Place JMP +2, an invalid word and RET across a page boundary above 2^64.
        cpu=execute("""
                mov #0x10000000000020000,r0
                mov.w #0x3c02,&0x10000000000000fff
                mov.w #0x4032,&0x10000000000001003
                mov.w #16,&0x10000000000001005
                call #0x10000000000000fff
                mov #7,r5
                stop
                """,128,128,64,Engine.OPTIMIZED);
        check(cpu.register(5).intValue()==7 && cpu.register(0).equals(boundary.add(valueOf(131072))),"high fetch, jump, return");
        cpu=execute("mov.w #0x1234,&0xffff\nmov.b &0,r4\nstop",128,16,8,Engine.NATIVE);
        check(cpu.register(4).intValue()==0x34 && cpu.read(65535,2).intValue()==0x1234,"narrow bus wrap");
        cpu=execute("mov.b #5,&0x10000\nmov #0x10001,r5\nmov.b -1(r5),r4\nstop",24,24,64,Engine.GATE);
        check(cpu.register(4).intValue()==5,"signed displacement");
        cpu=execute("mov.b end,r4\nstop\nend: stop",128,128,64,Engine.OPTIMIZED);
        check(cpu.register(4).intValue()==5,"forward PC relative");
        for (int bits:new int[]{16,24,64,72,128,256,4096,65528}) {
            BigInteger max=ONE.shiftLeft(bits).subtract(ONE);
            String addr="0x"+max.toString(16);
            cpu=execute("mov.w #0xabcd,&"+addr+"\nmov.w &"+addr+",r4\nstop",bits,bits,64,Engine.OPTIMIZED);
            check(cpu.register(4).intValue()==0xabcd && cpu.read(0,1).intValue()==0xcd,"max wrap "+bits);
            check(cpu.read(max,2).intValue()==0xabcd,"debugger "+bits);
        }
        cpu=execute("stop\n"+"nop\n".repeat(6000),64,64,64,Engine.OPTIMIZED);
        check(cpu.allocatedPages()>16 && cpu.read(Cpu.BASE,2).intValue()==Cpu.STOP,"page table growth");
        Random random=new Random(4096);
        for (int bits:new int[]{16,32,64,72,128,256,4096}) {
            AddressUnit agu=new AddressUnit(bits,bits);
            long[] a=new long[agu.limbs];
            BigInteger mask=ONE.shiftLeft(bits).subtract(ONE);
            for (int i=0;i<100;i++) {
                BigInteger x=new BigInteger(bits,random);
                for (int j=0;j<a.length;j++) a[j]=x.shiftRight(64*j).longValue();
                int delta=random.nextInt(16385)-8192;
                agu.advance(a,delta);
                BigInteger expected=x.add(valueOf(delta)).and(mask);
                for (int j=0;j<a.length;j++) check(a[j]==expected.shiftRight(64*j).longValue(),"AGU");
            }
        }
        System.out.println(checks+" address and paging checks passed");
    }
}
