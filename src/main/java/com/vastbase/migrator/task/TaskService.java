package com.vastbase.migrator.task;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.common.UserFriendlyError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.vastbase.migrator.model.Task;
import com.vastbase.migrator.model.TaskLog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 任务状态机 + 全局串行调度（单 worker，铁律 4：同一时刻仅一个长任务）。
 */
@Service
public class TaskService {

    private static final Logger log = LoggerFactory.getLogger(TaskService.class);

    private final JdbcTemplate jdbc;
    private final ExecutorService worker;
    private final AtomicBoolean busy = new AtomicBoolean(false);
    /** 任务取消标记：cancel() 置位，执行体通过 TaskHandle.isCancelled() 协作式退出 */
    private final Map<Long, AtomicBoolean> cancelFlags = new ConcurrentHashMap<>();

    public TaskService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "task-worker");
            t.setDaemon(true);
            return t;
        });
    }

    /** 创建 PENDING 任务（不入队执行，供状态机测试与内部流转使用） */
    public long createTask(String type, Long bizId) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO task (type, biz_id, status) VALUES (?, ?, 'PENDING')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, type);
            if (bizId == null) {
                ps.setNull(2, Types.BIGINT);
            } else {
                ps.setLong(2, bizId);
            }
            return ps;
        }, kh);
        // H2 会返回多个生成列（id/created_at），按列名取 ID（大小写兜底）
        Map<String, Object> keys = kh.getKeys();
        if (keys == null || keys.isEmpty()) {
            throw new IllegalStateException("task 主键生成失败");
        }
        Number key = (Number) keys.get("ID");
        if (key == null) {
            for (Map.Entry<String, Object> e : keys.entrySet()) {
                if ("id".equalsIgnoreCase(e.getKey()) && e.getValue() instanceof Number n) {
                    key = n;
                    break;
                }
            }
        }
        if (key == null) {
            throw new IllegalStateException("task 主键生成失败");
        }
        return key.longValue();
    }

    /**
     * 创建并入队执行。同一时刻仅允许一个任务：忙时提交返回 code=2001。
     */
    public long submit(String type, Long bizId, TaskWork work) {
        return submit(type, bizId, work, null);
    }

    /**
     * 创建并入队执行；afterComplete 仅在任务正常 COMPLETED 后执行（用于生成报告等收尾）。
     */
    public long submit(String type, Long bizId, TaskWork work, Consumer<Long> afterComplete) {
        if (!busy.compareAndSet(false, true)) {
            throw new BusinessException(ResultCode.TASK_RUNNING, "当前有任务执行中，请等待完成");
        }
        final long id;
        try {
            id = createTask(type, bizId);
        } catch (RuntimeException | Error e) {
            busy.set(false);
            throw e;
        }
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        cancelFlags.put(id, cancelFlag);
        try {
            worker.submit(() -> {
                try {
                    markRunning(id);
                    if (!cancelFlag.get()) {
                        work.run(handleFor(id, cancelFlag));
                    }
                    if (!cancelFlag.get()) {
                        finish(id, "COMPLETED", null);
                    }
                    if (!cancelFlag.get() && afterComplete != null) {
                        try {
                            afterComplete.accept(id);
                        } catch (Throwable t) {
                            log.error("任务完成后处理失败 taskId={}", id, t);
                            try {
                                appendLog(id, "任务完成后的收尾处理失败，请查看服务端日志");
                            } catch (Exception ignored) {
                                // 忽略收尾日志写入失败
                            }
                        }
                    }
                } catch (Throwable t) {
                    log.error("任务执行失败 taskId={}", id, t);
                    finish(id, "FAILED", UserFriendlyError.toUserMessage(t));
                } finally {
                    cancelFlags.remove(id);
                    busy.set(false);
                }
            });
        } catch (RuntimeException e) {
            cancelFlags.remove(id);
            busy.set(false);
            throw e;
        }
        return id;
    }

    /** 同步独占执行一段短任务（如单条 DDL 重试），与长任务队列互斥 */
    public <T> T runExclusive(Supplier<T> action) {
        if (!busy.compareAndSet(false, true)) {
            throw new BusinessException(ResultCode.TASK_RUNNING, "当前有任务执行中，请等待完成");
        }
        try {
            return action.get();
        } finally {
            busy.set(false);
        }
    }

    /** PENDING → RUNNING；非法流转抛出异常 */
    public void markRunning(long taskId) {
        int rows = jdbc.update(
                "UPDATE task SET status = 'RUNNING', started_at = COALESCE(started_at, CURRENT_TIMESTAMP) "
                        + "WHERE id = ? AND status = 'PENDING'", taskId);
        if (rows == 0) {
            String current = getTask(taskId).getStatus();
            if ("CANCELLED".equals(current)) {
                return;
            }
            throw new IllegalStateException("非法状态流转: " + current + " -> RUNNING (task " + taskId + ")");
        }
    }

    /** 终态落库：不覆盖 CANCELLED / FAILED */
    private void finish(long taskId, String target, String error) {
        jdbc.update("UPDATE task SET status = ?, finished_at = CURRENT_TIMESTAMP, error = ? "
                        + "WHERE id = ? AND status IN ('RUNNING', 'PENDING')",
                target, error, taskId);
    }

    /** 取消 PENDING/RUNNING 任务 */
    public void cancel(long taskId) {
        int rows = jdbc.update(
                "UPDATE task SET status = 'CANCELLED', finished_at = CURRENT_TIMESTAMP "
                        + "WHERE id = ? AND status IN ('PENDING', 'RUNNING')", taskId);
        if (rows == 0) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "任务已结束，无法取消");
        }
        AtomicBoolean flag = cancelFlags.get(taskId);
        if (flag != null) {
            flag.set(true);
        }
    }

    public void updateProgress(long taskId, String progress) {
        jdbc.update("UPDATE task SET progress = ? WHERE id = ?", progress, taskId);
    }

    public void appendLog(long taskId, String content) {
        Long seq = jdbc.queryForObject(
                "SELECT COALESCE(MAX(seq), 0) + 1 FROM task_log WHERE task_id = ?",
                Long.class, taskId);
        jdbc.update("INSERT INTO task_log (task_id, seq, content) VALUES (?, ?, ?)", taskId, seq, content);
    }

    public Task getTask(long taskId) {
        List<Task> list = jdbc.query("SELECT * FROM task WHERE id = ?", TASK_MAPPER, taskId);
        if (list.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "任务不存在: " + taskId);
        }
        return list.get(0);
    }

    /** 增量日志：返回 seq > afterSeq 的日志（按 seq 升序） */
    public List<TaskLog> getLogs(long taskId, long afterSeq) {
        return jdbc.query(
                "SELECT * FROM task_log WHERE task_id = ? AND seq > ? ORDER BY seq",
                LOG_MAPPER, taskId, afterSeq);
    }

    private static final RowMapper<Task> TASK_MAPPER = (rs, i) -> {
        Task t = new Task();
        t.setId(rs.getLong("id"));
        t.setType(rs.getString("type"));
        t.setBizId(rs.getObject("biz_id") != null ? rs.getLong("biz_id") : null);
        t.setStatus(rs.getString("status"));
        t.setProgress(rs.getString("progress"));
        t.setError(rs.getString("error"));
        t.setCreatedAt(toLdt(rs.getTimestamp("created_at")));
        t.setStartedAt(toLdt(rs.getTimestamp("started_at")));
        t.setFinishedAt(toLdt(rs.getTimestamp("finished_at")));
        return t;
    };

    private static final RowMapper<TaskLog> LOG_MAPPER = (rs, i) -> {
        TaskLog l = new TaskLog();
        l.setId(rs.getLong("id"));
        l.setTaskId(rs.getLong("task_id"));
        l.setSeq(rs.getLong("seq"));
        l.setContent(rs.getString("content"));
        l.setCreatedAt(toLdt(rs.getTimestamp("created_at")));
        return l;
    };

    private static java.time.LocalDateTime toLdt(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    private TaskHandle handleFor(long taskId, AtomicBoolean cancelFlag) {
        return new TaskHandle() {
            @Override
            public long taskId() {
                return taskId;
            }

            @Override
            public void updateProgress(String progress) {
                TaskService.this.updateProgress(taskId, progress);
            }

            @Override
            public void appendLog(String content) {
                TaskService.this.appendLog(taskId, content);
            }

            @Override
            public boolean isCancelled() {
                return cancelFlag.get();
            }
        };
    }
}
