package com.vastbase.migrator.compare;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class CompareEngineTest {

    @Autowired
    private CompareEngine compareEngine;

    @Autowired
    private JdbcTemplate jdbc;

    private long compareTaskId;

    @BeforeEach
    void seed() {
        compareTaskId = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id), 0) + 1 FROM compare_task", Long.class);
        jdbc.update("INSERT INTO compare_task (source_conn_id, target_conn_id) VALUES (?, ?)",
                1L, 2L);
        jdbc.update("DELETE FROM compare_diff WHERE compare_task_id = ?", compareTaskId);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM compare_diff WHERE compare_task_id = ?", compareTaskId);
        jdbc.update("DELETE FROM compare_task WHERE id = ?", compareTaskId);
    }

    private static Map<String, String> defs(String... pairs) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(pairs[i], pairs[i + 1]);
        }
        return m;
    }

    @Test
    void runPersistsDiffsAndSummaryConsistently() throws Exception {
        // 12 条差异：TABLE 2 + INDEX 1 + VIEW 3 + FUNCTION 2 + CONSTRAINT 1 + TYPE 1 + SEQUENCE 2
        Map<String, Map<String, String>> source = Map.of(
                "TABLE", defs("public.a", "id int4", "public.b", "id int4", "public.c", "id int4"),
                "INDEX", defs("public.idx1", "btree(a)", "public.idx2", "btree(b)"),
                "VIEW", defs("public.v1", "s1", "public.v2", "s2", "public.v3", "s3"),
                "FUNCTION", defs("public.f1()", "d1", "public.f2()", "d2"),
                "CONSTRAINT", defs("public.pk1", "primary key"),
                "TYPE", defs("public.e1", "enum (a,b)"),
                "SEQUENCE", defs("public.s1", "start 1", "public.s2", "start 1"));
        Map<String, Map<String, String>> target = Map.of(
                // TABLE: public.a 缺失(1) + public.c 类型不同(1) = 2
                "TABLE", defs("public.b", "id int4", "public.c", "id int8"),
                // INDEX: public.idx1 缺失(1)；idx2 相同
                "INDEX", defs("public.idx2", "btree(b)"),
                // VIEW: v1/v2/v3 定义均不同(3)
                "VIEW", defs("public.v1", "t1", "public.v2", "t2", "public.v3", "t3"),
                // FUNCTION: public.f1() 缺失(1) + public.f3() 多余(1) = 2
                "FUNCTION", defs("public.f2()", "d2", "public.f3()", "d3"),
                // CONSTRAINT: public.pk1 定义不同(1)
                "CONSTRAINT", defs("public.pk1", "unique"),
                // TYPE: public.e1 缺失(1)
                "TYPE", defs(),
                // SEQUENCE: s1 相同 + s2 缺失(1) + public.s3 多余(1) = 2
                "SEQUENCE", defs("public.s1", "start 1", "public.s3", "start 5"));

        compareEngine.run(new com.vastbase.migrator.task.TaskHandle() {
            @Override
            public long taskId() {
                return 0;
            }

            @Override
            public void updateProgress(String progress) {
            }

            @Override
            public void appendLog(String content) {
            }
        }, compareTaskId,
                dimension -> source.getOrDefault(dimension, Map.of()),
                dimension -> target.getOrDefault(dimension, Map.of()));

        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ?", Integer.class, compareTaskId);
        assertThat(total).isEqualTo(12);

        // 每个维度行数与 summary JSON 对账
        Integer tableDiffs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_diff WHERE compare_task_id = ? AND dimension = 'TABLE'",
                Integer.class, compareTaskId);
        assertThat(tableDiffs).isEqualTo(2);

        String summary = jdbc.queryForObject(
                "SELECT summary FROM compare_task WHERE id = ?", String.class, compareTaskId);
        JsonNode root = new ObjectMapper().readTree(summary);
        assertThat(root.has("TABLE")).isTrue();
        assertThat(root.get("TABLE").get("diffs").asInt()).isEqualTo(2);
        assertThat(root.get("TABLE").get("objects").asInt()).isEqualTo(5); // 3 源 + 2 目标
        assertThat(root.get("INDEX").get("diffs").asInt()).isEqualTo(1);
        assertThat(root.get("VIEW").get("diffs").asInt()).isEqualTo(3);
        assertThat(root.get("FUNCTION").get("diffs").asInt()).isEqualTo(2);
        assertThat(root.get("SEQUENCE").get("diffs").asInt()).isEqualTo(2);
    }
}
