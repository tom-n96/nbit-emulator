import java.lang.management.ManagementFactory;
import java.util.Locale;

/** Small single-thread benchmark. Run outside the IDE debugger. */
public final class Benchmark {
    static final com.sun.management.ThreadMXBean bean =
            ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean b
            && b.isThreadAllocatedMemorySupported() && b.isThreadAllocatedMemoryEnabled() ? b : null;
    static long allocated() {
        return bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
    }
    static volatile long sink;
    static void measure(String label, Runnable batch) {
        long end = System.nanoTime() + 150_000_000L;
        do { batch.run(); } while (System.nanoTime() < end);
        long before = allocated(), start = System.nanoTime(), count = 0;
        do {
            batch.run();
            count += 1024;
        } while (System.nanoTime() - start < 350_000_000L);
        long elapsed = System.nanoTime() - start;
        long bytes = allocated() - before;
        System.out.printf(Locale.ROOT,"%s,%.0f,%.3f%n",label,count*1e9/elapsed,
                bean == null ? Double.NaN : (double)bytes/count);
    }

    public static void main(String[] args) {
        System.out.println("bits,engine,workload,operations_per_second,bytes_per_operation");
        for (int bits : new int[]{16,64,128,256,1024,4096}) {
            byte[] image = Assembler.assemble("mov #-1,r4\nmov #7,r5\nloop: add r5,r4\nxor r4,r6\nsub r6,r5\njmp loop",bits);
            for (String mode : new String[]{"GATE","OPTIMIZED","LOOKAHEAD","NATIVE"}) {
                boolean tree = mode.equals("LOOKAHEAD");
                Engine engine = tree ? Engine.OPTIMIZED : Engine.valueOf(mode);
                Cpu cpu = new Cpu(bits,image,engine,tree);
                cpu.step();
                cpu.step();
                String label = bits + "," + mode + ",";
                measure(label+"instruction", () -> {
                    for (int i=0;i<1024;i++) cpu.step();
                    sink = cpu.r[4][0];
                });
                measure(label+"add", () -> {
                    for (int i=0;i<1024;i++)
                        cpu.alu.apply(cpu.r[4],cpu.r[5],cpu.r[4],5,false);
                    sink = cpu.r[4][0];
                });
            }
        }
    }
}
