package com.vastbase.migrator.compare;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.config.AppProperties;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.crypto.AesGcmCipher;
import com.vastbase.migrator.infra.jdbc.DynamicDataSource;
import com.vastbase.migrator.model.DbConnection;
import com.vastbase.migrator.task.TaskHandle;
import com.vastbase.migrator.task.TaskService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

@Service
public class CompareService {

    private final JdbcTemplate jdbc;
    private final TaskService taskService;
    private final ConnectionService connectionService;
    private final AesGcmCipher cipher;
    private final DynamicDataSource dataSource;
    private final AppProperties appProperties;
    private final CompareEngine compareEngine;
    private final RecheckService recheckService;
    private final com.vastbase.migrator.report.CompareReportBuilder reportBuilder;

    public CompareService(JdbcTemplate jdbc, TaskService taskService,
                          ConnectionService connectionService, AesGcmCipher cipher,
                          DynamicDataSource dataSource, AppProperties appProperties,
                          CompareEngine compareEngine, RecheckService recheckService,
                          com.vastbase.migrator.report.CompareReportBuilder reportBuilder) {
        this.jdbc = jdbc;
        this.taskService = taskService;
        this.connectionService = connectionService;
        this.cipher = cipher;
        this.dataSource = dataSource;
        this.appProperties = appProperties;
        this.compareEngine = compareEngine;
        this.recheckService = recheckService;
        this.reportBuilder = reportBuilder;
    }

    /** 创建结果：compare_task.id + 关联的 task.id */
    public record CreatedTask(long compareTaskId, long taskId) {
    }

    /** 创建比对任务：compare_task + task(入队串行执行比对) */
    public CreatedTask createCompareTask(long sourceConnId, long targetConnId) {
        requireConnection(sourceConnId, "源库");
        requireConnection(targetConnId, "目标库");

        long compareTaskId = insertCompareTask(sourceConnId, targetConnId);
        long taskId = taskService.submit("COMPARE", compareTaskId, handle -> {
            try {
                executeComparison(handle, compareTaskId, sourceConnId, targetConnId);
            } catch (SQLException e) {
                throw new IllegalStateException("比对执行失败，请检查源库/目标库连接及账号权限", e);
            }
        }, id -> buildReport(id, compareTaskId));
        jdbc.update("UPDATE compare_task SET task_id = ? WHERE id = ?", taskId, compareTaskId);
        return new CreatedTask(compareTaskId, taskId);
    }

    /** 创建复检任务：recheck_of 指向原任务，复用原任务的连接配置 */
    public CreatedTask createRecheck(long originalCompareTaskId) {
        var original = jdbc.queryForMap(
                "SELECT source_conn_id, target_conn_id, task_id FROM compare_task WHERE id = ?",
                originalCompareTaskId);
        String status = jdbc.queryForObject(
                "SELECT status FROM task WHERE id = ?", String.class, original.get("task_id"));
        if ("PENDING".equals(status) || "RUNNING".equals(status)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "原比对任务尚未完成，无法复检");
        }
        long sourceConnId = ((Number) original.get("source_conn_id")).longValue();
        long targetConnId = ((Number) original.get("target_conn_id")).longValue();
        requireConnection(sourceConnId, "源库");
        requireConnection(targetConnId, "目标库");

        long compareTaskId = insertRecheckTask(originalCompareTaskId, sourceConnId, targetConnId);
        long taskId = taskService.submit("COMPARE", compareTaskId, handle -> {
            try {
                executeComparison(handle, compareTaskId, sourceConnId, targetConnId);
            } catch (SQLException e) {
                throw new IllegalStateException("复检执行失败，请检查源库/目标库连接及账号权限", e);
            }
        }, id -> buildReport(id, compareTaskId));
        jdbc.update("UPDATE compare_task SET task_id = ? WHERE id = ?", taskId, compareTaskId);
        return new CreatedTask(compareTaskId, taskId);
    }

    /** 比对执行：双库连接 → 10 维度循环（进度/日志由 CompareEngine 上报）；复检任务完成后自动对账 */
    private void executeComparison(TaskHandle handle, long compareTaskId,
                                   long sourceConnId, long targetConnId) throws SQLException {
        DbConnection source = connectionService.get(sourceConnId);
        DbConnection target = connectionService.get(targetConnId);
        List<String> excluded = appProperties.getExcludedSchemas();

        try (Connection sc = openConnection(source);
             Connection tc = openConnection(target)) {
            String sourceMode = ConnectionService.queryCompatibility(sc);
            String targetMode = ConnectionService.queryCompatibility(tc);
            for (String warning : ConnectionService.buildCompatibilityWarnings(sourceMode, targetMode)) {
                handle.appendLog("警告：" + warning);
            }
            CompareEngine.DimensionReader sourceReader = new CatalogReader(sc, source.getSchema(), excluded);
            CompareEngine.DimensionReader targetReader = new CatalogReader(tc, target.getSchema(), excluded);
            compareEngine.run(handle, compareTaskId, sourceReader, targetReader);
        }
        if (handle.isCancelled()) {
            return;
        }

        Long recheckOf = jdbc.queryForObject(
                "SELECT recheck_of FROM compare_task WHERE id = ?", Long.class, compareTaskId);
        if (recheckOf != null) {
            recheckService.reconcile(recheckOf, compareTaskId);
            handle.appendLog("复检对账完成，已标记消失差异为 resolved");
        }
    }

    /** 任务 COMPLETED 后生成 HTML 报告（由 TaskService 收尾回调触发；失败不影响任务结果） */
    private void buildReport(long taskId, long compareTaskId) {
        try {
            reportBuilder.build(taskId, compareTaskId);
            taskService.appendLog(taskId, "HTML 报告已生成");
        } catch (Exception e) {
            taskService.appendLog(taskId, "HTML 报告生成失败，请查看服务端日志");
        }
    }

    private Connection openConnection(DbConnection c) throws SQLException {
        String url = ConnectionService.buildJdbcUrl(c.getHost(), c.getPort(), c.getDatabase());
        return dataSource.getConnection(url, c.getUsername(), cipher.decrypt(c.getPasswordCipher()));
    }

    private void requireConnection(long connId, String label) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM db_connection WHERE id = ?", Integer.class, connId);
        if (count == null || count == 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, label + "连接不存在: " + connId);
        }
    }

    private long insertCompareTask(long sourceConnId, long targetConnId) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, sourceConnId);
            ps.setLong(2, targetConnId);
            return ps;
        }, kh);
        return extractKey(kh, "compare_task 主键生成失败");
    }

    private long insertRecheckTask(long originalId, long sourceConnId, long targetConnId) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO compare_task (source_conn_id, target_conn_id, recheck_of) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, sourceConnId);
            ps.setLong(2, targetConnId);
            ps.setLong(3, originalId);
            return ps;
        }, kh);
        return extractKey(kh, "compare_task 主键生成失败");
    }

    private long extractKey(KeyHolder kh, String message) {
        Object raw = kh.getKeys() == null ? null : kh.getKeys().get("ID");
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
        throw new IllegalStateException(message);
    }
}
