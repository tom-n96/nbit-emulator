import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** nBit ET_REL dialect. ELF64 fields describe file and section offsets only.
 * R_NBIT_ABS128 and R_NBIT_PC128 patch 16 bytes in the target section. */
final class Elf128 {
    private static final int MACHINE=0x4e42, ABS=1, PC=2;
    private static final int TEXT=1, RELA=2, SYM=3, STR=4, SHSTR=5, COUNT=6;
    private static final String NAMES="\0.text\0.rela.text\0.symtab\0.strtab\0.shstrtab\0";
    private static int align(int n) { return (n+7)&~7; }

    static void write(Link128.Unit u,Path file) throws IOException {
        u.validate();
        List<String> symbols=new ArrayList<>();
        symbols.add("");
        for (String s:u.labels.keySet()) if (!u.exports.contains(s)) symbols.add(s);
        int firstGlobal=symbols.size();
        symbols.addAll(u.exports);
        TreeSet<String> imports=new TreeSet<>();
        for (var ref:u.refs) if (!u.labels.containsKey(ref.symbol())) imports.add(ref.symbol());
        symbols.addAll(imports);
        Map<String,Integer> indices=new HashMap<>();
        int length=0;
        for (String s:symbols) {
            indices.put(s,indices.size());
            length+=s.length()+1;
        }
        int text=64, rela=align(text+u.code.length), sym=rela+24*u.refs.size();
        int str=sym+24*symbols.size(), names=str+length, sections=align(names+NAMES.length());
        ByteBuffer b=ByteBuffer.allocate(sections+COUNT*64);
        b.putInt(0x7f454c46).put((byte)2).put((byte)2).put((byte)1);
        b.position(16);
        b.putShort((short)1).putShort((short)MACHINE).putInt(1);
        b.putLong(0).putLong(0).putLong(sections).putInt(0);
        b.putShort((short)64).putInt(0).putShort((short)64).putShort((short)COUNT).putShort((short)SHSTR);
        b.put(u.code);
        b.position(rela);
        for (var ref:u.refs)
            b.putLong(ref.offset()).putInt(indices.get(ref.symbol())).putInt(ref.relative()?PC:ABS).putLong(ref.addend());
        b.position(sym);
        int offset=0;
        for (int i=0;i<symbols.size();i++) {
            String s=symbols.get(i);
            b.putInt(offset).put((byte)(u.weak.contains(s)?32:i>=firstGlobal?16:0)).put((byte)0);
            b.putShort((short)(u.labels.containsKey(s)?TEXT:0)).putLong(u.labels.getOrDefault(s,0)).putLong(0);
            offset+=s.length()+1;
        }
        for (String s:symbols) b.put(s.getBytes(StandardCharsets.US_ASCII)).put((byte)0);
        b.put(NAMES.getBytes(StandardCharsets.US_ASCII));
        b.position(sections+64);
        section(b,".text",1,6,text,u.code.length,0,0,1,0);
        section(b,".rela.text",4,64,rela,sym-rela,SYM,TEXT,8,24);
        section(b,".symtab",2,0,sym,str-sym,STR,firstGlobal,8,24);
        section(b,".strtab",3,0,str,length,0,0,1,0);
        section(b,".shstrtab",3,0,names,NAMES.length(),0,0,1,0);
        Files.write(file,b.array(),StandardOpenOption.CREATE_NEW);
    }
    private static void section(ByteBuffer b,String name,int type,int flags,int pos,int size,
                                int link,int info,int alignment,int entry) {
        b.putInt(NAMES.indexOf(name)).putInt(type).putLong(flags).putLong(0).putLong(pos).putLong(size);
        b.putInt(link).putInt(info).putLong(alignment).putLong(entry);
    }

    private static ByteBuffer section(ByteBuffer b,int index,int type,int entry) throws IOException {
        int pos=Math.toIntExact(b.getLong(40))+64*index;
        if (b.getInt(pos+4)!=type || b.getLong(pos+56)!=entry) throw new IOException("Wrong ELF section");
        int offset=Math.toIntExact(b.getLong(pos+24)), size=Math.toIntExact(b.getLong(pos+32));
        if (entry!=0 && size%entry!=0) throw new IOException("Invalid ELF record size");
        return b.slice(offset,size);
    }
    static Link128.Unit read(Path file) throws IOException {
        if (Files.size(file)>Link128.LIMIT) throw new IOException("Object too large");
        ByteBuffer b=ByteBuffer.wrap(Files.readAllBytes(file));
        try {
            if (b.getInt()!=0x7f454c46 || b.getShort()!=0x202 || b.getShort(16)!=1 ||
                    Short.toUnsignedInt(b.getShort(18))!=MACHINE || b.getShort(60)!=COUNT)
                throw new IOException("Not an nBit relocatable ELF");
            ByteBuffer text=section(b,TEXT,1,0), rel=section(b,RELA,4,24);
            ByteBuffer symbols=section(b,SYM,2,24), strings=section(b,STR,3,0);
            Link128.Unit unit=new Link128.Unit();
            unit.code=new byte[text.remaining()];
            text.get(unit.code);
            List<String> names=new ArrayList<>();
            for (int pos=0;pos<symbols.limit();pos+=24) {
                int start=symbols.getInt(pos),end=start;
                while (strings.get(end)!=0) end++;
                String name=new String(strings.array(),strings.arrayOffset()+start,end-start,StandardCharsets.US_ASCII);
                names.add(name);
                int index=symbols.getShort(pos+6);
                int binding=(symbols.get(pos+4)&255)>>>4;
                if (binding==2) unit.weak.add(name);
                if (index==0) continue;
                if (index!=TEXT || unit.labels.put(name,Math.toIntExact(symbols.getLong(pos+8)))!=null)
                    throw new IOException("Invalid symbol "+name);
                if (binding==1 || binding==2) unit.exports.add(name);
            }
            while (rel.hasRemaining()) {
                int at=Math.toIntExact(rel.getLong());
                String name=names.get(rel.getInt());
                int type=rel.getInt();
                if (type!=ABS && type!=PC) throw new IOException("Unsupported relocation");
                unit.refs.add(new Link128.Ref(at,name,type==PC,rel.getLong()));
            }
            unit.validate();
            return unit;
        } catch (IndexOutOfBoundsException|BufferUnderflowException|ArithmeticException ex) {
            throw new IOException("Malformed nBit ELF",ex);
        }
    }
}
