import java.math.BigInteger;
import java.nio.file.*;

/** Bare-metal loader for width-tagged, single-module nBit assembly. */
final class WordImage {
    static Cpu load(String assembly) {
        String header=assembly.lines().findFirst().orElse("");
        if (!header.matches("; nbit-word [0-9]+"))
            throw new IllegalArgumentException("Expected nbit-llc assembly with a word width");
        int bits=Integer.parseInt(header.substring(header.lastIndexOf(' ')+1));
        Cpu.bytes(bits);
        BigInteger base=BigInteger.ONE.shiftLeft(bits-1);
        BigInteger stack=base.add(base.shiftRight(1));
        byte[] image=Assembler.assemble(assembly,bits,base);
        if (BigInteger.valueOf(image.length).compareTo(stack.subtract(base))>=0)
            throw new IllegalArgumentException("Image reaches initial stack");
        Cpu cpu=new Cpu(bits,image,Engine.OPTIMIZED,false,bits,64,base);
        for (int i=0;i<cpu.r[0].length;i++) cpu.r[0][i]=stack.shiftRight(64*i).longValue();
        return cpu;
    }

    static void run(String[] args) throws Exception {
        if (args.length<2 || args.length>3) throw new IllegalArgumentException("word-run file.vasm [cycle-limit]");
        Cpu cpu=load(Files.readString(Path.of(args[1])));
        long limit=args.length==3 ? Long.parseLong(args[2]) : 1000000;
        while (!cpu.halted && cpu.cycles<limit) cpu.step();
        if (!cpu.halted) throw new IllegalStateException("Cycle limit reached");
        System.out.println(cpu.dump(0));
        System.out.println("R4 (unsigned) = "+cpu.register(4));
    }
}
