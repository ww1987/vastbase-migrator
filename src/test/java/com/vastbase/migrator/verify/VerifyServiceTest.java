package com.vastbase.migrator.verify;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.task.TaskService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class VerifyServiceTest {

    @Autowired
    private VerifyService verifyService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TaskService taskService;

    @Test
    void pickShardIndexesCoversRatioEquidistantly() {
        assertThat(VerifyService.pickShardIndexes(8, 1.0)).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
        assertThat(VerifyService.pickShardIndexes(8, 0.25)).hasSize(2).containsExactly(0, 4);
        assertThat(VerifyService.pickShardIndexes(8, 0.01)).containsExactly(0);
    }

    @Test
    void unionRangeCoversBothSides() {
        assertThat(VerifyService.unionRange(null, null)).isNull();
        assertThat(VerifyService.unionRange(new BigDecimal[]{BigDecimal.ONE, BigDecimal.TEN}, null))
                .containsExactly(BigDecimal.ONE, BigDecimal.TEN);
        assertThat(VerifyService.unionRange(null, new BigDecimal[]{BigDecimal.ONE, BigDecimal.TEN}))
                .containsExactly(BigDecimal.ONE, BigDecimal.TEN);
        assertThat(VerifyService.unionRange(
                new BigDecimal[]{BigDecimal.valueOf(10), BigDecimal.valueOf(20)},
                new BigDecimal[]{BigDecimal.valueOf(5), BigDecimal.valueOf(15)}))
                .containsExactly(BigDecimal.valueOf(5), BigDecimal.valueOf(20));
    }

    @Test
    void rejectsVerifyWhenMigrationNotDone() {
        jdbc.update("DELETE FROM verify_task");
        jdbc.update("DELETE FROM migrate_task");
        jdbc.update("INSERT INTO migrate_task (source_conn_id, target_conn_id, schema_name, parallelism, "
                + "clean_before_restore, step) VALUES (1, 2, 'app', 4, TRUE, 'DUMPING')");
        Long id = jdbc.queryForObject("SELECT MAX(id) FROM migrate_task", Long.class);
        VerifyService.CreateRequest req = new VerifyService.CreateRequest();
        req.setMigrateTaskId(id);

        assertThatThrownBy(() -> verifyService.create(req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("尚未完成");
        jdbc.update("DELETE FROM migrate_task");
    }

    @Test
    void busySchedulerDoesNotLeaveOrphanVerifyTask() throws Exception {
        jdbc.update("DELETE FROM verify_task");
        jdbc.update("DELETE FROM migrate_task");
        jdbc.update("INSERT INTO migrate_task (source_conn_id, target_conn_id, schema_name, parallelism, "
                + "clean_before_restore, step) VALUES (1, 2, 'app', 4, TRUE, 'DONE')");
        Long migrateTaskId = jdbc.queryForObject("SELECT MAX(id) FROM migrate_task", Long.class);
        AtomicBoolean release = new AtomicBoolean(false);
        long blocker = taskService.submit("TEST", null, handle -> {
            while (!release.get()) {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });
        try {
            VerifyService.CreateRequest req = new VerifyService.CreateRequest();
            req.setMigrateTaskId(migrateTaskId);

            assertThatThrownBy(() -> verifyService.create(req))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(2001));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM verify_task", Integer.class)).isZero();
        } finally {
            release.set(true);
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline
                    && !"COMPLETED".equals(taskService.getTask(blocker).getStatus())) {
                Thread.sleep(20);
            }
            jdbc.update("DELETE FROM verify_task");
            jdbc.update("DELETE FROM migrate_task");
        }
    }
}
