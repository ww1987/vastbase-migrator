package com.vastbase.migrator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 二阶段迁移命令模板与校验参数配置。
 */
@ConfigurationProperties(prefix = "migrate")
public class MigrateProperties {

    private String dumpTemplate;
    private String restoreTemplate;
    private String restoreTableTemplate;
    private String cleanFlag = "--clean";
    private long dumpTimeoutSeconds = 0;
    private long restoreTimeoutSeconds = 0;
    private int verifyParallelism = 4;
    private int defaultShardCount = 8;
    private double defaultSampleRatio = 0.1;
    private int defaultTopN = 5;

    public String getDumpTemplate() {
        return dumpTemplate;
    }

    public void setDumpTemplate(String dumpTemplate) {
        this.dumpTemplate = dumpTemplate;
    }

    public String getRestoreTemplate() {
        return restoreTemplate;
    }

    public void setRestoreTemplate(String restoreTemplate) {
        this.restoreTemplate = restoreTemplate;
    }

    public String getRestoreTableTemplate() {
        return restoreTableTemplate;
    }

    public void setRestoreTableTemplate(String restoreTableTemplate) {
        this.restoreTableTemplate = restoreTableTemplate;
    }

    public String getCleanFlag() {
        return cleanFlag;
    }

    public void setCleanFlag(String cleanFlag) {
        this.cleanFlag = cleanFlag;
    }

    public long getDumpTimeoutSeconds() {
        return dumpTimeoutSeconds;
    }

    public void setDumpTimeoutSeconds(long dumpTimeoutSeconds) {
        this.dumpTimeoutSeconds = dumpTimeoutSeconds;
    }

    public long getRestoreTimeoutSeconds() {
        return restoreTimeoutSeconds;
    }

    public void setRestoreTimeoutSeconds(long restoreTimeoutSeconds) {
        this.restoreTimeoutSeconds = restoreTimeoutSeconds;
    }

    public int getVerifyParallelism() {
        return verifyParallelism;
    }

    public void setVerifyParallelism(int verifyParallelism) {
        this.verifyParallelism = verifyParallelism;
    }

    public int getDefaultShardCount() {
        return defaultShardCount;
    }

    public void setDefaultShardCount(int defaultShardCount) {
        this.defaultShardCount = defaultShardCount;
    }

    public double getDefaultSampleRatio() {
        return defaultSampleRatio;
    }

    public void setDefaultSampleRatio(double defaultSampleRatio) {
        this.defaultSampleRatio = defaultSampleRatio;
    }

    public int getDefaultTopN() {
        return defaultTopN;
    }

    public void setDefaultTopN(int defaultTopN) {
        this.defaultTopN = defaultTopN;
    }
}
