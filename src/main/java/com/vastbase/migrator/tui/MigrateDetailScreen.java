package com.vastbase.migrator.tui;

import com.vastbase.migrator.infra.command.CommandRunner;
import com.vastbase.migrator.migrate.MigrateService;
import com.vastbase.migrator.task.TaskService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 迁移任务详情：表级进度筛选分页、dump/restore 日志、重试/取消/校验。 */
public class MigrateDetailScreen extends Screen {

    private final long migrateTaskId;
    private Map<String, Object> detail;
    private List<Map<String, Object>> tables = new ArrayList<>();
    private List<Map<String, Object>> pageTables = new ArrayList<>();
    private final TableList table = new TableList(
            List.of("表名", "源库行数", "估算大小", "dump", "restore", "错误"),
            28, 10, 10, 8, 8, 24);

    private String keyword = "";
    private String stateFilter = "ALL";
    private int page = 1;
    private static final int PAGE_SIZE = 20;
    private int view = 0; // 0 表级进度 1 dump 日志 2 restore 日志

    private final StringBuilder dumpLog = new StringBuilder();
    private final StringBuilder restoreLog = new StringBuilder();
    private long dumpOffset = 0;
    private long restoreOffset = 0;
    private int dumpScrollBack = 0;
    private int restoreScrollBack = 0;

    public MigrateDetailScreen(long migrateTaskId) {
        this.migrateTaskId = migrateTaskId;
    }

    @Override
    public String title() {
        return "迁移任务 #" + migrateTaskId;
    }

    @Override
    public String help() {
        if (view == 0) {
            return "↑↓选择 ,.翻页 /搜索 F筛选 1/2/3视图 T单表 C取消 B重试 V校验 O结果 R刷新 Esc返回";
        }
        return "↑↓ PgUp PgDn滚动 1/2/3视图 C取消 B重试 V校验 O结果 R刷新 Esc返回";
    }

    @Override
    public void onEnter() {
        reloadProgress();
    }

    @Override
    public void onResume() {
        reloadProgress();
    }

    private void reloadProgress() {
        try {
            detail = app.bean(MigrateService.class).progress(migrateTaskId);
            Object t = detail.get("tables");
            tables = t instanceof List ? castList(t) : new ArrayList<>();
            rebuildTables(false);
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object o) {
        return (List<Map<String, Object>>) o;
    }

    private void rebuildTables() {
        rebuildTables(true);
    }

    private void rebuildTables(boolean resetSelection) {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> t : tables) {
            String name = Ui.str(t.get("tableName"));
            if (name != null && !kw.isEmpty() && !name.toLowerCase().contains(kw)) {
                continue;
            }
            if (!"ALL".equals(stateFilter) && !stateFilter.equals(Ui.tableState(t))) {
                continue;
            }
            filtered.add(t);
        }
        int totalPages = Math.max(1, (filtered.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (page > totalPages) {
            page = totalPages;
        }
        if (page < 1) {
            page = 1;
        }
        int from = (page - 1) * PAGE_SIZE;
        int to = Math.min(filtered.size(), from + PAGE_SIZE);
        pageTables = new ArrayList<>(filtered.subList(from, to));
        List<List<String>> rows = new ArrayList<>();
        for (Map<String, Object> t : pageTables) {
            rows.add(List.of(
                    Ui.dash(t.get("tableName")),
                    Ui.dash(t.get("sourceRows")),
                    Ui.humanSize(Ui.num(t.get("sourceSizeBytes"))),
                    Ui.dash(t.get("dumpStatus")),
                    Ui.dash(t.get("restoreStatus")),
                    Ui.dash(t.get("error"))));
        }
        if (resetSelection) {
            table.resetRows(rows);
        } else {
            table.setRows(rows);
        }
        app.markDirty();
    }

    private boolean active() {
        if (detail == null) {
            return false;
        }
        String ts = Ui.str(detail.get("taskStatus"));
        String step = Ui.str(detail.get("step"));
        return "RUNNING".equals(ts) || "PENDING".equals(ts) || "DUMPING".equals(step) || "RESTORING".equals(step);
    }

    @Override
    public boolean live() {
        return active();
    }

    @Override
    public void onTick() {
        reloadProgress();
        if (view == 1) {
            readLog("dump");
        } else if (view == 2) {
            readLog("restore");
        }
    }

    private void readLog(String file) {
        try {
            CommandRunner.LogChunk chunk = app.bean(MigrateService.class).readLog(migrateTaskId, file,
                    "dump".equals(file) ? dumpOffset : restoreOffset);
            if ("dump".equals(file)) {
                if (chunk.content() != null && !chunk.content().isEmpty()) {
                    dumpLog.append(chunk.content());
                }
                dumpOffset = Math.max(dumpOffset, chunk.offset());
            } else {
                if (chunk.content() != null && !chunk.content().isEmpty()) {
                    restoreLog.append(chunk.content());
                }
                restoreOffset = Math.max(restoreOffset, chunk.offset());
            }
        } catch (Exception e) {
            // 日志文件尚未创建或读取失败时不覆盖主界面，仅提示一次
            app.toastError(TuiApp.userMessage(e));
        }
    }

    @Override
    public void onKey(Key key) {
        if (key.is(Key.Kind.ESC)) {
            app.pop();
            return;
        }
        if (view == 0 && table.handleKey(key)) {
            return;
        }
        if (key.is(Key.Kind.CHAR)) {
            char c = key.ch();
            if (c == '1' || c == '2' || c == '3') {
                view = c - '1';
                if (view == 1) {
                    readLog("dump");
                } else if (view == 2) {
                    readLog("restore");
                }
                app.markDirty();
                return;
            }
        }
        if (key.isCharIgnoreCase('r')) {
            reloadProgress();
            if (view == 1) {
                readLog("dump");
            } else if (view == 2) {
                readLog("restore");
            }
            return;
        }
        if (key.isCharIgnoreCase('c')) {
            cancel();
            return;
        }
        if (key.isCharIgnoreCase('b')) {
            retry();
            return;
        }
        if (key.isCharIgnoreCase('v')) {
            if (detail != null && detail.get("taskId") != null) {
                app.push(new VerifyCreateScreen(migrateTaskId));
            } else {
                app.toastError("请先启动迁移任务");
            }
            return;
        }
        if (key.isCharIgnoreCase('o')) {
            if (detail != null && detail.get("taskId") != null) {
                app.push(new VerifyScreen(migrateTaskId));
            } else {
                app.toastError("该迁移任务尚未启动，暂无校验结果");
            }
            return;
        }
        if (view == 0) {
            handleTablesKey(key);
        } else {
            handleLogKey(key);
        }
    }

    private void handleTablesKey(Key key) {
        if (key.isChar('/')) {
            app.push(new PromptScreen("搜索表名", "表名关键字（留空显示全部）：", keyword, input -> {
                keyword = input == null ? "" : input.trim();
                page = 1;
                rebuildTables();
            }));
        } else if (key.isCharIgnoreCase('f')) {
            List<String> labels = List.of("全部状态", "待处理 (PENDING)", "已完成 (DONE)", "失败 (FAILED)", "未知 (UNKNOWN)");
            List<String> values = List.of("ALL", "PENDING", "DONE", "FAILED", "UNKNOWN");
            int idx = Math.max(0, values.indexOf(stateFilter));
            app.push(new OptionPickerScreen("筛选表级状态", labels, idx, label -> {
                stateFilter = values.get(labels.indexOf(label));
                page = 1;
                rebuildTables();
            }));
        } else if (key.isChar(',')) {
            if (page > 1) {
                page--;
                rebuildTables();
            }
        } else if (key.isChar('.')) {
            long matched = tables.stream().filter(t -> {
                String name = Ui.str(t.get("tableName"));
                String kw = keyword == null ? "" : keyword.trim().toLowerCase();
                boolean okName = name != null && (kw.isEmpty() || name.toLowerCase().contains(kw));
                boolean okState = "ALL".equals(stateFilter) || stateFilter.equals(Ui.tableState(t));
                return okName && okState;
            }).count();
            int totalPages = Math.max(1, (int) ((matched + PAGE_SIZE - 1) / PAGE_SIZE));
            if (page < totalPages) {
                page++;
                rebuildTables();
            }
        } else if (key.isCharIgnoreCase('t')) {
            retrySelectedTable();
        }
    }

    private void handleLogKey(Key key) {
        int step = 10;
        boolean dump = view == 1;
        if (key.is(Key.Kind.UP)) {
            if (dump) {
                dumpScrollBack++;
            } else {
                restoreScrollBack++;
            }
        } else if (key.is(Key.Kind.DOWN)) {
            if (dump) {
                dumpScrollBack = Math.max(0, dumpScrollBack - 1);
            } else {
                restoreScrollBack = Math.max(0, restoreScrollBack - 1);
            }
            if ((dump ? dumpScrollBack : restoreScrollBack) == 0) {
                readLog(dump ? "dump" : "restore");
            }
        } else if (key.is(Key.Kind.PAGE_UP)) {
            if (dump) {
                dumpScrollBack += step;
            } else {
                restoreScrollBack += step;
            }
        } else if (key.is(Key.Kind.PAGE_DOWN)) {
            if (dump) {
                dumpScrollBack = Math.max(0, dumpScrollBack - step);
            } else {
                restoreScrollBack = Math.max(0, restoreScrollBack - step);
            }
        } else if (key.is(Key.Kind.END)) {
            if (dump) {
                dumpScrollBack = 0;
            } else {
                restoreScrollBack = 0;
            }
            readLog(dump ? "dump" : "restore");
        }
    }

    private void cancel() {
        if (detail == null || detail.get("taskId") == null) {
            app.toastError("该迁移任务未关联全局任务或已结束");
            return;
        }
        if (!active()) {
            app.toastError("迁移任务当前不在执行中");
            return;
        }
        Object taskId = detail.get("taskId");
        app.confirm("取消迁移任务", "确认取消迁移任务 #" + migrateTaskId + "？", () -> {
            try {
                app.bean(TaskService.class).cancel(((Number) taskId).longValue());
                app.toast("已请求取消");
                reloadProgress();
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        });
    }

    private void retry() {
        if (detail == null || !Ui.canMigrateRetry(detail)) {
            app.toastError("仅失败或已取消的迁移任务支持断点重试");
            return;
        }
        app.confirm("断点重试", "确认对迁移任务 #" + migrateTaskId + " 执行断点重试？", () -> {
            try {
                long taskId = app.bean(MigrateService.class).retry(migrateTaskId);
                app.toast("已提交断点重试：全局任务 #" + taskId);
                reloadProgress();
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        });
    }

    private void retrySelectedTable() {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= pageTables.size()) {
            app.toastError("请先选择一张表");
            return;
        }
        String tableName = Ui.str(pageTables.get(idx).get("tableName"));
        app.confirm("单表重导", "确认从 staging dump 产物单表重导 " + tableName + "？", () -> {
            try {
                long taskId = app.bean(MigrateService.class).retryTable(migrateTaskId, tableName);
                app.toast("单表重导已提交：全局任务 #" + taskId);
                reloadProgress();
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        });
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        if (detail == null) {
            frame.add(" 正在加载迁移任务进度…");
            return;
        }
        String stepText = Ui.migrateStepText(detail);
        String taskStatus = Ui.str(detail.get("taskStatus"));
        StringBuilder head = new StringBuilder(" 迁移任务 #").append(migrateTaskId)
                .append("  schema：").append(Ui.dash(detail.get("schemaName")))
                .append("  状态：").append(stepText);
        if (detail.get("taskId") != null) {
            head.append("  （全局任务 #").append(detail.get("taskId"))
                    .append(" / ").append(Ui.statusText(taskStatus)).append("）");
        }
        if (Boolean.TRUE.equals(detail.get("processAlive"))) {
            head.append("  [进程存活]");
        }
        frame.add(head.toString());
        frame.add(" 并行度：" + Ui.dash(detail.get("parallelism"))
                + "  覆盖模式：" + (Boolean.TRUE.equals(detail.get("cleanBeforeRestore")) ? "是（清空目标表后导入）" : "否")
                + "  产物大小：" + Ui.humanSize(Ui.num(detail.get("dumpSizeBytes"))));
        frame.add(" dump 时间：" + Ui.formatDateTime(detail.get("dumpStartedAt"))
                + " ~ " + Ui.formatDateTime(detail.get("dumpFinishedAt")));
        frame.add(" restore 时间：" + Ui.formatDateTime(detail.get("restoreStartedAt"))
                + " ~ " + Ui.formatDateTime(detail.get("restoreFinishedAt")));
        String taskError = Ui.str(detail.get("taskError"));
        if (taskError != null && !taskError.isBlank()) {
            for (String line : Ui.wrapLines("错误：" + taskError, frame.width() - 3)) {
                frame.addColor(" " + line, 31);
            }
        }
        frame.add("");
        frame.add((view == 0 ? "[1 表级进度] " : " 1 表级进度  ")
                + (view == 1 ? "[2 dump 日志] " : " 2 dump 日志  ")
                + (view == 2 ? "[3 restore 日志]" : " 3 restore 日志"));
        frame.add("");

        if (view == 0) {
            String kw = keyword == null ? "" : keyword.trim().toLowerCase();
            long matched = tables.stream().filter(t -> {
                String name = Ui.str(t.get("tableName"));
                boolean okName = kw.isEmpty() || (name != null && name.toLowerCase().contains(kw));
                boolean okState = "ALL".equals(stateFilter) || stateFilter.equals(Ui.tableState(t));
                return okName && okState;
            }).count();
            int totalPages = Math.max(1, (int) ((matched + PAGE_SIZE - 1) / PAGE_SIZE));
            frame.add(" 共 " + tables.size() + " 张表，匹配 " + matched + " 张  搜索=" + (kw.isEmpty() ? "无" : keyword)
                    + "  状态=" + stateFilter + "  第 " + page + "/" + totalPages + " 页");
            table.render(frame, Math.max(3, frame.remaining() - 1), "（暂无表级进度，任务启动后生成）");
            return;
        }
        renderLog(frame, view == 1);
    }

    private void renderLog(Frame frame, boolean dump) {
        StringBuilder log = dump ? dumpLog : restoreLog;
        int scrollBack = dump ? dumpScrollBack : restoreScrollBack;
        List<String> lines = Ui.wrapLines(log.toString(), Math.max(10, frame.width() - 3));
        int visible = Math.max(1, frame.remaining() - 1);
        if (lines.isEmpty()) {
            frame.add(" （暂无日志" + (active() ? "，任务运行中会持续追加" : "") + "）");
            return;
        }
        scrollBack = Math.max(0, Math.min(scrollBack, lines.size() - 1));
        if (dump) {
            dumpScrollBack = scrollBack;
        } else {
            restoreScrollBack = scrollBack;
        }
        int end = Math.max(0, lines.size() - scrollBack);
        int start = Math.max(0, end - visible);
        int shown = 0;
        for (int i = start; i < end && shown < visible; i++, shown++) {
            frame.add(" " + lines.get(i));
        }
        while (shown < visible) {
            frame.add("");
            shown++;
        }
        frame.add(" -- 第 " + (start + 1) + "-" + end + " 行 / 共 " + lines.size() + " 行"
                + (scrollBack > 0 ? "（已向上滚动 " + scrollBack + " 行，End 回到末尾）" : "") + " --");
    }
}
