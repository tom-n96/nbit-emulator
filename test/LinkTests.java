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
            var callback=Assembler.object(Ncc.unit("""
                static long add(int n) { return n + 1; }
                long (*panic_blink)(int state) = add;
                unsigned int calls = 9;
                long invoke(long (*fn)(int),int n) { return (*fn)(n); }
                """));
            var driver=Assembler.object(Ncc.unit("""
                extern long (*panic_blink)(int state);
                extern unsigned int calls;
                long invoke(long (*fn)(int),int n);
                enum { LO = 1, HI = 2, BOTH = (LO | HI) };
                typedef struct { unsigned int id; } nested_t;
                struct context { union { nested_t nested; unsigned int id; }; unsigned long regs[1 << 4]; unsigned long status; };
                unsigned long inspect(struct context *ctx) {
                    return ctx->regs[15] + ctx->id + ctx->status;
                }
                unsigned long main(void) {
                    struct context ctx;
                    long (*local)(int) = panic_blink;
                    calls = invoke(local,calls);
                    typeof(calls) remaining = BOTH;
                    do { remaining -= 1; } while (remaining);
                    ctx.nested.id = calls + remaining;
                    ctx.regs[15] = 1UL << 127;
                    ctx.status = sizeof(struct context);
                    return inspect(&ctx);
                }
                """));
            Files.delete(obj); Files.delete(image);
            callback.write(obj);
            Link128.link(List.of(entry,Link128.read(obj),driver)).write(image);
            board=Link128.load(image);
            for (int i=0;i<5000 && !board.cpu.halted;i++) board.cpu.step();
            if (!board.cpu.halted || !board.cpu.register(4).equals(java.math.BigInteger.valueOf(298).setBit(127))
                    || !board.cpu.register(0).equals(Boot128.SP)) throw new AssertionError("Callback and frame");
            try {
                Ncc.unit("int f(int x){return x;} long (*g)(int) = f;");
                throw new AssertionError("callback signature mismatch accepted");
            } catch (IllegalArgumentException expected) {
                if (!expected.getMessage().contains("incompatible callback")) throw expected;
            }
            var records=Assembler.object(Ncc.unit("""
                extern int missing(void);
                int unused(void) { return missing(); }
                struct item { unsigned long value; unsigned int flag:3; };
                static struct item initial = { .value = 1UL << 127, .flag = 2 };
                static const char *names[] = { "first", "last" };
                unsigned long main(void) {
                    struct item copy;
                    copy = initial;
                    copy.flag = 5;
                    switch (copy.flag) {
                    case 5: return copy.value + names[1][0] + initial.flag;
                    default: return 0;
                    }
                }
                """));
            Files.delete(image);
            Link128.link(List.of(entry,Extract128.select(records,List.of("main")))).write(image);
            board=Link128.load(image);
            for (int i=0;i<20000 && !board.cpu.halted;i++) board.cpu.step();
            if (!board.cpu.halted || !board.cpu.register(4).equals(java.math.BigInteger.valueOf(110).setBit(127)))
                throw new AssertionError("Selected record and string data: " + board.cpu.register(4));
            Files.write(obj,new byte[]{127,69});
            try { Link128.read(obj); throw new AssertionError("Truncated object"); }
            catch (IOException expected) { /* expected */ }
        } finally {
            Files.deleteIfExists(obj); Files.deleteIfExists(image); Files.deleteIfExists(dir);
        }
        System.out.println("native128 object, linker and image checks passed");
    }
}
