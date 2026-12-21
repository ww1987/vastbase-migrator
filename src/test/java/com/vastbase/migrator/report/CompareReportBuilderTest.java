package com.vastbase.migrator.report;

import com.vastbase.migrator.config.AppProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CompareReportBuilderTest {

    @Autowired
    private CompareReportBuilder builder;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AppProperties props;

    private long taskId;
    private long compareTaskId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM report_file");
        jdbc.update("DELETE FROM ddl_object_snapshot");
        jdbc.update("DELETE FROM ddl_item");
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");

        jdbc.update("INSERT INTO task (type, status) VALUES ('COMPARE', 'COMPLETED')");
        taskId = jdbc.queryForObject("SELECT MAX(id) FROM task", Long.class);

        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id, task_id, summary) "
                        + "VALUES (1, 2, ?, '{\"TABLE\":{\"objects\":4,\"diffs\":2},\"VIEW\":{\"objects\":2,\"diffs\":1}}')",
                taskId);
        compareTaskId = jdbc.queryForObject("SELECT MAX(id) FROM compare_task", Long.class);

        insertDiff(1, "TABLE", "public", "t1", "MISSING_IN_TARGET");
        insertDiff(2, "TABLE", "public", "t2", "DEF_MISMATCH");
        insertDiff(3, "VIEW", "public", "v1", "MISSING_IN_TARGET");

        // DDL 执行记录：2 条，1 SUCCESS 1 FAILED
        jdbc.update("INSERT INTO ddl_item (compare_task_id, batch_no, phase, obj_type, sql_text, exec_status, exec_error) "
                        + "VALUES (?, 0, 'DROP', 'public.t2', 'DROP TABLE public.t2', 'SUCCESS', NULL)", compareTaskId);
        jdbc.update("INSERT INTO ddl_item (compare_task_id, batch_no, phase, obj_type, sql_text, exec_status, exec_error) "
                        + "VALUES (?, 3, 'CREATE', 'public.t2', 'CREATE TABLE public.t2 (id int8)', 'FAILED', 'injected-failure: type mismatch')",
                compareTaskId);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM report_file");
        jdbc.update("DELETE FROM ddl_object_snapshot");
        jdbc.update("DELETE FROM ddl_item");
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
    }

    private void insertDiff(long id, String dimension, String schema, String name, String diffType) {
        jdbc.update("INSERT INTO compare_diff (id, compare_task_id, dimension, obj_schema, obj_name, diff_type, source_def) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'def')", id, compareTaskId, dimension, schema, name, diffType);
    }

    @Test
    void buildsReportWithFiveSectionsAndTypeFilter() throws Exception {
        ReportFile file = builder.build(taskId, compareTaskId);

        assertThat(file.getId()).isNotNull();
        assertThat(file.getType()).isEqualTo("COMPARE");

        String html = Files.readString(Path.of(file.getFilePath()));
        assertThat(html).contains("任务信息").contains("维度统计").contains("差异明细")
                .contains("DDL 执行记录").contains("复检结果");
        // 差异明细行数与 compare_diff 一致（3 条）
        assertThat(html).contains("public.t1").contains("public.t2").contains("public.v1");
        assertThat(html).contains("MISSING_IN_TARGET");
        // DDL 执行记录含状态与失败摘要
        assertThat(html).contains("SUCCESS").contains("FAILED").contains("injected-failure");
        // 维度统计数值
        assertThat(html).contains("TABLE").contains("VIEW");

        // 报告中心可见且类型可筛选
        mvc.perform(get("/api/reports").param("type", "COMPARE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].type").value("COMPARE"))
                .andExpect(jsonPath("$.data[0].taskId").value(taskId));
        mvc.perform(get("/api/reports").param("type", "RECHECK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void recheckReportContainsClosureState() throws Exception {
        // 构造真实原任务：原 diff 3 条全部 resolved
        jdbc.update("INSERT INTO task (type, status) VALUES ('COMPARE', 'COMPLETED')");
        Long originalTaskId = jdbc.queryForObject("SELECT MAX(id) FROM task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id, task_id) VALUES (1, 2, ?)",
                originalTaskId);
        long originalId = jdbc.queryForObject("SELECT MAX(id) FROM compare_task", Long.class);
        long nextDiffId = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) + 1 FROM compare_diff", Long.class);
        jdbc.update("INSERT INTO compare_diff (id, compare_task_id, dimension, obj_schema, obj_name, diff_type, resolved) "
                + "VALUES (?, ?, 'TABLE', 'public', 'a', 'MISSING_IN_TARGET', TRUE)", nextDiffId, originalId);
        jdbc.update("INSERT INTO compare_diff (id, compare_task_id, dimension, obj_schema, obj_name, diff_type, resolved) "
                + "VALUES (?, ?, 'VIEW', 'public', 'b', 'EXTRA_IN_TARGET', TRUE)", nextDiffId + 1, originalId);

        jdbc.update("UPDATE compare_task SET recheck_of = ? WHERE id = ?", originalId, compareTaskId);

        ReportFile file = builder.build(taskId, compareTaskId);
        String html = Files.readString(Path.of(file.getFilePath()));
        assertThat(html).contains("闭环状态").contains("已解决差异数");
    }

    @Test
    void reportIsSelfContained() throws Exception {
        ReportFile file = builder.build(taskId, compareTaskId);
        String html = Files.readString(Path.of(file.getFilePath()));
        assertThat(html).doesNotContain("<link").doesNotContain("<script src");
        assertThat(html).contains("<style>");
    }
}
