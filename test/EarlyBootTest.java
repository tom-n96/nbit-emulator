import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/** Independent trace of the Kbuild early image. The kernel object is linked first. */
public final class EarlyBootTest {
    private static BigInteger address(Link128.Unit unit, String name) {
        Integer offset = unit.labels.get(Link128.symbol(name));
        if (offset == null) throw new AssertionError("Missing kernel symbol " + name);
        return Boot128.BASE.add(BigInteger.valueOf(offset));
    }

    public static void main(String[] args) throws Exception {
        var kernel = Link128.read(Path.of(args[0]));
        var board = Link128.load(Path.of(args[1]));
        var cpu = board.cpu;
        var start = address(kernel, "start_kernel");
        var setup = address(kernel, "setup_arch");
        boolean entered = false, reached = false;
        while (!cpu.halted && cpu.cycles < 1_000_000) {
            var pc = cpu.register(2);
            if (pc.equals(start)) {
                if (entered || board.output().length != 0)
                    throw new AssertionError("Unexpected entry or premature UART output");
                entered = true;
                System.out.println("Entered start_kernel at 0x" + pc.toString(16));
            }
            if (pc.equals(setup)) {
                String banner = new String(board.output(), StandardCharsets.UTF_8);
                if (!entered || reached || !banner.startsWith("Linux version 6.12"))
                    throw new AssertionError("Missing Linux banner before setup_arch");
                for (String mask : new String[]{"online", "present", "active", "possible"}) {
                    var word = cpu.read(address(kernel, "__cpu_" + mask + "_mask"), 16);
                    if (!word.equals(BigInteger.ONE)) throw new AssertionError(mask + " mask " + word);
                }
                var guard = Boot128.SP.subtract(BigInteger.valueOf(65536 - 48));
                if (!cpu.read(guard, 16).equals(BigInteger.valueOf(0x57ac6e9d)))
                    throw new AssertionError("Incorrect kernel stack guard");
                reached = true;
                System.out.println("Reached setup_arch at 0x" + pc.toString(16));
            }
            cpu.step();
        }
        if (!reached || !cpu.halted || !cpu.register(4).equals(BigInteger.ONE))
            throw new AssertionError("Guest did not halt successfully");
    }
}
