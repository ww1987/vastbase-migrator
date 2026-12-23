package com.vastbase.migrator.migrate;

import com.vastbase.migrator.config.MigrateProperties;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.command.CommandRunner;
import com.vastbase.migrator.infra.staging.StagingManager;
import com.vastbase.migrator.infra.tool.VastbaseToolResolver;
import com.vastbase.migrator.task.TaskHandle;
import com.vastbase.migrator.task.TaskService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MigrateServiceHelpersTest {

    @TempDir
    Path root;

    private MigrateService service(CommandRunner runner, VastbaseToolResolver resolver) {
        return new MigrateService(mock(JdbcTemplate.class), mock(TaskService.class),
                mock(ConnectionService.class), mock(MigrationCatalog.class), mock(PrecheckService.class),
                new StagingManager(root, root.resolve("reports")), resolver, new MigrateProperties(), runner);
    }

    private VastbaseToolResolver resolver() {
        VastbaseToolResolver resolver = mock(VastbaseToolResolver.class);
        when(resolver.resolveRestore()).thenReturn(restoreTool());
        return resolver;
    }

    private static VastbaseToolResolver.ToolInfo restoreTool() {
        return new VastbaseToolResolver.ToolInfo("vb_restore", Path.of("/fake/bin/vb_restore"), "PATH", true, "ok");
    }

    private static TaskHandle handle(List<String> logs) {
        return new TaskHandle() {
            @Override
            public long taskId() {
                return 1L;
            }

            @Override
            public void updateProgress(String progress) {
            }

            @Override
            public void appendLog(String content) {
                logs.add(content);
            }
        };
    }

    private CommandRunner tocRunner(List<String> lines) throws Exception {
        CommandRunner runner = mock(CommandRunner.class);
        when(runner.run(any(CommandRunner.CommandSpec.class))).thenAnswer(inv -> {
            CommandRunner.CommandSpec spec = inv.getArgument(0);
            Files.writeString(spec.logFile(), String.join("\n", lines) + "\n");
            return new CommandRunner.RunResult(0, false, false, 0);
        });
        return runner;
    }

    @Test
    void resolveSelectedTablesUsesWhitelistAndExclusions() {
        List<String> all = List.of("t1", "t2", "t3", "t4");
        assertThat(MigrateService.resolveSelectedTables(all, List.of(), List.of()))
                .containsExactly("t1", "t2", "t3", "t4");
        assertThat(MigrateService.resolveSelectedTables(all, List.of("t3", "t1"), List.of()))
                .containsExactly("t1", "t3");
        assertThat(MigrateService.resolveSelectedTables(all, List.of("t1", "t2"), List.of("t2")))
                .containsExactly("t1");
        assertThat(MigrateService.resolveSelectedTables(all, List.of(), List.of("t2", "t4")))
                .containsExactly("t1", "t3");
    }

    @Test
    void runExternalAppendsToExistingLogAndSanitizesCommand() throws Exception {
        Path log = root.resolve("restore.log");
        Files.writeString(log, "===== 表 t1 RESTORE =====\n");
        CommandRunner runner = mock(CommandRunner.class);
        AtomicBoolean existedWhenLaunched = new AtomicBoolean(false);
        when(runner.run(any(CommandRunner.CommandSpec.class))).thenAnswer(inv -> {
            CommandRunner.CommandSpec spec = inv.getArgument(0);
            existedWhenLaunched.set(Files.exists(spec.logFile()));
            return new CommandRunner.RunResult(0, false, false, 0);
        });
        List<String> logs = new ArrayList<>();

        service(runner, resolver()).runExternal(handle(logs), 7L, log, List.of("vb_restore", "-d", "appdb"),
                60, Map.of("PGPASSWORD", "secret"), "secret\n", restoreTool());

        assertThat(existedWhenLaunched).isTrue();
        assertThat(Files.readString(log)).contains("表 t1 RESTORE");
        assertThat(logs).anyMatch(l -> l.contains("执行命令"));
        assertThat(logs).noneMatch(l -> l.contains("secret"));
    }

    @Test
    void buildFilteredTocRemovesSequenceSetEntries() throws Exception {
        Path dumpDir = Files.createDirectories(root.resolve("dump"));
        CommandRunner runner = tocRunner(List.of(
                "; Archive created at 2026-12-18",
                "10; 1259 16384 TABLE DATA migtest t1 owner",
                "11; 0 0 SEQUENCE SET migtest seq_t1 owner",
                "12; 1259 16385 TABLE DATA migtest t2 owner"));
        List<String> logs = new ArrayList<>();

        Path list = service(runner, resolver()).buildFilteredToc(handle(logs), dumpDir, restoreTool(), root);

        String content = Files.readString(list);
        assertThat(content).contains("; Archive created", "TABLE DATA migtest t1", "TABLE DATA migtest t2");
        assertThat(content).doesNotContain("SEQUENCE SET");
        assertThat(logs).anyMatch(l -> l.contains("2 项"));
    }

    @Test
    void buildFilteredTocReportsTimeoutInsteadOfBlocking() throws Exception {
        CommandRunner runner = mock(CommandRunner.class);
        when(runner.run(any(CommandRunner.CommandSpec.class)))
                .thenReturn(new CommandRunner.RunResult(-1, false, true, 0));
        Path dumpDir = Files.createDirectories(root.resolve("dump"));

        assertThatThrownBy(() -> service(runner, resolver())
                .buildFilteredToc(handle(new ArrayList<>()), dumpDir, restoreTool(), root))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("超时");
    }

    @Test
    void buildFilteredTocFailsOnNonZeroExit() throws Exception {
        CommandRunner runner = mock(CommandRunner.class);
        when(runner.run(any(CommandRunner.CommandSpec.class)))
                .thenReturn(new CommandRunner.RunResult(1, false, false, 0));
        Path dumpDir = Files.createDirectories(root.resolve("dump"));

        assertThatThrownBy(() -> service(runner, resolver())
                .buildFilteredToc(handle(new ArrayList<>()), dumpDir, restoreTool(), root))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("执行失败");
    }

}
