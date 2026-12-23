package com.vastbase.migrator.migrate;

import com.vastbase.migrator.config.MigrateProperties;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.command.CommandRunner;
import com.vastbase.migrator.infra.staging.StagingManager;
import com.vastbase.migrator.infra.tool.VastbaseToolResolver;
import com.vastbase.migrator.model.DbConnection;
import com.vastbase.migrator.task.TaskHandle;
import com.vastbase.migrator.task.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;

class MigrateServicePerTableTest {

    @TempDir
    Path root;

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MigrationCatalog catalog = mock(MigrationCatalog.class);
    private final VastbaseToolResolver resolver = mock(VastbaseToolResolver.class);
    private final CommandRunner runner = mock(CommandRunner.class);
    private final List<List<String>> commands = new ArrayList<>();
    private MigrateService service;

    @BeforeEach
    void setUp() throws Exception {
        MigrateProperties props = new MigrateProperties();
        props.setDumpTemplate("{vbDumpPath} -h {host} -p {port} -U {user} -Fd -j {parallelism} -a -f {dumpDir} "
                + "-n {schema} {includeArgs} {excludeArgs} --pipeline {database}");
        props.setRestoreTableTemplate("{vbRestorePath} -h {host} -p {port} -U {user} -d {database} -Fd -j 1 "
                + "-n {schema} -a -e {listArgs} -t {table} --pipeline {dumpDir}");
        service = new MigrateService(jdbc, mock(TaskService.class), mock(ConnectionService.class), catalog,
                mock(PrecheckService.class), new StagingManager(root, root.resolve("reports")), resolver, props, runner);
        when(resolver.resolveDump()).thenReturn(
                new VastbaseToolResolver.ToolInfo("vb_dump", Path.of("/fake/bin/vb_dump"), "PATH", true, "ok"));
        when(resolver.resolveRestore()).thenReturn(
                new VastbaseToolResolver.ToolInfo("vb_restore", Path.of("/fake/bin/vb_restore"), "PATH", true, "ok"));
        when(catalog.open(any())).thenReturn(mock(Connection.class, RETURNS_DEEP_STUBS));
        when(runner.run(any(CommandRunner.CommandSpec.class))).thenAnswer(inv -> {
            CommandRunner.CommandSpec spec = inv.getArgument(0);
            List<String> cmd = spec.command();
            commands.add(cmd);
            String first = cmd.get(0);
            String logName = spec.logFile().getFileName().toString();
            if (first.endsWith("vb_dump")) {
                Path dir = Path.of(cmd.get(cmd.indexOf("-f") + 1));
                Files.createDirectories(dir);
                Files.writeString(dir.resolve("1.dat"), "data");
                return new CommandRunner.RunResult(0, false, false, 10);
            }
            if ("restore-toc.log".equals(logName)) {
                Files.writeString(spec.logFile(), "; Archive created\n"
                        + "10; 1259 16384 TABLE DATA app t1 owner\n"
                        + "11; 1259 16385 TABLE DATA app t2 owner\n");
                return new CommandRunner.RunResult(0, false, false, 0);
            }
            if (first.endsWith("vb_restore") && cmd.contains("-t")) {
                String table = cmd.get(cmd.indexOf("-t") + 1);
                Files.writeString(spec.logFile(), "table " + table + " complete data imported !\n",
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                return new CommandRunner.RunResult(0, false, false, 0);
            }
            return new CommandRunner.RunResult(0, false, false, 0);
        });
    }

    private TaskHandle handle() {
        TaskHandle handle = mock(TaskHandle.class);
        when(handle.isCancelled()).thenReturn(false);
        return handle;
    }

    private static DbConnection conn(String role) {
        DbConnection c = new DbConnection();
        c.setHost("127.0.0.1");
        c.setPort(5432);
        c.setDatabase("appdb");
        c.setUsername("u");
        c.setRole(role);
        c.setPasswordCipher("x");
        return c;
    }

    private static MigrateService.MigrateRow row(boolean clean) {
        return new MigrateService.MigrateRow(7L, 1L, 2L, 3L, "app", null, 2, clean,
                null, "DUMPING", null, null, null, null, null, null);
    }

    private boolean migrateBatch(TaskHandle handle, MigrateService.MigrateRow row, Path base, Path dumpDir,
                                 List<String> tables, int batchNo, int doneBefore, int total) throws Exception {
        return service.migrateBatch(handle, row, conn("SOURCE"), "spwd", conn("TARGET"), "tpwd",
                base, dumpDir, tables, batchNo, doneBefore, total);
    }

    @Test
    void migrateBatchDumpsTablesInOneCallRestoresEachAndCleansTempFiles() throws Exception {
        Path base = root.resolve("7");
        Path dumpDir = base.resolve("dump");
        Files.createDirectories(base);

        boolean ok = migrateBatch(handle(), row(false), base, dumpDir, List.of("t1", "t2"), 1, 0, 2);

        assertThat(ok).isTrue();
        assertThat(dumpDir).doesNotExist();
        assertThat(Files.readString(base.resolve("dump.log"))).contains("批次 1 DUMP: t1, t2");
        assertThat(Files.readString(base.resolve("restore.log")))
                .contains("表 t1 RESTORE (1/2)")
                .contains("表 t2 RESTORE (2/2)");
        List<List<String>> dumps = commands.stream().filter(c -> c.get(0).endsWith("vb_dump")).toList();
        assertThat(dumps).hasSize(1);
        assertThat(dumps.get(0)).contains("-t", "app.t1", "-t", "app.t2");
        assertThat(indexOfRestoreTable("t1")).isGreaterThan(indexOfCommand("vb_dump"));
        assertThat(indexOfRestoreTable("t2")).isGreaterThan(indexOfRestoreTable("t1"));
        assertThat(commands.stream().filter(c -> c.get(0).endsWith("vb_restore") && c.contains("-t")).count())
                .isEqualTo(2);
    }

    @Test
    void takeNextBatchGroupsTablesWithinBudgetAndIsolatesOversizedOrUnknownTables() {
        List<String> remaining = new ArrayList<>(List.of("t1", "t2", "t3", "big", "unknown"));
        Map<String, Long> sizes = new LinkedHashMap<>();
        sizes.put("t1", 100L);
        sizes.put("t2", 200L);
        sizes.put("t3", 50L);
        sizes.put("big", 1000L);

        List<String> b1 = MigrateService.takeNextBatch(remaining, sizes, 250);
        List<String> b2 = MigrateService.takeNextBatch(remaining, sizes, 250);
        List<String> b3 = MigrateService.takeNextBatch(remaining, sizes, 250);
        List<String> b4 = MigrateService.takeNextBatch(remaining, sizes, 250);

        assertThat(b1).containsExactly("t1");
        assertThat(b2).containsExactly("t2", "t3");
        assertThat(b3).containsExactly("big");
        assertThat(b4).containsExactly("unknown");
        assertThat(remaining).isEmpty();
    }

    @Test
    void takeNextBatchGroupsZeroSizeTablesTogether() {
        List<String> remaining = new ArrayList<>(List.of("e1", "e2"));
        Map<String, Long> sizes = new LinkedHashMap<>();
        sizes.put("e1", 0L);
        sizes.put("e2", 0L);

        List<String> batch = MigrateService.takeNextBatch(remaining, sizes, 1024);

        assertThat(batch).containsExactly("e1", "e2");
        assertThat(remaining).isEmpty();
    }

    @Test
    void migrateBatchCleansTempDumpFilesOnFailure() throws Exception {
        when(runner.run(any(CommandRunner.CommandSpec.class))).thenAnswer(inv -> {
            CommandRunner.CommandSpec spec = inv.getArgument(0);
            List<String> cmd = spec.command();
            commands.add(cmd);
            if (cmd.get(0).endsWith("vb_dump")) {
                Path dir = Path.of(cmd.get(cmd.indexOf("-f") + 1));
                Files.createDirectories(dir);
                Files.writeString(dir.resolve("1.dat"), "partial");
                return new CommandRunner.RunResult(1, false, false, 0);
            }
            return new CommandRunner.RunResult(0, false, false, 0);
        });
        Path base = root.resolve("7");
        Path dumpDir = base.resolve("dump");
        Files.createDirectories(base);

        assertThatThrownBy(() -> migrateBatch(handle(), row(false), base, dumpDir, List.of("t1"), 1, 0, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("vb_dump 执行失败");
        assertThat(dumpDir).doesNotExist();
    }

    @Test
    void migrateBatchCleansTempDumpFilesOnCancel() throws Exception {
        when(runner.run(any(CommandRunner.CommandSpec.class))).thenAnswer(inv -> {
            CommandRunner.CommandSpec spec = inv.getArgument(0);
            commands.add(spec.command());
            List<String> cmd = spec.command();
            if (cmd.get(0).endsWith("vb_dump")) {
                Path dir = Path.of(cmd.get(cmd.indexOf("-f") + 1));
                Files.createDirectories(dir);
                Files.writeString(dir.resolve("1.dat"), "partial");
            }
            return new CommandRunner.RunResult(-1, true, false, 0);
        });
        Path base = root.resolve("7");
        Path dumpDir = base.resolve("dump");
        Files.createDirectories(base);

        boolean ok = migrateBatch(handle(), row(false), base, dumpDir, List.of("t1"), 1, 0, 1);

        assertThat(ok).isFalse();
        assertThat(dumpDir).doesNotExist();
        assertThat(commands.stream().filter(c -> c.get(0).endsWith("vb_restore") && c.contains("-t")).count())
                .isZero();
    }

    private int indexOfCommand(String toolSuffix) {
        for (int i = 0; i < commands.size(); i++) {
            if (commands.get(i).get(0).endsWith(toolSuffix)) {
                return i;
            }
        }
        return -1;
    }

    private int indexOfRestoreTable(String table) {
        for (int i = 0; i < commands.size(); i++) {
            List<String> cmd = commands.get(i);
            if (cmd.get(0).endsWith("vb_restore") && cmd.contains("-t")
                    && table.equals(cmd.get(cmd.indexOf("-t") + 1))) {
                return i;
            }
        }
        return -1;
    }
}
