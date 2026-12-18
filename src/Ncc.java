import java.math.BigInteger;
import java.util.*;
import java.util.regex.*;
import static java.math.BigInteger.ONE;

/** Freestanding integer C frontend. The typed expression and statement records
 * are the intermediate representation consumed by NccBackend. */
public final class Ncc {
    record Type(int bits, boolean unsigned, Type target) {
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
        "(?s)\\s+|//[^\\n]*|/\\*.*?\\*/|[a-zA-Z_]\\w*|[0-9]\\w*|<<=|>>=|\\+\\+|--|<<|>>|&&|\\|\\||[+*/%<>=!&|^-]=|.");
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
    private final Map<String,BigInteger> enumerators=new HashMap<>();
    private final Map<String,Type> externalData=new HashMap<>();
    private final Map<String,Type> aliases=new HashMap<>();
    private final Set<String> opaque=new HashSet<>();
    private boolean startsType() { return TYPES.contains(peek()) || aliases.containsKey(peek()); }
    private void balanced(String open,String close) {
        require(open);
        int depth=1;
        while (depth>0) {
            String t=next();
            if (t.equals(open)) depth++;
            if (t.equals(close)) depth--;
        }
    }
    private void typedef() {
        if (peek().equals("struct") || peek().equals("union")) {
            next();
            if (!peek().equals("{")) name();
            if (peek().equals("{")) balanced("{","}");
            while (take("*")) {}
            opaque.add(name()); require(";"); return;
        }
        if (opaque.contains(peek())) {
            next(); opaque.add(name()); require(";"); return;
        }
        Type t=type();
        if (take("(")) {
            require("*"); opaque.add(name()); require(")");
            balanced("(",")"); require(";"); return;
        }
        String key=name();
        if (take("__attribute__")) {
            require("("); require("("); require("aligned"); require("(");
            if (!take(Integer.toString(t.bits/8))) throw error("unsupported non-natural alignment");
            require(")"); require(")"); require(")");
        }
        Type old=aliases.putIfAbsent(key,t);
        if (old!=null && !old.equals(t)) throw error("conflicting typedef "+key);
        require(";");
    }
    private Type type() {
        if (native128) while (take("const") || take("volatile") || take("__restrict")) {}
        if (native128 && (peek().equals("struct") || peek().equals("union") || opaque.contains(peek()))) {
            if (take("struct") || take("union")) name(); else next();
            if (!take("*")) return new Type(-1,false);
            Type ptr=new Type(bits,true,new Type(0,false));
            while (take("*")) ptr=new Type(bits,true,ptr);
            return ptr;
        }
        Type t=aliases.containsKey(peek()) ? aliases.get(next()) : scalar();
        while (native128 && take("*")) t=new Type(128,true,t);
        return t;
    }
    private Type scalar() {
        if (native128 && take("_Bool")) return new Type(1,true);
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
        do {
            require("__builtin_types_compatible_p"); require("(");
            Function a=typeofFunction(); require(","); Function b=typeofFunction(); require(")");
            if (!a.result.equals(b.result) || !a.params.stream().map(Variable::type).toList()
                    .equals(b.params.stream().map(Variable::type).toList()))
                throw error("incompatible functions "+a.name+" and "+b.name);
        } while (take("&&"));
        if (take(",")) {
            require("\"");
            while (!take("\"")) next();
        }
        require(")"); require(";");
    }

    // Collect all signatures before parsing bodies to allow mutual recursion.
    private String compile() {
        while (!peek().equals("<end>")) {
            if (take(";")) continue;
            if (object && take("_Static_assert")) { typeAssertion(); continue; }
            if (native128 && take("typedef")) { typedef(); continue; }
            if (native128 && take("enum")) {
                if (!peek().equals("{")) name();
                require("{");
                BigInteger value=BigInteger.ZERO;
                while (!take("}")) {
                    String id=name();
                    if (take("=")) {
                        boolean negative=take("-");
                        Expr literal=literal(next());
                        value=(BigInteger)literal.data;
                        if (negative) value=value.negate();
                    }
                    if (enumerators.put(id,value)!=null) throw error("duplicate enumerator");
                    value=value.add(ONE);
                    if (!take(",")) { require("}"); break; }
                }
                require(";"); continue;
            }
            if (object && (peek().equals("struct") || peek().equals("union"))
                    && pos+2<tokens.size() && tokens.get(pos+2).text.equals(";")) {
                next(); name(); require(";"); continue;
            }
            // Standalone record declarations reserve no storage. References
            // to these types are rejected until aggregate lowering is available.
            if (object && (peek().equals("struct") || peek().equals("union"))
                    && pos+2<tokens.size() && tokens.get(pos+2).text.equals("{")) {
                next(); name(); require("{");
                int nesting=1;
                while (nesting!=0) {
                    String tok=next();
                    if (tok.equals("{")) nesting++;
                    else if (tok.equals("}")) nesting--;
                }
                while (take("__attribute__")) balanced("(",")");
                require(";"); continue;
            }
            boolean local=false, external=false;
            if (object) {
                while (true) {
                    if (take("static")) local=true;
                    else if (take("extern")) external=true;
                    else if (take("inline") || take("__inline__")) continue;
                    else if (take("__attribute__")) {
                        require("("); require("(");
                        do {
                            if (!Set.of("__gnu_inline__","__unused__","__always_inline__","__no_instrument_function__","__cold__","__noreturn__","__pure__","__warn_unused_result__","__const__").contains(peek()))
                                throw error("unsupported attribute");
                            next();
                        } while (take(","));
                        require(")"); require(")");
                    } else break;
                }
            }
            Type result=type();
            String id=name();
            if (external && local) throw error("incompatible storage classes for "+id);
            if (external && take(";")) {
                Type old=externalData.putIfAbsent(id,result);
                if (functions.containsKey(id) || result.bits==0 || (old!=null && !old.equals(result)))
                    throw error("invalid external declaration "+id);
                continue;
            }
            if (externalData.containsKey(id)) throw error("conflicting declaration "+id);
            if (local) internal.add(id);
            require("(");
            List<Variable> params=new ArrayList<>();
            if (!take(")")) {
                if (!(peek().equals("void") && tokens.get(pos+1).text.equals(")") && take("void"))) do {
                    Type t=type();
                    if (t.bits==0) throw error("void parameter");
                    String param=object && (peek().equals(",") || peek().equals(")")) ? "$"+params.size() : name();
                    params.add(new Variable(param,t,params.size()));
                } while (take(","));
                require(")");
            }
            while (object && take("__attribute__")) {
                require("("); require("("); require("__noreturn__"); require(")"); require(")");
            }
            boolean declaration=object && take(";");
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
        return new NccBackend(bits,native128).generate(program,object ? functions : null,internal);
    }

    private void checkSignature(Function fn) {
        if (fn.result.bits<0 || fn.params.stream().anyMatch(v->v.type.bits<0))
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
    private Stmt statement() {
        if (take("{")) {
            scopes.push(new HashMap<>());
            Stmt body=block();
            scopes.pop();
            return body;
        }
        if (take("return")) {
            Expr e=peek().equals(";") ? null : expression(0);
            if ((e==null)!=(current.result.bits==0)) throw error("return type mismatch");
            require(";");
            return new Stmt("return",e==null ? null : cast(e,current.result));
        }
        if (take("if")) {
            Expr test=condition();
            Stmt yes=statement();
            return new Stmt("if",test,yes,take("else") ? statement() : new Stmt("block",null));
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
            Stmt update=new Stmt("eval",peek().equals(")") ? null : expression(0));
            require(")");
            loops++; Stmt body=statement(); loops--;
            scopes.pop();
            return new Stmt("block",null,init,new Stmt("loop",test,body,update));
        }
        if (peek().equals("break") || peek().equals("continue")) {
            if (loops==0) throw error("outside a loop");
            String op=next(); require(";"); return new Stmt(op,null);
        }
        if (startsType()) {
            Type t=type();
            if (t.bits==0) throw error("void variable");
            List<Stmt> code=new ArrayList<>();
            do {
                Variable var=new Variable(name(),t,slots++);
                define(var);
                if (take("=")) code.add(new Stmt("eval",new Expr("store",t,var,cast(expression(0),t))));
            } while (take(","));
            require(";");
            return new Stmt("block",null,code);
        }
        Expr e=peek().equals(";") ? null : expression(0);
        require(";");
        return new Stmt("eval",e);
    }

    private Expr value(Expr e) {
        if (e.type.bits==0) throw error("void expression used as a value");
        return e;
    }
    private Expr cast(Expr e,Type to) {
        value(e);
        return e.type.equals(to) ? e : new Expr("cast",to,null,e);
    }
    private Type promote(Type t) { return t.bits<integer.bits ? integer : t; }
    private Expr constant(BigInteger n,Type t) { return new Expr("constant",t,n); }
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

    private Expr expression(int min) {
        Expr left=unary();
        for (;;) {
            int level=0;
            while (level<OPS.size() && !(" "+OPS.get(level)+" ").contains(" "+peek()+" ")) level++;
            if (level==OPS.size() || level<min) return left;
            String op=next();
            Expr right=expression(level==0 ? 0 : level+1);
            if (level==0) {
                if (left.op.equals("deref") && op.equals("=")) {
                    left=new Expr("put",left.type,null,left.child(0),cast(right,left.type));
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
            if (y.target!=null || x.target.bits==0 || x.target.bits%8!=0) throw error("invalid pointer arithmetic");
            Type word=new Type(128,true);
            Expr scaled=new Expr("*",word,null,cast(b,word),constant(BigInteger.valueOf(x.target.bits/8),word));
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
        if (e.type.target!=null) throw error("use pointer += 1");
        if (!e.op.equals("load")) throw error("increment requires a variable");
        return new Expr(post ? "post" : "pre",e.type,e.data,e,constant(op.equals("++") ? ONE : ONE.negate(),e.type));
    }
    private Expr unary() {
        if (native128 && take("sizeof")) {
            require("("); Type t=startsType() ? type() : expression(0).type; require(")");
            return constant(BigInteger.valueOf((t.bits+7)/8),new Type(128,true));
        }
        if (native128 && take("*")) {
            Expr ptr=unary();
            Type t=ptr.type.target;
            if (t==null || !Set.of(8,16,32,64,128).contains(t.bits)) throw error("unsupported dereference");
            return new Expr("deref",t,null,ptr);
        }
        if (native128 && take("&")) {
            Expr var=unary();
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
        if (take("(")) {
            if (startsType()) {
                Type t=type(); require(")");
                if (t.bits==0) throw error("void cast unsupported");
                return cast(unary(),t);
            }
            e=expression(0); require(")");
        } else if (Character.isDigit(peek().charAt(0))) e=literal(next());
        else {
            String id=name();
            if (take("(")) {
                Function fn=functions.get(id);
                if (fn!=null) checkSignature(fn);
                if (fn!=null && internal.contains(id)) pending.add(fn);
                if (fn==null || scopes.stream().anyMatch(scope->scope.containsKey(id))) throw error("unknown function "+id);
                List<Expr> args=new ArrayList<>();
                if (!take(")")) {
                    do { args.add(expression(0)); } while (take(","));
                    require(")");
                }
                if (args.size()!=fn.params.size()) throw error("wrong argument count for "+id);
                for (int i=0;i<args.size();i++) args.set(i,cast(args.get(i),fn.params.get(i).type));
                e=new Expr("call",fn.result,fn,args);
            } else {
                Variable var=null;
                for (Map<String,Variable> scope:scopes) if ((var=scope.get(id))!=null) break;
                if (var==null && enumerators.containsKey(id)) return constant(enumerators.get(id),integer);
                if (var==null && externalData.containsKey(id)) throw error("external data access unsupported for "+id);
                if (var==null) throw error("undeclared variable "+id);
                e=new Expr("load",var.type,var);
            }
        }
        if (peek().equals("++") || peek().equals("--")) return change(e,next(),true);
        return e;
    }
}
