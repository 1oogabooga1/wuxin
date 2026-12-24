package dev.wuxin.sandbox;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static dev.wuxin.sandbox.ArrayMaximumRunner.Failure.FAILED;
import static dev.wuxin.sandbox.ArrayMaximumRunner.Failure.INVALID_REQUEST;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ArrayMaximumRunnerTest {
    private static final String CODE = "int maximum(const int a[], int n) { return a[0]; }";
    private final String root = Path.of("").toAbsolutePath().toString();
    private final ArrayMaximumRunner runner = new ArrayMaximumRunner(root + "/missing-nsjail", root, "");

    @Test
    void rejectsMalformedSourceBeforeLaunch() {
        assertEquals(INVALID_REQUEST, runner.execute(null, 0));
        for (String code : List.of("", " \n", "x\0", "\ud800", "x".repeat(16385), "界".repeat(5462))) {
            assertEquals(INVALID_REQUEST, runner.execute(code, 0));
        }
    }

    @Test
    void rejectsInputsOutsideThePilot() {
        assertEquals(INVALID_REQUEST, runner.execute(CODE, (int[]) null));
        assertEquals(INVALID_REQUEST, runner.execute(CODE));
        assertEquals(INVALID_REQUEST, runner.execute(CODE, -3));
        assertEquals(INVALID_REQUEST, runner.execute(CODE, 1, 3));
        assertEquals(INVALID_REQUEST, runner.execute(CODE, 1, 2, 0, -2, 1));
    }

    @Test
    void missingJailCannotProduceAnObservation() {
        assertEquals(FAILED, runner.execute(CODE, -2, 2));
        assertEquals(FAILED, runner.execute(CODE + " ".repeat(16384 - CODE.length()), 0));
    }
}
