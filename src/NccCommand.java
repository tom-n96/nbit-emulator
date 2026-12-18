import java.nio.file.*;
import java.util.Locale;

final class NccCommand {
    static void run(String[] args) throws Exception {
        if (args.length<2 || args[1].equals("--help")) {
            System.out.println("ncc program.c [--bits N] [-o file.vasm|file.vbin] [--run] [--limit N] [--engine optimized|gate|native|lookahead]");
            return;
        }
        int bits=64;
        long limit=1000000;
        String engine="optimized";
        Path output=null;
        boolean run=false;
        for (int i=2;i<args.length;i++) {
            String arg=args[i];
            if (arg.equals("--run")) { run=true; continue; }
            if (++i>=args.length) throw new IllegalArgumentException("Missing value for "+arg);
            switch (arg) {
                case "--bits" -> bits=Integer.parseInt(args[i]);
                case "--limit" -> limit=Long.parseLong(args[i]);
                case "--engine" -> engine=args[i].toLowerCase(Locale.ROOT);
                case "-o" -> output=Path.of(args[i]);
                default -> throw new IllegalArgumentException("Unknown option "+arg);
            }
        }
        String asm=Ncc.compile(Files.readString(Path.of(args[1])),bits);
        byte[] image=Assembler.assemble(asm,bits);
        boolean tree=engine.equals("lookahead");
        Cpu cpu=new Cpu(bits,image,tree ? Engine.OPTIMIZED : Engine.valueOf(engine.toUpperCase(Locale.ROOT)),tree);
        if (output!=null) {
            String content=output.toString().endsWith(".vbin") ? Assembler.encode(image) : asm;
            Files.writeString(output,content,StandardOpenOption.CREATE_NEW);
        } else if (!run) System.out.print(asm);
        if (run) {
            while (!cpu.halted && cpu.cycles<limit) cpu.step();
            if (!cpu.halted) throw new IllegalStateException("Cycle limit reached");
            System.out.println(cpu.dump(0));
            System.out.println("R4 (unsigned) = "+cpu.register(4));
        }
    }
}
