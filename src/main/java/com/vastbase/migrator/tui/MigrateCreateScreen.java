package com.vastbase.migrator.tui;

import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.migrate.MigrateService;
import com.vastbase.migrator.model.DbConnection;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 新建迁移任务表单 + 预检。 */
public class MigrateCreateScreen extends FormScreen {

    private List<String> selectedTables = new ArrayList<>();

    public MigrateCreateScreen() {
        super("新建迁移任务", buildEmptyModel(), null);
        extra('l', "选择迁移表", this::openTablePicker);
    }

    private static FormModel buildEmptyModel() {
        return new FormModel()
                .add(FormField.select("sourceConnId", "源库连接", List.of(), null).required())
                .add(FormField.select("targetConnId", "目标库连接", List.of(), null).required())
                .add(FormField.text("schemaName", "schema", "").required())
                .add(FormField.text("tables", "迁移表", "未选择（迁移该 schema 下全部表）").readOnly())
                .add(FormField.intField("parallelism", "并行度", "8", 1, 16).required())
                .add(FormField.bool("cleanBeforeRestore", "覆盖模式", true));
    }

    @Override
    public void onEnter() {
        try {
            List<DbConnection> connections = app.bean(ConnectionService.class).list();
            List<FormField.Choice> choices = connections.stream()
                    .map(c -> new FormField.Choice(String.valueOf(c.getId()),
                            c.getName() + "（" + Ui.roleText(c.getRole()) + " " + c.getHost() + ":" + c.getPort() + "）"))
                    .toList();
            FormField source = model().field("sourceConnId");
            source.choices.clear();
            source.choices.addAll(choices);
            source.value = choices.isEmpty() ? "" : choices.get(0).value();
            FormField target = model().field("targetConnId");
            target.choices.clear();
            target.choices.addAll(choices);
            target.value = choices.isEmpty() ? "" : choices.get(0).value();
            if (connections.isEmpty()) {
                setError("请先在连接管理中创建源库与目标库连接");
            }
        } catch (Exception e) {
            setError(TuiApp.userMessage(e));
        }
    }

    private void openTablePicker(FormModel m) {
        String connRaw = m.value("sourceConnId");
        String schema = m.value("schemaName").trim();
        if (connRaw == null || connRaw.isBlank()) {
            setError("请先选择源库连接");
            return;
        }
        if (schema.isEmpty()) {
            setError("请先填写 schema，再选择迁移表");
            return;
        }
        long sourceConnId = Long.parseLong(connRaw);
        app.push(new TablePickerScreen(sourceConnId, schema, selectedTables, picked -> {
            selectedTables = new ArrayList<>(picked);
            updateTablesField();
            app.markDirty();
        }));
    }

    private void updateTablesField() {
        String text;
        if (selectedTables.isEmpty()) {
            text = "未选择（迁移该 schema 下全部表）";
        } else {
            String joined = String.join(", ", selectedTables);
            text = "已选 " + selectedTables.size() + " 张：" + joined;
        }
        model().set("tables", text);
    }

    @Override
    protected void onSubmit(FormModel m, Consumer<String> errorSink) {
        String sourceRaw = m.value("sourceConnId");
        String targetRaw = m.value("targetConnId");
        if (sourceRaw.equals(targetRaw)) {
            errorSink.accept("源库与目标库不能相同");
            return;
        }
        long sourceId = Long.parseLong(sourceRaw);
        long targetId = Long.parseLong(targetRaw);
        String schema = m.value("schemaName").trim();
        Integer parallelism = m.getInt("parallelism");
        boolean clean = m.getBool("cleanBeforeRestore");
        List<String> selected = new ArrayList<>(selectedTables);
        app.runBackground(this, "预检并创建迁移任务", () -> app.bean(MigrateService.class)
                        .create(sourceId, targetId, schema, selected, List.of(), parallelism, clean),
                result -> {
                    if (!result.passed()) {
                        StringBuilder sb = new StringBuilder("预检未通过，请修正后重试：\n\n");
                        result.items().forEach(item -> sb.append(item.passed() ? "[通过] " : "[未通过] ")
                                .append(item.check()).append("：").append(item.detail()).append("\n"));
                        setError("预检未通过");
                        app.push(new TextViewerScreen("迁移预检结果 - 未通过", sb.toString()));
                        return;
                    }
                    long id = result.migrateTaskId();
                    app.pop();
                    app.toast("预检通过，迁移任务已创建 #" + id);
                    app.push(new MigrateDetailScreen(id));
                },
                t -> errorSink.accept(TuiApp.userMessage(t)));
    }
}
