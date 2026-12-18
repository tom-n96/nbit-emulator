import java.io.IOException;
import java.nio.file.*;
import java.util.List;

final class LinkTests {
    static void invalid(List<Link128.Unit> units,String reason) {
        try { Link128.link(units); throw new AssertionError(reason); }
        catch (IOException expected) {
            if (!expected.getMessage().contains(reason)) throw new AssertionError(expected);
        }
    }
    static void run() throws Exception {
        var entry=Assembler.object(".global _start\n_start: call #C_6D61696E\nhalt");
        var user=Assembler.object(Ncc.unit("""
            extern struct timezone sys_tz;
            typedef unsigned long uintptr_t;
            typedef unsigned _BitInt(64) u64;
            extern uintptr_t read_ptr(void *p);
            uintptr_t main(void) {
                uintptr_t value = 42;
                u64 low = read_ptr(&value);
                if (sizeof(u64)!=8 || sizeof(uintptr_t)!=16 || low==0) return 0;
                return read_ptr(&value);
            }
            """));
        var lib=Assembler.object(Ncc.unit("unsigned long read_ptr(void *p){return (unsigned long)p;}"));
        invalid(List.of(entry),"Unresolved");
        invalid(List.of(entry,user,lib,lib),"Duplicate");
        invalid(List.of(lib),"Missing");
        Path dir=Files.createTempDirectory("nbit-link-");
        Path obj=dir.resolve("user.o"), image=dir.resolve("guest.nimg");
        try {
            user.write(obj);
            if (Files.readAllBytes(obj)[0]!=127) throw new AssertionError("ELF");
            Link128.link(List.of(lib,Link128.read(obj),entry)).write(image);
            Board128 board=Link128.load(image);
            if (board.cpu.register(2).equals(Boot128.BASE)) throw new AssertionError("Entry not relocated");
            for (int i=0;i<2000 && !board.cpu.halted;i++) board.cpu.step();
            if (!board.cpu.halted || !board.cpu.register(4).testBit(127) ||
                    !board.cpu.register(0).equals(Boot128.SP)) throw new AssertionError("Cross-unit pointer");
            Files.write(obj,new byte[]{127,69});
            try { Link128.read(obj); throw new AssertionError("Truncated object"); }
            catch (IOException expected) { /* expected */ }
        } finally {
            Files.deleteIfExists(obj); Files.deleteIfExists(image); Files.deleteIfExists(dir);
        }
        System.out.println("native128 object, linker and image checks passed");
    }
}
