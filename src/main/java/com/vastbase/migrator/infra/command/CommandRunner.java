package com.vastbase.migrator.infra.command;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 外部命令执行器：负责启动 vb_dump/vb_restore、流式采集日志、超时、取消时杀进程树。
 * 数据流不经过 JVM 内存；日志写入文件供前端按字节偏移增量拉取。
 */
@Component
public class CommandRunner {

    private static final Logger log = LoggerFactory.getLogger(CommandRunner.class);
    private static final long POLL_MILLIS = 300;

    public record CommandSpec(List<String> command,
                              Map<String, String> env,
                              Path logFile,
                              long timeoutSeconds,
                              BooleanSupplier cancelled,
                              Map<String, String> secrets,
                              String stdin,
                              Consumer<ProcessBuilder> customizer) {
    }

    public record RunResult(int exitCode, boolean cancelled, boolean timedOut, long logBytes) {
    }

    public record LogChunk(String content, long offset, long size) {
    }

    public RunResult run(CommandSpec spec) throws IOException {
        if (spec.command() == null || spec.command().isEmpty()) {
            throw new IllegalArgumentException("命令不能为空");
        }
        if (spec.logFile() == null) {
            throw new IllegalArgumentException("日志文件不能为空");
        }
        if (spec.logFile().getParent() != null) {
            Files.createDirectories(spec.logFile().getParent());
        }

        boolean windows = isWindows();
        List<String> command = new ArrayList<>(spec.command());
        if (!windows && setsidAvailable()) {
            command.add(0, "setsid");
        }

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(false);
        if (spec.env() != null) {
            pb.environment().putAll(spec.env());
        }
        if (spec.customizer() != null) {
            spec.customizer().accept(pb);
        }

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            log.warn("外部命令启动失败 command={}", joinCommand(command), e);
            appendLog(spec.logFile(), "[启动命令失败] 无法启动外部工具，请检查工具路径与执行权限\n");
            throw e;
        }
        // 密码经 stdin 传给 `--pipeline`，不出现在命令行参数与进程列表中
        try (java.io.OutputStream os = process.getOutputStream()) {
            if (spec.stdin() != null) {
                os.write(spec.stdin().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                os.flush();
            }
        } catch (IOException ignored) {
            // 进程已提前退出时由退出码与日志体现
        }

        Charset outputCharset = childCharset(windows);
        Thread outReader = startReader(process.getInputStream(), spec.logFile(), outputCharset, spec.secrets());
        Thread errReader = startReader(process.getErrorStream(), spec.logFile(), outputCharset, spec.secrets());

        boolean cancelled = false;
        boolean timedOut = false;
        long deadline = spec.timeoutSeconds() > 0
                ? System.nanoTime() + TimeUnit.SECONDS.toNanos(spec.timeoutSeconds())
                : Long.MAX_VALUE;
        try {
            while (!process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                if (spec.cancelled() != null && spec.cancelled().getAsBoolean()) {
                    cancelled = true;
                    killTree(process, windows);
                    break;
                }
                if (spec.timeoutSeconds() > 0 && System.nanoTime() > deadline) {
                    timedOut = true;
                    killTree(process, windows);
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            killTree(process, windows);
        }

        if (!process.isAlive()) {
            // 正常退出或已被 kill
        } else {
            killTree(process, windows);
        }
        try {
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        joinQuietly(outReader);
        joinQuietly(errReader);

        int exitCode = process.isAlive() ? -1 : process.exitValue();
        long size = Files.exists(spec.logFile()) ? Files.size(spec.logFile()) : 0L;
        return new RunResult(exitCode, cancelled, timedOut, size);
    }

    /** 从日志文件按字节偏移增量读取，返回 UTF-8 文本与最新偏移量 */
    public static LogChunk readLogIncremental(Path logFile, long offset, int maxBytes) throws IOException {
        if (logFile == null || !Files.isRegularFile(logFile)) {
            return new LogChunk("", 0, 0);
        }
        long size = Files.size(logFile);
        long start = Math.max(0, Math.min(offset, size));
        if (start >= size) {
            return new LogChunk("", size, size);
        }
        long remaining = size - start;
        int toRead = (int) Math.min(remaining, Math.max(1, maxBytes));
        byte[] buf = new byte[toRead];
        int read;
        try (var channel = java.nio.channels.FileChannel.open(logFile, java.nio.file.StandardOpenOption.READ)) {
            channel.position(start);
            var bb = java.nio.ByteBuffer.wrap(buf);
            read = channel.read(bb);
        }
        if (read <= 0) {
            return new LogChunk("", start, size);
        }
        // 避免把多字节 UTF-8 字符截断到一半
        int end = start + read < size ? safeUtf8Length(buf, read) : read;
        String content = new String(buf, 0, end, StandardCharsets.UTF_8);
        return new LogChunk(content, start + end, size);
    }

    private static int safeUtf8Length(byte[] buf, int len) {
        if (len <= 0) {
            return 0;
        }
        int i = len - 1;
        int continuation = 0;
        while (i >= 0 && (buf[i] & 0xC0) == 0x80 && continuation < 3) {
            i--;
            continuation++;
        }
        if (i < 0) {
            return len;
        }
        int lead = buf[i] & 0xFF;
        int expected;
        if ((lead & 0x80) == 0) {
            expected = 1;
        } else if ((lead & 0xE0) == 0xC0) {
            expected = 2;
        } else if ((lead & 0xF0) == 0xE0) {
            expected = 3;
        } else if ((lead & 0xF8) == 0xF0) {
            expected = 4;
        } else {
            return len;
        }
        int have = len - i;
        return have < expected ? i : len;
    }

    /** 脱敏：命令参数与日志中禁止出现密码明文 */
    public static String sanitize(String text, Map<String, String> secrets) {
        if (text == null) {
            return null;
        }
        String result = text;
        if (secrets != null) {
            for (String secret : secrets.values()) {
                if (secret != null && !secret.isEmpty()) {
                    result = result.replace(secret, "***");
                }
            }
        }
        return result.replaceAll("(?i)(password\\s*[=:]\\s*)\\S+", "$1***");
    }

    public static String joinCommand(List<String> command) {
        if (command == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String arg : command) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            boolean needQuote = arg.isEmpty() || arg.chars().anyMatch(Character::isWhitespace);
            sb.append(needQuote ? "\"" + arg.replace("\"", "\\\"") + "\"" : arg);
        }
        return sb.toString();
    }

    private Thread startReader(InputStream in, Path logFile, Charset charset, Map<String, String> secrets) {
        Thread t = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, charset))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    appendLog(logFile, sanitize(line, secrets) + "\n");
                }
            } catch (IOException ignored) {
                // 进程被终止时流关闭属于正常情况
            }
        }, "cmd-log-reader");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static synchronized void appendLog(Path logFile, String line) {
        try {
            Files.writeString(logFile, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 日志写入失败不阻塞命令执行
        }
    }

    private void killTree(Process process, boolean windows) {
        long pid = process.pid();
        if (windows) {
            try {
                new ProcessBuilder("taskkill", "/T", "/F", "/PID", String.valueOf(pid))
                        .redirectErrorStream(true).start().waitFor(5, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // 兜底强制销毁
            }
            process.destroyForcibly();
            return;
        }
        // Linux：以 setsid 启动时子进程 pid 即进程组ID，杀整个进程组
        try {
            runQuietly(List.of("/bin/kill", "-TERM", "--", "-" + pid));
            if (!process.waitFor(800, TimeUnit.MILLISECONDS)) {
                runQuietly(List.of("/bin/kill", "-KILL", "--", "-" + pid));
            }
        } catch (Exception ignored) {
            // 兜底
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }

    private void runQuietly(List<String> cmd) {
        try {
            new ProcessBuilder(cmd).redirectErrorStream(true).start().waitFor(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // 忽略
        }
    }

    private static boolean setsidAvailable() {
        return Files.isExecutable(Path.of("/usr/bin/setsid")) || Files.isExecutable(Path.of("/bin/setsid"));
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static Charset childCharset(boolean windows) {
        if (!windows) {
            return StandardCharsets.UTF_8;
        }
        String nativeEnc = System.getProperty("native.encoding");
        try {
            if (nativeEnc != null && !nativeEnc.isBlank()) {
                return Charset.forName(nativeEnc);
            }
        } catch (Exception ignored) {
            // 回落默认字符集
        }
        return Charset.defaultCharset();
    }

    private static void joinQuietly(Thread t) {
        try {
            t.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
