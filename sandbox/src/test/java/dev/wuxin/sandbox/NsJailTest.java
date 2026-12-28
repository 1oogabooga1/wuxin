package dev.wuxin.sandbox;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static dev.wuxin.sandbox.ArrayMaximumRunner.Failure.FAILED;
import static dev.wuxin.sandbox.ArrayMaximumRunner.Failure.TIMEOUT;
import static dev.wuxin.sandbox.ArrayMaximumRunner.Observation;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "wuxin.nsjail", matches = ".*")
class NsJailTest {
    private static ConfigurableApplicationContext context;
    private static ArrayMaximumRunner runner;

    @BeforeAll
    static void start() {
        context = Pilot.start();
        runner = context.getBean(ArrayMaximumRunner.class);
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    private static String function(String body) {
        return "int maximum(const int a[], int n) { " + body + " }";
    }

    @Test
    void checksBothBugsAgainstTheReferenceWithConcurrentRuns() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = Pilot.CASES.stream()
                    .map(c -> pool.submit(() -> runner.execute(c.code(), c.input()))).toList();
            for (int i = 0; i < results.size(); i++) {
                assertEquals(Pilot.CASES.get(i).expected(), results.get(i).get(15, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void refusesExcessWorkAndReleasesCapacityAfterTimeout() throws Exception {
        var start = new CyclicBarrier(3);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var runs = IntStream.range(0, 3).mapToObj(i -> pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return runner.execute(function("for (;;) {}"), 0);
            })).toList();
            int timedOut = 0;
            int rejected = 0;
            for (var run : runs) {
                var result = run.get(10, TimeUnit.SECONDS);
                if (result == TIMEOUT) {
                    timedOut++;
                }
                if (result == FAILED) {
                    rejected++;
                }
            }
            assertEquals(2, timedOut);
            assertEquals(1, rejected);
        }
        assertEquals(new Observation(1, true), runner.execute(function("return a[0];"), 1));
    }

    @Test
    void timeoutReapsChildrenAndTheNextRunStartsClean() {
        String code = "#include <stdio.h>\n" + function("puts(\"value=0\"); fflush(stdout); for (;;) {}");
        assertEquals(TIMEOUT, runner.execute(code, 0));
        assertFalse(ProcessHandle.current().descendants().anyMatch(ProcessHandle::isAlive));
        assertEquals(new Observation(2, true), runner.execute(function("return a[n - 1];"), -2, 1, 0, 2));
    }

    @Test
    void cancellationStopsTheActiveProcessAndPreservesTheInterrupt() throws Exception {
        var result = new AtomicReference<ArrayMaximumRunner.Result>();
        var worker = Thread.startVirtualThread(() -> result.set(runner.execute(function("for (;;) {}"), 0)));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
        List<ProcessHandle> children;
        do {
            Thread.sleep(5);
            children = ProcessHandle.current().descendants().toList();
        } while (children.isEmpty() && worker.isAlive() && System.nanoTime() < deadline);
        worker.interrupt();
        worker.join(3000);
        assertFalse(children.isEmpty());
        assertFalse(worker.isAlive());
        assertTrue(worker.isInterrupted());
        assertEquals(FAILED, result.get());
        assertFalse(children.stream().anyMatch(ProcessHandle::isAlive));
    }

    @Test
    void rejectsCompilationErrorsCrashesAndExcessOutput() {
        for (String code : List.of("#error synthetic", function("if (n > 1) return 1;"),
                function("return *(volatile int *)0;"),
                "#include <stdio.h>\n#include <stdlib.h>\n" + function("puts(\"value=1\"); exit(1);"),
                "#include <stdio.h>\n#include <stdlib.h>\n" + function("puts(\"value=2147483648\"); exit(0);"),
                "#include <stdio.h>\n" + function("printf(\"1\"); return 1;"),
                "#include <stdio.h>\n" + function("for(int i=0; i<1000; i++) puts(\"noise\"); return 0;"))) {
            assertEquals(FAILED, runner.execute(code, 1));
        }
    }

    @Test
    void acceptsSignedIntegerBoundaries() {
        assertEquals(new Observation(Integer.MIN_VALUE, false),
                runner.execute(function("return -2147483647 - 1;"), 1));
        assertEquals(new Observation(Integer.MAX_VALUE, false),
                runner.execute(function("return 2147483647;"), 1));
    }

    @Test
    void deniesFilesSocketsChildProcessesAndExecutableMemoryAtRuntime() {
        String headers = "#include <fcntl.h>\n#include <sys/socket.h>\n#include <unistd.h>\n#include <sys/mman.h>\n";
        for (String call : List.of("open(\"/program\", O_RDONLY);", "socket(AF_INET, SOCK_STREAM, 0);",
                "fork();", "mprotect(0, 0, PROT_EXEC);")) {
            String code = headers + function("if (a[0]) { " + call + " } return 0;");
            assertEquals(new Observation(0, true), runner.execute(code, 0));
            assertEquals(FAILED, runner.execute(code, 1));
        }
    }

    @Test
    void keepsHostFilesAndLauncherSettingsOutsideTheJail() {
        String path = Path.of("pom.xml").toAbsolutePath().toString();
        String code = "#if __has_include(\"" + path + "\")\n#error visible\n#endif\n#include <stdlib.h>\n"
                + function("return getenv(\"PILOT_DIR\") != NULL || getenv(\"RUN_DIR\") != NULL;");
        assertEquals(new Observation(0, true), runner.execute(code, 0));
    }

    @Test
    void enforcesAddressSpaceLimit() {
        String code = "#include <sys/resource.h>\n" + function("""
                struct rlimit limit;
                if (getrlimit(RLIMIT_AS, &limit)) return -1;
                return limit.rlim_max / 1048576;
                """);
        assertEquals(new Observation(64, false), runner.execute(code, 1));
    }

    @Test
    void missingCgroupDelegationStopsExecution() {
        String root = Path.of("").toAbsolutePath().toString();
        for (String invalid : List.of("", " ", root, "/sys/fs/cgroup", "relative/path")) {
            var restricted = new ArrayMaximumRunner(System.getProperty("wuxin.nsjail"), root, invalid);
            assertEquals(FAILED, restricted.execute(function("return 0;"), 0));
        }
    }
}
