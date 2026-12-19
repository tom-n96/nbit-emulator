import java.math.BigInteger;
import java.util.*;
import java.util.regex.*;
import static java.math.BigInteger.ONE;

/** Freestanding integer C frontend. The typed expression and statement records
 * are the intermediate representation consumed by NccBackend. */
public final class Ncc {
    record Signature(Type result,List<Type> params) {}
    record Type(int bits, boolean unsigned, Type target, Signature callback,String tag) {
        Type(int bits,boolean unsigned,Type target,Signature callback) { this(bits,unsigned,target,callback,null); }
        Type(int bits,boolean unsigned,Type target) { this(bits,unsigned,target,null); }
        Type(int bits,boolean unsigned) { this(bits,unsigned,null); }
    }
    private boolean native128,object;
    private final Set<String> internal=new HashSet<>();
    private final Deque<Function> pending=new ArrayDeque<>();
    static String unit(String source) {
        Ncc c=new Ncc(source,128);
        c.native128=c.object=true;
        return c.compile();
    }
    public static String compile128(String source) {
        Ncc c=new Ncc(source,128);
        c.native128=true;
        return c.compile();
    }
    record Token(String text, int line) {}
    record Variable(String name, Type type, int slot) {}
    record Expr(String op, Type type, Object data, List<Expr> args) {
        Expr(String op, Type type, Object data, Expr... args) {
            this(op,type,data,List.of(args));
        }
        Expr child(int i) { return args.get(i); }
    }
    record Stmt(String op, Expr expr, List<Stmt> children) {
        Stmt(String op, Expr expr, Stmt... children) { this(op,expr,List.of(children)); }
    }
    record Function(String name, Type result, List<Variable> params, int start) {}
    record Body(Function fn, int slots, Stmt code) {}

    private static final Pattern TOKEN = Pattern.compile(
        "(?s)\"(?:\\\\.|[^\"\\\\])*+\"|'(?:\\\\.|[^'\\\\])*+'|\\s+|//[^\\n]*|/\\*.*?\\*/|[a-zA-Z_]\\w*|[0-9]\\w*|<<=|>>=|\\+\\+|--|<<|>>|&&|\\|\\||[+*/%<>=!&|^-]=|.");
    private static final List<String> OPS = List.of(
        "= += -= *= /= %= &= |= ^= <<= >>=", "||", "&&", "|", "^", "&", "== !=", "< > <= >=", "<< >>", "+ -", "* / %");
    private static final Set<String> TYPES = Set.of("char","short","int","long","unsigned","signed","nint","nuint","void","_BitInt");
    private static final Set<String> KEYWORDS = Set.of("return","if","else","while","for","break","continue","do","struct","enum","switch","case","goto","sizeof","static","const","float","double","typedef");
    final int bits;
    final Type integer;
    final List<Token> tokens = new ArrayList<>();
    final Map<String,Function> functions = new LinkedHashMap<>();
    final Deque<Map<String,Variable>> scopes = new ArrayDeque<>();
    int pos, slots, loops;
    Function current;

    public static String compile(String source,int bits) {
        return new Ncc(source,bits).compile();
    }

    private Ncc(String source,int bits) {
        Cpu.bytes(bits);
        this.bits=bits;
        integer=new Type(Math.min(32,bits),false);
        Matcher m=TOKEN.matcher(source);
        int line=1;
        while (m.find()) {
            String t=m.group();
            if (!t.isBlank() && !t.startsWith("//") && !t.startsWith("/*")) tokens.add(new Token(t,line));
            line+=(int)t.chars().filter(c->c=='\n').count();
        }
        tokens.add(new Token("<end>",line));
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException("ncc line "+tokens.get(pos).line+": "+message+" near '"+peek()+"'");
    }
    private String peek() { return tokens.get(pos).text; }
    private String next() {
        if (peek().equals("<end>")) throw error("unexpected end of input");
        return tokens.get(pos++).text;
    }
    private boolean take(String s) { if (!peek().equals(s)) return false; pos++; return true; }
    private void require(String s) { if (!take(s)) throw error("expected "+s); }
    private String name() {
        if (!peek().matches("[a-zA-Z_]\\w*") || TYPES.contains(peek()) || KEYWORDS.contains(peek()))
            throw error("expected identifier");
        return next();
    }
    private final Map<String,Type> enumTypes=new HashMap<>();
    private final Map<String,BigInteger> enumerators=new HashMap<>();
    private final Map<String,Type> externalData=new HashMap<>();
    private final Map<String,Type> aliases=new HashMap<>();
    private final Set<String> opaque=new HashSet<>();
    private boolean startsType() { return TYPES.contains(peek()) || aliases.containsKey(peek()) || (object && Set.of("const","volatile","struct","enum","typeof","__typeof__").contains(peek())); }
    private void balanced(String open,String close) {
        require(open);
        int depth=1;
        while (depth>0) {
            String t=next();
            if (t.equals(open)) depth++;
            if (t.equals(close)) depth--;
        }
    }
    private final StringBuilder storage=new StringBuilder();
    private final Set<String> forbidden=new HashSet<>();
    private final Set<String> variadic=new HashSet<>();
    private final Map<String,Integer> arraySizes=new HashMap<>();
    private final Set<String> arrays=new HashSet<>();
    private final Set<String> definitions=new HashSet<>();
    private record Decl(String id,Type type) {}
    private Decl declarator(Type result) {
        if (!native128 || !take("(")) return new Decl(name(),result);
        if (!take("*")) { String id=name(); require(")"); return new Decl(id,result); }
        dataAttributes();
        String id=peek().equals(")") ? "$anonymous" : name(); require(")");
        return new Decl(id,callbackType(result));
    }
    private final Set<String> functionAliases=new HashSet<>();
    private Type callbackType(Type result) {
        require("(");
        List<Type> args=new ArrayList<>();
        if (!take(")")) {
            do {
                Type arg=type(true);
                if (arg.bits==0 && args.isEmpty() && peek().equals(")")) break;
                if (arg.bits==0) throw error("void parameter");
                if (!peek().equals(",") && !peek().equals(")")) name();
                args.add(arg);
            } while (take(","));
            require(")");
        }
        return new Type(128,true,null,new Signature(result,List.copyOf(args)));
    }
    private static Type functionType(Function fn) {
        return new Type(128,true,null,new Signature(fn.result,fn.params.stream().map(Variable::type).toList()));
    }
    private final Type boolType=new Type(1,true);
    private String scalarInit(Type t) {
        BigInteger n=folded(expression(0));
        if (t==boolType) return n.signum()==0 ? "0" : "1";
        return n.mod(ONE.shiftLeft(t.bits)).toString();
    }
    private final Map<String,StringBuilder> calls=new HashMap<>();
    private final StringBuilder setup=new StringBuilder();
    private final StringBuilder params=new StringBuilder();
    private StringBuilder dataAttributes() {
        StringBuilder table=null;
        while (take("__attribute__")) {
            require("("); require("(");
            do {
            if (take("__section__") || take("section")) {
                require("("); String section=stringText(); require(")");
                if (section.equals(".init.setup")) table=setup;
                else if (section.equals("__param")) table=params;
                else if (!Set.of(".data..init_thread_info",".note.Linux",".data.once",".init.data",".init.rodata",".data..ro_after_init").contains(section))
                {
                    if (Link128.TABLES.stream().noneMatch(t->t.section().equals(section)))
                        throw error("unsupported data section "+section);
                    table=calls.computeIfAbsent(section,k->new StringBuilder());
                }
            } else if (take("aligned") || take("__aligned__")) {
                require("("); int alignment=folded(expression(0)).intValueExact(); require(")");
                if (alignment<=0 || alignment>32 || Integer.bitCount(alignment)!=1)
                    throw error("unsupported data alignment");
            } else if (take("__weak__")) weakAttribute=true;
            else if (!take("__used__") && !take("unused") && !take("__unused__")) throw error("unsupported data attribute");
            } while (take(","));
            require(")"); require(")");
        }
        return table;
    }

    private void setupRecord(String id,Type t) {
        Layout l=layout(t);
        if (!"obs_kernel_param".equals(t.tag) || l.size!=48 || l.fields.get("str").offset!=0 ||
                l.fields.get("setup_func").offset!=16 || l.fields.get("early").offset!=32)
            throw error("unsupported setup record layout");
        require("="); require("{");
        String text=name(); require(","); String handler=name(); require(",");
        String early=scalarInit(integer);
        take(","); require("}"); require(";");
        Function fn=functions.get(handler);
        if (!arrays.contains(text) || fn==null || !functionType(fn).equals(l.fields.get("setup_func").type))
            throw error("invalid setup registration "+id);
        if (internal.contains(handler)) pending.add(fn);
        setup.append(Link128.symbol(id)+":\n.scalar 128 "+Link128.symbol(text)+
                "\n.scalar 128 "+Link128.symbol(handler)+"\n.scalar 32 "+early+"\n.zero 12\n");
    }

    private record InitValue(int bits,String value) {}
    private String pointerInit(Expr e) {
        long addend=0;
        while (e.op.equals("+")) {
            addend=Math.addExact(addend,folded(e.child(1)).longValueExact());
            e=e.child(0);
        }
        if (!e.op.equals("symbol")) throw error("expected address initializer");
        return Link128.symbol((String)e.data)+"+"+addend;
    }
    private void recordValues(Type t,int offset,SortedMap<Integer,InitValue> values) {
        if (take("(")) {
            if (!type().equals(t)) throw error("incompatible compound literal");
            require(")");
        }
        require("{");
        var entries=new ArrayList<>(layout(t).fields.entrySet());
        // Anonymous union braces around a designated initializer.
        boolean wrapper=peek().equals("{") && tokens.get(pos+1).text.equals(".")
                && layout(t).fields.containsKey(tokens.get(pos+2).text);
        if (wrapper) next();
        int index=0;
        while (!take("}")) {
            boolean designated=take(".");
            if (designated) {
                String member=name();
                index=0;
                while (index<entries.size() && !entries.get(index).getKey().equals(member)) index++;
            }
            if (index>=entries.size()) throw error("invalid record initializer");
            Field f=entries.get(index++).getValue();
            int at=offset+f.offset;
            if (designated) {
                while (take(".")) {
                    f=layout(f.type).fields.get(name());
                    if (f==null) throw error("unknown initializer member");
                    at+=f.offset;
                }
                require("=");
            }
            if (f.width!=0) {
                InitValue old=values.get(at);
                if (old!=null && old.bits!=32) throw error("overlapping initializers");
                BigInteger word=old==null ? BigInteger.ZERO : new BigInteger(old.value);
                BigInteger mask=ONE.shiftLeft(f.width).subtract(ONE);
                BigInteger bits=folded(expression(0)).and(mask);
                word=word.andNot(mask.shiftLeft(f.shift)).or(bits.shiftLeft(f.shift));
                values.put(at,new InitValue(32,word.toString()));
            } else if (f.count>0 && take("{")) {
                int stride=f.type.tag!=null ? layout(f.type).size : Math.max(1,f.type.bits/8);
                int element=0;
                while (!take("}")) {
                    if (take("[")) {
                        element=folded(expression(0)).intValueExact(); require("]"); require("=");
                    }
                    if (element<0 || element>=f.count) throw error("initializer index outside array");
                    initElement(f.type,at+stride*element++,values);
                    if (!take(",")) { require("}"); break; }
                }
            } else if (f.count!=0 || (f.type.tag!=null && f.type.tag.startsWith("$literal"))) {
                if (f.count!=0 && f.type.bits!=8) throw error("expected character array");
                int capacity=f.count!=0 ? f.count : layout(f.type).size;
                byte[] bytes=literalBytes(stringText());
                if (bytes.length>capacity) throw error("initializer too long");
                for (int i=0;i<bytes.length;i++)
                    values.put(at+i,new InitValue(8,Integer.toString(bytes[i]&255)));
            } else initElement(f.type,at,values);
            if (!take(",")) { require("}"); break; }
        }
        if (wrapper) { take(","); require("}"); }
    }
    private void initElement(Type t,int at,SortedMap<Integer,InitValue> values) {
        if (t.tag!=null) { recordValues(t,at,values); return; }
        boolean braces=take("{");
        Expr e=expression(0);
        String value;
        Expr base=e;
        while (base.op.equals("cast")) base=base.child(0);
        if (t.bits==128 && (base.op.equals("symbol") || (base.op.equals("+") && base.type.target!=null))) {
            if (t.callback!=null && !t.equals(e.type)) throw error("incompatible field callback");
            value=pointerInit(base);
        } else {
            BigInteger n=folded(e);
            if (t==boolType && n.signum()!=0) n=ONE;
            value=n.mod(ONE.shiftLeft(t.bits)).toString();
        }
        if (braces) { take(","); require("}"); }
        if (values.put(at,new InitValue(Math.max(8,t.bits),value))!=null)
            throw error("overlapping initializers");
    }
    private void recordStorage(String id,Type t,boolean local,StringBuilder storage) {
        Layout l=layout(t);
        if (l.align>32 || !definitions.add(id)) throw error("unsupported record storage "+id);
        var values=new TreeMap<Integer,InitValue>();
        if (take("=")) recordValues(t,0,values);
        require(";");
        String symbol=Link128.symbol(id);
        if (!local) storage.append(".global "+symbol+"\n");
        storage.append((storage==this.storage ? ".align32" : ".align16")+"\n"+symbol+":\n");
        int cursor=0;
        for (var entry:values.entrySet()) {
            int at=entry.getKey();
            if (at<cursor) throw error("overlapping initializer");
            if (at>cursor) storage.append(".zero "+(at-cursor)+"\n");
            InitValue init=entry.getValue();
            storage.append(".scalar "+init.bits+" "+init.value+"\n");
            cursor=at+init.bits/8;
        }
        if (cursor<l.size) storage.append(".zero "+(l.size-cursor)+"\n");
    }
    private void data(String id,Type t,boolean external,boolean local) {
        int width=Math.max(8,t.bits);
        Type old=externalData.putIfAbsent(id,t);
        if (functions.containsKey(id) || (!external && t.bits==0) || (old!=null && !old.equals(t)))
            throw error("invalid data declaration "+id);
        if (external && take("__attribute__")) alignmentAttribute();
        if (external && peek().equals("[")) {
            while (true) {
                do { balanced("[","]"); } while (peek().equals("["));
                arrays.add(id);
                if (!take(",")) break;
                id=name();
                Type previous=externalData.putIfAbsent(id,t);
                if (previous!=null && !previous.equals(t)) throw error("conflicting array declaration");
            }
            require(";");
            return;
        }
        if (external && take(",")) {
            if (t.target!=null || t.callback!=null) throw error("mixed pointer declarators unsupported");
            data(name(),t,true,false);
            return;
        }
        if (external && take(";")) return;
        StringBuilder table=dataAttributes();
        if (weakAttribute && !local) {
            weak.add(id);
            if (take(";")) return;
        }
        if (table!=null && table!=params && table!=setup) {
            if (t.callback==null || !local || !definitions.add(id)) throw error("invalid initcall");
            require("="); take("&"); Function handler=functions.get(name()); require(";");
            if (handler==null || !functionType(handler).equals(t)) throw error("invalid initcall handler");
            if (internal.contains(handler.name)) pending.add(handler);
            table.append(Link128.symbol(id)+":\n.scalar 128 "+Link128.symbol(handler.name)+"\n");
            return;
        }
        if (table==setup && local && definitions.add(id)) { setupRecord(id,t); return; }
        if (table==params && (!"kernel_param".equals(t.tag) || layout(t).size!=80))
            throw error("invalid kernel parameter record");
        if (table!=setup && t.tag!=null) { recordStorage(id,t,local,table==null ? storage : table); return; }
        if (table!=null || !definitions.add(id) || !Set.of(1,8,16,32,64,128).contains(t.bits))
            throw error("duplicate or unsupported storage "+id);
        if (take("[")) {
            int length=peek().equals("]") ? -1 : folded(expression(0)).intValueExact();
            require("]");
            if (length< -1 || length>1048576) throw error("invalid array size");
            dataAttributes();
            if (weakAttribute && !local && length<0 && take(";")) {
                weak.add(id); arrays.add(id); definitions.remove(id); return;
            }
            arrays.add(id);
            StringBuilder body=new StringBuilder();
            int used=0;
            if (take("=")) {
                if (t.bits==8 && peek().startsWith("\"")) {
                    byte[] bytes=literalBytes(stringText());
                    for (byte b:bytes) body.append(".scalar 8 ").append(b&255).append('\n');
                    used=bytes.length;
                    if (length<0) length=used+1;
                } else {
                    require("{");
                    while (!take("}")) {
                        if (take("[")) {
                            int index=folded(expression(0)).intValueExact();
                            require("]"); require("=");
                            if (index<used || index>=1048576) throw error("invalid or out-of-order designator");
                            if (index>used) body.append(".zero ").append((index-used)*width/8).append('\n');
                            used=index;
                        }
                        String field;
                        if (peek().startsWith("\"") && t.target!=null && t.target.bits==8)
                            field=Link128.symbol(stringObject());
                        else if (t.target!=null && arrays.contains(peek())) field=Link128.symbol(next());
                        else field=scalarInit(t);
                        body.append(".scalar ").append(width).append(' ').append(field).append('\n');
                        used++;
                        if (!take(",")) { require("}"); break; }
                    }
                    if (length<0) length=used;
                }
            }
            require(";");
            if (length<used || length<0) throw error("invalid initializer length");
            String label=Link128.symbol(id);
            if (!local) storage.append(".global "+label+"\n");
            storage.append(".align32\n"+label+":\n").append(body);
            if (length>used) storage.append(".zero ").append((length-used)*width/8).append('\n');
            arraySizes.put(id,length*width/8);
            return;
        }
        String init="0";
        if (take("=")) {
            if (t.target!=null && t.target.bits==8 && peek().startsWith("\""))
                init=Link128.symbol(stringObject());
            else if (t.callback!=null && !peek().equals("0")) {
                take("&");
                Function fn=functions.get(name());
                if (fn==null || !t.equals(functionType(fn))) throw error("incompatible callback initializer");
                if (internal.contains(fn.name)) pending.add(fn);
                init=Link128.symbol(fn.name);
            } else {
                init=scalarInit(t);
            }
        }
        if (take(",")) {
            if (t.target!=null) require("*");
            data(name(),t,external,local);
        } else require(";");
        String symbol=Link128.symbol(id);
        if (!local) storage.append(".global "+symbol+"\n");
        storage.append(".align32\n"+symbol+":\n.scalar "+width+" "+init+"\n");
    }
    private int alignmentAttribute() {
        require("("); require("(");
        if (!take("__aligned__") && !take("aligned")) throw error("expected alignment attribute");
        require("(");
        int alignment=folded(expression(0)).intValueExact();
        require(")"); require(")"); require(")");
        if (alignment<=0 || Integer.bitCount(alignment)!=1) throw error("invalid alignment");
        return alignment;
    }
    private void typedef() {
        if (peek().equals("struct") || peek().equals("union")) {
            boolean struct=next().equals("struct");
            String tag=peek().equals("{") ? "$anon"+pos : name();
            int body=pos+1;
            if (peek().equals("{")) {
                if (struct) records.put(tag,pos+1);
                balanced("{","}");
            }
            if (struct && take("__attribute__")) recordAlign.put(tag,alignmentAttribute());
            Type alias=new Type(-1,false,null,null,tag);
            while (take("*")) { alias=new Type(128,true,alias); qualifiers(); }
            if (peek().equals("(")) {
                Decl d=declarator(alias);
                if (peek().equals("(")) { functionAliases.add(d.id); d=new Decl(d.id,callbackType(d.type)); }
                if (aliases.putIfAbsent(d.id,d.type)!=null) throw error("duplicate typedef");
                require(";"); return;
            }
            String key=name();
            if (peek().equals("(")) { alias=callbackType(alias); functionAliases.add(key); }
            if (!struct && take("__attribute__")) {
                require("("); require("("); require("__transparent_union__"); require(")"); require(")");
                int saved=pos;
                pos=body;
                Layout alternatives=members(true,false);
                pos=saved;
                if (alternatives.size!=16 || alternatives.fields.values().stream()
                        .anyMatch(f -> f.type.target==null || f.count!=0))
                    throw error("transparent union requires pointer members");
                aliases.put(key,alternatives.fields.values().iterator().next().type);
            } else if (struct && alias.target!=null && take("[")) {
                int count=folded(expression(0)).intValueExact(); require("]");
                if (count<=0) throw error("invalid pointer array");
                String arrayTag="$array"+key;
                layouts.put(arrayTag,new Layout(Math.multiplyExact(count,16),16,Map.of()));
                aliases.put(key,new Type(-1,false,alias,null,arrayTag));
            } else if (!struct || peek().equals("[")) {
                opaque.add(key);
                while (peek().equals("[")) balanced("[","]");
            } else {
                if (take("__attribute__")) {
                    require("("); require("("); require("__aligned__"); require("(");
                    int alignment=folded(expression(0)).intValueExact();
                    require(")"); require(")"); require(")");
                    Layout original=layout(alias);
                    if (alignment<=0 || Integer.bitCount(alignment)!=1 || alignment<original.align)
                        throw error("invalid record alignment");
                    String aligned="$aligned"+key;
                    layouts.put(aligned,new Layout(original.size,alignment,original.fields));
                    alias=new Type(-1,false,null,null,aligned);
                }
                Type old=aliases.putIfAbsent(key,alias);
                if (old!=null && !old.equals(alias)) throw error("conflicting typedef "+key);
            }
            require(";"); return;
        }
        if (opaque.contains(peek())) {
            next(); opaque.add(name()); while (peek().equals("[")) balanced("[","]"); require(";"); return;
        }
        Type t=type();
        Decl d;
        if (object && peek().equals("(") && !tokens.get(pos+1).text.equals("*")) {
            next(); d=new Decl(name(),t); require(")");
        } else d=declarator(t);
        t=d.type;
        String key=d.id;
        if (object && take("[")) {
            int count=folded(expression(0)).intValueExact();
            require("]");
            if (count<=0 || !Set.of(8,16,32,64,128).contains(t.bits)) throw error("invalid array typedef");
            String tag="$array"+key;
            layouts.put(tag,new Layout(Math.multiplyExact(count,t.bits/8),t.bits/8,Map.of()));
            t=new Type(-1,false,t,null,tag);
        }
        if (object && peek().equals("(")) {
            t=callbackType(t); functionAliases.add(key);
        }
        if (take("__attribute__")) {
            int alignment=alignmentAttribute();
            if (t.tag!=null) {
                Layout l=layout(t);
                String tag="$aligned"+key;
                layouts.put(tag,new Layout(l.size,alignment,l.fields));
                t=new Type(-1,false,null,null,tag);
            } else if (alignment!=t.bits/8) throw error("unsupported non-natural alignment");
        }
        Type old=aliases.putIfAbsent(key,t);
        if (old!=null && !old.equals(t)) throw error("conflicting typedef "+key);
        require(";");
    }
    record Field(Type type,int offset,int count,int shift,int width) {
        Field(Type type,int offset,int count) { this(type,offset,count,0,0); }
    }
    private record Layout(int size,int align, Map<String,Field> fields) {}
    private final Map<String,Integer> records=new HashMap<>();
    private final Map<String,Layout> layouts=new HashMap<>();
    private final Set<String> packedRecords=new HashSet<>();
    private final Map<String,Integer> recordAlign=new HashMap<>();
    private final Set<String> resolvingLayouts=new HashSet<>();
    private Layout layout(Type t) {
        if (t==null || t.tag==null)
            throw error("unknown or attributed record layout");
        if (layouts.containsKey(t.tag)) return layouts.get(t.tag);
        if (!records.containsKey(t.tag) || !resolvingLayouts.add(t.tag)) throw error("incomplete record "+t.tag);
        int saved=pos;
        try {
            pos=records.get(t.tag);
            Layout result=members(false,packedRecords.contains(t.tag));
            int align=recordAlign.getOrDefault(t.tag,1);
            if (align>result.align)
                result=new Layout(Math.addExact(result.size,align-1)&-align,align,result.fields);
            layouts.put(t.tag,result);
            return result;
        } finally { pos=saved; resolvingLayouts.remove(t.tag); }
    }

    private Layout members(boolean union,boolean packed) {
        Map<String,Field> fields=new LinkedHashMap<>();
        int size=0,align=1,remaining=0;
        while (!take("}")) {
            if (take(";")) continue;
            Layout child;
            if ((peek().equals("union") || peek().equals("struct")) && tokens.get(pos+1).text.equals("{")) {
                boolean overlay=next().equals("union"); next();
                String tag="$nested"+pos;
                child=members(overlay,false);
                if (!peek().equals(";")) {
                    layouts.put(tag,child);
                    Field field=new Field(new Type(-1,false,null,null,tag),0,0);
                    child=new Layout(child.size,child.align,Map.of(name(),field));
                }
            } else {
                Type memberType=type();
                if (take(":")) {
                    if (folded(expression(0)).signum()!=0 || !memberType.equals(new Type(32,true)))
                        throw error("unsupported anonymous bit-field");
                    require(";"); remaining=0; size=Math.addExact(size,3)&-4;
                    continue;
                }
                int prefixAlign=take("__attribute__") ? alignmentAttribute() : 1;
                Decl d=declarator(memberType);
                int n,alignment,count=0;
                if (d.type.tag!=null) {
                    Layout nested=layout(d.type);
                    n=nested.size; alignment=nested.align;
                } else {
                    if (!Set.of(1,8,16,32,64,128).contains(d.type.bits)) throw error("unsupported field");
                    n=alignment=Math.max(1,d.type.bits/8);
                }
                if (take(":")) {
                    if (packed || union || !d.type.equals(new Type(32,true)))
                        throw error("expected unpacked unsigned int bit field");
                    int width=folded(expression(0)).intValueExact();
                    require(";");
                    if (width<1 || width>32) throw error("invalid bit field");
                    if (remaining<width) {
                        size=Math.addExact(size,7)&-4;
                        align=Math.max(align,4);
                        remaining=32;
                    }
                    remaining-=width;
                    if (fields.put(d.id,new Field(d.type,size-4,0,remaining,width))!=null)
                        throw error("duplicate bit field");
                    continue;
                }
                if (take("[")) {
                    count=peek().equals("]") ? -1 : folded(expression(0)).intValueExact();
                    if (count==0 || count < -1) throw error("invalid field length");
                    if (count<0 && (union || !tokens.get(pos+2).text.equals("}")))
                        throw error("flexible member must be last");
                    require("]");
                }
                alignment=Math.max(alignment,prefixAlign);
                if (take("__attribute__")) alignment=Math.max(alignment,alignmentAttribute());
                Map<String,Field> group=new LinkedHashMap<>();
                group.put(d.id,new Field(d.type,0,count));
                int length=count<0 ? 0 : Math.multiplyExact(n,Math.max(1,count));
                while (take(",")) {
                    if (count!=0 || d.type.callback!=null) throw error("mixed field group");
                    Type nextType=d.type;
                    if (d.type.target!=null) {
                        require("*");
                        while (take("*")) nextType=new Type(128,true,nextType);
                    }
                    if (group.put(name(),new Field(nextType,union ? 0 : length,0))!=null)
                        throw error("duplicate field");
                    if (!union) length=Math.addExact(length,n);
                }
                child=new Layout(length,alignment,group);
            }
            require(";");
            remaining=0;
            if (packed) child=new Layout(child.size,1,child.fields);
            align=Math.max(align,child.align);
            int offset=union ? 0 : Math.addExact(size,child.align-1)&-child.align;
            for (var entry:child.fields.entrySet()) {
                Field f=entry.getValue();
                if (fields.put(entry.getKey(),new Field(f.type,offset+f.offset,f.count,f.shift,f.width))!=null)
                    throw error("duplicate field");
            }
            size=Math.max(size,Math.addExact(offset,child.size));
        }
        return new Layout(Math.addExact(size,align-1)&-align,align,fields);
    }
    private void qualifiers() {
        while (take("const") || take("volatile") || take("__restrict") || take("restrict")) {}
    }
    private int unevaluated;
    private Type type() { return type(false); }
    private Type type(boolean parameter) {
        if (native128) qualifiers();
        if (object && (take("typeof") || take("__typeof__") || take("__typeof"))) {
            require("(");
            Type result;
            if (peek().startsWith("\"")) {
                String tag="$literal"+pos;
                int count=literalBytes(stringText()).length+1;
                layouts.put(tag,new Layout(count,1,Map.of()));
                result=new Type(-1,false,new Type(8,false),null,tag);
            } else if (startsType()) result=type();
            else {
                unevaluated++;
                Expr operand=expression(0);
                unevaluated--;
                result=operand.type;
                if (operand.op.equals("symbol") && arrays.contains(operand.data))
                    result=new Type(-1,false,result.target,null,"$array"+operand.data);
            }
            require(")");
            while (take("*")) result=new Type(128,true,result);
            return result;
        }
        if (native128 && (peek().equals("struct") || peek().equals("union") || opaque.contains(peek()))) {
            String tag=null;
            if (take("struct")) {
                if (peek().equals("{")) {
                    tag="$anonymous"+pos;
                    records.put(tag,pos+1); balanced("{","}");
                } else tag=name();
            }
            else if (take("union")) name(); else next();
            Type ptr=new Type(-1,false,null,null,tag);
            qualifiers();
            while (take("*")) { ptr=new Type(bits,true,ptr); qualifiers(); }
            return ptr;
        }
        boolean function=functionAliases.contains(peek());
        Type t=aliases.containsKey(peek()) ? aliases.get(next()) : scalar();
        if (parameter && t.tag!=null && t.tag.startsWith("$array") && !peek().equals("*"))
            t=new Type(128,true,t.target);
        if (function && !take("*") && !parameter) throw error("function type requires a pointer");
        if (native128) qualifiers();
        while (native128 && take("*")) { t=new Type(128,true,t); qualifiers(); }
        return t;
    }
    private Type scalar() {
        if (object && take("enum")) {
            if (peek().equals("{")) { balanced("{","}"); return integer; }
            return enumTypes.getOrDefault(name(),integer);
        }
        if (native128 && take("_Bool")) return boolType;
        if (take("void")) return new Type(0,false);
        if (take("nint")) return new Type(bits,false);
        if (take("nuint")) return new Type(bits,true);
        boolean u=take("unsigned"), signed=!u && (take("signed") || take("__signed__"));
        int width;
        if (native128 && take("__int128")) width=128;
        else if (take("_BitInt")) {
            require("(");
            try { width=Integer.parseInt(next()); }
            catch (NumberFormatException ex) { throw error("expected constant bit width"); }
            require(")");
            if (width<(u?1:2)) throw error("invalid _BitInt width");
        } else if (take("char")) width=8;
        else if (take("short")) { take("int"); width=16; }
        else if (take("long")) { take("long"); take("int"); width=native128 ? 128 : 64; }
        else if (take("int") || u || signed) width=integer.bits;
        else throw error("expected integer type");
        if (width>bits) throw error("type is wider than the CPU");
        return new Type(width,u);
    }

    private Function typeofFunction() {
        require("typeof"); require("(");
        Function fn=functions.get(name()); require(")");
        if (fn==null) throw error("unknown function in typeof");
        return fn;
    }
    private void typeAssertion() {
        require("(");
        if (!peek().equals("__builtin_types_compatible_p")) {
            if (folded(expression(0)).signum()==0) throw error("static assertion failed");
        } else do {
            require("__builtin_types_compatible_p"); require("(");
            Function a=typeofFunction(); require(","); Function b=typeofFunction(); require(")");
            if (!a.result.equals(b.result) || !a.params.stream().map(Variable::type).toList()
                    .equals(b.params.stream().map(Variable::type).toList()))
                throw error("incompatible functions "+a.name+" and "+b.name);
        } while (take("&&"));
        if (take(",")) {
            stringText();
        }
        require(")"); require(";");
    }

    private final Map<String,String> functionAliasesByName=new TreeMap<>();
    private final Set<String> weak=new TreeSet<>();
    private boolean weakAttribute;
    private void functionAttribute() {
        if (take("weak") || take("__weak__")) { weakAttribute=true; return; }
        if (take("format") || take("__format__") || take("__alloc_size__") || take("__warning__") || take("nonnull") || take("__nonnull__") || take("__assume_aligned__")) { balanced("(",")"); return; }
        if (!Set.of("__malloc__","const","__gnu_inline__","__unused__","__always_inline__",
                "__no_stack_protector__","__noinline__","__no_instrument_function__","noreturn","__cold__","__noreturn__","__pure__",
                "__warn_unused_result__","__const__").contains(peek()))
            throw error("unsupported function attribute");
        next();
    }

    // Collect all signatures before parsing bodies to allow mutual recursion.
    private String compile() {
        boolean packing=false;
        while (!peek().equals("<end>")) {
            if (object && take("#")) {
                require("pragma"); require("pack"); require("(");
                packing=take("1"); require(")"); continue;
            }
            if (take(";")) continue;
            if (object && take("_Static_assert")) { typeAssertion(); continue; }
            if (object && peek().equals("typedef") && tokens.get(pos+1).text.equals("__builtin_va_list")) {
                next(); next(); opaque.add(name()); require(";"); continue;
            }
            boolean enumAlias=object && pos+3<tokens.size() && peek().equals("typedef")
                    && tokens.get(pos+1).text.equals("enum")
                    && (tokens.get(pos+2).text.equals("{") || tokens.get(pos+3).text.equals("{"));
            if (enumAlias) next();
            else if (native128 && take("typedef")) { typedef(); continue; }
            boolean externEnum=object && peek().equals("extern") && pos+3<tokens.size()
                    && tokens.get(pos+1).text.equals("enum") && tokens.get(pos+3).text.equals("{");
            if (externEnum) next();
            if (native128 && peek().equals("enum") && pos+2<tokens.size() &&
                    (tokens.get(pos+1).text.equals("{") || tokens.get(pos+2).text.equals("{"))) {
                next();
                String enumName=peek().equals("{") ? null : name();
                require("{");
                BigInteger value=BigInteger.ZERO,low=BigInteger.ZERO,high=BigInteger.ZERO;
                while (!take("}")) {
                    String id=name();
                    if (take("=")) value=folded(expression(0));
                    if (enumerators.put(id,value)!=null) throw error("duplicate enumerator");
                    low=low.min(value); high=high.max(value);
                    value=value.add(ONE);
                    if (!take(",")) { require("}"); break; }
                }
                Type rep=integer;
                if (take("__attribute__")) {
                    require("("); require("("); require("__packed__"); require(")"); require(")");
                    boolean unsigned=low.signum()>=0;
                    int required=Math.max(low.bitLength(),high.bitLength())+(unsigned?0:1);
                    rep=new Type(required<=8 ? 8 : required<=16 ? 16 : required<=32 ? 32 : 128,unsigned);
                }
                if (enumName!=null) enumTypes.put(enumName,rep);
                if (enumAlias) { aliases.put(name(),rep); require(";"); }
                else if (externEnum) data(name(),rep,true,false);
                else require(";");
                continue;
            }
            if (object && (peek().equals("struct") || peek().equals("union") || peek().equals("enum"))
                    && pos+2<tokens.size() && tokens.get(pos+2).text.equals(";")) {
                next(); name(); require(";"); continue;
            }
            boolean externRecord=object && peek().equals("extern") && pos+3<tokens.size()
                    && tokens.get(pos+1).text.equals("struct") && tokens.get(pos+3).text.equals("{");
            if (externRecord) next();
            // Compute layouts on demand when a body accesses a record.
            if (object && (peek().equals("struct") || peek().equals("union") || peek().equals("enum"))
                    && pos+2<tokens.size() && tokens.get(pos+2).text.equals("{")) {
                boolean record=next().equals("struct");
                String tag=name(); require("{");
                if (record) records.put(tag,pos);
                if (packing) packedRecords.add(tag);
                int nesting=1;
                while (nesting!=0) {
                    String tok=next();
                    if (tok.equals("{")) nesting++;
                    else if (tok.equals("}")) nesting--;
                }
                while (take("__attribute__") || take("__attribute")) {
                    require("("); require("(");
                    do {
                        if (take("__packed__") || take("packed")) { packedRecords.add(tag); continue; }
                        if (!take("aligned") && !take("__aligned__")) throw error("unsupported record attribute");
                        require("("); int alignment=folded(expression(0)).intValueExact(); require(")");
                        if (alignment<=0 || Integer.bitCount(alignment)!=1) throw error("invalid record alignment");
                        recordAlign.put(tag,alignment);
                    } while (take(","));
                    require(")"); require(")");
                }
                if (externRecord) data(name(),new Type(-1,false,null,null,tag),true,false);
                else require(";");
                continue;
            }
            weakAttribute=false;
            boolean local=false, external=false;
            String section=null;
            if (object) {
                while (true) {
                    if (take("static")) local=true;
                    else if (take("extern")) external=true;
                    else if (take("inline") || take("__inline__")) continue;
                    else if (take("__attribute__")) {
                        require("("); require("(");
                        do {
                            if (take("section") || take("__section__")) { require("("); section=stringText(); require(")"); }
                            else if (take("__aligned__")) {
                                require("("); int alignment=folded(expression(0)).intValueExact(); require(")");
                                if (alignment<=0 || alignment>32 || Integer.bitCount(alignment)!=1)
                                    throw error("unsupported object alignment");
                            } else functionAttribute();
                        } while (take(","));
                        require(")"); require(")");
                    } else break;
                }
            }
            boolean typeofAlias=external && peek().equals("typeof") && pos+2<tokens.size()
                    && functionAliases.contains(tokens.get(pos+2).text);
            if (typeofAlias || (functionAliases.contains(peek()) && !tokens.get(pos+1).text.equals("*"))) {
                if (typeofAlias) { next(); require("("); }
                Signature sig=aliases.get(next()).callback;
                if (typeofAlias) require(")");
                List<Variable> args=new ArrayList<>();
                for (Type arg:sig.params) args.add(new Variable("$"+args.size(),arg,args.size()));
                do {
                    String symbol=name();
                    if (local) internal.add(symbol);
                    Function old=functions.putIfAbsent(symbol,new Function(symbol,sig.result,args,-1));
                    if (old!=null && !functionType(old).callback.equals(sig)) throw error("conflicting function "+symbol);
                } while (take(","));
                require(";"); continue;
            }
            Type result=type();
            boolean compileError=false;
            while (object && take("__attribute__")) {
                require("("); require("(");
                if (take("__error__")) { balanced("(",")"); compileError=true; }
                else if (take("__section__")) { require("("); section=stringText(); require(")"); }
                else functionAttribute();
                require(")"); require(")");
            }
            while (native128 && take("*")) { result=new Type(128,true,result); qualifiers(); }
            Decl decl=declarator(result);
            String id=decl.id;
            if (compileError) forbidden.add(id);
            if (external && local) throw error("incompatible storage classes for "+id);
            if (object && !peek().equals("(")) {
                if (section!=null && !external && !Set.of(".init.data",".data",".data..cacheline_aligned").contains(section)) throw error("section storage unsupported");
                if (weakAttribute) weak.add(id);
                data(id,decl.type,external,local);
                continue;
            }
            if (externalData.containsKey(id)) throw error("conflicting declaration "+id);
            if (local) internal.add(id);
            require("(");
            List<Variable> params=new ArrayList<>();
            if (!take(")")) {
                if (!(peek().equals("void") && tokens.get(pos+1).text.equals(")") && take("void"))) do {
                    if (object && !params.isEmpty() && take(".")) {
                        require("."); require("."); variadic.add(id); break;
                    }
                    Type t=type(true);
                    if (object && peek().equals("(")) {
                        Decl d=declarator(t);
                        params.add(new Variable(d.id,d.type,params.size()));
                        continue;
                    }
                    if (t.bits==0) throw error("void parameter");
                    String param=object && (peek().equals(",") || peek().equals(")") || peek().equals("[")) ? "$"+params.size() : name();
                    if (object && peek().equals("(")) t=callbackType(t);
                    if (object && peek().equals("[")) {
                        balanced("[","]"); t=new Type(128,true,t);
                    }
                    params.add(new Variable(param,t,params.size()));
                } while (take(","));
                require(")");
            }
            while (object && take("__attribute__")) {
                require("("); require("(");
                if (take("alias") || take("__alias__")) {
                    require("("); String target=stringText(); require(")");
                    if (functionAliasesByName.putIfAbsent(id,target)!=null) throw error("duplicate alias");
                } else functionAttribute();
                require(")"); require(")");
            }
            if (weakAttribute) weak.add(id);
            boolean declaration=object && take(";");
            // Single-image boot profile retains init text for the image lifetime.
            if (section!=null && !declaration && !Set.of(".init.text",".ref.text").contains(section))
                throw error("unsupported function section "+section);
            if (!declaration && params.stream().anyMatch(v->v.name.startsWith("$")))
                throw error("function definitions require parameter names");
            Function fn=new Function(id,result,params,declaration ? -1 : pos);
            Function old=functions.get(id);
            if (old!=null && (!old.result.equals(result) ||
                    !old.params.stream().map(Variable::type).toList().equals(params.stream().map(Variable::type).toList())))
                throw error("conflicting declaration "+id);
            if (declaration) { functions.putIfAbsent(id,fn); continue; }
            if (old!=null && old.start>=0) throw error("duplicate function "+id);
            functions.put(id,fn);
            require("{");
            int depth=1;
            while (depth>0) {
                String t=next();
                if (t.equals("{")) depth++;
                if (t.equals("}")) depth--;
            }
        }
        if (!object && (!functions.containsKey("main") || !functions.get("main").params.isEmpty()))
            throw error("define main with no arguments");
        for (var entry:functionAliasesByName.entrySet()) {
            Function target=functions.get(entry.getValue()),alias=functions.get(entry.getKey());
            if (target==null || target.start<0 || alias.start>=0 || alias.params.size()!=target.params.size()
                    || !alias.result.equals(target.result)) throw error("invalid alias "+entry.getKey());
            if (internal.contains(target.name)) pending.add(target);
            if (!internal.contains(alias.name)) storage.append(".global "+Link128.symbol(alias.name)+"\n");
        }
        List<Body> program=new ArrayList<>();
        for (Function fn:functions.values())
            if (fn.start>=0 && !internal.contains(fn.name)) pending.add(fn);
        Set<String> lowered=new HashSet<>();
        while (!pending.isEmpty()) {
            Function fn=pending.remove();
            if (!lowered.add(fn.name)) continue;
            if (fn.start<0) throw error("undefined static function "+fn.name);
            checkSignature(fn);
            current=fn;
            pos=fn.start;
            slots=fn.params.size();
            scopes.push(new HashMap<>());
            for (Variable v:fn.params) define(v);
            require("{");
            Stmt body=block();
            program.add(new Body(fn,slots,body));
            scopes.pop();
        }
        if (!labels.containsAll(jumps)) throw error("undefined goto label");
        for (String symbol:weak) {
            if (internal.contains(symbol)) throw error("static weak symbol "+symbol);
            storage.append(".weak ").append(Link128.symbol(symbol)).append('\n');
        }
        if (!params.isEmpty()) storage.append(".align16\nNBIT_PARAM_BEGIN:\n").append(params);
        if (!setup.isEmpty()) storage.append(".align16\nNBIT_SETUP_BEGIN:\n").append(setup);
        for (var table:Link128.TABLES) {
            StringBuilder entries=calls.get(table.section());
            if (entries!=null) storage.append(".align16\n"+table.marker()+":\n").append(entries);
        }
        String asm=new NccBackend(bits,native128).generate(program,object ? functions : null,internal,functionAliasesByName)+storage;
        if (!object) return asm;
        // Retain symbol boundaries for selective linking of guest tests.
        return asm.replaceAll("(?m)^(C_[0-9A-F]+|mul|shl|shr|sar|udiv|sdiv):$", "NBIT_PART_$1:\n$1:");
    }

    private void checkSignature(Function fn) {
        if (forbidden.contains(fn.name)) throw error("compile-time error function "+fn.name);
        if (variadic.contains(fn.name) && fn.start>=0) throw error("variadic definition unsupported for "+fn.name);
        if (fn.result.bits<0 || fn.params.stream().anyMatch(v->v.type.bits<0 && layout(v.type).size!=16))
            throw error("aggregate ABI not implemented for "+fn.name);
    }
    private void define(Variable v) {
        if (scopes.peek().putIfAbsent(v.name,v)!=null) throw error("duplicate variable "+v.name);
    }
    private Stmt block() {
        List<Stmt> code=new ArrayList<>();
        while (!take("}")) code.add(statement());
        return new Stmt("block",null,code);
    }
    private Expr condition() {
        require("("); Expr test=value(expression(0)); require(")"); return test;
    }
    private String stringText() {
        if (!peek().startsWith("\"")) throw error("expected string");
        StringBuilder text=new StringBuilder();
        while (peek().startsWith("\"")) {
            String token=next();
            if (token.length()<2) throw error("unterminated string");
            text.append(token,1,token.length()-1);
        }
        return text.toString();
    }

    private String quotedTokens() { return stringText().replaceAll("\\s+",""); }

    private byte[] literalBytes(String text) {
        var bytes=new java.io.ByteArrayOutputStream();
        for (int i=0;i<text.length();) {
            int c=text.codePointAt(i);
            i+=Character.charCount(c);
            if (c!='\\') {
                bytes.writeBytes(Character.toString(c).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                continue;
            }
            if (i==text.length()) throw error("missing escaped character");
            char e=text.charAt(i++);
            if (e=='x' || (e>='0' && e<='7')) {
                int radix=e=='x'?16:8;
                if (radix==8) i--;
                int start=i;
                while (i<text.length() && (radix==16 || i-start<3) && Character.digit(text.charAt(i),radix)>=0) i++;
                if (start==i) throw error("missing escape digits");
                int value=new BigInteger(text.substring(start,i),radix).intValueExact();
                if (value>255) throw error("escape exceeds byte");
                bytes.write(value);
            } else bytes.write(switch(e) {
                case 'n' -> 10; case 'r' -> 13; case 't' -> 9; case 'a' -> 7;
                case 'b' -> 8; case 'f' -> 12; case 'v' -> 11;
                case '\\','\'','"','?' -> e;
                default -> throw error("unsupported escape");
            });
        }
        return bytes.toByteArray();
    }

    private int literalSerial;
    private String stringObject() { return stringObject(stringText()); }
    private String stringObject(String text) {
        String id="$str"+literalSerial++;
        storage.append(Link128.symbol(id)).append(":\n");
        for (byte b:literalBytes(text)) storage.append(".scalar 8 ").append(b&255).append('\n');
        storage.append(".scalar 8 0\n");
        return id;
    }

    // Single-register CSR templates and memory barriers. Reject other constraints.
    private Stmt assembly() {
        if (!take("volatile")) take("__volatile__");
        require("(");
        String template=quotedTokens();
        Expr input=null,output=null;
        if (take(":")) {
            if (peek().startsWith("\"")) {
                if (!quotedTokens().equals("=r")) throw error("unsupported asm output");
                require("("); output=expression(0); require(")");
                if (!output.op.equals("load") || output.type.bits!=128) throw error("expected word local");
            }
            if (take(":")) {
                if (peek().startsWith("\"")) {
                    if (!quotedTokens().equals("r")) throw error("unsupported asm input");
                    require("("); input=value(expression(0)); require(")");
                }
                if (take(":") && !quotedTokens().equals("memory")) throw error("unsupported asm clobber");
            }
        }
        require(")"); require(";");
        for (String name:Board128.CSR) {
            String csr=name.toLowerCase(Locale.ROOT);
            if (template.equals("mfsr"+csr+",%0") && output!=null && input==null)
                return new Stmt("eval",new Expr("store",output.type,output.data,
                        new Expr("csrRead",output.type,csr)));
            if (template.equals("mtsr"+csr+",%0") && input!=null && output==null)
                return new Stmt("eval",new Expr("csrWrite",new Type(0,false),csr,input));
        }
        if (output==null && template.isEmpty()) return new Stmt("eval",input);
        if (input==null && output==null && Set.of("fence","wfi","nop").contains(template))
            return new Stmt(template,null);
        throw error("unsupported inline assembly "+template);
    }
    private Expr initLocal(Variable v) {
        Layout layout=layout(v.type);
        Expr addr=new Expr("address",new Type(128,true,v.type),v);
        Expr result=new Expr("clearRecord",addr.type,layout.size,addr);
        if (layout.size==0) { recordValues(v.type,0,new TreeMap<>()); return result; }
        return initMembers(layout,addr,result,0);
    }
    private Expr initMembers(Layout layout,Expr addr,Expr result,int offset) {
        require("{");
        var fields=new ArrayList<>(layout.fields.entrySet());
        int index=0;
        while (!take("}")) {
            if (take(".")) {
                String id=name(); require("=");
                index=0;
                while (index<fields.size() && !fields.get(index).getKey().equals(id)) index++;
            }
            if (index>=fields.size()) throw error("unknown initializer field");
            Field f=fields.get(index++).getValue();
            if (f.type.tag!=null && f.count==0 && peek().equals("{")) {
                result=initMembers(layout(f.type),addr,result,offset+f.offset);
                if (!take(",")) { require("}"); break; }
                continue;
            }
            if (f.type.bits<1 || f.count!=0) throw error("unsupported local member initializer");
            Expr location=new Expr("+",new Type(128,true,f.type),null,addr,
                    constant(BigInteger.valueOf(offset+f.offset),new Type(128,true)));
            Expr put=new Expr(f.width==0 ? "put" : "bitStore",f.type,f,location,cast(expression(0),f.type));
            result=new Expr("comma",f.type,null,result,put);
            if (!take(",")) { require("}"); break; }
        }
        return new Expr("comma",addr.type,null,result,addr);
    }

    private int switches;
    private final Set<String> labels=new HashSet<>(), jumps=new HashSet<>();
    private String localLabel(String name) { return "G_"+Link128.symbol(current.name)+"_"+Link128.symbol(name); }
    private Stmt statement() {
        if (object && take("__auto_type")) {
            String id=name(); require("=");
            Expr init=value(expression(0)); require(";");
            Variable var=new Variable(id,init.type,slots++);
            define(var);
            return new Stmt("eval",new Expr("store",init.type,var,init));
        }
        if (object && take("goto")) {
            String label=localLabel(name()); require(";"); jumps.add(label);
            return new Stmt("goto",new Expr("label",integer,label));
        }
        if (object && take("__attribute__")) {
            require("("); require("("); require("__fallthrough__"); require(")"); require(")"); require(";");
            return new Stmt("block",null);
        }
        if (object && take("switch")) {
            Expr key=condition(); require("{");
            switches++; scopes.push(new HashMap<>());
            List<Stmt> cases=new ArrayList<>();
            Set<BigInteger> keys=new HashSet<>();
            boolean fallback=false;
            while (!take("}")) {
                Expr match=null;
                if (take("case")) {
                    BigInteger number=folded(cast(expression(0),promote(key.type)));
                    if (!keys.add(number)) throw error("duplicate case");
                    match=constant(number,key.type);
                } else {
                    require("default");
                    if (fallback) throw error("duplicate default");
                    fallback=true;
                }
                require(":");
                List<Stmt> body=new ArrayList<>();
                while (!Set.of("case","default","}").contains(peek())) body.add(statement());
                cases.add(new Stmt("case",match,body));
            }
            scopes.pop(); switches--;
            return new Stmt("switch",key,cases);
        }
        if (object && pos+1<tokens.size() && tokens.get(pos+1).text.equals(":")) {
            String label=localLabel(name()); require(":");
            if (!labels.add(label)) throw error("duplicate label");
            return new Stmt("label",new Expr("label",integer,label));
        }
        if (object && take("extern")) {
            Type t=type(); data(name(),t,true,false);
            return new Stmt("block",null);
        }
        if (object && take("_Static_assert")) {
            require("(");
            if (folded(expression(0)).signum()==0) throw error("static assertion failed");
            if (take(",")) stringText();
            require(")"); require(";");
            return new Stmt("block",null);
        }
        if (object && take("static")) {
            while (take("__attribute__")) {
                require("("); require("("); require("__unused__"); require(")"); require(")");
            }
            Type t=type(); dataAttributes(); String id=name();
            String label="$static"+pos;
            data(label,t,false,true);
            if (scopes.peek().putIfAbsent(id,new Variable(label,t,-1))!=null)
                throw error("duplicate static local");
            return new Stmt("block",null);
        }
        if (object && (take("asm") || take("__asm__"))) return assembly();
        if (take("{")) {
            scopes.push(new HashMap<>());
            Stmt body=block();
            scopes.pop();
            return body;
        }
        if (take("return")) {
            Expr e=peek().equals(";") ? null : sequence();
            if ((e==null)!=(current.result.bits==0)) throw error("return type mismatch");
            require(";");
            return new Stmt("return",e==null ? null : cast(e,current.result));
        }
        if (take("if")) {
            Expr test=condition();
            Stmt yes=statement();
            return new Stmt("if",test,yes,take("else") ? statement() : new Stmt("block",null));
        }
        if (object && take("do")) {
            loops++; Stmt body=statement(); loops--;
            require("while"); Expr test=condition(); require(";");
            return new Stmt("do",test,body);
        }
        if (take("while")) {
            Expr test=condition();
            loops++; Stmt body=statement(); loops--;
            return new Stmt("loop",test,body,new Stmt("block",null));
        }
        if (take("for")) {
            require("("); scopes.push(new HashMap<>());
            Stmt init=statement();
            Expr test=peek().equals(";") ? constant(ONE,integer) : value(expression(0));
            require(";");
            Stmt update=new Stmt("eval",peek().equals(")") ? null : sequence());
            require(")");
            loops++; Stmt body=statement(); loops--;
            scopes.pop();
            return new Stmt("block",null,init,new Stmt("loop",test,body,update));
        }
        if (peek().equals("break") || peek().equals("continue")) {
            if (loops==0 && (switches==0 || peek().equals("continue"))) throw error("outside a loop");
            String op=next(); require(";"); return new Stmt(op,null);
        }
        if (startsType()) {
            int begin=pos;
            Type t=type();
            Type base=t;
            for (int j=pos-1;object && j>=begin && base.target!=null;j--) {
                String tok=tokens.get(j).text;
                if (tok.equals("*")) base=base.target;
                else if (!Set.of("const","volatile","__restrict","restrict").contains(tok)) break;
            }
            if (native128 && peek().equals("(")) {
                Decl d=declarator(t);
                Variable v=new Variable(d.id,d.type,slots++);
                define(v);
                Expr init=take("=") ? new Expr("store",d.type,v,cast(expression(0),d.type)) : null;
                require(";");
                return new Stmt("eval",init);
            }
            while (object && take("__attribute__")) { require("("); require("("); require("__unused__"); require(")"); require(")"); }
            if (object && pos+1<tokens.size() && tokens.get(pos+1).text.equals("[")) {
                String id=name(); require("[");
                int count=folded(expression(0)).intValueExact(); require("]"); require(";");
                if (count<1 || !Set.of(8,16,32,64,128).contains(t.bits)) throw error("unsupported array");
                int size=Math.multiplyExact(count,t.bits/8);
                String tag="$array"+pos;
                layouts.put(tag,new Layout(size,t.bits/8,Map.of()));
                define(new Variable(id,new Type(-1,false,t,null,tag),slots));
                slots=Math.addExact(slots,Math.addExact(size,15)/16);
                return new Stmt("block",null);
            }
            if (t.tag!=null) {
                if (layout(t).align>16) throw error("over-aligned stack object");
                int size=layout(t).size;
                Variable record=new Variable(name(),t,slots);
                define(record);
                slots=Math.addExact(slots,Math.addExact(size,15)/16);
                Expr init=take("=") ? initLocal(record) : null;
                require(";");
                return new Stmt("eval",init);
            }
            if (t.bits==0) throw error("void variable");
            List<Stmt> code=new ArrayList<>();
            boolean first=true;
            do {
                Type item=first?t:base;
                first=false;
                while (object && take("*")) { item=new Type(128,true,item); qualifiers(); }
                Variable var=new Variable(name(),item,slots++);
                define(var);
                if (take("=")) code.add(new Stmt("eval",new Expr("store",item,var,cast(expression(0),item))));
            } while (take(","));
            require(";");
            return new Stmt("block",null,code);
        }
        Expr e=peek().equals(";") ? null : sequence();
        require(";");
        return new Stmt("eval",e);
    }

    private Expr value(Expr e) {
        if (e.type.bits<0) throw error("aggregate value unsupported");
        if (e.type.bits==0) throw error("void expression used as a value");
        return e;
    }
    private Expr cast(Expr e,Type to) {
        value(e);
        if (to==boolType && e.type!=to) return new Expr("!",to,null,new Expr("!",integer,null,e));
        Expr raw=e;
        if (e.op.equals("cast") && e.type.target!=null && e.type.target.bits==0) raw=e.child(0);
        if (to.callback!=null && !to.equals(e.type) && !(raw.op.equals("constant") && BigInteger.ZERO.equals(raw.data)))
            throw error("incompatible callback");
        return e.type.equals(to) ? e : new Expr("cast",to,null,e);
    }
    private Type promote(Type t) { return t.bits<integer.bits ? integer : t; }
    private Expr constant(BigInteger n,Type t) { return new Expr("constant",t,n); }
    // Evaluate integer constant expressions at the target's widths.
    private BigInteger folded(Expr e) {
        if (e.op.equals("constant")) return (BigInteger)e.data;
        if (e.args.isEmpty() || e.type.bits<=0) throw error("expected integer constant");
        BigInteger a=folded(e.child(0));
        if (e.op.equals("select")) return folded(e.child(a.signum()!=0 ? 1 : 2));
        BigInteger b=e.args.size()==2 ? folded(e.child(1)) : BigInteger.ZERO;
        BigInteger n=switch (e.op) {
            case "cast","u+" -> a;
            case "||" -> a.signum()!=0 || b.signum()!=0 ? ONE : BigInteger.ZERO;
            case "&&" -> a.signum()!=0 && b.signum()!=0 ? ONE : BigInteger.ZERO;
            case "==" -> a.equals(b) ? ONE : BigInteger.ZERO;
            case "!=" -> !a.equals(b) ? ONE : BigInteger.ZERO;
            case "<" -> a.compareTo(b)<0 ? ONE : BigInteger.ZERO;
            case ">" -> a.compareTo(b)>0 ? ONE : BigInteger.ZERO;
            case "<=" -> a.compareTo(b)<=0 ? ONE : BigInteger.ZERO;
            case ">=" -> a.compareTo(b)>=0 ? ONE : BigInteger.ZERO;
            case "!" -> a.signum()==0 ? ONE : BigInteger.ZERO;
            case "u-" -> a.negate();
            case "u~" -> a.not();
            case "+" -> a.add(b);
            case "-" -> a.subtract(b);
            case "*" -> a.multiply(b);
            case "/","%" -> {
                if (b.signum()==0) throw error("division by zero");
                yield e.op.equals("/") ? a.divide(b) : a.remainder(b);
            }
            case "|" -> a.or(b);
            case "&" -> a.and(b);
            case "^" -> a.xor(b);
            case "<<",">>" -> {
                if (b.signum()<0 || b.compareTo(BigInteger.valueOf(e.type.bits))>=0)
                    throw error("invalid shift count");
                yield e.op.equals("<<") ? a.shiftLeft(b.intValue()) : a.shiftRight(b.intValue());
            }
            default -> throw error("unsupported constant expression "+e.op);
        };
        BigInteger modulus=ONE.shiftLeft(e.type.bits);
        n=n.mod(modulus);
        return !e.type.unsigned && n.testBit(e.type.bits-1) ? n.subtract(modulus) : n;
    }

    private Expr literal(String token) {
        String s=token.toLowerCase(Locale.ROOT);
        String digits=s.replaceFirst("(u(ll?)?|ll?u?)$","");
        String suffix=s.substring(digits.length());
        int radix=digits.startsWith("0x") ? 16 : digits.startsWith("0b") ? 2 : digits.startsWith("0") ? 8 : 10;
        BigInteger n;
        try { n=new BigInteger(radix==16 || radix==2 ? digits.substring(2) : digits,radix); }
        catch (NumberFormatException ex) { throw error("invalid literal "+token); }
        int size=suffix.contains("l") ? (native128 ? 128 : 64) : integer.bits;
        boolean u=suffix.contains("u");
        if (!u && radix!=10 && n.bitLength()==size) u=true;
        if (n.bitLength()>(u ? size : size-1)) size=native128 ? 128 : Math.min(64,bits);
        if (!u && radix!=10 && n.bitLength()==size) u=true;
        if (n.bitLength()>(u ? size : size-1)) size=bits;
        if (n.bitLength()>bits || size>bits) throw error("literal exceeds CPU width");
        return constant(n,new Type(size,u || n.bitLength()==bits));
    }

    private Expr sequence() {
        Expr e=expression(0);
        while (object && take(",")) {
            Expr next=expression(0); e=new Expr("comma",next.type,null,e,next);
        }
        return e;
    }

    private Expr expression(int min) {
        Expr left=unary();
        for (;;) {
            if (object && min<=1 && take("?")) {
                Expr yes=value(expression(0)); require(":");
                Expr no=value(expression(1));
                Type t;
                if (yes.type.equals(no.type) && yes.type.bits>=integer.bits) t=yes.type;
                else if (yes.type.target!=null && no.type.target!=null && (yes.type.target.bits==0 || no.type.target.bits==0)) t=new Type(128,true,new Type(0,false));
                else if (yes.type.target!=null || no.type.target!=null) throw error("incompatible conditional pointers");
                else {
                    Type x=promote(yes.type),y=promote(no.type);
                    t=x.bits==y.bits ? new Type(x.bits,x.unsigned||y.unsigned) : x.bits>y.bits ? x : y;
                }
                left=new Expr("select",t,null,value(left),cast(yes,t),cast(no,t));
                continue;
            }
            int level=0;
            while (level<OPS.size() && !(" "+OPS.get(level)+" ").contains(" "+peek()+" ")) level++;
            if (level==OPS.size() || level<min) return left;
            String op=next();
            Expr right=expression(level==0 ? 0 : level+1);
            if (level==0) {
                if (object && op.equals("=") && left.op.equals("record") && right.op.equals("record")
                        && left.type.equals(right.type)) {
                    left=new Expr("copyRecord",left.type,layout(left.type).size,left.child(0),right.child(0));
                    continue;
                }
                if (left.op.equals("bitField") && op.equals("=")) {
                    left=new Expr("bitStore",left.type,left.data,left.child(1),cast(right,left.type));
                    continue;
                }
                if (left.op.equals("deref")) {
                    Expr addr=left.child(0);
                    if (!op.equals("=")) {
                        // Evaluate an address with side effects only once, before the RHS.
                        Variable temp=new Variable("$addr",addr.type,slots++);
                        addr=new Expr("store",addr.type,temp,addr);
                        Expr old=new Expr("deref",left.type,null,new Expr("load",addr.type,temp));
                        right=binary(op.substring(0,op.length()-1),old,right);
                    }
                    left=new Expr("put",left.type,null,addr,cast(right,left.type));
                    continue;
                }
                if (!left.op.equals("load")) throw error("assignment requires a variable");
                if (!op.equals("=")) right=binary(op.substring(0,op.length()-1),left,right);
                left=new Expr("store",left.type,left.data,cast(right,left.type));
            } else left=binary(op,left,right);
        }
    }

    private Expr binary(String op,Expr a,Expr b) {
        Type x=promote(value(a).type), y=promote(value(b).type);
        if (x.target!=null && (op.equals("+") || op.equals("-"))) {
            if (op.equals("-") && x.target.equals(y.target)) {
                int stride=x.target.bits<0 ? layout(x.target).size : Math.max(1,x.target.bits/8);
                if (stride<1) throw error("invalid pointer stride");
                Type diff=new Type(bits,false);
                Expr delta=new Expr("-",diff,null,cast(a,diff),cast(b,diff));
                return new Expr("/",diff,null,delta,constant(BigInteger.valueOf(stride),diff));
            }
            if (y.target!=null || (!object && x.target.bits==0) || (x.target.bits>0 && x.target.bits%8!=0)) throw error("invalid pointer arithmetic");
            Type word=new Type(128,true);
            Expr scaled=new Expr("*",word,null,cast(b,word),constant(BigInteger.valueOf(x.target.bits<0 ? layout(x.target).size : Math.max(1,x.target.bits/8)),word));
            return new Expr(op,x,null,a,scaled);
        }
        if ((x.target!=null || y.target!=null) && !Set.of("==","!=","<",">","<=",">=","&&","||").contains(op))
            throw error("unsupported pointer operation");
        if (op.equals("&&") || op.equals("||")) return new Expr(op,integer,null,a,b);
        if (op.equals("<<") || op.equals(">>")) return new Expr(op,x,null,cast(a,x),cast(b,y));
        Type common=x.bits==y.bits ? new Type(x.bits,x.unsigned||y.unsigned) : x.bits>y.bits ? x : y;
        boolean cmp=Set.of("==","!=","<",">","<=",">=").contains(op);
        return new Expr(op,cmp ? integer : common,null,cast(a,common),cast(b,common));
    }

    private Expr change(Expr e,String op,boolean post) {
        Type item=e.type.target;
        BigInteger step=item==null ? ONE : BigInteger.valueOf(item.bits<0 ? layout(item).size : Math.max(1,item.bits/8));
        if (e.op.equals("deref"))
            return new Expr(post ? "postMem" : "preMem",e.type,op.equals("++") ? step : step.negate(),e.child(0));
        if (!e.op.equals("load")) throw error("increment requires a variable");
        return new Expr(post ? "post" : "pre",e.type,e.data,e,constant(op.equals("++") ? step : step.negate(),e.type));
    }
    private Expr unary() {
        if (object && take("__builtin_choose_expr")) {
            require("("); boolean select=folded(expression(0)).signum()!=0;
            require(","); Expr yes=expression(0); require(","); Expr no=expression(0); require(")");
            return postfix(select ? yes : no);
        }
        if (object && take("__builtin_mul_overflow")) {
            require("("); Expr x=expression(0); require(","); Expr y=expression(0);
            require(","); Expr ptr=expression(0); require(")");
            Type t=ptr.type.target;
            if (t==null || t.bits<=0 || t.bits>=128 || x.type.unsigned || y.type.unsigned ||
                    x.type.bits+y.type.bits>128 && !(y.op.equals("constant") &&
                    ((BigInteger)y.data).bitLength()+1+x.type.bits<=128))
                throw error("unsupported checked multiplication widths");
            Type wide=new Type(128,false);
            return new Expr("checkedMul",integer,t,ptr,binary("*",cast(x,wide),cast(y,wide)));
        }
        if (object && take("__builtin_return_address")) {
            require("("); require("0"); require(")");
            return new Expr("returnAddress",new Type(128,true,new Type(0,false)),null);
        }
        if (object && take("__builtin_constant_p")) {
            require("("); Expr operand=expression(0); require(")");
            return constant(operand.op.equals("constant") ? ONE : BigInteger.ZERO,integer);
        }
        if (object && take("__builtin_types_compatible_p")) {
            require("("); Type one=type(); require(","); Type two=type(); require(")");
            return constant(one.equals(two)?ONE:BigInteger.ZERO,integer);
        }
        if (object && take("_Generic")) {
            require("("); Type control=expression(0).type;
            Expr selected=null,fallback=null;
            while (take(",")) {
                Type match=take("default") ? null : type();
                require(":"); Expr arm=expression(0);
                if (match==null) fallback=arm;
                else if (control.equals(match)) {
                    if (selected!=null && !selected.equals(arm)) throw error("ambiguous generic association");
                    selected=arm;
                }
            }
            require(")");
            if (selected==null) selected=fallback;
            if (selected==null) throw error("no matching generic association");
            return postfix(selected);
        }
        if (object && take("__builtin_expect")) {
            require("("); Expr actual=expression(0); require(","); folded(expression(0)); require(")");
            return cast(actual,new Type(128,false));
        }
        if (object && take("__alignof__")) {
            require("("); Type t=type(); require(")");
            int alignment=t.bits<0 ? layout(t).align : Math.max(1,t.bits/8);
            return constant(BigInteger.valueOf(alignment),new Type(128,true));
        }
        if (object && take("__builtin_offsetof")) {
            require("("); Type t=type(); require(",");
            Field f=layout(t).fields.get(name());
            if (f==null || f.width!=0) throw error("invalid offsetof member");
            require(")");
            return constant(BigInteger.valueOf(f.offset),new Type(128,true));
        }
        if (native128 && take("sizeof")) {
            boolean grouped=take("(");
            if (grouped && object && peek().equals("struct") && tokens.get(pos+1).text.equals("{")) {
                // GNU compile-time assertions use an anonymous zero-width bit field.
                next(); require("{"); require("int"); require(":");
                if (folded(expression(0)).signum()!=0) throw error("invalid anonymous bit-field assertion");
                require(";"); require("}"); require(")");
                return constant(BigInteger.ZERO,new Type(128,true));
            }
            if (grouped && object && peek().startsWith("\"")) {
                int size=literalBytes(stringText()).length+1; require(")");
                return constant(BigInteger.valueOf(size),new Type(128,true));
            }
            if (grouped && object && tokens.get(pos+1).text.equals(")")) {
                for (var scope:scopes) {
                    Variable v=scope.get(peek());
                    if (v==null) continue;
                    if (v.type.tag==null || !v.type.tag.startsWith("$array")) break;
                    next(); require(")");
                    return constant(BigInteger.valueOf(layout(v.type).size),new Type(128,true));
                }
            }
            if (grouped && arrays.contains(peek()) && tokens.get(pos+1).text.equals(")") &&
                    scopes.stream().noneMatch(scope->scope.containsKey(peek()))) {
                Integer size=arraySizes.get(next()); require(")");
                if (size==null) throw error("incomplete array size");
                return constant(BigInteger.valueOf(size),new Type(128,true));
            }
            Type t;
            if (grouped && startsType()) t=type();
            else {
                unevaluated++;
                Expr operand=grouped ? expression(0) : unary();
                unevaluated--;
                if (operand.op.equals("arrayMember")) {
                    if (grouped) require(")");
                    return constant(BigInteger.valueOf((Integer)operand.data),new Type(128,true));
                }
                t=operand.type;
            }
            if (grouped) require(")");
            return constant(BigInteger.valueOf(t.bits<0 ? layout(t).size : (t.bits+7)/8),new Type(128,true));
        }
        if (native128 && take("*")) {
            Expr ptr=unary();
            if (ptr.type.callback!=null) return ptr;
            Type t=ptr.type.target;
            if (unevaluated>0 && t!=null && t.bits==0) return new Expr("deref",t,null,ptr);
            if (t!=null && t.tag!=null) return new Expr("record",t,null,ptr);
            if (t==null || !Set.of(1,8,16,32,64,128).contains(t.bits)) throw error("unsupported dereference");
            return new Expr("deref",t,null,ptr);
        }
        if (native128 && take("&")) {
            Expr var=unary();
            if (var.op.equals("symbol")) return var;
            if (var.op.equals("record") || var.op.equals("arrayMember")) return var.child(0);
            if (var.op.equals("deref")) return var.child(0);
            if (!var.op.equals("load")) throw error("expected addressable local");
            return new Expr("address",new Type(128,true,var.type),var.data);
        }
        if (peek().equals("++") || peek().equals("--")) {
            String op=next(); return change(unary(),op,false);
        }
        if (Set.of("!","~","-","+").contains(peek())) {
            String op=next();
            Expr e=value(unary());
            if (op.equals("!")) return new Expr("!",integer,null,e);
            e=cast(e,promote(e.type));
            return op.equals("+") ? e : new Expr("u"+op,e.type,null,e);
        }
        Expr e;
        if (object && peek().startsWith("\""))
            e=new Expr("symbol",new Type(128,true,new Type(8,false)),stringObject());
        else if (object && peek().startsWith("'")) {
            String token=next();
            byte[] bytes=literalBytes(token.substring(1,token.length()-1));
            if (bytes.length!=1) throw error("expected single byte character");
            e=constant(BigInteger.valueOf(bytes[0]&255),integer);
        } else if (take("(")) {
            if (object && take("{")) {
                scopes.push(new HashMap<>());
                Stmt body=block();
                scopes.pop(); require(")");
                Stmt last=body.children.isEmpty() ? null : body.children.get(body.children.size()-1);
                Type result=last!=null && last.op.equals("eval") && last.expr!=null ? last.expr.type : new Type(0,false);
                return postfix(new Expr("statement",result,body));
            }
            if (startsType()) {
                Type t=type(); require(")");
                if (object && t.tag!=null && peek().equals("{")) {
                    Variable v=new Variable("$compound"+pos,t,slots);
                    if (layout(t).align>16) throw error("over-aligned compound literal");
                    slots=Math.addExact(slots,Math.addExact(layout(t).size,15)/16);
                    return postfix(new Expr("record",t,null,initLocal(v)));
                }
                if (object && t.bits==0) return new Expr("discard",t,null,unary());
                if (t.bits==0) throw error("void cast unsupported");
                return cast(unary(),t);
            }
            e=sequence(); require(")");
        } else if (Character.isDigit(peek().charAt(0))) e=literal(next());
        else {
            String id=name();
            Variable var=null;
            for (Map<String,Variable> scope:scopes) if ((var=scope.get(id))!=null) break;
            if (var!=null && var.slot<0) { id=var.name; var=null; }
            Function fn=functions.get(id);
            if (object && id.equals("__func__") && current!=null)
                e=new Expr("symbol",new Type(128,true,new Type(8,false)),stringObject(current.name));
            else if (var!=null && var.type.tag!=null && var.type.tag.startsWith("$array"))
                e=new Expr("address",new Type(128,true,var.type.target),var);
            else if (var!=null && var.type.tag!=null)
                e=new Expr("record",var.type,null,new Expr("address",new Type(128,true,var.type),var));
            else if (var!=null) e=new Expr("load",var.type,var);
            else if (externalData.containsKey(id)) {

                Type t=externalData.get(id);
                if (t.bits<0 && t.tag==null && !arrays.contains(id)) throw error("aggregate access unsupported");
                Expr address=new Expr("symbol",new Type(128,true,t),id);
                e=arrays.contains(id) ? address : new Expr(t.tag!=null ? "record" : "deref",t,null,address);
            } else if (fn!=null && (native128 || peek().equals("("))) {
                checkSignature(fn);
                if (internal.contains(id)) pending.add(fn);
                e=new Expr("symbol",functionType(fn),id);
            } else if (enumerators.containsKey(id)) return constant(enumerators.get(id),integer);
            else throw error(peek().equals("(") ? "unknown function "+id : "undeclared variable "+id);
        }
        return postfix(e);
    }
    private Expr postfix(Expr e) {
        while (object) {
            if (take("[")) {
                Expr index=expression(0); require("]");
                if (e.op.equals("record") && e.type.tag.startsWith("$array"))
                    e=cast(e.child(0),new Type(128,true,e.type.target));
                if (e.type.target==null) throw error("subscript needs pointer");
                e=new Expr(e.type.target.tag!=null ? "record" : "deref",e.type.target,null,binary("+",e,index));
                continue;
            }
            Expr ptr;
            if (take(".")) {
                if (!e.op.equals("record")) throw error("expected record");
                ptr=e.child(0);
            } else if (peek().equals("-") && tokens.get(pos+1).text.equals(">")) {
                pos+=2; ptr=e;
            } else break;
            Field field=layout(ptr.type.target).fields.get(name());
            if (field==null) throw error("unknown record field");
            Type addr=new Type(128,true,field.type);
            Expr location=new Expr("+",addr,null,ptr,constant(BigInteger.valueOf(field.offset),new Type(128,true)));
            e=field.count!=0 ? new Expr("arrayMember",addr,field.count*(field.type.tag==null ? (field.type.bits+7)/8 : layout(field.type).size),location) : new Expr(field.type.tag==null ? "deref" : "record",field.type,null,location);
            if (field.width!=0) {
                e=binary(">>",e,constant(BigInteger.valueOf(field.shift),integer));
                e=binary("&",e,constant(ONE.shiftLeft(field.width).subtract(ONE),field.type));
                e=new Expr("bitField",field.type,field,e,location);
            }
        }
        if (take("(")) {
            Signature sig=e.type.callback;
            if (sig==null) throw error("expected callable");
            List<Expr> args=new ArrayList<>();
            if (!take(")")) {
                do { args.add(expression(0)); } while (take(","));
                require(")");
            }
            boolean extra=e.op.equals("symbol") && variadic.contains(e.data);
            if (args.size()<sig.params.size() || (!extra && args.size()!=sig.params.size()))
                throw error("wrong argument count");
            for (int i=0;i<args.size();i++) {
                Type expected=i<sig.params.size() ? sig.params.get(i) : promote(value(args.get(i)).type);
                Expr arg=args.get(i);
                if (expected.bits<0) {
                    if (!arg.op.equals("record") || !arg.type.equals(expected) || layout(expected).size!=16)
                        throw error("expected one-word record argument");
                    args.set(i,new Expr("deref",new Type(128,true),null,arg.child(0)));
                } else args.set(i,cast(arg,expected));
            }
            if (e.op.equals("symbol")) e=new Expr("call",sig.result,functions.get(e.data),args);
            else e=new Expr("indirect",sig.result,e,args);
            if (object) return postfix(e);
        }
        if (peek().equals("++") || peek().equals("--")) return change(e,next(),true);
        return e;
    }
}
