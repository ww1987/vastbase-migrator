package com.vastbase.migrator.tui;

import java.util.List;
import java.util.function.Supplier;

/** 根屏幕：主菜单。 */
public class MainMenuScreen extends Screen {

    private record Item(String label, String description, Supplier<Screen> factory) {
    }

    private final List<Item> items = List.of(
            new Item("首页仪表盘", "连接、任务、比对差异、校验一致率与迁移产物概览", () -> new DashboardScreen()),
            new Item("连接管理", "源库/目标库连接维护、连通性测试与服务端工具验证", () -> new ConnectionScreen()),
            new Item("比对任务", "发起对象比对、差异明细筛选、定义对比与复检闭环", () -> new CompareScreen()),
            new Item("DDL 补建", "生成/执行补建脚本、条目编辑与重试、快照与脚本导出", () -> new DdlPickerScreen()),
            new Item("数据迁移", "创建迁移任务（预检/表选择）、进度日志与单表重导", () -> new MigrateScreen()),
            new Item("一致性校验", "校验任务列表、结果筛选分页与校验报告导出", () -> new VerifyScreen(null)),
            new Item("报告中心", "比对/迁移校验 HTML 报告浏览与导出", () -> new ReportScreen())
    );

    private int selected = 0;

    @Override
    public String title() {
        return "主菜单";
    }

    @Override
    public String help() {
        return "↑↓ 选择  Enter 进入  Esc 退出";
    }

    @Override
    public void onKey(Key key) {
        int total = items.size() + 1;
        if (key.is(Key.Kind.UP)) {
            selected = (selected - 1 + total) % total;
        } else if (key.is(Key.Kind.DOWN)) {
            selected = (selected + 1) % total;
        } else if (key.is(Key.Kind.ENTER)) {
            if (selected == items.size()) {
                app.requestExit();
            } else {
                app.push(items.get(selected).factory().get());
            }
        } else if (key.is(Key.Kind.ESC)) {
            app.requestExit();
        }
    }

    @Override
    public void render(Frame frame) {
        frame.addBlank();
        frame.addBold("   Vastbase 迁移工作台 — 终端界面");
        frame.add("   源库 / 目标库对象比对、DDL 补建、数据迁移与一致性校验");
        frame.addBlank();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            String line = "   " + (i == selected ? "▸" : " ") + " " + Ui.padRight(item.label(), 12)
                    + "  " + item.description();
            if (i == selected) {
                frame.addReverse(line);
            } else {
                frame.add(line);
            }
        }
        String exitLine = "   " + (selected == items.size() ? "▸" : " ") + " " + Ui.padRight("退出", 12)
                + "  退出终端界面";
        if (selected == items.size()) {
            frame.addReverse(exitLine);
        } else {
            frame.add(exitLine);
        }
        frame.addBlank();
        frame.add("   提示：同一数据目录下 TUI 与 Web 不能同时运行（H2 文件库单进程锁）。");
    }
}
