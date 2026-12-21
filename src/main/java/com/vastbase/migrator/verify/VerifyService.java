package com.vastbase.migrator.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.common.UserFriendlyError;
import com.vastbase.migrator.config.MigrateProperties;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.migrate.MigrationCatalog;
import com.vastbase.migrator.model.DbConnection;
import com.vastbase.migrator.report.VerifyReportBuilder;
import com.vastbase.migrator.task.TaskHandle;
import com.vastbase.migrator.task.TaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 一致性校验：并行行数比对 + 大表 checksum 抽检，完成后自动生成 MIGRATE 报告。
 */
@Service
public class VerifyService {

    private static final Logger log = LoggerFactory.getLogger(VerifyService.class);
    private static final Set<String> NUMERIC_TYPES = Set.of(
            "int2", "int4", "int8", "smallint", "integer", "bigint",
            "numeric", "decimal", "number", "float4", "float8", "real", "double precision");
    private static final Set<String> LOB_TYPES = Set.of(
            "bytea", "blob", "clob", "tinyblob", "mediumblob", "longblob", "raw", "long raw");
    private static final BigDecimal MOD = new BigDecimal("9007199254740991");

    private record Agg(long rows, String hash) {
    }

    private final JdbcTemplate jdbc;
    private final TaskService taskService;
    private final ConnectionService connectionService;
    private final MigrationCatalog catalog;
    private final MigrateProperties properties;
    private final VerifyReportBuilder reportBuilder;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public VerifyService(JdbcTemplate jdbc, TaskService taskService, ConnectionService connectionService,
                         MigrationCatalog catalog, MigrateProperties properties,
                         VerifyReportBuilder reportBuilder) {
        this.jdbc = jdbc;
        this.taskService = taskService;
        this.connectionService = connectionService;
        this.catalog = catalog;
        this.properties = properties;
        this.reportBuilder = reportBuilder;
    }

    public static class CreateRequest {
        private Long migrateTaskId;
        private List<String> checksumTables;
        private Double sampleRatio;
        private Integer shardCount;
        private Integer topN;

        public Long getMigrateTaskId() {
            return migrateTaskId;
        }

        public void setMigrateTaskId(Long migrateTaskId) {
            this.migrateTaskId = migrateTaskId;
        }

        public List<String> getChecksumTables() {
            return checksumTables;
        }

        public void setChecksumTables(List<String> checksumTables) {
            this.checksumTables = checksumTables;
        }

        public Double getSampleRatio() {
            return sampleRatio;
        }

        public void setSampleRatio(Double sampleRatio) {
            this.sampleRatio = sampleRatio;
        }

        public Integer getShardCount() {
            return shardCount;
        }

        public void setShardCount(Integer shardCount) {
            this.shardCount = shardCount;
        }

        public Integer getTopN() {
            return topN;
        }

        public void setTopN(Integer topN) {
            this.topN = topN;
        }
    }

    public Map<String, Long> create(CreateRequest req) {
        if (req.getMigrateTaskId() == null) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "migrateTaskId 不能为空");
        }
        MigrateInfo migrate = loadMigrate(req.getMigrateTaskId());
        if (!"DONE".equals(migrate.step())) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "迁移任务尚未完成，无法发起校验");
        }
        double ratio = req.getSampleRatio() == null ? properties.getDefaultSampleRatio() : req.getSampleRatio();
        if (ratio <= 0 || ratio > 1.0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "抽样比例必须在 0~1 之间（不含 0）");
        }
        int shardCount = req.getShardCount() == null ? properties.getDefaultShardCount() : req.getShardCount();
        if (shardCount < 1 || shardCount > 64) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "分片数必须在 1~64 之间");
        }
        int topN = req.getTopN() == null ? properties.getDefaultTopN() : req.getTopN();
        if (topN < 1) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "topN 必须大于 0");
        }
        List<String> checksumTables = new ArrayList<>();
        if (req.getChecksumTables() != null) {
            for (String t : req.getChecksumTables()) {
                if (t != null && !t.isBlank()) {
                    checksumTables.add(t.trim());
                }
            }
        }
        String scopeJson;
        try {
            Map<String, Object> scope = new LinkedHashMap<>();
            scope.put("checksumTables", checksumTables);
            scope.put("sampleRatio", ratio);
            scope.put("shardCount", shardCount);
            scope.put("topN", topN);
            scopeJson = objectMapper.writeValueAsString(scope);
        } catch (Exception e) {
            throw new IllegalStateException("校验范围序列化失败", e);
        }

        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO verify_task (migrate_task_id, scope) VALUES (?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, migrate.id());
            ps.setString(2, scopeJson);
            return ps;
        }, kh);
        long verifyTaskId = extractKey(kh);
        long taskId;
        try {
            taskId = taskService.submit("VERIFY", verifyTaskId,
                    handle -> execute(handle, verifyTaskId),
                    id -> buildReport(id, verifyTaskId));
        } catch (RuntimeException e) {
            // 调度器忙时提交失败：清理已插入的 verify_task，避免留下无关联任务的孤儿记录
            jdbc.update("DELETE FROM verify_task WHERE id = ?", verifyTaskId);
            throw e;
        }
        jdbc.update("UPDATE verify_task SET task_id = ? WHERE id = ?", taskId, verifyTaskId);
        Map<String, Long> result = new LinkedHashMap<>();
        result.put("verifyTaskId", verifyTaskId);
        result.put("taskId", taskId);
        return result;
    }

    private void execute(TaskHandle handle, long verifyTaskId) {
        VerifyInfo info = loadVerify(verifyTaskId);
        MigrateInfo migrate = loadMigrate(info.migrateTaskId());
        DbConnection source = connectionService.get(migrate.sourceConnId());
        DbConnection target = connectionService.get(migrate.targetConnId());
        VerifyScope scope = parseScope(info.scope());
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM migrate_table_progress WHERE migrate_task_id = ? ORDER BY table_name",
                String.class, migrate.id());
        if (tables.isEmpty()) {
            throw new IllegalStateException("迁移任务没有表级记录，无法校验");
        }
        jdbc.update("DELETE FROM verify_result WHERE verify_task_id = ?", verifyTaskId);

        // 1. 并行行数比对
        handle.updateProgress("行数比对 0/" + tables.size());
        List<TableCount> counts = runRowCounts(handle, source, target, migrate.schemaName(), tables);
        if (handle.isCancelled()) {
            return;
        }
        for (TableCount c : counts) {
            jdbc.update("INSERT INTO verify_result (verify_task_id, table_name, source_rows, target_rows, "
                            + "status, detail) VALUES (?, ?, ?, ?, ?, ?)",
                    verifyTaskId, c.tableName(), c.sourceRows(), c.targetRows(), c.status(), c.detail());
        }
        handle.appendLog("行数比对完成，共 " + counts.size() + " 张表");

        // 2. checksum 抽检
        List<String> checksumTables = selectChecksumTables(scope, migrate.id(), tables);
        if (!checksumTables.isEmpty()) {
            int idx = 0;
            for (String table : checksumTables) {
                if (handle.isCancelled()) {
                    return;
                }
                idx++;
                handle.updateProgress("checksum 抽检 " + idx + "/" + checksumTables.size());
                checksumOne(handle, verifyTaskId, source, target, migrate.schemaName(), table, scope);
            }
        } else {
            handle.appendLog("未选择 checksum 抽检表");
        }
        handle.updateProgress("DONE");
        handle.appendLog("一致性校验完成");
    }

    private List<TableCount> runRowCounts(TaskHandle handle, DbConnection source, DbConnection target,
                                          String schema, List<String> tables) {
        int parallelism = Math.max(1, properties.getVerifyParallelism());
        ExecutorService pool = Executors.newFixedThreadPool(parallelism);
        List<Future<TableCount>> futures = new ArrayList<>();
        try {
            for (String table : tables) {
                futures.add(pool.submit(() -> countTable(source, target, schema, table)));
            }
            List<TableCount> results = new ArrayList<>();
            int done = 0;
            for (Future<TableCount> f : futures) {
                TableCount tc;
                try {
                    tc = f.get();
                } catch (Exception e) {
                    tc = new TableCount("unknown", null, null, "ERROR",
                            "行数比对异常：" + UserFriendlyError.sqlMessage(e, "请检查数据库连接与表访问权限后重试"));
                }
                results.add(tc);
                done++;
                handle.updateProgress("行数比对 " + done + "/" + tables.size());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private TableCount countTable(DbConnection source, DbConnection target, String schema, String table) {
        Long sourceRows = null;
        Long targetRows = null;
        try (Connection sc = catalog.open(source);
             Connection tc = catalog.open(target)) {
            sourceRows = catalog.rowCount(sc, schema, table);
            targetRows = catalog.rowCount(tc, schema, table);
            if (sourceRows.equals(targetRows)) {
                return new TableCount(table, sourceRows, targetRows, "MATCH", null);
            }
            long diff = targetRows - sourceRows;
            return new TableCount(table, sourceRows, targetRows, "ROW_MISMATCH",
                    "源库 " + sourceRows + " 行，目标库 " + targetRows + " 行，差值 " + diff);
        } catch (Exception e) {
            log.warn("行数比对失败 table={}", table, e);
            return new TableCount(table, sourceRows, targetRows, "ERROR",
                    "校验异常：" + UserFriendlyError.sqlMessage(e, "请检查数据库连接、表是否存在及访问权限"));
        }
    }

    private void checksumOne(TaskHandle handle, long verifyTaskId, DbConnection source, DbConnection target,
                             String schema, String table, VerifyScope scope) {
        Map<String, Object> existing = loadVerifyResult(verifyTaskId, table);
        if (existing == null) {
            return;
        }
        if ("ERROR".equals(existing.get("status"))) {
            return;
        }
        try (Connection sc = catalog.open(source);
             Connection tc = catalog.open(target)) {
            List<MigrationCatalog.ColumnInfo> cols = catalog.columns(sc, schema, table);
            List<MigrationCatalog.ColumnInfo> hashCols = new ArrayList<>();
            for (MigrationCatalog.ColumnInfo c : cols) {
                if (!LOB_TYPES.contains(c.typeName().toLowerCase(Locale.ROOT))) {
                    hashCols.add(c);
                }
            }
            if (hashCols.isEmpty()) {
                hashCols = cols;
            }
            if (hashCols.isEmpty()) {
                appendDetail(verifyTaskId, table, "表无可用列，跳过 checksum");
                return;
            }
            List<String> pkCols = catalog.primaryKeyColumns(sc, schema, table);
            if (pkCols.isEmpty()) {
                appendDetail(verifyTaskId, table, "无主键，未参与 checksum");
                return;
            }
            String tableRef = MigrationCatalog.qualified(schema, table);
            String hashExpr = buildHashExpr(cols, hashCols);

            boolean numericSingle = pkCols.size() == 1 && isNumericType(cols, pkCols.get(0));
            String checksumSource;
            String checksumTarget;
            String checksumMode;
            long checksumSampled = 0;
            long checksumTotal = 0;
            Long checksumDiff = null;
            String mismatchDetail = null;

            if (numericSingle) {
                checksumMode = "SHARD";
                String pk = MigrationCatalog.quoteIdent(pkCols.get(0));
                // 范围取源/目标并集，避免目标库落在源库 MIN/MAX 之外的多余行逃逸分片聚合
                BigDecimal[] range = unionRange(minMax(sc, tableRef, pk), minMax(tc, tableRef, pk));
                int shards = Math.max(1, scope.shardCount());
                if (range == null) {
                    checksumSource = aggregate(sc, tableRef, hashExpr, null).hash();
                    checksumTarget = aggregate(tc, tableRef, hashExpr, null).hash();
                    checksumDiff = checksumSource.equals(checksumTarget) ? 0L : 1L;
                    if (!checksumSource.equals(checksumTarget)) {
                        mismatchDetail = "整表聚合不一致：源=" + checksumSource + "，目标=" + checksumTarget;
                    }
                } else {
                    BigDecimal min = range[0];
                    BigDecimal max = range[1];
                    BigDecimal span = max.subtract(min).add(BigDecimal.ONE);
                    BigDecimal step = span.divide(BigDecimal.valueOf(shards), 0, RoundingMode.CEILING);
                    if (step.compareTo(BigDecimal.ONE) < 0) {
                        step = BigDecimal.ONE;
                    }
                    List<ShardRange> allShards = new ArrayList<>();
                    for (int i = 0; i < shards; i++) {
                        BigDecimal lo = min.add(step.multiply(BigDecimal.valueOf(i)));
                        if (lo.compareTo(max) > 0) {
                            break;
                        }
                        BigDecimal hi = min.add(step.multiply(BigDecimal.valueOf(i + 1))).subtract(BigDecimal.ONE);
                        if (hi.compareTo(max) > 0) {
                            hi = max;
                        }
                        allShards.add(new ShardRange(i, lo, hi));
                    }
                    List<ShardRange> chosen = pickShards(allShards, scope.sampleRatio());
                    List<String> srcHashes = new ArrayList<>();
                    List<String> tgtHashes = new ArrayList<>();
                    int diffShards = 0;
                    for (ShardRange sh : chosen) {
                        String sr = aggregateShard(sc, tableRef, hashExpr, pk, sh.lo(), sh.hi()).hash();
                        String tg = aggregateShard(tc, tableRef, hashExpr, pk, sh.lo(), sh.hi()).hash();
                        srcHashes.add(sr);
                        tgtHashes.add(tg);
                        if (!sr.equals(tg)) {
                            diffShards++;
                            if (mismatchDetail == null) {
                                mismatchDetail = "首个不一致分片 #" + sh.index() + " 主键范围 [" + sh.lo().toPlainString()
                                        + ", " + sh.hi().toPlainString() + "]：源=" + sr + "，目标=" + tg;
                            }
                        }
                    }
                    checksumSampled = chosen.size();
                    checksumTotal = allShards.size();
                    checksumDiff = (long) diffShards;
                    checksumSource = md5(String.join(",", srcHashes));
                    checksumTarget = md5(String.join(",", tgtHashes));
                }
                handle.appendLog("checksum " + table + "（主键分片）完成");
            } else {
                checksumMode = "ROW";
                StringBuilder pkConcat = new StringBuilder();
                for (int i = 0; i < pkCols.size(); i++) {
                    if (i > 0) {
                        pkConcat.append(", ");
                    }
                    pkConcat.append(MigrationCatalog.quoteIdent(pkCols.get(i))).append("::text");
                }
                String pkExpr = "concat_ws('|', " + pkConcat + ")";
                String pred = null;
                if (scope.sampleRatio() < 1.0) {
                    int n = Math.max(1, (int) Math.round(1.0 / scope.sampleRatio()));
                    pred = "(hashtext(" + pkExpr + ") % " + n + ") = 0";
                }
                Agg srcAgg = aggregate(sc, tableRef, hashExpr, pred);
                Agg tgtAgg = aggregate(tc, tableRef, hashExpr, pred);
                checksumSource = srcAgg.hash();
                checksumTarget = tgtAgg.hash();
                checksumSampled = srcAgg.rows();
                checksumTotal = srcAgg.rows();
                checksumDiff = checksumSource.equals(checksumTarget) ? 0L : null;
                if (!checksumSource.equals(checksumTarget)) {
                    // 整表聚合不一致时按 PK 分桶定位到差异行数（仅不一致时执行）
                    checksumDiff = countRowDiffs(sc, tc, tableRef, pkExpr, hashExpr, pred, checksumSampled);
                    mismatchDetail = "整表聚合不一致" + (pred == null ? "" : "（行级采样 1/" +
                            Math.max(1, (int) Math.round(1.0 / scope.sampleRatio())) + "）") +
                            (checksumDiff != null ? "，差异 " + checksumDiff + " 行" : "") +
                            "：源=" + checksumSource + "，目标=" + checksumTarget;
                }
                handle.appendLog("checksum " + table + "（整表聚合）完成");
            }
            updateChecksum(verifyTaskId, table, checksumSource, checksumTarget, checksumMode,
                    checksumSampled, checksumTotal, checksumDiff, mismatchDetail);
        } catch (Exception e) {
            log.warn("checksum 校验失败 table={}", table, e);
            String failure = "checksum 校验失败：" + UserFriendlyError.sqlMessage(e, "请检查表结构、主键及数据库访问权限");
            jdbc.update("UPDATE verify_result SET status = CASE WHEN status = 'MATCH' THEN 'ERROR' ELSE status END, "
                            + "detail = CASE WHEN detail IS NULL OR detail = '' THEN ? ELSE detail || '；' || ? END "
                            + "WHERE verify_task_id = ? AND table_name = ?",
                    failure, failure, verifyTaskId, table);
        }
    }

    private String buildHashExpr(List<MigrationCatalog.ColumnInfo> allCols,
                                 List<MigrationCatalog.ColumnInfo> hashCols) {
        StringBuilder sb = new StringBuilder("md5(concat_ws('|'");
        for (MigrationCatalog.ColumnInfo c : hashCols) {
            sb.append(", ").append(MigrationCatalog.quoteIdent(c.name())).append("::text");
        }
        sb.append("))");
        return sb.toString();
    }

    private boolean isNumericType(List<MigrationCatalog.ColumnInfo> cols, String column) {
        for (MigrationCatalog.ColumnInfo c : cols) {
            if (c.name().equalsIgnoreCase(column)) {
                return NUMERIC_TYPES.contains(c.typeName().toLowerCase(Locale.ROOT));
            }
        }
        return false;
    }

    private BigDecimal[] minMax(Connection conn, String tableRef, String pk) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT MIN(" + pk + "), MAX(" + pk + ") FROM " + tableRef)) {
            if (rs.next()) {
                BigDecimal min = rs.getBigDecimal(1);
                BigDecimal max = rs.getBigDecimal(2);
                if (min == null || max == null) {
                    return null;
                }
                return new BigDecimal[]{min, max};
            }
        }
        return null;
    }

    /** 合并源/目标两侧的主键值域：任一侧为空返回另一侧，两侧都有取并集 [min, max] */
    static BigDecimal[] unionRange(BigDecimal[] a, BigDecimal[] b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return new BigDecimal[]{a[0].min(b[0]), a[1].max(b[1])};
    }

    static List<Integer> pickShardIndexes(int total, double ratio) {
        if (ratio >= 1.0) {
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < total; i++) {
                all.add(i);
            }
            return all;
        }
        int count = Math.max(1, (int) Math.ceil(total * ratio));
        count = Math.min(count, total);
        List<Integer> chosen = new ArrayList<>(count);
        for (int j = 0; j < count; j++) {
            int idx = (int) Math.floor((double) j * total / count);
            chosen.add(Math.min(idx, total - 1));
        }
        return chosen;
    }

    private List<ShardRange> pickShards(List<ShardRange> all, double ratio) {
        List<Integer> indexes = pickShardIndexes(all.size(), ratio);
        List<ShardRange> chosen = new ArrayList<>(indexes.size());
        for (Integer idx : indexes) {
            if (idx >= 0 && idx < all.size()) {
                chosen.add(all.get(idx));
            }
        }
        return chosen;
    }

    private Long countRowDiffs(Connection sc, Connection tc, String tableRef, String pkExpr,
                               String hashExpr, String predicate, long sampledRows) {
        try {
            int buckets = (int) Math.max(1, Math.min(64, (sampledRows + 100000 - 1) / 100000));
            long diffs = 0;
            for (int b = 0; b < buckets; b++) {
                StringBuilder where = new StringBuilder();
                if (predicate != null) {
                    where.append("(").append(predicate).append(")");
                }
                if (buckets > 1) {
                    if (where.length() > 0) {
                        where.append(" AND ");
                    }
                    where.append("(abs(hashtext(").append(pkExpr).append(")) % ").append(buckets)
                            .append(") = ").append(b);
                }
                String sql = "SELECT " + pkExpr + ", " + hashExpr + " FROM " + tableRef
                        + (where.length() == 0 ? "" : " WHERE " + where);
                Map<String, String> src = new HashMap<>();
                try (Statement st = sc.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                    while (rs.next()) {
                        src.put(rs.getString(1), rs.getString(2));
                    }
                }
                try (Statement st = tc.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                    while (rs.next()) {
                        String key = rs.getString(1);
                        String srcHash = src.remove(key);
                        if (srcHash == null || !srcHash.equals(rs.getString(2))) {
                            diffs++;
                        }
                    }
                }
                diffs += src.size();
            }
            return diffs;
        } catch (Exception e) {
            log.warn("定位差异行数失败 table={}", tableRef, e);
            return null;
        }
    }

    private Agg aggregate(Connection conn, String tableRef, String hashExpr, String predicate) throws SQLException {
        String sql = "SELECT COUNT(*), COALESCE(to_hex((sum(('x' || substr(" + hashExpr
                + ", 1, 8))::bit(32)::bigint) % " + MOD.toPlainString() + ")::bigint), '0') FROM " + tableRef
                + (predicate == null ? "" : " WHERE " + predicate);
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? new Agg(rs.getLong(1), rs.getString(2)) : new Agg(0, "0");
        }
    }

    private Agg aggregateShard(Connection conn, String tableRef, String hashExpr, String pk,
                               BigDecimal lo, BigDecimal hi) throws SQLException {
        String sql = "SELECT COUNT(*), COALESCE(to_hex((sum(('x' || substr(" + hashExpr
                + ", 1, 8))::bit(32)::bigint) % " + MOD.toPlainString() + ")::bigint), '0') FROM " + tableRef
                + " WHERE " + pk + " >= ? AND " + pk + " <= ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBigDecimal(1, lo);
            ps.setBigDecimal(2, hi);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Agg(rs.getLong(1), rs.getString(2)) : new Agg(0, "0");
            }
        }
    }

    private void updateChecksum(long verifyTaskId, String table, String source, String target,
                                String mode, long sampled, long total, Long diff, String mismatchDetail) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status, detail FROM verify_result WHERE verify_task_id = ? AND table_name = ?",
                verifyTaskId, table);
        if (rows.isEmpty()) {
            return;
        }
        String status = String.valueOf(rows.get(0).get("status"));
        String detail = rows.get(0).get("detail") == null ? null : String.valueOf(rows.get(0).get("detail"));
        if (mismatchDetail != null) {
            if ("MATCH".equals(status)) {
                status = "CHECKSUM_MISMATCH";
            }
            detail = detail == null || detail.isBlank() ? mismatchDetail : detail + "；" + mismatchDetail;
        }
        jdbc.update("UPDATE verify_result SET checksum_source = ?, checksum_target = ?, checksum_mode = ?, "
                + "checksum_sampled = ?, checksum_total = ?, checksum_diff = ?, status = ?, detail = ? "
                + "WHERE verify_task_id = ? AND table_name = ?",
                source, target, mode, sampled, total, diff, status, detail, verifyTaskId, table);
    }

    private void appendDetail(long verifyTaskId, String table, String text) {
        List<String> details = jdbc.queryForList(
                "SELECT detail FROM verify_result WHERE verify_task_id = ? AND table_name = ?",
                String.class, verifyTaskId, table);
        String existing = details.isEmpty() ? null : details.get(0);
        String merged = existing == null || existing.isBlank() ? text : existing + "；" + text;
        jdbc.update("UPDATE verify_result SET detail = ? WHERE verify_task_id = ? AND table_name = ?",
                merged, verifyTaskId, table);
    }

    private Map<String, Object> loadVerifyResult(long verifyTaskId, String table) {
        List<Map<String, Object>> list = jdbc.query(
                "SELECT * FROM verify_result WHERE verify_task_id = ? AND table_name = ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("status", rs.getString("status"));
                    m.put("detail", rs.getString("detail"));
                    return m;
                }, verifyTaskId, table);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<String> selectChecksumTables(VerifyScope scope, long migrateTaskId, List<String> tables) {
        if (scope.checksumTables() != null && !scope.checksumTables().isEmpty()) {
            List<String> chosen = new ArrayList<>();
            for (String t : scope.checksumTables()) {
                for (String available : tables) {
                    if (available.equalsIgnoreCase(t)) {
                        chosen.add(available);
                        break;
                    }
                }
            }
            return chosen;
        }
        List<String> bySize = jdbc.query(
                "SELECT table_name FROM migrate_table_progress WHERE migrate_task_id = ? "
                        + "ORDER BY COALESCE(source_size_bytes, 0) DESC, table_name", (rs, i) -> rs.getString(1),
                migrateTaskId);
        int topN = Math.min(scope.topN(), bySize.size());
        return new ArrayList<>(bySize.subList(0, Math.max(0, topN)));
    }

    private VerifyScope parseScope(String json) {
        List<String> tables = new ArrayList<>();
        double ratio = properties.getDefaultSampleRatio();
        int shards = properties.getDefaultShardCount();
        int topN = properties.getDefaultTopN();
        if (json != null && !json.isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(json);
                JsonNode arr = root.path("checksumTables");
                if (arr.isArray()) {
                    arr.forEach(n -> {
                        if (!n.asText().isBlank()) {
                            tables.add(n.asText());
                        }
                    });
                }
                ratio = root.path("sampleRatio").asDouble(ratio);
                shards = root.path("shardCount").asInt(shards);
                topN = root.path("topN").asInt(topN);
            } catch (Exception ignored) {
                // 非法 JSON 使用默认值
            }
        }
        return new VerifyScope(tables, ratio, shards, topN);
    }

    private void buildReport(long taskId, long verifyTaskId) {
        try {
            reportBuilder.build(taskId, verifyTaskId);
            taskService.appendLog(taskId, "HTML 迁移校验报告已生成");
        } catch (Exception e) {
            log.error("HTML 迁移校验报告生成失败 taskId={}", taskId, e);
            taskService.appendLog(taskId, "HTML 迁移校验报告生成失败，请查看服务端日志");
        }
    }

    public List<Map<String, Object>> listTasks(Long migrateTaskId) {
        StringBuilder sql = new StringBuilder(
                "SELECT vt.id, vt.migrate_task_id, vt.task_id, vt.scope, vt.created_at, "
                        + "t.status AS task_status, t.error AS task_error "
                        + "FROM verify_task vt LEFT JOIN task t ON t.id = vt.task_id WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (migrateTaskId != null) {
            sql.append(" AND vt.migrate_task_id = ?");
            params.add(migrateTaskId);
        }
        sql.append(" ORDER BY vt.id DESC");
        return jdbc.query(sql.toString(), (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("migrateTaskId", rs.getLong("migrate_task_id"));
            m.put("taskId", rs.getObject("task_id") == null ? null : rs.getLong("task_id"));
            m.put("scope", rs.getString("scope"));
            m.put("createdAt", toLocal(rs.getTimestamp("created_at")));
            m.put("status", rs.getString("task_status"));
            m.put("taskStatus", rs.getString("task_status"));
            m.put("error", rs.getString("task_error"));
            return m;
        }, params.toArray());
    }

    public Map<String, Object> result(long verifyTaskId, int page, int size, String statusFilter) {
        VerifyInfo info = loadVerify(verifyTaskId);
        StringBuilder where = new StringBuilder(" WHERE verify_task_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(verifyTaskId);
        if (statusFilter != null && !statusFilter.isBlank()) {
            where.append(" AND status = ?");
            params.add(statusFilter);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM verify_result" + where,
                Integer.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(size);
        pageParams.add(Math.max(0, page - 1) * size);
        List<Map<String, Object>> records = jdbc.query(
                "SELECT * FROM verify_result" + where + " ORDER BY table_name LIMIT ? OFFSET ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("tableName", rs.getString("table_name"));
                    m.put("sourceRows", rs.getObject("source_rows") == null ? null : rs.getLong("source_rows"));
                    m.put("targetRows", rs.getObject("target_rows") == null ? null : rs.getLong("target_rows"));
                    m.put("status", rs.getString("status"));
                    m.put("checksumSource", rs.getString("checksum_source"));
                    m.put("checksumTarget", rs.getString("checksum_target"));
                    m.put("checksumMode", rs.getString("checksum_mode"));
                    m.put("checksumSampled", rs.getObject("checksum_sampled") == null ? null : rs.getLong("checksum_sampled"));
                    m.put("checksumTotal", rs.getObject("checksum_total") == null ? null : rs.getLong("checksum_total"));
                    m.put("checksumDiff", rs.getObject("checksum_diff") == null ? null : rs.getLong("checksum_diff"));
                    m.put("detail", rs.getString("detail"));
                    return m;
                }, pageParams.toArray());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("verifyTaskId", verifyTaskId);
        result.put("migrateTaskId", info.migrateTaskId());
        result.put("taskId", info.taskId());
        result.put("status", info.taskId() == null ? null : currentTaskStatus(info.taskId()));
        result.put("scope", info.scope());
        result.put("total", total);
        result.put("page", page);
        result.put("size", size);
        result.put("records", records);
        return result;
    }

    private String currentTaskStatus(long taskId) {
        try {
            return taskService.getTask(taskId).getStatus();
        } catch (Exception e) {
            return null;
        }
    }

    private VerifyInfo loadVerify(long verifyTaskId) {
        List<VerifyInfo> list = jdbc.query("SELECT * FROM verify_task WHERE id = ?",
                (rs, i) -> new VerifyInfo(rs.getLong("id"), rs.getLong("migrate_task_id"),
                        rs.getObject("task_id") == null ? null : rs.getLong("task_id"),
                        rs.getString("scope")), verifyTaskId);
        if (list.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "校验任务不存在: " + verifyTaskId);
        }
        return list.get(0);
    }

    private MigrateInfo loadMigrate(long migrateTaskId) {
        List<MigrateInfo> list = jdbc.query("SELECT * FROM migrate_task WHERE id = ?",
                (rs, i) -> new MigrateInfo(rs.getLong("id"), rs.getLong("source_conn_id"),
                        rs.getLong("target_conn_id"), rs.getString("schema_name"), rs.getString("step"),
                        rs.getInt("parallelism"), rs.getObject("dump_size_bytes") == null ? null : rs.getLong("dump_size_bytes"),
                        rs.getTimestamp("dump_started_at"), rs.getTimestamp("dump_finished_at"),
                        rs.getTimestamp("restore_started_at"), rs.getTimestamp("restore_finished_at")),
                migrateTaskId);
        if (list.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "迁移任务不存在: " + migrateTaskId);
        }
        return list.get(0);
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
        throw new IllegalStateException("verify_task 主键生成失败");
    }

    private static String md5(String text) throws Exception {
        var md = java.security.MessageDigest.getInstance("MD5");
        byte[] digest = md.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static java.time.LocalDateTime toLocal(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    private record MigrateInfo(long id, long sourceConnId, long targetConnId, String schemaName,
                               String step, int parallelism, Long dumpSizeBytes,
                               Timestamp dumpStartedAt, Timestamp dumpFinishedAt,
                               Timestamp restoreStartedAt, Timestamp restoreFinishedAt) {
    }

    private record VerifyInfo(long id, long migrateTaskId, Long taskId, String scope) {
    }

    private record VerifyScope(List<String> checksumTables, double sampleRatio, int shardCount, int topN) {
    }

    private record TableCount(String tableName, Long sourceRows, Long targetRows, String status, String detail) {
    }

    private record ShardRange(int index, BigDecimal lo, BigDecimal hi) {
    }
}
