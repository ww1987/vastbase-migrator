package com.vastbase.migrator.ddl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DdlGeneratorTest {

    private DiffRow diff(long id, String dimension, String objKey, String diffType, String sourceDef) {
        int dot = objKey.indexOf('.');
        return new DiffRow(id, dimension, dot > 0 ? objKey.substring(0, dot) : null,
                dot > 0 ? objKey.substring(dot + 1) : objKey, diffType, sourceDef);
    }

    @Test
    void mixedListProducesCorrectBatchesAndPhases() {
        List<DiffRow> diffs = List.of(
                diff(1, "TABLE", "public.t1", "MISSING_IN_TARGET", "id int4, name varchar(50)"),
                diff(2, "TABLE", "public.t2", "MISSING_IN_TARGET", "id int4"),
                diff(3, "FUNCTION", "public.f(int4)", "DEF_MISMATCH",
                        "CREATE OR REPLACE FUNCTION f(int4) RETURNS int AS $$ BEGIN RETURN 1; END $$;"),
                diff(4, "VIEW", "public.v1", "EXTRA_IN_TARGET", "select 1"));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(), Map.of(), Map.of());

        // 多余对象（EXTRA_IN_TARGET）无任何 DDL
        assertThat(items).noneMatch(i -> i.objType().contains("v1"));

        // 缺失表仅 CREATE，进 batch 3
        List<DdlItem> tableCreates = items.stream()
                .filter(i -> i.objType().equals("public.t1")).toList();
        assertThat(tableCreates).hasSize(1);
        assertThat(tableCreates.get(0).phase()).isEqualTo("CREATE");
        assertThat(tableCreates.get(0).batchNo()).isEqualTo(3);
        assertThat(tableCreates.get(0).sqlText()).contains("CREATE TABLE public.t1");

        // 不一致函数：DROP 进 batch 0 + CREATE 进 batch 7
        List<DdlItem> funcItems = items.stream()
                .filter(i -> i.objType().equals("public.f(int4)")).toList();
        assertThat(funcItems).hasSize(2);
        DdlItem funcDrop = funcItems.stream().filter(i -> i.phase().equals("DROP")).findFirst().orElseThrow();
        DdlItem funcCreate = funcItems.stream().filter(i -> i.phase().equals("CREATE")).findFirst().orElseThrow();
        assertThat(funcDrop.batchNo()).isZero();
        assertThat(funcDrop.sqlText()).startsWith("DROP FUNCTION public.f(int4)");
        assertThat(funcCreate.batchNo()).isEqualTo(7);
        assertThat(funcCreate.diffId()).isEqualTo(3L);
    }

    @Test
    void batchOrderFollowsDependencySequence() {
        List<DiffRow> diffs = List.of(
                diff(1, "TYPE", "public.tp", "MISSING_IN_TARGET", "enum (a,b)"),
                diff(2, "SEQUENCE", "public.sq", "MISSING_IN_TARGET", "start 1 increment 1"),
                diff(3, "TABLE", "public.tb", "MISSING_IN_TARGET", "id int4"),
                diff(4, "INDEX", "public.ix", "MISSING_IN_TARGET", "CREATE INDEX ix ON public.tb (id)"),
                diff(5, "CONSTRAINT", "public.ck", "MISSING_IN_TARGET", "tb CHECK (id > 0)"),
                diff(6, "VIEW", "public.vw", "MISSING_IN_TARGET", "select 1"),
                diff(7, "FUNCTION", "public.fn()", "MISSING_IN_TARGET", "CREATE FUNCTION fn() ..."),
                diff(8, "TRIGGER", "public.tg", "MISSING_IN_TARGET", "CREATE TRIGGER tg ..."),
                diff(9, "PRIVILEGE", "public.pr", "MISSING_IN_TARGET", "user=arwdDxt"));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(), Map.of(), Map.of());

        Map<String, Integer> batchByObj = new java.util.HashMap<>();
        for (DdlItem i : items) {
            batchByObj.putIfAbsent(i.objType(), i.batchNo());
        }
        int prev = -1;
        for (String obj : new String[]{"public.tp", "public.sq", "public.tb", "public.ix", "public.ck",
                "public.vw", "public.fn()", "public.tg", "public.pr"}) {
            int batch = batchByObj.get(obj);
            assertThat(batch).as("batch order for " + obj).isGreaterThan(prev);
            prev = batch;
        }
    }

    @Test
    void commentDimensionGeneratesWithoutNullPointerException() {
        List<DiffRow> diffs = List.of(
                diff(1, "COMMENT", "public.t1", "MISSING_IN_TARGET", "table comment"),
                diff(2, "COMMENT", "public.t2", "DEF_MISMATCH", "old comment"));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(), Map.of(), Map.of());

        assertThat(items).anySatisfy(i -> {
            assertThat(i.dimension()).isEqualTo("COMMENT");
            assertThat(i.phase()).isEqualTo("CREATE");
            assertThat(i.batchNo()).isEqualTo(10);
        });
        List<DdlItem> drops = items.stream().filter(i -> i.phase().equals("DROP")).toList();
        assertThat(drops).hasSize(1);
        assertThat(drops.get(0).batchNo()).isZero();
        assertThat(drops.get(0).dimension()).isEqualTo("COMMENT");
    }

    @Test
    void indexMismatchDropsWithSchemaAndCreatesFromDef() {
        DiffRow d = new DiffRow(1, "INDEX", "public", "idx_a", "DEF_MISMATCH",
                "CREATE INDEX idx_a ON public.t1 (id)", null);

        List<DdlItem> items = new DdlGenerator().generate(100L, List.of(d), Map.of(), Map.of(), Map.of());

        List<DdlItem> drops = items.stream().filter(i -> i.phase().equals("DROP")).toList();
        assertThat(drops).hasSize(1);
        assertThat(drops.get(0).sqlText()).isEqualTo("DROP INDEX public.idx_a");
        List<DdlItem> creates = items.stream().filter(i -> i.phase().equals("CREATE")).toList();
        assertThat(creates).hasSize(1);
        assertThat(creates.get(0).batchNo()).isEqualTo(4);
        assertThat(creates.get(0).sqlText()).isEqualTo("CREATE INDEX idx_a ON public.t1 (id)");
    }

    @Test
    void commentStatementsUseObjectKindAndEscapeQuotes() {
        List<DiffRow> diffs = List.of(
                new DiffRow(1, "COMMENT", "public", "t1.c1", "MISSING_IN_TARGET", "COLUMN:用户'名", null),
                new DiffRow(2, "COMMENT", "public", "t1", "MISSING_IN_TARGET", "r:表注释", null),
                new DiffRow(3, "COMMENT", "public", "v1", "DEF_MISMATCH", "v:旧视图注释", "v:目标注释"));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(), Map.of(), Map.of());

        assertThat(items).anySatisfy(i -> {
            assertThat(i.phase()).isEqualTo("CREATE");
            assertThat(i.sqlText()).isEqualTo("COMMENT ON COLUMN public.t1.c1 IS '用户''名'");
        });
        assertThat(items).anySatisfy(i -> {
            assertThat(i.phase()).isEqualTo("CREATE");
            assertThat(i.sqlText()).isEqualTo("COMMENT ON TABLE public.t1 IS '表注释'");
        });
        assertThat(items).anySatisfy(i -> {
            assertThat(i.phase()).isEqualTo("DROP");
            assertThat(i.sqlText()).isEqualTo("COMMENT ON VIEW public.v1 IS NULL");
        });
    }

    @Test
    void privilegeMismatchGeneratesRevokeAndGrantWithoutOwnerEntries() {
        DiffRow d = new DiffRow(1, "PRIVILEGE", "public", "t1", "DEF_MISMATCH",
                "owner=arwdDxt/owner,alice=r*/owner,=r/owner",
                "owner=arwdDxt/owner,alice=rw/owner,bob=r/owner");

        List<DdlItem> items = new DdlGenerator().generate(100L, List.of(d), Map.of(), Map.of(), Map.of());

        DdlItem drop = items.stream().filter(i -> i.phase().equals("DROP")).findFirst().orElseThrow();
        assertThat(drop.batchNo()).isZero();
        assertThat(drop.sqlText())
                .contains("REVOKE UPDATE ON TABLE public.t1 FROM alice")
                .contains("REVOKE SELECT ON TABLE public.t1 FROM bob")
                .doesNotContain("owner");

        DdlItem create = items.stream().filter(i -> i.phase().equals("CREATE")).findFirst().orElseThrow();
        assertThat(create.batchNo()).isEqualTo(9);
        assertThat(create.sqlText())
                .contains("GRANT SELECT ON TABLE public.t1 TO alice WITH GRANT OPTION")
                .contains("GRANT SELECT ON TABLE public.t1 TO PUBLIC")
                .doesNotContain("owner");
    }

    @Test
    void privilegeFunctionGrantRevokesDefaultPublicExecuteWhenAbsent() {
        DiffRow d = new DiffRow(1, "PRIVILEGE", "public", "fn(integer)", "MISSING_IN_TARGET",
                "owner=X/owner,alice=X/owner", null);

        List<DdlItem> items = new DdlGenerator().generate(100L, List.of(d), Map.of(), Map.of(), Map.of());

        DdlItem create = items.stream().filter(i -> i.phase().equals("CREATE")).findFirst().orElseThrow();
        assertThat(create.batchNo()).isEqualTo(9);
        assertThat(create.sqlText())
                .isEqualTo("REVOKE ALL ON FUNCTION public.fn(integer) FROM PUBLIC;\n"
                        + "GRANT EXECUTE ON FUNCTION public.fn(integer) TO alice");
    }

    @Test
    void dropBatchFollowsCrossDimensionDependencyOrderAndTriggerConstraintSyntax() {
        List<DiffRow> diffs = List.of(
                new DiffRow(1, "TABLE", "public", "t", "DEF_MISMATCH", "id int4", null),
                new DiffRow(2, "INDEX", "public", "idx", "DEF_MISMATCH",
                        "CREATE INDEX idx ON public.t (id)", null),
                new DiffRow(3, "CONSTRAINT", "public", "t.con", "DEF_MISMATCH", "t CHECK (id > 0)", null),
                new DiffRow(4, "VIEW", "public", "v", "DEF_MISMATCH", "select 1", null),
                new DiffRow(5, "FUNCTION", "public", "fn()", "DEF_MISMATCH",
                        "CREATE FUNCTION fn() RETURN 1", null),
                new DiffRow(6, "TRIGGER", "public", "t.tg", "DEF_MISMATCH",
                        "CREATE TRIGGER tg AFTER INSERT ON public.t FOR EACH ROW EXECUTE FUNCTION fn()", null));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(), Map.of(), Map.of());

        List<String> dropDims = items.stream().filter(i -> i.phase().equals("DROP"))
                .map(DdlItem::dimension).toList();
        assertThat(dropDims).containsExactly("TRIGGER", "FUNCTION", "VIEW", "CONSTRAINT", "INDEX", "TABLE");
        assertThat(items).anySatisfy(i -> {
            assertThat(i.dimension()).isEqualTo("TRIGGER");
            assertThat(i.sqlText()).isEqualTo("DROP TRIGGER tg ON public.t");
        });
        assertThat(items).anySatisfy(i -> {
            assertThat(i.dimension()).isEqualTo("CONSTRAINT");
            assertThat(i.sqlText()).isEqualTo("ALTER TABLE public.t DROP CONSTRAINT con");
        });
    }

    @Test
    void compositeTypeCreateUsesAttributeDefinitions() {
        DiffRow d = new DiffRow(1, "TYPE", "public", "comp", "MISSING_IN_TARGET", "a integer, b text", null);

        List<DdlItem> items = new DdlGenerator().generate(100L, List.of(d), Map.of(), Map.of(), Map.of());

        assertThat(items).anySatisfy(i -> {
            assertThat(i.phase()).isEqualTo("CREATE");
            assertThat(i.batchNo()).isEqualTo(1);
            assertThat(i.sqlText()).isEqualTo("CREATE TYPE public.comp AS (a integer, b text)");
        });
    }

    @Test
    void sequenceGetsCreateAndSetvalWithSourceLastValue() {
        List<DiffRow> diffs = List.of(
                diff(1, "SEQUENCE", "public.seq1", "MISSING_IN_TARGET", "start 1 increment 1"));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs,
                Map.of("public.seq1", 42L), Map.of(), Map.of());

        assertThat(items).hasSize(2);
        DdlItem create = items.get(0);
        DdlItem setval = items.get(1);
        assertThat(create.phase()).isEqualTo("CREATE");
        assertThat(create.batchNo()).isEqualTo(2);
        assertThat(create.sqlText()).contains("CREATE SEQUENCE public.seq1");
        assertThat(setval.sqlText()).contains("SELECT setval('public.seq1', 42)");
        assertThat(setval.phase()).isEqualTo("CREATE");
    }

    @Test
    void noDropStatementContainsCascade() {
        List<DiffRow> diffs = List.of(
                diff(1, "TABLE", "public.t1", "DEF_MISMATCH", "id int4"),
                diff(2, "FUNCTION", "public.f()", "DEF_MISMATCH", "CREATE FUNCTION f() ..."),
                diff(3, "VIEW", "public.v", "DEF_MISMATCH", "select 1"));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(), Map.of(), Map.of());

        assertThat(items).allSatisfy(i -> assertThat(i.sqlText()).doesNotContain("CASCADE"));
        assertThat(items).anySatisfy(i -> assertThat(i.phase()).isEqualTo("DROP"));
    }

    @Test
    void functionDependenciesTopologicallySorted() {
        // A 调用 B：B 的 CREATE 必须排在 A 前
        List<DiffRow> diffs = List.of(
                diff(1, "FUNCTION", "public.a()", "MISSING_IN_TARGET", "CREATE FUNCTION a() ..."),
                diff(2, "FUNCTION", "public.b()", "MISSING_IN_TARGET", "CREATE FUNCTION b() ..."));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(),
                Map.of("public.a()", List.of("public.b()")), Map.of());

        List<DdlItem> creates = items.stream().filter(i -> i.phase().equals("CREATE")).toList();
        assertThat(creates).hasSize(2);
        assertThat(creates.get(0).objType()).isEqualTo("public.b()");
        assertThat(creates.get(1).objType()).isEqualTo("public.a()");
    }

    @Test
    void cyclicFunctionDependenciesFallBackToNameOrderWithRemark() {
        List<DiffRow> diffs = List.of(
                diff(1, "FUNCTION", "public.zz()", "MISSING_IN_TARGET", "CREATE FUNCTION zz() ..."),
                diff(2, "FUNCTION", "public.aa()", "MISSING_IN_TARGET", "CREATE FUNCTION aa() ..."));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(),
                Map.of("public.zz()", List.of("public.aa()"),
                        "public.aa()", List.of("public.zz()")), Map.of());

        List<DdlItem> creates = items.stream().filter(i -> i.phase().equals("CREATE")).toList();
        assertThat(creates.get(0).objType()).isEqualTo("public.aa()");
        assertThat(creates.get(1).objType()).isEqualTo("public.zz()");
        // 循环依赖备注写入
        assertThat(items).anySatisfy(i ->
                assertThat(i.remark()).contains("循环依赖"));
    }

    @Test
    void tableDropDependencyReverseOrder() {
        // t1 外键引用 t2（t1 依赖 t2）→ 被依赖者 t2 后 DROP？不：依赖倒序 = 依赖者先删，t1 先 DROP
        List<DiffRow> diffs = List.of(
                diff(1, "TABLE", "public.t1", "DEF_MISMATCH", "id int4"),
                diff(2, "TABLE", "public.t2", "DEF_MISMATCH", "id int4"));

        List<DdlItem> items = new DdlGenerator().generate(100L, diffs, Map.of(),
                Map.of(), Map.of("public.t1", List.of("public.t2")));

        List<DdlItem> drops = items.stream().filter(i -> i.phase().equals("DROP")).toList();
        assertThat(drops).hasSize(2);
        assertThat(drops.get(0).objType()).isEqualTo("public.t1");
        assertThat(drops.get(0).batchNo()).isZero();
        assertThat(drops.get(0).sqlText()).isEqualTo("DROP TABLE public.t1");
    }
}
