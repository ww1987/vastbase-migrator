package com.vastbase.migrator.tui;

import com.vastbase.migrator.compare.CompareQueryService;
import com.vastbase.migrator.compare.CompareService;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.model.DbConnection;
import com.vastbase.migrator.task.TaskService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 比对任务列表。 */
public class CompareScreen extends Screen {

    private final TableList table = new TableList(
            List.of("ID", "源库→目标库", "类型", "状态", "汇总", "创建时间"),
            5, 18, 12, 8, 32, 19);
    private List<Map<String, Object>> rows = new ArrayList<>();
    private Map<String, String> connNames = new LinkedHashMap<>();

    @Override
    public String title() {
        return "比对任务";
    }

    @Override
    public String help() {
        return "↑↓ 选择  Enter 明细  N 发起比对  C 取消  K 复检  V 复检结果  R 刷新  Esc 返回";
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
            rows = app.bean(CompareQueryService.class).listTasks();
            Map<String, String> names = new LinkedHashMap<>();
            for (DbConnection c : app.bean(ConnectionService.class).list()) {
                names.put(String.valueOf(c.getId()), c.getName());
            }
            connNames = names;
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                String source = connNames.getOrDefault(String.valueOf(r.get("sourceConnId")), "#" + r.get("sourceConnId"));
                String target = connNames.getOrDefault(String.valueOf(r.get("targetConnId")), "#" + r.get("targetConnId"));
                String type = r.get("recheckOf") != null ? "复检(原#" + r.get("recheckOf") + ")" : "比对";
                data.add(List.of(
                        String.valueOf(r.get("id")),
                        source + "→" + target,
                        type,
                        Ui.statusText(Ui.str(r.get("status"))),
                        Ui.summaryBrief(Ui.str(r.get("summary"))),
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
            app.toastError("请先选择一条比对任务");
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
        } else if (key.is(Key.Kind.ENTER)) {
            Map<String, Object> row = current();
            if (row != null) {
                app.push(new CompareDetailScreen(((Number) row.get("id")).longValue()));
            }
        } else if (key.isCharIgnoreCase('n')) {
            openCreate();
        } else if (key.isCharIgnoreCase('c')) {
            Map<String, Object> row = current();
            if (row == null) {
                return;
            }
            if (!"RUNNING".equals(row.get("status")) && !"PENDING".equals(row.get("status"))) {
                app.toastError("仅排队中/执行中的比对任务可取消");
                return;
            }
            Object taskId = row.get("taskId");
            if (taskId == null) {
                app.toastError("该比对任务未关联全局任务");
                return;
            }
            app.confirm("取消比对任务", "确认取消比对任务 #" + row.get("id") + "？", () -> {
                try {
                    app.bean(TaskService.class).cancel(((Number) taskId).longValue());
                    app.toast("已请求取消");
                    reload();
                } catch (Exception e) {
                    app.toastError(TuiApp.userMessage(e));
                }
            });
        } else if (key.isCharIgnoreCase('k')) {
            Map<String, Object> row = current();
            if (row == null) {
                return;
            }
            if (!"COMPLETED".equals(row.get("status")) || row.get("recheckOf") != null) {
                app.toastError("仅已完成的非复检比对任务可发起复检");
                return;
            }
            app.confirm("复检确认", "对任务 #" + row.get("id") + " 发起复检？将创建新比对任务并入队执行。", () -> {
                try {
                    CompareService.CreatedTask created = app.bean(CompareService.class)
                            .createRecheck(((Number) row.get("id")).longValue());
                    app.toast("复检任务已提交：比对任务 #" + created.compareTaskId());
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
            if (row.get("recheckOf") == null) {
                app.toastError("请选择复检任务查看闭环结果");
                return;
            }
            if (!"COMPLETED".equals(row.get("status"))) {
                app.toastError("复检任务尚未完成");
                return;
            }
            app.push(new RecheckScreen(((Number) row.get("id")).longValue()));
        }
    }

    private void openCreate() {
        List<DbConnection> conns;
        try {
            conns = app.bean(ConnectionService.class).list();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
            return;
        }
        if (conns.isEmpty()) {
            app.toastError("请先在连接管理中创建源库与目标库连接");
            return;
        }
        List<FormField.Choice> choices = conns.stream()
                .map(c -> new FormField.Choice(String.valueOf(c.getId()),
                        c.getName() + "（" + Ui.roleText(c.getRole()) + " " + c.getHost() + ":" + c.getPort() + "）"))
                .toList();
        FormModel model = new FormModel()
                .add(FormField.select("sourceConnId", "源库连接", choices, null).required())
                .add(FormField.select("targetConnId", "目标库连接", choices, null).required());
        FormScreen form = new FormScreen("发起比对", model, (m, errorSink) -> {
            long sourceId = Long.parseLong(m.value("sourceConnId"));
            long targetId = Long.parseLong(m.value("targetConnId"));
            if (sourceId == targetId) {
                errorSink.accept("源库与目标库不能相同");
                return;
            }
            app.runBackground(topOwner(), "提交比对任务", () -> app.bean(CompareService.class)
                            .createCompareTask(sourceId, targetId),
                    created -> {
                        app.pop();
                        reload();
                        app.toast("比对任务已提交：比对任务 #" + created.compareTaskId() + "，全局任务 #" + created.taskId());
                        app.push(new CompareDetailScreen(created.compareTaskId()));
                    },
                    t -> errorSink.accept(TuiApp.userMessage(t)));
        });
        app.push(form);
    }

    private Screen topOwner() {
        return app.top();
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        table.render(frame, frame.remaining() - 1, "暂无比对任务，按 N 发起比对");
        if (frame.remaining() > 0) {
            frame.add(" 共 " + rows.size() + " 个比对任务");
        }
    }
}
