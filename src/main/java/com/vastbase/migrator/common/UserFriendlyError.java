package com.vastbase.migrator.common;

import java.io.IOException;
import java.sql.SQLException;

/**
 * 将内部异常转换为面向页面用户的友好中文提示，原始异常详情只记录到服务端日志。
 */
public final class UserFriendlyError {

    private UserFriendlyError() {
    }

    /** 任务失败/接口异常的用户提示：业务异常或已整理的中文提示保留原文，其余按异常类型给出可理解的说明 */
    public static String toUserMessage(Throwable t) {
        if (t instanceof BusinessException be && be.getMessage() != null && !be.getMessage().isBlank()) {
            return be.getMessage();
        }
        if (t != null && !(t instanceof SQLException) && !(t instanceof IOException)) {
            String msg = t.getMessage();
            if (msg != null && hasChinese(msg)) {
                return msg;
            }
        }
        if (findCause(t, SQLException.class) != null) {
            return "数据库操作失败，请检查数据库连接、账号权限及对象状态后重试";
        }
        if (findCause(t, IOException.class) != null) {
            return "文件或外部命令执行失败，请检查 staging 目录权限及 vb_dump/vb_restore 工具是否可用";
        }
        return "任务执行失败，请稍后重试或联系管理员查看服务端日志";
    }

    /** 数据库操作失败的用户提示：按 SQLState 归类，不暴露原始英文异常信息 */
    public static String sqlMessage(Throwable t, String fallback) {
        Throwable sql = findCause(t, SQLException.class);
        String state = sql instanceof SQLException se ? se.getSQLState() : null;
        if (state != null) {
            if ("42P01".equals(state)) {
                return "目标对象不存在，请确认对象已创建后重试";
            }
            if ("42501".equals(state)) {
                return "数据库权限不足，请检查执行账号的对象权限";
            }
            if (state.startsWith("08")) {
                return "数据库连接异常，请检查数据库连接与网络状态";
            }
            if (state.startsWith("28")) {
                return "数据库认证失败，请检查账号与密码";
            }
            if (state.startsWith("23")) {
                return "数据约束冲突，请检查目标库数据与约束定义";
            }
            if (state.startsWith("42")) {
                return "SQL 执行失败，请检查 SQL 语法与对象依赖关系";
            }
        }
        return fallback;
    }

    private static Throwable findCause(Throwable t, Class<? extends Throwable> type) {
        Throwable cur = t;
        while (cur != null) {
            if (type.isInstance(cur)) {
                return cur;
            }
            cur = cur.getCause();
        }
        return null;
    }

    private static boolean hasChinese(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                return true;
            }
        }
        return false;
    }
}
