package com.vastbase.migrator.report;

import com.vastbase.migrator.infra.staging.StagingManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 单文件自包含 HTML 报告生成器（字符串模板拼接，无模板引擎、无外部资源）。
 * 流程：渲染 HTML → staging/report/{taskId}/ 写临时名 → commitRename → moveToReports → 登记 report_file。
 */
@Service
public class ReportGenerator {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private final StagingManager staging;
    private final JdbcTemplate jdbc;

    public ReportGenerator(StagingManager staging, JdbcTemplate jdbc) {
        this.staging = staging;
        this.jdbc = jdbc;
    }

    /** 生成报告并归档，返回登记后的 ReportFile（含 id） */
    public ReportFile generate(String type, long taskId, String title, List<ReportSection> sections)
            throws IOException {
        String html = render(title, sections);
        String fileName = "report_" + taskId + "_" + LocalDateTime.now().format(FILE_TS) + ".html";

        Path temp = staging.writeTemp("report", taskId, fileName, html);
        staging.commitRename(temp, fileName);
        Path finalPath = staging.moveToReports(staging.getStagingRoot()
                .resolve("report").resolve(String.valueOf(taskId)).resolve(fileName));

        return register(taskId, type, fileName, finalPath);
    }

    private ReportFile register(long taskId, String type, String fileName, Path finalPath) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO report_file (task_id, type, file_name, file_path) VALUES (?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, taskId);
            ps.setString(2, type);
            ps.setString(3, fileName);
            ps.setString(4, finalPath.toAbsolutePath().toString());
            return ps;
        }, kh);
        Map<String, Object> keys = kh.getKeys();
        Number key = keys == null ? null : (Number) keys.get("ID");
        if (key == null && keys != null) {
            for (Map.Entry<String, Object> e : keys.entrySet()) {
                if ("id".equalsIgnoreCase(e.getKey()) && e.getValue() instanceof Number n) {
                    key = n;
                    break;
                }
            }
        }
        if (key == null) {
            throw new IllegalStateException("report_file 主键生成失败");
        }

        ReportFile rf = new ReportFile();
        rf.setId(key.longValue());
        rf.setTaskId(taskId);
        rf.setType(type);
        rf.setFileName(fileName);
        rf.setFilePath(finalPath.toAbsolutePath().toString());
        rf.setCreatedAt(LocalDateTime.now());
        return rf;
    }

    private String render(String title, List<ReportSection> sections) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"UTF-8\">\n");
        sb.append("<title>").append(escape(title)).append("</title>\n");
        sb.append("<style>\n")
          .append("body{font-family:'Microsoft YaHei',sans-serif;margin:24px;color:#333;}\n")
          .append("h1{font-size:20px;border-bottom:2px solid #409eff;padding-bottom:8px;}\n")
          .append("h2{font-size:16px;margin:24px 0 8px;}\n")
          .append("table{border-collapse:collapse;width:100%;font-size:13px;}\n")
          .append("th,td{border:1px solid #dcdfe6;padding:6px 10px;text-align:left;}\n")
          .append("th{background:#f5f7fa;}\n")
          .append("tr:nth-child(even){background:#fafafa;}\n")
          .append(".meta{color:#909399;font-size:12px;margin-bottom:16px;}\n")
          .append("</style>\n</head>\n<body>\n");
        sb.append("<h1>").append(escape(title)).append("</h1>\n");
        sb.append("<div class=\"meta\">生成时间：")
          .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
          .append("</div>\n");
        for (ReportSection section : sections) {
            sb.append("<h2>").append(escape(section.getTitle())).append("</h2>\n");
            sb.append(section.getTableHtml()).append("\n");
        }
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    private String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
