# Wuxin 五芯 · Course context over MCP

The prototype runs Spring Boot 4.2.1 and Spring AI 2.1.1 over STDIO. A trusted host starts one process for **one hint request** with a fixed student and task. The demo uses synthetic data. Login, hint generation, policy enforcement before display and live Lexue integration are future work. Live access requires university approval and an agreed field mapping.

| Tool | Structured result |
|---|---|
| `get_current_task()` | `task` with `statement` and `topic` |
| `get_my_attempt()` | `attempt` with `code`, or `{}` if no submission was selected |
| `get_visible_feedback()` | `feedback` with `verdict` and `diagnostics`, or `{}` if no submission was selected or grading is pending |

All three tools are read-only and reject arguments. The server returns the same JSON as text. IDs stay outside tool arguments and results. The tools expose no hidden tests, reference solutions or submission actions. Treat student code and diagnostics as untrusted text.

## Local demo

Run from the repository root with JDK 21. The build produces a normal module JAR and an executable Spring Boot JAR.

```sh
./mvnw clean verify
JAR=mcp-server/target/mcp-server-0.1.0-SNAPSHOT-exec.jar
WUXIN_SOURCE=demo WUXIN_STUDENT_ID=demo-a WUXIN_TASK_ID=array-max \
  java -jar "$JAR"
```

The server waits for JSON-RPC on stdin. Stdout is reserved for MCP. Close stdin to exit. Choose `demo-a` for the zero-initialization bug, `demo-b` for the skipped last element or `demo-new` for no attempt.

## Measure field access

The Spring property `wuxin.mcp.audit` defaults to `false`. To measure one hint, set `WUXIN_MCP_AUDIT=true` in the trusted server environment. For the demo, use the JAR built above.

```sh
WUXIN_MCP_AUDIT=true WUXIN_SOURCE=demo WUXIN_STUDENT_ID=demo-a WUXIN_TASK_ID=array-max \
  java -jar "$JAR"
```

The server writes one JSON line to **stderr** for each call that reaches a course tool handler. Stdout and the three MCP results stay unchanged. This event comes from one local demo run.

```json
{"event":"course_tool","tool":"get_my_attempt","outcome":"RETURNED","fields":["attempt.code"],"elapsedNanos":1117631}
```

| Outcome | Fields recorded |
|---|---|
| `RETURNED` | `task.statement` and `task.topic`, `attempt.code`, or `feedback.verdict` and `feedback.diagnostics`. A returned empty string still counts. |
| `EMPTY` | None. The tool returned `{}` because no attempt was selected or feedback is pending. |
| `REJECTED` | None. The handler received unexpected arguments. |
| `DENIED` | None. The provider denied access. |
| `FAILED` | None. The handler could not complete the read or build its response. |

Drain stderr separately for each server process. Count `course_tool` lines for handler calls, including repeats, and take the union of `fields` for distinct fields per hint. The SDK can reject a request before dispatch, for example when it contains extra arguments. Such requests generate no handler event. Count attempted calls at the trusted host if the experiment needs them.

`elapsedNanos` measures server handling through result construction. It excludes process startup, transport and model time. A returned field describes the response prepared by the server. It does not establish that the model saw the field.

The audit uses fixed tool and field names. It excludes IDs, arguments, values and exception text. Collection is best effort. A failed audit write leaves the tool result unchanged. Treat missing events as incomplete measurements and keep stderr separate from learner-facing output.

## Agent integration

The future tutor can depend on [CourseContext](../agent-service/src/main/java/dev/wuxin/agent/course/CourseContext.java) alone. The backend owns the client. Inject `CourseClientFactory`, supply trusted absolute paths and derive both IDs from the authenticated session. Never accept scope, commands, environment variables or database settings from a model or browser.

```java
var server = ServerParameters.builder(javaPath)
        .args("-jar", serverJarPath)
        .env(Map.of("WUXIN_SOURCE", "demo", "WUXIN_STUDENT_ID", studentId, "WUXIN_TASK_ID", taskId))
        .build();
try (var client = courseClientFactory.open(server)) {
    CourseContext course = client;
    var task = course.currentTask();
    var attempt = course.myAttempt();
    var feedback = course.visibleFeedback();
}
```

Share the factory only. A missing or non-executable absolute command path or a nonpositive timeout is a configuration error. Each `open` initializes a new client, applies Spring AI customizers and uses the configured request timeout for initialization and calls. The factory closes a failed client. After a successful open, use try-with-resources and close the adapter at the end of the hint, including on failure. Never reuse it for another hint, even if both IDs are unchanged.

`McpClientAdapter` validates the structured payload and maps it into independent agent records. A valid empty object means `Optional.empty()` only for code or feedback. An empty task or malformed fields raise `InvalidCourseResponseException`. Tool errors and communication failures raise `CourseContextUnavailableException`. Communication failures retain the SDK cause for internal diagnosis. Stop on any failure. A learner with no attempt can be asked to try first.

## Selection and authorization

The server creates one `CourseContextProvider` per process. Reading the task alone leaves the submission undecided. The first code or feedback call selects the latest authorized attempt by `submitted_at DESC, attempt_id DESC`. Concurrent attempt reads are serialized within that provider. An authorized first read with no submission fixes an empty selection for this hint.

If A was selected and B arrives, the current hint still reads A. A new hint can see B. Only the ID or absence is retained. The next read can see feedback published later for A. Importers must keep submitted code and attempt IDs stable and create a new row for each new submission.

Each PostgreSQL read uses a single parameterized statement. It checks the student, task, grant and hint switch against the same snapshot as the requested data. Pinned lookups also match the attempt ID within that scope. No transaction or connection spans calls. A revoked grant or disabled hints block subsequent reads, even with an empty selection. A deleted or reassigned attempt fails the next attempt-dependent read. There is no substitution.

A denied lookup raises `CourseAccessDeniedException`. Database errors remain Spring data access exceptions internally. Both return the same generic MCP tool error, with no demo fallback. The host must still recheck hint policy before displaying a hint.

## PostgreSQL

Use a dedicated PostgreSQL database and keep credentials outside the repository. Set `WUXIN_DB_URL` to a PostgreSQL JDBC URL such as `jdbc:postgresql://localhost:5432/wuxin`. Set `WUXIN_DB_USER` and `WUXIN_DB_PASSWORD` for a migration role with permission to create tables and indexes. Run the separate migration command with the JAR built above.

```sh
java -jar "$JAR" --migrate
```

[Liquibase](src/main/resources/db/course.sql) creates empty tables and records the changeset. A trusted importer can populate them separately. Use globally unique task keys and pseudonymous student keys. Enable `course_task.hints_enabled` and grant `task_access.allowed` explicitly. Store only student-visible feedback. Leave `visible_verdict` null and diagnostics empty while grading is pending. Revoke a grant by setting `allowed=false` to preserve history.

For runtime, use a **separate role** with schema usage and only SELECT on `course_task`, `task_access` and `student_attempt`. Supply its credentials through the three database variables in the server environment, along with `WUXIN_SOURCE=postgres`, `WUXIN_STUDENT_ID` and `WUXIN_TASK_ID`. Keep migration credentials out of that environment. Start the same JAR without `--migrate`. Runtime connections use PostgreSQL read-only mode without a connection pool.

## Testing

From the repository root, run `./mvnw -v` and `./mvnw clean verify`. The default suite uses synthetic data and starts local STDIO processes. It skips PostgreSQL tests unless one of the following options is configured.

- **Disposable PostgreSQL database** — Set `WUXIN_TEST_DB_URL` to a PostgreSQL JDBC URL and provide `WUXIN_TEST_DB_USER` and `WUXIN_TEST_DB_PASSWORD`. Run `./mvnw clean verify`. Use a database reserved for testing with permission to create and drop schemas. Never point these settings at personal or production data.
- **Testcontainers** — With Docker running and `WUXIN_TEST_DB_URL` unset, run `./mvnw clean verify -Dwuxin.testcontainers=true` to launch a temporary PostgreSQL 17 container. An explicit test URL takes precedence.

Each database test creates a unique schema, applies Liquibase and drops that schema afterward. The suite checks migration replay, scope isolation, revocation, pending feedback, missing attempts, concurrent reads and submissions arriving between calls.

## Package guide

| Package | Responsibility |
|---|---|
| `dev.wuxin.mcp` | `CourseServer` starts the process, selects the provider or dispatches migrations. |
| `dev.wuxin.mcp.config` | `CourseDatabase` configures PostgreSQL and Liquibase. |
| `dev.wuxin.mcp.model`, `.provider`, `.exception` | Scope, records, provider contract, demo and PostgreSQL adapters, access failure. |
| `dev.wuxin.mcp.tool` | `CourseTools` registers tools, checks arguments, serializes results and translates errors. `CourseToolAudit` emits optional field-access measurements. |
| `dev.wuxin.agent.course`, `.course.model` | Transport-independent interface and agent records. |
| `dev.wuxin.agent.mcp`, `.exception` | Client factory, protocol adapter and integration failures. |

One JVM per hint adds startup and memory costs. Concurrent hints can also open separate database connections. Measure these costs before scaling. A future evaluation of shared Streamable HTTP would need explicit, isolated request state and trusted identity propagation.
