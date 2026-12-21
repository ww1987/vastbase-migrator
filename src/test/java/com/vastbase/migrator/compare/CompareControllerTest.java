package com.vastbase.migrator.compare;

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

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CompareControllerTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanUp() {
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task WHERE type = 'COMPARE'");
        jdbc.update("DELETE FROM task_log");
        jdbc.update("DELETE FROM db_connection");
    }

    @AfterEach
    void waitForWorkerIdle() throws InterruptedException {
        // 等待异步任务结束，避免串行调度阻塞下一个用例
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
        while (System.currentTimeMillis() < deadline) {
            Integer running = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM task WHERE status IN ('PENDING','RUNNING')", Integer.class);
            if (running == 0) {
                return;
            }
            Thread.sleep(50);
        }
    }

    private long createConnection(String name, String role) throws Exception {
        String body = mvc.perform(post("/api/connections")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","role":"%s","host":"127.0.0.1","port":5432,
                                 "database":"appdb","schema":"public","username":"app","password":"p"}"""
                                .formatted(name, role)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data.id")).longValue();
    }

    @Test
    void createCompareTaskPersistsTaskAndCompareTask() throws Exception {
        long sourceId = createConnection("源库", "SOURCE");
        long targetId = createConnection("目标库", "TARGET");

        String body = mvc.perform(post("/api/compare-tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceConnId\":" + sourceId + ",\"targetConnId\":" + targetId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.taskId").isNotEmpty())
                .andExpect(jsonPath("$.data.compareTaskId").isNotEmpty())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        long taskId = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data.taskId")).longValue();
        long compareTaskId = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data.compareTaskId")).longValue();

        String type = jdbc.queryForObject("SELECT type FROM task WHERE id = ?", String.class, taskId);
        assertThat(type).isEqualTo("COMPARE");

        var row = jdbc.queryForMap(
                "SELECT source_conn_id, target_conn_id, task_id FROM compare_task WHERE id = ?", compareTaskId);
        assertThat(((Number) row.get("source_conn_id")).longValue()).isEqualTo(sourceId);
        assertThat(((Number) row.get("target_conn_id")).longValue()).isEqualTo(targetId);
        assertThat(((Number) row.get("task_id")).longValue()).isEqualTo(taskId);

        // task.biz_id 关联 compare_task.id
        Long bizId = jdbc.queryForObject("SELECT biz_id FROM task WHERE id = ?", Long.class, taskId);
        assertThat(bizId).isEqualTo(compareTaskId);
    }

    @Test
    void unknownConnIdRejectedWithoutCreatingTask() throws Exception {
        Integer compareCountBefore = jdbc.queryForObject("SELECT COUNT(*) FROM compare_task", Integer.class);
        Integer taskCountBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM task WHERE type = 'COMPARE'", Integer.class);

        mvc.perform(post("/api/compare-tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceConnId\":999999,\"targetConnId\":999998}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000))
                .andExpect(jsonPath("$.message").isNotEmpty());

        Integer compareCountAfter = jdbc.queryForObject("SELECT COUNT(*) FROM compare_task", Integer.class);
        Integer taskCountAfter = jdbc.queryForObject(
                "SELECT COUNT(*) FROM task WHERE type = 'COMPARE'", Integer.class);
        assertThat(compareCountAfter).isEqualTo(compareCountBefore);
        assertThat(taskCountAfter).isEqualTo(taskCountBefore);
    }
}
