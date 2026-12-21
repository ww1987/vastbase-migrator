package com.vastbase.migrator.compare;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CompareQueryTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    private long compareTaskId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task WHERE type = 'COMPARE'");

        jdbc.update("INSERT INTO task (type, status) VALUES ('COMPARE', 'COMPLETED')");
        Long taskId = jdbc.queryForObject("SELECT MAX(id) FROM task", Long.class);

        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id, task_id, summary) "
                + "VALUES (1, 2, ?, '{\"TABLE\":{\"objects\":4,\"diffs\":2}}')", taskId);
        compareTaskId = jdbc.queryForObject("SELECT MAX(id) FROM compare_task", Long.class);

        // 5 条差异：3 TABLE + 2 INDEX，不同 diff_type
        insertDiff("TABLE", "public.a", "MISSING_IN_TARGET");
        insertDiff("TABLE", "public.b", "DEF_MISMATCH");
        insertDiff("TABLE", "public.c", "MISSING_IN_TARGET");
        insertDiff("INDEX", "public.idx1", "EXTRA_IN_TARGET");
        insertDiff("INDEX", "public.idx2", "DEF_MISMATCH");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task WHERE type = 'COMPARE'");
    }

    private void insertDiff(String dimension, String objName, String diffType) {
        jdbc.update("INSERT INTO compare_diff (compare_task_id, dimension, obj_schema, obj_name, diff_type, source_def) "
                        + "VALUES (?, ?, 'public', ?, ?, 'src')", compareTaskId, dimension, objName, diffType);
    }

    @Test
    void historyListReturnsTasksWithStatus() throws Exception {
        mvc.perform(get("/api/compare-tasks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(compareTaskId))
                .andExpect(jsonPath("$.data[0].sourceConnId").value(1))
                .andExpect(jsonPath("$.data[0].targetConnId").value(2))
                .andExpect(jsonPath("$.data[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.data[0].recheckOf").doesNotExist())
                .andExpect(jsonPath("$.data[0].summary").isNotEmpty());
    }

    @Test
    void diffsFilterByDimensionAndDiffType() throws Exception {
        mvc.perform(get("/api/compare-tasks/" + compareTaskId + "/diffs")
                        .param("dimension", "TABLE")
                        .param("diffType", "MISSING_IN_TARGET"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.records.length()").value(2))
                .andExpect(jsonPath("$.data.records[0].dimension").value("TABLE"))
                .andExpect(jsonPath("$.data.records[0].diffType").value("MISSING_IN_TARGET"))
                .andExpect(jsonPath("$.data.records[0].objName").isNotEmpty());
    }

    @Test
    void diffsPagination() throws Exception {
        mvc.perform(get("/api/compare-tasks/" + compareTaskId + "/diffs")
                        .param("dimension", "TABLE")
                        .param("page", "2")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.page").value(2));
    }

    @Test
    void unknownCompareTaskReturnsError() throws Exception {
        mvc.perform(get("/api/compare-tasks/999999/diffs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }
}
