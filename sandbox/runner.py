"""One synthetic array-max run. Only the trusted host invokes this command."""

import errno
import json
import mmap
import os
from pathlib import Path
import re
import signal
import subprocess
import sys

HERE = Path(__file__).resolve().parent
MAX_REQUEST = 64 * 1024
MAX_SOURCE = 16 * 1024
MAX_RESULT = len(b"value=-2147483648\n")
MIB = 1024 * 1024

# Keep loopback down. Neither stage needs to configure a network interface.
ISOLATE = [
    "/usr/bin/unshare", "--user", "--map-current-user", "--net", "--",
    "/usr/bin/bwrap", "--unshare-user", "--disable-userns", "--unshare-pid",
    "--unshare-uts", "--unshare-ipc", "--die-with-parent", "--cap-drop", "ALL",
    "--clearenv", "--chdir", "/",
]
TOOLCHAIN = (
    "/usr/bin/gcc", "/usr/bin/as", "/usr/bin/ld", "/usr/bin/sh", "/usr/bin/cat",
    "/usr/lib/gcc", "/usr/lib/x86_64-linux-gnu", "/usr/lib64", "/usr/include",
)
COMPILE = [
    *(part for path in TOOLCHAIN for part in ("--ro-bind", path, path)),
    "--ro-bind-try", "/usr/libexec/gcc", "/usr/libexec/gcc",
    "--symlink", "usr/bin", "/bin", "--symlink", "usr/lib", "/lib",
    "--symlink", "usr/lib64", "/lib64", "--setenv", "PATH", "/usr/bin",
    "--ro-bind", str(HERE / "maximum.h"), "/maximum.h",
    "--ro-bind", str(HERE / "harness.c"), "/harness.c",
    "--size", str(16 * MIB), "--tmpfs", "/tmp", "--remount-ro", "/",
    # Fixed script. GCC receives the function on stdin, never as an option or command.
    "--", "/usr/bin/sh", "-ec",
    "gcc -std=c11 -O0 -Werror=return-type -static -Wl,-z,noexecstack -include /maximum.h "
    "/harness.c -x c - -o /tmp/program && cat /tmp/program",
]


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError
    return fields


def parse_request(raw):
    if len(raw) > MAX_REQUEST:
        raise ValueError
    request = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
    if not isinstance(request, dict) or request.keys() != {"code", "input"}:
        raise ValueError
    code, values = request["code"], request["input"]
    if not isinstance(code, str) or not code.strip() or "\0" in code:
        raise ValueError
    source = code.encode("utf-8")
    if len(source) > MAX_SOURCE:
        raise ValueError
    if not isinstance(values, list) or not 1 <= len(values) <= 4:
        raise ValueError
    if any(type(x) is not int or not -2 <= x <= 2 for x in values):
        raise ValueError
    return source, (" ".join(map(str, [len(values), *values])) + "\n").encode("ascii")


def compiler_filter(destination):
    import seccomp

    # Match the Debian x86-64 toolchain policy in nsjail/compile.cfg.
    policy = seccomp.SyscallFilter(defaction=seccomp.ERRNO(errno.EPERM))
    for name in (
        "execve", "fork", "vfork", "wait4", "exit", "exit_group", "getpid", "getppid",
        "getpgrp", "getuid", "geteuid", "getgid", "getegid", "brk", "mmap", "mprotect",
        "munmap", "mremap", "madvise", "arch_prctl", "set_tid_address", "set_robust_list",
        "rseq", "futex", "getrandom", "prlimit64", "getrusage", "uname", "rt_sigaction",
        "rt_sigprocmask", "rt_sigreturn", "sigaltstack", "clock_gettime", "times",
        "access", "faccessat", "faccessat2", "newfstatat", "fstat", "stat", "lstat", "statx",
        "openat", "close", "close_range", "lseek", "fcntl", "ioctl", "getcwd", "getdents64",
        "readlink", "read", "pread64", "write", "writev", "copy_file_range", "pipe2",
        "dup", "dup2", "dup3", "unlink", "unlinkat", "rename", "chmod", "fchmod",
        "ftruncate", "umask",
    ):
        policy.add_rule(seccomp.ALLOW, name)
    # glibc fork and vfork on this worker. No namespace flags.
    policy.add_rule(seccomp.ERRNO(errno.ENOSYS), "clone3")
    for flags in (0x1200011, 0x4111):
        policy.add_rule(seccomp.ALLOW, "clone", seccomp.Arg(0, seccomp.EQ, flags))
    policy.export_bpf(destination)
    destination.seek(0)


def runtime_filter(destination):
    import seccomp

    # Static glibc startup and integer I/O only. /program is the sole executable.
    policy = seccomp.SyscallFilter(defaction=seccomp.KILL_PROCESS)
    for name in (
        "execve", "brk", "arch_prctl", "set_tid_address", "set_robust_list",
        "rseq", "getrandom", "readlink", "readlinkat",
        "newfstatat", "fstat", "exit", "exit_group",
    ):
        policy.add_rule(seccomp.ALLOW, name)
    policy.add_rule(seccomp.ALLOW, "mprotect", seccomp.Arg(2, seccomp.MASKED_EQ, mmap.PROT_EXEC, 0))
    policy.add_rule(seccomp.ALLOW, "prlimit64", seccomp.Arg(0, seccomp.EQ, 0),
                    seccomp.Arg(2, seccomp.EQ, 0))
    policy.add_rule(seccomp.ALLOW, "read", seccomp.Arg(0, seccomp.EQ, 0))
    policy.add_rule(seccomp.ALLOW, "lseek", seccomp.Arg(0, seccomp.EQ, 0))
    policy.add_rule(seccomp.ALLOW, "write", seccomp.Arg(0, seccomp.EQ, 1),
                    seccomp.Arg(2, seccomp.LE, MAX_RESULT))
    policy.export_bpf(destination)
    destination.seek(0)


def stage(command, data, output, *, memory, seconds, pass_fds=()):
    # Wall time is authoritative. A CPU limit backs it up if the host stalls.
    limits = [
        "/usr/bin/prlimit", f"--as={memory * MIB}", f"--cpu={seconds + 1}",
        f"--fsize={2 * MIB}", "--core=0", "--nofile=64", "--",
    ]
    with subprocess.Popen(
        limits + ISOLATE + command, env={}, cwd="/", start_new_session=True,
        pass_fds=pass_fds, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.DEVNULL,
    ) as child:
        try:
            child.communicate(data, timeout=seconds)
        finally:
            if child.poll() is None:
                os.killpg(child.pid, signal.SIGKILL)
                child.wait()
        if child.returncode != 0:
            raise RuntimeError
    output.seek(0)


def run(source, candidate):
    if sys.platform != "linux" or os.uname().machine != "x86_64" or os.geteuid() == 0:
        raise RuntimeError
    with (
        os.fdopen(os.memfd_create("compiler-filter"), "w+b") as compiler_policy,
        os.fdopen(os.memfd_create("filter"), "w+b") as policy,
        os.fdopen(os.memfd_create("program"), "w+b") as program,
        os.fdopen(os.memfd_create("result"), "w+b") as result,
    ):
        compiler_filter(compiler_policy)
        runtime_filter(policy)
        compile_command = ["--seccomp", str(compiler_policy.fileno()), *COMPILE]
        stage(compile_command, source, program, memory=256, seconds=5,
              pass_fds=(compiler_policy.fileno(),))
        execute = [
            "--as-pid-1", "--perms", "0555", "--file", str(program.fileno()), "/program",
            "--remount-ro", "/", "--seccomp", str(policy.fileno()), "--", "/program",
        ]
        stage(execute, candidate, result, memory=64, seconds=1,
              pass_fds=(program.fileno(), policy.fileno()))
        # A bare integer would let a stray print turn a return value of 1 into 11.
        match = re.fullmatch(rb"value=(0|-?[1-9][0-9]{0,9})\n", result.read(MAX_RESULT + 1))
        if not match:
            raise RuntimeError
        value = int(match[1])
        if not -(2**31) <= value < 2**31:
            raise RuntimeError
        return value


def main():
    try:
        if len(sys.argv) != 1:
            raise ValueError
        source, candidate = parse_request(sys.stdin.buffer.read(MAX_REQUEST + 1))
    except (ValueError, RecursionError):
        print('{"status":"invalid_request"}')
        return 1
    try:
        value = run(source, candidate)
    except subprocess.TimeoutExpired:
        print('{"status":"timeout"}')
        return 1
    except (ImportError, OSError, RuntimeError, ValueError):
        print('{"status":"failed"}')
        return 1
    print(json.dumps({"status": "ok", "value": value}))
    return 0


if __name__ == "__main__":
    sys.exit(main())
