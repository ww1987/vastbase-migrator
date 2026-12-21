package com.vastbase.migrator.verify;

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
@RequestMapping("/api/verify-tasks")
public class VerifyController {

    private final VerifyService verifyService;

    public VerifyController(VerifyService verifyService) {
        this.verifyService = verifyService;
    }

    @PostMapping
    public ApiResponse<Map<String, Long>> create(@RequestBody VerifyService.CreateRequest req) {
        return ApiResponse.ok(verifyService.create(req));
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(
            @RequestParam(required = false) Long migrateTaskId) {
        return ApiResponse.ok(verifyService.listTasks(migrateTaskId));
    }

    @GetMapping("/{id}/result")
    public ApiResponse<Map<String, Object>> result(@PathVariable long id,
                                                   @RequestParam(defaultValue = "1") int page,
                                                   @RequestParam(defaultValue = "20") int size,
                                                   @RequestParam(required = false) String status) {
        return ApiResponse.ok(verifyService.result(id, page, size, status));
    }
}
