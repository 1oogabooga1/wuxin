# Security review for the array maximum pilot

**Decision** — Keep the pilot offline and limited to team-written synthetic examples. Both jails share the worker kernel. The submitted function and the C harness share an address space, so even a correctly framed integer can be fabricated. An observation can support a classroom demonstration. It cannot certify a submission or authorize a hint.

## What changed

| Boundary | Review finding | Control and verification |
|---|---|---|
| Compilation | Source reaches GCC before the runtime filter applies. | Both launchers now apply a separate compiler syscall allowlist. The toolchain can start ordinary compilation subprocesses. Socket creation, mounting and namespace creation are outside the list. An empty compiler filter stopped the Python runner in a regression test. |
| Execution | Static startup needs to change memory protections. | Both runtime filters deny adding execute permission with `mprotect`. Tests exercise the same function with and without the restricted operation. |
| Resource limits | An empty cgroup setting previously allowed Java execution. | The host must give a delegated cgroup path or explicitly choose `rlimits-only` for synthetic local tests. A missing, invalid or unusable path yields no observation. A Linux VM check confirmed the CPU, memory, process and zero-swap settings during execution and cleanup after a timeout. |
| Concurrent calls | Three simultaneous requests could start three compiler jobs. | One Java service admits one pair at a time. In the regression test two jobs time out, one is rejected and the next valid call succeeds. |
| Temporary files | Java writes source, binary and output on the host. | Java checks for tmpfs before writing source, creates an owner-only directory and removes it on return. The Python baseline uses anonymous memory files. |

See the [worker setup and test commands](README.md#test-the-java-runner), [compiler policy](nsjail/compile.cfg), [runtime policy](nsjail/run.cfg) and [Python launcher](runner.py). The filters target Debian 13 x86-64. Retest both stages after changing the kernel, compiler, libc or jail tools.

## Course access boundary

Only the trusted host may select the learner, exercise, executable paths, policies and resource limits. A future backend should send the runner only the synthetic C function and candidate integers. Keep database credentials, identifiers, reference values, feedback and MCP configuration on the trusted side. Treat source, diagnostics and program output as untrusted data.

The [MCP tools](../mcp-server/src/main/java/dev/wuxin/mcp/tool/CourseTools.java) accept no arguments. The [PostgreSQL adapter](../mcp-server/src/main/java/dev/wuxin/mcp/provider/PostgresCourseAdapter.java) checks the fixed student and task, access grant and hint switch in each read. A hint keeps the first selected attempt or its absence. The host must recheck authorization before releasing a hint.

The review used a disposable PostgreSQL 17 database, two synthetic students and a separate non-owner login with schema usage and SELECT on the three course tables. The packaged server rejected scope overrides, kept the selected attempt after a newer submission, withheld pending feedback and returned a generic error after revocation or loss of database access. Direct INSERT, UPDATE, DELETE and migration history reads were denied.

**Residual risk** — The login could read rows for both synthetic students directly. The [schema](../mcp-server/src/main/resources/db/course.sql) relies on application-level filters for student isolation. Keep this login exclusive to the course server and the migration role separate. Before live use, agree on authenticated identity propagation and assess [database row security](https://www.postgresql.org/docs/17/ddl-rowsecurity.html) with the backend owner.

## Worker and release assumptions

- Use a dedicated, unprivileged Linux worker. Restrict changes to the launcher, configuration, toolchain and harness to trusted operators. Keep other workloads and secrets off that worker.
- The [seccomp filters](https://docs.kernel.org/userspace-api/seccomp_filter.html) complement the namespace and filesystem restrictions. Neither runner provides a separate kernel. Revisit the isolation boundary before handling untrusted submissions.
- [Cgroup v2](https://docs.kernel.org/admin-guide/cgroup-v2.html) limits apply per Java stage. They exclude the host JVM and its scratch directory. The two-job limit applies per service instance. Bound aggregate worker capacity and scratch space separately. Python and explicit `rlimits-only` runs lack group quotas.
- A worker crash can interrupt cleanup. Reclaim stale temporary directories and cgroups when recycling the worker. Never reuse a previous result after a failure.
- Keep the backend responsible for request budgets, hint policy and final authorization. No live course, multi-user load or end-to-end hint release was tested.
