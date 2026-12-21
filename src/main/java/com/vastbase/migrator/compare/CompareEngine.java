package com.vastbase.migrator.compare;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vastbase.migrator.task.TaskHandle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 比对引擎核心：按 10 维度循环 → 双库目录数据 → 差集三分类 → compare_diff 批量插入 + summary 汇总。
 * 每维度开始/结束写 task_log、更新 task.progress（AC-203）。
 */
@Component
public class CompareEngine {

    /** 维度数据读取器：返回该维度 Map<objKey, definition> */
    @FunctionalInterface
    public interface DimensionReader {
        Map<String, String> read(String dimension);
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public CompareEngine(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 带进度/日志回调的执行入口（生产接线与进度测试用） */
    public void run(TaskHandle handle, long compareTaskId,
                    DimensionReader sourceReader, DimensionReader targetReader) {
        Map<String, Map<String, Integer>> summary = new LinkedHashMap<>();
        List<Object[]> batchArgs = new ArrayList<>();
        int total = CatalogSql.DIMENSIONS.size();
        int found = 0;
        int index = 0;

        for (String dimension : CatalogSql.DIMENSIONS) {
            if (handle.isCancelled()) {
                handle.appendLog("任务已取消，停止比对，不写入本次部分结果");
                return;
            }
            index++;
            handle.updateProgress("进行到维度 " + dimension + " (" + index + "/" + total + ")，已发现差异 " + found + " 条");
            handle.appendLog("开始比对维度 " + dimension + " (" + index + "/" + total + ")");

            Map<String, String> source = sourceReader.read(dimension);
            Map<String, String> target = targetReader.read(dimension);
            List<Diff> diffs = DimensionComparator.compare(dimension, source, target);

            for (Diff d : diffs) {
                batchArgs.add(new Object[]{
                        compareTaskId, d.dimension(), d.objSchema(), d.objName(),
                        d.diffType(), d.sourceDef(), d.targetDef()});
            }
            found += diffs.size();

            Map<String, Integer> stat = new LinkedHashMap<>();
            stat.put("objects", source.size() + target.size());
            stat.put("diffs", diffs.size());
            summary.put(dimension, stat);

            handle.appendLog("维度 " + dimension + " 完成，发现差异 " + diffs.size() + " 条");
        }

        if (!batchArgs.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO compare_diff (compare_task_id, dimension, obj_schema, obj_name, "
                            + "diff_type, source_def, target_def, resolved) VALUES (?, ?, ?, ?, ?, ?, ?, FALSE)",
                    batchArgs);
        }

        try {
            jdbc.update("UPDATE compare_task SET summary = ? WHERE id = ?",
                    objectMapper.writeValueAsString(summary), compareTaskId);
        } catch (Exception e) {
            throw new IllegalStateException("summary 序列化失败", e);
        }

        handle.updateProgress("比对完成：10/10 维度，共发现差异 " + found + " 条");
    }
}
