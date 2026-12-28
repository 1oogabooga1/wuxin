package dev.wuxin.mcp.tool;

import io.modelcontextprotocol.json.McpJsonDefaults;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.PrintStream;
import java.util.List;

/** One server process serves one hint. The host can collect its stderr separately. */
@Component
final class CourseToolAudit {
    private final boolean enabled;
    private final PrintStream output;

    @Autowired
    CourseToolAudit(@Value("${wuxin.mcp.audit:false}") String enabled) {
        // Keep the original opt-in rule. Only "true" enables measurements.
        this(Boolean.parseBoolean(enabled), System.err);
    }

    CourseToolAudit(boolean enabled, PrintStream output) {
        this.enabled = enabled;
        this.output = output;
    }

    // Tool and field names come from registration. Never pass a request, result or exception.
    void record(String tool, List<String> fields, CourseToolOutcome outcome, long elapsedNanos) {
        if (!enabled) {
            return;
        }
        try {
            var event = new CourseToolAuditEvent("course_tool", tool, outcome, fields, elapsedNanos);
            output.println(McpJsonDefaults.getMapper().writeValueAsString(event));
        } catch (IOException | RuntimeException ignored) {
            // Optional measurements must never replace a tool result or mask a provider failure.
            return;
        }
    }
}
