package com.vastbase.migrator.task;

/**
 * 运行中任务的操作句柄：上报进度、写日志、查询取消状态。
 */
public interface TaskHandle {

    long taskId();

    void updateProgress(String progress);

    void appendLog(String content);

    /** 任务是否已被请求取消（长循环执行体应定期检查并尽快停止） */
    default boolean isCancelled() {
        return false;
    }
}
