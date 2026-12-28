package dev.wuxin.sandbox;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Host-side pilot for synthetic array-max functions. Never pass a reference value into the jail. */
@Service
public final class ArrayMaximumRunner {
    public sealed interface Result permits Observation, Failure { }

    public record Observation(int value, boolean matchesReference) implements Result { }

    public enum Failure implements Result { INVALID_REQUEST, TIMEOUT, FAILED }

    private static final int MAX_SOURCE_BYTES = 16 * 1024;
    private static final Pattern OUTPUT = Pattern.compile("value=(0|-?[1-9][0-9]{0,9})\n");
    private final NsJail jail;
    // One pair of pilot functions per service. Never queue source or spawn an unbounded pool.
    private final Semaphore slots = new Semaphore(2);

    public ArrayMaximumRunner(@Value("${wuxin.nsjail}") String binary,
                              @Value("${wuxin.sandbox.root}") String root,
                              @Value("${wuxin.sandbox.cgroup:}") String cgroup) {
        this.jail = new NsJail(Path.of(binary), Path.of(root), cgroup);
    }

    public Result execute(String code, int... input) {
        if (code == null || code.length() > MAX_SOURCE_BYTES || code.isBlank() || code.indexOf('\0') >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(code)
                || code.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_BYTES
                || input == null || input.length < 1 || input.length > 4) {
            return Failure.INVALID_REQUEST;
        }
        int[] values = input.clone();
        if (Arrays.stream(values).anyMatch(v -> v < -2 || v > 2)) {
            return Failure.INVALID_REQUEST;
        }
        String candidate = Arrays.stream(values).mapToObj(Integer::toString)
                .collect(Collectors.joining(" ", values.length + " ", "\n"));
        if (!slots.tryAcquire()) {
            return Failure.FAILED;
        }
        try {
            var match = OUTPUT.matcher(jail.run(code, candidate));
            if (!match.matches()) {
                return Failure.FAILED;
            }
            int value = Integer.parseInt(match.group(1));
            return new Observation(value, value == Arrays.stream(values).max().orElseThrow());
        } catch (TimeoutException e) {
            return Failure.TIMEOUT;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Failure.FAILED;
        } catch (IOException | NumberFormatException e) {
            return Failure.FAILED;
        } finally {
            slots.release();
        }
    }
}
