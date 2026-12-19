import java.math.BigInteger;
import java.util.*;
import static java.math.BigInteger.ONE;

/** R4 holds the expression result. R5 is the right operand. Spill live
 * values across subexpressions so nested calls can freely clobber R4..R11. */
final class NccBackend {
    private final StringBuilder out=new StringBuilder();
    private final int bits, bytes;
    private final String ptr;
    private final Map<String,String> names=new HashMap<>();
    private final Set<String> helpers=new LinkedHashSet<>();
    private int serial;
    private int returnOffset;
    private String exit, endLoop, nextLoop;

    NccBackend(int bits,boolean native128) {
        this.bits=bits;
        bytes=bits/8;
        ptr=!native128 && bits>=32 ? ".d" : ".m";
    }
    private String label() { return "L_"+serial++; }
    private void mark(String s) { out.append(s).append(":\n"); }
    private void emit(String... lines) { for (String s:lines) out.append("    ").append(s).append('\n'); }
    private void jump(String to) { emit("mov"+ptr+" #"+to+",r2"); }
    private void call(String to) { emit("call"+ptr+" #"+to); }
    // Conditional jumps have a 511-byte reach. Only skip one absolute transfer.
    private void branch(String condition,String to) {
        String skip=label();
        String inverse=switch(condition) {
            case "jz" -> "jnz"; case "jnz" -> "jz";
            case "jc" -> "jnc"; case "jnc" -> "jc";
            case "jl" -> "jge"; case "jge" -> "jl";
            default -> throw new IllegalArgumentException(condition);
        };
        emit(inverse+" "+skip); jump(to); mark(skip);
    }
    private String slot(Ncc.Variable v) { return (v.slot()*bytes)+"(r15)"; }
    private void test(String reg) { emit("cmp r3,"+reg); }
    private void negate(String reg) { emit("inv "+reg,"add.b #1,"+reg); }

    String generate(List<Ncc.Body> bodies,Map<String,Ncc.Function> symbols,Set<String> internal,Map<String,String> aliases) {
        for (Ncc.Body b:bodies) names.put(b.fn().name(),"FN_"+names.size());
        out.append("; ncc | ").append(bits).append("-bit target | R4 returns the result\n");
        if (symbols==null) {
            mark("_start");
            call(names.get("main")); emit("stop");
        } else for (var fn:symbols.values()) {
            String symbol=Link128.symbol(fn.name());
            names.put(fn.name(),symbol);
            if (fn.start()>=0 && !internal.contains(fn.name())) emit(".global "+symbol);
        }
        for (Ncc.Body body:bodies) {
            for (var a:aliases.entrySet())
                if (a.getValue().equals(body.fn().name())) mark(names.get(a.getKey()));
            function(body);
        }
        for (String helper:helpers) runtime(helper);
        return out.toString();
    }

    private void function(Ncc.Body body) {
        Ncc.Function fn=body.fn();
        int frame=Math.multiplyExact(body.slots(),bytes);
        returnOffset=frame+bytes;
        if (bits==16 && frame+2*bytes>=40000) throw new IllegalArgumentException("ncc: frame too large");
        out.append("\n; ").append(fn.name()).append("\n");
        mark(names.get(fn.name()));
        exit=label();
        emit("push r15");
        if (frame!=0) emit("sub #"+frame+",r0");
        emit("mov r0,r15");
        for (Ncc.Variable param:fn.params()) {
            int i=param.slot();
            String src=i<4 ? "r"+(4+i) : (frame+(i-2)*bytes)+"(r15)";
            emit("mov "+src+","+slot(param));
        }
        statement(body.code());
        emit("mov r3,r4");
        mark(exit);
        emit("mov r15,r0");
        if (frame!=0) emit("add #"+frame+",r0");
        emit("pop r15","ret");
    }

    private void statement(Ncc.Stmt node) {
        var children=node.children();
        switch (node.op()) {
            case "fence","wfi","nop" -> emit(node.op());
            case "block" -> children.forEach(this::statement);
            case "eval" -> { if (node.expr()!=null) expr(node.expr()); }
            case "return" -> {
                if (node.expr()!=null) expr(node.expr());
                jump(exit);
            }
            case "goto" -> jump((String)node.expr().data());
            case "label" -> mark((String)node.expr().data());
            case "switch" -> {
                String old=endLoop;
                endLoop=label();
                String fallback=endLoop;
                List<String> targets=new ArrayList<>();
                expr(node.expr());
                for (var clause:children) {
                    String to=label(); targets.add(to);
                    if (clause.expr()==null) fallback=to;
                    else { emit("cmp #"+clause.expr().data()+",r4"); branch("jz",to); }
                }
                jump(fallback);
                for (int i=0;i<children.size();i++) {
                    mark(targets.get(i)); children.get(i).children().forEach(this::statement);
                }
                mark(endLoop); endLoop=old;
            }
            case "break" -> jump(endLoop);
            case "continue" -> jump(nextLoop);
            case "if" -> {
                String no=label(), done=label();
                expr(node.expr()); test("r4"); branch("jz",no);
                statement(children.get(0)); jump(done);
                mark(no); statement(children.get(1)); mark(done);
            }
            case "loop","do" -> {
                String oldEnd=endLoop, oldNext=nextLoop, top=label();
                endLoop=label(); nextLoop=label();
                mark(top);
                boolean post=node.op().equals("do");
                if (!post) { expr(node.expr()); test("r4"); branch("jz",endLoop); }
                statement(children.get(0));
                mark(nextLoop);
                if (post) { expr(node.expr()); test("r4"); branch("jnz",top); }
                else { statement(children.get(1)); jump(top); }
                mark(endLoop); endLoop=oldEnd; nextLoop=oldNext;
            }
            default -> throw new AssertionError(node.op());
        }
    }

    // Narrow values are always canonical in slots and registers.
    private void normalize(Ncc.Type type) {
        int n=type.bits();
        if (n==bits) return;
        BigInteger sign=ONE.shiftLeft(n-1);
        emit("and #"+ONE.shiftLeft(n).subtract(ONE)+",r4");
        if (!type.unsigned()) emit("xor #"+sign+",r4","sub #"+sign+",r4");
    }
    private void bool(String whenTrue) {
        String yes=label(),done=label();
        branch(whenTrue,yes);
        emit("mov r3,r4"); jump(done);
        mark(yes); emit("mov.b #1,r4"); mark(done);
    }

    private String access(Ncc.Type t) {
        return "mov."+switch(t.bits()) {
            case 1,8 -> "b"; case 16 -> "w"; case 32 -> "d"; case 64 -> "q"; case 128 -> "m";
            default -> throw new IllegalArgumentException("Invalid memory size");
        };
    }

    private void expr(Ncc.Expr e) {
        String op=e.op();
        switch (op) {
            case "select" -> {
                String no=label(),done=label();
                expr(e.child(0)); test("r4"); branch("jz",no);
                expr(e.child(1)); jump(done);
                mark(no); expr(e.child(2)); mark(done);
            }
            case "comma" -> { expr(e.child(0)); expr(e.child(1)); }
            case "checkedMul" -> {
                Ncc.Type target=(Ncc.Type)e.data();
                expr(e.child(0)); emit("push r4"); expr(e.child(1));
                emit("mov r4,r6","pop r5",access(target)+" r4,0(r5)");
                normalize(target); emit("cmp r6,r4"); bool("jnz");
            }
            case "returnAddress" -> emit("mov "+returnOffset+"(r15),r4");
            case "bitStore" -> {
                Ncc.Field f=(Ncc.Field)e.data();
                BigInteger mask=ONE.shiftLeft(f.width()).subtract(ONE);
                expr(e.child(0)); emit("push r4"); expr(e.child(1));
                emit("pop r5","and #"+mask+",r4","mov r4,r6");
                for (int n=0;n<f.shift();n++) emit("rla r6");
                emit("mov.d @r5,r7","bic #"+mask.shiftLeft(f.shift())+",r7","bis r6,r7","mov.d r7,0(r5)");
            }
            case "bitField","arrayMember","discard" -> expr(e.child(0));
            case "statement" -> statement((Ncc.Stmt)e.data());
            case "csrRead" -> emit("mfsr "+e.data()+",r4");
            case "csrWrite" -> { expr(e.child(0)); emit("mtsr "+e.data()+",r4"); }
            case "address" -> {
                Ncc.Variable v=(Ncc.Variable)e.data();
                emit("mov r15,r4","add #"+(bytes*v.slot()+(v.type().tag()!=null ? 0 : bytes-(v.type().bits()+7)/8))+",r4");
            }
            case "deref" -> {
                expr(e.child(0)); emit(access(e.type())+" @r4,r4"); normalize(e.type());
            }
            case "clearRecord" -> {
                expr(e.child(0));
                int length=(Integer)e.data();
                for (int i=0;i<length;i+=bytes) emit("mov r3,"+i+"(r4)");
            }
            case "copyRecord" -> {
                expr(e.child(0)); emit("push r4"); expr(e.child(1)); emit("pop r5");
                int length=(Integer)e.data();
                int step=length%bytes==0 ? bytes : 1;
                if (length>0) {
                    String top=label();
                    emit("mov #"+(length/step)+",r6"); mark(top);
                    emit((step==1?"mov.b":"mov.m")+" @r4+,0(r5)","add #"+step+",r5",
                            "sub.b #1,r6","jnz "+top);
                }
            }
            case "put" -> {
                expr(e.child(0)); emit("push r4"); expr(e.child(1)); emit("pop r5",access(e.type())+" r4,0(r5)");
            }
            case "constant" -> emit("mov #"+e.data()+",r4");
            case "load" -> emit("mov "+slot((Ncc.Variable)e.data())+",r4");
            case "store" -> {
                expr(e.child(0)); emit("mov r4,"+slot((Ncc.Variable)e.data()));
            }
            case "symbol" -> {
                String id=(String)e.data();
                emit("mov #"+names.getOrDefault(id,Link128.symbol(id))+",r4");
            }
            case "call","indirect" -> {
                int n=e.args().size();
                for (int i=n-1;i>=0;i--) { expr(e.child(i)); emit("push r4"); }
                if (op.equals("indirect")) { expr((Ncc.Expr)e.data()); emit("mov r4,r8"); }
                for (int i=0;i<Math.min(n,4);i++) emit("pop r"+(4+i));
                if (op.equals("indirect")) emit("call.m r8");
                else call(names.get(((Ncc.Function)e.data()).name()));
                if (n>4) emit("add #"+((n-4)*bytes)+",r0");
            }
            case "cast","u-","u~","!" -> {
                expr(e.child(0));
                if (op.equals("u-")) negate("r4");
                if (op.equals("u~")) emit("inv r4");
                if (op.equals("!")) { test("r4"); bool("jz"); }
                else normalize(e.type());
            }
            case "postMem","preMem" -> {
                expr(e.child(0));
                emit("mov r4,r6",access(e.type())+" @r6,r4");
                normalize(e.type());
                if (op.equals("postMem")) emit("mov r4,r5");
                emit("add #"+e.data()+",r4");
                normalize(e.type());
                emit(access(e.type())+" r4,0(r6)");
                if (op.equals("postMem")) emit("mov r5,r4");
            }
            case "post","pre" -> {
                expr(e.child(0));
                if (op.equals("post")) emit("mov r4,r5");
                BigInteger step=(BigInteger)e.child(1).data();
                emit((step.signum()>0 ? "add" : "sub")+(step.abs().bitLength()<=8 ? ".b" : "")+" #"+step.abs()+",r4");
                normalize(e.type());
                emit("mov r4,"+slot((Ncc.Variable)e.data()));
                if (op.equals("post")) emit("mov r5,r4");
            }
            case "&&","||" -> {
                String done=label();
                expr(e.child(0)); test("r4"); branch(op.equals("&&") ? "jz" : "jnz",done);
                expr(e.child(1)); mark(done); test("r4"); bool("jnz");
            }
            default -> {
                expr(e.child(0));
                // Simple right operands can be loaded straight into R5.
                rightOperand(e.child(1));
                binary(op,e.child(0).type());
            }
        }
    }

    private void rightOperand(Ncc.Expr right) {
        switch (right.op()) {
            case "constant" -> emit("mov #"+right.data()+",r5");
            case "load" -> emit("mov "+slot((Ncc.Variable)right.data())+",r5");
            default -> {
                emit("push r4");
                expr(right);
                emit("mov r4,r5","pop r4");
            }
        }
    }

    private void binary(String op,Ncc.Type type) {
        boolean u=type.unsigned();
        String instruction=switch(op) {
            case "+" -> "add"; case "-" -> "sub"; case "&" -> "and";
            case "|" -> "bis"; case "^" -> "xor"; default -> null;
        };
        if (instruction!=null) emit(instruction+" r5,r4");
        else if (Set.of("==","!=","<",">","<=",">=").contains(op)) {
            emit(op.equals(">") || op.equals("<=") ? "cmp r4,r5" : "cmp r5,r4");
            bool(switch(op) {
                case "==" -> "jz"; case "!=" -> "jnz";
                case "<",">" -> u ? "jnc" : "jl";
                default -> u ? "jc" : "jge";
            });
            return;
        } else {
            String helper=switch(op) {
                case "*" -> "mul";
                case "<<" -> "shl"; case ">>" -> u ? "shr" : "sar";
                case "/","%" -> u ? "udiv" : "sdiv";
                default -> throw new AssertionError(op);
            };
            helpers.add(helper); call(helper);
            if (op.equals("%")) emit("mov r6,r4");
        }
        normalize(type);
    }

    private void runtime(String name) {
        mark(name);
        String top=label(), done=label();
        switch (name) {
            case "mul" -> {
                emit("mov r3,r6");
                mark(top); test("r5"); branch("jz",done);
                String skip=label();
                emit("clrc","rrc r5"); branch("jnc",skip);
                emit("add r4,r6"); mark(skip); emit("rla r4"); jump(top);
                mark(done); emit("mov r6,r4","ret");
            }
            case "shl","shr","sar" -> {
                emit("cmp #"+bits+",r5"); branch("jnc",top);
                emit("mov #"+bits+",r5");
                mark(top); test("r5"); branch("jz",done);
                if (name.equals("shr")) emit("clrc","rrc r4");
                else emit(name.equals("sar") ? "rra r4" : "rla r4");
                emit("sub.b #1,r5"); jump(top); mark(done); emit("ret");
            }
            case "sdiv","udiv" -> {
                boolean signed=name.equals("sdiv");
                if (signed) {
                    emit("mov r4,r10","mov r4,r11","xor r5,r11");
                    for (String reg:List.of("r4","r5")) {
                        String ok=label(); test(reg); branch("jge",ok); negate(reg); mark(ok);
                    }
                }
                // Restoring division. R4 shifts dividend bits out and quotient bits in.
                emit("mov r3,r6","mov #"+bits+",r7");
                mark(top); emit("rla r4","rlc r6","cmp r5,r6"); branch("jnc",done);
                emit("sub r5,r6","bis.b #1,r4");
                mark(done); emit("sub.b #1,r7"); branch("jnz",top);
                if (signed) {
                    String quotient=label(), remainder=label();
                    test("r11"); branch("jge",quotient); negate("r4"); mark(quotient);
                    test("r10"); branch("jge",remainder); negate("r6"); mark(remainder);
                }
                emit("ret");
            }
            default -> throw new AssertionError(name);
        }
    }
}
