package com.vastbase.migrator.migrate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.common.UserFriendlyError;
import com.vastbase.migrator.config.MigrateProperties;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.command.CommandRunner;
import com.vastbase.migrator.infra.staging.StagingManager;
import com.vastbase.migrator.infra.tool.VastbaseToolResolver;
import com.vastbase.migrator.model.DbConnection;
import com.vastbase.migrator.task.TaskHandle;
import com.vastbase.migrator.task.TaskService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 二阶段迁移编排：创建/预检、逐表 dump→restore→清理临时产物、断点重试、单表重导、取消作废。
 */
@Service
public class MigrateService {

    private static final long TOC_LIST_TIMEOUT_SECONDS = 60;

    private final JdbcTemplate jdbc;
    private final TaskService taskService;
    private final ConnectionService connectionService;
    private final MigrationCatalog catalog;
    private final PrecheckService precheckService;
    private final StagingManager stagingManager;
    private final VastbaseToolResolver toolResolver;
    private final MigrateProperties properties;
    private final CommandRunner commandRunner;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MigrateService(JdbcTemplate jdbc, TaskService taskService, ConnectionService connectionService,
                          MigrationCatalog catalog, PrecheckService precheckService,
                          StagingManager stagingManager, VastbaseToolResolver toolResolver,
                          MigrateProperties properties, CommandRunner commandRunner) {
        this.jdbc = jdbc;
        this.taskService = taskService;
        this.connectionService = connectionService;
        this.catalog = catalog;
        this.precheckService = precheckService;
        this.stagingManager = stagingManager;
        this.toolResolver = toolResolver;
        this.properties = properties;
        this.commandRunner = commandRunner;
    }

    public record CreateResult(boolean passed, List<PrecheckService.CheckItem> items, Long migrateTaskId) {
    }

    public CreateResult create(Long sourceConnId, Long targetConnId, String schemaName,
                               List<String> selectedTables, List<String> excludedTables,
                               Integer parallelism, Boolean cleanBeforeRestore) {
        if (sourceConnId == null || targetConnId == null) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "sourceConnId 与 targetConnId 均不能为空");
        }
        if (sourceConnId.equals(targetConnId)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "源库与目标库不能相同");
        }
        if (schemaName == null || schemaName.isBlank()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "schemaName 不能为空");
        }
        int p = parallelism == null ? 8 : parallelism;
        if (p < 1 || p > 16) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "并行度必须在 1~16 之间");
        }
        requireConnection(sourceConnId, "源库");
        requireConnection(targetConnId, "目标库");
        List<String> selected = normalizeList(selectedTables);
        List<String> excluded = normalizeList(excludedTables);

        PrecheckService.PrecheckResult precheck =
                precheckService.precheck(sourceConnId, targetConnId, schemaName.trim(), selected, excluded);
        if (!precheck.passed()) {
            return new CreateResult(false, precheck.items(), null);
        }

        String filterJson;
        try {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("selected", selected);
            filter.put("excluded", excluded);
            filterJson = objectMapper.writeValueAsString(filter);
        } catch (Exception e) {
            throw new IllegalStateException("迁移范围序列化失败", e);
        }
        boolean clean = cleanBeforeRestore == null || cleanBeforeRestore;
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO migrate_task (source_conn_id, target_conn_id, schema_name, table_filter, "
                            + "parallelism, clean_before_restore, step) VALUES (?, ?, ?, ?, ?, ?, 'PRECHECK')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, sourceConnId);
            ps.setLong(2, targetConnId);
            ps.setString(3, schemaName.trim());
            ps.setString(4, filterJson);
            ps.setInt(5, p);
            ps.setBoolean(6, clean);
            return ps;
        }, kh);
        long id = extractKey(kh);
        return new CreateResult(true, precheck.items(), id);
    }

    public long start(long migrateTaskId) {
        MigrateRow row = loadRow(migrateTaskId);
        if (row.taskId() != null) {
            String status = currentTaskStatus(row.taskId());
            if ("PENDING".equals(status) || "RUNNING".equals(status)) {
                throw new BusinessException(ResultCode.TASK_RUNNING, "迁移任务正在执行中");
            }
            if ("COMPLETED".equals(status)) {
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "迁移任务已完成，如需重跑请使用断点重试");
            }
        }
        return submit(migrateTaskId, null, false);
    }

    public long retry(long migrateTaskId) {
        MigrateRow row = loadRow(migrateTaskId);
        if (row.taskId() == null) {
            return submit(migrateTaskId, null, true);
        }
        String status = currentTaskStatus(row.taskId());
        if ("PENDING".equals(status) || "RUNNING".equals(status)) {
            throw new BusinessException(ResultCode.TASK_RUNNING, "迁移任务正在执行中");
        }
        if (!"FAILED".equals(status) && !"CANCELLED".equals(status)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "仅失败或已取消的任务支持断点重试");
        }
        return submit(migrateTaskId, null, true);
    }

    public long retryTable(long migrateTaskId, String table) {
        if (table == null || table.isBlank()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "表名不能为空");
        }
        MigrateRow row = loadRow(migrateTaskId);
        if (row.taskId() != null) {
            String status = currentTaskStatus(row.taskId());
            if ("PENDING".equals(status) || "RUNNING".equals(status)) {
                throw new BusinessException(ResultCode.TASK_RUNNING, "迁移任务正在执行中");
            }
        }
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM migrate_table_progress WHERE migrate_task_id = ? AND table_name = ?",
                Integer.class, migrateTaskId, table);
        if (count == null || count == 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "表不在本次迁移范围内: " + table);
        }
        return submit(migrateTaskId, table, true);
    }

    private long submit(long migrateTaskId, String singleTable, boolean resume) {
        final long globalTaskId = taskService.submit("MIGRATE", migrateTaskId, handle -> {
            if (singleTable == null) {
                executeFull(handle, migrateTaskId, resume);
            } else {
                executeSingleTable(handle, migrateTaskId, singleTable);
            }
        });
        jdbc.update("UPDATE migrate_task SET task_id = ?, step = ? WHERE id = ?",
                globalTaskId, singleTable == null ? "PENDING" : "DUMPING", migrateTaskId);
        return globalTaskId;
    }

    private void executeFull(TaskHandle handle, long migrateTaskId, boolean resume) {
        Path base = baseDir(migrateTaskId);
        Path dumpDir = base.resolve("dump");

        try {
            MigrateRow row = loadRow(migrateTaskId);
            DbConnection source = connectionService.get(row.sourceConnId());
            DbConnection target = connectionService.get(row.targetConnId());
            String sourcePassword = catalog.plainPassword(source);
            String targetPassword = catalog.plainPassword(target);
            List<String> selectedFilter = parseFilterList(row.tableFilter(), "selected");
            List<String> excluded = parseExcluded(row.tableFilter());
            boolean explicitSelection = !selectedFilter.isEmpty();
            List<String> selected;
            Map<String, Long> sizes;
            Integer existingProgress;
            try (Connection sc = catalog.open(source)) {
                if (!catalog.schemaExists(sc, row.schemaName())) {
                    throw new IllegalStateException("源库 schema 不存在: " + row.schemaName());
                }
                List<String> sourceTables = catalog.listTables(sc, row.schemaName());
                if (explicitSelection) {
                    List<String> missing = selectedFilter.stream().filter(t -> !sourceTables.contains(t)).toList();
                    if (!missing.isEmpty()) {
                        throw new IllegalStateException("源库 schema 中不存在所选表: " + String.join(", ", missing));
                    }
                }
                selected = resolveSelectedTables(sourceTables, selectedFilter, excluded);
                if (selected.isEmpty()) {
                    throw new IllegalStateException("schema " + row.schemaName() + " 下没有可迁移的表");
                }
                sizes = catalog.tableSizes(sc, row.schemaName());
                existingProgress = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM migrate_table_progress WHERE migrate_task_id = ?",
                        Integer.class, migrateTaskId);
                // 断点重试保留已有表级进度（用于跳过已完成的表），首次执行重建进度
                if (!resume || existingProgress == null || existingProgress == 0) {
                    prepareProgress(migrateTaskId, sc, row.schemaName(), selected, sizes);
                }
            }
            Set<String> alreadyRestored = new LinkedHashSet<>();
            if (resume) {
                alreadyRestored.addAll(jdbc.queryForList(
                        "SELECT table_name FROM migrate_table_progress WHERE migrate_task_id = ? AND restore_status = 'DONE'",
                        String.class, migrateTaskId));
            }

            // 按磁盘预算分批迁移：清理上次残留与日志，每批 dump 一次、逐表 restore，批结束后立即删除该批临时产物
            cleanupQuietly(dumpDir);
            cleanupQuietly(base.resolve("dump.invalid"));
            Files.createDirectories(base);
            Files.deleteIfExists(base.resolve("dump.log"));
            Files.deleteIfExists(base.resolve("restore.log"));
            Files.deleteIfExists(base.resolve("restore.list"));
            if (resume) {
                jdbc.update("UPDATE migrate_task SET step = 'DUMPING', dump_finished_at = NULL, restore_finished_at = NULL "
                        + "WHERE id = ?", migrateTaskId);
            } else {
                jdbc.update("UPDATE migrate_task SET step = 'DUMPING', dump_started_at = ?, dump_finished_at = NULL, "
                        + "restore_started_at = NULL, restore_finished_at = NULL, dump_size_bytes = 0 WHERE id = ?",
                        now(), migrateTaskId);
            }

            int total = selected.size();
            int doneBefore = 0;
            List<String> pending = new ArrayList<>();
            for (String table : selected) {
                if (alreadyRestored.contains(table)) {
                    doneBefore++;
                    handle.appendLog("表 " + table + " 已完成导入，跳过");
                } else {
                    pending.add(table);
                }
            }
            int batchNo = 0;
            while (!pending.isEmpty()) {
                if (handle.isCancelled()) {
                    markCancelled(migrateTaskId, "dump");
                    return;
                }
                long budget = batchDiskBudget();
                List<String> batch = takeNextBatch(pending, sizes, budget);
                batchNo++;
                handle.appendLog("批次 " + batchNo + "（磁盘预算 " + PrecheckService.humanSize(budget) + "，共 "
                        + batch.size() + " 张表）：" + String.join(", ", batch));
                boolean completed = migrateBatch(handle, row, source, sourcePassword, target, targetPassword,
                        base, dumpDir, batch, batchNo, doneBefore, total);
                if (!completed) {
                    return;
                }
                doneBefore += batch.size();
            }
            jdbc.update("UPDATE migrate_task SET step = 'DONE', restore_finished_at = ? WHERE id = ?",
                    now(), migrateTaskId);
            handle.updateProgress("DONE");
            handle.appendLog("迁移完成，共处理 " + total + " 张表，分为 " + batchNo + " 批");
        } catch (Exception e) {
            String msg = UserFriendlyError.toUserMessage(e);
            handle.appendLog("迁移失败: " + msg);
            jdbc.update("UPDATE migrate_task SET step = 'FAILED' WHERE id = ?", migrateTaskId);
            jdbc.update("UPDATE migrate_table_progress SET error = COALESCE(error, ?) "
                    + "WHERE migrate_task_id = ? AND restore_status IS DISTINCT FROM 'DONE'", msg, migrateTaskId);
            throw new IllegalStateException(msg, e);
        }
    }

    /** 按 staging 当前可用空间计算单批 dump 的磁盘预算（预留 20% 余量，避免写满磁盘） */
    long batchDiskBudget() {
        try {
            Path root = stagingManager.getStagingRoot();
            Files.createDirectories(root);
            long usable = Files.getFileStore(root).getUsableSpace();
            return Math.max(0L, usable - usable / 5);
        } catch (IOException e) {
            throw new IllegalStateException("读取 staging 可用磁盘空间失败，请检查磁盘状态后重试");
        }
    }

    /**
     * 从待处理表列表中按估算大小切出下一批：累计估算大小不超过预算；超大表或大小未知的表独占一批。
     */
    static List<String> takeNextBatch(List<String> remaining, Map<String, Long> sizes, long budget) {
        List<String> batch = new ArrayList<>();
        long acc = 0;
        Iterator<String> it = remaining.iterator();
        while (it.hasNext()) {
            String table = it.next();
            Long raw = sizes.get(table);
            long est = raw == null ? Long.MAX_VALUE : Math.max(0L, raw);
            if (!batch.isEmpty() && est > budget - acc) {
                break;
            }
            batch.add(table);
            it.remove();
            if (est > budget) {
                break;
            }
            acc += est;
        }
        return batch;
    }

    /**
     * 批次迁移：一次 vb_dump 导出整批表 → 逐表清空与 restore → 批结束清理该批 dump 临时产物。
     * 返回 false 表示任务已取消；失败时抛出异常由调用方终止任务。
     */
    boolean migrateBatch(TaskHandle handle, MigrateRow row, DbConnection source, String sourcePassword,
                         DbConnection target, String targetPassword, Path base, Path dumpDir,
                         List<String> tables, int batchNo, int doneBefore, int totalTables) throws Exception {
        long migrateTaskId = row.id();
        Path dumpLog = base.resolve("dump.log");
        Path restoreLog = base.resolve("restore.log");
        String tableList = String.join(", ", tables);
        handle.updateProgress("DUMPING [批次 " + batchNo + "] " + abbreviateTables(tables)
                + " (" + (doneBefore + tables.size()) + "/" + totalTables + ")");
        jdbc.update("UPDATE migrate_task SET step = 'DUMPING' WHERE id = ?", migrateTaskId);
        for (String table : tables) {
            jdbc.update("UPDATE migrate_table_progress SET dump_status = 'RUNNING', restore_status = 'PENDING', error = NULL "
                    + "WHERE migrate_task_id = ? AND table_name = ?", migrateTaskId, table);
        }
        cleanupQuietly(dumpDir);
        Files.createDirectories(base);
        try {
            appendLogLine(dumpLog, "===== 批次 " + batchNo + " DUMP: " + tableList + " (共 " + tables.size() + " 张) =====\n");
            VastbaseToolResolver.ToolInfo dumpTool = toolResolver.resolveDump();
            if (!dumpTool.available()) {
                throw new IllegalStateException(dumpTool.message());
            }
            List<String> dumpCommand = buildDumpCommand(dumpTool, source, row.schemaName(), row.parallelism(), dumpDir,
                    tables, List.of(), true);
            Map<String, String> sourceSecrets = Map.of("PGPASSWORD", sourcePassword);
            CommandRunner.RunResult dumpResult = runExternal(handle, migrateTaskId, dumpLog, dumpCommand,
                    properties.getDumpTimeoutSeconds(), sourceSecrets, sourcePassword + "\n", dumpTool);
            if (dumpResult.cancelled()) {
                markCancelled(migrateTaskId, "dump");
                return false;
            }
            if (dumpResult.timedOut() || dumpResult.exitCode() != 0) {
                String error = dumpResult.timedOut()
                        ? "vb_dump 执行超时（超过 " + properties.getDumpTimeoutSeconds() + " 秒）"
                        : "vb_dump 执行失败（退出码 " + dumpResult.exitCode() + "），请查看 dump.log";
                for (String table : tables) {
                    updateProgressStatus(migrateTaskId, table, "dump_status", "FAILED", error);
                }
                throw new IllegalStateException(error);
            }
            long size = directorySize(dumpDir);
            for (String table : tables) {
                jdbc.update("UPDATE migrate_table_progress SET dump_status = 'DONE', error = NULL "
                        + "WHERE migrate_task_id = ? AND table_name = ?", migrateTaskId, table);
            }
            jdbc.update("UPDATE migrate_task SET dump_size_bytes = COALESCE(dump_size_bytes, 0) + ?, dump_dir = ?, "
                    + "dump_finished_at = ? WHERE id = ?", size, dumpDir.toAbsolutePath().toString(), now(), migrateTaskId);
            handle.appendLog("批次 " + batchNo + " dump 完成（" + tables.size() + " 张表），产物大小 "
                    + PrecheckService.humanSize(size));

            int offset = 0;
            for (String table : tables) {
                offset++;
                if (handle.isCancelled()) {
                    markCancelled(migrateTaskId, "dump");
                    return false;
                }
                int index = doneBefore + offset;
                handle.updateProgress("RESTORING " + table + " (" + index + "/" + totalTables + ")");
                jdbc.update("UPDATE migrate_task SET step = 'RESTORING', "
                        + "restore_started_at = COALESCE(restore_started_at, ?) WHERE id = ?", now(), migrateTaskId);
                VastbaseToolResolver.ToolInfo restoreTool = toolResolver.resolveRestore();
                if (!restoreTool.available()) {
                    throw new IllegalStateException(restoreTool.message());
                }
                // data-only dump 中 SEQUENCE SET 条目在 Vastbase 9.2 归包中不带 schema 限定，统一过滤后由程序同步序列值
                Path tocList = buildFilteredToc(handle, dumpDir, restoreTool, base);
                if (row.cleanBeforeRestore()) {
                    truncateTables(handle, target, row.schemaName(), List.of(table));
                }
                appendLogLine(restoreLog, "===== 表 " + table + " RESTORE (" + index + "/" + totalTables + ") =====\n");
                List<String> restoreCommand = buildRestoreCommand(restoreTool, target, row.schemaName(), dumpDir, table, tocList);
                Map<String, String> targetSecrets = Map.of("PGPASSWORD", targetPassword);
                CommandRunner.RunResult restoreResult = runExternal(handle, migrateTaskId, restoreLog, restoreCommand,
                        properties.getRestoreTimeoutSeconds(), targetSecrets, targetPassword + "\n", restoreTool);
                RestoreLogParser.Parsed parsed = RestoreLogParser.parse(restoreLog);
                if (restoreResult.cancelled()) {
                    markCancelled(migrateTaskId, "restore");
                    return false;
                }
                String parsedStatus = findStatus(parsed, table);
                if (restoreResult.timedOut() || restoreResult.exitCode() != 0) {
                    String error = restoreResult.timedOut()
                            ? "vb_restore 执行超时（超过 " + properties.getRestoreTimeoutSeconds() + " 秒）"
                            : "vb_restore 执行失败（退出码 " + restoreResult.exitCode() + "），请查看 restore.log";
                    if ("DONE".equals(parsedStatus)) {
                        updateProgressStatus(migrateTaskId, table, "restore_status", "DONE", null);
                    } else {
                        updateProgressStatus(migrateTaskId, table, "restore_status", "FAILED", error);
                    }
                    throw new IllegalStateException(error);
                }
                syncSequences(handle, source, target, row.schemaName(), List.of(table));
                String status = "DONE".equals(parsedStatus) ? "DONE" : "UNKNOWN";
                String detailError = "DONE".equals(status) ? null : "restore 日志中未识别到该表完成标记";
                updateProgressStatus(migrateTaskId, table, "restore_status", status, detailError);
                jdbc.update("UPDATE migrate_task SET restore_finished_at = ? WHERE id = ?", now(), migrateTaskId);
                handle.appendLog("表 " + table + " restore 完成");
            }
            return true;
        } finally {
            // 每批处理结束（无论成功、失败或取消）都清理临时 dump 产物，避免磁盘占用累积
            cleanupQuietly(dumpDir);
            cleanupQuietly(base.resolve("restore.list"));
            cleanupQuietly(base.resolve("restore-toc.log"));
            cleanupQuietly(base.resolve("dump-validate.log"));
        }
    }

    private static String abbreviateTables(List<String> tables) {
        if (tables.size() <= 3) {
            return String.join(", ", tables);
        }
        return String.join(", ", tables.subList(0, 3)) + " 等 " + tables.size() + " 张";
    }

    private void executeSingleTable(TaskHandle handle, long migrateTaskId, String table) {
        try {
            MigrateRow row = loadRow(migrateTaskId);
            DbConnection source = connectionService.get(row.sourceConnId());
            DbConnection target = connectionService.get(row.targetConnId());
            String sourcePassword = catalog.plainPassword(source);
            String targetPassword = catalog.plainPassword(target);
            Path base = baseDir(migrateTaskId);
            Path dumpDir = base.resolve("dump");
            Files.createDirectories(base);
            cleanupQuietly(dumpDir);
            Files.deleteIfExists(base.resolve("dump.log"));
            Files.deleteIfExists(base.resolve("restore.log"));
            Files.deleteIfExists(base.resolve("restore.list"));
            boolean completed = migrateBatch(handle, row, source, sourcePassword, target, targetPassword,
                    base, dumpDir, List.of(table), 1, 0, 1);
            if (!completed) {
                return;
            }
            jdbc.update("UPDATE migrate_task SET step = 'DONE', restore_finished_at = ? WHERE id = ?",
                    now(), migrateTaskId);
            handle.updateProgress("DONE");
            handle.appendLog("单表重导完成: " + table);
        } catch (Exception e) {
            String msg = UserFriendlyError.toUserMessage(e);
            jdbc.update("UPDATE migrate_task SET step = 'FAILED' WHERE id = ?", migrateTaskId);
            updateProgressStatus(migrateTaskId, table, "restore_status", "FAILED", msg);
            throw new IllegalStateException(msg, e);
        }
    }

    private List<String> buildDumpCommand(VastbaseToolResolver.ToolInfo tool, DbConnection source,
                                          String schema, int parallelism, Path dumpDir,
                                          List<String> selected, List<String> excluded,
                                          boolean explicitSelection) {
        Map<String, String> vars = new HashMap<>();
        vars.put("vbDumpPath", tool.path().toString());
        vars.put("host", source.getHost());
        vars.put("port", String.valueOf(source.getPort()));
        vars.put("user", source.getUsername());
        vars.put("database", source.getDatabase());
        vars.put("schema", schema);
        vars.put("parallelism", String.valueOf(parallelism));
        vars.put("dumpDir", dumpDir.toAbsolutePath().toString());
        List<String> includeArgs = new ArrayList<>();
        List<String> excludeArgs = new ArrayList<>();
        if (explicitSelection) {
            // 列表勾选迁移范围：通过多个 -t 仅导出所选表，未选中的表不参与 dump/restore
            for (String t : selected) {
                includeArgs.add("-t");
                includeArgs.add(schema + "." + t);
            }
        } else {
            for (String t : excluded) {
                excludeArgs.add("-T");
                excludeArgs.add(schema + "." + t);
            }
        }
        Map<String, List<String>> listVars = new HashMap<>();
        listVars.put("includeArgs", includeArgs);
        listVars.put("excludeArgs", excludeArgs);
        return CommandTemplateRenderer.render(properties.getDumpTemplate(), vars, listVars);
    }

    private List<String> buildRestoreCommand(VastbaseToolResolver.ToolInfo tool, DbConnection target,
                                             String schema, Path dumpDir, String table, Path tocList) {
        Map<String, String> vars = new HashMap<>();
        vars.put("vbRestorePath", tool.path().toString());
        vars.put("host", target.getHost());
        vars.put("port", String.valueOf(target.getPort()));
        vars.put("user", target.getUsername());
        vars.put("database", target.getDatabase());
        vars.put("schema", schema);
        vars.put("dumpDir", dumpDir.toAbsolutePath().toString());
        vars.put("table", table);
        Map<String, List<String>> listVars = new HashMap<>();
        listVars.put("listArgs", tocList == null ? List.of() : List.of("-L", tocList.toAbsolutePath().toString()));
        return CommandTemplateRenderer.render(properties.getRestoreTableTemplate(), vars, listVars);
    }

    /** 执行外部命令：日志由调用方在每次执行尝试开始时清空，逐表执行时向同一日志追加 */
    CommandRunner.RunResult runExternal(TaskHandle handle, long migrateTaskId, Path logFile,
                                        List<String> command, long timeoutSeconds,
                                        Map<String, String> secrets, String stdin,
                                        VastbaseToolResolver.ToolInfo tool) throws IOException {
        saveCommand(handle, migrateTaskId, command, secrets);
        return commandRunner.run(new CommandRunner.CommandSpec(
                command, Map.of(), logFile, timeoutSeconds, handle::isCancelled, secrets, stdin,
                pb -> toolResolver.applyToolEnvironment(pb, tool)));
    }

    private static void appendLogLine(Path logFile, String line) {
        try {
            Files.writeString(logFile, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 分隔日志写入失败不影响命令执行
        }
    }

    /** 从 dump 目录生成 restore TOC 列表，剔除 Vastbase 9.2 包中不带 schema 限定的 SEQUENCE SET 条目 */
    Path buildFilteredToc(TaskHandle handle, Path dumpDir, VastbaseToolResolver.ToolInfo restoreTool,
                          Path base) throws Exception {
        Path listFile = base.resolve("restore.list");
        String output = listToc(dumpDir, restoreTool, base.resolve("restore-toc.log"), handle::isCancelled);
        StringBuilder filtered = new StringBuilder();
        int entries = 0;
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            boolean comment = trimmed.startsWith(";");
            boolean entry = line.matches("^\\s*\\d+;.*");
            if (!comment && !entry) {
                continue;
            }
            if (line.contains(" SEQUENCE SET ")) {
                continue;
            }
            filtered.append(line).append('\n');
            if (entry) {
                entries++;
            }
        }
        Files.writeString(listFile, filtered.toString(), StandardCharsets.UTF_8);
        handle.appendLog("已生成 restore TOC 列表（" + entries + " 项，已剔除 SEQUENCE SET 条目）");
        return listFile;
    }

    /** 通过 CommandRunner 列出 dump TOC，由统一执行器处理超时与取消，避免先读流阻塞导致超时失效 */
    private String listToc(Path dumpDir, VastbaseToolResolver.ToolInfo tool, Path logFile,
                           java.util.function.BooleanSupplier cancelled) throws IOException {
        Files.deleteIfExists(logFile);
        CommandRunner.RunResult result = commandRunner.run(new CommandRunner.CommandSpec(
                List.of(tool.path().toString(), "-l", dumpDir.toAbsolutePath().toString()),
                Map.of(), logFile, TOC_LIST_TIMEOUT_SECONDS, cancelled, Map.of(), null,
                pb -> toolResolver.applyToolEnvironment(pb, tool)));
        if (result.cancelled()) {
            throw new IllegalStateException("生成 restore TOC 列表已取消");
        }
        if (result.timedOut()) {
            throw new IllegalStateException("生成 restore TOC 列表超时");
        }
        if (result.exitCode() != 0) {
            throw new IllegalStateException("vb_restore -l 执行失败（退出码 " + result.exitCode() + "）");
        }
        return Files.isRegularFile(logFile) ? Files.readString(logFile, StandardCharsets.UTF_8) : "";
    }

    /** data-only 恢复后按源库同步序列当前值（目标连接需具备 setval 权限，通常为表属主/管理员） */
    private void syncSequences(TaskHandle handle, DbConnection source, DbConnection target,
                               String schema, List<String> tables) throws Exception {
        // 覆盖两类序列：serial/identity 归属序列，以及显式 SEQUENCE 被列 DEFAULT nextval(...) 引用的序列
        String sql = "SELECT DISTINCT seq_name, tbl_name FROM ("
                + "SELECT s.relname AS seq_name, t.relname AS tbl_name "
                + "FROM pg_class s "
                + "JOIN pg_depend d ON d.objid = s.oid AND d.classid = 'pg_class'::regclass "
                + "AND d.deptype IN ('a','i') "
                + "JOIN pg_class t ON t.oid = d.refobjid "
                + "JOIN pg_namespace n ON n.oid = s.relnamespace "
                + "WHERE s.relkind = 'S' AND n.nspname = ? "
                + "UNION ALL "
                + "SELECT s.relname AS seq_name, t.relname AS tbl_name "
                + "FROM pg_class s "
                + "JOIN pg_namespace n ON n.oid = s.relnamespace "
                + "JOIN pg_depend d ON d.refobjid = s.oid AND d.classid = 'pg_attrdef'::regclass "
                + "JOIN pg_attrdef ad ON ad.oid = d.objid "
                + "JOIN pg_class t ON t.oid = ad.adrelid "
                + "WHERE s.relkind = 'S' AND n.nspname = ?"
                + ") q";
        List<String[]> sequences = new ArrayList<>();
        try (Connection sc = catalog.open(source);
             PreparedStatement ps = sc.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, schema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (tables.contains(rs.getString(2))) {
                        sequences.add(new String[]{rs.getString(1), rs.getString(2)});
                    }
                }
            }
        }
        if (sequences.isEmpty()) {
            return;
        }
        try (Connection sc = catalog.open(source);
             Connection tc = catalog.open(target)) {
            int synced = 0;
            for (String[] seq : sequences) {
                String ref = MigrationCatalog.qualified(schema, seq[0]);
                long lastValue;
                boolean isCalled;
                try (Statement st = sc.createStatement();
                     ResultSet rs = st.executeQuery("SELECT last_value, is_called FROM " + ref)) {
                    if (!rs.next()) {
                        continue;
                    }
                    lastValue = rs.getLong(1);
                    isCalled = rs.getBoolean(2);
                }
                String refLiteral = (MigrationCatalog.quoteIdent(schema) + "." + MigrationCatalog.quoteIdent(seq[0]))
                        .replace("'", "''");
                try (PreparedStatement ps = tc.prepareStatement(
                        "SELECT pg_catalog.setval('" + refLiteral + "', ?, ?)")) {
                    ps.setLong(1, lastValue);
                    ps.setBoolean(2, isCalled);
                    ps.execute();
                }
                synced++;
            }
            handle.appendLog("已同步 " + synced + " 个序列当前值");
        }
    }

    /** 覆盖模式：restore 前清空目标库本次迁移范围内的表，保留排除表与 schema 其他对象 */
    private void truncateTables(TaskHandle handle, DbConnection target, String schema, List<String> tables)
            throws Exception {
        if (tables == null || tables.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder("TRUNCATE TABLE ");
        for (int i = 0; i < tables.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(MigrationCatalog.qualified(schema, tables.get(i)));
        }
        try (Connection tc = catalog.open(target);
             Statement st = tc.createStatement()) {
            st.execute(sql.toString());
            handle.appendLog("覆盖模式：已清空目标表 " + tables.size() + " 张");
        } catch (SQLException e) {
            throw new IllegalStateException("清理目标表数据失败，请检查目标库连接、账号权限及表依赖后重试", e);
        }
    }

    private void saveCommand(TaskHandle handle, long migrateTaskId, List<String> command,
                             Map<String, String> secrets) {
        String text = CommandRunner.sanitize(CommandRunner.joinCommand(command), secrets);
        jdbc.update("UPDATE migrate_task SET last_command = ? WHERE id = ?", text, migrateTaskId);
        handle.appendLog("执行命令: " + text);
    }

    private String findStatus(RestoreLogParser.Parsed parsed, String table) {
        for (Map.Entry<String, String> e : parsed.tableStatuses().entrySet()) {
            if (e.getKey().equalsIgnoreCase(table)) {
                return e.getValue();
            }
        }
        return null;
    }

    private void updateProgressStatus(long migrateTaskId, String table, String column, String status, String error) {
        // column 仅由内部固定字符串传入
        if ("dump_status".equals(column)) {
            jdbc.update("UPDATE migrate_table_progress SET dump_status = ?, error = ? "
                    + "WHERE migrate_task_id = ? AND table_name = ?", status, error, migrateTaskId, table);
        } else {
            jdbc.update("UPDATE migrate_table_progress SET restore_status = ?, error = ? "
                    + "WHERE migrate_task_id = ? AND table_name = ?", status, error, migrateTaskId, table);
        }
    }

    private void prepareProgress(long migrateTaskId, Connection sc, String schema,
                                 List<String> tables, Map<String, Long> sizes) throws SQLException {
        jdbc.update("DELETE FROM migrate_table_progress WHERE migrate_task_id = ?", migrateTaskId);
        for (String table : tables) {
            long rows = catalog.rowCount(sc, schema, table);
            jdbc.update("INSERT INTO migrate_table_progress (migrate_task_id, table_name, source_rows, "
                            + "source_size_bytes, dump_status, restore_status) VALUES (?, ?, ?, ?, 'PENDING', 'PENDING')",
                    migrateTaskId, table, rows, sizes.getOrDefault(table, 0L));
        }
    }

    private void markCancelled(long migrateTaskId, String phase) {
        jdbc.update("UPDATE migrate_task SET step = 'CANCELLED' WHERE id = ?", migrateTaskId);
        jdbc.update("UPDATE migrate_table_progress SET dump_status = CASE WHEN dump_status = 'DONE' THEN dump_status ELSE 'FAILED' END, "
                + "restore_status = CASE WHEN restore_status = 'DONE' THEN restore_status ELSE 'FAILED' END, "
                + "error = COALESCE(error, ?) WHERE migrate_task_id = ?",
                "任务已取消（" + phase + "）", migrateTaskId);
    }

    private long directorySize(Path dir) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            return stream.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0L;
                }
            }).sum();
        } catch (IOException e) {
            return 0L;
        }
    }

    private void cleanupQuietly(Path path) {
        try {
            stagingManager.cleanup(path);
        } catch (Exception ignored) {
            // 清理失败由后续步骤暴露
        }
    }

    private List<String> parseExcluded(String filterJson) {
        return parseFilterList(filterJson, "excluded");
    }

    private List<String> parseFilterList(String filterJson, String key) {
        List<String> result = new ArrayList<>();
        if (filterJson == null || filterJson.isBlank()) {
            return result;
        }
        try {
            JsonNode root = objectMapper.readTree(filterJson);
            JsonNode arr = root.path(key);
            if (arr.isArray()) {
                arr.forEach(n -> {
                    if (!n.asText().isBlank()) {
                        result.add(n.asText());
                    }
                });
            }
        } catch (Exception ignored) {
            // 兼容非法 JSON：按无过滤处理
        }
        return result;
    }

    private List<String> normalizeList(List<String> tables) {
        Set<String> set = new LinkedHashSet<>();
        if (tables != null) {
            for (String s : tables) {
                if (s != null && !s.isBlank()) {
                    set.add(s.trim());
                }
            }
        }
        return new ArrayList<>(set);
    }

    /** 按源库实际表清单解析迁移范围：selected 非空时仅保留所选表，否则全部表，最后剔除 excluded */
    static List<String> resolveSelectedTables(List<String> sourceTables, List<String> selectedTables,
                                              List<String> excludedTables) {
        List<String> result = new ArrayList<>(sourceTables);
        if (selectedTables != null && !selectedTables.isEmpty()) {
            Set<String> allowed = new LinkedHashSet<>(selectedTables);
            result.removeIf(t -> !allowed.contains(t));
        }
        if (excludedTables != null && !excludedTables.isEmpty()) {
            Set<String> denied = new LinkedHashSet<>(excludedTables);
            result.removeIf(denied::contains);
        }
        return result;
    }

    /** 查询源库指定 schema 的表清单及估算大小，供页面勾选迁移范围使用 */
    public List<Map<String, Object>> listSourceTables(long sourceConnId, String schemaName) {
        requireConnection(sourceConnId, "源库");
        if (schemaName == null || schemaName.isBlank()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "schemaName 不能为空");
        }
        DbConnection source = connectionService.get(sourceConnId);
        try (Connection sc = catalog.open(source)) {
            if (!catalog.schemaExists(sc, schemaName.trim())) {
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "源库 schema 不存在: " + schemaName.trim());
            }
            Map<String, Long> sizes = catalog.tableSizes(sc, schemaName.trim());
            List<Map<String, Object>> result = new ArrayList<>();
            sizes.forEach((name, size) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("tableName", name);
                m.put("sizeBytes", size);
                result.add(m);
            });
            return result;
        } catch (SQLException e) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "查询源库表列表失败，请检查源库连接、schema 是否存在及账号权限后重试");
        }
    }

    private Path baseDir(long migrateTaskId) {
        return stagingManager.getStagingRoot().resolve("migrate").resolve(String.valueOf(migrateTaskId));
    }

    public CommandRunner.LogChunk readLog(long migrateTaskId, String file, long offset) {
        if (!"dump".equals(file) && !"restore".equals(file)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "日志类型仅支持 dump 或 restore");
        }
        try {
            Path log = baseDir(migrateTaskId).resolve(file + ".log");
            return CommandRunner.readLogIncremental(log, offset, 131072);
        } catch (IOException e) {
            throw new IllegalStateException("读取迁移日志失败，请稍后重试", e);
        }
    }

    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = jdbc.query("""
                SELECT m.id, m.source_conn_id, m.target_conn_id, m.task_id, m.schema_name, m.parallelism,
                       m.clean_before_restore, m.step, m.dump_size_bytes, m.dump_started_at, m.dump_finished_at,
                       m.restore_started_at, m.restore_finished_at, m.created_at,
                       t.status AS task_status, t.error AS task_error, t.progress AS task_progress
                FROM migrate_task m LEFT JOIN task t ON t.id = m.task_id ORDER BY m.id DESC""",
                (rs, i) -> migrateMap(rs));
        return rows;
    }

    public Map<String, Object> progress(long migrateTaskId) {
        MigrateRow row = loadRow(migrateTaskId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", row.id());
        result.put("taskId", row.taskId());
        result.put("sourceConnId", row.sourceConnId());
        result.put("targetConnId", row.targetConnId());
        result.put("schemaName", row.schemaName());
        result.put("parallelism", row.parallelism());
        result.put("cleanBeforeRestore", row.cleanBeforeRestore());
        result.put("step", row.step());
        result.put("dumpDir", row.dumpDir());
        result.put("dumpSizeBytes", row.dumpSizeBytes());
        result.put("lastCommand", row.lastCommand());
        result.put("dumpStartedAt", toLocal(row.dumpStartedAt()));
        result.put("dumpFinishedAt", toLocal(row.dumpFinishedAt()));
        result.put("restoreStartedAt", toLocal(row.restoreStartedAt()));
        result.put("restoreFinishedAt", toLocal(row.restoreFinishedAt()));
        String taskStatus = row.taskId() == null ? "PENDING" : currentTaskStatus(row.taskId());
        String taskError = row.taskId() == null ? null : currentTaskError(row.taskId());
        result.put("taskStatus", taskStatus);
        result.put("taskError", taskError);
        result.put("processAlive", "RUNNING".equals(taskStatus));
        List<Map<String, Object>> tables = jdbc.query(
                "SELECT * FROM migrate_table_progress WHERE migrate_task_id = ? ORDER BY table_name",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("tableName", rs.getString("table_name"));
                    m.put("sourceRows", rs.getObject("source_rows") == null ? null : rs.getLong("source_rows"));
                    m.put("sourceSizeBytes", rs.getObject("source_size_bytes") == null ? null : rs.getLong("source_size_bytes"));
                    m.put("dumpStatus", rs.getString("dump_status"));
                    m.put("restoreStatus", rs.getString("restore_status"));
                    m.put("error", rs.getString("error"));
                    return m;
                }, migrateTaskId);
        result.put("tables", tables);
        return result;
    }

    private Map<String, Object> migrateMap(java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("sourceConnId", rs.getLong("source_conn_id"));
        m.put("targetConnId", rs.getLong("target_conn_id"));
        m.put("taskId", rs.getObject("task_id") == null ? null : rs.getLong("task_id"));
        m.put("schemaName", rs.getString("schema_name"));
        m.put("parallelism", rs.getInt("parallelism"));
        m.put("cleanBeforeRestore", rs.getBoolean("clean_before_restore"));
        m.put("step", rs.getString("step"));
        m.put("dumpSizeBytes", rs.getObject("dump_size_bytes") == null ? null : rs.getLong("dump_size_bytes"));
        m.put("dumpStartedAt", toLocal(rs.getTimestamp("dump_started_at")));
        m.put("dumpFinishedAt", toLocal(rs.getTimestamp("dump_finished_at")));
        m.put("restoreStartedAt", toLocal(rs.getTimestamp("restore_started_at")));
        m.put("restoreFinishedAt", toLocal(rs.getTimestamp("restore_finished_at")));
        m.put("createdAt", toLocal(rs.getTimestamp("created_at")));
        m.put("status", rs.getString("task_status"));
        m.put("taskStatus", rs.getString("task_status"));
        m.put("error", rs.getString("task_error"));
        m.put("taskProgress", rs.getString("task_progress"));
        return m;
    }

    private String currentTaskStatus(long taskId) {
        try {
            return taskService.getTask(taskId).getStatus();
        } catch (Exception e) {
            return null;
        }
    }

    private String currentTaskError(long taskId) {
        try {
            return taskService.getTask(taskId).getError();
        } catch (Exception e) {
            return null;
        }
    }

    private MigrateRow loadRow(long migrateTaskId) {
        List<MigrateRow> rows = jdbc.query("SELECT * FROM migrate_task WHERE id = ?",
                (rs, i) -> new MigrateRow(
                        rs.getLong("id"),
                        rs.getLong("source_conn_id"),
                        rs.getLong("target_conn_id"),
                        rs.getObject("task_id") == null ? null : rs.getLong("task_id"),
                        rs.getString("schema_name"),
                        rs.getString("table_filter"),
                        rs.getInt("parallelism"),
                        rs.getBoolean("clean_before_restore"),
                        rs.getString("dump_dir"),
                        rs.getString("step"),
                        rs.getObject("dump_size_bytes") == null ? null : rs.getLong("dump_size_bytes"),
                        rs.getTimestamp("dump_started_at"),
                        rs.getTimestamp("dump_finished_at"),
                        rs.getTimestamp("restore_started_at"),
                        rs.getTimestamp("restore_finished_at"),
                        rs.getString("last_command")),
                migrateTaskId);
        if (rows.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "迁移任务不存在: " + migrateTaskId);
        }
        return rows.get(0);
    }

    private void requireConnection(long connId, String label) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM db_connection WHERE id = ?", Integer.class, connId);
        if (count == null || count == 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, label + "连接不存在: " + connId);
        }
    }

    private static long extractKey(KeyHolder kh) {
        if (kh.getKeys() != null) {
            Object raw = kh.getKeys().get("ID");
            if (raw == null) {
                for (var e : kh.getKeys().entrySet()) {
                    if ("id".equalsIgnoreCase(e.getKey())) {
                        raw = e.getValue();
                        break;
                    }
                }
            }
            if (raw instanceof Number n) {
                return n.longValue();
            }
        }
        throw new IllegalStateException("migrate_task 主键生成失败");
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now());
    }

    private static LocalDateTime toLocal(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    record MigrateRow(long id, long sourceConnId, long targetConnId, Long taskId,
                              String schemaName, String tableFilter, int parallelism,
                              boolean cleanBeforeRestore, String dumpDir, String step,
                              Long dumpSizeBytes, Timestamp dumpStartedAt, Timestamp dumpFinishedAt,
                              Timestamp restoreStartedAt, Timestamp restoreFinishedAt, String lastCommand) {
    }
}
