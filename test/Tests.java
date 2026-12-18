import java.nio.file.*;
import java.math.BigInteger;
import java.util.Arrays;

public class Tests {
    static int checks;
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }
    static Cpu run(byte[] image, int bits) {
        Cpu cpu = new Cpu(bits,image);
        while (!cpu.halted && cpu.cycles < 2000) cpu.step();
        check(cpu.halted,"did not stop");
        return cpu;
    }
    static Cpu program(String code) {
        return run(Assembler.assemble(code.replace('|','\n')+"\nstop",64),64);
    }
    static void expectError(String code) {
        try { program(code); throw new AssertionError(code); }
        catch (IllegalArgumentException expected) { checks++; }
    }
    public static void main(String[] args) throws Exception {
        AluTests.run();
        MemoryTests.run();
        BoardTests.run();
        LinkTests.run();
        NccTests.run();
        String source = Files.readString(Path.of("examples/multiplicationtest.vasm"));
        EngineTests.run(source);
        String original = Files.readString(Path.of("examples/multiplicationtest.vbin"));
        byte[] image = Assembler.decode(original);
        check(Assembler.encode(image).equals(original),"vbin text");
        check(Arrays.equals(image,Assembler.assemble(source.replace("0x6","0x600"),64)),"legacy bytes");
        check(run(image,64).read(0,8).intValue()==2359296,"legacy binary result");
        for (int bits : new int[]{16,24,32,64,128,256,1024}) {
            Cpu cpu = run(Assembler.assemble(source,bits),bits);
            check(cpu.read(0,bits/8).equals(BigInteger.valueOf(36)) && cpu.register(12).intValue()==36,"multiply "+bits);
            cpu = run(Assembler.assemble("mov #-1,r4\ninc r4\nstop",bits),bits);
            check(cpu.flag(0) && cpu.flag(1) && cpu.register(4).signum()==0,"wrap "+bits);
        }
        Cpu cpu = program("mov #100,r4|mov.w #0xabcd,2(r4)|mov.w 2(r4),r5|incd r4|mov.b @r4+,r6|mov.b @r4,r7");
        check(cpu.register(5).intValue()==0xabcd && cpu.register(6).intValue()==171 && cpu.register(7).intValue()==205,"indexed/indirect");
        cpu = program("call #subroutine|stop|subroutine: push #42|pop r5|ret");
        check(cpu.register(0).intValue()==40000 && cpu.register(5).intValue()==42,"stack");
        cpu = program("push #done|push #5|reti|inc r6|done: stop");
        check(cpu.register(1).intValue()==5 && cpu.register(6).signum()==0,"reti");
        cpu = program("msg:|db \"Hi;\\n\"|mov.b msg,r6|mov.b &10001,r7");
        check(cpu.register(6).intValue()==72 && cpu.register(7).intValue()==105 && cpu.read(10003,2).intValue()==2560,"db");
        cpu = program("mov #0x99,r4|clrc|dadd #1,r4|cmp #0x100,r4|jeq good|inc r5|good: stop");
        check(cpu.register(4).intValue()==256 && cpu.register(5).signum()==0,"decimal/jump");
        cpu = program("mov #0x7fffffffffffffff,r4|inc r4|jge done|inc r5|done: stop");
        check(cpu.flag(8) && cpu.flag(2) && cpu.register(5).signum()==0,"signed branch");
        cpu = program("mov #101B,r4|setc|adc r4|subc #1,r4|xor #3,r4|and #7,r4|bit #1,r4");
        check(cpu.register(4).intValue()==7 && cpu.flag(0),"carry/logic");
        cpu = program("mov #80H,r4|sxt r4|rra r4|rrc r4|swpb r4");
        check(cpu.register(4).toString(16).equals("e0ffffffffffff7f"),"unary");
        cpu = program("mov #0x123456789abcdef0,r4|mov.d r4,&4|mov.q &0,r5");
        check(cpu.register(5).toString(16).equals("9abcdef0"),"double/quad");
        cpu = program("mov #0xf0,r4|bic #0x30,r4|bis #9,r4");
        check(cpu.register(4).intValue()==0xc9,"clear/set masks");
        cpu = program("mov #0x9999999999999999,r4|setc|dadc r4");
        check(cpu.register(4).signum()==0 && cpu.flag(0) && cpu.flag(1),"BCD carry chain");
        cpu = program("mov #0,r4|clrc|subc #0,r4");
        check(cpu.register(4).equals(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)) && !cpu.flag(0),"borrow in");
        expectError("jmp nowhere");
        expectError("mov #0,r16");
        expectError("mov #1,&0x10000000000000000");
        expectError("bad: nop|bad: nop");
        expectError("mov.k r4,r5");
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            Editor editor = new Editor();
            editor.setup();
            for (var component : editor.bar.getComponents())
                if (component instanceof javax.swing.JButton b && b.getText().equals("Step")) b.doClick();
            check(editor.cpu.cycles == 1 && editor.cpu.register(13).intValue()==6, "editor step");
            check(editor.console.getText().contains("Cycles 1") && !editor.binary.getText().isEmpty(),"editor display");
            try {
                editor.lookahead.setSelected(true);
                editor.prepare(false);
                check(editor.cpu.alu.tree != null && editor.cpu.cycles==0,"lookahead selection");
                editor.engine.setSelectedItem(Engine.NATIVE);
                editor.prepare(false);
                check(editor.cpu.alu.engine == Engine.NATIVE && !editor.lookahead.isEnabled(),"native selection");
                editor.bits.setValue(128);
                editor.address.setText("0x10000000000000000");
                editor.busBits.setText("8");
                editor.prepare(true);
                check(editor.location().equals(BigInteger.ONE.shiftLeft(64)) && editor.cpu.memory.busBytes==1,"wide inspector");
            } catch (Exception e) { throw new AssertionError(e); }
        });
        System.out.println(checks+" checks passed");
    }
}
