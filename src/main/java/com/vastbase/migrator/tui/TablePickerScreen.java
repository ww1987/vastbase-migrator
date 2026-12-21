package com.vastbase.migrator.tui;

import com.vastbase.migrator.migrate.MigrateService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** 迁移表多选屏：支持关键字过滤、跨过滤保留已选。 */
public class TablePickerScreen extends Screen {

    private final long sourceConnId;
    private final String schemaName;
    private final Consumer<List<String>> onConfirm;
    private final Set<String> selected;
    private List<Map<String, Object>> allTables = new ArrayList<>();
    private List<Map<String, Object>> filtered = new ArrayList<>();
    private String keyword = "";
    private boolean loading = true;
    private String error;
    private final TableList table = new TableList(List.of("选", "表名", "大小"), 3, 44, 12);

    public TablePickerScreen(long sourceConnId, String schemaName, List<String> initialSelected,
                             Consumer<List<String>> onConfirm) {
        this.sourceConnId = sourceConnId;
        this.schemaName = schemaName;
        this.onConfirm = onConfirm;
        this.selected = new LinkedHashSet<>(initialSelected == null ? List.of() : initialSelected);
    }

    @Override
    public String title() {
        return "选择迁移表 - " + schemaName;
    }

    @Override
    public String help() {
        return "↑↓ 选择  空格/Enter 勾选  / 搜索  C 清空已选  S 确认  R 刷新  Esc 取消";
    }

    @Override
    public void onEnter() {
        load();
    }

    private void load() {
        loading = true;
        error = null;
        app.markDirty();
        app.runBackground(this, "加载源库表列表", ()
                        -> app.bean(MigrateService.class).listSourceTables(sourceConnId, schemaName),
                rows -> {
                    loading = false;
                    allTables = rows == null ? new ArrayList<>() : new ArrayList<>(rows);
                    allTables.sort(Comparator.comparing(m -> Ui.str(m.get("tableName"))));
                    Set<String> names = new LinkedHashSet<>();
                    for (Map<String, Object> m : allTables) {
                        names.add(Ui.str(m.get("tableName")));
                    }
                    selected.retainAll(names);
                    rebuild();
                },
                t -> {
                    loading = false;
                    allTables = new ArrayList<>();
                    error = TuiApp.userMessage(t);
                    rebuild();
                });
    }

    private void rebuild() {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        filtered = new ArrayList<>();
        List<List<String>> data = new ArrayList<>();
        for (Map<String, Object> m : allTables) {
            String name = Ui.str(m.get("tableName"));
            if (name == null) {
                continue;
            }
            if (!kw.isEmpty() && !name.toLowerCase().contains(kw)) {
                continue;
            }
            filtered.add(m);
            data.add(List.of(selected.contains(name) ? "[x]" : "[ ]", name,
                    Ui.humanSize(Ui.num(m.get("sizeBytes")))));
        }
        table.resetRows(data);
        app.markDirty();
    }

    @Override
    public void onKey(Key key) {
        if (table.handleKey(key)) {
            return;
        }
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            load();
        } else if (key.isChar('/')) {
            app.push(new PromptScreen("搜索表名", "表名关键字（留空显示全部）：", keyword, input -> {
                keyword = input == null ? "" : input.trim();
                rebuild();
            }));
        } else if (key.isChar(' ') || key.is(Key.Kind.ENTER)) {
            toggleCurrent();
        } else if (key.isCharIgnoreCase('c')) {
            selected.clear();
            rebuild();
        } else if (key.isCharIgnoreCase('s')) {
            List<String> picked = new ArrayList<>(selected);
            app.pop();
            onConfirm.accept(picked);
        }
    }

    private void toggleCurrent() {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= filtered.size()) {
            return;
        }
        String name = Ui.str(filtered.get(idx).get("tableName"));
        if (name == null) {
            return;
        }
        if (!selected.remove(name)) {
            selected.add(name);
        }
        rebuild();
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        frame.add(" 源库连接 #" + sourceConnId + "  schema：" + schemaName
                + "  已选 " + selected.size() + " 张  源库共 " + allTables.size() + " 张  当前匹配 " + filtered.size() + " 张");
        if (!keyword.isBlank()) {
            frame.add(" 搜索关键字：" + keyword);
        }
        frame.add("");
        if (loading) {
            frame.add(" 正在加载源库表列表…");
            return;
        }
        if (error != null) {
            frame.addColor(" " + error, 31);
            return;
        }
        table.render(frame, Math.max(3, frame.remaining() - 2), "未匹配到任何表");
        if (frame.remaining() > 0) {
            frame.add("");
            frame.add(" 提示：不勾选任何表时默认迁移该 schema 下全部表");
        }
    }
}
