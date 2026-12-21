package com.vastbase.migrator.compare;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class CompareQueryService {

    private final JdbcTemplate jdbc;

    public CompareQueryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 比对任务历史列表（含关联 task 状态与 summary） */
    public List<Map<String, Object>> listTasks() {
        return jdbc.query("""
                SELECT ct.id, ct.source_conn_id, ct.target_conn_id, ct.task_id, ct.recheck_of,
                       ct.summary, t.status, t.created_at
                FROM compare_task ct LEFT JOIN task t ON t.id = ct.task_id
                ORDER BY ct.id DESC""", TASK_MAPPER);
    }

    /** 差异明细分页筛选：dimension / diffType 可选，page 从 1 开始 */
    public Map<String, Object> listDiffs(long compareTaskId, String dimension, String diffType,
                                         int page, int size) {
        requireTask(compareTaskId);

        StringBuilder where = new StringBuilder(" WHERE compare_task_id = ?");
        List<Object> params = new java.util.ArrayList<>();
        params.add(compareTaskId);
        if (dimension != null && !dimension.isBlank()) {
            where.append(" AND dimension = ?");
            params.add(dimension);
        }
        if (diffType != null && !diffType.isBlank()) {
            where.append(" AND diff_type = ?");
            params.add(diffType);
        }

        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_diff" + where, Integer.class, params.toArray());
        int offset = Math.max(0, page - 1) * size;

        List<Map<String, Object>> records = jdbc.query(
                "SELECT id, dimension, obj_schema, obj_name, diff_type, source_def, target_def, resolved "
                        + "FROM compare_diff" + where + " ORDER BY id LIMIT ? OFFSET ?",
                DIFF_MAPPER, appendParams(params, size, offset).toArray());

        Map<String, Object> result = new HashMap<>();
        result.put("total", total);
        result.put("page", page);
        result.put("size", size);
        result.put("records", records);
        return result;
    }

    private void requireTask(long compareTaskId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM compare_task WHERE id = ?", Integer.class, compareTaskId);
        if (count == null || count == 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "比对任务不存在: " + compareTaskId);
        }
    }

    private static List<Object> appendParams(List<Object> params, Object... extra) {
        List<Object> all = new java.util.ArrayList<>(params);
        for (Object o : extra) {
            all.add(o);
        }
        return all;
    }

    private static final RowMapper<Map<String, Object>> TASK_MAPPER = (rs, i) -> {
        Map<String, Object> m = new HashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("sourceConnId", rs.getLong("source_conn_id"));
        m.put("targetConnId", rs.getLong("target_conn_id"));
        m.put("taskId", rs.getObject("task_id") == null ? null : rs.getLong("task_id"));
        m.put("recheckOf", rs.getObject("recheck_of") == null ? null : rs.getLong("recheck_of"));
        m.put("summary", rs.getString("summary"));
        m.put("status", rs.getString("status"));
        Timestamp ts = rs.getTimestamp("created_at");
        m.put("createdAt", ts == null ? null : ts.toLocalDateTime());
        return m;
    };

    private static final RowMapper<Map<String, Object>> DIFF_MAPPER = (rs, i) -> {
        Map<String, Object> m = new HashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("dimension", rs.getString("dimension"));
        m.put("objSchema", rs.getString("obj_schema"));
        m.put("objName", rs.getString("obj_name"));
        m.put("diffType", rs.getString("diff_type"));
        m.put("sourceDef", rs.getString("source_def"));
        m.put("targetDef", rs.getString("target_def"));
        m.put("resolved", rs.getBoolean("resolved"));
        return m;
    };
}
