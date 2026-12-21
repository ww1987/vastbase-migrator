package com.vastbase.migrator.ddl;

import com.vastbase.migrator.compare.CatalogReader;
import com.vastbase.migrator.compare.CompareEngine;
import com.vastbase.migrator.task.TaskHandle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 PostgreSQL 联调：采集快照 → DROP → CREATE 失败 → 自动恢复 → 全维度复检零差异。
 * 默认不执行；运行：mvn -o test -Dtest=PostgresSnapshotIntegrationTest -Dpg.it=true
 * 可选参数：-Dpg.it.host / pg.it.port / pg.it.user / pg.it.password
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "pg.it", matches = "true")
class PostgresSnapshotIntegrationTest {

    private static final String ROLE = "snap_reader";
    private static final String SRC_DB = "snap_src_it";
    private static final String DST_DB = "snap_dst_it";

    @Autowired
    private DdlExecutor ddlExecutor;

    @Autowired
    private CompareEngine compareEngine;

    @Autowired
    private JdbcTemplate jdbc;

    private String host;
    private int port;
    private String user;
    private String password;
    private Connection admin;
    private Connection source;
    private Connection target;
    private long ddlCompareTaskId;
    private final List<String> logs = new ArrayList<>();

    @BeforeEach
    void setUp() throws SQLException {
        host = System.getProperty("pg.it.host", "127.0.0.1");
        port = Integer.parseInt(System.getProperty("pg.it.port", "55432"));
        user = System.getProperty("pg.it.user", "postgres");
        password = System.getProperty("pg.it.password", "postgres");

        jdbc.update("DELETE FROM ddl_object_snapshot");
        jdbc.update("DELETE FROM ddl_item");
        jdbc.update("DELETE FROM report_file");
        jdbc.update("DELETE FROM compare_diff");
        jdbc.update("DELETE FROM compare_task");
        jdbc.update("DELETE FROM task_log");

        admin = DriverManager.getConnection(url("postgres"), user, password);
        try (Statement st = admin.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + SRC_DB + " WITH (FORCE)");
            st.execute("DROP DATABASE IF EXISTS " + DST_DB + " WITH (FORCE)");
            st.execute("CREATE DATABASE " + SRC_DB);
            st.execute("CREATE DATABASE " + DST_DB);
            st.execute("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + ROLE
                    + "') THEN CREATE ROLE " + ROLE + "; END IF; END $$");
        }
        source = DriverManager.getConnection(url(SRC_DB), user, password);
        target = DriverManager.getConnection(url(DST_DB), user, password);
        initSchema(source);
        initSchema(target);
    }

    @AfterEach
    void tearDown() throws SQLException {
        close(source);
        close(target);
        close(admin);
    }

    @Test
    void captureDropFailRestoreAndRecheck() throws SQLException {
        // 1. 基线：两个库结构完全一致，真实目录比对应为 0 差异
        long baselineTaskId = insertCompareTask();
        runCompare(baselineTaskId);
        List<Map<String, Object>> baselineDiffs = jdbc.queryForList(
                "SELECT dimension, obj_schema, obj_name, diff_type, source_def, target_def "
                        + "FROM compare_diff WHERE compare_task_id = ?", baselineTaskId);
        assertThat(baselineDiffs).as("基线差异: " + baselineDiffs).isEmpty();

        long orderSeqLast = queryLong(target, "SELECT last_value FROM public.t_order_id_seq");
        boolean orderSeqCalled = queryBool(target, "SELECT is_called FROM public.t_order_id_seq");
        long reportSeqLast = queryLong(target, "SELECT last_value FROM public.seq_report");
        boolean reportSeqCalled = queryBool(target, "SELECT is_called FROM public.seq_report");
        assertThat(orderSeqLast).isEqualTo(2L);
        assertThat(reportSeqLast).isEqualTo(12345L);

        // 2. 构造 10 个维度的 DEF_MISMATCH 任务：DROP 全部成功，CREATE 全部故意失败
        ddlCompareTaskId = insertCompareTask();
        seedDiffAndDdl("TRIGGER", "public", "t_user.trg_user_audit",
                "CREATE TRIGGER trg_user_audit AFTER INSERT ON public.t_user FOR EACH ROW EXECUTE FUNCTION public.fn_audit()",
                "CREATE TRIGGER trg_user_audit AFTER INSERT ON public.t_user FOR EACH ROW EXECUTE FUNCTION public.fn_audit()",
                8, "DROP TRIGGER trg_user_audit ON public.t_user",
                "CREATE TRIGGER trg_user_audit AFTER INSERT ON public.t_user FOR EACH ROW EXECUTE FUNCTION public.no_such_fn()");
        seedDiffAndDdl("FUNCTION", "public", "fn_util(x integer)",
                "CREATE FUNCTION public.fn_util(x integer) RETURNS integer LANGUAGE sql IMMUTABLE AS 'SELECT $1 + 1'",
                "CREATE FUNCTION public.fn_util(x integer) RETURNS integer LANGUAGE sql IMMUTABLE AS 'SELECT $1 + 1'",
                7, "DROP FUNCTION public.fn_util(integer)",
                "CREATE FUNCTION public.fn_util(integer) RETURNS no_such_type LANGUAGE sql AS 'SELECT 1'");
        seedDiffAndDdl("VIEW", "public", "v_order", "select 1", "select 1",
                6, "DROP VIEW public.v_order",
                "CREATE VIEW public.v_order AS SELECT no_such_col FROM public.t_order");
        seedDiffAndDdl("CONSTRAINT", "public", "t_user.ck_user_name",
                "t_user CHECK ((length(name) > 0))", "t_user CHECK ((length(name) > 0))",
                5, "ALTER TABLE public.t_user DROP CONSTRAINT ck_user_name",
                "ALTER TABLE public.t_user ADD CONSTRAINT ck_user_name CHECK (no_such_col > 0)");
        seedDiffAndDdl("INDEX", "public", "idx_user_name",
                "CREATE INDEX idx_user_name ON public.t_user USING btree (name)",
                "CREATE INDEX idx_user_name ON public.t_user USING btree (name)",
                4, "DROP INDEX public.idx_user_name",
                "CREATE INDEX idx_user_name ON public.t_user USING btree (no_such_col)");
        seedDiffAndDdl("PRIVILEGE", "public", "t_user", "postgres=arwdDxt/postgres", "postgres=arwdDxt/postgres",
                9, "REVOKE SELECT ON TABLE public.t_user FROM " + ROLE,
                "GRANT SELECT ON TABLE public.t_user TO no_such_role");
        seedDiffAndDdl("COMMENT", "public", "t_user", "r:旧用户表", "r:用户表",
                10, "COMMENT ON TABLE public.t_user IS NULL",
                "COMMENT ON TABLE public.t_user IS 'bad' EXTRA");
        seedDiffAndDdl("TABLE", "public", "t_order", "id bigint", "id bigint",
                3, "DROP TABLE public.t_order",
                "CREATE TABLE public.t_order (id bigint, bad_col no_such_type)");
        seedDiffAndDdl("SEQUENCE", "public", "seq_report", "start 100 increment 5", "start 100 increment 5",
                2, "DROP SEQUENCE public.seq_report",
                "CREATE SEQUENCE public.seq_report INVALID");
        seedDiffAndDdl("TYPE", "public", "addr_type", "city text, zip text", "city text, zip text",
                1, "DROP TYPE public.addr_type",
                "CREATE TYPE public.addr_type AS (bad no_such_type)");

        // 3. 执行：快照采集 → DROP 成功 → CREATE 失败 → 自动按快照恢复
        Map<String, Object> summary = ddlExecutor.execute(ddlCompareTaskId, target, handle(), (sql, phase) -> { });
        assertThat(summary.get("failed")).isEqualTo(10);
        assertThat(summary.get("recovered")).isEqualTo(10);
        assertThat(summary.get("leftovers")).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_object_snapshot WHERE compare_task_id = ?", Integer.class, ddlCompareTaskId))
                .isEqualTo(10);
        List<Map<String, Object>> statuses = jdbc.queryForList(
                "SELECT restore_status FROM ddl_object_snapshot WHERE compare_task_id = ?", ddlCompareTaskId);
        assertThat(statuses).allSatisfy(r -> assertThat(r.get("RESTORE_STATUS")).isEqualTo("RESTORED"));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_object_snapshot WHERE compare_task_id = ? AND snapshot_json IS NULL",
                Integer.class, ddlCompareTaskId)).isZero();

        // 4. 验证序列当前值/状态被恢复
        assertThat(queryLong(target, "SELECT last_value FROM public.t_order_id_seq")).isEqualTo(orderSeqLast);
        assertThat(queryBool(target, "SELECT is_called FROM public.t_order_id_seq")).isEqualTo(orderSeqCalled);
        assertThat(queryLong(target, "SELECT last_value FROM public.seq_report")).isEqualTo(reportSeqLast);
        assertThat(queryBool(target, "SELECT is_called FROM public.seq_report")).isEqualTo(reportSeqCalled);

        // 5. 复检：真实全维度比对，目标库应与源库恢复为零差异
        long recheckTaskId = insertCompareTask();
        runCompare(recheckTaskId);
        List<Map<String, Object>> remaining = jdbc.queryForList(
                "SELECT dimension, obj_schema, obj_name, diff_type, source_def, target_def "
                        + "FROM compare_diff WHERE compare_task_id = ?", recheckTaskId);
        assertThat(remaining).as("恢复后残留差异: " + remaining).isEmpty();
    }

    private void runCompare(long compareTaskId) {
        CatalogReader sourceReader = new CatalogReader(source, "public", List.of());
        CatalogReader targetReader = new CatalogReader(target, "public", List.of());
        compareEngine.run(handle(), compareTaskId, sourceReader, targetReader);
    }

    private long insertCompareTask() {
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (1, 2)");
        return jdbc.queryForObject("SELECT MAX(id) FROM compare_task", Long.class);
    }

    private long seedDiffAndDdl(String dimension, String schema, String objName, String sourceDef,
                                String targetDef, int createBatch, String dropSql, String createSql) {
        long diffId = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) + 1 FROM compare_diff", Long.class);
        jdbc.update("INSERT INTO compare_diff (id, compare_task_id, dimension, obj_schema, obj_name, diff_type, "
                        + "source_def, target_def) VALUES (?, ?, ?, ?, ?, 'DEF_MISMATCH', ?, ?)",
                diffId, ddlCompareTaskId, dimension, schema, objName, sourceDef, targetDef);
        String objType = schema + "." + objName;
        jdbc.update("INSERT INTO ddl_item (compare_task_id, diff_id, batch_no, phase, obj_type, sql_text, exec_status) "
                + "VALUES (?, ?, 0, 'DROP', ?, ?, 'PENDING')", ddlCompareTaskId, diffId, objType, dropSql);
        jdbc.update("INSERT INTO ddl_item (compare_task_id, diff_id, batch_no, phase, obj_type, sql_text, exec_status) "
                + "VALUES (?, ?, ?, 'CREATE', ?, ?, 'PENDING')", ddlCompareTaskId, diffId, createBatch, objType, createSql);
        return diffId;
    }

    private void initSchema(Connection conn) throws SQLException {
        String script = """
                CREATE TYPE public.order_state AS ENUM ('NEW', 'PAID');
                CREATE TABLE public.t_user (
                    id bigint PRIMARY KEY,
                    name varchar(50) NOT NULL,
                    CONSTRAINT ck_user_name CHECK (length(name) > 0)
                );
                CREATE TABLE public.t_order (
                    id bigserial PRIMARY KEY,
                    user_id bigint NOT NULL REFERENCES public.t_user(id),
                    amount numeric(12,2) DEFAULT 0 NOT NULL,
                    state public.order_state DEFAULT 'NEW'::public.order_state NOT NULL,
                    created_at timestamp DEFAULT now()
                );
                CREATE INDEX idx_order_user ON public.t_order (user_id);
                CREATE TABLE public.t_order_audit (order_id bigint);
                CREATE FUNCTION public.fn_audit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    INSERT INTO public.t_order_audit(order_id) VALUES (NEW.id);
                    RETURN NEW;
                END;
                $$;
                CREATE TRIGGER trg_order_audit AFTER INSERT ON public.t_order
                    FOR EACH ROW EXECUTE FUNCTION public.fn_audit();
                COMMENT ON TABLE public.t_order IS '订单表';
                COMMENT ON COLUMN public.t_order.amount IS '金额';
                GRANT SELECT, INSERT ON TABLE public.t_order TO snap_reader;
                CREATE VIEW public.v_order AS
                    SELECT o.id, o.user_id, o.amount, u.name
                    FROM public.t_order o JOIN public.t_user u ON u.id = o.user_id;
                COMMENT ON VIEW public.v_order IS '订单视图';
                GRANT SELECT ON TABLE public.v_order TO snap_reader;
                COMMENT ON TABLE public.t_user IS '用户表';
                GRANT SELECT ON TABLE public.t_user TO snap_reader;
                CREATE SEQUENCE public.seq_report START WITH 100 INCREMENT BY 5 MINVALUE 1 MAXVALUE 999999 CACHE 2;
                SELECT setval('public.seq_report', 12345, true);
                CREATE INDEX idx_user_name ON public.t_user (name);
                CREATE FUNCTION public.fn_util(x integer) RETURNS integer LANGUAGE sql IMMUTABLE AS 'SELECT $1 + 1';
                CREATE TRIGGER trg_user_audit AFTER INSERT ON public.t_user
                    FOR EACH ROW EXECUTE FUNCTION public.fn_audit();
                CREATE TYPE public.addr_type AS (city text, zip text);
                SELECT nextval('public.t_order_id_seq');
                SELECT nextval('public.t_order_id_seq');
                """;
        try (Statement st = conn.createStatement()) {
            st.execute(script);
        }
    }

    private String url(String db) {
        return "jdbc:postgresql://" + host + ":" + port + "/" + db;
    }

    private static long queryLong(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static boolean queryBool(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getBoolean(1);
        }
    }

    private static void close(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
            }
        }
    }

    private TaskHandle handle() {
        return new TaskHandle() {
            @Override
            public long taskId() {
                return 1L;
            }

            @Override
            public void updateProgress(String progress) {
                logs.add("progress: " + progress);
            }

            @Override
            public void appendLog(String content) {
                logs.add(content);
            }
        };
    }
}
