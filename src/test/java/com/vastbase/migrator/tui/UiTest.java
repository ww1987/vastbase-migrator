package com.vastbase.migrator.tui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UiTest {

    @Test
    void parseSummaryAggregatesDiffsAndFiltersZeroDimensions() {
        String raw = "{\"TABLE\":{\"objects\":5,\"diffs\":3},\"INDEX\":{\"objects\":2,\"diffs\":0},\"VIEW\":{\"objects\":1,\"diffs\":2}}";
        Ui.SummaryInfo info = Ui.parseSummary(raw);
        assertThat(info).isNotNull();
        assertThat(info.totalDiffs()).isEqualTo(5);
        assertThat(info.dims()).hasSize(2);
        assertThat(info.dims().get(0).label()).isEqualTo("表");
        assertThat(info.dims().get(1).label()).isEqualTo("视图");
        assertThat(Ui.summaryBrief(raw)).isEqualTo("共 5 条差异：表 3、视图 2");
    }

    @Test
    void parseSummaryHandlesEmptyInvalidAndNull() {
        assertThat(Ui.parseSummary(null)).isNull();
        assertThat(Ui.parseSummary("")).isNull();
        assertThat(Ui.parseSummary("not-json")).isNull();
        assertThat(Ui.summaryBrief(null)).isEmpty();
        Ui.SummaryInfo empty = Ui.parseSummary("{}");
        assertThat(empty).isNotNull();
        assertThat(empty.totalDiffs()).isZero();
        assertThat(Ui.summaryBrief("{}")).isEqualTo("未发现差异");
    }

    @Test
    void labelMappingsMatchFrontend() {
        assertThat(Ui.dimensionLabel("TRIGGER")).isEqualTo("触发器");
        assertThat(Ui.dimensionLabel("UNKNOWN_DIM")).isEqualTo("UNKNOWN_DIM");
        assertThat(Ui.diffTypeText("MISSING_IN_TARGET")).isEqualTo("目标库缺失");
        assertThat(Ui.diffTypeText("DEF_MISMATCH")).isEqualTo("定义不一致");
        assertThat(Ui.diffTypeText("EXTRA_IN_TARGET")).isEqualTo("目标库多余");
        assertThat(Ui.roleText("SOURCE")).isEqualTo("源库");
        assertThat(Ui.statusText("RUNNING")).isEqualTo("执行中");
        assertThat(Ui.phaseText("DROP")).isEqualTo("删除");
        assertThat(Ui.ddlExecText(null)).isEqualTo("未执行");
        assertThat(Ui.ddlExecText("")).isEqualTo("未执行");
        assertThat(Ui.verifyResultText("CHECKSUM_MISMATCH")).isEqualTo("checksum 不一致");
    }

    @Test
    void migrateStepTextPrioritizesTaskStatus() {
        Map<String, Object> row = new HashMap<>();
        row.put("step", "DUMPING");
        row.put("taskStatus", "FAILED");
        assertThat(Ui.migrateStepText(row)).isEqualTo("失败");
        row.put("taskStatus", "CANCELLED");
        assertThat(Ui.migrateStepText(row)).isEqualTo("已取消");
        row.put("taskStatus", "RUNNING");
        assertThat(Ui.migrateStepText(row)).isEqualTo("执行中");
        row.put("taskStatus", null);
        row.put("step", "DONE");
        assertThat(Ui.migrateStepText(row)).isEqualTo("已完成");
        row.put("step", "RESTORING");
        assertThat(Ui.migrateStepText(row)).isEqualTo("restore 中");
        row.put("step", "PRECHECK");
        assertThat(Ui.migrateStepText(row)).isEqualTo("待启动");
        assertThat(Ui.isMigrateActive(row)).isFalse();
        row.put("status", "RUNNING");
        assertThat(Ui.isMigrateActive(row)).isTrue();
        assertThat(Ui.canMigrateRetry(row)).isFalse();
        row.put("taskId", 9L);
        row.put("status", "FAILED");
        row.put("taskStatus", "FAILED");
        assertThat(Ui.canMigrateRetry(row)).isTrue();
    }

    @Test
    void tableStateRules() {
        assertThat(Ui.tableState(Map.of("dumpStatus", "DONE", "restoreStatus", "DONE"))).isEqualTo("DONE");
        assertThat(Ui.tableState(Map.of("dumpStatus", "DONE", "restoreStatus", "FAILED"))).isEqualTo("FAILED");
        assertThat(Ui.tableState(Map.of("dumpStatus", "DONE", "restoreStatus", "UNKNOWN"))).isEqualTo("UNKNOWN");
        assertThat(Ui.tableState(Map.of("dumpStatus", "PENDING", "restoreStatus", "PENDING"))).isEqualTo("PENDING");
    }

    @Test
    void checksumVerdictAndSummaryBranches() {
        Map<String, Object> row = new HashMap<>();
        assertThat(Ui.checksumVerdict(row)).isEqualTo("未抽检");
        assertThat(Ui.checksumSummary(row)).isEqualTo("仅行数比对");

        row.put("checksumMode", "SHARD");
        row.put("checksumSource", "abc");
        row.put("checksumTarget", "abc");
        row.put("checksumSampled", 5L);
        row.put("checksumTotal", 10L);
        row.put("checksumDiff", 0L);
        assertThat(Ui.checksumVerdict(row)).isEqualTo("一致");
        assertThat(Ui.checksumSummary(row)).isEqualTo("采样 5/10 个分片，全部一致");

        row.put("checksumTarget", "xyz");
        row.put("checksumDiff", 1L);
        assertThat(Ui.checksumVerdict(row)).isEqualTo("不一致");
        assertThat(Ui.checksumSummary(row)).isEqualTo("采样 5/10 个分片，1 个分片不一致");

        row.put("checksumTarget", "abc");
        row.put("checksumTotal", 0L);
        assertThat(Ui.checksumSummary(row)).isEqualTo("空表，无差异");
        row.put("checksumTarget", "xyz");
        assertThat(Ui.checksumSummary(row)).isEqualTo("空表校验存在差异");

        row.clear();
        row.put("checksumMode", "ROW");
        row.put("checksumSource", "aa");
        row.put("checksumTarget", "aa");
        row.put("checksumSampled", 100L);
        row.put("checksumDiff", 0L);
        assertThat(Ui.checksumSummary(row)).isEqualTo("采样 100 行，全部一致");
        row.put("checksumTarget", "bb");
        row.put("checksumDiff", null);
        assertThat(Ui.checksumVerdict(row)).isEqualTo("不一致");
        assertThat(Ui.checksumSummary(row)).isEqualTo("采样 100 行，聚合结果不一致（未定位差异行数）");

        Map<String, Object> legacy = new HashMap<>();
        legacy.put("checksumSource", "a");
        legacy.put("checksumTarget", "a");
        assertThat(Ui.checksumSummary(legacy)).isEqualTo("已比对，结果一致");
    }

    @Test
    void ddlBatchStatusBranches() {
        assertThat(Ui.ddlBatchStatus(List.of())).isEqualTo("未执行");
        assertThat(Ui.ddlBatchStatus(items(null, null))).isEqualTo("未执行");
        assertThat(Ui.ddlBatchStatus(items("SUCCESS", "SUCCESS"))).isEqualTo("全部成功");
        assertThat(Ui.ddlBatchStatus(items("SUCCESS", "FAILED"))).isEqualTo("失败 1");
        assertThat(Ui.ddlBatchStatus(items("MANUAL", "MANUAL"))).isEqualTo("需人工 2");
        assertThat(Ui.ddlBatchStatus(items("MANUAL", "SUCCESS"))).isEqualTo("含人工 1");
        assertThat(Ui.ddlBatchStatus(items("SUCCESS", "PENDING"))).isEqualTo("部分成功");
    }

    private List<Map<String, Object>> items(String... statuses) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (String s : statuses) {
            Map<String, Object> m = new HashMap<>();
            m.put("execStatus", s);
            list.add(m);
        }
        return list;
    }

    @Test
    void displayWidthAndChineseAlignment() {
        assertThat(Ui.width("中文ab")).isEqualTo(6);
        assertThat(Ui.truncate("中文ab", 10)).isEqualTo("中文ab");
        assertThat(Ui.truncate("中文ab", 5)).isEqualTo("中文…");
        assertThat(Ui.width(Ui.truncate("中文ab", 5))).isEqualTo(5);
        assertThat(Ui.truncate("abcdef", 0)).isEmpty();
        assertThat(Ui.padRight("中文", 6)).isEqualTo("中文  ");
        assertThat(Ui.width(Ui.fit("中文abc", 6))).isEqualTo(6);
    }

    @Test
    void sanitizeStripsControlCharsAndAnsiEsc() {
        assertThat(Ui.sanitize("a\u001b[31mb\u001b[0m")).doesNotContain("\u001b");
        assertThat(Ui.sanitize("a\tb\nc")).isEqualTo("a b c");
        assertThat(Ui.sanitize(null)).isEmpty();
    }

    @Test
    void wrapLinesByDisplayWidth() {
        List<String> lines = Ui.wrapLines("中文中文\nab", 4);
        assertThat(lines).containsExactly("中文", "中文", "ab");
        List<String> onlyNewline = Ui.wrapLines("a\nb", 10);
        assertThat(onlyNewline).containsExactly("a", "b");
        assertThat(Ui.wrapLines("", 10)).containsExactly("");
    }

    @Test
    void formatHelpers() {
        assertThat(Ui.dash(null)).isEqualTo("-");
        assertThat(Ui.dash("")).isEqualTo("-");
        assertThat(Ui.num("42")).isEqualTo(42L);
        assertThat(Ui.num("bad")).isNull();
        assertThat(Ui.humanSize(null)).isEqualTo("-");
        assertThat(Ui.humanSize(0L)).isEqualTo("0 B");
        assertThat(Ui.humanSize(1536L)).contains("KB");
        assertThat(Ui.humanSize(2L * 1024 * 1024)).contains("MB");
    }
}
