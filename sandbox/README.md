# Isolated C runner for the array maximum exercise

Run one team-written C function on one small array. The result is an observation for an offline experiment. Use synthetic code only.

Kamran maintains the MCP server, PostgreSQL access and the execution environment. Dmitrii owns the agent and the future backend API for invoking the runner. This command runs independently of both Java modules. Keep credentials, course identifiers, the reference answer and any comparison program outside the runner.

## Run the pilot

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

## Local command contract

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

## Isolation and limits

Both stages start in fresh user, mount, network, PID, IPC and UTS namespaces. They receive a clean environment and no host working tree, home directory or service socket. The launcher kills the process group on timeout and closes its anonymous in-memory files after each invocation. There is no host execution fallback.

| Stage | Wall time | Address space per process | Files and processes |
|---|---:|---:|---|
| Compile | 5 s | 256 MiB | Read-only compiler tools, system libraries and headers, plus the harness. GCC uses a private 16 MiB temporary filesystem and produces a static binary. |
| Execute | 1 s | 64 MiB | Only the binary is mounted. A seccomp allowlist excludes opening files, creating sockets and starting child processes. |

Each stage has a per-process CPU backstop one second above its wall deadline, a 2 MiB limit per regular file, a 64-descriptor limit and no core dumps. The launcher accepts one framed integer and rejects extra output. It discards stderr.

## Limits of this prototype

The C function shares an address space with its harness. Undefined behavior or deliberately forged output can invalidate a result. The compiler and the host kernel remain trusted. The limits apply to an individual invocation and do not bound aggregate load across a classroom. Live submissions, a multi-user service and automated hint release remain outside this pilot.
