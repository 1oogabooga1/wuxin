package dev.wuxin.mcp.tool;

import java.util.List;

record CourseToolAuditEvent(String event, String tool, CourseToolOutcome outcome,
                            List<String> fields, long elapsedNanos) {
    CourseToolAuditEvent {
        fields = outcome == CourseToolOutcome.RETURNED ? List.copyOf(fields) : List.of();
    }
}
