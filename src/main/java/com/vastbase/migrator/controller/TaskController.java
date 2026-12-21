package com.vastbase.migrator.controller;

import com.vastbase.migrator.common.ApiResponse;
import com.vastbase.migrator.infra.command.CommandRunner;
import com.vastbase.migrator.infra.staging.StagingManager;
import com.vastbase.migrator.model.Task;
import com.vastbase.migrator.model.TaskLog;
import com.vastbase.migrator.task.TaskService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final TaskService taskService;
    private final StagingManager stagingManager;

    public TaskController(TaskService taskService, StagingManager stagingManager) {
        this.taskService = taskService;
        this.stagingManager = stagingManager;
    }

    @GetMapping("/{id}/status")
    public ApiResponse<Task> status(@PathVariable long id) {
        return ApiResponse.ok(taskService.getTask(id));
    }

    /** file=dump|restore 时按字节偏移增量读取命令日志文件；否则返回 H2 任务日志（afterSeq） */
    @GetMapping("/{id}/logs")
    public ApiResponse<?> logs(@PathVariable long id,
                              @RequestParam(defaultValue = "0") long afterSeq,
                              @RequestParam(required = false) String file,
                              @RequestParam(defaultValue = "0") long offset) throws IOException {
        if (file != null && !file.isBlank()) {
            if (!"dump".equals(file) && !"restore".equals(file)) {
                return ApiResponse.error(5000, "日志类型仅支持 dump 或 restore");
            }
            Task task = taskService.getTask(id);
            if (task.getBizId() == null) {
                return ApiResponse.error(5000, "任务未关联迁移任务");
            }
            Path logFile = stagingManager.getStagingRoot().resolve("migrate")
                    .resolve(String.valueOf(task.getBizId())).resolve(file + ".log");
            return ApiResponse.ok(CommandRunner.readLogIncremental(logFile, offset, 131072));
        }
        return ApiResponse.ok(taskService.getLogs(id, afterSeq));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<Void> cancel(@PathVariable long id) {
        taskService.cancel(id);
        return ApiResponse.ok();
    }
}
