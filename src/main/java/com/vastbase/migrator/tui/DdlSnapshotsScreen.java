package com.vastbase.migrator.tui;

import com.vastbase.migrator.ddl.DdlObjectSnapshotRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 待 DROP 对象定义快照（只读）。 */
public class DdlSnapshotsScreen extends Screen {

    private final long compareTaskId;
    private final TableList table = new TableList(
            List.of("ID", "diffId", "维度", "schema", "对象名", "恢复状态", "捕获时间"),
            5, 6, 10, 10, 24, 10, 19);
    private List<Map<String, Object>> rows = new ArrayList<>();

    public DdlSnapshotsScreen(long compareTaskId) {
        this.compareTaskId = compareTaskId;
    }

    @Override
    public String title() {
        return "对象快照 - 比对任务 #" + compareTaskId;
    }

    @Override
    public String help() {
        return "↑↓ 选择  Enter 查看快照 JSON  R 刷新  Esc 返回";
    }

    @Override
    public void onEnter() {
        reload();
    }

    private static Object get(Map<String, Object> m, String key) {
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private void reload() {
        try {
            rows = app.bean(DdlObjectSnapshotRepository.class).listByTask(compareTaskId);
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> m : rows) {
                data.add(List.of(
                        Ui.dash(get(m, "id")), Ui.dash(get(m, "diff_id")), Ui.dash(get(m, "dimension")),
                        Ui.dash(get(m, "obj_schema")), Ui.dash(get(m, "obj_name")),
                        Ui.dash(get(m, "restore_status")), Ui.formatDateTime(get(m, "captured_at"))));
            }
            table.resetRows(data);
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
                app.toastError("请先选择一条快照");
                return;
            }
            Map<String, Object> m = rows.get(idx);
            StringBuilder sb = new StringBuilder();
            sb.append("diffId：").append(Ui.str(get(m, "diff_id"))).append("\n");
            sb.append("维度：").append(Ui.str(get(m, "dimension"))).append("\n");
            sb.append("对象：").append(Ui.dash(get(m, "obj_schema"))).append(".").append(Ui.dash(get(m, "obj_name"))).append("\n");
            sb.append("恢复状态：").append(Ui.dash(get(m, "restore_status"))).append("\n");
            sb.append("恢复错误：").append(Ui.dash(get(m, "restore_error"))).append("\n");
            sb.append("捕获时间：").append(Ui.formatDateTime(get(m, "captured_at"))).append("\n\n");
            sb.append("--- 快照 JSON ---\n");
            sb.append(get(m, "snapshot_json") == null ? "（无）" : get(m, "snapshot_json"));
            app.push(new TextViewerScreen("快照详情 - #" + get(m, "id"), sb.toString()));
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        table.render(frame, Math.max(3, frame.remaining() - 1), "（暂无对象快照）");
    }
}
