import java.math.BigInteger;
import java.nio.file.*;

public final class Boot128 {
    static final BigInteger BASE=new BigInteger("80000000000000000000000000100000",16);
    static final BigInteger SP=BASE.add(BigInteger.valueOf(0x1000000));
    static Board128 build(String source,boolean c) {
        String asm=c ? Ncc.compile128(source) : source;
        return new Board128(Assembler.assemble(asm,128,BASE),BASE,SP);
    }
    static void run(String[] args) throws Exception {
        if (args.length<2) throw new IllegalArgumentException("boot128 file.c|file.vasm [cycle-limit]");
        Board128 board=args[1].endsWith(".nimg") ? Link128.load(Path.of(args[1])) : build(Files.readString(Path.of(args[1])),args[1].endsWith(".c"));
        long limit=args.length>2 ? Long.parseLong(args[2]) : 1000000;
        while (!board.cpu.halted && board.cpu.cycles<limit) board.cpu.step();
        System.out.write(board.output());
        System.out.println(board.cpu.dump(0));
        System.out.println("R4 (unsigned) = "+board.cpu.register(4));
        if (!board.cpu.halted) throw new IllegalStateException("Cycle limit reached");
    }
}
