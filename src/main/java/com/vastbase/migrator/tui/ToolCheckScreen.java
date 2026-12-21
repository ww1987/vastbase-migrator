package com.vastbase.migrator.tui;

import com.vastbase.migrator.infra.tool.ToolCheckService;
import com.vastbase.migrator.infra.tool.ToolSettingsService;

import java.util.List;

/** 服务端工具验证与部署路径设置。 */
public class ToolCheckScreen extends Screen {

    private ToolCheckService.CheckResponse result;
    private boolean loading;
    private String error;

    @Override
    public String title() {
        return "服务端工具验证";
    }

    @Override
    public String help() {
        return "S 设置部署路径  R 重新验证  Esc 返回";
    }

    @Override
    public void onEnter() {
        reload();
    }

    private void reload() {
        loading = true;
        error = null;
        app.markDirty();
        app.runBackground(this, "验证服务端工具", () -> app.bean(ToolCheckService.class).checkAll(),
                resp -> {
                    loading = false;
                    result = resp;
                    app.markDirty();
                },
                t -> {
                    loading = false;
                    error = TuiApp.userMessage(t);
                    app.markDirty();
                });
    }

    @Override
    public void onKey(Key key) {
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            reload();
        } else if (key.isCharIgnoreCase('s')) {
            String current = result == null || result.vastbaseHome() == null ? "" : result.vastbaseHome();
            app.push(new PromptScreen("设置数据库部署路径", "Vastbase 安装目录（GAUSSHOME，留空保存则恢复自动查找）：", current, input -> {
                String home = input == null ? "" : input.trim();
                app.runBackground(this, "保存部署路径并验证", () -> {
                    ToolSettingsService settings = app.bean(ToolSettingsService.class);
                    settings.save(home.isEmpty() ? null : home);
                    return app.bean(ToolCheckService.class).checkAll();
                }, resp -> {
                    result = resp;
                    app.toast("部署路径已保存并完成验证");
                    app.markDirty();
                }, t -> app.toastError(TuiApp.userMessage(t)));
            }));
        }
    }

    @Override
    public void render(Frame frame) {
        if (loading && result == null) {
            frame.addBlank();
            frame.add(" 正在验证服务端工具，请稍候…");
            return;
        }
        if (error != null) {
            frame.addBlank();
            frame.addColor(" " + error, 31);
            return;
        }
        if (result == null) {
            frame.add(" 暂无结果，按 R 重新验证");
            return;
        }
        frame.add("");
        frame.add(" 当前平台：" + Ui.dash(result.platform()));
        frame.add(" 数据库部署路径(GAUSSHOME)：" + (result.vastbaseHome() == null || result.vastbaseHome().isBlank()
                ? "（自动查找：GAUSSHOME 环境变量 → 内置 tools → 系统 PATH）" : result.vastbaseHome()));
        frame.add("");
        List<String> headers = List.of("工具", "状态", "来源", "路径", "版本输出", "说明");
        TableList table = new TableList(headers, 6, 6, 12, 26, 16, 28);
        table.setRows(result.tools().stream().map(t -> List.of(
                Ui.dash(t.name()), t.available() ? "可用" : "不可用", Ui.dash(t.source()),
                Ui.dash(t.path()), Ui.dash(t.version()), Ui.dash(t.message()))).toList());
        table.render(frame, Math.min(frame.remaining(), 8), "（无工具信息）");
        boolean unavailable = result.tools().stream().anyMatch(t -> !t.available());
        if (unavailable) {
            frame.addBlank();
            frame.addColor(" 存在不可用的工具，请按说明检查 GAUSSHOME/显式路径、执行权限或依赖库", 31);
        } else {
            frame.addBlank();
            frame.addColor(" 全部工具可用", 32);
        }
    }
}
