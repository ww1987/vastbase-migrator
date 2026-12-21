package com.vastbase.migrator.ddl;

import com.vastbase.migrator.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/compare-tasks/{compareTaskId}/ddl")
public class DdlController {

    private final DdlFileService ddlFileService;
    private final DdlObjectSnapshotRepository snapshotRepository;

    public DdlController(DdlFileService ddlFileService, DdlObjectSnapshotRepository snapshotRepository) {
        this.ddlFileService = ddlFileService;
        this.snapshotRepository = snapshotRepository;
    }

    public static class ReplaceRequest {
        private String sqlText;

        public String getSqlText() {
            return sqlText;
        }

        public void setSqlText(String sqlText) {
            this.sqlText = sqlText;
        }
    }

    /** DDL 项列表（含批次/状态/路径） */
    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@PathVariable long compareTaskId) {
        return ApiResponse.ok(ddlFileService.list(compareTaskId));
    }

    /** 发起 DDL 执行任务（AC-303） */
    @PostMapping("/execute")
    public ApiResponse<Map<String, Long>> execute(@PathVariable long compareTaskId) {
        long taskId = ddlFileService.executeAsTask(compareTaskId);
        return ApiResponse.ok(Map.of("taskId", taskId));
    }

    /** 发起 DDL 生成任务（AC-302，查源库依赖后生成并写 staging） */
    @PostMapping("/generate")
    public ApiResponse<Map<String, Long>> generate(@PathVariable long compareTaskId) {
        long taskId = ddlFileService.generateAsTask(compareTaskId);
        return ApiResponse.ok(Map.of("taskId", taskId));
    }

    /** 单条重试（AC-303）：同步执行并返回即时结果 */
    @PostMapping("/{ddlId}/retry")
    public ApiResponse<Map<String, Object>> retry(@PathVariable long compareTaskId,
                                                  @PathVariable long ddlId) {
        return ApiResponse.ok(ddlFileService.retryOne(compareTaskId, ddlId));
    }

    /** 批次文件下载（AC-302 预览） */
    @GetMapping("/file")
    public ApiResponse<Map<String, Object>> download(@PathVariable long compareTaskId,
                                                     @RequestParam int batch) {
        return ApiResponse.ok(ddlFileService.downloadBatch(compareTaskId, batch));
    }

    /** 待 DROP 对象的完整定义快照与恢复状态（只读，供 DBA 执行前审阅） */
    @GetMapping("/snapshots")
    public ApiResponse<List<Map<String, Object>>> snapshots(@PathVariable long compareTaskId) {
        return ApiResponse.ok(snapshotRepository.listByTask(compareTaskId));
    }

    /** 人工替换单条 DDL 内容（AC-302） */
    @PutMapping("/{ddlId}")
    public ApiResponse<Void> replace(@PathVariable long compareTaskId, @PathVariable long ddlId,
                                     @RequestBody ReplaceRequest req) {
        ddlFileService.replace(compareTaskId, ddlId, req.getSqlText());
        return ApiResponse.ok();
    }
}
