package dev.wuxin.mcp.tool;

import io.modelcontextprotocol.json.McpJsonDefaults;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Map;

/** One server process serves one hint. The host can collect its stderr separately. */
@Component
final class CourseToolAudit {
    enum Outcome {
        RETURNED, EMPTY, REJECTED, DENIED, FAILED
    }

    private final boolean enabled;
    private final PrintStream output;

    CourseToolAudit() {
        this(Boolean.parseBoolean(System.getenv("WUXIN_MCP_AUDIT")), System.err);
    }

    CourseToolAudit(boolean enabled, PrintStream output) {
        this.enabled = enabled;
        this.output = output;
    }

    // Tool and field names come from registration. Never pass a request, result or exception.
    void record(String tool, List<String> fields, Outcome outcome, long elapsedNanos) {
        if (!enabled) {
            return;
        }
        var event = Map.of(
                "event", "course_tool",
                "tool", tool,
                "outcome", outcome.name(),
                "fields", outcome == Outcome.RETURNED ? fields : List.of(),
                "elapsedNanos", elapsedNanos);
        try {
            output.println(McpJsonDefaults.getMapper().writeValueAsString(event));
        } catch (IOException | RuntimeException ignored) {
            // Optional measurements must never replace a tool result or mask a provider failure.
        }
    }
}
