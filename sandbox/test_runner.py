"""Integration tests. Missing isolation prerequisites must fail the suite."""

from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import unittest
from unittest.mock import patch

import runner


def function(body, headers=""):
    return headers + "\nint maximum(const int a[], int n) { " + body + " }"


def invoke(request):
    raw = request if isinstance(request, bytes) else json.dumps(request).encode()
    process = subprocess.run(
        [sys.executable, str(Path(runner.__file__).resolve())],
        input=raw, capture_output=True, timeout=10,
        env={**os.environ, "WUXIN_TEST_MARKER": "synthetic-only"},
    )
    return process.returncode, json.loads(process.stdout), process.stderr


def attempt(code, values=(1,)):
    return invoke({"code": code, "input": values})


FAILED = (1, {"status": "failed"}, b"")


class RunnerTest(unittest.TestCase):
    def test_partial_output_cannot_change_the_result(self):
        code = function('printf("1"); return 1;', "#include <stdio.h>")
        self.assertEqual(FAILED, attempt(code))

    def test_malformed_or_oversized_requests_are_invalid(self):
        code = function("return 0;")
        invalid = [
            b"{", b"\xff", b'{"code":"x","input":[1],"input":[0]}', b"[" * 2000,
            b" " * runner.MAX_REQUEST + b"{}", {}, None, {"input": [0]},
            {"code": code, "input": [1], "command": "ignored"},
            {"code": "z" * (runner.MAX_SOURCE + 1), "input": [0]},
            {"code": " \n ", "input": [0]}, {"code": "x\0", "input": [0]},
            *({"code": code, "input": x} for x in
              (None, [], [1] * 5, [-3], [3], [True], [1.0], ["1"])),
        ]
        for case, request in enumerate(invalid):
            with self.subTest(case=case):
                self.assertEqual((1, {"status": "invalid_request"}, b""), invoke(request))

    def test_two_isolated_runs_of_the_pilot_pair(self):
        a = function("int m = 0; for(int i=0; i<n; i++) if(a[i]>m) m=a[i]; return m;")
        b = function("int m = a[0]; for(int i=1; i<n-1; i++) if(a[i]>m) m=a[i]; return m;")
        with ThreadPoolExecutor(2) as pool:
            for values, expected in [([-2, -1], (0, -2)), ([-2, -2], (0, -2)),
                                     ([-2, 1], (1, -2)), ([2, 1], (2, 2))]:
                with self.subTest(values=values):
                    results = pool.map(attempt, (a, b), (values, values))
                    self.assertEqual([(0, {"status": "ok", "value": v}, b"")
                                      for v in expected], list(results))

    def test_runtime_cannot_see_host_environment(self):
        code = function('return getenv("WUXIN_TEST_MARKER") != NULL;', "#include <stdlib.h>")
        self.assertEqual((0, {"status": "ok", "value": 0}, b""), attempt(code))

    def test_address_space_limit_is_active_inside_program(self):
        body = """
            struct rlimit limit;
            if (getrlimit(RLIMIT_AS, &limit)) return -1;
            return limit.rlim_max / 1048576;
        """
        self.assertEqual((0, {"status": "ok", "value": 64}, b""),
                         attempt(function(body, "#include <sys/resource.h>")))

    def test_compiler_cannot_include_a_host_file(self):
        path = Path(__file__).resolve()
        code = function("return 1;", f'#if __has_include("{path}")\n#error host file visible\n#endif')
        self.assertEqual((0, {"status": "ok", "value": 1}, b""), attempt(code))

    def test_runtime_rejects_files_sockets_child_processes_and_executable_memory(self):
        for headers, body in [
            ("#include <fcntl.h>", 'open("/program", O_RDONLY);'),
            ("#include <sys/socket.h>", "socket(AF_INET, SOCK_STREAM, 0);"),
            ("#include <unistd.h>", "fork();"),
            ("#include <sys/mman.h>", "mprotect(0, 0, PROT_EXEC);"),
        ]:
            with self.subTest(body=body):
                code = function("if (a[0]) { " + body + " } return 1;", headers)
                self.assertEqual((0, {"status": "ok", "value": 1}, b""), attempt(code, [0]))
                self.assertEqual(FAILED, attempt(code, [1]))

    def test_missing_return_path_cannot_supply_a_garbage_value(self):
        self.assertEqual(FAILED, attempt(function("if (n > 1) return 1;")))

    def test_accepts_signed_integer_boundaries(self):
        for expression, expected in [("-2147483647 - 1", -(2**31)), ("2147483647", 2**31 - 1)]:
            self.assertEqual((0, {"status": "ok", "value": expected}, b""),
                             attempt(function(f"return {expression};")))

    def test_invalid_compile_crash_and_excess_output_have_no_value_or_diagnostics(self):
        for code in [
            '#error synthetic-only',
            'double maximum(const int a[], int n) { return 1; }',
            function('return *(volatile int *)0;'),
            function('for(int i=0; i<1000; i++) puts("noise"); return 0;', "#include <stdio.h>"),
        ]:
            with self.subTest(code=code):
                self.assertEqual(FAILED, attempt(code))

    def test_timeout_is_terminal_and_the_next_run_is_fresh(self):
        self.assertEqual((1, {"status": "timeout"}, b""), attempt(function("for (;;) {}")))
        self.assertEqual((0, {"status": "ok", "value": 2}, b""),
                         attempt(function("return a[n - 1];"), [-2, 1, 0, 2]))

    def test_timeout_reaps_the_process_group(self):
        groups = []
        popen = subprocess.Popen

        def capture_group(*args, **kwargs):
            process = popen(*args, **kwargs)
            groups.append(process.pid)
            return process

        with patch.object(subprocess, "Popen", capture_group):
            with self.assertRaises(subprocess.TimeoutExpired):
                runner.run(function("for (;;) {}").encode(), b"1 0\n")
        self.assertEqual(2, len(groups))
        for group in groups:
            deadline = time.monotonic() + 1
            while time.monotonic() < deadline:
                try:
                    os.killpg(group, 0)
                except ProcessLookupError:
                    break
                time.sleep(0.01)
            else:
                self.fail("A sandbox process survived the timeout")

    def test_missing_isolation_tool_never_falls_back_to_host_execution(self):
        with patch.object(runner, "ISOLATE", ["/missing/wuxin-tool"]):
            with self.assertRaises(RuntimeError):
                runner.run(b"int maximum(const int a[], int n) { return 1; }", b"1 0\n")

    def test_missing_filter_stops_before_compilation(self):
        with patch.dict(sys.modules, {"seccomp": None}), patch.object(runner, "stage") as stage:
            with self.assertRaises(ImportError):
                runner.run(function("return 1;").encode(), b"1 0\n")
            stage.assert_not_called()

    def test_empty_compiler_policy_cannot_run_the_toolchain(self):
        with patch.object(runner, "compiler_filter"):
            with self.assertRaises(RuntimeError):
                runner.run(function("return 1;").encode(), b"1 0\n")


if __name__ == "__main__":
    unittest.main()
