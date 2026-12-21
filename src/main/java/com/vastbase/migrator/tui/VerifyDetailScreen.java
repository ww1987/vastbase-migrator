package com.vastbase.migrator.tui;

import com.vastbase.migrator.model.Task;
import com.vastbase.migrator.report.ReportFile;
import com.vastbase.migrator.task.TaskService;
import com.vastbase.migrator.verify.VerifyService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 校验结果详情：进度、结果筛选分页、checksum 结论与报告导出。 */
public class VerifyDetailScreen extends Screen {

    private final long verifyTaskId;
    private Map<String, Object> info;
    private TaskWatcher watcher;
    private Long taskId;
    private List<Map<String, Object>> records = new ArrayList<>();
    private final TableList table = new TableList(
            List.of("表名", "源库行数", "目标库行数", "状态", "checksum", "采样/差异摘要"),
            22, 10, 10, 14, 9, 33);
    private String statusFilter = "";
    private int page = 1;
    private static final int PAGE_SIZE = 20;
    private int total = 0;
    private String taskStatus;
    private ReportFile reportFile;
    private int reportPollLeft = 0;

    public VerifyDetailScreen(long verifyTaskId) {
        this.verifyTaskId = verifyTaskId;
    }

    @Override
    public String title() {
        return "校验结果 #" + verifyTaskId;
    }

    @Override
    public String help() {
        return "↑↓ 选择  F 状态筛选  ,/. 翻页  Enter 明细  D 导出报告  R 刷新  Esc 返回";
    }

    @Override
    public void onEnter() {
        loadInfo();
        loadResult();
        loadReport();
    }

    @Override
    public void onResume() {
        loadInfo();
        loadResult();
        loadReport();
    }

    private void loadInfo() {
        try {
            List<Map<String, Object>> tasks = app.bean(VerifyService.class).listTasks(null);
            info = null;
            for (Map<String, Object> t : tasks) {
                if (((Number) t.get("id")).longValue() == verifyTaskId) {
                    info = t;
                    break;
                }
            }
            taskStatus = info == null ? null : Ui.str(info.get("status"));
            Object tid = info == null ? null : info.get("taskId");
            taskId = tid == null ? null : ((Number) tid).longValue();
            if (taskId != null && watcher == null) {
                watcher = new TaskWatcher(app.bean(TaskService.class), taskId);
                taskStatus = watcher.status();
            }
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private void loadResult() {
        try {
            Map<String, Object> r = app.bean(VerifyService.class).result(verifyTaskId, page, PAGE_SIZE,
                    statusFilter.isBlank() ? null : statusFilter);
            total = r.get("total") == null ? 0 : ((Number) r.get("total")).intValue();
            Object recs = r.get("records");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> list = recs instanceof List ? (List<Map<String, Object>>) recs : new ArrayList<>();
            records = list;
            if (r.get("status") != null) {
                taskStatus = Ui.str(r.get("status"));
            }
            if (r.get("taskId") != null && taskId == null) {
                taskId = ((Number) r.get("taskId")).longValue();
            }
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> rec : records) {
                data.add(List.of(
                        Ui.dash(rec.get("tableName")),
                        Ui.dash(rec.get("sourceRows")),
                        Ui.dash(rec.get("targetRows")),
                        Ui.verifyResultText(Ui.str(rec.get("status"))),
                        Ui.checksumVerdict(rec),
                        Ui.checksumSummary(rec)));
            }
            table.resetRows(data);
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private void loadReport() {
        if (taskId == null) {
            reportFile = null;
            return;
        }
        try {
            List<ReportFile> list = app.bean(ReportStore.class).list(taskId, "MIGRATE");
            reportFile = list.isEmpty() ? null : list.get(list.size() - 1);
        } catch (Exception e) {
            reportFile = null;
        }
    }

    @Override
    public boolean live() {
        return (watcher != null && watcher.isActive()) || reportPollLeft > 0;
    }

    @Override
    public void onTick() {
        if (watcher != null && watcher.isActive()) {
            try {
                watcher.poll();
                taskStatus = watcher.status();
                if (watcher.isTerminal()) {
                    watcher = null;
                    loadResult();
                    loadReport();
                    if (reportFile == null) {
                        reportPollLeft = 10;
                    }
                }
                app.markDirty();
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
            return;
        }
        if (reportPollLeft > 0) {
            loadReport();
            reportPollLeft--;
            app.markDirty();
        }
    }

    @Override
    public void onKey(Key key) {
        if (table.handleKey(key)) {
            return;
        }
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            loadInfo();
            loadResult();
            loadReport();
        } else if (key.isCharIgnoreCase('f')) {
            List<String> labels = List.of("全部状态", "一致 (MATCH)", "行数不一致 (ROW_MISMATCH)",
                    "checksum 不一致 (CHECKSUM_MISMATCH)", "校验异常 (ERROR)");
            List<String> values = List.of("", "MATCH", "ROW_MISMATCH", "CHECKSUM_MISMATCH", "ERROR");
            int idx = Math.max(0, values.indexOf(statusFilter));
            app.push(new OptionPickerScreen("筛选校验结果状态", labels, idx, label -> {
                statusFilter = values.get(labels.indexOf(label));
                page = 1;
                loadResult();
            }));
        } else if (key.isChar(',')) {
            if (page > 1) {
                page--;
                loadResult();
            }
        } else if (key.isChar('.')) {
            int totalPages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
            if (page < totalPages) {
                page++;
                loadResult();
            }
        } else if (key.is(Key.Kind.ENTER)) {
            showRecordDetail();
        } else if (key.isCharIgnoreCase('d')) {
            exportReport();
        }
    }

    private void showRecordDetail() {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= records.size()) {
            app.toastError("请先选择一条校验结果");
            return;
        }
        Map<String, Object> r = records.get(idx);
        StringBuilder sb = new StringBuilder();
        sb.append("表名：").append(Ui.dash(r.get("tableName"))).append("\n");
        sb.append("源库行数：").append(Ui.dash(r.get("sourceRows")))
                .append("  目标库行数：").append(Ui.dash(r.get("targetRows"))).append("\n");
        sb.append("状态：").append(Ui.verifyResultText(Ui.str(r.get("status")))).append("\n");
        sb.append("checksum 结论：").append(Ui.checksumVerdict(r)).append("\n");
        sb.append("采样/差异摘要：").append(Ui.checksumSummary(r)).append("\n");
        if (Ui.hasChecksum(r)) {
            sb.append("源库 checksum：").append(Ui.dash(r.get("checksumSource"))).append("\n");
            sb.append("目标库 checksum：").append(Ui.dash(r.get("checksumTarget"))).append("\n");
            sb.append("校验模式：").append(Ui.dash(r.get("checksumMode"))).append("\n");
        }
        sb.append("明细：\n").append(r.get("detail") == null ? "（无）" : r.get("detail")).append("\n");
        app.push(new TextViewerScreen("校验明细 - " + Ui.dash(r.get("tableName")), sb.toString()));
    }

    private void exportReport() {
        if (reportFile == null) {
            loadReport();
        }
        if (reportFile == null) {
            app.toastError("校验报告尚未生成或不存在");
            return;
        }
        ReportFile rf = reportFile;
        app.promptExport("导出校验报告", "目标文件路径：", "./" + rf.getFileName(), target -> {
            app.bean(ReportStore.class).export(rf, target);
            return "报告已导出：" + target;
        });
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        String status = Ui.statusText(taskStatus);
        String head = " 校验任务 #" + verifyTaskId
                + (info == null ? "" : "（迁移任务 #" + info.get("migrateTaskId") + "）")
                + "  状态：" + status;
        if (taskId != null) {
            head += "  关联任务 #" + taskId;
        }
        frame.add(head);
        if (watcher != null && watcher.task() != null) {
            Task t = watcher.task();
            if (t.getProgress() != null && !t.getProgress().isBlank()) {
                frame.add(" 进度：" + t.getProgress());
            }
            if (t.getError() != null && !t.getError().isBlank()) {
                for (String line : Ui.wrapLines("错误：" + t.getError(), frame.width() - 3)) {
                    frame.addColor(" " + line, 31);
                }
            }
        } else if (info != null && info.get("error") != null && !String.valueOf(info.get("error")).isBlank()) {
            frame.addColor(" 错误：" + info.get("error"), 31);
        }
        if (reportFile != null) {
            frame.addColor(" 校验报告：" + reportFile.getFileName() + "（按 D 导出）", 32);
        }
        frame.add("");
        int totalPages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        frame.add(" 筛选状态：" + (statusFilter.isBlank() ? "全部" : Ui.verifyResultText(statusFilter))
                + "  第 " + page + "/" + totalPages + " 页  共 " + total + " 条");
        frame.add("");
        table.render(frame, Math.max(3, frame.remaining()), "（暂无校验结果）");
    }
}
