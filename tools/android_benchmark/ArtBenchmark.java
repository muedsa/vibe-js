import android.os.Debug;
import benchmark.ComputeBenchmark;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

// 仅供独立 ART 进程使用。初始化、绑核检查、校验和输出都在计时区间外。
public final class ArtBenchmark {
    private static void checkCpu(String expected) throws IOException {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/thread-self/status"))) {
            for (int i = 0; i < 160; i++) {
                String line = reader.readLine();
                if (line == null) break;
                if (line.startsWith("Cpus_allowed_list:")) {
                    if (expected.equals(line.substring(line.indexOf(':') + 1).trim())) return;
                    throw new IllegalStateException(line);
                }
            }
        }
        throw new IllegalStateException("Cannot check CPU affinity");
    }

    private static long stat(String key) {
        return Long.parseLong(Debug.getRuntimeStat(key));
    }

    private static void sample(ComputeBenchmark bench, String name, int index, int n, String cpu)
            throws IOException {
        checkCpu(cpu);
        long bg = stat("art.gc.blocking-gc-count");
        long bt = stat("art.gc.blocking-gc-time");
        long gc = stat("art.gc.gc-count");
        long gt = stat("art.gc.gc-time");
        long before = stat("art.gc.bytes-allocated");
        double result;
        long start = System.nanoTime();
        switch (name) {
            case "localArithmeticLoop": result = bench.localArithmeticLoop(); break;
            case "bitwiseLoop": result = bench.bitwiseLoop(); break;
            case "typedArrayBitwiseLoop": result = bench.typedArrayBitwiseLoop(); break;
            case "functionCallLoop": result = bench.functionCallLoop(); break;
            default: throw new IllegalArgumentException(name);
        }
        long ns = System.nanoTime() - start;
        long after = stat("art.gc.bytes-allocated");
        long bytes = after - before;
        gt = stat("art.gc.gc-time") - gt;
        gc = stat("art.gc.gc-count") - gc;
        bt = stat("art.gc.blocking-gc-time") - bt;
        bg = stat("art.gc.blocking-gc-count") - bg;
        checkCpu(cpu);
        // n 是 16 的倍数且小于 2^20，两段位运算每连续 16 次恰好累加 1920。
        long expected = name.equals("localArithmeticLoop") ? n * (n - 1L) / 2 :
                name.equals("functionCallLoop") ? n : 120L * n;
        if (result != expected || ns <= 0 || gc < 0 || gt < 0 || bg < 0 || bt < 0) {
            throw new AssertionError(name + " sample=" + index + " result=" + result
                    + " allocated=" + before + " -> " + after + " gc=" + gc);
        }
        // 偶发的非递增读数不能解释为零分配。整个进程作废，不能只补一个样本。
        if (bytes <= 0) {
            System.err.println("INVALID_ALLOCATION " + name + " " + index + " " + before + " " + after);
            System.exit(65);
        }
        System.out.println("S," + name + "," + index + "," + ns + "," + bytes + "," + gc + ","
                + gt + "," + bg + "," + bt + "," + (long) result);
    }

    public static void main(String[] args) throws IOException {
        String cpu = args[0];
        int n = Integer.parseInt(args[1]);
        int warm = Integer.parseInt(args[2]);
        int reps = Integer.parseInt(args[3]);
        System.out.println("VM," + System.getProperty("java.vm.version") + "," +
                System.getProperty("os.arch") + "," + Runtime.getRuntime().maxMemory());
        ComputeBenchmark bench = new ComputeBenchmark();
        bench.setUp();
        try {
            for (int i = 4; i < args.length; i++) {
                for (int k = 1 - warm; k <= reps; k++) sample(bench, args[i], k, n, cpu);
            }
        } finally {
            bench.tearDown();
        }
    }
}
