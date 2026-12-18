import java.math.BigInteger;
import java.nio.file.*;

final class NccTests {
    static int checks;
    static void result(int bits,String source,BigInteger expected) {
        String asm=Ncc.compile(source,bits);
        byte[] image=Assembler.assemble(asm,bits);
        for (Engine engine:Engine.values()) {
            Cpu cpu=new Cpu(bits,image,engine,engine==Engine.OPTIMIZED);
            while (!cpu.halted && cpu.cycles<1000000) cpu.step();
            if (!cpu.halted || !cpu.register(4).equals(expected.mod(BigInteger.ONE.shiftLeft(bits)))
                    || cpu.register(0).intValue()!=40000 || cpu.register(15).signum()!=0)
                throw new AssertionError(source+" expected "+expected+" got "+cpu.register(4)+" on "+engine);
            checks++;
        }
    }
    static void body(String statements,long expected) {
        result(64,"nint main(void){"+statements+"}",BigInteger.valueOf(expected));
    }
    static void bad(String source) {
        try { Ncc.compile(source,64); throw new AssertionError("Accepted "+source); }
        catch (IllegalArgumentException ok) { checks++; }
    }
    static void run() throws Exception {
        result(64,Files.readString(Path.of("examples/fibonacci.c")),BigInteger.valueOf(55));
        for (int bits:new int[]{128,256,4096})
            result(bits,Files.readString(Path.of("examples/factorial.c")),new BigInteger("265252859812191058636308480000000"));
        result(64,"int main(){return f(2,3,4,5,6,7);} int f(int a,int b,int c,int d,int e,int f){return a+b+c+d+e*10+f;}",BigInteger.valueOf(81));
        result(24,"int main(){ return -7 / 2; }",BigInteger.valueOf(-3));
        result(16,"int main(){return 7*11;}",BigInteger.valueOf(77));
        body("int i=2; if (0 && i++) i=9; if (1 || ++i) i+=3; return i;",5);
        body("int s=0; for(int i=0;i<10;++i){ if(i==3)continue; if(i==7)break; s+=i;} return s;",18);
        body("int x=4; { int x=7; x++; } return x;",4);
        body("signed char a=255; unsigned char b=255; b++; return a+b;",-1);
        body("unsigned _BitInt(9) a=511; a+=3; return a;",2);
        body("unsigned int a=0xffffffff; return (a>>30) + (a>2);",4);
        body("return (-13/5)*10 + (-13%5);",-23);
        body("return 13/-5 + 13%-5;",1);
        body("return (-4>>1) + (3<<4);",46);
        body("return 3+2*4==11 && 9>=9 && 3<4 && 6!=5 && !0;",1);
        body("return (~0 & 0x1f) ^ 2 | 64;",93);
        body("nuint a=0xffffffffffffffff; return (a/3==0x5555555555555555) && a%3==0;",1);
        body("int a=3; int b=a++; return b*10+a;",34);
        body("unsigned char x=1; x<<=8; return x;",0);
        bad("int f(){return 1;}");
        bad("int main(){return missing;}");
        bad("int main(){return f(1);} int f(){return 1;}");
        bad("int main(){int a; int a;}");
        bad("int main(){break;}");
        bad("int main(){return ;}");
        bad("int main(){int *x;}");
        bad("int main(){_BitInt(128) x;}");
        bad("int main(){return 1");
        javax.swing.SwingUtilities.invokeAndWait(()->{
            Editor e=new Editor();
            e.setup();
            e.source.setText("int main(){return 42;}");
            e.format.setSelectedIndex(1);
            try { e.prepare(true); } catch (Exception ex) { throw new AssertionError(ex); }
            if (!e.assembly.getText().contains("call") || e.binary.getText().isEmpty()) throw new AssertionError();
            checks++;
        });
        System.out.println(checks+" ncc checks passed");
    }
}
