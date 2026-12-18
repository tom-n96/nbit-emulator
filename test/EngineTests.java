import java.math.BigInteger;
import java.util.Arrays;
import java.util.Random;

final class EngineTests {
    static Cpu[] machines(int bits, byte[] image) {
        return new Cpu[]{new Cpu(bits,image,Engine.GATE), new Cpu(bits,image,Engine.OPTIMIZED),
                new Cpu(bits,image,Engine.OPTIMIZED,true), new Cpu(bits,image,Engine.NATIVE)};
    }

    static void compareProgram(String source, int bits) {
        Cpu[] cpus = machines(bits,Assembler.assemble(source,bits));
        Cpu ref = cpus[0];
        while (!ref.halted) {
            if (ref.cycles > 2000) throw new AssertionError("Loop");
            for (Cpu cpu : cpus) cpu.step();
            for (Cpu cpu : cpus) {
                if (!Arrays.deepEquals(cpu.r,ref.r) || !cpu.memory.sameContents(ref.memory)
                        || cpu.cycles != ref.cycles || cpu.halted != ref.halted)
                    throw new AssertionError(cpu.alu.engine+" mismatch at cycle "+ref.cycles+" width "+bits);
            }
        }
    }

    static void run(String multiply) {
        Random random = new Random(74182);
        int count=0;
        for (int bits : new int[]{16,24,48,64,72,128,152,256,1024,4096,65528}) {
            Cpu[] cpus = machines(bits,new byte[]{5,85});
            BigInteger mask = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE);
            for (int trial=0; trial<12; trial++) {
                long[] x=cpus[0].r[4], y=cpus[0].r[5];
                for (int i=0; i<x.length; i++) {
                    x[i]=trial==0 ? -1L : trial==1 ? 0 : random.nextLong();
                    y[i]=trial<2 ? 0 : random.nextLong();
                }
                x[x.length-1] &= cpus[0].alu.mask;
                y[y.length-1] &= cpus[0].alu.mask;
                BigInteger a=cpus[0].register(4), b=cpus[0].register(5);
                for (int op=5; op<=15; op++) {
                    boolean cin=(trial&1)==0;
                    boolean carry=false;
                    for (Cpu cpu : cpus) {
                        boolean c=cpu.alu.apply(x,y,cpu.r[6],op,cin);
                        if (cpu==cpus[0]) carry=c;
                        if (carry!=c || !Arrays.equals(cpu.r[6],cpus[0].r[6]))
                            throw new AssertionError("Mismatch "+cpu.alu.engine+" bits "+bits+" op "+op);
                    }
                    if (op<=9) {
                        BigInteger sum=a.add(op>=7 ? b.xor(mask) : b).add(cin ? BigInteger.ONE : BigInteger.ZERO);
                        if (!sum.and(mask).equals(cpus[0].register(6)) || sum.testBit(bits)!=carry)
                            throw new AssertionError("Arithmetic reference mismatch");
                    }
                    count++;
                }
            }
        }
        for (int bits : new int[]{16,24,64,72,128,256,1024}) {
            compareProgram(multiply,bits);
            compareProgram("""
                    mov #-1,r4
                    mov #3,r5
                    add r4,r5
                    addc r5,r4
                    subc r5,r4
                    cmp r5,r4
                    bit r5,r4
                    bic r5,r4
                    bis r5,r4
                    xor r4,r5
                    and r4,r5
                    dadd r5,r4
                    push r4
                    pop r6
                    mov r6,&10
                    mov #10,r7
                    mov @r7+,r8
                    swpb r8
                    sxt r8
                    rrc r8
                    rra r8
                    call #routine
                    stop
                    routine: inc r8
                    ret
                    """,bits);
        }
        System.out.println(count+" cross-engine ALU comparisons and 14 lockstep programs passed");
    }
}
