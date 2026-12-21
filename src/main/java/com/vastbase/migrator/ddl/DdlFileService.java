package com.vastbase.migrator.ddl;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.infra.staging.StagingManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DDL 批次文件服务（技术方案 §5.2，AC-302）：
 * 生成 → ddl_item 落库 → 每批写 staging（临时名 → 全部完成后统一 commitRename，staging 铁律）；
 * 提供 DDL 列表、批次文件下载、人工替换（≤1 条非空语句校验，置 edited=true）。
 */
@Service
public class DdlFileService {

    private static final Logger log = LoggerFactory.getLogger(DdlFileService.class);

    /** 补建依赖数据来源（序列 last_value / 函数依赖 / 表依赖），生产实现查询真库 */
    public interface DependencySource {
        Map<String, Long> sequenceLastValues();

        Map<String, List<String>> functionDeps();

        Map<String, List<String>> tableDeps();

        /** 目标库视图依赖：viewKey → 被引用对象 key */
        default Map<String, List<String>> viewDeps() {
            return Map.of();
        }

        /** 目标库视图定义（含物化视图），用于依赖视图删除后的自动重建 */
        default Map<String, DependentView> targetViews() {
            return Map.of();
        }

        /** Vastbase/openGauss 包定义：schema.pkgname → CREATE PACKAGE + CREATE PACKAGE BODY 脚本 */
        default Map<String, String> packageDdls() {
            return Map.of();
        }
    }

    /** 目标库视图/物化视图定义快照 */
    public record DependentView(String viewKey, String definition, String relkind) {
    }

    private final JdbcTemplate jdbc;
    private final StagingManager staging;
    private final com.vastbase.migrator.task.TaskService taskService;
    private final DdlExecutor ddlExecutor;
    private final com.vastbase.migrator.connection.ConnectionService connectionService;
    private final com.vastbase.migrator.infra.crypto.AesGcmCipher cipher;
    private final com.vastbase.migrator.report.CompareReportBuilder reportBuilder;
    private final com.vastbase.migrator.infra.jdbc.DynamicDataSource dynamicDataSource;
    private final org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    public DdlFileService(JdbcTemplate jdbc, StagingManager staging,
                          com.vastbase.migrator.task.TaskService taskService,
                          DdlExecutor ddlExecutor,
                          com.vastbase.migrator.connection.ConnectionService connectionService,
                          com.vastbase.migrator.infra.crypto.AesGcmCipher cipher,
                          com.vastbase.migrator.report.CompareReportBuilder reportBuilder,
                          com.vastbase.migrator.infra.jdbc.DynamicDataSource dynamicDataSource,
                          org.springframework.transaction.PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.staging = staging;
        this.taskService = taskService;
        this.ddlExecutor = ddlExecutor;
        this.connectionService = connectionService;
        this.cipher = cipher;
        this.reportBuilder = reportBuilder;
        this.dynamicDataSource = dynamicDataSource;
        this.transactionTemplate = new org.springframework.transaction.support.TransactionTemplate(txManager);
    }

    /** 生产入口：DDL 执行任务（POST .../ddl/execute 由 Controller 接入） */
    public long executeAsTask(long compareTaskId) {
        return taskService.submit("DDL_EXECUTE", compareTaskId, handle -> {
            var target = readTargetConnection(compareTaskId);
            var dbTarget = new DdlExecutor.DbTarget(target.host(), target.port(), target.database(),
                    target.username(), target.password());
            try (var conn = ddlExecutor.openTargetConnection(dbTarget)) {
                String mode = com.vastbase.migrator.connection.ConnectionService.queryCompatibility(conn);
                if (mode != null && !mode.isBlank() && !"A".equalsIgnoreCase(mode.trim())) {
                    String msg = "当前仅支持 Vastbase A（Oracle）兼容模式自动补建，目标库检测为 " + mode.trim()
                            + " 模式，为保障数据与结构安全已中止执行（未执行任何 DDL），请人工处理。";
                    handle.appendLog(msg);
                    throw new BusinessException(ResultCode.INTERNAL_ERROR, msg);
                }
                handle.appendLog("目标库连接成功，开始逐条执行 DDL");
                ddlExecutor.execute(compareTaskId, conn, handle, (sql, phase) -> { });
            }
        }, id -> buildReport(id, compareTaskId));
    }

    private void buildReport(long taskId, long compareTaskId) {
        try {
            reportBuilder.build(taskId, compareTaskId);
            taskService.appendLog(taskId, "HTML 报告已生成");
        } catch (Exception e) {
            log.error("HTML 报告生成失败 taskId={}", taskId, e);
            taskService.appendLog(taskId, "HTML 报告生成失败，请查看服务端日志");
        }
    }

    /** 生产入口：DDL 生成任务（POST .../ddl/generate）——查源库 catalog 依赖后生成并写 staging */
    public long generateAsTask(long compareTaskId) {
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_item WHERE compare_task_id = ?", Integer.class, compareTaskId);
        if (existing != null && existing > 0) {
            throw new com.vastbase.migrator.common.BusinessException(
                    com.vastbase.migrator.common.ResultCode.INTERNAL_ERROR,
                    "该比对任务已生成过补建脚本，请勿重复生成（如需重新生成请先清空现有 DDL 记录）");
        }
        return taskService.submit("DDL_GENERATE", compareTaskId, handle -> {
            handle.appendLog("连接源库查询补建依赖数据");
            var source = readSourceConnection(compareTaskId);
            var target = readTargetConnInfo(compareTaskId);
            String url = com.vastbase.migrator.connection.ConnectionService.buildJdbcUrl(
                    source.host(), source.port(), source.database());
            String targetUrl = com.vastbase.migrator.connection.ConnectionService.buildJdbcUrl(
                    target.host(), target.port(), target.database());
            try (var conn = dynamicDataSource.getConnection(url, source.username(), source.password());
                 var targetConn = dynamicDataSource.getConnection(targetUrl, target.username(), target.password())) {
                String sourceMode = com.vastbase.migrator.connection.ConnectionService.queryCompatibility(conn);
                String targetMode = com.vastbase.migrator.connection.ConnectionService.queryCompatibility(targetConn);
                boolean unsupported = isUnsupportedMode(sourceMode) || isUnsupportedMode(targetMode);
                if (unsupported) {
                    String msg = "当前仅支持 Vastbase A（Oracle）兼容模式自动生成补建脚本，检测到源库="
                            + (sourceMode == null ? "未知" : sourceMode) + "、目标库="
                            + (targetMode == null ? "未知" : targetMode)
                            + "。为保障数据与结构安全已中止生成，请人工处理迁移脚本。";
                    handle.appendLog(msg);
                    throw new BusinessException(ResultCode.INTERNAL_ERROR, msg);
                }
                var dependencySource = new CatalogDependencySource(conn, source.schema(), targetConn, target.schema());
                generate(compareTaskId, dependencySource);
                int count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM ddl_item WHERE compare_task_id = ?", Integer.class, compareTaskId);
                handle.appendLog("补建脚本生成完成，共 " + count + " 条 DDL");
            }
        });
    }

    /** 单条重试：同步执行一条并返回即时结果（POST .../ddl/{ddlId}/retry） */
    public Map<String, Object> retryOne(long compareTaskId, long ddlId) {
        return taskService.runExclusive(() -> {
            List<String> statuses = jdbc.query(
                    "SELECT exec_status FROM ddl_item WHERE id = ? AND compare_task_id = ?",
                    (rs, i) -> rs.getString(1), ddlId, compareTaskId);
            if (statuses.isEmpty()) {
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "DDL 记录不存在: " + ddlId);
            }
            if (!"FAILED".equals(statuses.get(0))) {
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "仅 FAILED 状态的 DDL 条目允许重试");
            }
            var target = readTargetConnectionForItem(ddlId);
            var dbTarget = new DdlExecutor.DbTarget(target.host(), target.port(), target.database(),
                    target.username(), target.password());
            try (var conn = ddlExecutor.openTargetConnection(dbTarget)) {
                return ddlExecutor.retryOne(ddlId, conn, (sql, phase) -> { });
            } catch (java.sql.SQLException e) {
                log.warn("目标库连接异常 ddlId={}", ddlId, e);
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "目标库连接异常，请检查目标库连接配置与网络状态后重试");
            }
        });
    }

    private record ConnInfo(String host, int port, String database, String username, String password, String schema) {
    }

    private static boolean isUnsupportedMode(String mode) {
        return mode != null && !mode.isBlank() && !"A".equalsIgnoreCase(mode.trim());
    }

    private ConnInfo readSourceConnection(long compareTaskId) {
        var row = jdbc.queryForMap("""
                SELECT c.host, c.port, c.database, c.username, c.password_cipher, c.schema
                FROM compare_task ct JOIN db_connection c ON c.id = ct.source_conn_id
                WHERE ct.id = ?""", compareTaskId);
        return toConnInfo(row);
    }

    private ConnInfo readTargetConnInfo(long compareTaskId) {
        var row = jdbc.queryForMap("""
                SELECT c.host, c.port, c.database, c.username, c.password_cipher, c.schema
                FROM compare_task ct JOIN db_connection c ON c.id = ct.target_conn_id
                WHERE ct.id = ?""", compareTaskId);
        return toConnInfo(row);
    }

    private ConnInfo readTargetConnectionForItem(long ddlId) {
        var row = jdbc.queryForMap("""
                SELECT c.host, c.port, c.database, c.username, c.password_cipher, c.schema
                FROM ddl_item d JOIN compare_task ct ON ct.id = d.compare_task_id
                JOIN db_connection c ON c.id = ct.target_conn_id
                WHERE d.id = ?""", ddlId);
        return toConnInfo(row);
    }

    private ConnInfo toConnInfo(Map<String, Object> row) {
        return new ConnInfo(
                (String) row.get("host"),
                ((Number) row.get("port")).intValue(),
                (String) row.get("database"),
                (String) row.get("username"),
                cipher.decrypt((String) row.get("password_cipher")),
                (String) row.get("schema"));
    }

    private DdlExecutor.DbTarget readTargetConnection(long compareTaskId) {
        var row = jdbc.queryForMap("""
                SELECT c.host, c.port, c.database, c.username, c.password_cipher
                FROM compare_task ct JOIN db_connection c ON c.id = ct.target_conn_id
                WHERE ct.id = ?""", compareTaskId);
        return new DdlExecutor.DbTarget(
                (String) row.get("host"),
                ((Number) row.get("port")).intValue(),
                (String) row.get("database"),
                (String) row.get("username"),
                cipher.decrypt((String) row.get("password_cipher")));
    }

    /** 同步生成：差异 → DdlGenerator → staging 批次文件 → ddl_item 事务落库（失败清理 staging） */
    public void generate(long compareTaskId, DependencySource source) {
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_item WHERE compare_task_id = ?", Integer.class, compareTaskId);
        if (existing != null && existing > 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "该比对任务已生成过补建脚本，请勿重复生成（如需重新生成请先清空现有 DDL 记录）");
        }
        List<DiffRow> diffs = jdbc.query(
                "SELECT id, dimension, obj_schema, obj_name, diff_type, source_def, target_def FROM compare_diff "
                        + "WHERE compare_task_id = ? ORDER BY id",
                (rs, i) -> new DiffRow(rs.getLong("id"), rs.getString("dimension"),
                        rs.getString("obj_schema"), rs.getString("obj_name"),
                        rs.getString("diff_type"), rs.getString("source_def"), rs.getString("target_def")),
                compareTaskId);
        if (diffs.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "该比对任务没有可补建的差异");
        }

        List<DdlItem> items = new DdlGenerator().generate(compareTaskId, diffs,
                source.sequenceLastValues(), source.functionDeps(), source.tableDeps(),
                source.viewDeps(), source.targetViews(), source.packageDdls());
        if (items.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "没有可生成的 DDL（差异均为目标库多余对象，请人工处理）");
        }

        Map<Integer, StringBuilder> batchContents = new LinkedHashMap<>();
        Map<Integer, String> batchObjType = new HashMap<>();
        for (DdlItem item : items) {
            String suffix = "MANUAL".equals(item.phase()) ? "\n" : ";\n";
            batchContents.computeIfAbsent(item.batchNo(), k -> new StringBuilder())
                    .append(item.sqlText()).append(suffix);
            batchObjType.putIfAbsent(item.batchNo(), item.dimension());
        }
        Map<Integer, String> batchFileNames = new LinkedHashMap<>();
        for (Integer batch : batchContents.keySet()) {
            batchFileNames.put(batch, "batch" + batch + "_" + batchObjType.get(batch) + ".sql");
        }

        Path dir;
        try {
            dir = staging.createDir("ddl", compareTaskId);
            List<Path> temps = new ArrayList<>();
            List<String> finals = new ArrayList<>();
            try {
                for (Map.Entry<Integer, String> e : batchFileNames.entrySet()) {
                    temps.add(staging.writeTemp("ddl", compareTaskId, e.getValue(),
                            batchContents.get(e.getKey()).toString()));
                    finals.add(e.getValue());
                }
                for (int i = 0; i < temps.size(); i++) {
                    staging.commitRename(temps.get(i), finals.get(i));
                }
            } catch (IOException | RuntimeException e) {
                cleanupQuietly(dir);
                throw e;
            }
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    for (DdlItem item : items) {
                        String fullPath = dir.resolve(batchFileNames.get(item.batchNo())).toAbsolutePath().toString();
                        insertDdlItem(item, fullPath);
                    }
                });
            } catch (RuntimeException e) {
                cleanupQuietly(dir);
                throw e;
            }
        } catch (IOException e) {
            log.warn("DDL 批次文件写入 staging 失败 compareTaskId={}", compareTaskId, e);
            throw new UncheckedIOException("DDL 批次文件写入失败，请检查 staging 目录磁盘空间与写入权限", e);
        }
    }

    private void cleanupQuietly(Path dir) {
        try {
            staging.cleanup(dir);
        } catch (IOException | RuntimeException ignored) {
            // 清理失败不覆盖原始异常
        }
    }

    private long insertDdlItem(DdlItem item, String stagingPath) {
        var kh = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(con -> {
            boolean manual = "MANUAL".equals(item.phase());
            var ps = con.prepareStatement(
                    "INSERT INTO ddl_item (compare_task_id, diff_id, batch_no, phase, obj_type, sql_text, "
                            + "staging_path, remark, exec_status, exec_error) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, item.compareTaskId());
            if (item.diffId() == null) {
                ps.setNull(2, java.sql.Types.BIGINT);
            } else {
                ps.setLong(2, item.diffId());
            }
            ps.setInt(3, item.batchNo());
            ps.setString(4, item.phase());
            ps.setString(5, item.objType());
            ps.setString(6, item.sqlText());
            ps.setString(7, stagingPath);
            ps.setString(8, item.remark());
            ps.setString(9, manual ? "MANUAL" : null);
            ps.setString(10, manual ? item.remark() : null);
            return ps;
        }, kh);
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
        throw new IllegalStateException("ddl_item 主键生成失败");
    }

    /** DDL 列表 */
    public List<Map<String, Object>> list(long compareTaskId) {
        return jdbc.query(
                "SELECT id, diff_id, batch_no, phase, obj_type, sql_text, staging_path, exec_status, "
                        + "exec_error, edited, remark FROM ddl_item WHERE compare_task_id = ? ORDER BY batch_no, id",
                ITEM_ROW_MAPPER, compareTaskId);
    }

    /** ddl_item 行映射（DdlExecutor 复用） */
    static final org.springframework.jdbc.core.RowMapper<Map<String, Object>> ITEM_ROW_MAPPER = (rs, i) -> {
        Map<String, Object> m = new HashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("diffId", rs.getObject("diff_id") == null ? null : rs.getLong("diff_id"));
        m.put("batchNo", rs.getInt("batch_no"));
        m.put("phase", rs.getString("phase"));
        m.put("objType", rs.getString("obj_type"));
        m.put("sqlText", rs.getString("sql_text"));
        m.put("stagingPath", rs.getString("staging_path"));
        m.put("execStatus", rs.getString("exec_status"));
        m.put("execError", rs.getString("exec_error"));
        m.put("edited", rs.getBoolean("edited"));
        m.put("remark", rs.getString("remark"));
        return m;
    };

    /** 批次文件下载 */
    public Map<String, Object> downloadBatch(long compareTaskId, int batch) {
        String path = jdbc.queryForObject(
                "SELECT MIN(staging_path) FROM ddl_item WHERE compare_task_id = ? AND batch_no = ?",
                String.class, compareTaskId, batch);
        if (path == null) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "批次不存在或未生成文件: batch " + batch);
        }
        try {
            Map<String, Object> m = new HashMap<>();
            m.put("fileName", Path.of(path).getFileName().toString());
            m.put("content", Files.readString(Path.of(path)));
            return m;
        } catch (IOException e) {
            log.warn("批次脚本文件读取失败 compareTaskId={} batch={}", compareTaskId, batch, e);
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "批次脚本文件读取失败，请确认 staging 目录中的脚本文件是否存在");
        }
    }

    /** 人工替换内容：拆分后 ≤1 条非空语句（$$ 块内分号不拆），置 edited=true */
    public void replace(long compareTaskId, long ddlId, String newSqlText) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_item WHERE id = ? AND compare_task_id = ?",
                Integer.class, ddlId, compareTaskId);
        if (count == null || count == 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "DDL 记录不存在: " + ddlId);
        }
        int statements = countStatements(newSqlText);
        if (statements == 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "替换内容不能为空");
        }
        if (statements > 1) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "替换内容只能包含 1 条语句（多条请合并或分次替换）");
        }
        jdbc.update("UPDATE ddl_item SET sql_text = ?, edited = TRUE WHERE id = ?", newSqlText, ddlId);
    }

    /** 语句数统计：按 SQL 词法跳过单/双引号、$tag$ 美元引用与注释后再按顶层分号拆分 */
    static int countStatements(String sql) {
        if (sql == null) {
            return 0;
        }
        int statements = 0;
        boolean hasContent = false;
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i += 2;
                int depth = 1;
                while (i < n && depth > 0) {
                    if (i + 1 < n && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                        depth++;
                        i += 2;
                    } else if (i + 1 < n && sql.charAt(i) == '*' && sql.charAt(i + 1) == '/') {
                        depth--;
                        i += 2;
                    } else {
                        i++;
                    }
                }
                continue;
            }
            if (c == ';') {
                if (hasContent) {
                    statements++;
                    hasContent = false;
                }
                i++;
                continue;
            }
            hasContent = true;
            if (c == '\'' || c == '"') {
                char quote = c;
                i++;
                while (i < n) {
                    if (sql.charAt(i) == quote) {
                        if (i + 1 < n && sql.charAt(i + 1) == quote) {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                continue;
            }
            if (c == '$') {
                int tagEnd = i + 1;
                while (tagEnd < n && (Character.isLetterOrDigit(sql.charAt(tagEnd))
                        || sql.charAt(tagEnd) == '_')) {
                    tagEnd++;
                }
                if (tagEnd < n && sql.charAt(tagEnd) == '$') {
                    String tag = sql.substring(i, tagEnd + 1);
                    int close = sql.indexOf(tag, tagEnd + 1);
                    i = close >= 0 ? close + tag.length() : n;
                    continue;
                }
            }
            i++;
        }
        if (hasContent) {
            statements++;
        }
        return statements;
    }
}
