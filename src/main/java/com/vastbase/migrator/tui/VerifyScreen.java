package com.vastbase.migrator.tui;

import com.vastbase.migrator.verify.VerifyService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 一致性校验任务列表。 */
public class VerifyScreen extends Screen {

    private final Long migrateTaskIdFilter;
    private List<Map<String, Object>> rows = new ArrayList<>();
    private final TableList table = new TableList(List.of("校验ID", "迁移任务", "关联任务", "状态", "发起时间"),
            7, 9, 9, 10, 19);

    public VerifyScreen(Long migrateTaskIdFilter) {
        this.migrateTaskIdFilter = migrateTaskIdFilter;
    }

    @Override
    public String title() {
        return migrateTaskIdFilter == null ? "一致性校验" : "一致性校验 - 迁移任务 #" + migrateTaskIdFilter;
    }

    @Override
    public String help() {
        return "↑↓ 选择  Enter 查看结果  R 刷新  Esc 返回";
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
            rows = app.bean(VerifyService.class).listTasks(migrateTaskIdFilter);
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                data.add(List.of(
                        String.valueOf(r.get("id")),
                        String.valueOf(r.get("migrateTaskId")),
                        Ui.dash(r.get("taskId")),
                        Ui.statusText(Ui.str(r.get("status"))),
                        Ui.formatDateTime(r.get("createdAt"))));
            }
            table.setRows(data);
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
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
            reload();
        } else if (key.is(Key.Kind.ENTER)) {
            int idx = table.selectedIndex();
            if (idx < 0 || idx >= rows.size()) {
                app.toastError("请先选择一个校验任务");
                return;
            }
            app.push(new VerifyDetailScreen(((Number) rows.get(idx).get("id")).longValue()));
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        if (migrateTaskIdFilter != null) {
            frame.add(" 仅显示迁移任务 #" + migrateTaskIdFilter + " 发起的校验任务");
        }
        table.render(frame, Math.max(3, frame.remaining() - 1), "暂无校验任务（可在迁移任务详情中按 V 发起校验）");
        if (frame.remaining() > 0) {
            frame.add(" 共 " + rows.size() + " 个校验任务");
        }
    }
}
