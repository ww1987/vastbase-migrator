package com.vastbase.migrator.tui;

import com.vastbase.migrator.report.ReportFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 报告中心：HTML 报告列表、筛选、详情与导出。 */
public class ReportScreen extends Screen {

    private String typeFilter = "";
    private List<ReportFile> reports = new ArrayList<>();
    private final TableList table = new TableList(List.of("ID", "关联任务", "类型", "文件名", "生成时间"),
            5, 8, 8, 40, 19);

    @Override
    public String title() {
        return "报告中心";
    }

    @Override
    public String help() {
        return "↑↓ 选择  Enter 详情  F 类型筛选  X 导出  R 刷新  Esc 返回";
    }

    @Override
    public void onEnter() {
        reload();
    }

    @Override
    public void onResume() {
        reload();
    }

    private void reload() {
        try {
            reports = app.bean(ReportStore.class).list(null, typeFilter.isBlank() ? null : typeFilter);
            List<List<String>> data = new ArrayList<>();
            for (ReportFile rf : reports) {
                data.add(List.of(
                        String.valueOf(rf.getId()),
                        String.valueOf(rf.getTaskId()),
                        Ui.dash(rf.getType()),
                        Ui.dash(rf.getFileName()),
                        Ui.formatDateTime(rf.getCreatedAt())));
            }
            table.setRows(data);
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private ReportFile current() {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= reports.size()) {
            app.toastError("请先选择一份报告");
            return null;
        }
        return reports.get(idx);
    }

    @Override
    public void onKey(Key key) {
        if (table.handleKey(key)) {
            return;
        }
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            reload();
        } else if (key.isCharIgnoreCase('f')) {
            List<String> labels = List.of("全部类型", "比对报告 (COMPARE)", "迁移校验报告 (MIGRATE)");
            List<String> values = List.of("", "COMPARE", "MIGRATE");
            int idx = Math.max(0, values.indexOf(typeFilter));
            app.push(new OptionPickerScreen("筛选报告类型", labels, idx, label -> {
                typeFilter = values.get(labels.indexOf(label));
                reload();
            }));
        } else if (key.is(Key.Kind.ENTER)) {
            showDetail();
        } else if (key.isCharIgnoreCase('x')) {
            export();
        }
    }

    private void showDetail() {
        ReportFile rf = current();
        if (rf == null) {
            return;
        }
        Path p = Path.of(rf.getFilePath());
        StringBuilder sb = new StringBuilder();
        sb.append("报告 ID：").append(rf.getId()).append("\n");
        sb.append("关联任务：").append(rf.getTaskId()).append("\n");
        sb.append("类型：").append(Ui.dash(rf.getType())).append("\n");
        sb.append("文件名：").append(Ui.dash(rf.getFileName())).append("\n");
        sb.append("生成时间：").append(Ui.formatDateTime(rf.getCreatedAt())).append("\n");
        sb.append("原文件路径：").append(rf.getFilePath()).append("\n");
        try {
            if (Files.exists(p)) {
                sb.append("文件状态：存在（").append(Files.size(p)).append(" 字节）\n");
            } else {
                sb.append("文件状态：不存在，可能已被移动或清理\n");
            }
        } catch (Exception e) {
            sb.append("文件状态：无法读取\n");
        }
        sb.append("\n按 X 可将该 HTML 报告导出到指定路径。\n");
        app.push(new TextViewerScreen("报告详情 - " + rf.getFileName(), sb.toString())
                .action('x', "导出报告", this::export));
    }

    private void export() {
        ReportFile rf = current();
        if (rf == null) {
            return;
        }
        Path source = Path.of(rf.getFilePath());
        if (!Files.exists(source)) {
            app.toastError("报告原文件不存在，无法导出");
            return;
        }
        app.promptExport("导出报告", "目标文件路径：", "./" + rf.getFileName(), target -> {
            app.bean(ReportStore.class).export(rf, target);
            return "报告已导出：" + target;
        });
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        frame.add(" 报告类型筛选：" + (typeFilter.isBlank() ? "全部" : typeFilter));
        frame.add("");
        table.render(frame, Math.max(3, frame.remaining() - 1), "暂无报告");
    }
}
