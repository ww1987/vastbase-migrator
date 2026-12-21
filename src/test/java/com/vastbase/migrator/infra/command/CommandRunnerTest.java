package com.vastbase.migrator.infra.command;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class CommandRunnerTest {

    @TempDir
    Path tempDir;

    private final CommandRunner runner = new CommandRunner();

    private boolean windows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private List<String> echoCommand(String text) {
        return windows()
                ? List.of("cmd.exe", "/c", "echo", text)
                : List.of("/bin/sh", "-c", "echo " + text);
    }

    private List<String> sleepCommand(int seconds) {
        return windows()
                ? List.of("cmd.exe", "/c", "ping", "-n", String.valueOf(seconds + 1), "127.0.0.1")
                : List.of("/bin/sh", "-c", "sleep " + seconds);
    }

    @Test
    void capturesLogsToFileAndReadsIncrementally() throws Exception {
        Path log = tempDir.resolve("cmd.log");
        CommandRunner.RunResult result = runner.run(new CommandRunner.CommandSpec(
                echoCommand("hello-vb"), Map.of(), log, 10, null, Map.of(), null, null));

        assertThat(result.exitCode()).isZero();
        assertThat(result.cancelled()).isFalse();
        assertThat(result.logBytes()).isGreaterThan(0);

        String all = Files.readString(log);
        assertThat(all).contains("hello-vb");

        CommandRunner.LogChunk chunk = CommandRunner.readLogIncremental(log, 0, 1024);
        assertThat(chunk.content()).contains("hello-vb");
        assertThat(chunk.offset()).isEqualTo(chunk.size());

        CommandRunner.LogChunk empty = CommandRunner.readLogIncremental(log, chunk.offset(), 1024);
        assertThat(empty.content()).isEmpty();
    }

    @Test
    void sanitizesSecretsInLogsAndCommandText() throws Exception {
        Path log = tempDir.resolve("secret.log");
        runner.run(new CommandRunner.CommandSpec(
                echoCommand("password=SuperSecret123"), Map.of(), log, 10, null,
                Map.of("PGPASSWORD", "SuperSecret123"), null, null));
        String content = Files.readString(log);
        assertThat(content).doesNotContain("SuperSecret123");

        assertThat(CommandRunner.sanitize("PGPASSWORD=abc123", Map.of("PGPASSWORD", "abc123")))
                .doesNotContain("abc123");
        assertThat(CommandRunner.sanitize("password: topsecret", Map.of())).doesNotContain("topsecret");
    }

    @Test
    void cancelsRunningProcess() throws Exception {
        Path log = tempDir.resolve("cancel.log");
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Thread trigger = new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            cancelled.set(true);
        });
        trigger.start();
        long start = System.currentTimeMillis();
        CommandRunner.RunResult result = runner.run(new CommandRunner.CommandSpec(
                sleepCommand(10), Map.of(), log, 0, cancelled::get, Map.of(), null, null));
        long elapsed = System.currentTimeMillis() - start;

        assertThat(result.cancelled()).isTrue();
        assertThat(elapsed).isLessThan(8000);
    }

    @Test
    void timesOutAndKillsProcess() throws Exception {
        Path log = tempDir.resolve("timeout.log");
        long start = System.currentTimeMillis();
        CommandRunner.RunResult result = runner.run(new CommandRunner.CommandSpec(
                sleepCommand(10), Map.of(), log, 1, null, Map.of(), null, null));
        long elapsed = System.currentTimeMillis() - start;

        assertThat(result.timedOut()).isTrue();
        assertThat(elapsed).isLessThan(8000);
    }

    @Test
    void sanitizedJoinQuotesArgsWithSpaces() {
        String joined = CommandRunner.joinCommand(List.of("vb_dump", "-f", "/tmp/a b/dump"));
        assertThat(joined).contains("\"/tmp/a b/dump\"");
    }
}
