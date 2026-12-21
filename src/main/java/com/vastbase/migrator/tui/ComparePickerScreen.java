package com.vastbase.migrator.tui;

import com.vastbase.migrator.compare.CompareQueryService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/** 已完成比对任务选择器（供 DDL 补建入口等使用）。 */
public class ComparePickerScreen extends Screen {

    private final String screenTitle;
    private final LongConsumer onPick;
    private final TableList table = new TableList(List.of("ID", "已完成比对任务", "创建时间"), 8, 56, 19);
    private List<Map<String, Object>> tasks = new ArrayList<>();

    public ComparePickerScreen(String title, LongConsumer onPick) {
        this.screenTitle = title;
        this.onPick = onPick;
    }

    @Override
    public String title() {
        return screenTitle;
    }

    @Override
    public String help() {
        return "↑↓ 选择  Enter 确认  R 刷新  Esc 返回";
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
            tasks = new ArrayList<>();
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> t : app.bean(CompareQueryService.class).listTasks()) {
                if (!"COMPLETED".equals(t.get("status"))) {
                    continue;
                }
                tasks.add(t);
                String brief = Ui.summaryBrief(Ui.str(t.get("summary")));
                data.add(List.of("#" + t.get("id"), brief.isEmpty() ? "（无摘要）" : brief,
                        Ui.formatDateTime(t.get("createdAt"))));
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
            if (idx >= 0 && idx < tasks.size()) {
                pick(((Number) tasks.get(idx).get("id")).longValue());
            }
        }
    }

    protected void pick(long compareTaskId) {
        onPick.accept(compareTaskId);
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        table.render(frame, frame.remaining() - 1, "暂无已完成的比对任务");
    }
}
