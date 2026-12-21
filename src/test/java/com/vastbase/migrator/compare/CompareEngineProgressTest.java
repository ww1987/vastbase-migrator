package com.vastbase.migrator.compare;

import com.vastbase.migrator.task.TaskService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class CompareEngineProgressTest {

    @Autowired
    private CompareEngine compareEngine;

    @Autowired
    private TaskService taskService;

    @Autowired
    private JdbcTemplate jdbc;

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String awaitStatus(long taskId, String expected, Duration timeout) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (expected.equals(taskService.getTask(taskId).getStatus())) {
                return expected;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("等待状态 " + expected + " 超时，实际: "
                + taskService.getTask(taskId).getStatus() + " error=" + taskService.getTask(taskId).getError());
    }

    @Test
    void dimensionLogsPairedAndProgressFinal() throws InterruptedException {
        long compareTaskId = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id), 0) + 1 FROM compare_task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (1, 2)");

        long taskId = taskService.submit("COMPARE-PROG", compareTaskId, handle ->
                compareEngine.run(handle, compareTaskId,
                        d -> Map.of("public.x", "def"),
                        d -> Map.of()));

        awaitStatus(taskId, "COMPLETED", Duration.ofSeconds(5));

        List<String> logs = jdbc.queryForList(
                "SELECT content FROM task_log WHERE task_id = ? ORDER BY seq", String.class, taskId);
        long starts = logs.stream().filter(l -> l.contains("开始比对维度")).count();
        long ends = logs.stream().filter(l -> l.contains("完成，发现差异")).count();
        assertThat(starts).isGreaterThanOrEqualTo(3);
        assertThat(ends).isGreaterThanOrEqualTo(3);

        String progress = taskService.getTask(taskId).getProgress();
        assertThat(progress).contains("比对完成").contains("10");
    }

    @Test
    void progressSampledDuringSlowDimension() throws InterruptedException {
        long compareTaskId = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id), 0) + 1 FROM compare_task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (1, 2)");

        AtomicBoolean sampled = new AtomicBoolean(false);
        long taskId = taskService.submit("COMPARE-PROG", compareTaskId, handle -> {
            compareEngine.run(handle, compareTaskId,
                    d -> {
                        sleep(200);
                        return Map.of("public.y", "def-y");
                    },
                    d -> Map.of());
        });

        // 执行中采样 progress，应出现 "维度" 与序号
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            String progress = taskService.getTask(taskId).getProgress();
            if (progress != null && progress.contains("维度") && progress.contains("(")) {
                sampled.set(true);
                break;
            }
            Thread.sleep(30);
        }
        awaitStatus(taskId, "COMPLETED", Duration.ofSeconds(10));
        assertThat(sampled.get()).isTrue();
    }

    @Test
    void incrementalLogFetchNoDupNoMiss() throws InterruptedException {
        long compareTaskId = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id), 0) + 1 FROM compare_task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (1, 2)");

        long taskId = taskService.submit("COMPARE-PROG", compareTaskId, handle ->
                compareEngine.run(handle, compareTaskId,
                        d -> Map.of("public.z", "def-z"),
                        d -> Map.of()));

        awaitStatus(taskId, "COMPLETED", Duration.ofSeconds(5));

        List<com.vastbase.migrator.model.TaskLog> all = taskService.getLogs(taskId, 0);
        assertThat(all).isNotEmpty();

        long firstSeq = all.get(0).getSeq();
        List<com.vastbase.migrator.model.TaskLog> afterFirst = taskService.getLogs(taskId, firstSeq);
        // 增量与全量拼接无重复不遗漏
        assertThat(afterFirst.size()).isEqualTo(all.size() - 1);
        assertThat(afterFirst.get(0).getSeq()).isGreaterThan(firstSeq);
    }
}
