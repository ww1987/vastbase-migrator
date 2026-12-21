package com.vastbase.migrator.tui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vastbase.migrator.migrate.PrecheckService;
import org.jline.utils.WCWidth;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** TUI 纯逻辑工具：文案映射、摘要解析、宽度计算、格式化。 */
public final class Ui {

    private Ui() {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Map<String, String> DIMENSION_LABELS = Map.of(
            "TABLE", "表", "CONSTRAINT", "约束", "INDEX", "索引", "SEQUENCE", "序列", "VIEW", "视图",
            "FUNCTION", "函数", "TRIGGER", "触发器", "TYPE", "类型", "PRIVILEGE", "权限", "COMMENT", "注释");

    public static final List<String> DIMENSIONS = List.of(
            "TABLE", "CONSTRAINT", "INDEX", "SEQUENCE", "VIEW", "FUNCTION",
            "TRIGGER", "TYPE", "PRIVILEGE", "COMMENT");
    public static final List<String> DIFF_TYPES = List.of("MISSING_IN_TARGET", "DEF_MISMATCH", "EXTRA_IN_TARGET");
    public static final List<String> VERIFY_STATUSES = List.of("MATCH", "ROW_MISMATCH", "CHECKSUM_MISMATCH", "ERROR");

    public static String dimensionLabel(String key) {
        return DIMENSION_LABELS.getOrDefault(key, key == null ? "" : key);
    }

    public static String diffTypeText(String type) {
        if (type == null) {
            return "";
        }
        return switch (type) {
            case "MISSING_IN_TARGET" -> "目标库缺失";
            case "DEF_MISMATCH" -> "定义不一致";
            case "EXTRA_IN_TARGET" -> "目标库多余";
            default -> type;
        };
    }

    public static String roleText(String role) {
        return "SOURCE".equals(role) ? "源库" : ("TARGET".equals(role) ? "目标库" : role);
    }

    public static String statusText(String status) {
        if (status == null) {
            return "-";
        }
        return switch (status) {
            case "PENDING" -> "排队中";
            case "RUNNING" -> "执行中";
            case "COMPLETED" -> "已完成";
            case "FAILED" -> "失败";
            case "CANCELLED" -> "已取消";
            default -> status;
        };
    }

    public static String phaseText(String phase) {
        if (phase == null) {
            return "";
        }
        return switch (phase) {
            case "DROP" -> "删除";
            case "CREATE" -> "补建";
            case "MANUAL" -> "人工";
            case "RECOVER" -> "恢复";
            default -> phase;
        };
    }

    public static String ddlExecText(String status) {
        if (status == null || status.isBlank()) {
            return "未执行";
        }
        return switch (status) {
            case "SUCCESS" -> "成功";
            case "FAILED" -> "失败";
            case "MANUAL" -> "人工处理";
            case "PENDING" -> "待执行";
            default -> status;
        };
    }

    public static String verifyResultText(String status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case "MATCH" -> "一致";
            case "ROW_MISMATCH" -> "行数不一致";
            case "CHECKSUM_MISMATCH" -> "checksum 不一致";
            case "ERROR" -> "校验异常";
            default -> status;
        };
    }

    /** 复刻前端 stepText：任务终态/运行态优先，其次按 step 映射。 */
    public static String migrateStepText(Map<String, Object> row) {
        String taskStatus = str(row.get("taskStatus"));
        if (taskStatus == null) {
            taskStatus = str(row.get("status"));
        }
        if ("CANCELLED".equals(taskStatus)) {
            return "已取消";
        }
        if ("FAILED".equals(taskStatus)) {
            return "失败";
        }
        if ("RUNNING".equals(taskStatus) || "PENDING".equals(taskStatus)) {
            return "执行中";
        }
        String step = str(row.get("step"));
        if (step == null) {
            return "-";
        }
        return switch (step) {
            case "PRECHECK" -> "待启动";
            case "DUMPING" -> "dump 中";
            case "RESTORING" -> "restore 中";
            case "DONE" -> "已完成";
            default -> step;
        };
    }

    public static boolean isMigrateActive(Map<String, Object> row) {
        String ts = str(row.get("taskStatus"));
        String s = str(row.get("status"));
        return "RUNNING".equals(ts) || "PENDING".equals(ts) || "RUNNING".equals(s) || "PENDING".equals(s);
    }

    public static boolean canMigrateRetry(Map<String, Object> row) {
        if (row.get("taskId") == null) {
            return false;
        }
        String ts = str(row.get("taskStatus"));
        if (ts == null) {
            ts = str(row.get("status"));
        }
        return "FAILED".equals(ts) || "CANCELLED".equals(ts);
    }

    public static String tableState(Map<String, Object> row) {
        String dump = str(row.get("dumpStatus"));
        String restore = str(row.get("restoreStatus"));
        if ("FAILED".equals(dump) || "FAILED".equals(restore)) {
            return "FAILED";
        }
        if ("UNKNOWN".equals(restore)) {
            return "UNKNOWN";
        }
        if ("DONE".equals(dump) && "DONE".equals(restore)) {
            return "DONE";
        }
        return "PENDING";
    }

    // ---------- 比对 summary ----------

    public record DimStat(String key, String label, long objects, long diffs) {
    }

    public record SummaryInfo(long totalDiffs, List<DimStat> dims) {
    }

    public static SummaryInfo parseSummary(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(raw);
            if (root == null || !root.isObject()) {
                return null;
            }
            List<DimStat> dims = new ArrayList<>();
            long total = 0;
            var it = root.fields();
            while (it.hasNext()) {
                var e = it.next();
                JsonNode v = e.getValue();
                long objects = v != null && v.has("objects") ? v.get("objects").asLong(0) : 0;
                long diffs = v != null && v.has("diffs") ? v.get("diffs").asLong(0) : 0;
                total += diffs;
                if (diffs > 0) {
                    dims.add(new DimStat(e.getKey(), dimensionLabel(e.getKey()), objects, diffs));
                }
            }
            return new SummaryInfo(total, dims);
        } catch (Exception e) {
            return null;
        }
    }

    public static String summaryBrief(String raw) {
        SummaryInfo info = parseSummary(raw);
        if (info == null) {
            return "";
        }
        if (info.totalDiffs() == 0) {
            return "未发现差异";
        }
        StringBuilder sb = new StringBuilder("共 ").append(info.totalDiffs()).append(" 条差异：");
        for (int i = 0; i < info.dims().size(); i++) {
            DimStat d = info.dims().get(i);
            if (i > 0) {
                sb.append("、");
            }
            sb.append(d.label()).append(" ").append(d.diffs());
        }
        return sb.toString();
    }

    // ---------- 校验 checksum 结论 ----------

    public static boolean hasChecksum(Map<String, Object> row) {
        return row.get("checksumSource") != null || row.get("checksumTarget") != null;
    }

    public static boolean checksumMatch(Map<String, Object> row) {
        Object s = row.get("checksumSource");
        Object t = row.get("checksumTarget");
        return s != null && t != null && String.valueOf(s).equals(String.valueOf(t));
    }

    public static String checksumVerdict(Map<String, Object> row) {
        if (!hasChecksum(row)) {
            return "未抽检";
        }
        return checksumMatch(row) ? "一致" : "不一致";
    }

    public static String checksumSummary(Map<String, Object> row) {
        if (!hasChecksum(row)) {
            return "仅行数比对";
        }
        boolean match = checksumMatch(row);
        String mode = str(row.get("checksumMode"));
        Long sampled = num(row.get("checksumSampled"));
        Long total = num(row.get("checksumTotal"));
        Long diff = num(row.get("checksumDiff"));
        if ("SHARD".equals(mode) && sampled != null) {
            if (total == null || total == 0) {
                return match ? "空表，无差异" : "空表校验存在差异";
            }
            String scope = "采样 " + sampled + "/" + total + " 个分片";
            if (match) {
                return scope + "，全部一致";
            }
            return scope + "，" + (diff != null ? diff + " 个分片不一致" : "存在分片不一致");
        }
        if ("ROW".equals(mode) && sampled != null) {
            String scope = "采样 " + sampled + " 行";
            if (match) {
                return scope + "，全部一致";
            }
            return scope + "，" + (diff != null ? diff + " 行不一致" : "聚合结果不一致（未定位差异行数）");
        }
        return match ? "已比对，结果一致" : "已比对，结果不一致";
    }

    // ---------- DDL 批次状态 ----------

    public static String ddlBatchStatus(List<Map<String, Object>> items) {
        int failed = 0;
        int success = 0;
        int manual = 0;
        for (Map<String, Object> i : items) {
            String s = str(i.get("execStatus"));
            if ("FAILED".equals(s)) {
                failed++;
            } else if ("SUCCESS".equals(s)) {
                success++;
            } else if ("MANUAL".equals(s)) {
                manual++;
            }
        }
        if (failed > 0) {
            return "失败 " + failed;
        }
        if (manual == items.size() && manual > 0) {
            return "需人工 " + manual;
        }
        if (manual > 0) {
            return "含人工 " + manual;
        }
        if (success == items.size() && success > 0) {
            return "全部成功";
        }
        if (success > 0) {
            return "部分成功";
        }
        return "未执行";
    }

    // ---------- 格式化 ----------

    public static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    public static String dash(Object o) {
        if (o == null) {
            return "-";
        }
        String s = String.valueOf(o);
        return s.isEmpty() ? "-" : s;
    }

    public static Long num(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        if (o == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String humanSize(Long bytes) {
        if (bytes == null) {
            return "-";
        }
        return PrecheckService.humanSize(bytes);
    }

    public static String formatDateTime(Object v) {
        if (v == null) {
            return "-";
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt.format(DT);
        }
        return String.valueOf(v);
    }

    public static Map<String, String> namesById(List<Map<String, Object>> connections) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Map<String, Object> c : connections) {
            Object id = c.get("id");
            Object name = c.get("name");
            if (id != null) {
                m.put(String.valueOf(num(id)), name == null ? ("#" + id) : String.valueOf(name));
            }
        }
        return m;
    }

    // ---------- 显示宽度与清洗 ----------

    /** 剔除控制字符（含 ANSI 转义），换行/制表符替换为空格，适合单行渲染。 */
    public static String sanitize(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static int width(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int cw = WCWidth.wcwidth(cp);
            w += Math.max(0, cw);
        }
        return w;
    }

    public static String truncate(String s, int maxWidth) {
        if (s == null) {
            return "";
        }
        if (maxWidth <= 0) {
            return "";
        }
        if (width(s) <= maxWidth) {
            return s;
        }
        int limit = Math.max(0, maxWidth - 1);
        StringBuilder sb = new StringBuilder();
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int cw = Math.max(0, WCWidth.wcwidth(cp));
            if (w + cw > limit) {
                break;
            }
            sb.appendCodePoint(cp);
            w += cw;
            i += Character.charCount(cp);
        }
        return sb + "…";
    }

    public static String padRight(String s, int width) {
        String t = truncate(s == null ? "" : s, width);
        int pad = width - width(t);
        if (pad <= 0) {
            return t;
        }
        return t + " ".repeat(pad);
    }

    public static String fit(String s, int width) {
        return padRight(sanitize(s), width);
    }

    /** 文本包装：按换行拆分后再按显示宽度逐行截断。 */
    public static List<String> wrapLines(String text, int width) {
        List<String> out = new ArrayList<>();
        if (width <= 0) {
            return out;
        }
        String norm = text == null ? "" : text.replace("\r\n", "\n").replace("\r", "\n");
        for (String raw : norm.split("\n", -1)) {
            String clean = sanitize(raw);
            if (clean.isEmpty()) {
                out.add("");
                continue;
            }
            StringBuilder cur = new StringBuilder();
            int w = 0;
            for (int i = 0; i < clean.length(); ) {
                int cp = clean.codePointAt(i);
                int cw = Math.max(1, WCWidth.wcwidth(cp));
                if (w + cw > width && cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    w = 0;
                }
                cur.appendCodePoint(cp);
                w += cw;
                i += Character.charCount(cp);
            }
            if (cur.length() > 0) {
                out.add(cur.toString());
            }
        }
        return out;
    }
}
