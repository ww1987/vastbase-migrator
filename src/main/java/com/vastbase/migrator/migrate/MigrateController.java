package com.vastbase.migrator.migrate;

import com.vastbase.migrator.common.ApiResponse;
import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/migrate-tasks")
public class MigrateController {

    private final MigrateService migrateService;
    private final ExcelTableImportService excelTableImportService;

    public MigrateController(MigrateService migrateService, ExcelTableImportService excelTableImportService) {
        this.migrateService = migrateService;
        this.excelTableImportService = excelTableImportService;
    }

    public static class CreateRequest {
        private Long sourceConnId;
        private Long targetConnId;
        private String schemaName;
        private List<String> selectedTables;
        private List<String> excludedTables;
        private Integer parallelism;
        private Boolean cleanBeforeRestore;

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

        public String getSchemaName() {
            return schemaName;
        }

        public void setSchemaName(String schemaName) {
            this.schemaName = schemaName;
        }

        public List<String> getSelectedTables() {
            return selectedTables;
        }

        public void setSelectedTables(List<String> selectedTables) {
            this.selectedTables = selectedTables;
        }

        public List<String> getExcludedTables() {
            return excludedTables;
        }

        public void setExcludedTables(List<String> excludedTables) {
            this.excludedTables = excludedTables;
        }

        public Integer getParallelism() {
            return parallelism;
        }

        public void setParallelism(Integer parallelism) {
            this.parallelism = parallelism;
        }

        public Boolean getCleanBeforeRestore() {
            return cleanBeforeRestore;
        }

        public void setCleanBeforeRestore(Boolean cleanBeforeRestore) {
            this.cleanBeforeRestore = cleanBeforeRestore;
        }
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody CreateRequest req) {
        MigrateService.CreateResult result = migrateService.create(
                req.getSourceConnId(), req.getTargetConnId(), req.getSchemaName(),
                req.getSelectedTables(), req.getExcludedTables(),
                req.getParallelism(), req.getCleanBeforeRestore());
        if (!result.passed()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", result.items());
            return ApiResponse.error(4001, "预检未通过", data);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("migrateTaskId", result.migrateTaskId());
        data.put("items", result.items());
        return ApiResponse.ok(data);
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(migrateService.list());
    }

    @PostMapping(value = "/import-excel", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> importExcel(@RequestParam("file") MultipartFile file,
                                                       @RequestParam long sourceConnId,
                                                       @RequestParam String schemaName) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "请上传非空的 Excel 文件");
        }
        ExcelTableImportService.ImportResult result;
        try (InputStream in = file.getInputStream()) {
            result = excelTableImportService.importFromStream(in, sourceConnId, schemaName);
        } catch (IOException e) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "读取上传文件失败，请重试");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("matched", result.matched());
        data.put("ignored", result.ignored());
        data.put("totalRows", result.totalRows());
        return ApiResponse.ok(data);
    }

    @GetMapping("/source-tables")
    public ApiResponse<List<Map<String, Object>>> sourceTables(@RequestParam long sourceConnId,
                                                              @RequestParam String schemaName) {
        return ApiResponse.ok(migrateService.listSourceTables(sourceConnId, schemaName));
    }

    @GetMapping("/{id}/progress")
    public ApiResponse<Map<String, Object>> progress(@PathVariable long id) {
        return ApiResponse.ok(migrateService.progress(id));
    }

    @GetMapping("/{id}/logs")
    public ApiResponse<com.vastbase.migrator.infra.command.CommandRunner.LogChunk> logs(
            @PathVariable long id,
            @RequestParam String file,
            @RequestParam(defaultValue = "0") long offset) {
        return ApiResponse.ok(migrateService.readLog(id, file, offset));
    }

    @PostMapping("/{id}/start")
    public ApiResponse<Map<String, Long>> start(@PathVariable long id) {
        return ApiResponse.ok(Map.of("taskId", migrateService.start(id)));
    }

    @PostMapping("/{id}/retry")
    public ApiResponse<Map<String, Long>> retry(@PathVariable long id) {
        return ApiResponse.ok(Map.of("taskId", migrateService.retry(id)));
    }

    @PostMapping("/{id}/retry-table")
    public ApiResponse<Map<String, Long>> retryTable(@PathVariable long id, @RequestParam String table) {
        return ApiResponse.ok(Map.of("taskId", migrateService.retryTable(id, table)));
    }
}
