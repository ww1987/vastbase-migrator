package com.vastbase.migrator.tui;

import com.vastbase.migrator.ddl.DdlFileService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** DDL 单个批次的条目列表与操作。 */
public class DdlBatchScreen extends Screen {

    private final long compareTaskId;
    private final int batchNo;
    private final String objType;
    private List<Map<String, Object>> items = new ArrayList<>();
    private final TableList table = new TableList(
            List.of("ID", "阶段", "对象", "状态", "编辑", "SQL摘要", "备注"),
            6, 6, 22, 8, 4, 30, 10);

    public DdlBatchScreen(long compareTaskId, int batchNo, String objType) {
        this.compareTaskId = compareTaskId;
        this.batchNo = batchNo;
        this.objType = objType;
    }

    @Override
    public String title() {
        return "DDL 批次 " + batchNo + " - " + objType;
    }

    @Override
    public String help() {
        return "↑↓选择 Enter详情 E编辑 T重试 V预览脚本 X导出脚本 R刷新 Esc返回";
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
            List<Map<String, Object>> all = app.bean(DdlFileService.class).list(compareTaskId);
            items = new ArrayList<>();
            List<List<String>> data = new ArrayList<>();
            for (Map<String, Object> it : all) {
                if (it.get("batchNo") == null || ((Number) it.get("batchNo")).intValue() != batchNo) {
                    continue;
                }
                items.add(it);
                data.add(List.of(
                        Ui.dash(it.get("id")),
                        Ui.phaseText(Ui.str(it.get("phase"))),
                        Ui.dash(it.get("objType")),
                        Ui.ddlExecText(Ui.str(it.get("execStatus"))),
                        Boolean.TRUE.equals(it.get("edited")) ? "已编" : "",
                        Ui.dash(it.get("sqlText")),
                        Ui.dash(it.get("remark"))));
            }
            table.resetRows(data);
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private Map<String, Object> current() {
        int idx = table.selectedIndex();
        if (idx < 0 || idx >= items.size()) {
            app.toastError("请先选择一条 DDL 条目");
            return null;
        }
        return items.get(idx);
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
            showDetail();
        } else if (key.isCharIgnoreCase('e')) {
            edit();
        } else if (key.isCharIgnoreCase('t')) {
            retry();
        } else if (key.isCharIgnoreCase('v')) {
            downloadAndShow();
        } else if (key.isCharIgnoreCase('x')) {
            exportScript();
        }
    }

    private void showDetail() {
        Map<String, Object> it = current();
        if (it == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("ID：").append(it.get("id")).append("\n");
        sb.append("diffId：").append(Ui.dash(it.get("diffId"))).append("\n");
        sb.append("批次：").append(it.get("batchNo")).append("\n");
        sb.append("阶段：").append(Ui.phaseText(Ui.str(it.get("phase")))).append("\n");
        sb.append("对象：").append(Ui.dash(it.get("objType"))).append("\n");
        sb.append("执行状态：").append(Ui.ddlExecText(Ui.str(it.get("execStatus")))).append("\n");
        sb.append("已编辑：").append(Boolean.TRUE.equals(it.get("edited")) ? "是" : "否").append("\n");
        sb.append("staging 路径：").append(Ui.dash(it.get("stagingPath"))).append("\n");
        sb.append("备注：").append(Ui.dash(it.get("remark"))).append("\n");
        sb.append("错误：").append(Ui.dash(it.get("execError"))).append("\n\n");
        sb.append("--- DDL 语句 ---\n").append(it.get("sqlText") == null ? "" : it.get("sqlText")).append("\n");
        app.push(new TextViewerScreen("DDL 条目 #" + it.get("id"), sb.toString()));
    }

    private void edit() {
        Map<String, Object> it = current();
        if (it == null) {
            return;
        }
        long ddlId = ((Number) it.get("id")).longValue();
        String sql = Ui.str(it.get("sqlText"));
        app.push(new TextEditScreen("编辑 DDL #" + ddlId + "（仅允许 1 条语句）", sql, (text, errorSink) -> {
            try {
                app.bean(DdlFileService.class).replace(compareTaskId, ddlId, text);
                app.pop();
                app.toast("DDL 已替换（标记为已编辑）");
                reload();
            } catch (Exception e) {
                errorSink.accept(TuiApp.userMessage(e));
            }
        }));
    }

    private void retry() {
        Map<String, Object> it = current();
        if (it == null) {
            return;
        }
        if (!"FAILED".equals(it.get("execStatus"))) {
            app.toastError("仅 FAILED 状态的 DDL 条目允许重试");
            return;
        }
        long ddlId = ((Number) it.get("id")).longValue();
        app.confirm("重试 DDL 条目", "确认重试 DDL 条目 #" + ddlId + "？", () ->
                app.runBackground(this, "重试 DDL 条目", ()
                                -> app.bean(DdlFileService.class).retryOne(compareTaskId, ddlId),
                        r -> {
                            boolean ok = Boolean.TRUE.equals(r.get("success"));
                            if (ok) {
                                app.toast("重试成功");
                            } else {
                                app.toastError("重试仍失败：" + Ui.dash(r.get("error")));
                            }
                            reload();
                        },
                        t -> {
                            app.toastError(TuiApp.userMessage(t));
                            reload();
                        }));
    }

    private void downloadAndShow() {
        try {
            Map<String, Object> m = app.bean(DdlFileService.class).downloadBatch(compareTaskId, batchNo);
            String fileName = Ui.dash(m.get("fileName"));
            String content = Ui.str(m.get("content"));
            app.push(new TextViewerScreen("批次脚本预览 - " + fileName, content == null ? "" : content));
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    private void exportScript() {
        try {
            Map<String, Object> m = app.bean(DdlFileService.class).downloadBatch(compareTaskId, batchNo);
            String fileName = Ui.dash(m.get("fileName"));
            String content = Ui.str(m.get("content"));
            if (content == null) {
                content = "";
            }
            String finalContent = content;
            app.promptExport("导出批次脚本", "目标文件路径：", "./" + fileName, target -> {
                Files.writeString(target, finalContent, StandardCharsets.UTF_8);
                return "批次脚本已导出：" + target;
            });
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        frame.add(" 批次 " + batchNo + "  对象类型：" + objType + "  条数：" + items.size()
                + "  状态：" + Ui.ddlBatchStatus(items));
        frame.add("");
        table.render(frame, Math.max(3, frame.remaining() - 1), "（该批次无条目）");
        if (frame.remaining() > 0) {
            frame.add("");
            frame.add(" 提示：进入详情可查看完整 SQL / 错误 / 备注");
        }
    }
}
