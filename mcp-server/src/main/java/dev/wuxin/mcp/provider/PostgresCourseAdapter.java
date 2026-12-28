package dev.wuxin.mcp.provider;

import dev.wuxin.mcp.exception.CourseAccessDeniedException;
import dev.wuxin.mcp.model.CourseScope;
import dev.wuxin.mcp.model.CourseTask;
import dev.wuxin.mcp.model.StudentAttempt;
import dev.wuxin.mcp.model.VisibleFeedback;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Types;
import java.util.Optional;

/**
 * One instance per hint request. Only the submission identity survives between reads.
 * Each statement checks permission and reads current data in the same database snapshot.
 */
public final class PostgresCourseAdapter implements CourseContextProvider {
    private static final String AUTHORIZED = """
            FROM course_task t
            JOIN task_access g ON g.task_id = t.task_id
            WHERE g.student_id = :student AND t.task_id = :task AND g.allowed AND t.hints_enabled
            """;

    // No authorized row means denial. An authorized row with a null attempt ID means
    // either no first submission or loss of a previously selected submission.
    private static final String ATTEMPT = """
            SELECT a.* FROM (SELECT g.student_id, t.task_id %s) permitted
            LEFT JOIN LATERAL (
                SELECT s.attempt_id, %s FROM student_attempt s
                WHERE s.student_id = permitted.student_id AND s.task_id = permitted.task_id
                %s
            ) a ON true
            """;
    private static final String LATEST = "ORDER BY s.submitted_at DESC, s.attempt_id DESC LIMIT 1";
    private static final String PINNED = "AND s.attempt_id = :attemptId";

    private final JdbcClient jdbc;
    private final CourseScope scope;

    // Guarded by readAttempt. A resolved null ID pins the absence of a submission.
    private boolean resolved;
    private Long attemptId;

    public PostgresCourseAdapter(JdbcClient jdbc, CourseScope scope) {
        this.jdbc = jdbc;
        this.scope = scope;
    }

    @Override
    public CourseTask currentTask() {
        return authorized("SELECT t.statement, t.topic " + AUTHORIZED)
                .query((row, index) -> new CourseTask(row.getString("statement"), row.getString("topic")))
                .optional()
                .orElseThrow(CourseAccessDeniedException::new);
    }

    @Override
    public Optional<StudentAttempt> myAttempt() {
        return readAttempt("s.code", (row, index) -> new StudentAttempt(row.getString("code")));
    }

    @Override
    public Optional<VisibleFeedback> visibleFeedback() {
        return readAttempt("s.visible_verdict, s.visible_diagnostics", (row, index) -> {
            String verdict = row.getString("visible_verdict");
            return verdict == null ? null : new VisibleFeedback(verdict, row.getString("visible_diagnostics"));
        });
    }

    private synchronized <T> Optional<T> readAttempt(String columns, RowMapper<T> mapper) {
        var query = authorized(ATTEMPT.formatted(AUTHORIZED, columns, resolved ? PINNED : LATEST));
        if (resolved) {
            query.param("attemptId", attemptId, Types.BIGINT);
        }

        var result = query.query((row, index) -> {
            Long id = row.getObject("attempt_id", Long.class);
            return new AttemptRow<>(id, id == null ? null : mapper.mapRow(row, index));
        }).optional().orElseThrow(CourseAccessDeniedException::new);

        if (!resolved) {
            attemptId = result.id();
            resolved = true;
        } else if (attemptId != null && result.id() == null) {
            throw new CourseAccessDeniedException();
        }
        return Optional.ofNullable(result.value());
    }

    private JdbcClient.StatementSpec authorized(String sql) {
        return jdbc.sql(sql).param("student", scope.studentId()).param("task", scope.taskId());
    }

    private record AttemptRow<T>(Long id, T value) { }
}
