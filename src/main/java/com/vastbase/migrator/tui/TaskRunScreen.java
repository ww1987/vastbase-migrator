package com.vastbase.migrator.tui;

import com.vastbase.migrator.model.Task;
import com.vastbase.migrator.model.TaskLog;
import com.vastbase.migrator.task.TaskService;

import java.util.List;

/** 通用任务进度屏：轮询状态/进度/增量日志，支持取消。 */
public class TaskRunScreen extends Screen {

    private final String screenTitle;
    private final long taskId;
    private TaskWatcher watcher;
    private String loadError;

    public TaskRunScreen(String title, long taskId) {
        this.screenTitle = title;
        this.taskId = taskId;
    }

    @Override
    public String title() {
        return screenTitle + " #" + taskId;
    }

    @Override
    public String help() {
        return "C 取消任务  R 刷新  Esc 返回";
    }

    @Override
    public void onEnter() {
        try {
            watcher = new TaskWatcher(app.bean(TaskService.class), taskId);
        } catch (Exception e) {
            loadError = TuiApp.userMessage(e);
        }
    }

    @Override
    public boolean live() {
        return watcher != null && watcher.isActive();
    }

    @Override
    public void onTick() {
        if (watcher == null) {
            return;
        }
        try {
            watcher.poll();
            app.markDirty();
        } catch (Exception e) {
            app.toastError(TuiApp.userMessage(e));
        }
    }

    @Override
    public void onKey(Key key) {
        if (key.is(Key.Kind.ESC)) {
            app.pop();
        } else if (key.isCharIgnoreCase('r')) {
            if (watcher != null) {
                try {
                    watcher.poll();
                } catch (Exception e) {
                    app.toastError(TuiApp.userMessage(e));
                }
            }
        } else if (key.isCharIgnoreCase('c')) {
            if (watcher == null || !watcher.isActive()) {
                app.toastError("任务已结束，无法取消");
                return;
            }
            app.confirm("取消任务", "确认取消任务 #" + taskId + "？", () -> {
                try {
                    app.bean(TaskService.class).cancel(taskId);
                    app.toast("已请求取消");
                    watcher.poll();
                } catch (Exception e) {
                    app.toastError(TuiApp.userMessage(e));
                }
            });
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add("");
        if (loadError != null) {
            frame.addColor(" " + loadError, 31);
            return;
        }
        if (watcher == null) {
            frame.add(" （加载中…）");
            return;
        }
        Task t = watcher.task();
        String status = Ui.statusText(t.getStatus());
        frame.add(" 任务 #" + taskId + "  状态：" + status
                + (t.getProgress() == null || t.getProgress().isBlank() ? "" : "  进度：" + t.getProgress()));
        frame.add(" 开始：" + Ui.formatDateTime(t.getStartedAt()) + "  结束：" + Ui.formatDateTime(t.getFinishedAt()));
        if (t.getError() != null && !t.getError().isBlank()) {
            for (String line : Ui.wrapLines("错误：" + t.getError(), frame.width() - 3)) {
                frame.addColor(" " + line, 31);
            }
        }
        frame.add("");
        List<TaskLog> logs = watcher.logs();
        int max = Math.max(1, frame.remaining());
        int from = Math.max(0, logs.size() - max);
        for (int i = from; i < logs.size(); i++) {
            frame.add(" [" + logs.get(i).getSeq() + "] " + logs.get(i).getContent());
        }
        if (logs.isEmpty()) {
            frame.add(" （暂无任务日志）");
        }
        if (watcher.isActive()) {
            frame.addBlank();
            frame.add(" 任务执行中…（Esc 返回不会中断任务）");
        }
    }
}
