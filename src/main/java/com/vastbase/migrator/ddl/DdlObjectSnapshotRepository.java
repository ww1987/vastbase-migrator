package com.vastbase.migrator.ddl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** ddl_object_snapshot 仓储：快照 JSON 持久化、查询与恢复状态记录 */
@Repository
public class DdlObjectSnapshotRepository {

    private static final TypeReference<List<SnapshotStatement>> STATEMENT_LIST = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public DdlObjectSnapshotRepository(JdbcTemplate jdbc, ObjectMapper mapper,
                                       PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(txManager);
    }

    public boolean exists(long compareTaskId, long diffId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ddl_object_snapshot WHERE compare_task_id = ? AND diff_id = ?",
                Integer.class, compareTaskId, diffId);
        return n != null && n > 0;
    }

    /** 同一任务的快照在一个事务内写入 */
    public void saveAll(long compareTaskId, List<CapturedSnapshot> snapshots) {
        if (snapshots.isEmpty()) {
            return;
        }
        tx.executeWithoutResult(status -> {
            for (CapturedSnapshot s : snapshots) {
                jdbc.update("INSERT INTO ddl_object_snapshot (compare_task_id, diff_id, dimension, obj_schema, "
                                + "obj_name, snapshot_json) VALUES (?, ?, ?, ?, ?, ?)",
                        compareTaskId, s.diffId(), s.dimension(), s.objSchema(), s.objName(),
                        writeJson(s.statements()));
            }
        });
    }

    public Optional<List<SnapshotStatement>> findStatements(long compareTaskId, long diffId) {
        List<String> rows = jdbc.query(
                "SELECT snapshot_json FROM ddl_object_snapshot WHERE compare_task_id = ? AND diff_id = ?",
                (rs, i) -> rs.getString(1), compareTaskId, diffId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(mapper.readValue(rows.get(0), STATEMENT_LIST));
        } catch (Exception e) {
            throw new IllegalStateException("快照数据解析失败，请稍后重试或联系管理员", e);
        }
    }

    public void markRestore(long compareTaskId, long diffId, String status, String error) {
        jdbc.update("UPDATE ddl_object_snapshot SET restore_status = ?, restore_error = ? "
                + "WHERE compare_task_id = ? AND diff_id = ?", status, error, compareTaskId, diffId);
    }

    public List<Map<String, Object>> listByTask(long compareTaskId) {
        return jdbc.queryForList("""
                SELECT id, compare_task_id, diff_id, dimension, obj_schema, obj_name, snapshot_json,
                       captured_at, restore_status, restore_error
                FROM ddl_object_snapshot WHERE compare_task_id = ? ORDER BY diff_id, id""", compareTaskId);
    }

    /** 清理任务关联快照（任务/比对记录删除时调用） */
    public void deleteByTask(long compareTaskId) {
        jdbc.update("DELETE FROM ddl_object_snapshot WHERE compare_task_id = ?", compareTaskId);
    }

    private String writeJson(List<SnapshotStatement> statements) {
        try {
            return mapper.writeValueAsString(statements);
        } catch (Exception e) {
            throw new IllegalStateException("快照数据保存失败，请稍后重试或联系管理员", e);
        }
    }

    public record CapturedSnapshot(long diffId, String dimension, String objSchema, String objName,
                                   List<SnapshotStatement> statements) {
        public CapturedSnapshot {
            statements = statements == null ? new ArrayList<>() : List.copyOf(statements);
        }
    }
}
