package com.vastbase.migrator.tui;

import com.vastbase.migrator.compare.CompareQueryService;
import com.vastbase.migrator.compare.RecheckService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 复检闭环视图：指定复检任务展示闭环结果；recheckId 为空时为复检任务选择列表。 */
public class RecheckScreen extends Screen {

    private final Long recheckId;
    private Map<String, Object> view;
    private List<Map<String, Object>> recheckTasks = new ArrayList<>();
    private final TableList picker = new TableList(List.of("复检任务", "原任务", "状态", "创建时间"), 8, 8, 8, 19);

    public RecheckScreen(Long recheckId) {
        this.recheckId = recheckId;
    }

    @Override
    public String title() {
        return recheckId == null ? "复检闭环 - 选择任务" : "复检闭环 #" + recheckId;
    }

    @Override
    public String help() {
        return recheckId == null ? "↑↓ 选择  Enter 查看  R 刷新  Esc 返回" : "R 刷新  Esc 返回";
    }

    @Override
    public void onEnter() {
        reload();
    }

    private void reload() {
        try {
            if (recheckId == null) {
                CompareQueryService q = app.bean(CompareQueryService.class);
                recheckTasks = new ArrayList<>();
                List<List<String>> data = new ArrayList<>();
                for (Map<String, Object> t : q.listTasks()) {
                    if (t.get("recheckOf") != null && "COMPLETED".equals(t.get("status"))) {
                        recheckTasks.add(t);
                        data.add(List.of("#" + t.get("id"), "#" + t.get("recheckOf"),
                                Ui.statusText(Ui.str(t.get("status"))), Ui.formatDateTime(t.get("createdAt"))));
                    }
                }
                picker.resetRows(data);
            } else {
                view = app.bean(RecheckService.class).viewForRecheck(recheckId);
            }
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    @Override
    public void onKey(Key key) {
        if (recheckId == null && picker.handleKey(key)) {
            return;
        }
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            reload();
        } else if (key.is(Key.Kind.ENTER) && recheckId == null) {
            int idx = picker.selectedIndex();
            if (idx >= 0 && idx < recheckTasks.size()) {
                app.push(new RecheckScreen(((Number) recheckTasks.get(idx).get("id")).longValue()));
            }
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        if (recheckId == null) {
            picker.render(frame, frame.remaining() - 1, "暂无已完成的复检任务");
            return;
        }
        if (view == null) {
            frame.add(" （暂无数据）");
            return;
        }
        boolean closed = Boolean.TRUE.equals(view.get("closed"));
        long originalCount = view.get("originalCount") == null ? 0 : ((Number) view.get("originalCount")).longValue();
        long resolvedCount = view.get("resolvedCount") == null ? 0 : ((Number) view.get("resolvedCount")).longValue();
        if (closed) {
            frame.addColor(" 闭环完成：原差异已全部解决，复检未发现新差异", 32);
        } else {
            frame.addColor(" 闭环进行中：原差异 " + originalCount + " 条，已解决 " + resolvedCount + " 条", 33);
        }
        frame.add("");
        frame.addBold(" 原任务差异（原任务 #" + view.get("originalId") + "）");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> originalDiffs = (List<Map<String, Object>>) view.get("originalDiffs");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recheckDiffs = (List<Map<String, Object>>) view.get("recheckDiffs");
        TableList original = new TableList(List.of("对象", "维度", "差异类型", "复检结果"), 30, 10, 12, 8);
        original.setRows(toRows(originalDiffs, true));
        int recheckRows = recheckDiffs == null ? 0 : Math.min(recheckDiffs.size(), 5);
        int budget = Math.max(4, frame.remaining() - 2 - (recheckRows > 0 ? recheckRows + 1 : 0));
        original.render(frame, Math.min(budget, Math.max(2, (originalDiffs == null ? 0 : originalDiffs.size()) + 1)), "（无原任务差异）");
        frame.addBlank();
        frame.addBold(" 复检差异（复检任务 #" + view.get("recheckId") + "，共 "
                + (recheckDiffs == null ? 0 : recheckDiffs.size()) + " 条）");
        TableList other = new TableList(List.of("对象", "维度", "差异类型"), 30, 10, 12);
        other.setRows(recheckDiffs == null ? List.of() : toRows(recheckDiffs, false));
        other.render(frame, Math.max(1, frame.remaining()), "（复检未发现新差异）");
    }

    private List<List<String>> toRows(List<Map<String, Object>> diffs, boolean withResolved) {
        List<List<String>> data = new ArrayList<>();
        if (diffs == null) {
            return data;
        }
        for (Map<String, Object> d : diffs) {
            if (withResolved) {
                data.add(List.of(Ui.dash(d.get("objKey")), Ui.dash(d.get("dimension")),
                        Ui.diffTypeText(Ui.str(d.get("diffType"))),
                        Boolean.TRUE.equals(d.get("resolved")) ? "已解决" : "仍存在"));
            } else {
                data.add(List.of(Ui.dash(d.get("objKey")), Ui.dash(d.get("dimension")),
                        Ui.diffTypeText(Ui.str(d.get("diffType")))));
            }
        }
        return data;
    }
}
