import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.*;
import java.util.regex.Pattern;

public final class Assembler {
    static final List<String> TWO = List.of("MOV","ADD","ADDC","SUBC","SUB","CMP","DADD","BIT","BIC","BIS","XOR","AND");
    static final List<String> ONE = List.of("RRC","SWPB","RRA","SXT","PUSH","CALL","RETI");
    static final List<String> JUMP = List.of("JNZ","JZ","JNC","JC","JN","JGE","JL","JMP");
    static final Map<String,String> ALIAS = Map.ofEntries(
        Map.entry("ADC","ADDC #0,%"), Map.entry("BR","MOV %,R2"), Map.entry("CLR","MOV #0,%"),
        Map.entry("CLRC","BIC #1,R1"), Map.entry("CLRN","BIC #4,R1"), Map.entry("CLRZ","BIC #2,R1"),
        Map.entry("DADC","DADD #0,%"), Map.entry("DEC","SUB #1,%"), Map.entry("DECD","SUB #2,%"),
        Map.entry("DINT","BIC #8,R1"), Map.entry("EINT","BIS #8,R1"), Map.entry("INC","ADD #1,%"),
        Map.entry("INCD","ADD #2,%"), Map.entry("INV","XOR #-1,%"), Map.entry("NOP","MOV #0,R3"),
        Map.entry("POP","MOV @R0+,%"), Map.entry("RET","MOV @R0+,R2"), Map.entry("RLA","ADD %,%"),
        Map.entry("RLC","ADDC %,%"), Map.entry("SBC","SUBC #0,%"), Map.entry("SETC","BIS #1,R1"),
        Map.entry("SETN","BIS #4,R1"), Map.entry("SETZ","BIS #2,R1"), Map.entry("TST","CMP #0,%"));
    static final Pattern LABEL = Pattern.compile("^([a-zA-Z_]\\w*):\\s*");
    final Map<String,BigInteger> labels = new HashMap<>();
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final int width;
    boolean resolving;
    Link128.Unit unit;
    static Link128.Unit object(String source) {
        Assembler asm=new Assembler(128);
        asm.origin=BigInteger.ZERO;
        asm.unit=new Link128.Unit();
        String[] lines=source.split("\\R");
        asm.pass(lines);
        asm.labels.forEach((name,value)->asm.unit.labels.put(name,value.intValueExact()));
        asm.resolving=true;
        asm.out.reset();
        asm.pass(lines);
        asm.unit.code=asm.out.toByteArray();
        return asm.unit;
    }
    BigInteger origin;

    private Assembler(int bits) { width = Cpu.bytes(bits); }

    public static byte[] assemble(String source, int bits) {
        return assemble(source,bits,BigInteger.valueOf(Cpu.BASE));
    }

    public static byte[] assemble(String source,int bits,BigInteger origin) {
        if (origin.signum()<0 || origin.bitLength()>bits) throw new IllegalArgumentException("Invalid origin");
        Assembler asm = new Assembler(bits);
        asm.origin=origin;
        String[] lines = source.replace("\ufeff","").split("\\R");
        asm.pass(lines);
        asm.resolving = true;
        asm.out.reset();
        asm.pass(lines);
        return asm.out.toByteArray();
    }

    void pass(String[] lines) {
        for (int i = 0; i < lines.length; i++) {
            try {
                String s = lines[i].strip();
                int comment = s.startsWith(";") ? 0 : s.indexOf(';', s.lastIndexOf('"') + 1);
                if (comment >= 0) s = s.substring(0, comment).strip();
                var m = LABEL.matcher(s);
                if (m.find()) {
                    String name = m.group(1).toUpperCase(Locale.ROOT);
                    s = s.substring(m.end());
                    String next = s;
                    for (int j = i+1; next.isEmpty() && j < lines.length; j++)
                        next = lines[j].split(";", -1)[0].strip();
                    BigInteger base = next.toUpperCase(Locale.ROOT).matches("DB\\s+.*") ? BigInteger.valueOf(10000) : origin;
                    if (!resolving && labels.put(name, base.add(BigInteger.valueOf(out.size()))) != null)
                        throw new IllegalArgumentException("Duplicate label " + name);
                }
                if (!s.isEmpty()) line(s);
                if (origin.add(BigInteger.valueOf(out.size()-1)).bitLength()>width*8) throw new IllegalArgumentException("Image exceeds address space");
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Line " + (i+1) + " — " + e.getMessage(), e);
            }
        }
        if (unit==null && out.size() == 0) throw new IllegalArgumentException("Empty program");
    }

    BigInteger number(String s) {
        if (labels.containsKey(s)) return labels.get(s);
        if (s.startsWith("0X")) return new BigInteger(s.substring(2),16);
        if (s.matches("[0-9A-F]+H")) return new BigInteger(s.substring(0,s.length()-1),16);
        if (s.matches("[01]+B")) return new BigInteger(s.substring(0,s.length()-1),2);
        if (s.matches("[+-]?[0-9]+")) return new BigInteger(s);
        if ((!resolving || unit!=null) && s.matches("[A-Z_]\\w*")) return BigInteger.ZERO;
        throw new IllegalArgumentException("Unknown label or number " + s);
    }

    void word(int value) { out.write(value >>> 8); out.write(value); }

    void line(String s) {
        if (unit!=null && (s.equals(".align16") || s.equals(".align32"))) {
            int mask=s.equals(".align32") ? 31 : 15;
            while ((out.size()&mask)!=0) out.write(0);
            return;
        }
        if (unit!=null && s.startsWith(".zero ")) {
            int count=Integer.parseInt(s.substring(6));
            if (count<0 || count>Link128.LIMIT-out.size()) throw new IllegalArgumentException("Invalid zero fill");
            out.writeBytes(new byte[count]);
            return;
        }
        if (unit!=null && s.startsWith(".scalar ")) {
            String[] fields=s.split(" +");
            int bits=Integer.parseInt(fields[1]);
            if (!Set.of(8,16,32,64,128).contains(bits)) throw new IllegalArgumentException("Invalid scalar");
            String value=fields[2];
            if (value.startsWith("C_")) {
                if (bits!=128) throw new IllegalArgumentException("Invalid pointer width");
                int plus=value.indexOf('+');
                long offset=plus<0 ? 0 : Long.parseLong(value.substring(plus+1));
                if (resolving) unit.refs.add(new Link128.Ref(out.size(),
                        plus<0 ? value : value.substring(0,plus),false,offset));
            }
            BigInteger n=value.startsWith("C_") ? BigInteger.ZERO : new BigInteger(value);
            for (int i=bits-8;i>=0;i-=8) out.write(n.shiftRight(i).intValue());
            return;
        }
        if (unit!=null && s.startsWith(".weak ")) {
            unit.weak.add(s.substring(6).strip().toUpperCase(Locale.ROOT)); return;
        }
        if (unit!=null && s.toLowerCase(Locale.ROOT).startsWith(".global ")) {
            unit.exports.add(s.substring(8).strip().toUpperCase(Locale.ROOT)); return;
        }
        String[] parts = s.split("\\s+",2);
        String[] op = parts[0].toUpperCase(Locale.ROOT).split("\\.",-1);
        String name = op[0];
        String args = parts.length == 2 ? parts[1] : "";
        if (name.equals("DB")) {
            int address = 10000 + out.size();
            if (args.startsWith("\"") && args.endsWith("\"") && args.length() >= 2) {
                String data = args.substring(1,args.length()-1).translateEscapes() + "\0";
                for (char ch : data.toCharArray()) line("MOV.B #" + (int)ch + ",&" + address++);
            } else line("MOV.M #" + args + ",&" + address);
            return;
        }
        args = args.replaceAll("\\s+","").toUpperCase(Locale.ROOT);
        int size = switch (op.length == 1 ? "M" : op[1]) {
            case "B" -> 1;
            case "W" -> 2;
            case "D" -> 4;
            case "Q" -> 8;
            case "M" -> width;
            default -> throw new IllegalArgumentException("Unknown size");
        };
        if (op.length > 2 || size > width) throw new IllegalArgumentException("Invalid size");
        if (Board128.assemble(name,args,out)) return;
        if (name.equals("STOP") && args.isEmpty()) { word(Cpu.STOP); return; }
        int condition = JUMP.indexOf(switch (name) {
            case "JNE" -> "JNZ";
            case "JEQ" -> "JZ";
            case "JLO" -> "JNC";
            case "JHS" -> "JC";
            default -> name;
        });
        if (condition >= 0) {
            if (args.startsWith("(") && args.endsWith(")")) args = args.substring(1,args.length()-1);
            if (unit!=null && resolving && !labels.containsKey(args))
                throw new IllegalArgumentException("Relative jump must be local");
            int delta = resolving ? number(args).subtract(origin).subtract(BigInteger.valueOf(out.size()+2L)).intValueExact() : 0;
            if (delta < -511 || delta > 511) throw new IllegalArgumentException("Jump out of range");
            word(0x2000 | condition << 10 | (delta < 0 ? 512 : 0) | Math.abs(delta));
            return;
        }
        if (ALIAS.containsKey(name)) {
            String expansion = ALIAS.get(name);
            if (expansion.contains("%") == args.isEmpty()) throw new IllegalArgumentException("Wrong operand count");
            name = expansion.split(" ")[0];
            args = expansion.substring(name.length()+1).replace("%",args);
        }
        if (name.equals("RETI") && args.isEmpty()) args = "R0";
        boolean single = ONE.contains(name);
        if (!single && !TWO.contains(name)) throw new IllegalArgumentException("Unknown instruction " + name);
        String[] operands = args.split(",",-1);
        if (operands.length != (single ? 1 : 2)) throw new IllegalArgumentException("Wrong operand count");
        Arg src = parse(operands[0]);
        Arg dst = single ? new Arg(0,0,null) : parse(operands[1]);
        if (dst.mode > 1) throw new IllegalArgumentException("Invalid destination");
        int code = single ? 0x1000 | ONE.indexOf(name) << 7 | src.reg
                : (4 + TWO.indexOf(name)) << 12 | src.reg << 8 | dst.mode << 7 | dst.reg;
        int extensions = (src.wide ? 1 : 0) | (dst.wide ? 2 : 0);
        if (extensions!=0) word(Cpu.PREFIX | extensions);
        word(code | (size == 1 ? 64 : 0) | src.mode << 4);
        if (size != 1 && (src.mode | dst.mode) != 0) word(size);
        emit(src,size);
        emit(dst,size);
    }

    record Arg(int reg, int mode, BigInteger extra, boolean relative, boolean wide,String symbol) {
        Arg(int reg, int mode, BigInteger extra) { this(reg,mode,extra,false,false,null); }
    }

    int register(String s) {
        if (!s.matches("R([0-9]|1[0-5])")) throw new IllegalArgumentException("Invalid register " + s);
        return Integer.parseInt(s.substring(1));
    }

    // Reserve the same space on both passes, including unresolved forward labels.
    Arg indexed(int reg, String text, boolean bare) {
        BigInteger value=number(text);
        boolean symbol=text.matches("[A-Z_]\\w*") && !text.matches("[0-9A-F]+H");
        boolean relative=bare && symbol;
        if (value.bitLength()>width*8 || (reg==3 && value.signum()<0))
            throw new IllegalArgumentException("Address out of range");
        boolean wide=width>2 && (symbol || value.signum()<0 || value.bitLength()>(reg==2 ? 15 : 16));
        return new Arg(reg,1,value,relative,wide,symbol ? text : null);
    }

    Arg parse(String s) {
        if (s.matches("R[0-9]+")) return new Arg(register(s),0,null);
        if (s.startsWith("#")) {
            String text=s.substring(1);
            boolean symbol=text.matches("[A-Z_]\\w*") && !text.matches("[0-9A-F]+H");
            return new Arg(2,3,number(text),false,false,symbol ? text : null);
        }
        if (s.startsWith("&")) return indexed(3,s.substring(1),false);
        if (s.startsWith("@")) {
            boolean inc = s.endsWith("+");
            return new Arg(register(s.substring(1,s.length()-(inc ? 1 : 0))),inc ? 3 : 2,null);
        }
        int pos = s.indexOf('(');
        if (pos > 0 && s.endsWith(")"))
            return indexed(register(s.substring(pos+1,s.length()-1)),s.substring(0,pos),false);
        return indexed(2,s,true);
    }

    void emit(Arg arg, int size) {
        if (arg.extra == null) return;
        int length=arg.mode==1 ? (arg.wide ? width : 2) : size;
        if (unit!=null && resolving && arg.symbol!=null) {
            if (length!=16) throw new IllegalArgumentException("Symbol needs a 128-bit relocation");
            unit.refs.add(new Link128.Ref(out.size(),arg.symbol,arg.relative));
        }
        BigInteger value=arg.extra;
        if (arg.relative) value=value.subtract(origin.add(BigInteger.valueOf((long)out.size()+length)));
        byte[] bytes=value.toByteArray();
        for (int i=length; i>0; i--)
            out.write(i<=bytes.length ? bytes[bytes.length-i] : value.signum()<0 ? 255 : 0);
    }

    public static byte[] decode(String text) {
        String bits = text.replaceAll("[\\s\\ufeff]","");
        if (bits.length()%8 != 0 || !bits.matches("[01]+")) throw new IllegalArgumentException("Invalid .vbin");
        byte[] data = new byte[bits.length()/8];
        for (int i=0; i<data.length; i++) data[i] = (byte)Integer.parseInt(bits,i*8,i*8+8,2);
        return data;
    }

    public static String encode(byte[] data) {
        StringBuilder s = new StringBuilder();
        for (int i=0; i<data.length; i++) {
            String bits = Integer.toBinaryString(256 | (data[i]&255));
            s.append(bits,1,5).append(' ').append(bits,5,9).append(' ');
            if (i%2 == 1) s.append('\n');
        }
        return s.toString();
    }
}
