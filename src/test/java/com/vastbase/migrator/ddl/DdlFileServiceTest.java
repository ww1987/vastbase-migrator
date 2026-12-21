package com.vastbase.migrator.ddl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DdlFileServiceTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DdlFileService ddlFileService;

    private long compareTaskId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM ddl_item");
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");

        compareTaskId = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id), 0) + 1 FROM compare_task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (1, 2)");

        insertDiff(1, "TABLE", "public.t1", "MISSING_IN_TARGET", "id int4, name varchar(50)");
        insertDiff(2, "TABLE", "public.t2", "DEF_MISMATCH", "id int4");
        insertDiff(3, "SEQUENCE", "public.seq1", "MISSING_IN_TARGET", "start 1 increment 1");
        insertDiff(4, "FUNCTION", "public.f()", "DEF_MISMATCH", "CREATE FUNCTION f() ...");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM ddl_item");
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
    }

    private void insertDiff(long id, String dimension, String objKey, String diffType, String def) {
        int dot = objKey.indexOf('.');
        jdbc.update("INSERT INTO compare_diff (id, compare_task_id, dimension, obj_schema, obj_name, diff_type, source_def) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, compareTaskId, dimension, objKey.substring(0, dot),
                objKey.substring(dot + 1), diffType, def);
    }

    private DdlFileService.DependencySource memorySource() {
        return new DdlFileService.DependencySource() {
            @Override
            public Map<String, Long> sequenceLastValues() {
                return Map.of("public.seq1", 42L);
            }

            @Override
            public Map<String, List<String>> functionDeps() {
                return Map.of();
            }

            @Override
            public Map<String, List<String>> tableDeps() {
                return Map.of("public.t2", List.of("public.t1"));
            }
        };
    }

    @Test
    void generateWritesBatchFilesAndDdlItemsAtomically() throws Exception {
        ddlFileService.generate(compareTaskId, memorySource());

        Integer itemCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_item WHERE compare_task_id = ?", Integer.class, compareTaskId);
        // 2 CREATE(表缺失 t1) + t2 DEF_MISMATCH DROP+CREATE + 序列 2 条(SEQ CREATE+setval) + 函数 DROP+CREATE = 7
        assertThat(itemCount).isEqualTo(7);

        // 所有 ddl_item 已登记 staging_path
        Integer withPath = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_item WHERE compare_task_id = ? AND staging_path IS NOT NULL",
                Integer.class, compareTaskId);
        assertThat(withPath).isEqualTo(itemCount);

        // staging 目录下批次正式文件存在且无 .tmp 残留
        Path dir = Path.of("target", "test-staging", "ddl", String.valueOf(compareTaskId));
        assertThat(dir).exists();
        try (var files = Files.list(dir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertThat(names).anyMatch(n -> n.startsWith("batch3_") && n.endsWith(".sql"));
            assertThat(names).noneMatch(n -> n.endsWith(".tmp"));
        }
        // batch3 文件内容为该批语句
        try (var files = Files.list(dir)) {
            Path batch3 = files.filter(p -> p.getFileName().toString().startsWith("batch3_"))
                    .findFirst().orElseThrow();
            String content = Files.readString(batch3);
            assertThat(content).contains("CREATE TABLE public.t1");
            assertThat(content.strip()).endsWith(";");
        }
    }

    @Test
    void listDdlAndDownloadBatch() throws Exception {
        ddlFileService.generate(compareTaskId, memorySource());

        mvc.perform(get("/api/compare-tasks/" + compareTaskId + "/ddl"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(7))
                .andExpect(jsonPath("$.data[0].batchNo").isNumber())
                .andExpect(jsonPath("$.data[0].phase").isNotEmpty())
                .andExpect(jsonPath("$.data[0].stagingPath").isNotEmpty());

        mvc.perform(get("/api/compare-tasks/" + compareTaskId + "/ddl/file").param("batch", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.containsString("DROP")));
    }

    @Test
    void replaceSingleStatementMarksEdited() throws Exception {
        ddlFileService.generate(compareTaskId, memorySource());
        Long ddlId = jdbc.queryForObject(
                "SELECT MIN(id) FROM ddl_item WHERE compare_task_id = ?", Long.class, compareTaskId);

        mvc.perform(put("/api/compare-tasks/" + compareTaskId + "/ddl/" + ddlId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sqlText\":\"CREATE TABLE public.t1 (id int8)\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        var row = jdbc.queryForMap(
                "SELECT sql_text, edited FROM ddl_item WHERE id = ?", ddlId);
        assertThat(row.get("sql_text")).isEqualTo("CREATE TABLE public.t1 (id int8)");
        assertThat(row.get("edited")).isEqualTo(Boolean.TRUE);
    }

    @Test
    void replaceRejectsMultiStatementsHiddenInQuotedDollarText() throws Exception {
        ddlFileService.generate(compareTaskId, memorySource());
        Long ddlId = jdbc.queryForObject(
                "SELECT MIN(id) FROM ddl_item WHERE compare_task_id = ?", Long.class, compareTaskId);

        mvc.perform(put("/api/compare-tasks/" + compareTaskId + "/ddl/" + ddlId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sqlText\":\"SELECT '$$'; DROP TABLE b; SELECT '$$'\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000));
    }

    @Test
    void countStatementsHandlesQuotesDollarTagsAndComments() {
        assertThat(DdlFileService.countStatements("CREATE TABLE t (id int);")).isEqualTo(1);
        assertThat(DdlFileService.countStatements("SELECT 'a;b'; SELECT 2;")).isEqualTo(2);
        assertThat(DdlFileService.countStatements("CREATE FUNCTION f() AS $body$ BEGIN PERFORM 1; END $body$ LANGUAGE plpgsql"))
                .isEqualTo(1);
        assertThat(DdlFileService.countStatements("-- c;\nCREATE TABLE t (id int) /* ; */")).isEqualTo(1);
        assertThat(DdlFileService.countStatements("  -- only comment\n")).isEqualTo(0);
    }

    @Test
    void replaceWithMultipleStatementsRejected() throws Exception {
        ddlFileService.generate(compareTaskId, memorySource());
        Long ddlId = jdbc.queryForObject(
                "SELECT MIN(id) FROM ddl_item WHERE compare_task_id = ?", Long.class, compareTaskId);

        mvc.perform(put("/api/compare-tasks/" + compareTaskId + "/ddl/" + ddlId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sqlText\":\"CREATE TABLE a (id int); DROP TABLE b;\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000));

        Integer edited = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_item WHERE id = ? AND edited = TRUE", Integer.class, ddlId);
        assertThat(edited).isZero();
    }
}
