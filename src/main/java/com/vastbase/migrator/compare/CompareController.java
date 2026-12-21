package com.vastbase.migrator.compare;

import com.vastbase.migrator.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/compare-tasks")
public class CompareController {

    private final CompareService compareService;
    private final CompareQueryService queryService;
    private final RecheckService recheckService;

    public CompareController(CompareService compareService, CompareQueryService queryService,
                             RecheckService recheckService) {
        this.compareService = compareService;
        this.queryService = queryService;
        this.recheckService = recheckService;
    }

    public static class CreateRequest {
        private Long sourceConnId;
        private Long targetConnId;

        public Long getSourceConnId() {
            return sourceConnId;
        }

        public void setSourceConnId(Long sourceConnId) {
            this.sourceConnId = sourceConnId;
        }

        public Long getTargetConnId() {
            return targetConnId;
        }

        public void setTargetConnId(Long targetConnId) {
            this.targetConnId = targetConnId;
        }
    }

    @PostMapping
    public ApiResponse<Map<String, Long>> create(@RequestBody CreateRequest req) {
        if (req.getSourceConnId() == null || req.getTargetConnId() == null) {
            return ApiResponse.error(5000, "sourceConnId 与 targetConnId 均不能为空");
        }
        CompareService.CreatedTask created =
                compareService.createCompareTask(req.getSourceConnId(), req.getTargetConnId());
        return ApiResponse.ok(Map.of("compareTaskId", created.compareTaskId(), "taskId", created.taskId()));
    }

    /** 比对任务历史列表（AC-204） */
    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(queryService.listTasks());
    }

    /** 差异明细分页筛选（AC-204） */
    @GetMapping("/{id}/diffs")
    public ApiResponse<Map<String, Object>> diffs(@PathVariable long id,
                                                  @RequestParam(required = false) String dimension,
                                                  @RequestParam(required = false) String diffType,
                                                  @RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(queryService.listDiffs(id, dimension, diffType, page, size));
    }

    /** 发起复检（AC-304） */
    @PostMapping("/{id}/recheck")
    public ApiResponse<Map<String, Long>> recheck(@PathVariable long id) {
        CompareService.CreatedTask created = compareService.createRecheck(id);
        return ApiResponse.ok(Map.of("compareTaskId", created.compareTaskId(), "taskId", created.taskId()));
    }

    /** 复检闭环视图（AC-304） */
    @GetMapping("/{id}/recheck-view")
    public ApiResponse<Map<String, Object>> recheckView(@PathVariable long id) {
        return ApiResponse.ok(recheckService.viewForRecheck(id));
    }
}
