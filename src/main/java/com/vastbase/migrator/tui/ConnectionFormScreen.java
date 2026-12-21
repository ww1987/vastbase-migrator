package com.vastbase.migrator.tui;

import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.model.DbConnection;

import java.util.List;
import java.util.function.Consumer;

/** 新增/编辑数据库连接表单，支持测试当前输入。 */
public class ConnectionFormScreen extends FormScreen {

    private final DbConnection editing;

    public ConnectionFormScreen(DbConnection editing) {
        super(buildTitle(editing), buildModel(editing), null);
        this.editing = editing;
        extra('t', "测试连接", this::testCurrent);
    }

    private static String buildTitle(DbConnection editing) {
        return editing == null ? "新增连接" : "编辑连接 #" + editing.getId();
    }

    private static FormModel buildModel(DbConnection editing) {
        boolean isEdit = editing != null;
        FormModel model = new FormModel()
                .add(FormField.text("name", "名称", isEdit ? editing.getName() : "").required())
                .add(FormField.select("role", "角色", List.of(
                        new FormField.Choice("SOURCE", "源库 (SOURCE)"),
                        new FormField.Choice("TARGET", "目标库 (TARGET)")),
                        isEdit ? editing.getRole() : "SOURCE").required())
                .add(FormField.text("host", "主机", isEdit ? editing.getHost() : "").required())
                .add(FormField.intField("port", "端口", String.valueOf(isEdit ? editing.getPort() : 5432), 1, 65535).required())
                .add(FormField.text("database", "数据库", isEdit ? editing.getDatabase() : "").required())
                .add(FormField.text("schema", "schema（比对/迁移目标）",
                        isEdit && editing.getSchema() != null ? editing.getSchema() : "public"))
                .add(FormField.text("username", "用户名", isEdit ? editing.getUsername() : "").required());
        FormField pwd = FormField.password("password", isEdit ? "密码（留空不修改）" : "密码");
        if (!isEdit) {
            pwd.required();
        }
        model.add(pwd);
        return model;
    }

    private DbConnection buildConnection(FormModel m) {
        DbConnection c = new DbConnection();
        c.setName(m.value("name").trim());
        c.setRole(m.value("role"));
        c.setHost(m.value("host").trim());
        c.setPort(m.getInt("port"));
        c.setDatabase(m.value("database").trim());
        c.setSchema(m.value("schema").isBlank() ? "public" : m.value("schema").trim());
        c.setUsername(m.value("username").trim());
        return c;
    }

    @Override
    protected void onSubmit(FormModel m, Consumer<String> errorSink) {
        DbConnection c = buildConnection(m);
        String password = m.value("password");
        boolean isEdit = editing != null;
        app.runBackground(this, "保存连接", () -> {
            ConnectionService service = app.bean(ConnectionService.class);
            if (isEdit) {
                service.update(editing.getId(), c, password == null || password.isEmpty() ? null : password);
            } else {
                service.create(c, password);
            }
            return null;
        }, ok -> {
            app.pop();
            app.toast(isEdit ? "连接已更新" : "连接已创建");
        }, t -> errorSink.accept(TuiApp.userMessage(t)));
    }

    private void testCurrent(FormModel m) {
        DbConnection c = buildConnection(m);
        String password = m.value("password");
        app.runBackground(this, "测试连接", () -> {
            ConnectionService.validateUsername(c.getUsername());
            ConnectionService.validateJdbcParams(c.getHost(), c.getPort(), c.getDatabase());
            String url = ConnectionService.buildJdbcUrl(c.getHost(), c.getPort(), c.getDatabase());
            return app.bean(ConnectionService.class).testConnection(url, c.getUsername(), password);
        }, r -> {
            StringBuilder sb = new StringBuilder();
            sb.append(r.isConnected() ? "连接成功" : "连接失败");
            sb.append("；驱动：").append(Ui.dash(r.getDriverName()));
            sb.append("；版本：").append(Ui.dash(r.getDbVersion()));
            sb.append("；兼容模式：").append(Ui.dash(r.getDbCompatibility()));
            if (r.getWarnings() != null && !r.getWarnings().isEmpty()) {
                sb.append("；警告：").append(String.join("；", r.getWarnings()));
            }
            setInfo(sb.toString());
        }, t -> setError(TuiApp.userMessage(t)));
    }
}
