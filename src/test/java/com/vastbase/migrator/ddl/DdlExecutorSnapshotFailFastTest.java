package com.vastbase.migrator.ddl;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.task.TaskService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class DdlExecutorSnapshotFailFastTest {

    @Autowired
    private DdlExecutor ddlExecutor;

    @Autowired
    private TaskService taskService;

    @Autowired
    private JdbcTemplate jdbc;

    @MockBean
    private ObjectSnapshotService snapshotService;

    private long compareTaskId;
    private long taskId;
    private Connection target;

    @BeforeEach
    void seed() throws SQLException {
        jdbc.update("DELETE FROM ddl_object_snapshot");
        jdbc.update("DELETE FROM ddl_item");
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task_log");
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (1, 2)");
        compareTaskId = jdbc.queryForObject("SELECT MAX(id) FROM compare_task", Long.class);
        taskId = taskService.createTask("DDL_TEST", compareTaskId);
        jdbc.update("INSERT INTO compare_diff (id, compare_task_id, dimension, obj_schema, obj_name, "
                + "diff_type, source_def, target_def) VALUES (100, ?, 'TABLE', 'public', 't2', 'DEF_MISMATCH', 'id int8', 'id int4')",
                compareTaskId);
        jdbc.update("INSERT INTO ddl_item (compare_task_id, diff_id, batch_no, phase, obj_type, sql_text, exec_status) "
                + "VALUES (?, 100, 0, 'DROP', 'public.t2', 'DROP TABLE public.t2', 'PENDING')", compareTaskId);
        jdbc.update("INSERT INTO ddl_item (compare_task_id, diff_id, batch_no, phase, obj_type, sql_text, exec_status) "
                + "VALUES (?, 100, 3, 'CREATE', 'public.t2', 'CREATE TABLE public.t2 (id int8)', 'PENDING')", compareTaskId);
        target = DriverManager.getConnection("jdbc:h2:mem:ddl_target_ff;DB_CLOSE_DELAY=-1", "sa", "");
        try (var st = target.createStatement()) {
            st.execute("CREATE TABLE public.t2 (id int4)");
        }
    }

    @AfterEach
    void clean() throws SQLException {
        try (var st = target.createStatement()) {
            st.execute("DROP ALL OBJECTS");
        }
        target.close();
        jdbc.update("DELETE FROM ddl_object_snapshot");
        jdbc.update("DELETE FROM ddl_item");
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task_log");
    }

    @Test
    void snapshotFailureAbortsBeforeAnyDdlExecution() throws SQLException {
        when(snapshotService.supportsSnapshot(any(Connection.class))).thenReturn(true);
        when(snapshotService.capture(any(Connection.class), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new SQLException("catalog-unavailable"));

        assertThatThrownBy(() -> ddlExecutor.execute(compareTaskId, target, handle(),
                (sql, phase) -> { }))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("快照");

        // 目标库表未被删除
        try (var rs = target.createStatement().executeQuery(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'T2'")) {
            assertThat(rs.next() && rs.getInt(1) == 1).isTrue();
        }
        // 所有 ddl_item 保持 PENDING，未执行任何语句
        Integer executed = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_item WHERE exec_status <> 'PENDING'", Integer.class);
        assertThat(executed).isZero();
        Integer snapshots = jdbc.queryForObject("SELECT COUNT(*) FROM ddl_object_snapshot", Integer.class);
        assertThat(snapshots).isZero();
    }

    private com.vastbase.migrator.task.TaskHandle handle() {
        return new com.vastbase.migrator.task.TaskHandle() {
            @Override
            public long taskId() {
                return taskId;
            }

            @Override
            public void updateProgress(String progress) {
                taskService.updateProgress(taskId, progress);
            }

            @Override
            public void appendLog(String content) {
                taskService.appendLog(taskId, content);
            }
        };
    }
}
