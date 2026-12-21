package com.vastbase.migrator.report;

import com.vastbase.migrator.common.ApiResponse;
import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private final JdbcTemplate jdbc;

    public ReportController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    public ApiResponse<List<ReportFile>> list(@RequestParam(required = false) Long taskId,
                                              @RequestParam(required = false) String type) {
        StringBuilder sql = new StringBuilder("SELECT * FROM report_file WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (taskId != null) {
            sql.append(" AND task_id = ?");
            params.add(taskId);
        }
        if (type != null && !type.isBlank()) {
            sql.append(" AND type = ?");
            params.add(type);
        }
        sql.append(" ORDER BY id");
        return ApiResponse.ok(jdbc.query(sql.toString(), MAPPER, params.toArray()));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable long id) {
        List<ReportFile> list = jdbc.query("SELECT * FROM report_file WHERE id = ?", MAPPER, id);
        if (list.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "报告不存在: " + id);
        }
        Path path = Path.of(list.get(0).getFilePath());
        byte[] content;
        try {
            content = Files.readAllBytes(path);
        } catch (IOException e) {
            throw new UncheckedIOException("报告文件读取失败: " + path, e);
        }
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .header("Content-Security-Policy", "sandbox; default-src 'none'; style-src 'unsafe-inline'")
                .header("X-Content-Type-Options", "nosniff")
                .body(content);
    }

    private static final RowMapper<ReportFile> MAPPER = (rs, i) -> {
        ReportFile rf = new ReportFile();
        rf.setId(rs.getLong("id"));
        rf.setTaskId(rs.getLong("task_id"));
        rf.setType(rs.getString("type"));
        rf.setFileName(rs.getString("file_name"));
        rf.setFilePath(rs.getString("file_path"));
        Timestamp ts = rs.getTimestamp("created_at");
        rf.setCreatedAt(ts == null ? null : ts.toLocalDateTime());
        return rf;
    };
}
