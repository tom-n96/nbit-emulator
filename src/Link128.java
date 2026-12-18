import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Big-endian native128 object files and statically linked boot images. */
public final class Link128 {
    static final int IMAGE=0x4e494d01;
    static final int LIMIT=64<<20;
    record Ref(int offset,String symbol,boolean relative) {}
    static String symbol(String name) {
        return "C_"+HexFormat.of().withUpperCase().formatHex(name.getBytes(StandardCharsets.UTF_8));
    }
    static final class Unit {
        byte[] code;
        final Map<String,Integer> labels=new TreeMap<>();
        final Set<String> exports=new TreeSet<>();
        final List<Ref> refs=new ArrayList<>();
        void validate() throws IOException {
            if (!labels.keySet().containsAll(exports)) throw new IOException("Undefined export");
            for (int pos:labels.values()) if (pos<0 || pos>code.length) throw new IOException("Invalid symbol");
            for (Ref ref:refs) if (ref.offset<0 || ref.offset>code.length-16) throw new IOException("Invalid relocation");
        }
        void write(Path path) throws IOException {
            Elf128.write(this,path);
        }
    }
    private static DataOutputStream output(Path file) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)));
    }
    private static int count(DataInputStream in,int max) throws IOException {
        int n=in.readInt();
        if (n<0 || n>max) throw new IOException("Invalid record length");
        return n;
    }
    static Unit read(Path file) throws IOException {
        return Elf128.read(file);
    }
    static void put(byte[] data,int pos,BigInteger n) {
        for (int i=15;i>=0;i--) { data[pos+i]=n.byteValue(); n=n.shiftRight(8); }
    }
    record Image(byte[] data,int entry) {
        void write(Path file) throws IOException {
            try (DataOutputStream out=output(file)) {
                out.writeInt(IMAGE);
                byte[] addresses=new byte[48];
                put(addresses,0,Boot128.BASE);
                put(addresses,16,Boot128.BASE.add(BigInteger.valueOf(entry)));
                put(addresses,32,Boot128.SP);
                out.write(addresses);
                out.writeInt(data.length);
                out.write(data);
            }
        }
    }
    static Board128 load(Path path) throws IOException {
        try (DataInputStream in=new DataInputStream(Files.newInputStream(path))) {
            if (in.readInt()!=IMAGE) throw new IOException("Expected native128 image");
            byte[] h=new byte[48]; in.readFully(h);
            BigInteger base=new BigInteger(1,h,0,16), pc=new BigInteger(1,h,16,16), sp=new BigInteger(1,h,32,16);
            byte[] data=new byte[count(in,LIMIT)]; in.readFully(data);
            if (in.read()!=-1 || pc.compareTo(base)<0 || pc.subtract(base).compareTo(BigInteger.valueOf(data.length))>=0)
                throw new IOException("Bad image or entry point");
            Board128 board=new Board128(data,base,sp);
            board.cpu.r[2]=Board128.limbs(pc);
            return board;
        }
    }
    static Image link(List<Unit> units) throws IOException {
        Map<String,Integer> globals=new TreeMap<>();
        int size=0;
        for (Unit unit:units) {
            unit.validate();
            for (String label:unit.exports)
                if (globals.put(label,size+unit.labels.get(label))!=null) throw new IOException("Duplicate export "+label);
            size=Math.addExact(size,unit.code.length);
            if (size>LIMIT || size>=Boot128.SP.subtract(Boot128.BASE).intValueExact())
                throw new IOException("Image reaches boot stack");
        }
        if (!globals.containsKey("_START") || globals.get("_START")>=size) throw new IOException("Missing _start");
        byte[] bytes=new byte[size];
        int base=0;
        for (Unit unit:units) {
            System.arraycopy(unit.code,0,bytes,base,unit.code.length);
            for (Ref ref:unit.refs) {
                Integer target=globals.get(ref.symbol);
                if (unit.labels.containsKey(ref.symbol)) target=base+unit.labels.get(ref.symbol);
                if (target==null) throw new IOException("Unresolved symbol "+ref.symbol);
                int at=base+ref.offset;
                put(bytes,at,ref.relative ? BigInteger.valueOf(target-at-16L) : Boot128.BASE.add(BigInteger.valueOf(target)));
            }
            base+=unit.code.length;
        }
        return new Image(bytes,globals.get("_START"));
    }
    static void run(String[] args) throws IOException {
        if (args.length<3) throw new IOException("obj128 source output | link128 output objects...");
        if (args[0].equals("obj128")) {
            String source=Files.readString(Path.of(args[1]));
            String asm=args[1].endsWith(".vasm") ? source : Ncc.unit(source);
            Assembler.object(asm).write(Path.of(args[2]));
        } else {
            List<Unit> units=new ArrayList<>();
            for (int i=2;i<args.length;i++) units.add(read(Path.of(args[i])));
            link(units).write(Path.of(args[1]));
        }
    }
}
