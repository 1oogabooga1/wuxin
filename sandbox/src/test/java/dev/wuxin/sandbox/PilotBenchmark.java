package dev.wuxin.sandbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Manual comparison. Keep both hosts warm and launch fresh compiler and runtime jails per call. */
class PilotBenchmark {
    private static final String BASELINE = """
            import runner, sys, time
            for line in sys.stdin.buffer:
                start = time.perf_counter_ns()
                value = runner.run(*runner.parse_request(line))
                print(value, time.perf_counter_ns() - start, flush=True)
            """;

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void comparePilotRuns() throws Exception {
        List<Long> java = new ArrayList<>();
        List<Long> python = new ArrayList<>();
        try (var context = Pilot.start()) {
            var service = context.getBean(ArrayMaximumRunner.class);
            Process baseline = new ProcessBuilder("/usr/bin/python3", "-c", BASELINE)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try {
                for (int round = 0; round <= 10; round++) {
                    for (Pilot sample : Pilot.CASES) {
                        if (round % 2 == 0) {
                            python.add(timePython(baseline, sample));
                            java.add(timeJava(service, sample));
                        } else {
                            java.add(timeJava(service, sample));
                            python.add(timePython(baseline, sample));
                        }
                    }
                    if (round == 0) {
                        java.clear();
                        python.clear();
                    }
                }
                baseline.getOutputStream().close();
                assertEquals(0, baseline.waitFor());
            } finally {
                if (baseline.isAlive()) {
                    baseline.destroyForcibly().waitFor();
                }
            }
        }
        report("Python + Bubblewrap", python);
        report("Java + NsJail", java);
    }

    private static long timePython(Process baseline, Pilot sample) throws IOException {
        var request = Map.of("code", sample.code(), "input", sample.input());
        var writer = baseline.outputWriter();
        writer.write(JsonMapper.shared().writeValueAsString(request));
        writer.newLine();
        writer.flush();
        String line = baseline.inputReader().readLine();
        assertNotNull(line, "Python runner stopped");
        String[] result = line.split(" ");
        assertEquals(sample.expected().value(), Integer.parseInt(result[0]));
        return Long.parseLong(result[1]);
    }

    private static long timeJava(ArrayMaximumRunner service, Pilot sample) {
        long start = System.nanoTime();
        var result = service.execute(sample.code(), sample.input());
        long elapsed = System.nanoTime() - start;
        assertEquals(sample.expected(), result);
        return elapsed;
    }

    private static void report(String name, List<Long> times) {
        times.sort(Long::compareTo);
        int n = times.size();
        double median = (times.get((n - 1) / 2) + times.get(n / 2)) / 2e6;
        double p95 = times.get((int) Math.ceil(n * 0.95) - 1) / 1e6;
        System.out.printf(Locale.ROOT, "%s  n=%d  median=%.2f ms  p95=%.2f ms%n", name, n, median, p95);
    }
}
