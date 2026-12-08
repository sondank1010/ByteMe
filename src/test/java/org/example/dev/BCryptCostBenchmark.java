package org.example.dev;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Locale;
import org.example.platform.security.BCryptPasswordHasher;

/** Standalone CPU measurement for the same password adapter used by the application. */
public final class BCryptCostBenchmark {
    private static final String PASSWORD = "ByteMe-BCrypt-benchmark-only!";
    private static final int WARMUP = 3;
    private static final int SAMPLES = 9;

    public static void main(String[] args) {
        var timer = ManagementFactory.getThreadMXBean();
        if (!timer.isCurrentThreadCpuTimeSupported()) {
            throw new IllegalStateException("This JVM does not report thread CPU time");
        }
        timer.setThreadCpuTimeEnabled(true);

        System.out.println("cost,operation,sample,cpu_ms,wall_ms");
        for (int cost : new int[] {10, 11, 12}) {
            var hasher = new BCryptPasswordHasher(cost);
            String hash = hasher.hash(PASSWORD);
            Runnable encode = () -> hasher.hash(PASSWORD);
            Runnable verify = () -> {
                if (!hasher.matches(PASSWORD, hash)) {
                    throw new IllegalStateException("The benchmark password did not match");
                }
            };
            for (int sample = 0; sample < WARMUP; sample++) {
                encode.run();
                verify.run();
            }
            for (int sample = 1; sample <= SAMPLES; sample++) {
                measure(timer, cost, "hash", sample, encode);
                measure(timer, cost, "verify", sample, verify);
            }
        }
    }

    private static void measure(ThreadMXBean timer, int cost, String operation, int sample, Runnable action) {
        long wallStart = System.nanoTime();
        long cpuStart = timer.getCurrentThreadCpuTime();
        action.run();
        long cpuNanos = timer.getCurrentThreadCpuTime() - cpuStart;
        long wallNanos = System.nanoTime() - wallStart;
        System.out.printf(Locale.ROOT, "%d,%s,%d,%.3f,%.3f%n", cost, operation, sample,
                cpuNanos / 1_000_000.0, wallNanos / 1_000_000.0);
    }
}
