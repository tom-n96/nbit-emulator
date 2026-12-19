import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Big-endian native128 object files and statically linked boot images. */
public final class Link128 {
    static final int IMAGE=0x4e494d01;
    static final int LIMIT=64<<20;
    record Ref(int offset,String symbol,boolean relative,long addend) {
        Ref(int offset,String symbol,boolean relative) { this(offset,symbol,relative,0); }
    }
    static String symbol(String name) {
        return "C_"+HexFormat.of().withUpperCase().formatHex(name.getBytes(StandardCharsets.UTF_8));
    }
    static final class Unit {
        byte[] code;
        final Map<String,Integer> labels=new TreeMap<>();
        final Set<String> weak=new TreeSet<>();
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
    // Tail markers in our ET_REL dialect retain the input table boundaries.
    // The final link groups each table in object order, including empty levels.
    record Table(String section,String marker,String start,String end,int stride) {}
    static final List<Table> TABLES=tables();
    private static List<Table> tables() {
        List<Table> out=new ArrayList<>();
        out.add(new Table("__param","NBIT_PARAM_BEGIN","__start___param","__stop___param",80));
        out.add(new Table(".init.setup","NBIT_SETUP_BEGIN","__setup_start","__setup_end",48));
        out.add(new Table(".initcallearly.init","NBIT_EARLY","__initcall_start",null,16));
        for (String level:List.of("0","1","2","3","4","5","rootfs","6","7")) {
            String marker="NBIT_CALL_"+level.toUpperCase(Locale.ROOT);
            out.add(new Table(".initcall"+level+".init",marker,"__initcall"+level+"_start",null,16));
            out.add(new Table(".initcall"+level+"s.init",marker+"S",null,level.equals("7")?"__initcall_end":null,16));
        }
        out.add(new Table(".con_initcall.init","NBIT_CON","__con_initcall_start","__con_initcall_end",16));
        return List.copyOf(out);
    }

    private static final class Placement {
        final Unit unit;
        final int[] input=new int[TABLES.size()+2], output=new int[TABLES.size()+1];
        Placement(Unit unit) throws IOException {
            this.unit=unit;
            unit.validate();
            input[input.length-1]=unit.code.length;
            for (int i=TABLES.size();i>0;i--) {
                Table t=TABLES.get(i-1);
                input[i]=unit.labels.getOrDefault(t.marker,input[i+1]);
                if (length(i)<0 || length(i)%t.stride!=0) throw new IOException("Invalid "+t.section);
            }
        }
        int length(int i) { return input[i+1]-input[i]; }
        int offset(int pos) {
            for (int i=0;i<output.length;i++)
                if (pos<input[i+1]) return output[i]+pos-input[i];
            return output[0]+input[1];
        }
    }
    static Image link(List<Unit> units) throws IOException {
        Map<String,Integer> globals=new TreeMap<>();
        Set<String> strong=new HashSet<>();
        List<Placement> placements=new ArrayList<>();
        for (Unit unit:units) placements.add(new Placement(unit));
        int size=0,code=0;
        for (int i=0;i<=TABLES.size();i++) {
            Table t=i==0?null:TABLES.get(i-1);
            if (t!=null && t.start!=null) globals.put(symbol(t.start),size);
            for (Placement place:placements) {
                place.output[i]=size;
                int mask=i==0 ? 31 : 15;
                size=Math.addExact(size,(place.length(i)+mask)&~mask);
                if (size>LIMIT || size>=Boot128.SP.subtract(Boot128.BASE).intValueExact())
                    throw new IOException("Image reaches boot stack");
            }
            if (i==0) code=size;
            if (t!=null && t.end!=null) globals.put(symbol(t.end),size);
        }
        strong.addAll(globals.keySet());
        for (Placement place:placements) {
            Unit unit=place.unit;
            for (String label:unit.exports) {
                int location=place.offset(unit.labels.get(label));
                if (unit.weak.contains(label)) globals.putIfAbsent(label,location);
                else {
                    if (!strong.add(label)) throw new IOException("Duplicate export "+label);
                    globals.put(label,location);
                }
            }
        }
        if (!globals.containsKey("_START") || globals.get("_START")>=code) throw new IOException("Missing _start");
        byte[] bytes=new byte[size];
        for (Placement place:placements) {
            Unit unit=place.unit;
            for (int i=0;i<place.output.length;i++)
                System.arraycopy(unit.code,place.input[i],bytes,place.output[i],place.length(i));
            for (Ref ref:unit.refs) {
                Integer target=globals.get(ref.symbol);
                if (unit.labels.containsKey(ref.symbol) && !unit.weak.contains(ref.symbol))
                    target=place.offset(unit.labels.get(ref.symbol));
                if (target==null && !unit.weak.contains(ref.symbol)) throw new IOException("Unresolved symbol "+ref.symbol);
                int at=place.offset(ref.offset);
                if (place.offset(ref.offset+15)!=at+15) throw new IOException("Split relocation");
                BigInteger address=target==null ? BigInteger.ZERO : Boot128.BASE.add(BigInteger.valueOf(target));
                address=address.add(BigInteger.valueOf(ref.addend));
                put(bytes,at,ref.relative ? address.subtract(Boot128.BASE).subtract(BigInteger.valueOf(at+16L)) : address);
            }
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
