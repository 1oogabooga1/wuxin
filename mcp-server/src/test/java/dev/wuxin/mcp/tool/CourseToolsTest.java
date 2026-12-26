package dev.wuxin.mcp.tool;

import dev.wuxin.mcp.model.CourseScope;
import dev.wuxin.mcp.provider.CourseContextProvider;
import dev.wuxin.mcp.provider.LocalCourseAdapter;
import dev.wuxin.mcp.provider.PostgresCourseAdapter;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseToolsTest {
    private final ByteArrayOutputStream events = new ByteArrayOutputStream();
    private final CourseTools configuration = new CourseTools(new CourseToolAudit(true, new PrintStream(events)));
    private final CourseScope scope = new CourseScope("demo-a", "array-max");

    @Test
    void exposesOnlyReadOnlyToolsAndRejectsOverrides() throws IOException {
        var tools = configuration.tools(new LocalCourseAdapter(scope));
        assertEquals(3, tools.size());
        assertEquals(Set.of("get_current_task", "get_my_attempt", "get_visible_feedback"),
                tools.stream().map(spec -> spec.tool().name()).collect(Collectors.toSet()));
        for (var spec : tools) {
            assertTrue(spec.tool().annotations().readOnlyHint());
            assertFalse(spec.tool().annotations().destructiveHint());
            assertEquals(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false),
                    spec.tool().inputSchema());
            for (String key : Set.of("studentId", "taskId", "attemptId", "unexpected")) {
                var request = CallToolRequest.builder(spec.tool().name()).arguments(Map.of(key, "demo-b")).build();
                var result = spec.callHandler().apply(null, request);
                assertTrue(result.isError());
                assertNull(result.structuredContent());
                assertEquals("This tool takes no arguments.", ((TextContent) result.content().getFirst()).text());
                assertEvent(spec.tool().name(), "REJECTED", List.of());
            }
        }
    }

    @Test
    void textAndStructuredJsonContainOnlyTheDocumentedFields() throws IOException {
        var course = new LocalCourseAdapter(scope);
        var expected = Map.of(
                "get_current_task", Map.of("task", Map.of("statement", course.currentTask().statement(),
                        "topic", "C arrays")),
                "get_my_attempt", Map.of("attempt", Map.of("code", course.myAttempt().orElseThrow().code())),
                "get_visible_feedback", Map.of("feedback", Map.of("verdict", "Wrong Answer", "diagnostics", "")));
        var mapper = McpJsonDefaults.getMapper();
        for (var spec : configuration.tools(course)) {
            var name = spec.tool().name();
            var result = spec.callHandler().apply(null, CallToolRequest.builder(name).build());
            assertEquals(expected.get(name), mapper.convertValue(result.structuredContent(), Map.class));
            assertEquals(1, result.content().size());
            var text = (TextContent) result.content().getFirst();
            assertEquals(expected.get(name), mapper.readValue(text.text(), Map.class));
            var returned = expected.get(name).entrySet().iterator().next();
            var fields = returned.getValue().keySet().stream()
                    .map(key -> returned.getKey() + "." + key).sorted().toList();
            assertEvent(name, "RETURNED", fields);
        }
    }

    @Test
    void repeatedEmptyReadsDoNotClaimAnyFields() throws IOException {
        var beginner = new LocalCourseAdapter(new CourseScope("demo-new", "array-max"));
        for (var spec : configuration.tools(beginner)) {
            String name = spec.tool().name();
            if (name.equals("get_current_task")) {
                continue;
            }
            for (int i = 0; i < 2; i++) {
                var result = spec.callHandler().apply(null, CallToolRequest.builder(name).build());
                assertEquals(Map.of(), result.structuredContent());
                assertEvent(name, "EMPTY", List.of());
            }
        }
    }

    @Test
    void disabledAuditWritesNothing() {
        var silent = new CourseTools(new CourseToolAudit(false, new PrintStream(events)));
        for (var spec : silent.tools(new LocalCourseAdapter(scope))) {
            var result = spec.callHandler().apply(null, CallToolRequest.builder(spec.tool().name()).build());
            assertFalse(Boolean.TRUE.equals(result.isError()));
        }
        assertEquals(0, events.size());
    }

    @Test
    void invalidAuditMetadataDoesNotEscapeOrEmitAPartialEvent() {
        var audit = new CourseToolAudit(true, new PrintStream(events));
        audit.record("get_current_task", null, CourseToolOutcome.RETURNED, 1);
        assertEquals(0, events.size());
    }

    @Test
    void brokenAuditOutputCannotChangeAReadOrDenial() {
        var broken = new PrintStream(events) {
            @Override
            public void println(String line) {
                throw new IllegalStateException("synthetic write failure");
            }
        };
        var tools = new CourseTools(new CourseToolAudit(true, broken));
        var course = new LocalCourseAdapter(scope);
        var denied = new LocalCourseAdapter(new CourseScope("unknown", "array-max"));
        var request = CallToolRequest.builder("get_current_task").build();
        var success = taskTool(tools, course).callHandler().apply(null, request);
        var failure = taskTool(tools, denied).callHandler().apply(null, request);
        assertEquals(Map.of("task", course.currentTask()), success.structuredContent());
        assertTrue(failure.isError());
        assertNull(failure.structuredContent());
    }

    @Test
    void concurrentCallsKeepTheirOwnOutcomeAndWriteWholeLines() throws IOException {
        var task = taskTool(configuration, new LocalCourseAdapter(scope));
        var read = CallToolRequest.builder(task.tool().name()).build();
        var override = CallToolRequest.builder(task.tool().name()).arguments(Map.of("override", "ignored")).build();
        IntStream.range(0, 32).parallel().forEach(i ->
                task.callHandler().apply(null, i % 2 == 0 ? read : override));

        var lines = events.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(32, lines.size());
        int returned = 0;
        for (String line : lines) {
            var event = McpJsonDefaults.getMapper().readValue(line, Map.class);
            if ("RETURNED".equals(event.get("outcome"))) {
                returned++;
                assertEquals(List.of("task.statement", "task.topic"), event.get("fields"));
            } else {
                assertEquals("REJECTED", event.get("outcome"));
                assertEquals(List.of(), event.get("fields"));
            }
        }
        assertEquals(16, returned);
    }

    @Test
    void unknownStudentCannotReadAnyContext() throws IOException {
        assertUnavailable(new LocalCourseAdapter(new CourseScope("unknown", "array-max")), "DENIED");
    }

    @Test
    void databaseFailureDoesNotLeakDetailsOrFallBackToDemoData() throws IOException {
        var unavailable = new PGSimpleDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                throw new SQLException("private database details");
            }
        };
        var course = new PostgresCourseAdapter(JdbcClient.create(unavailable), scope);
        var failure = assertThrows(DataAccessException.class, course::myAttempt);
        assertEquals("private database details", failure.getMostSpecificCause().getMessage());
        assertUnavailable(course, "FAILED");
    }

    private static SyncToolSpecification taskTool(CourseTools tools, CourseContextProvider course) {
        return tools.tools(course).stream().filter(spec -> spec.tool().name().equals("get_current_task"))
                .findFirst().orElseThrow();
    }

    private void assertUnavailable(CourseContextProvider course, String outcome) throws IOException {
        for (var spec : configuration.tools(course)) {
            var result = spec.callHandler().apply(null, CallToolRequest.builder(spec.tool().name()).build());
            assertTrue(result.isError());
            assertNull(result.structuredContent());
            assertEquals(1, result.content().size());
            assertEquals("Course context unavailable.", ((TextContent) result.content().getFirst()).text());
            assertFalse(result.content().toString().contains("private database details"));
            assertEvent(spec.tool().name(), outcome, List.of());
        }
    }

    private void assertEvent(String tool, String outcome, List<String> fields) throws IOException {
        var lines = events.toString(StandardCharsets.UTF_8).lines().toList();
        events.reset();
        assertEquals(1, lines.size());
        var event = McpJsonDefaults.getMapper().readValue(lines.getFirst(), Map.class);
        assertEquals(Set.of("event", "tool", "outcome", "fields", "elapsedNanos"), event.keySet());
        assertEquals("course_tool", event.get("event"));
        assertEquals(tool, event.get("tool"));
        assertEquals(outcome, event.get("outcome"));
        assertEquals(fields, ((List<?>) event.get("fields")).stream().map(String.class::cast).sorted().toList());
        assertTrue(((Number) event.get("elapsedNanos")).longValue() >= 0);
    }
}
