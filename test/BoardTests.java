import java.math.BigInteger;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import static java.math.BigInteger.*;

final class BoardTests {
    static int checks;
    static void check(boolean pass,String message) {
        if (!pass) throw new AssertionError(message);
        checks++;
    }
    static void finish(Board128 board) {
        while (!board.cpu.halted && board.cpu.cycles<20000) board.cpu.step();
        check(board.cpu.halted,"board failed to stop");
    }
    static void store(Board128 b, BigInteger address,BigInteger data) {
        b.cpu.memory.transfer(Board128.limbs(address),16,Board128.limbs(data),true);
    }
    static void paging() {
        // Physical handler records the first fault and returns to the instruction after it.
        String code="""
                mov #handler,r8
                mtsr vbr,r8
                mov #0x10000000000001000,r8
                mtsr ptbr,r8
                mov #0x10000000000010000,r8
                mtsr ksp,r8
                mov #5,r8
                mtsr status,r8
                mov r9,0(r10)
                syscall
                halt
                handler:
                mfsr cause,r4
                cmp #2,r4
                jnz service
                mfsr badaddr,r5
                mfsr epc,r6
                add #6,r6
                mtsr epc,r6
                iret
                service:
                mov r0,r7
                halt
                """;
        Board128 b=Boot128.build(code,false);
        BigInteger table=ONE.shiftLeft(64).add(valueOf(4096));
        BigInteger va=Boot128.BASE;
        BigInteger alias=ONE.shiftLeft(121).add(valueOf(0x4000));
        for (int shift=124;shift>=12;shift-=8) {
            int index=va.shiftRight(shift).intValue()&255;
            BigInteger next=table.add(valueOf(4096));
            store(b,table.add(valueOf(index*16L)),shift==12 ? alias.or(valueOf(27)) : next.or(ONE));
            table=next;
        }
        // User RX mapping points at a different physical address, also above 64 bits.
        for(int i=0;i<1024;i+=16)
            store(b,alias.add(valueOf(i)),b.cpu.read(va.add(valueOf(i)),16));
        b.cpu.r[9][0]=42;
        b.cpu.r[10]=Board128.limbs(va);
        BigInteger before=b.cpu.read(alias,16);
        finish(b);
        check(b.cpu.register(5).equals(va),"128-bit BADADDR");
        check(before.equals(b.cpu.read(alias,16)),"read-only mapping changed");
        check(b.cpu.register(4).equals(valueOf(5)),"syscall after page fault");
        check(b.cpu.register(7).equals(ONE.shiftLeft(64).add(valueOf(65536))),"supervisor SP");
        check(b.csr[Board128.USP].equals(Boot128.SP),"saved user SP");
        check(b.csr[Board128.EPC].bitLength()==128,"high exception PC");
    }

    static void run() throws Exception {
        Board128 b=Boot128.build(Files.readString(Path.of("examples/boot128.c")),true);
        finish(b);
        check(b.cpu.register(4).bitLength()==128,"C stack pointer truncated");
        check(new String(b.output(),StandardCharsets.US_ASCII).equals("OK\n"),"UART");
        b=Boot128.build(Files.readString(Path.of("examples/traps128.vasm")),false);
        finish(b);
        check(new String(b.output(),StandardCharsets.US_ASCII).equals("TS\n"),"timer and syscall");
        b=Boot128.build("""
            mov #0xffffffffffffffff0000000000000010,r4
            mov #17,r5
            mov #42,r6
            mov r5,0(r4)
            cas r4,r5,r6
            fence
            mov #99,r6
            cas r4,r5,r6
            halt
            """,false);
        finish(b);
        check(b.cpu.register(5).equals(valueOf(42)) && b.cpu.read(b.cpu.register(4),16).equals(valueOf(42)),"CAS");
        b=Boot128.build("""
            mov #irq,r4
            mtsr vbr,r4
            mov #2,r4
            mtsr status,r4
            halt
            irq: mov.b &0x10000000,r7
            iret
            """,false);
        b.receive((byte)65); finish(b);
        check(b.cpu.register(7).intValue()==65 && b.csr[Board128.CAUSE].intValue()==7,"UART interrupt");
        b=Boot128.build("""
            unsigned long main(void) {
                unsigned long *p=(unsigned long *)0x10000000000000ff8;
                *p=42;
                *(p+1)=43;
                return *p+*(p+1);
            }
            """,true);
        finish(b);
        check(b.cpu.register(4).intValue()==85,"cross-page pointer arithmetic");
        b=Boot128.build(Files.readString(Path.of("examples/user128.vasm")),false);
        finish(b);
        check(new String(b.output(),StandardCharsets.US_ASCII).equals("PS\n"),"guest page tables");
        check(b.cpu.register(6).equals(Boot128.BASE),"guest fault address");
        paging();
        System.out.println(checks+" native128 platform checks passed");
    }
}
