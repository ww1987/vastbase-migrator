package com.vastbase.migrator.tui;

import com.vastbase.migrator.model.Task;
import com.vastbase.migrator.model.TaskLog;
import com.vastbase.migrator.task.TaskService;

import java.util.ArrayList;
import java.util.List;

/** 轮询单个全局任务的状态与增量日志。 */
public class TaskWatcher {

    private final TaskService taskService;
    private final long taskId;
    private Task task;
    private final List<TaskLog> logs = new ArrayList<>();
    private long lastSeq = 0;

    public TaskWatcher(TaskService taskService, long taskId) {
        this.taskService = taskService;
        this.taskId = taskId;
        poll();
    }

    public long taskId() {
        return taskId;
    }

    public Task task() {
        return task;
    }

    public List<TaskLog> logs() {
        return logs;
    }

    public void poll() {
        task = taskService.getTask(taskId);
        List<TaskLog> next = taskService.getLogs(taskId, lastSeq);
        if (!next.isEmpty()) {
            logs.addAll(next);
            lastSeq = next.get(next.size() - 1).getSeq();
        }
    }

    public String status() {
        return task == null ? null : task.getStatus();
    }

    public boolean isActive() {
        String s = status();
        return "PENDING".equals(s) || "RUNNING".equals(s);
    }

    public boolean isTerminal() {
        String s = status();
        return "COMPLETED".equals(s) || "FAILED".equals(s) || "CANCELLED".equals(s);
    }
}
