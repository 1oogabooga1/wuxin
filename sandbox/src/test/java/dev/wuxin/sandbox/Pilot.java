package dev.wuxin.sandbox;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.List;

import static dev.wuxin.sandbox.ArrayMaximumRunner.Observation;

record Pilot(String code, int[] input, Observation expected) {
    // The two synthetic mistakes in LocalCourseAdapter, independent of any course connection.
    private static final String A = """
            int maximum(const int a[], int n) {
                int best = 0;
                for (int i = 0; i < n; ++i)
                    if (a[i] > best) best = a[i];
                return best;
            }
            """;
    private static final String B = """
            int maximum(const int a[], int n) {
                int best = a[0];
                for (int i = 1; i < n - 1; ++i)
                    if (a[i] > best) best = a[i];
                return best;
            }
            """;

    static final List<Pilot> CASES = List.of(
            new Pilot(A, new int[]{-2, -1}, new Observation(0, false)),
            new Pilot(B, new int[]{-2, -1}, new Observation(-2, false)),
            new Pilot(A, new int[]{-2, -2}, new Observation(0, false)),
            new Pilot(B, new int[]{-2, -2}, new Observation(-2, true)),
            new Pilot(A, new int[]{-2, 1}, new Observation(1, true)),
            new Pilot(B, new int[]{-2, 1}, new Observation(-2, false)),
            new Pilot(A, new int[]{2, 1}, new Observation(2, true)),
            new Pilot(B, new int[]{2, 1}, new Observation(2, true)));

    static ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(ArrayMaximumRunner.class)
                .web(WebApplicationType.NONE)
                .properties("wuxin.sandbox.root=" + Path.of("").toAbsolutePath())
                .run();
    }
}
