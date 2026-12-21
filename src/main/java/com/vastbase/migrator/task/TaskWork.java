package com.vastbase.migrator.task;

/**
 * 任务工作体。由 TaskService 在调度时执行，handle 用于上报进度与日志。
 */
@FunctionalInterface
public interface TaskWork {

    void run(TaskHandle handle) throws Exception;
}
