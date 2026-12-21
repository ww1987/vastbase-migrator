package com.vastbase.migrator.report;

import com.vastbase.migrator.migrate.PrecheckService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 迁移校验 HTML 报告组装（AC-504）：任务概要 → 表级进度 → 行数比对 → checksum → 不一致清单 → 遗留问题与边界说明。
 */
@Service
public class VerifyReportBuilder {

    private final JdbcTemplate jdbc;
    private final ReportGenerator reportGenerator;

    public VerifyReportBuilder(JdbcTemplate jdbc, ReportGenerator reportGenerator) {
        this.jdbc = jdbc;
        this.reportGenerator = reportGenerator;
    }

    public ReportFile build(long taskId, long verifyTaskId) throws IOException {
        long migrateTaskId = jdbc.queryForObject(
                "SELECT migrate_task_id FROM verify_task WHERE id = ?", Long.class, verifyTaskId);
        List<ReportSection> sections = new ArrayList<>();
        sections.add(summarySection(taskId, verifyTaskId, migrateTaskId));
        sections.add(tableProgressSection(migrateTaskId));
        sections.add(rowCountSection(verifyTaskId));
        sections.add(checksumSection(verifyTaskId));
        sections.add(diffSection(verifyTaskId));
        sections.add(leftoverAndBoundarySection(verifyTaskId, migrateTaskId));
        return reportGenerator.generate("MIGRATE", taskId,
                "数据迁移校验报告（校验任务 " + verifyTaskId + "）", sections);
    }

    private ReportSection summarySection(long taskId, long verifyTaskId, long migrateTaskId) {
        Map<String, Object> t = jdbc.queryForMap(
                "SELECT status, started_at, finished_at, error FROM task WHERE id = ?", taskId);
        Map<String, Object> m = jdbc.queryForMap("SELECT * FROM migrate_task WHERE id = ?", migrateTaskId);
        StringBuilder sb = new StringBuilder("<table>");
        row(sb, "迁移任务 ID", String.valueOf(migrateTaskId));
        row(sb, "校验任务 ID", String.valueOf(verifyTaskId));
        row(sb, "schema", str(m.get("schema_name")));
        row(sb, "并行度", str(m.get("parallelism")));
        row(sb, "覆盖模式", Boolean.TRUE.equals(m.get("clean_before_restore")) ? "是（清空目标表后导入）" : "否");
        row(sb, "dump 耗时", duration(m.get("dump_started_at"), m.get("dump_finished_at")));
        row(sb, "restore 耗时", duration(m.get("restore_started_at"), m.get("restore_finished_at")));
        Object size = m.get("dump_size_bytes");
        row(sb, "dump 产物大小", size instanceof Number n ? PrecheckService.humanSize(n.longValue()) : "-");
        row(sb, "校验任务状态", str(t.get("status")));
        row(sb, "校验开始时间", formatTime(t.get("started_at")));
        row(sb, "校验结束时间", formatTime(t.get("finished_at")));
        if (t.get("error") != null) {
            row(sb, "错误", str(t.get("error")));
        }
        sb.append("</table>");
        return new ReportSection("任务概要", sb.toString());
    }

    private ReportSection tableProgressSection(long migrateTaskId) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM migrate_table_progress WHERE migrate_task_id = ? ORDER BY table_name",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("tableName", rs.getString("table_name"));
                    m.put("sourceRows", rs.getObject("source_rows"));
                    m.put("sourceSize", rs.getObject("source_size_bytes"));
                    m.put("dumpStatus", rs.getString("dump_status"));
                    m.put("restoreStatus", rs.getString("restore_status"));
                    m.put("error", rs.getString("error"));
                    return m;
                }, migrateTaskId);
        StringBuilder sb = new StringBuilder("<table><tr><th>表名</th><th>源库行数</th><th>估算大小</th>"
                + "<th>dump 状态</th><th>restore 状态</th><th>错误</th></tr>");
        for (Map<String, Object> r : rows) {
            sb.append("<tr><td>").append(esc(r.get("tableName"))).append("</td><td>")
                    .append(esc(r.get("sourceRows"))).append("</td><td>")
                    .append(r.get("sourceSize") instanceof Number n ? PrecheckService.humanSize(n.longValue()) : "-")
                    .append("</td><td>").append(esc(r.get("dumpStatus"))).append("</td><td>")
                    .append(esc(r.get("restoreStatus"))).append("</td><td>")
                    .append(esc(r.get("error"))).append("</td></tr>");
        }
        if (rows.isEmpty()) {
            sb.append("<tr><td colspan=\"6\">无表级记录</td></tr>");
        }
        sb.append("</table>");
        return new ReportSection("表级进度汇总", sb.toString());
    }

    private ReportSection rowCountSection(long verifyTaskId) {
        List<Map<String, Object>> rows = loadResults(verifyTaskId);
        StringBuilder sb = new StringBuilder("<table><tr><th>表名</th><th>源库行数</th><th>目标库行数</th>"
                + "<th>状态</th><th>明细</th></tr>");
        for (Map<String, Object> r : rows) {
            sb.append("<tr><td>").append(esc(r.get("tableName"))).append("</td><td>")
                    .append(esc(r.get("sourceRows"))).append("</td><td>").append(esc(r.get("targetRows")))
                    .append("</td><td>").append(esc(r.get("status"))).append("</td><td>")
                    .append(esc(truncate(r.get("detail"), 500))).append("</td></tr>");
        }
        if (rows.isEmpty()) {
            sb.append("<tr><td colspan=\"5\">无结果</td></tr>");
        }
        sb.append("</table>");
        return new ReportSection("行数比对结果", sb.toString());
    }

    private ReportSection checksumSection(long verifyTaskId) {
        List<Map<String, Object>> rows = loadResults(verifyTaskId);
        StringBuilder sb = new StringBuilder("<table><tr><th>表名</th><th>校验结论</th>"
                + "<th>采样 / 差异</th><th>说明</th></tr>");
        boolean any = false;
        for (Map<String, Object> r : rows) {
            boolean hasChecksum = r.get("checksumSource") != null || r.get("checksumTarget") != null;
            String detail = str(r.get("detail"));
            boolean note = detail.contains("checksum") || detail.contains("无主键");
            if (!hasChecksum && !note) {
                continue;
            }
            any = true;
            sb.append("<tr><td>").append(esc(r.get("tableName"))).append("</td><td>")
                    .append(checksumConclusion(r)).append("</td><td>")
                    .append(esc(checksumSummary(r))).append("</td><td>")
                    .append(esc(truncate(r.get("detail"), 500))).append("</td></tr>");
        }
        if (!any) {
            sb.append("<tr><td colspan=\"4\">未执行 checksum 抽检</td></tr>");
        }
        sb.append("</table>");
        return new ReportSection("checksum 抽检结果", sb.toString());
    }

    private static String checksumConclusion(Map<String, Object> r) {
        if (r.get("checksumSource") == null && r.get("checksumTarget") == null) {
            return "未抽检";
        }
        return checksumMatch(r) ? "一致" : "不一致";
    }

    private static boolean checksumMatch(Map<String, Object> r) {
        Object source = r.get("checksumSource");
        Object target = r.get("checksumTarget");
        return source != null && target != null && String.valueOf(source).equals(String.valueOf(target));
    }

    private static String checksumSummary(Map<String, Object> r) {
        Object source = r.get("checksumSource");
        Object target = r.get("checksumTarget");
        if (source == null && target == null) {
            return "未参与 checksum 校验";
        }
        boolean match = checksumMatch(r);
        String mode = str(r.get("checksumMode"));
        Number sampled = (Number) r.get("checksumSampled");
        Number total = (Number) r.get("checksumTotal");
        Number diff = (Number) r.get("checksumDiff");
        if ("SHARD".equals(mode) && sampled != null) {
            if (total == null || total.longValue() == 0) {
                return "空表，无差异";
            }
            String scope = "采样 " + sampled + "/" + total + " 个分片";
            if (match) {
                return scope + "，全部一致";
            }
            return scope + "，" + (diff == null ? "存在差异" : diff + " 个分片不一致");
        }
        if ("ROW".equals(mode) && sampled != null) {
            String scope = "采样 " + sampled + " 行";
            if (match) {
                return scope + "，全部一致";
            }
            return scope + "，" + (diff == null ? "聚合结果不一致" : diff + " 行不一致");
        }
        return match ? "已比对，结果一致" : "已比对，结果不一致";
    }

    private ReportSection diffSection(long verifyTaskId) {
        List<Map<String, Object>> rows = loadResults(verifyTaskId);
        StringBuilder sb = new StringBuilder("<table><tr><th>表名</th><th>状态</th><th>不一致明细</th><th>建议</th></tr>");
        boolean any = false;
        for (Map<String, Object> r : rows) {
            String status = str(r.get("status"));
            if ("MATCH".equals(status)) {
                continue;
            }
            any = true;
            sb.append("<tr><td>").append(esc(r.get("tableName"))).append("</td><td>")
                    .append(esc(status)).append("</td><td>").append(esc(truncate(r.get("detail"), 500)))
                    .append("</td><td>").append(esc("使用「单表重导」或「断点重试」重新迁移该表后，再次发起校验"))
                    .append("</td></tr>");
        }
        if (!any) {
            sb.append("<tr><td colspan=\"4\">所有表均一致</td></tr>");
        }
        sb.append("</table>");
        return new ReportSection("不一致清单与处理建议", sb.toString());
    }

    private ReportSection leftoverAndBoundarySection(long verifyTaskId, long migrateTaskId) {
        List<Map<String, Object>> rows = loadResults(verifyTaskId);
        StringBuilder sb = new StringBuilder("<table><tr><th>类别</th><th>表名</th><th>说明</th></tr>");
        boolean any = false;
        for (Map<String, Object> r : rows) {
            String detail = str(r.get("detail"));
            if (detail.contains("无主键")) {
                any = true;
                sb.append("<tr><td>未参与 checksum</td><td>").append(esc(r.get("tableName")))
                        .append("</td><td>").append(esc(detail)).append("</td></tr>");
            }
        }
        List<Map<String, Object>> progress = jdbc.queryForList(
                "SELECT table_name, restore_status FROM migrate_table_progress WHERE migrate_task_id = ?", migrateTaskId);
        for (Map<String, Object> p : progress) {
            String rs = str(p.get("restore_status"));
            if ("UNKNOWN".equals(rs)) {
                any = true;
                sb.append("<tr><td>restore 日志未识别</td><td>").append(esc(p.get("table_name")))
                        .append("</td><td>整步以进程退出码为准，建议人工抽查该表</td></tr>");
            }
        }
        if (!any) {
            sb.append("<tr><td colspan=\"3\">无额外遗留问题</td></tr>");
        }
        sb.append("</table>");
        sb.append("<p>边界说明：本阶段为全量迁移 + 停机窗口切换方案，不包含在线增量同步；")
                .append("checksum 为分片/抽样聚合校验，不能证明两库逐行完全一致；无主键表不参与 checksum。</p>");
        return new ReportSection("遗留问题与边界说明", sb.toString());
    }

    private List<Map<String, Object>> loadResults(long verifyTaskId) {
        return jdbc.query("SELECT * FROM verify_result WHERE verify_task_id = ? ORDER BY table_name",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("tableName", rs.getString("table_name"));
                    m.put("sourceRows", rs.getObject("source_rows"));
                    m.put("targetRows", rs.getObject("target_rows"));
                    m.put("status", rs.getString("status"));
                    m.put("checksumSource", rs.getString("checksum_source"));
                    m.put("checksumTarget", rs.getString("checksum_target"));
                    m.put("checksumMode", rs.getString("checksum_mode"));
                    m.put("checksumSampled", rs.getObject("checksum_sampled") == null ? null : rs.getLong("checksum_sampled"));
                    m.put("checksumTotal", rs.getObject("checksum_total") == null ? null : rs.getLong("checksum_total"));
                    m.put("checksumDiff", rs.getObject("checksum_diff") == null ? null : rs.getLong("checksum_diff"));
                    m.put("detail", rs.getString("detail"));
                    return m;
                }, verifyTaskId);
    }

    private void row(StringBuilder sb, String k, String v) {
        sb.append("<tr><th>").append(esc(k)).append("</th><td>").append(esc(v)).append("</td></tr>");
    }

    private static String duration(Object start, Object end) {
        if (start instanceof Timestamp s && end instanceof Timestamp e) {
            long ms = e.getTime() - s.getTime();
            if (ms < 1000) {
                return ms + " ms";
            }
            long sec = ms / 1000;
            return (sec / 60) + " 分 " + (sec % 60) + " 秒";
        }
        return "-";
    }

    private static String formatTime(Object value) {
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        return value == null ? "" : value.toString();
    }

    private static String str(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String truncate(Object value, int max) {
        String s = str(value);
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String esc(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString()
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
