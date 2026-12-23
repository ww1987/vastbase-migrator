package com.vastbase.migrator.tui;

import com.vastbase.migrator.migrate.ExcelTableImportService;
import com.vastbase.migrator.migrate.MigrateService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
        return "↑↓ 选择  空格/Enter 勾选  / 搜索  I 导入Excel  C 清空已选  S 确认  R 刷新  Esc 取消";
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
        } else if (key.isCharIgnoreCase('i')) {
            importExcel();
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

    private void importExcel() {
        app.push(new PromptScreen("导入 Excel 选表",
                "本机 Excel 文件路径（取第一个 sheet 第一列，匹配项覆盖当前已选）：", "", input -> {
                    String raw = input == null ? "" : input.trim();
                    if (raw.isEmpty()) {
                        app.toastError("Excel 文件路径不能为空");
                        return;
                    }
                    Path file;
                    try {
                        file = Path.of(raw).toAbsolutePath();
                    } catch (Exception e) {
                        app.toastError("文件路径非法，请重新输入");
                        return;
                    }
                    if (!Files.isRegularFile(file)) {
                        app.toastError("文件不存在或不是普通文件，请检查路径");
                        return;
                    }
                    String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!lower.endsWith(".xls") && !lower.endsWith(".xlsx")) {
                        app.toastError("仅支持 .xls 或 .xlsx 格式的 Excel 文件");
                        return;
                    }
                    app.runBackground(this, "解析 Excel 并匹配表",
                            () -> app.bean(ExcelTableImportService.class).importFromFile(file, sourceConnId, schemaName),
                            result -> {
                                selected.clear();
                                selected.addAll(result.matched());
                                rebuild();
                                String msg = "已勾选匹配的 " + result.matched().size() + " 张表";
                                if (!result.ignored().isEmpty()) {
                                    msg += "，忽略 " + result.ignored().size() + " 个未匹配项";
                                }
                                app.toast(msg);
                            },
                            t -> app.toastError(TuiApp.userMessage(t)));
                }));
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
