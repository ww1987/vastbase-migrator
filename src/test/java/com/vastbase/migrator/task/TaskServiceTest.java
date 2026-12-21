package com.vastbase.migrator.task;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.model.Task;
import com.vastbase.migrator.model.TaskLog;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class TaskServiceTest {

    @Autowired
    private TaskService taskService;

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 轮询等待任务到达期望状态 */
    private String awaitStatus(long taskId, String expected, Duration timeout) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            Task task = taskService.getTask(taskId);
            if (expected.equals(task.getStatus())) {
                return task.getStatus();
            }
            Thread.sleep(50);
        }
        Task task = taskService.getTask(taskId);
        throw new AssertionError("等待状态 " + expected + " 超时，实际: " + task.getStatus()
                + " error=" + task.getError());
    }

    @Test
    void runningTaskRejectsSecondSubmitWith2001() throws InterruptedException {
        AtomicReference<String> flag = new AtomicReference<>("running");
        long idA = taskService.submit("TEST", null, handle -> {
            while ("running".equals(flag.get())) {
                sleep(20);
            }
        });

        assertThatThrownBy(() -> taskService.submit("TEST", null, handle -> { }))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(2001))
                .hasMessageContaining("当前有任务执行中");

        flag.set("stop");
        awaitStatus(idA, "COMPLETED", Duration.ofSeconds(5));
    }

    @Test
    void normalTaskFlowsToCompletedWithTimestamps() throws InterruptedException {
        long id = taskService.submit("TEST", 42L, handle -> sleep(150));

        // 先观察到 RUNNING
        long deadline = System.currentTimeMillis() + 5000;
        boolean sawRunning = false;
        while (System.currentTimeMillis() < deadline) {
            if ("RUNNING".equals(taskService.getTask(id).getStatus())) {
                sawRunning = true;
                break;
            }
            Thread.sleep(20);
        }
        awaitStatus(id, "COMPLETED", Duration.ofSeconds(5));

        Task task = taskService.getTask(id);
        assertThat(sawRunning).isTrue();
        assertThat(task.getStartedAt()).isNotNull();
        assertThat(task.getFinishedAt()).isNotNull();
        assertThat(task.getBizId()).isEqualTo(42L);
    }

    @Test
    void failingTaskMarksFailedAndNextTaskCanRun() throws InterruptedException {
        long id = taskService.submit("TEST", null, handle -> {
            throw new IllegalStateException("boom-reason");
        });
        awaitStatus(id, "FAILED", Duration.ofSeconds(5));
        Task task = taskService.getTask(id);
        assertThat(task.getError()).contains("任务执行失败").doesNotContain("boom-reason");
        assertThat(task.getFinishedAt()).isNotNull();

        // 失败不阻塞下一个任务
        long next = taskService.submit("TEST", null, handle -> { });
        awaitStatus(next, "COMPLETED", Duration.ofSeconds(5));
    }

    @Test
    void logsSupportIncrementalFetchByAfterSeq() throws InterruptedException {
        long id = taskService.submit("TEST", null, handle -> {
            handle.appendLog("step-1");
            handle.appendLog("step-2");
            handle.appendLog("step-3");
        });
        awaitStatus(id, "COMPLETED", Duration.ofSeconds(5));

        List<TaskLog> all = taskService.getLogs(id, 0);
        assertThat(all).hasSize(3);
        assertThat(all.get(0).getSeq()).isEqualTo(1);
        assertThat(all.get(2).getContent()).isEqualTo("step-3");

        List<TaskLog> afterFirst = taskService.getLogs(id, 1);
        assertThat(afterFirst).hasSize(2);
        assertThat(afterFirst.get(0).getSeq()).isEqualTo(2);
        assertThat(afterFirst.get(1).getSeq()).isEqualTo(3);
    }

    @Test
    void cancelRunningTaskSetsCancelled() throws InterruptedException {
        AtomicReference<String> flag = new AtomicReference<>("running");
        long id = taskService.submit("TEST", null, handle -> {
            while ("running".equals(flag.get())) {
                sleep(20);
            }
        });
        awaitStatus(id, "RUNNING", Duration.ofSeconds(5));

        taskService.cancel(id);
        awaitStatus(id, "CANCELLED", Duration.ofSeconds(5));
        Task task = taskService.getTask(id);
        assertThat(task.getFinishedAt()).isNotNull();

        // 任务内部结束后不得覆盖 CANCELLED
        flag.set("stop");
        sleep(200);
        assertThat(taskService.getTask(id).getStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void cancelObservedByTaskHandle() throws InterruptedException {
        java.util.concurrent.atomic.AtomicBoolean observed = new java.util.concurrent.atomic.AtomicBoolean(false);
        long id = taskService.submit("TEST", null, handle -> {
            while (!handle.isCancelled()) {
                sleep(10);
            }
            observed.set(true);
        });
        awaitStatus(id, "RUNNING", Duration.ofSeconds(5));

        taskService.cancel(id);
        long deadline = System.currentTimeMillis() + 5000;
        while (!observed.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(observed.get()).isTrue();
        awaitStatus(id, "CANCELLED", Duration.ofSeconds(5));
    }

    @Test
    void invalidTransitionThrows() {
        long id = taskService.createTask("TEST", null);
        taskService.markRunning(id);
        assertThatThrownBy(() -> taskService.markRunning(id))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void markRunningOnCompletedTaskThrows() throws InterruptedException {
        long id = taskService.submit("TEST", null, handle -> { });
        awaitStatus(id, "COMPLETED", Duration.ofSeconds(5));
        assertThatThrownBy(() -> taskService.markRunning(id))
                .isInstanceOf(IllegalStateException.class);
    }
}
