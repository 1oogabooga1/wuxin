package dev.wuxin.mcp.tool;

import dev.wuxin.mcp.exception.CourseAccessDeniedException;
import dev.wuxin.mcp.provider.CourseContextProvider;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@Configuration(proxyBeanMethods = false)
class CourseTools {
    private static final Map<String, Object> NO_ARGUMENTS = Map.of(
            "type", "object", "properties", Map.of(), "additionalProperties", false);
    private static final String UNAVAILABLE = "Course context unavailable.";
    private final CourseToolAudit audit;

    CourseTools(CourseToolAudit audit) {
        this.audit = audit;
    }

    @Bean
    List<SyncToolSpecification> tools(CourseContextProvider course) {
        return List.of(currentTaskTool(course), myAttemptTool(course), visibleFeedbackTool(course));
    }

    private SyncToolSpecification currentTaskTool(CourseContextProvider course) {
        return tool("get_current_task", "Read the active exercise statement and topic.",
                List.of("task.statement", "task.topic"),
                () -> Map.of("task", course.currentTask()));
    }

    private SyncToolSpecification myAttemptTool(CourseContextProvider course) {
        return tool("get_my_attempt", "Read your code for the attempt selected for this hint.",
                List.of("attempt.code"),
                () -> course.myAttempt().map(attempt -> Map.of("attempt", attempt)).orElse(Map.of()));
    }

    private SyncToolSpecification visibleFeedbackTool(CourseContextProvider course) {
        return tool("get_visible_feedback", "Read published feedback for the attempt selected for this hint.",
                List.of("feedback.verdict", "feedback.diagnostics"),
                () -> course.visibleFeedback().map(feedback -> Map.of("feedback", feedback)).orElse(Map.of()));
    }

    private SyncToolSpecification tool(String name, String description, List<String> fields,
                                       Supplier<Map<String, ?>> lookup) {
        var tool = Tool.builder(name, NO_ARGUMENTS)
                .description(description)
                .annotations(ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false)
                        .idempotentHint(true).openWorldHint(false).build())
                .build();
        return new SyncToolSpecification(tool, (exchange, request) -> executeTool(name, fields, lookup, request));
    }

    private CallToolResult executeTool(String name, List<String> fields, Supplier<Map<String, ?>> lookup,
                                       CallToolRequest request) {
        long started = System.nanoTime();
        CourseToolOutcome outcome = CourseToolOutcome.FAILED;
        try {
            if (request.arguments() != null && !request.arguments().isEmpty()) {
                outcome = CourseToolOutcome.REJECTED;
                return error("This tool takes no arguments.");
            }
            var response = lookup.get();
            var result = success(response);
            outcome = response.isEmpty() ? CourseToolOutcome.EMPTY : CourseToolOutcome.RETURNED;
            return result;
        } catch (CourseAccessDeniedException e) {
            outcome = CourseToolOutcome.DENIED;
            return error(UNAVAILABLE);
        } catch (DataAccessException | IOException e) {
            return error(UNAVAILABLE);
        } finally {
            audit.record(name, fields, outcome, System.nanoTime() - started);
        }
    }

    private static CallToolResult success(Map<String, ?> response) throws IOException {
        return CallToolResult.builder().structuredContent(response)
                .addTextContent(McpJsonDefaults.getMapper().writeValueAsString(response)).build();
    }

    private static CallToolResult error(String message) {
        return CallToolResult.builder().isError(true).addTextContent(message).build();
    }
}
