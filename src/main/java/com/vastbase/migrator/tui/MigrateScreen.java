package com.vastbase.migrator.tui;

import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.migrate.MigrateService;
import com.vastbase.migrator.model.DbConnection;
import com.vastbase.migrator.task.TaskService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 数据迁移任务列表。 */
public class MigrateScreen extends Screen {

    private final TableList table = new TableList(
            List.of("ID", "源库→目标库", "schema", "并行", "步骤", "产物大小", "创建时间"),
            5, 18, 10, 4, 8, 10, 19);
    private List<Map<String, Object>> rows = new ArrayList<>();
    private Map<String, String> connNames = new LinkedHashMap<>();

    @Override
    public String title() {
        return "数据迁移";
    }

    @Override
    public String help() {
        return "↑↓选择 Enter详情 N新建 S启动 C取消 T重试 V校验 L结果 R刷新 Esc返回";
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
            rows = app.bean(MigrateService.class).list();
            Map<String, String> names = new LinkedHashMap<>();
            for (DbConnection c : app.bean(ConnectionService.class).list()) {
                names.put(String.valueOf(c.getId()), c.getName());
            }
            connNames = names;
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                String source = connNames.getOrDefault(String.valueOf(r.get("sourceConnId")), "#" + r.get("sourceConnId"));
                String target = connNames.getOrDefault(String.valueOf(r.get("targetConnId")), "#" + r.get("targetConnId"));
                data.add(List.of(
                        String.valueOf(r.get("id")),
                        source + "→" + target,
                        Ui.dash(r.get("schemaName")),
                        Ui.dash(r.get("parallelism")),
                        Ui.migrateStepText(r),
                        Ui.humanSize(Ui.num(r.get("dumpSizeBytes"))),
                        Ui.formatDateTime(r.get("createdAt"))));
            }
            table.setRows(data);
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private Map<String, Object> current() {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= rows.size()) {
            app.toastError("请先选择一条迁移任务");
            return null;
        }
        return rows.get(idx);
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
        } else if (key.isCharIgnoreCase('n')) {
            app.push(new MigrateCreateScreen());
        } else if (key.is(Key.Kind.ENTER)) {
            Map<String, Object> row = current();
            if (row != null) {
                app.push(new MigrateDetailScreen(((Number) row.get("id")).longValue()));
            }
        } else if (key.isCharIgnoreCase('s')) {
            Map<String, Object> row = current();
            if (row == null) {
                return;
            }
            if (row.get("taskId") != null) {
                app.toastError("该迁移任务已启动，如需重跑请使用断点重试");
                return;
            }
            try {
                long taskId = app.bean(MigrateService.class).start(((Number) row.get("id")).longValue());
                app.toast("迁移任务已启动：全局任务 #" + taskId);
                reload();
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        } else if (key.isCharIgnoreCase('c')) {
            Map<String, Object> row = current();
            if (row == null) {
                return;
            }
            if (!Ui.isMigrateActive(row) || row.get("taskId") == null) {
                app.toastError("该迁移任务当前不在执行中");
                return;
            }
            Object taskId = row.get("taskId");
            app.confirm("取消迁移任务", "确认取消迁移任务 #" + row.get("id") + "？", () -> {
                try {
                    app.bean(TaskService.class).cancel(((Number) taskId).longValue());
                    app.toast("已请求取消");
                    reload();
                } catch (Exception e) {
                    app.toastError(TuiApp.userMessage(e));
                }
            });
        } else if (key.isCharIgnoreCase('t')) {
            Map<String, Object> row = current();
            if (row == null) {
                return;
            }
            if (!Ui.canMigrateRetry(row)) {
                app.toastError("仅失败或已取消的迁移任务支持断点重试");
                return;
            }
            app.confirm("断点重试", "确认对迁移任务 #" + row.get("id") + " 执行断点重试？", () -> {
                try {
                    long taskId = app.bean(MigrateService.class).retry(((Number) row.get("id")).longValue());
                    app.toast("已提交断点重试：全局任务 #" + taskId);
                    reload();
                } catch (Exception e) {
                    app.toastError(TuiApp.userMessage(e));
                }
            });
        } else if (key.isCharIgnoreCase('v')) {
            Map<String, Object> row = current();
            if (row == null) {
                return;
            }
            if (!"DONE".equals(row.get("step"))) {
                app.toastError("仅已完成（DONE）的迁移任务可在列表发起校验");
                return;
            }
            app.push(new VerifyCreateScreen(((Number) row.get("id")).longValue()));
        } else if (key.isCharIgnoreCase('l')) {
            Map<String, Object> row = current();
            if (row == null) {
                return;
            }
            if (row.get("taskId") == null) {
                app.toastError("该迁移任务尚未启动，暂无校验结果");
                return;
            }
            app.push(new VerifyScreen(((Number) row.get("id")).longValue()));
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        table.render(frame, Math.max(3, frame.remaining() - 1), "暂无迁移任务，按 N 新建迁移任务");
        if (frame.remaining() > 0) {
            frame.add(" 共 " + rows.size() + " 个迁移任务");
        }
    }
}
