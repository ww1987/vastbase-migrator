package com.vastbase.migrator.tui;

import com.vastbase.migrator.report.ReportFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

/** 报告只读查询与导出（TUI 专用，不改动 Web 控制器）。 */
@Component
public class ReportStore {

    private final JdbcTemplate jdbc;

    public ReportStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ReportFile> list(Long taskId, String type) {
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
        return jdbc.query(sql.toString(), MAPPER, params.toArray());
    }

    /** 将报告 HTML 复制到目标路径（覆盖由调用方确认）。返回目标绝对路径。 */
    public Path export(ReportFile report, Path target) throws IOException {
        Path source = Path.of(report.getFilePath());
        Path abs = target.toAbsolutePath();
        if (abs.getParent() != null) {
            Files.createDirectories(abs.getParent());
        }
        Files.copy(source, abs, StandardCopyOption.REPLACE_EXISTING);
        return abs;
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
