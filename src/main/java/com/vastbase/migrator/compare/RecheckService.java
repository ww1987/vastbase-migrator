package com.vastbase.migrator.compare;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 复检闭环（技术方案 §5.4，AC-304）：
 * 复检完成后对账——原差异 objKey 在复检差异中不再出现 → resolved=true；
 * 闭环视图返回原差异/复检差异/resolved 状态/清零标志。
 */
@Service
public class RecheckService {

    private final JdbcTemplate jdbc;

    public RecheckService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 对账：原任务差异在复检差异中消失 → resolved=true */
    public void reconcile(long originalCompareTaskId, long recheckCompareTaskId) {
        Set<String> recheckKeys = loadDiffKeys(recheckCompareTaskId);
        List<Long> originalIds = new ArrayList<>();

        jdbc.query("""
                SELECT id, dimension, obj_schema, obj_name FROM compare_diff
                WHERE compare_task_id = ?""", rs -> {
            String key = diffKey(rs.getString("dimension"), rs.getString("obj_schema"), rs.getString("obj_name"));
            if (!recheckKeys.contains(key)) {
                originalIds.add(rs.getLong("id"));
            }
        }, originalCompareTaskId);

        if (!originalIds.isEmpty()) {
            for (Long id : originalIds) {
                jdbc.update("UPDATE compare_diff SET resolved = TRUE WHERE id = ?", id);
            }
        }
    }

    /** 闭环视图：原差异/复检差异/resolved/清零标志 */
    public Map<String, Object> view(long originalCompareTaskId, long recheckCompareTaskId) {
        List<Map<String, Object>> originalDiffs = loadDiffs(originalCompareTaskId);
        List<Map<String, Object>> recheckDiffs = loadDiffs(recheckCompareTaskId);

        long resolvedCount = originalDiffs.stream()
                .filter(d -> Boolean.TRUE.equals(d.get("resolved"))).count();
        boolean closed = recheckDiffs.isEmpty() && resolvedCount == originalDiffs.size();

        Map<String, Object> view = new HashMap<>();
        view.put("originalId", originalCompareTaskId);
        view.put("recheckId", recheckCompareTaskId);
        view.put("originalDiffs", originalDiffs);
        view.put("recheckDiffs", recheckDiffs);
        view.put("originalCount", (long) originalDiffs.size());
        view.put("resolvedCount", resolvedCount);
        view.put("closed", closed);
        return view;
    }

    /** 复检视图端点查询：按复检任务 id 自动关联原任务 */
    public Map<String, Object> viewForRecheck(long recheckCompareTaskId) {
        Long originalId = jdbc.queryForObject(
                "SELECT recheck_of FROM compare_task WHERE id = ?", Long.class, recheckCompareTaskId);
        if (originalId == null) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "该任务不是复检任务: " + recheckCompareTaskId);
        }
        return view(originalId, recheckCompareTaskId);
    }

    private Set<String> loadDiffKeys(long compareTaskId) {
        Set<String> keys = new HashSet<>();
        jdbc.query("""
                SELECT dimension, obj_schema, obj_name FROM compare_diff WHERE compare_task_id = ?""", rs -> {
            keys.add(diffKey(rs.getString("dimension"), rs.getString("obj_schema"), rs.getString("obj_name")));
        }, compareTaskId);
        return keys;
    }

    private List<Map<String, Object>> loadDiffs(long compareTaskId) {
        List<Map<String, Object>> list = new ArrayList<>();
        jdbc.query("""
                SELECT id, dimension, obj_schema, obj_name, diff_type, resolved
                FROM compare_diff WHERE compare_task_id = ? ORDER BY id""", rs -> {
            Map<String, Object> m = new HashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("dimension", rs.getString("dimension"));
            m.put("objKey", rs.getString("obj_schema") + "." + rs.getString("obj_name"));
            m.put("diffType", rs.getString("diff_type"));
            m.put("resolved", rs.getBoolean("resolved"));
            list.add(m);
        }, compareTaskId);
        return list;
    }

    private static String diffKey(String dimension, String schema, String name) {
        return dimension + "|" + (schema == null ? "" : schema) + "." + name;
    }
}
