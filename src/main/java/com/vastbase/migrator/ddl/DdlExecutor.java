package com.vastbase.migrator.ddl;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.common.UserFriendlyError;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.staging.StagingManager;
import com.vastbase.migrator.task.TaskHandle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 补建执行器（技术方案 §5.3，AC-303）：按 batch_no 升序逐条执行、逐条自动提交；
 * 失败记录后继续（任务 COMPLETED 但汇总失败数）；DROP 成功 + CREATE 失败时
 * 按 compare_diff.target_def 自动重建（丢失自动恢复），恢复也失败则输出遗留清单。
 */
@Service
public class DdlExecutor {

    private static final Logger log = LoggerFactory.getLogger(DdlExecutor.class);
    private static final String DDL_FAILED_MESSAGE = "DDL 语句执行失败，请检查 SQL 语法、对象状态及账号权限";

    /** 执行前钩子（测试注入失败器；生产为 no-op） */
    public interface FailureInjector {
        void beforeExecute(String sql, String phase) throws SQLException;
    }

    private final JdbcTemplate jdbc;
    private final ConnectionService connectionService;
    private final com.vastbase.migrator.infra.jdbc.DynamicDataSource dynamicDataSource;
    private final StagingManager staging;
    private final ObjectSnapshotService snapshotService;
    private final DdlObjectSnapshotRepository snapshotRepository;

    public DdlExecutor(JdbcTemplate jdbc, ConnectionService connectionService,
                       com.vastbase.migrator.infra.jdbc.DynamicDataSource dynamicDataSource,
                       StagingManager staging, ObjectSnapshotService snapshotService,
                       DdlObjectSnapshotRepository snapshotRepository) {
        this.jdbc = jdbc;
        this.connectionService = connectionService;
        this.dynamicDataSource = dynamicDataSource;
        this.staging = staging;
        this.snapshotService = snapshotService;
        this.snapshotRepository = snapshotRepository;
    }

    /** 单条记录（读侧） */
    private record Item(long id, Long diffId, int batchNo, String phase, String objType, String sqlText,
                        String dimension, String objSchema, String objName, String targetDef) {
    }

    public List<Map<String, Object>> listAll(long compareTaskId) {
        return jdbc.query(
                "SELECT id, diff_id, batch_no, phase, obj_type, sql_text, staging_path, exec_status, "
                        + "exec_error, edited, remark FROM ddl_item WHERE compare_task_id = ? ORDER BY batch_no, id",
                DdlFileService.ITEM_ROW_MAPPER, compareTaskId);
    }

    public Map<String, Object> execute(long compareTaskId, Connection targetConn,
                                       TaskHandle handle, FailureInjector injector) {
        List<Item> items = loadPending(compareTaskId);
        int success = 0;
        int failed = 0;
        int recovered = 0;
        List<Map<String, String>> leftovers = new ArrayList<>();

        // 执行任何 DROP 前先采集目标库对象完整定义快照；采集失败则中止，一条 DDL 都不执行
        if (!handle.isCancelled()) {
            ensureSnapshots(compareTaskId, targetConn, items, handle);
        }

        for (Item item : items) {
            if (handle.isCancelled()) {
                handle.appendLog("任务已取消，停止执行剩余 DDL");
                break;
            }
            try {
                injector.beforeExecute(item.sqlText(), item.phase());
                try (Statement st = targetConn.createStatement()) {
                    st.execute(item.sqlText());
                }
                markSuccess(item.id());
                success++;
                handle.appendLog("[" + item.phase() + "] " + item.objType() + " 执行成功");
            } catch (SQLException e) {
                log.warn("DDL 执行失败 id={} phase={} sql={}", item.id(), item.phase(), item.sqlText(), e);
                String friendly = UserFriendlyError.sqlMessage(e, DDL_FAILED_MESSAGE);
                markFailed(item.id(), friendly);
                failed++;
                handle.appendLog("[" + item.phase() + "] " + item.objType() + " 执行失败: " + friendly);
            }
        }

        // 丢失自动恢复：扫描全部 ddl_item（覆盖跨执行轮次/取消后场景），DROP 成功但无 CREATE 成功时优先按快照完整恢复
        List<Item> recoveryTargets = loadRecoveryTargets(compareTaskId);
        if (!recoveryTargets.isEmpty()) {
            List<RecoveryObject> objects = new ArrayList<>();
            for (Item item : recoveryTargets) {
                if (item.diffId() == null) {
                    continue;
                }
                Optional<List<SnapshotStatement>> snap = snapshotRepository.findStatements(compareTaskId, item.diffId());
                if (snap.isPresent() && !snap.get().isEmpty()) {
                    objects.add(new RecoveryObject(item, snap.get(), true));
                } else {
                    String restoreSql = DdlGenerator.createStatementFor(item.dimension(), item.objType(), item.targetDef());
                    if (restoreSql == null || restoreSql.isBlank()) {
                        continue;
                    }
                    objects.add(new RecoveryObject(item, List.of(new SnapshotStatement(
                            stageName(item.dimension()), 1, restoreSql)), false));
                    handle.appendLog("对象 " + item.objType() + " 快照缺失，降级使用 target_def 恢复（可能缺少子对象）");
                }
            }
            RecoveryOutcome outcome = restoreObjects(compareTaskId, targetConn, objects, handle, injector);
            recovered = outcome.recovered();
            leftovers.addAll(outcome.leftovers());
        }

        handle.updateProgress("DDL 执行完成：成功 " + success + " 条，失败 " + failed
                + " 条，恢复 " + recovered + " 条，遗留 " + leftovers.size() + " 条");

        Map<String, Object> summary = new HashMap<>();
        summary.put("total", items.size());
        summary.put("success", success);
        summary.put("failed", failed);
        summary.put("recovered", recovered);
        if (!leftovers.isEmpty()) {
            summary.put("leftovers", leftovers);
        }
        return summary;
    }

    /** 单条重试：同步执行一条并返回即时结果 */
    public Map<String, Object> retryOne(long ddlId, Connection targetConn, FailureInjector injector)
            throws SQLException {
        Item item = loadOne(ddlId);
        Map<String, Object> result = new HashMap<>();
        try {
            injector.beforeExecute(item.sqlText(), item.phase());
            try (Statement st = targetConn.createStatement()) {
                st.execute(item.sqlText());
            }
            markSuccess(ddlId);
            result.put("success", Boolean.TRUE);
        } catch (SQLException e) {
            log.warn("DDL 单条重试失败 id={} phase={} sql={}", ddlId, item.phase(), item.sqlText(), e);
            String friendly = UserFriendlyError.sqlMessage(e, DDL_FAILED_MESSAGE);
            markFailed(ddlId, friendly);
            result.put("success", Boolean.FALSE);
            result.put("error", friendly);
        }
        return result;
    }

    /** 目标库连接打开（经 DynamicDataSource 走 PG 优先 + lib/ 驱动兜底，错误分类 1001/1002/1003） */
    public Connection openTargetConnection(DbTarget target) {
        // simple 查询协议：Vastbase PL/SQL 包块（含分号/多语句）在扩展协议下会被截断解析
        String url = ConnectionService.buildJdbcUrl(target.host(), target.port(), target.database())
                + "?preferQueryMode=simple";
        try {
            return dynamicDataSource.getConnection(url, target.username(), target.password());
        } catch (SQLException e) {
            int code = classify(e);
            throw new BusinessException(code, ConnectionService.failureMessageFor(code, e));
        }
    }

    public record DbTarget(String host, int port, String database, String username, String password) {
    }

    private static int classify(SQLException e) {
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        if (msg.contains("refused") || msg.contains("connect timed out") || msg.contains("timeout")
                || msg.contains("unreachable") || msg.contains("socket")) {
            return ResultCode.CONN_UNREACHABLE;
        }
        if ("28000".equals(e.getSQLState())
                || com.vastbase.migrator.infra.driver.DriverLoader.isAuthCompatibilityFailure(e)) {
            return ResultCode.CONN_AUTH_FAILED;
        }
        return ResultCode.CONN_DRIVER_INCOMPATIBLE;
    }

    private record RecoveryOutcome(int recovered, List<Map<String, String>> leftovers) {
    }

    private static final class RecoveryObject {
        private final Item item;
        private final List<SnapshotStatement> statements;
        private final boolean fromSnapshot;
        private boolean failed;
        private String error;

        private RecoveryObject(Item item, List<SnapshotStatement> statements, boolean fromSnapshot) {
            this.item = item;
            this.statements = statements;
            this.fromSnapshot = fromSnapshot;
        }
    }

    /** 执行前快照采集：覆盖本任务所有待执行 DROP 的对象；失败抛异常阻止任何 DDL 执行 */
    private void ensureSnapshots(long compareTaskId, Connection targetConn, List<Item> items, TaskHandle handle) {
        Map<Long, Item> dropByDiff = new LinkedHashMap<>();
        for (Item item : items) {
            if ("DROP".equals(item.phase()) && item.diffId() != null) {
                dropByDiff.putIfAbsent(item.diffId(), item);
            }
        }
        if (dropByDiff.isEmpty()) {
            return;
        }
        boolean supported;
        try {
            supported = snapshotService.supportsSnapshot(targetConn);
        } catch (SQLException e) {
            log.warn("识别目标库类型失败", e);
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "无法识别目标库类型，已中止 DDL 执行，请检查目标库连接后重试");
        }
        if (!supported) {
            handle.appendLog("目标库类型不支持对象定义快照，将降级使用 target_def 兜底");
            return;
        }
        List<DdlObjectSnapshotRepository.CapturedSnapshot> captured = new ArrayList<>();
        for (Map.Entry<Long, Item> e : dropByDiff.entrySet()) {
            if (snapshotRepository.exists(compareTaskId, e.getKey())) {
                continue;
            }
            Item item = e.getValue();
            try {
                List<SnapshotStatement> statements = snapshotService.capture(targetConn, item.dimension(),
                        item.objSchema(), item.objName(), item.targetDef());
                if (statements == null || statements.isEmpty()) {
                    throw new SQLException("快照语句为空");
                }
                captured.add(new DdlObjectSnapshotRepository.CapturedSnapshot(
                        e.getKey(), item.dimension(), item.objSchema(), item.objName(), statements));
            } catch (Exception ex) {
                log.warn("采集目标库对象定义快照失败 object={}", item.objType(), ex);
                throw new BusinessException(ResultCode.INTERNAL_ERROR,
                        "采集目标库对象定义快照失败，已中止 DDL 执行（对象 " + item.objType()
                                + "），请检查对象是否存在及账号权限");
            }
        }
        snapshotRepository.saveAll(compareTaskId, captured);
        if (!captured.isEmpty()) {
            handle.appendLog("已采集 " + captured.size() + " 个待 DROP 对象的完整定义快照");
        }
    }

    /** 级次恢复：按 stage 全局排序执行，每个对象/阶段失败后跳过该对象剩余语句并记录遗留 */
    private RecoveryOutcome restoreObjects(long compareTaskId, Connection targetConn,
                                           List<RecoveryObject> objects, TaskHandle handle,
                                           FailureInjector injector) {
        objects.sort(Comparator.comparingLong(o -> o.item.diffId() == null ? 0 : o.item.diffId()));
        StringBuilder script = new StringBuilder();
        for (int stage = 1; stage <= 10; stage++) {
            int rank = stage;
            for (RecoveryObject obj : objects) {
                List<SnapshotStatement> stageStmts = obj.statements.stream()
                        .filter(s -> ObjectSnapshotService.stageRank(s.stage()) == rank)
                        .sorted(Comparator.comparingInt(SnapshotStatement::seq))
                        .toList();
                for (SnapshotStatement st : stageStmts) {
                    script.append("-- stage ").append(st.stage()).append(' ').append(obj.item.objType())
                            .append(" seq ").append(st.seq()).append("\n").append(st.sql()).append(";\n");
                }
            }
        }
        if (script.length() > 0) {
            writeRecoveryFile(compareTaskId, script.toString(), handle);
        }

        for (int stage = 1; stage <= 10; stage++) {
            int rank = stage;
            for (RecoveryObject obj : objects) {
                if (obj.failed) {
                    continue;
                }
                List<SnapshotStatement> stageStmts = obj.statements.stream()
                        .filter(s -> ObjectSnapshotService.stageRank(s.stage()) == rank)
                        .sorted(Comparator.comparingInt(SnapshotStatement::seq))
                        .toList();
                if (stageStmts.isEmpty()) {
                    continue;
                }
                Savepoint sp = null;
                try {
                    if (!targetConn.getAutoCommit()) {
                        sp = targetConn.setSavepoint();
                    }
                } catch (SQLException ignored) {
                    sp = null;
                }
                boolean failedHere = false;
                for (SnapshotStatement st : stageStmts) {
                    try {
                        injector.beforeExecute(st.sql(), "CREATE");
                        try (Statement s = targetConn.createStatement()) {
                            s.execute(st.sql());
                        }
                    } catch (SQLException e) {
                        log.warn("对象恢复执行失败 object={} sql={}", obj.item.objType(), st.sql(), e);
                        failedHere = true;
                        obj.failed = true;
                        obj.error = UserFriendlyError.sqlMessage(e, "对象恢复执行失败，请检查 SQL 语法、对象状态及账号权限");
                        break;
                    }
                }
                if (sp != null) {
                    try {
                        if (failedHere) {
                            targetConn.rollback(sp);
                        } else {
                            targetConn.releaseSavepoint(sp);
                        }
                    } catch (SQLException ignored) {
                        // savepoint 为尽力而为；失败不影响已记录的结果
                    }
                }
            }
        }

        int recovered = 0;
        List<Map<String, String>> leftovers = new ArrayList<>();
        for (RecoveryObject obj : objects) {
            String sql = obj.statements.stream().map(SnapshotStatement::sql)
                    .reduce((a, b) -> a + ";\n" + b).orElse("");
            if (!obj.failed) {
                recovered++;
                if (obj.fromSnapshot) {
                    snapshotRepository.markRestore(compareTaskId, obj.item.diffId(), "RESTORED", null);
                }
                insertRecoveryRecord(compareTaskId, obj.item, sql, "SUCCESS", null);
                handle.appendLog("对象 " + obj.item.objType()
                        + (obj.fromSnapshot ? " 已由完整定义快照自动恢复" : " 已按目标库原定义自动恢复"));
            } else {
                leftovers.add(leftoverMap(obj.item, obj.error));
                if (obj.fromSnapshot) {
                    snapshotRepository.markRestore(compareTaskId, obj.item.diffId(), "RESTORE_FAILED", obj.error);
                }
                insertRecoveryRecord(compareTaskId, obj.item, sql, "FAILED", obj.error);
                handle.appendLog("对象 " + obj.item.objType() + " 自动恢复失败，请人工处理: " + obj.error);
            }
        }
        return new RecoveryOutcome(recovered, leftovers);
    }

    private static String stageName(String dimension) {
        return dimension == null ? "TABLE" : dimension;
    }

    private void writeRecoveryFile(long compareTaskId, String content, TaskHandle handle) {
        try {
            var temp = staging.writeTemp("ddl", compareTaskId, "batch_recovery.sql", content);
            staging.commitRename(temp, "batch_recovery.sql");
        } catch (IOException e) {
            log.warn("恢复脚本写入 staging 失败 compareTaskId={}", compareTaskId, e);
            handle.appendLog("恢复脚本写入 staging 失败，请检查 staging 目录权限");
        }
    }

    private void insertRecoveryRecord(long compareTaskId, Item item, String sql, String status, String error) {
        jdbc.update("INSERT INTO ddl_item (compare_task_id, diff_id, batch_no, phase, obj_type, sql_text, "
                        + "exec_status, exec_error, remark) VALUES (?, ?, 0, 'RECOVER', ?, ?, ?, ?, ?)",
                compareTaskId, item.diffId(), item.objType(), sql, status, error, "自动恢复");
    }

    private static Map<String, String> leftoverMap(Item item, String error) {
        Map<String, String> m = new HashMap<>();
        m.put("objKey", item.objType());
        m.put("def", item.targetDef());
        m.put("reason", error == null ? "" : error);
        return m;
    }

    private List<Item> loadRecoveryTargets(long compareTaskId) {
        return jdbc.query("""
                SELECT cd.id AS id, cd.id AS diff_id, 0 AS batch_no, 'RECOVER' AS phase,
                       MIN(d.obj_type) AS obj_type, '' AS sql_text,
                       cd.dimension, cd.obj_schema, cd.obj_name, cd.target_def
                FROM ddl_item d
                JOIN compare_diff cd ON cd.id = d.diff_id
                WHERE d.compare_task_id = ? AND d.phase = 'DROP' AND d.exec_status = 'SUCCESS'
                  AND cd.target_def IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM ddl_item c WHERE c.compare_task_id = d.compare_task_id
                                  AND c.diff_id = d.diff_id AND c.phase = 'CREATE' AND c.exec_status = 'SUCCESS')
                  AND NOT EXISTS (SELECT 1 FROM ddl_item r WHERE r.compare_task_id = d.compare_task_id
                                  AND r.diff_id = d.diff_id AND r.phase = 'RECOVER' AND r.exec_status = 'SUCCESS')
                GROUP BY cd.id, cd.dimension, cd.obj_schema, cd.obj_name, cd.target_def
                ORDER BY cd.id""", ITEM_MAPPER, compareTaskId);
    }

    private List<Item> loadPending(long compareTaskId) {
        return jdbc.query("""
                SELECT d.id, d.diff_id, d.batch_no, d.phase, d.obj_type, d.sql_text,
                       cd.dimension, cd.obj_schema, cd.obj_name, cd.target_def
                FROM ddl_item d
                LEFT JOIN compare_diff cd ON cd.id = d.diff_id
                WHERE d.compare_task_id = ? AND (d.exec_status IS NULL OR d.exec_status = 'PENDING')
                ORDER BY d.batch_no, d.id""", ITEM_MAPPER, compareTaskId);
    }

    private Item loadOne(long ddlId) {
        List<Item> list = jdbc.query("""
                SELECT d.id, d.diff_id, d.batch_no, d.phase, d.obj_type, d.sql_text,
                       cd.dimension, cd.obj_schema, cd.obj_name, cd.target_def
                FROM ddl_item d
                LEFT JOIN compare_diff cd ON cd.id = d.diff_id
                WHERE d.id = ?""", ITEM_MAPPER, ddlId);
        if (list.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "DDL 记录不存在: " + ddlId);
        }
        return list.get(0);
    }

    private void markSuccess(long id) {
        jdbc.update("UPDATE ddl_item SET exec_status = 'SUCCESS', exec_error = NULL WHERE id = ?", id);
    }

    private void markFailed(long id, String error) {
        jdbc.update("UPDATE ddl_item SET exec_status = 'FAILED', exec_error = ? WHERE id = ?", error, id);
    }

    private static final org.springframework.jdbc.core.RowMapper<Item> ITEM_MAPPER = (rs, i) -> new Item(
            rs.getLong("id"),
            rs.getObject("diff_id") == null ? null : rs.getLong("diff_id"),
            rs.getInt("batch_no"),
            rs.getString("phase"),
            rs.getString("obj_type"),
            rs.getString("sql_text"),
            rs.getString("dimension"),
            rs.getString("obj_schema"),
            rs.getString("obj_name"),
            rs.getString("target_def"));
}
