package com.vastbase.migrator.tui;

import com.vastbase.migrator.compare.CompareQueryService;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.migrate.MigrateService;
import com.vastbase.migrator.model.DbConnection;
import com.vastbase.migrator.report.ReportFile;
import com.vastbase.migrator.verify.VerifyService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 首页仪表盘：与 Web Home.vue 指标口径一致。 */
public class DashboardScreen extends Screen {

    private List<DbConnection> connections = List.of();
    private List<Map<String, Object>> compareTasks = List.of();
    private List<Map<String, Object>> migrateTasks = List.of();
    private List<Map<String, Object>> verifyTasks = List.of();
    private List<ReportFile> reports = List.of();
    private Map<String, Integer> verifyCounts = null;

    @Override
    public String title() {
        return "首页仪表盘";
    }

    @Override
    public String help() {
        return "R 刷新  Esc 返回";
    }

    @Override
    public void onEnter() {
        load();
    }

    @Override
    public void onResume() {
        load();
    }

    @Override
    public void onKey(Key key) {
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            load();
        }
    }

    private void load() {
        try {
            connections = app.bean(ConnectionService.class).list();
            compareTasks = app.bean(CompareQueryService.class).listTasks();
            migrateTasks = app.bean(MigrateService.class).list();
            verifyTasks = app.bean(VerifyService.class).listTasks(null);
            reports = app.bean(ReportStore.class).list(null, null);
            verifyCounts = null;
            Map<String, Object> latestVerify = latestVerify();
            if (latestVerify != null) {
                Map<String, Integer> counts = new LinkedHashMap<>();
                VerifyService vs = app.bean(VerifyService.class);
                long id = Ui.num(latestVerify.get("id"));
                for (String status : Ui.VERIFY_STATUSES) {
                    Object total = vs.result(id, 1, 1, status).get("total");
                    counts.put(status, total == null ? 0 : ((Number) total).intValue());
                }
                verifyCounts = counts;
            }
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private Map<String, Object> latestVerify() {
        for (Map<String, Object> v : verifyTasks) {
            if ("COMPLETED".equals(v.get("status"))) {
                return v;
            }
        }
        return null;
    }

    private int countStatus(List<Map<String, Object>> rows, String status) {
        int n = 0;
        for (Map<String, Object> r : rows) {
            Object s = r.get("status");
            if (status.equals(s)) {
                n++;
            }
        }
        return n;
    }

    @Override
    public void render(Frame frame) {
        long source = connections.stream().filter(c -> "SOURCE".equals(c.getRole())).count();
        long target = connections.stream().filter(c -> "TARGET".equals(c.getRole())).count();
        int compareCompleted = countStatus(compareTasks, "COMPLETED");
        Map<String, Object> latestCompare = null;
        for (Map<String, Object> t : compareTasks) {
            if ("COMPLETED".equals(t.get("status")) && t.get("summary") != null) {
                latestCompare = t;
                break;
            }
        }
        Ui.SummaryInfo latestSummary = latestCompare == null ? null
                : Ui.parseSummary(Ui.str(latestCompare.get("summary")));
        long latestDiffTotal = latestSummary == null ? 0 : latestSummary.totalDiffs();

        long migrateSizeTotal = 0;
        for (Map<String, Object> m : migrateTasks) {
            Long sz = Ui.num(m.get("dumpSizeBytes"));
            if (sz != null) {
                migrateSizeTotal += sz;
            }
        }
        int verifyCompleted = countStatus(verifyTasks, "COMPLETED");
        int reportCompare = 0;
        int reportMigrate = 0;
        for (ReportFile rf : reports) {
            if ("COMPARE".equals(rf.getType())) {
                reportCompare++;
            } else if ("MIGRATE".equals(rf.getType())) {
                reportMigrate++;
            }
        }
        String passRate = "-";
        if (verifyCounts != null) {
            int total = Ui.VERIFY_STATUSES.stream().mapToInt(s -> verifyCounts.getOrDefault(s, 0)).sum();
            if (total > 0) {
                double r = verifyCounts.getOrDefault("MATCH", 0) * 100.0 / total;
                r = Math.round(r * 10) / 10.0;
                passRate = (r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r)) + "%";
            }
        }

        frame.add("");
        frame.addBold(" 关键指标");
        frame.add(String.format("   数据库连接 %d（源库 %d · 目标库 %d）   比对任务 %d（已完成 %d · 最近差异 %d 条）",
                connections.size(), source, target, compareTasks.size(), compareCompleted, latestDiffTotal));
        frame.add(String.format("   迁移任务 %d（产物总计 %s）   一致性校验 %d（已完成 %d · 最近一致率 %s）   报告 %d（比对 %d · 迁移校验 %d）",
                migrateTasks.size(), Ui.humanSize(migrateSizeTotal), verifyTasks.size(), verifyCompleted,
                passRate, reports.size(), reportCompare, reportMigrate));
        frame.add("");

        frame.addBold(" 任务状态总览");
        addStatusFlow(frame, "对象比对", compareTasks);
        addStatusFlow(frame, "数据迁移", migrateTasks);
        addStatusFlow(frame, "一致性校验", verifyTasks);
        frame.add("");

        // 两栏：左差异维度，右迁移产物
        frame.addBold(" 最近比对差异维度分布（任务 #" + (latestCompare == null ? "-" : latestCompare.get("id"))
                + " · 共 " + latestDiffTotal + " 条差异）");
        if (latestSummary == null) {
            frame.add("   （暂无已完成且有摘要的比对任务）");
        } else if (latestSummary.dims().isEmpty()) {
            frame.add("   （最近一次比对未发现差异）");
        } else {
            List<Ui.DimStat> dims = new ArrayList<>(latestSummary.dims());
            dims.sort(Comparator.comparingLong(Ui.DimStat::diffs).reversed());
            long max = 1;
            for (Ui.DimStat d : dims) {
                max = Math.max(max, d.diffs());
            }
            for (Ui.DimStat d : dims) {
                int len = (int) Math.max(1, Math.round(d.diffs() * 24.0 / max));
                frame.add(String.format("   %-6s %s %d", d.label(), "#".repeat(len), d.diffs()));
            }
        }
        frame.add("");

        frame.addBold(" 迁移产物大小（最近有产物的任务）");
        List<Map<String, Object>> sizeRows = new ArrayList<>();
        for (Map<String, Object> m : migrateTasks) {
            Long sz = Ui.num(m.get("dumpSizeBytes"));
            if (sz != null && sz > 0) {
                sizeRows.add(m);
            }
            if (sizeRows.size() >= 6) {
                break;
            }
        }
        if (sizeRows.isEmpty()) {
            frame.add("   （暂无带产物的迁移任务）");
        } else {
            long max = 1;
            for (Map<String, Object> m : sizeRows) {
                max = Math.max(max, Ui.num(m.get("dumpSizeBytes")));
            }
            for (Map<String, Object> m : sizeRows) {
                long sz = Ui.num(m.get("dumpSizeBytes"));
                int len = (int) Math.max(1, Math.round(sz * 24.0 / max));
                frame.add(String.format("   #%-4s %-14s %s %s",
                        m.get("id"), Ui.str(m.get("schemaName")), "#".repeat(len), Ui.humanSize(sz)));
            }
        }
        frame.add("");

        frame.addBold(" 最新一致性校验结果");
        if (verifyCounts == null) {
            frame.add("   （暂无已完成的校验任务）");
        } else {
            int total = Ui.VERIFY_STATUSES.stream().mapToInt(s -> verifyCounts.getOrDefault(s, 0)).sum();
            frame.add("   一致率 " + passRate + " · 共校验 " + total + " 张表");
            for (String s : Ui.VERIFY_STATUSES) {
                frame.add(String.format("   %-12s %d 张", Ui.verifyResultText(s), verifyCounts.getOrDefault(s, 0)));
            }
        }
    }

    private void addStatusFlow(Frame frame, String label, List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder("   ").append(Ui.padRight(label, 10)).append(" 共 ").append(rows.size()).append(" 个任务");
        if (!rows.isEmpty()) {
            sb.append("：");
            String[] statuses = {"PENDING", "RUNNING", "COMPLETED", "FAILED", "CANCELLED"};
            boolean first = true;
            for (String s : statuses) {
                int n = countStatus(rows, s);
                if (n == 0) {
                    continue;
                }
                if (!first) {
                    sb.append(" · ");
                }
                sb.append(Ui.statusText(s)).append(" ").append(n);
                first = false;
            }
        }
        frame.add(sb.toString());
    }
}
