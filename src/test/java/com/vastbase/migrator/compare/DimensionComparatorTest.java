package com.vastbase.migrator.compare;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DimensionComparatorTest {

    private static Map<String, String> defs(String... pairs) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(pairs[i], pairs[i + 1]);
        }
        return m;
    }

    @Test
    void classifiesMissingExtraAndMismatch() {
        Map<String, String> source = defs(
                "public.obj1", "def-1",
                "public.obj2", "def-2");
        Map<String, String> target = defs(
                "public.obj2", "def-2",
                "public.obj3", "def-3");

        List<Diff> diffs = DimensionComparator.compare("INDEX", source, target);

        assertThat(diffs).hasSize(2);
        assertThat(diffs).anySatisfy(d -> {
            assertThat(d.objSchema()).isEqualTo("public");
            assertThat(d.objName()).isEqualTo("obj1");
            assertThat(d.diffType()).isEqualTo("MISSING_IN_TARGET");
            assertThat(d.sourceDef()).isEqualTo("def-1");
            assertThat(d.targetDef()).isNull();
        });
        assertThat(diffs).anySatisfy(d -> {
            assertThat(d.objName()).isEqualTo("obj3");
            assertThat(d.diffType()).isEqualTo("EXTRA_IN_TARGET");
            assertThat(d.sourceDef()).isNull();
            assertThat(d.targetDef()).isEqualTo("def-3");
        });
    }

    @Test
    void identicalDefsProduceNoDiff() {
        List<Diff> diffs = DimensionComparator.compare(
                "VIEW", defs("public.v", "select 1"), defs("public.v", "select 1"));
        assertThat(diffs).isEmpty();
    }

    @Test
    void tableColumnSetComparisonIgnoresColumnOrder() {
        // 列集合一致但顺序不同 → 无差异
        Map<String, String> source = defs(
                "public.t", "id int4, name varchar(50), age int4");
        Map<String, String> target = defs(
                "public.t", "age int4, id int4, name varchar(50)");
        assertThat(DimensionComparator.compare("TABLE", source, target)).isEmpty();

        // 同列数但类型不同 → DEF_MISMATCH
        Map<String, String> mismatchTarget = defs(
                "public.t", "id int8, name varchar(50), age int4");
        List<Diff> diffs = DimensionComparator.compare("TABLE", source, mismatchTarget);
        assertThat(diffs).hasSize(1);
        assertThat(diffs.get(0).diffType()).isEqualTo("DEF_MISMATCH");
        assertThat(diffs.get(0).objSchema()).isEqualTo("public");
        assertThat(diffs.get(0).objName()).isEqualTo("t");
    }

    @Test
    void functionDefNormalizedBeforeCompare() {
        // 仅行首尾空白/空行数不同 → 无差异
        Map<String, String> source = defs(
                "public.f()", "CREATE FUNCTION f() RETURNS int AS $$\n\n  BEGIN\n    RETURN 1;\n  END;\n$$;");
        Map<String, String> target = defs(
                "public.f()", "CREATE FUNCTION f() RETURNS int AS $$\nBEGIN\n  RETURN 1;\nEND;\n$$;");
        assertThat(DimensionComparator.compare("FUNCTION", source, target)).isEmpty();

        // 参数个数不同（objKey 不同）→ MISSING/EXTRA
        Map<String, String> withArg = defs("public.f(int4)", "CREATE FUNCTION f(int) ...");
        List<Diff> diffs = DimensionComparator.compare("FUNCTION", source, withArg);
        assertThat(diffs).hasSize(2);
        assertThat(diffs.stream().map(Diff::diffType))
                .containsExactlyInAnyOrder("MISSING_IN_TARGET", "EXTRA_IN_TARGET");
    }

    @Test
    void defMismatchCarriesBothDefs() {
        List<Diff> diffs = DimensionComparator.compare(
                "SEQUENCE", defs("public.seq", "start 1 increment 1"), defs("public.seq", "start 10 increment 2"));
        assertThat(diffs).hasSize(1);
        Diff d = diffs.get(0);
        assertThat(d.diffType()).isEqualTo("DEF_MISMATCH");
        assertThat(d.sourceDef()).isEqualTo("start 1 increment 1");
        assertThat(d.targetDef()).isEqualTo("start 10 increment 2");
    }

    @Test
    void dimensionRecordedOnEveryDiff() {
        List<Diff> diffs = DimensionComparator.compare(
                "TRIGGER", defs("public.tg", "a"), defs("public.tg2", "b"));
        assertThat(diffs).hasSize(2);
        assertThat(diffs).allSatisfy(d -> assertThat(d.dimension()).isEqualTo("TRIGGER"));
    }
}
