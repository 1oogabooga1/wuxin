package dev.wuxin.sandbox;

import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

record NsJail(Path binary, Path root, String cgroup) {
    private static final int MAX_RESULT_BYTES = "value=-2147483648\n".length();

    String run(String code, String candidate) throws IOException, InterruptedException, TimeoutException {
        if (!"Linux".equals(System.getProperty("os.name"))
                || !Set.of("amd64", "x86_64").contains(System.getProperty("os.arch"))
                || Files.getAttribute(Path.of("/proc/self"), "unix:uid").equals(0)
                || !binary.isAbsolute() || !root.isAbsolute() || !Files.isExecutable(binary)) {
            throw new IOException("Unsupported sandbox worker");
        }

        // Check before writing source. Only the binary is mounted from this private directory.
        Path temporary = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        if (!"tmpfs".equals(Files.getFileStore(temporary).type())) {
            throw new IOException("Sandbox scratch space requires tmpfs");
        }
        Path work = Files.createTempDirectory(temporary, "wuxin-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        try {
            Path input = work.resolve("input");
            Path program = work.resolve("program");
            Path result = work.resolve("result");
            Files.writeString(input, code);
            stage("compile", input, program, 5, 256, 16);
            Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("r-x------"));
            Files.writeString(input, candidate);
            stage("run", input, result, 1, 64, 1);
            try (var stream = Files.newInputStream(result)) {
                return new String(stream.readNBytes(MAX_RESULT_BYTES + 1), StandardCharsets.US_ASCII);
            }
        } finally {
            FileSystemUtils.deleteRecursively(work);
        }
    }

    private void stage(String name, Path input, Path output, int seconds, int memoryMiB, int pids)
            throws IOException, InterruptedException, TimeoutException {
        // unshare creates the network namespace with loopback down. NsJail needs no netlink access.
        var command = new ArrayList<>(List.of("/usr/bin/unshare", "--user", "--map-current-user",
                "--net", "--", binary.toString(), "-C", root.resolve("nsjail/" + name + ".cfg").toString(),
                "--disable_clone_newnet", "--disable_proc"));
        command.addAll(cgroupOptions(memoryMiB, pids));
        var builder = new ProcessBuilder(command).directory(Path.of("/").toFile())
                .redirectInput(input.toFile()).redirectOutput(output.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        builder.environment().put("PILOT_DIR", root.toString());
        builder.environment().put("RUN_DIR", input.getParent().toString());
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        Process process = builder.start();
        try {
            if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
                throw new TimeoutException();
            }
            if (process.exitValue() != 0) {
                throw new IOException("Sandbox stage failed");
            }
        } finally {
            if (process.isAlive()) {
                // In ONCE mode TERM asks NsJail to kill and reap the jailed process.
                process.destroy();
                try {
                    process.waitFor(500, TimeUnit.MILLISECONDS);
                } finally {
                    if (process.isAlive()) {
                        process.destroyForcibly().onExit().join();
                    }
                }
            }
        }
    }

    private List<String> cgroupOptions(int memoryMiB, int pids) throws IOException {
        // Only a deliberate host choice permits the offline benchmark without cgroups.
        if ("rlimits-only".equals(cgroup)) {
            return List.of();
        }
        if (!Path.of(cgroup).isAbsolute()) {
            throw new IOException("Missing delegated cgroup v2 path");
        }
        Path delegated = Path.of(cgroup).toRealPath();
        Path hierarchy = Path.of("/sys/fs/cgroup");
        if (!delegated.startsWith(hierarchy) || delegated.equals(hierarchy)
                || !Files.getFileStore(delegated).type().equals("cgroup2")) {
            throw new IOException("Expected a delegated cgroup v2 subtree");
        }
        String controls = Files.readString(delegated.resolve("cgroup.subtree_control"));
        if (!List.of(controls.trim().split("\\s+")).containsAll(List.of("memory", "cpu", "pids"))) {
            throw new IOException("Missing delegated cgroup v2 controllers");
        }
        return List.of("--use_cgroupv2", "--cgroupv2_mount", delegated.toString(),
                "--cgroup_mem_max", Long.toString(memoryMiB * 1024L * 1024), "--cgroup_mem_swap_max", "0",
                "--cgroup_pids_max", Integer.toString(pids), "--cgroup_cpu_ms_per_sec", "1000");
    }
}
