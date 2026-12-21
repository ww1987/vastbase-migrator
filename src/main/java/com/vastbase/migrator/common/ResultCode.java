package com.vastbase.migrator.common;

public final class ResultCode {

    /** 成功 */
    public static final int OK = 0;

    /** 通用系统错误 */
    public static final int INTERNAL_ERROR = 5000;

    /** 当前有任务执行中 */
    public static final int TASK_RUNNING = 2001;

    /** 连通性测试：网络不可达 */
    public static final int CONN_UNREACHABLE = 1001;

    /** 连通性测试：认证失败 */
    public static final int CONN_AUTH_FAILED = 1002;

    /** 连通性测试：驱动不兼容 */
    public static final int CONN_DRIVER_INCOMPATIBLE = 1003;

    private ResultCode() {
    }
}
