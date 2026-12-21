package com.vastbase.migrator.tui;

import com.vastbase.migrator.ddl.DdlFileService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** DDL 补建批次总览。 */
public class DdlScreen extends Screen {

    private final long compareTaskId;
    private List<Map<String, Object>> items = new ArrayList<>();
    private final List<Batch> batches = new ArrayList<>();
    private final TableList table = new TableList(List.of("批次", "对象类型", "条数", "状态"), 6, 34, 6, 16);

    private record Batch(int batchNo, String objType, List<Map<String, Object>> items) {
    }

    public DdlScreen(long compareTaskId) {
        this.compareTaskId = compareTaskId;
    }

    @Override
    public String title() {
        return "DDL 补建 - 比对任务 #" + compareTaskId;
    }

    @Override
    public String help() {
        return "↑↓选择 Enter批次 G生成脚本 X执行补建 S快照 R刷新 Esc返回";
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
            items = app.bean(DdlFileService.class).list(compareTaskId);
            Map<Integer, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
            for (Map<String, Object> it : items) {
                int batchNo = it.get("batchNo") == null ? 0 : ((Number) it.get("batchNo")).intValue();
                grouped.computeIfAbsent(batchNo, k -> new ArrayList<>()).add(it);
            }
            batches.clear();
            List<Integer> keys = new ArrayList<>(grouped.keySet());
            keys.sort(Integer::compareTo);
            List<List<String>> rows = new ArrayList<>();
            for (Integer key : keys) {
                List<Map<String, Object>> list = grouped.get(key);
                String objType = Ui.dash(list.get(0).get("objType"));
                batches.add(new Batch(key, objType, list));
                rows.add(List.of(String.valueOf(key), objType, String.valueOf(list.size()), Ui.ddlBatchStatus(list)));
            }
            table.setRows(rows);
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private int countStatus(String status) {
        int n = 0;
        for (Map<String, Object> it : items) {
            Object s = it.get("execStatus");
            if (status == null ? (s == null || String.valueOf(s).isBlank()) : status.equals(s)) {
                n++;
            }
        }
        return n;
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
            if (idx >= 0 && idx < batches.size()) {
                Batch b = batches.get(idx);
                app.push(new DdlBatchScreen(compareTaskId, b.batchNo(), b.objType()));
            }
        } else if (key.isCharIgnoreCase('g')) {
            if (!items.isEmpty()) {
                app.toastError("补建脚本已存在，无需重复生成");
                return;
            }
            try {
                long taskId = app.bean(DdlFileService.class).generateAsTask(compareTaskId);
                app.push(new TaskRunScreen("DDL 脚本生成", taskId));
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        } else if (key.isCharIgnoreCase('x')) {
            if (countStatus(null) == 0) {
                app.toastError("没有待执行的补建条目");
                return;
            }
            try {
                long taskId = app.bean(DdlFileService.class).executeAsTask(compareTaskId);
                app.push(new TaskRunScreen("DDL 补建执行", taskId));
            } catch (Exception e) {
                app.toastError(TuiApp.userMessage(e));
            }
        } else if (key.isCharIgnoreCase('s')) {
            app.push(new DdlSnapshotsScreen(compareTaskId));
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        int failed = countStatus("FAILED");
        int success = countStatus("SUCCESS");
        int manual = countStatus("MANUAL");
        frame.add(" 条目：" + items.size() + "  未执行：" + countStatus(null) + "  成功：" + success
                + "  失败：" + failed + "  人工处理：" + manual);
        if (items.isEmpty()) {
            frame.add(" 尚未生成补建脚本，按 G 生成补建脚本");
        }
        if (manual > 0) {
            frame.addColor(" 存在 " + manual + " 条无法安全自动处理的条目，已标记为人工处理，请查看对应条目的指导说明", 33);
        }
        if (failed > 0) {
            frame.addColor(" 存在 " + failed + " 条执行失败条目，进入批次可按 T 重试或 E 编辑", 31);
        }
        frame.add("");
        int used = table.render(frame, Math.max(3, frame.remaining() - 1), "（暂无补建条目）");
        if (used > 0 && frame.remaining() > 0) {
            frame.add(" 共 " + batches.size() + " 个批次");
        }
    }
}
