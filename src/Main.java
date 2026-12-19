import java.math.BigInteger;
import java.nio.file.*;
import javax.swing.SwingUtilities;

public class Main {
    static byte[] load(String text, boolean binary, int bits) {
        return binary ? Assembler.decode(text) : Assembler.assemble(text,bits);
    }

    static BigInteger address(String text, int addressBits) {
        String s=text.strip().toLowerCase(java.util.Locale.ROOT);
        BigInteger value=s.startsWith("0x") ? new BigInteger(s.substring(2),16) : new BigInteger(s);
        if (value.signum()<0 || value.bitLength()>addressBits)
            throw new IllegalArgumentException("Address outside configured range");
        return value;
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            SwingUtilities.invokeLater(() -> new Editor().show());
            return;
        }
        try {
            if (args[0].equals("extract128")) { Extract128.run(args); return; }
            if (args[0].equals("obj128") || args[0].equals("link128")) { Link128.run(args); return; }
            if (args[0].equals("word-run")) { WordImage.run(args); return; }
            if (args[0].equals("boot128")) { Boot128.run(args); return; }
            if (args[0].equals("ncc")) { NccCommand.run(args); return; }
            if (args[0].equals("benchmark")) { Benchmark.main(args); return; }
            int addressBits=0, busBits=64;
            String inspect="0";
            var positional=new java.util.ArrayList<String>();
            for (String arg : args) {
                if (arg.startsWith("--address-bits=")) addressBits=Integer.parseInt(arg.substring(15));
                else if (arg.startsWith("--bus-bits=")) busBits=Integer.parseInt(arg.substring(11));
                else if (arg.startsWith("--inspect=")) inspect=arg.substring(10);
                else positional.add(arg);
            }
            args=positional.toArray(String[]::new);
            if (args.length < 2 || args.length > (args[0].equals("run") ? 5 : 4) || !args[0].matches("run|assemble"))
                throw new IllegalArgumentException("Usage: run file [bits] [maxCycles] [gate|optimized|lookahead|native] [--address-bits=N] [--bus-bits=N] [--inspect=address] or assemble file output.vbin [bits]");
            boolean run = args[0].equals("run");
            int index = run ? 2 : 3;
            int bits = args.length > index ? Integer.parseInt(args[index]) : 64;
            byte[] data = load(Files.readString(Path.of(args[1])),args[1].endsWith(".vbin"),bits);
            String mode = args.length == 5 ? args[4].toUpperCase(java.util.Locale.ROOT) : "OPTIMIZED";
            boolean tree = mode.equals("LOOKAHEAD");
            Cpu cpu = new Cpu(bits,data,tree ? Engine.OPTIMIZED : Engine.valueOf(mode),tree,addressBits==0 ? bits : addressBits,busBits);
            if (!run) {
                if (args.length < 3) throw new IllegalArgumentException("Specify an output file");
                Files.writeString(Path.of(args[2]),Assembler.encode(data),StandardOpenOption.CREATE_NEW);
                return;
            }
            long limit = args.length >= 4 ? Long.parseLong(args[3]) : 1000000;
            BigInteger location=address(inspect,cpu.agu.bits);
            while (!cpu.halted && cpu.cycles < limit) cpu.step();
            System.out.println(cpu.dump(location));
            if (!cpu.halted) throw new IllegalStateException("Cycle limit reached");
        } catch (Exception e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }
}
