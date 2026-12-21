package com.vastbase.migrator.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 比对任务 HTML 报告组装（技术方案 §5.5，AC-305）：
 * 任务信息 → 维度统计 → 差异明细（按维度分组）→ DDL 执行记录 → 复检结果与闭环状态。
 */
@Service
public class CompareReportBuilder {

    private final JdbcTemplate jdbc;
    private final ReportGenerator reportGenerator;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public CompareReportBuilder(JdbcTemplate jdbc, ReportGenerator reportGenerator) {
        this.jdbc = jdbc;
        this.reportGenerator = reportGenerator;
    }

    /** 生成比对任务报告并归档 */
    public ReportFile build(long taskId, long compareTaskId) throws IOException {
        List<ReportSection> sections = new ArrayList<>();
        sections.add(taskInfoSection(taskId, compareTaskId));
        sections.add(summarySection(compareTaskId));
        sections.add(diffSection(compareTaskId));
        sections.add(ddlSection(compareTaskId));
        sections.add(snapshotSection(compareTaskId));
        sections.add(recheckSection(compareTaskId));

        return reportGenerator.generate("COMPARE", taskId, "对象比对报告（任务 " + compareTaskId + "）", sections);
    }

    private ReportSection taskInfoSection(long taskId, long compareTaskId) {
        var task = jdbc.queryForMap("SELECT status, progress, error, created_at, started_at, finished_at "
                + "FROM task WHERE id = ?", taskId);
        StringBuilder sb = new StringBuilder();
        sb.append("<table><tr><th>比对任务 ID</th><td>").append(compareTaskId).append("</td></tr>")
          .append("<tr><th>任务状态</th><td>").append(esc(task.get("status"))).append("</td></tr>")
          .append("<tr><th>开始时间</th><td>").append(esc(formatTime(task.get("started_at")))).append("</td></tr>")
          .append("<tr><th>结束时间</th><td>").append(esc(formatTime(task.get("finished_at")))).append("</td></tr>");
        if (task.get("error") != null) {
            sb.append("<tr><th>错误</th><td>").append(esc(task.get("error"))).append("</td></tr>");
        }
        sb.append("</table>");
        return new ReportSection("任务信息", sb.toString());
    }

    private ReportSection summarySection(long compareTaskId) {
        String summary = jdbc.queryForObject(
                "SELECT summary FROM compare_task WHERE id = ?", String.class, compareTaskId);
        StringBuilder sb = new StringBuilder("<table><tr><th>维度</th><th>对象数</th><th>差异数</th></tr>");
        if (summary != null) {
            try {
                JsonNode root = objectMapper.readTree(summary);
                root.fields().forEachRemaining(e -> sb
                        .append("<tr><td>").append(esc(e.getKey()))
                        .append("</td><td>").append(e.getValue().path("objects").asInt())
                        .append("</td><td>").append(e.getValue().path("diffs").asInt())
                        .append("</td></tr>"));
            } catch (Exception ignored) {
                // summary 非法 JSON 时跳过统计区
            }
        }
        sb.append("</table>");
        return new ReportSection("维度统计", sb.toString());
    }

    private ReportSection diffSection(long compareTaskId) {
        Map<String, List<Map<String, Object>>> byDimension = new LinkedHashMap<>();
        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ?", Integer.class, compareTaskId);
        jdbc.query("""
                        SELECT dimension, obj_schema, obj_name, diff_type, resolved FROM compare_diff
                        WHERE compare_task_id = ? ORDER BY dimension, id""",
                rs -> {
                    String dimension = rs.getString("dimension");
                    Map<String, Object> m = Map.of(
                            "objKey", rs.getString("obj_schema") + "." + rs.getString("obj_name"),
                            "diffType", rs.getString("diff_type"),
                            "resolved", rs.getBoolean("resolved"));
                    byDimension.computeIfAbsent(dimension, k -> new ArrayList<>()).add(m);
                }, compareTaskId);

        StringBuilder sb = new StringBuilder();
        if (total == null || total == 0) {
            sb.append("<p>无差异记录（闭环完成）</p>");
        } else {
            sb.append("<p>共 ").append(total).append(" 条差异</p>");
            byDimension.forEach((dimension, rows) -> {
                sb.append("<h3>").append(esc(dimension)).append("（").append(rows.size()).append(" 条）</h3>");
                sb.append("<table><tr><th>对象</th><th>差异类型</th><th>已解决</th></tr>");
                rows.forEach(r -> sb.append("<tr><td>").append(esc(r.get("objKey")))
                        .append("</td><td>").append(esc(r.get("diffType")))
                        .append("</td><td>").append(Boolean.TRUE.equals(r.get("resolved")) ? "是" : "否")
                        .append("</td></tr>"));
                sb.append("</table>");
            });
        }
        return new ReportSection("差异明细", sb.toString());
    }

    private ReportSection ddlSection(long compareTaskId) {
        List<Map<String, Object>> items = jdbc.query("""
                        SELECT batch_no, phase, obj_type, exec_status, exec_error FROM ddl_item
                        WHERE compare_task_id = ? ORDER BY batch_no, id""",
                (rs, i) -> Map.<String, Object>of(
                        "batchNo", rs.getInt("batch_no"),
                        "phase", rs.getString("phase"),
                        "objType", rs.getString("obj_type"),
                        "execStatus", rs.getString("exec_status") == null ? "-" : rs.getString("exec_status"),
                        "execError", rs.getString("exec_error") == null ? "" : rs.getString("exec_error")),
                compareTaskId);

        StringBuilder sb = new StringBuilder();
        if (items.isEmpty()) {
            sb.append("<p>未生成或未执行 DDL</p>");
        } else {
            sb.append("<table><tr><th>批次</th><th>阶段</th><th>对象</th><th>执行状态</th><th>错误信息</th></tr>");
            items.forEach(r -> sb.append("<tr><td>").append(r.get("batchNo"))
                    .append("</td><td>").append(esc(r.get("phase")))
                    .append("</td><td>").append(esc(r.get("objType")))
                    .append("</td><td>").append(esc(r.get("execStatus")))
                    .append("</td><td>").append(esc(r.get("execError")))
                    .append("</td></tr>"));
            sb.append("</table>");
        }
        return new ReportSection("DDL 执行记录", sb.toString());
    }

    private ReportSection snapshotSection(long compareTaskId) {
        List<Map<String, Object>> rows = jdbc.query("""
                        SELECT diff_id, dimension, obj_schema, obj_name, snapshot_json, captured_at,
                               restore_status, restore_error
                        FROM ddl_object_snapshot WHERE compare_task_id = ? ORDER BY diff_id""",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("diffId", rs.getLong("diff_id"));
                    m.put("dimension", rs.getString("dimension"));
                    m.put("objKey", (rs.getString("obj_schema") == null ? "" : rs.getString("obj_schema") + ".")
                            + rs.getString("obj_name"));
                    m.put("snapshotJson", rs.getString("snapshot_json"));
                    m.put("capturedAt", rs.getTimestamp("captured_at"));
                    m.put("restoreStatus", rs.getString("restore_status"));
                    m.put("restoreError", rs.getString("restore_error"));
                    return m;
                }, compareTaskId);
        StringBuilder sb = new StringBuilder();
        if (rows.isEmpty()) {
            sb.append("<p>无对象定义快照</p>");
        } else {
            sb.append("<table><tr><th>差异 ID</th><th>维度</th><th>对象</th><th>语句数</th>")
              .append("<th>采集时间</th><th>恢复状态</th><th>恢复错误</th></tr>");
            rows.forEach(r -> {
                int count = 0;
                try {
                    JsonNode arr = objectMapper.readTree(String.valueOf(r.get("snapshotJson")));
                    count = arr.isArray() ? arr.size() : 0;
                } catch (Exception ignored) {
                    // 非法快照 JSON 时语句数显示 0
                }
                sb.append("<tr><td>").append(r.get("diffId"))
                  .append("</td><td>").append(esc(r.get("dimension")))
                  .append("</td><td>").append(esc(r.get("objKey")))
                  .append("</td><td>").append(count)
                  .append("</td><td>").append(esc(formatTime(r.get("capturedAt"))))
                  .append("</td><td>").append(esc(r.get("restoreStatus") == null ? "-" : r.get("restoreStatus")))
                  .append("</td><td>").append(esc(r.get("restoreError")))
                  .append("</td></tr>");
            });
            sb.append("</table>");
        }
        return new ReportSection("对象定义快照与恢复状态", sb.toString());
    }

    private ReportSection recheckSection(long compareTaskId) {
        Long recheckOf = jdbc.queryForObject(
                "SELECT recheck_of FROM compare_task WHERE id = ?", Long.class, compareTaskId);
        StringBuilder sb = new StringBuilder();
        if (recheckOf == null) {
            sb.append("<p>本任务不是复检任务</p>");
        } else {
            Integer resolved = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ? AND resolved = TRUE",
                    Integer.class, recheckOf);
            Integer total = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ?",
                    Integer.class, recheckOf);
            Integer recheckDiffCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ?",
                    Integer.class, compareTaskId);
            boolean closed = recheckDiffCount == 0 && resolved != null && resolved.equals(total);
            sb.append("<table>")
              .append("<tr><th>原任务 ID</th><td>").append(recheckOf).append("</td></tr>")
              .append("<tr><th>已解决差异数</th><td>").append(resolved).append("</td></tr>")
              .append("<tr><th>原差异总数</th><td>").append(total).append("</td></tr>")
              .append("<tr><th>复检新增差异数</th><td>").append(recheckDiffCount).append("</td></tr>")
              .append("<tr><th>闭环状态</th><td>").append(closed ? "闭环完成" : "未闭环")
              .append("</td></tr></table>");
        }
        return new ReportSection("复检结果", sb.toString());
    }

    private static String formatTime(Object value) {
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        return value == null ? "" : value.toString();
    }

    /** 报告 HTML 动态内容统一转义，防止数据库对象名/错误信息注入脚本 */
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
