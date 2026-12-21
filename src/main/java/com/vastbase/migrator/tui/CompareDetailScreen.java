package com.vastbase.migrator.tui;

import com.vastbase.migrator.compare.CompareQueryService;
import com.vastbase.migrator.compare.CompareService;
import com.vastbase.migrator.model.Task;
import com.vastbase.migrator.model.TaskLog;
import com.vastbase.migrator.task.TaskService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 比对任务详情：进度日志、差异明细筛选分页、定义对比、复检与 DDL 入口。 */
public class CompareDetailScreen extends Screen {

    private final long compareTaskId;
    private Map<String, Object> row;
    private TaskWatcher watcher;
    private List<Map<String, Object>> diffs = new ArrayList<>();
    private final TableList table = new TableList(
            List.of("ID", "维度", "schema", "对象名", "差异类型", "已解决"),
            6, 12, 10, 24, 12, 6);
    private String dimension = "";
    private String diffType = "";
    private int page = 1;
    private int total = 0;
    private static final int PAGE_SIZE = 10;

    public CompareDetailScreen(long compareTaskId) {
        this.compareTaskId = compareTaskId;
    }

    @Override
    public String title() {
        return "比对任务 #" + compareTaskId;
    }

    @Override
    public String help() {
        return "D 维度  F 类型  ,/. 翻页  Enter 定义  K 复检  V 复检结果  G DDL补建  C 取消  R 刷新  Esc 返回";
    }

    @Override
    public void onEnter() {
        reload();
    }

    private void reload() {
        try {
            CompareQueryService q = app.bean(CompareQueryService.class);
            Map<String, Object> found = null;
            for (Map<String, Object> t : q.listTasks()) {
                if (((Number) t.get("id")).longValue() == compareTaskId) {
                    found = t;
                    break;
                }
            }
            row = found;
            if (row == null) {
                app.toastError("比对任务不存在: " + compareTaskId);
                return;
            }
            String status = Ui.str(row.get("status"));
            Object taskIdObj = row.get("taskId");
            if (taskIdObj != null && ("PENDING".equals(status) || "RUNNING".equals(status))) {
                if (watcher == null || watcher.taskId() != ((Number) taskIdObj).longValue()) {
                    watcher = new TaskWatcher(app.bean(TaskService.class), ((Number) taskIdObj).longValue());
                }
            } else {
                watcher = null;
            }
            if ("COMPLETED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status)) {
                loadDiffs();
            }
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private void loadDiffs() {
        try {
            Map<String, Object> r = app.bean(CompareQueryService.class).listDiffs(
                    compareTaskId, dimension.isBlank() ? null : dimension, diffType.isBlank() ? null : diffType,
                    page, PAGE_SIZE);
            total = r.get("total") == null ? 0 : ((Number) r.get("total")).intValue();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> recs = (List<Map<String, Object>>) r.get("records");
            diffs = recs == null ? new ArrayList<>() : recs;
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> d : diffs) {
                data.add(List.of(
                        Ui.dash(d.get("id")),
                        Ui.dash(d.get("dimension")),
                        Ui.dash(d.get("objSchema")),
                        Ui.dash(d.get("objName")),
                        Ui.diffTypeText(Ui.str(d.get("diffType"))),
                        Boolean.TRUE.equals(d.get("resolved")) ? "已解决" : ""));
            }
            table.resetRows(data);
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    @Override
    public boolean live() {
        return watcher != null && watcher.isActive();
    }

    @Override
    public void onTick() {
        if (watcher == null) {
            return;
        }
        try {
            watcher.poll();
            Task task = watcher.task();
            if (task != null && "COMPLETED".equals(task.getStatus())) {
                watcher = null;
                app.toast("比对完成");
                reload();
            } else if (task != null && ("FAILED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus()))) {
                watcher = null;
                if ("FAILED".equals(task.getStatus())) {
                    app.toastError(task.getError() == null ? "比对失败" : task.getError());
                }
                reload();
            }
        } catch (Exception e) {
            watcher = null;
            app.toastError(TuiApp.userMessage(e));
        }
    }

    @Override
    public void onKey(Key key) {
        if (watcher != null && watcher.isActive()) {
            handleActiveKey(key);
            return;
        }
        if (table.handleKey(key)) {
            return;
        }
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            reload();
        } else if (key.isCharIgnoreCase('c')) {
            cancelTask();
        } else if (key.isCharIgnoreCase('d')) {
            pickDimension();
        } else if (key.isCharIgnoreCase('f')) {
            pickDiffType();
        } else if (key.isChar(',')) {
            if (page > 1) {
                page--;
                loadDiffs();
            }
        } else if (key.isChar('.')) {
            if (page < Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE)) {
                page++;
                loadDiffs();
            }
        } else if (key.is(Key.Kind.ENTER)) {
            showDefinition();
        } else if (key.isCharIgnoreCase('k')) {
            recheck();
        } else if (key.isCharIgnoreCase('v')) {
            if (row != null && row.get("recheckOf") != null) {
                app.push(new RecheckScreen(compareTaskId));
            } else {
                app.toastError("该任务不是复检任务");
            }
        } else if (key.isCharIgnoreCase('g')) {
            if (row != null && "COMPLETED".equals(row.get("status"))) {
                app.push(new DdlScreen(compareTaskId));
            } else {
                app.toastError("仅已完成的比对任务可进入 DDL 补建");
            }
        }
    }

    private void handleActiveKey(Key key) {
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('c')) {
            cancelTask();
        } else if (key.isCharIgnoreCase('r')) {
            reload();
        }
    }

    private void cancelTask() {
        if (row == null || row.get("taskId") == null) {
            app.toastError("该任务未关联全局任务或已结束");
            return;
        }
        Object taskId = row.get("taskId");
        app.confirm("取消比对任务", "确认取消比对任务 #" + compareTaskId + "？", () -> {
            try {
                app.bean(TaskService.class).cancel(((Number) taskId).longValue());
                app.toast("已请求取消");
                reload();
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        });
    }

    private void pickDimension() {
        List<String> labels = new ArrayList<>();
        List<String> values = new ArrayList<>();
        labels.add("全部维度");
        values.add("");
        for (String d : Ui.DIMENSIONS) {
            labels.add(d + "（" + Ui.dimensionLabel(d) + "）");
            values.add(d);
        }
        int currentIdx = Math.max(0, values.indexOf(dimension));
        app.push(new OptionPickerScreen("筛选维度", labels, currentIdx, label -> {
            int i = labels.indexOf(label);
            dimension = values.get(i);
            page = 1;
            loadDiffs();
            app.markDirty();
        }));
    }

    private void pickDiffType() {
        List<String> labels = new ArrayList<>(List.of("全部差异类型"));
        List<String> values = new ArrayList<>(List.of(""));
        for (String t : Ui.DIFF_TYPES) {
            labels.add(Ui.diffTypeText(t) + " (" + t + ")");
            values.add(t);
        }
        int currentIdx = Math.max(0, values.indexOf(diffType));
        app.push(new OptionPickerScreen("筛选差异类型", labels, currentIdx, label -> {
            int i = labels.indexOf(label);
            diffType = values.get(i);
            page = 1;
            loadDiffs();
            app.markDirty();
        }));
    }

    private void showDefinition() {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= diffs.size()) {
            app.toastError("请先选择一条差异");
            return;
        }
        Map<String, Object> d = diffs.get(idx);
        StringBuilder sb = new StringBuilder();
        sb.append("维度：").append(Ui.str(d.get("dimension"))).append("\n");
        sb.append("对象：").append(Ui.str(d.get("objSchema"))).append(".").append(Ui.str(d.get("objName"))).append("\n");
        sb.append("差异类型：").append(Ui.diffTypeText(Ui.str(d.get("diffType")))).append("\n");
        sb.append("已解决：").append(Boolean.TRUE.equals(d.get("resolved")) ? "是" : "否").append("\n\n");
        sb.append("--- 源库定义 ---\n").append(d.get("sourceDef") == null ? "（无）" : d.get("sourceDef")).append("\n\n");
        sb.append("--- 目标库定义 ---\n").append(d.get("targetDef") == null ? "（无）" : d.get("targetDef")).append("\n");
        app.push(new TextViewerScreen("差异定义 - " + Ui.str(d.get("objName")), sb.toString()));
    }

    private void recheck() {
        if (row == null) {
            return;
        }
        if (!"COMPLETED".equals(row.get("status"))) {
            app.toastError("比对任务尚未完成，无法复检");
            return;
        }
        if (row.get("recheckOf") != null) {
            app.toastError("复检任务不能再发起复检");
            return;
        }
        app.confirm("复检确认", "对任务 #" + compareTaskId + " 发起复检？将创建新比对任务并入队执行。", () -> {
            try {
                CompareService.CreatedTask created = app.bean(CompareService.class).createRecheck(compareTaskId);
                app.toast("复检任务已提交：比对任务 #" + created.compareTaskId());
                reload();
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        });
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        String status = row == null ? "-" : Ui.statusText(Ui.str(row.get("status")));
        frame.add(" 比对任务 #" + compareTaskId + "  状态：" + status
                + (row == null ? "" : "  创建时间：" + Ui.formatDateTime(row.get("createdAt"))));
        Ui.SummaryInfo summary = row == null ? null : Ui.parseSummary(Ui.str(row.get("summary")));
        if (summary != null && (watcher == null || !watcher.isActive())) {
            StringBuilder line = new StringBuilder(" 共发现差异 ").append(summary.totalDiffs()).append(" 条");
            if (!summary.dims().isEmpty()) {
                line.append("：");
                for (Ui.DimStat d : summary.dims()) {
                    line.append(d.label()).append(" ").append(d.diffs()).append("  ");
                }
            }
            frame.add(line.toString());
        } else if (row != null && row.get("summary") != null && watcher == null) {
            frame.add(" 汇总：" + Ui.sanitize(Ui.str(row.get("summary"))));
        }
        frame.add("");

        if (watcher != null && watcher.isActive()) {
            Task t = watcher.task();
            frame.add(" 全局任务 #" + watcher.taskId() + "  状态：" + Ui.statusText(t.getStatus())
                    + (t.getProgress() == null ? "" : "  进度：" + t.getProgress()));
            frame.add("");
            List<TaskLog> logs = watcher.logs();
            int maxLogs = Math.max(1, frame.remaining() - 2);
            int from = Math.max(0, logs.size() - maxLogs);
            for (int i = from; i < logs.size(); i++) {
                frame.add(" [" + logs.get(i).getSeq() + "] " + logs.get(i).getContent());
            }
            frame.addBlank();
            frame.add(" 执行中…（C 取消  Esc 返回，任务将在后台继续）");
            return;
        }
        if (row != null && "FAILED".equals(row.get("status")) && watcher == null) {
            frame.addColor(" 比对任务失败，请查看任务日志或重试", 31);
        }
        int totalPages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        frame.add(" 筛选：维度=" + (dimension.isBlank() ? "全部" : dimension)
                + "  类型=" + (diffType.isBlank() ? "全部" : Ui.diffTypeText(diffType))
                + "  第 " + page + "/" + totalPages + " 页  共 " + total + " 条");
        frame.add("");
        table.render(frame, Math.max(3, frame.remaining() - 1), "（无差异明细）");
    }
}
