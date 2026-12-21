package com.vastbase.migrator.ddl;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.task.TaskService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class DdlExecutorTest {

    @Autowired
    private DdlExecutor ddlExecutor;

    @Autowired
    private TaskService taskService;

    @Autowired
    private JdbcTemplate jdbc;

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

        compareTaskId = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id), 0) + 1 FROM compare_task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (1, 2)");

        taskId = taskService.createTask("DDL_TEST", compareTaskId);
        target = java.sql.DriverManager.getConnection(
                "jdbc:h2:mem:ddl_target;DB_CLOSE_DELAY=-1", "sa", "");
        try (var st = target.createStatement()) {
            st.execute("DROP ALL OBJECTS");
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

    private void insertDiff(long id, String dimension, String objSchema, String objName,
                            String diffType, String sourceDef, String targetDef) {
        jdbc.update("INSERT INTO compare_diff (id, compare_task_id, dimension, obj_schema, obj_name, "
                        + "diff_type, source_def, target_def) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, compareTaskId, dimension, objSchema, objName, diffType, sourceDef, targetDef);
    }

    private long insertDdl(Long diffId, int batch, String phase, String objType, String sql) {
        jdbc.update("INSERT INTO ddl_item (compare_task_id, diff_id, batch_no, phase, obj_type, sql_text, exec_status) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'PENDING')",
                compareTaskId, diffId, batch, phase, objType, sql);
        return jdbc.queryForObject("SELECT MAX(id) FROM ddl_item", Long.class);
    }

    /** 失败器：命中规则的 SQL 抛异常 */
    private DdlExecutor.FailureInjector failOn(String phase, String contains) {
        return (sql, p) -> {
            if (p.equals(phase) && sql.contains(contains)) {
                throw new SQLException("injected-failure: " + sql);
            }
        };
    }

    private DdlExecutor.FailureInjector neverFail() {
        return (sql, p) -> { };
    }

    @Test
    void oneFailureDoesNotStopRemainingItems() throws SQLException {
        insertDdl(null, 3, "CREATE", "public.a", "CREATE TABLE public.a (id int4)");
        insertDdl(null, 3, "CREATE", "public.b", "CREATE TABLE public.b (id int4)");
        insertDdl(null, 3, "CREATE", "public.c", "CREATE TABLE public.c (id int4)");
        insertDdl(null, 4, "CREATE", "public.idx", "CREATE INDEX idx ON public.a (id)");
        insertDdl(null, 6, "CREATE", "public.v", "CREATE VIEW public.v AS SELECT id FROM public.a");

        Map<String, Object> summary = ddlExecutor.execute(compareTaskId, target,
                taskHandle(), failOn("CREATE", "public.b"));

        assertThat(summary.get("success")).isEqualTo(4);
        assertThat(summary.get("failed")).isEqualTo(1);
        assertThat(summary.get("recovered")).isEqualTo(0);

        // 第 2 条 FAILED 且 error 为友好中文提示（不暴露原始异常），其余 SUCCESS
        List<Map<String, Object>> items = ddlExecutor.listAll(compareTaskId);
        for (Map<String, Object> item : items) {
            String objType = (String) item.get("objType");
            if (objType.equals("public.b")) {
                assertThat(item.get("execStatus")).isEqualTo("FAILED");
                assertThat((String) item.get("execError")).contains("DDL 语句执行失败")
                        .doesNotContain("injected-failure");
            } else {
                assertThat(item.get("execStatus")).isEqualTo("SUCCESS");
            }
        }
        // H2 中对象确实存在
        assertThat(tableExists("public.a")).isTrue();
        assertThat(tableExists("public.b")).isFalse();
        assertThat(tableExists("public.c")).isTrue();
    }

    @Test
    void dropTableWithDataIsAllowedBecauseSourceIsAuthoritative() throws SQLException {
        insertDiff(20, "TABLE", "public", "data_t", "DEF_MISMATCH", "id int8", "id int4");
        insertDdl(20L, 0, "DROP", "public.data_t", "DROP TABLE public.data_t");
        insertDdl(20L, 3, "CREATE", "public.data_t", "CREATE TABLE public.data_t (id int8)");
        try (var st = target.createStatement()) {
            st.execute("CREATE TABLE public.data_t (id int4)");
            st.execute("INSERT INTO public.data_t VALUES (1)");
        }

        Map<String, Object> summary = ddlExecutor.execute(compareTaskId, target, taskHandle(), neverFail());

        assertThat(summary.get("success")).isEqualTo(2);
        assertThat(summary.get("failed")).isEqualTo(0);
        assertThat(tableExists("public.data_t")).isTrue();
    }

    @Test
    void dropSuccessWithCreateFailRestoresFromTargetDef() throws SQLException {
        insertDiff(10, "TABLE", "public", "t2", "DEF_MISMATCH", "id int8", "id int4");
        insertDdl(10L, 0, "DROP", "public.t2", "DROP TABLE public.t2");
        insertDdl(10L, 3, "CREATE", "public.t2", "CREATE TABLE public.t2 (id int8)");

        // 先在目标库放一个旧对象（将被 DROP）
        try (var st = target.createStatement()) {
            st.execute("CREATE TABLE public.t2 (id int4)");
        }

        Map<String, Object> summary = ddlExecutor.execute(compareTaskId, target,
                taskHandle(), failOn("CREATE", "id int8"));

        assertThat(summary.get("recovered")).isEqualTo(1);
        assertThat(summary.get("leftovers")).isNull();

        // 目标库中 t2 恢复为 target_def 定义（id int4）
        assertThat(tableExists("public.t2")).isTrue();
        try (var rs = target.createStatement().executeQuery(
                "SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'T2' AND COLUMN_NAME = 'ID'")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("DATA_TYPE")).isEqualToIgnoringCase("INTEGER");
        }
        // 恢复记录写入 task_log
        Integer restoreLogs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_log WHERE task_id = ? AND content LIKE '%恢复%'",
                Integer.class, taskId);
        assertThat(restoreLogs).isGreaterThanOrEqualTo(1);
    }

    @Test
    void recoveryUsesPersistedSnapshotOrderedByStage() throws SQLException {
        insertDiff(10, "TABLE", "public", "t2", "DEF_MISMATCH", "id int8", "id int4");
        insertDdl(10L, 0, "DROP", "public.t2", "DROP TABLE public.t2");
        insertDdl(10L, 3, "CREATE", "public.t2", "CREATE TABLE public.t2 (id int8)");
        // 快照中故意把 CONSTRAINT 放在 TABLE 前，恢复时应按 stage 排序（TABLE 3 < CONSTRAINT 5）
        String json = "["
                + "{\"stage\":\"CONSTRAINT\",\"seq\":1,\"sql\":\"ALTER TABLE public.t2 ADD CONSTRAINT ck_t2 CHECK (id > 0)\"},"
                + "{\"stage\":\"TABLE\",\"seq\":1,\"sql\":\"CREATE TABLE public.t2 (id int4, name varchar(20))\"}"
                + "]";
        jdbc.update("INSERT INTO ddl_object_snapshot (compare_task_id, diff_id, dimension, obj_schema, obj_name, snapshot_json) "
                + "VALUES (?, ?, 'TABLE', 'public', 't2', ?)", compareTaskId, 10L, json);

        try (var st = target.createStatement()) {
            st.execute("CREATE TABLE public.t2 (id int4)");
        }

        Map<String, Object> summary = ddlExecutor.execute(compareTaskId, target,
                taskHandle(), failOn("CREATE", "id int8"));

        assertThat(summary.get("recovered")).isEqualTo(1);
        assertThat(summary.get("leftovers")).isNull();
        // 快照中的附加列与约束都恢复成功（不是旧 target_def 的单列定义）
        try (var rs = target.createStatement().executeQuery("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
                WHERE TABLE_NAME = 'T2' AND COLUMN_NAME = 'NAME'""")) {
            assertThat(rs.next() && rs.getInt(1) == 1).isTrue();
        }
        try (var rs = target.createStatement().executeQuery("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS
                WHERE TABLE_NAME = 'T2' AND CONSTRAINT_NAME = 'CK_T2'""")) {
            assertThat(rs.next() && rs.getInt(1) == 1).isTrue();
        }
        assertThat(jdbc.queryForObject(
                "SELECT restore_status FROM ddl_object_snapshot WHERE compare_task_id = ? AND diff_id = ?",
                String.class, compareTaskId, 10L)).isEqualTo("RESTORED");
    }

    @Test
    void restoreFailureProducesLeftoverListWithoutInterrupting() throws SQLException {
        insertDiff(10, "TABLE", "public", "t2", "DEF_MISMATCH", "id int8", "id int4");
        insertDdl(10L, 0, "DROP", "public.t2", "DROP TABLE public.t2");
        insertDdl(10L, 3, "CREATE", "public.t2", "CREATE TABLE public.t2 (id int8)");
        insertDdl(null, 3, "CREATE", "public.other", "CREATE TABLE public.other (id int4)");

        // 失败器：对 t2 的所有 CREATE（含恢复语句）都失败
        DdlExecutor.FailureInjector failAllCreates = (sql, p) -> {
            if (p.equals("CREATE") && sql.contains("public.t2")) {
                throw new SQLException("restore-failure");
            }
        };

        try (var st = target.createStatement()) {
            st.execute("CREATE TABLE public.t2 (id int4)");
        }

        Map<String, Object> summary = ddlExecutor.execute(compareTaskId, target, taskHandle(), failAllCreates);

        // 任务不中断（返回 summary），遗留清单含对象名与原定义
        assertThat(summary.get("failed")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, String>> leftovers = (List<Map<String, String>>) summary.get("leftovers");
        assertThat(leftovers).hasSize(1);
        assertThat(leftovers.get(0).get("objKey")).isEqualTo("public.t2");
        assertThat(leftovers.get(0).get("def")).isEqualTo("id int4");

        // 后续其他对象不受影响
        assertThat(tableExists("public.other")).isTrue();
    }

    @Test
    void dropFailureSkipsRestore() throws SQLException {
        insertDiff(10, "TABLE", "public", "t2", "DEF_MISMATCH", "id int8", "id int4");
        insertDdl(10L, 0, "DROP", "public.t2", "DROP TABLE public.t2");
        insertDdl(10L, 3, "CREATE", "public.t2", "CREATE TABLE public.t2 (id int8)");

        Map<String, Object> summary = ddlExecutor.execute(compareTaskId, target,
                taskHandle(), failOn("DROP", "public.t2"));

        assertThat(summary.get("failed")).isEqualTo(1);
        assertThat(summary.get("recovered")).isEqualTo(0);
        // DROP 失败 → 不触发恢复流程
        Integer restoreLogs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_log WHERE task_id = ? AND content LIKE '%恢复%'",
                Integer.class, taskId);
        assertThat(restoreLogs).isZero();
    }

    @Test
    void retryFailedItemExecutesImmediately() throws SQLException {
        insertDdl(null, 3, "CREATE", "public.a", "CREATE TABLE public.a (id int4)");
        Long ddlId = insertDdl(null, 3, "CREATE", "public.b", "CREATE TABLE public.b (id int4)");

        Map<String, Object> summary = ddlExecutor.execute(compareTaskId, target,
                taskHandle(), failOn("CREATE", "public.b"));
        assertThat(summary.get("failed")).isEqualTo(1);

        // retry 同步执行，不注入失败 → 成功
        Map<String, Object> retryResult = ddlExecutor.retryOne(ddlId, target, neverFail());
        assertThat(retryResult.get("success")).isEqualTo(Boolean.TRUE);

        String status = jdbc.queryForObject(
                "SELECT exec_status FROM ddl_item WHERE id = ?", String.class, ddlId);
        assertThat(status).isEqualTo("SUCCESS");
        assertThat(tableExists("public.b")).isTrue();
    }

    @Test
    void unreachableTargetReuses1001() {
        assertThatThrownBy(() -> ddlExecutor.openTargetConnection(
                new DdlExecutor.DbTarget("127.0.0.1", 1, "appdb", "u", "p")))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(1001));
    }

    private boolean tableExists(String qualifiedName) throws SQLException {
        String name = qualifiedName.substring(qualifiedName.indexOf('.') + 1).toUpperCase();
        try (var rs = target.createStatement().executeQuery(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = '" + name + "'")) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    private com.vastbase.migrator.task.TaskHandle taskHandle() {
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
