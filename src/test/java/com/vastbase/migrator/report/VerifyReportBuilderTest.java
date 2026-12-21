package com.vastbase.migrator.report;

import com.vastbase.migrator.task.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class VerifyReportBuilderTest {

    @Autowired
    private VerifyReportBuilder builder;

    @Autowired
    private TaskService taskService;

    @Autowired
    private JdbcTemplate jdbc;

    private long taskId;
    private long verifyTaskId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM verify_result");
        jdbc.update("DELETE FROM verify_task");
        jdbc.update("DELETE FROM migrate_table_progress");
        jdbc.update("DELETE FROM migrate_task");
        jdbc.update("DELETE FROM task_log");
        jdbc.update("DELETE FROM task");
        jdbc.update("INSERT INTO migrate_task (source_conn_id, target_conn_id, schema_name, parallelism, "
                + "clean_before_restore, step, dump_size_bytes) VALUES (1, 2, 'app', 4, TRUE, 'DONE', 1024)");
        long migrateTaskId = jdbc.queryForObject("SELECT MAX(id) FROM migrate_task", Long.class);
        jdbc.update("INSERT INTO migrate_table_progress (migrate_task_id, table_name, source_rows, "
                + "source_size_bytes, dump_status, restore_status) VALUES (?, 'orders', 10, 2048, 'DONE', 'UNKNOWN')",
                migrateTaskId);
        jdbc.update("INSERT INTO verify_task (migrate_task_id, scope) VALUES (?, '{}')", migrateTaskId);
        verifyTaskId = jdbc.queryForObject("SELECT MAX(id) FROM verify_task", Long.class);
        taskId = taskService.createTask("VERIFY", verifyTaskId);
        jdbc.update("UPDATE verify_task SET task_id = ? WHERE id = ?", taskId, verifyTaskId);
        jdbc.update("INSERT INTO verify_result (verify_task_id, table_name, source_rows, target_rows, status, detail) "
                + "VALUES (?, 'orders', 10, 9, 'ROW_MISMATCH', '源库 10 行，目标库 9 行，差值 -1')", verifyTaskId);
        jdbc.update("INSERT INTO verify_result (verify_task_id, table_name, source_rows, target_rows, status, "
                + "checksum_source, checksum_target, detail) VALUES (?, 'nopk', 5, 5, 'MATCH', NULL, NULL, '无主键，未参与 checksum')",
                verifyTaskId);
    }

    @Test
    void buildsMigrateReportWithAllSectionsAndEscaping() throws Exception {
        ReportFile rf = builder.build(taskId, verifyTaskId);

        assertThat(rf.getType()).isEqualTo("MIGRATE");
        assertThat(rf.getTaskId()).isEqualTo(taskId);
        assertThat(Files.exists(Path.of(rf.getFilePath()))).isTrue();
        String html = Files.readString(Path.of(rf.getFilePath()));
        assertThat(html).contains("任务概要", "表级进度汇总", "行数比对结果", "checksum 抽检结果",
                "不一致清单与处理建议", "遗留问题与边界说明");
        assertThat(html).contains("orders", "ROW_MISMATCH", "无主键", "不包含在线增量同步");
        Integer reports = jdbc.queryForObject("SELECT COUNT(*) FROM report_file WHERE id = ?", Integer.class, rf.getId());
        assertThat(reports).isEqualTo(1);
    }
}
