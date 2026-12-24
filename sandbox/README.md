# Isolated C runners for the array maximum exercise

Run one team-written C function on one small array. The result is an observation for an offline experiment. Use synthetic code only. See the [security review](SECURITY.md) for worker requirements, access boundaries and remaining risks.

The Python command is the baseline. The Java 21 module adds a Spring Boot service for comparing NsJail with Bubblewrap. Both use the same [C harness](harness.c), function signature and input range. Neither runs inside the MCP server or agent.

Kamran maintains the MCP server, PostgreSQL access and the execution environment. Dmitrii owns the agent and the future backend API. Keep credentials, course identifiers and the trusted reference outside both jails.

## Run the Python baseline

Use a non-root account on a Debian x86-64 worker with unprivileged user namespaces, network namespaces and seccomp enabled. The [launcher](runner.py) uses the Debian GCC and glibc directory layout. The tested setup used Debian 13, GCC 14, Bubblewrap 0.12.0, util-linux 2.41.5 and Python 3.13 with the system `python3-seccomp` binding. The worker needs `gcc`, `libc6-dev`, `binutils`, `bubblewrap`, `util-linux`, `coreutils`, `python3` and `python3-seccomp`.

Run from the repository root. The tests launch real sandboxes and fail if the worker lacks a prerequisite.

```sh
/usr/bin/python3 -m unittest discover -s sandbox -v
/usr/bin/python3 sandbox/runner.py <<'JSON'
{"code":"int maximum(const int a[], int n) { int m = 0; for (int i = 0; i < n; ++i) if (a[i] > m) m = a[i]; return m; }","input":[-2,-2]}
JSON
```

The example reproduces the initial-value bug in [the MCP demo](../mcp-server/src/main/java/dev/wuxin/mcp/provider/LocalCourseAdapter.java). The function returns zero on an all-negative array.

```json
{"status": "ok", "value": 0}
```

## Python command contract

Write one UTF-8 JSON object to stdin and close the stream. The command accepts no arguments. The request limit is 64 KiB. Duplicate keys and additional fields are rejected.

| Field | Accepted value |
|---|---|
| `code` | Up to 16 KiB of C11 source defining [`int maximum(const int a[], int n)`](maximum.h). The [harness](harness.c) supplies `main`. |
| `input` | One to four integers from −2 through 2, the pilot domain. |

The [project introduction](../README.md#two-programs-one-score) uses values outside this pilot range. Use `[-2, -2]` to expose only the initialization bug and `[-2, 1]` to expose only the loop-boundary bug.

Only exit code 0 with `status` equal to `ok` and a signed 32-bit integer `value` supplies an observation. A wrong numerical answer is a successful execution. A separate verifier must compare it with a trusted reference.

| Status on exit 1 | Meaning |
|---|---|
| `invalid_request` | The request failed validation. |
| `timeout` | The compile or execution deadline expired. |
| `failed` | Isolation setup, compilation, execution or result validation failed. |

Stop on any error, missing result or invalid response. Never treat a crash or timeout as a counterexample. Keep the command path, limits and environment under host control. Keep diagnostics and observed values out of learner-facing hints. The backend still needs to enforce the candidate budget and recheck course permissions before releasing a hint.

## Test the Java runner

Use the same non-root Linux worker and C toolchain, JDK 21 and a trusted build of [NsJail 3.6](https://github.com/google/nsjail/tree/3.6) with its Kafel submodule. The Java tests run without Python or Bubblewrap. The comparison needs both runners.

From the repository root, set `NSJAIL` to the absolute path of the executable. Use a worker with an executable tmpfs for `java.io.tmpdir`. Passing `wuxin.nsjail` enables the integration tests. A plain Maven build runs the Java validation tests and skips the real NsJail tests.

The commands below assume a [delegated cgroup](#cgroup-v2-limits-for-nsjail). For a local synthetic comparison on a worker without delegation, explicitly set `GROUP=rlimits-only` instead. This mode has no group quotas and is only for offline fixtures.

```sh
NSJAIL="$(command -v nsjail)" || exit 1
GROUP=/sys/fs/cgroup/wuxin
./mvnw -pl sandbox clean verify -Dwuxin.nsjail="$NSJAIL" -Dwuxin.sandbox.cgroup="$GROUP"
./mvnw -pl sandbox -Dtest=PilotBenchmark -Dwuxin.nsjail="$NSJAIL" -Dwuxin.sandbox.cgroup="$GROUP" test
```

[ArrayMaximumRunner](src/main/java/dev/wuxin/sandbox/ArrayMaximumRunner.java) is a Spring bean with a typed `execute(String code, int... input)` method. The host sets `wuxin.nsjail` and `wuxin.sandbox.root`, the absolute path to this directory containing the policies and C files. The tests set the latter from the module directory. There is no HTTP or MCP endpoint.

The host computes the maximum from a copy of the input only after a successful run. For the example above the service returns `Observation(0, false)` because the correct maximum is −2. The failures `INVALID_REQUEST`, `TIMEOUT` and `FAILED` carry no observation. One service instance admits two jobs at a time for the paired pilot. Further calls return `FAILED` immediately without starting a process.

The [benchmark](src/test/java/dev/wuxin/sandbox/PilotBenchmark.java) starts one Spring context and one Python interpreter. It checks [both demo functions on four arrays](src/test/java/dev/wuxin/sandbox/Pilot.java), discards one warm-up round, then alternates which runner goes first over ten rounds. Each of the 80 timed calls per runner compiles from scratch and starts a fresh execution jail. Python timing includes JSON parsing and validation. Java timing includes typed validation and the reference check. Both exclude host startup and benchmark communication. The report gives median and nearest-rank 95th percentile wall time.

## Isolation and limits

Both stages start in fresh user, mount, network, PID, IPC and UTS namespaces. They receive a clean environment and no host working tree, home directory or service socket. Both launchers use `unshare --net` to create the network namespace with loopback down. NsJail reuses that namespace. If setup fails, execution stops.

| Stage | Wall time | Address space per process | Files and processes |
|---|---:|---:|---|
| Compile | 5 s | 256 MiB | Read-only tools, system libraries, headers and harness. A seccomp allowlist permits compiler subprocesses and file operations. GCC builds a static binary in a private 16 MiB tmpfs. |
| Execute | 1 s | 64 MiB | Only the binary is mounted. A separate seccomp allowlist excludes opening files, creating sockets, starting children and adding execute permission with `mprotect`. |

Each stage has a per-process CPU backstop one second above its wall deadline, a 2 MiB limit per regular file, a 64-descriptor limit and no core dumps. Both launchers accept one framed integer, reject extra output and discard stderr.

Python kills the process group on timeout and closes its anonymous in-memory files after each invocation. [The Java launcher](src/main/java/dev/wuxin/sandbox/NsJail.java) redirects input and output through a private temporary directory and removes it on return. Use an executable, memory-backed `java.io.tmpdir` on a dedicated worker. Only the binary crosses from the [compile jail](nsjail/compile.cfg) to the [runtime jail](nsjail/run.cfg). On timeout or cancellation, Java asks NsJail to terminate and reap the child, then forces shutdown if needed.

### Cgroup v2 limits for NsJail

Set `wuxin.sandbox.cgroup` to an absolute path for a dedicated subtree below `/sys/fs/cgroup` delegated to the worker. The operator must enable `cpu`, `memory` and `pids` in its `cgroup.subtree_control` and run the worker in a child group with permission to move its own processes. The launcher rejects missing settings, the hierarchy root and unusable subtrees. It never retries with weaker limits.

Compilation gets 256 MiB and 16 processes. Execution gets 64 MiB and one process. Each stage receives one CPU of quota and zero swap allowance. The kernel must expose `memory.swap.max`. The Python baseline uses per-process limits and wall deadlines only.

## Limits of this prototype

The C function shares an address space with its harness. Undefined behavior or deliberately forged output can invalidate a result. The compiler and the host kernel remain trusted. The limits apply to an individual invocation and do not bound aggregate load across a classroom. Live submissions, a multi-user service and automated hint release remain outside this pilot.
