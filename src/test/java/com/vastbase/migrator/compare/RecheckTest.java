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

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecheckTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RecheckService recheckService;

    private long originalId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task WHERE type = 'COMPARE'");

        originalId = insertCompareTask("COMPLETED");
        // 原任务 3 条差异
        insertDiff(originalId, "TABLE", "public", "gone1", "MISSING_IN_TARGET");
        insertDiff(originalId, "TABLE", "public", "still", "DEF_MISMATCH");
        insertDiff(originalId, "INDEX", "public", "gone2", "EXTRA_IN_TARGET");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task WHERE type = 'COMPARE'");
    }

    private long insertCompareTask(String taskStatus) {
        jdbc.update("INSERT INTO task (type, status) VALUES ('COMPARE', ?)", taskStatus);
        Long taskId = jdbc.queryForObject("SELECT MAX(id) FROM task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id, task_id) VALUES (1, 2, ?)", taskId);
        return jdbc.queryForObject("SELECT MAX(id) FROM compare_task", Long.class);
    }

    private void insertDiff(long compareTaskId, String dimension, String schema, String name, String diffType) {
        jdbc.update("INSERT INTO compare_diff (compare_task_id, dimension, obj_schema, obj_name, diff_type, source_def) "
                        + "VALUES (?, ?, ?, ?, ?, 'def')", compareTaskId, dimension, schema, name, diffType);
    }

    @Test
    void reconcileMarksVanishedDiffsResolved() {
        // 复检任务：只有 public.still（TABLE DEF_MISMATCH）仍存在 + 新增 public.newobj
        long recheckId = insertCompareTask("COMPLETED");
        insertDiff(recheckId, "TABLE", "public", "still", "DEF_MISMATCH");
        insertDiff(recheckId, "TABLE", "public", "newobj", "MISSING_IN_TARGET");

        recheckService.reconcile(originalId, recheckId);

        Integer resolvedCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ? AND resolved = TRUE",
                Integer.class, originalId);
        Integer unresolvedCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ? AND resolved = FALSE",
                Integer.class, originalId);
        assertThat(resolvedCount).isEqualTo(2);
        assertThat(unresolvedCount).isEqualTo(1);

        // 复检新增差异记录在复检任务下（2 条）
        Integer recheckDiffs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ?", Integer.class, recheckId);
        assertThat(recheckDiffs).isEqualTo(2);
    }

    @Test
    void viewReturnsClosedWhenAllResolvedAndNoRecheckDiffs() {
        long recheckId = insertCompareTask("COMPLETED");
        // 复检无任何差异
        jdbc.update("UPDATE compare_diff SET resolved = TRUE WHERE compare_task_id = ?", originalId);

        Map<String, Object> view = recheckService.view(originalId, recheckId);

        assertThat(view.get("closed")).isEqualTo(Boolean.TRUE);
        assertThat(view.get("originalCount")).isEqualTo(3L);
        assertThat(view.get("resolvedCount")).isEqualTo(3L);
    }

    @Test
    void viewNotClosedWhenRecheckFindsNewDiffs() {
        long recheckId = insertCompareTask("COMPLETED");
        insertDiff(recheckId, "VIEW", "public", "v9", "MISSING_IN_TARGET");
        jdbc.update("UPDATE compare_diff SET resolved = TRUE WHERE compare_task_id = ?", originalId);

        Map<String, Object> view = recheckService.view(originalId, recheckId);
        assertThat(view.get("closed")).isEqualTo(Boolean.FALSE);
    }

    @Test
    void recheckEndpointCreatesLinkedTask() throws Exception {
        // 等待无运行中任务（串行约束）
        awaitNoRunningTask();

        String body = mvc.perform(post("/api/compare-tasks/" + originalId + "/recheck"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.compareTaskId").isNotEmpty())
                .andExpect(jsonPath("$.data.taskId").isNotEmpty())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        long newId = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data.compareTaskId")).longValue();
        Long recheckOf = jdbc.queryForObject(
                "SELECT recheck_of FROM compare_task WHERE id = ?", Long.class, newId);
        assertThat(recheckOf).isEqualTo(originalId);

        String taskType = jdbc.queryForObject(
                "SELECT t.type FROM compare_task ct JOIN task t ON t.id = ct.task_id WHERE ct.id = ?",
                String.class, newId);
        assertThat(taskType).isEqualTo("COMPARE");

        awaitNoRunningTask();
    }

    @Test
    void recheckRejectedForRunningOrMissingTask() throws Exception {
        // 不存在的原任务
        mvc.perform(post("/api/compare-tasks/999999/recheck"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000));

        // 进行中的原任务
        Long runningTaskId = insertCompareTask("RUNNING");
        long runningCompareId = jdbc.queryForObject(
                "SELECT MAX(id) FROM compare_task", Long.class);
        mvc.perform(post("/api/compare-tasks/" + runningCompareId + "/recheck"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000));

        jdbc.update("DELETE FROM compare_task WHERE id = ?", runningCompareId);
        jdbc.update("DELETE FROM task WHERE id = ?", runningTaskId);
    }

    @Test
    void recheckViewEndpointWorks() throws Exception {
        long recheckId = insertCompareTask("COMPLETED");
        jdbc.update("UPDATE compare_task SET recheck_of = ? WHERE id = ?", originalId, recheckId);
        jdbc.update("UPDATE compare_diff SET resolved = TRUE WHERE compare_task_id = ?", originalId);

        mvc.perform(get("/api/compare-tasks/" + recheckId + "/recheck-view"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.closed").value(true))
                .andExpect(jsonPath("$.data.originalId").value(originalId));
    }

    private void awaitNoRunningTask() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            Integer running = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM task WHERE status IN ('PENDING','RUNNING')", Integer.class);
            if (running == 0) {
                return;
            }
            Thread.sleep(50);
        }
    }
}
