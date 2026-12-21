package com.vastbase.migrator.tui;

import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.model.DbConnection;

import java.util.ArrayList;
import java.util.List;

/** 连接管理列表。 */
public class ConnectionScreen extends Screen {

    private final TableList table = new TableList(
            List.of("ID", "名称", "角色", "地址", "数据库", "schema", "用户名", "密码", "更新时间"),
            4, 12, 6, 18, 10, 10, 10, 4, 19);
    private List<DbConnection> rows = new ArrayList<>();

    @Override
    public String title() {
        return "连接管理";
    }

    @Override
    public String help() {
        return "↑↓选择 N新增 E编辑 D删除 T测试连接 K工具验证 R刷新 Esc返回";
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
            ConnectionService service = app.bean(ConnectionService.class);
            rows = service.list();
            List<List<String>> data = new ArrayList<>();
            for (DbConnection c : rows) {
                data.add(List.of(
                        String.valueOf(c.getId()),
                        Ui.dash(c.getName()),
                        Ui.dash(Ui.roleText(c.getRole())),
                        Ui.dash(c.getHost()) + ":" + c.getPort(),
                        Ui.dash(c.getDatabase()),
                        Ui.dash(c.getSchema()),
                        Ui.dash(c.getUsername()),
                        c.getPasswordCipher() != null && !c.getPasswordCipher().isEmpty() ? "已设" : "未设",
                        Ui.formatDateTime(c.getUpdatedAt())));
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
        } else if (key.isCharIgnoreCase('n')) {
            app.push(new ConnectionFormScreen(null));
        } else if (key.isCharIgnoreCase('e')) {
            current(c -> app.push(new ConnectionFormScreen(c)));
        } else if (key.isCharIgnoreCase('d')) {
            current(c -> app.confirm("删除连接", "确认删除连接【" + c.getName() + "】？此操作不可恢复。", () -> {
                try {
                    app.bean(ConnectionService.class).delete(c.getId());
                    app.toast("连接已删除");
                    reload();
                } catch (Exception e) {
                    app.toastError(TuiApp.userMessage(e));
                }
            }));
        } else if (key.isCharIgnoreCase('t')) {
            current(c -> app.runBackground(this, "测试连接", () -> app.bean(ConnectionService.class).testSaved(c.getId()),
                    r -> showTestResult(c.getName(), r),
                    t -> app.toastError(TuiApp.userMessage(t))));
        } else if (key.isCharIgnoreCase('k')) {
            app.push(new ToolCheckScreen());
        }
    }

    private void current(java.util.function.Consumer<DbConnection> action) {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= rows.size()) {
            app.toastError("请先选择一条连接");
            return;
        }
        action.accept(rows.get(idx));
    }

    private void showTestResult(String name, ConnectionService.TestResult r) {
        StringBuilder sb = new StringBuilder();
        sb.append("连接：").append(name).append("\n");
        sb.append("结果：").append(r.isConnected() ? "连接成功" : "连接失败").append("\n");
        sb.append("驱动：").append(Ui.dash(r.getDriverName())).append("\n");
        sb.append("版本：").append(Ui.dash(r.getDbVersion())).append("\n");
        sb.append("兼容模式：").append(Ui.dash(r.getDbCompatibility())).append("\n");
        if (r.getWarnings() != null && !r.getWarnings().isEmpty()) {
            sb.append("警告：").append(String.join("；", r.getWarnings())).append("\n");
        }
        app.push(new TextViewerScreen("连接测试结果 - " + name, sb.toString()));
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        int used = table.render(frame, frame.remaining() - 1, "暂无连接，按 N 新增");
        if (used >= 0 && frame.remaining() > 0) {
            frame.add("");
            frame.add(" 共 " + rows.size() + " 个连接");
        }
    }
}
