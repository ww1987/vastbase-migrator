package com.vastbase.migrator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private String stagingRoot = "./staging";

    private String reportsRoot = "./reports";

    /** Vastbase 官方 JDBC jar 兜底目录 */
    private String libRoot = "./lib";

    /** 随项目部署包分发的 Vastbase 客户端工具根目录（按 windows-x64 / linux-x64 分目录） */
    private String toolsRoot = "./tools";

    /** 可选：Vastbase 服务器安装目录（GAUSSHOME），用于优先使用服务器现有 bin/vb_dump、bin/vb_restore */
    private String gausshome;

    /** 可选：显式指定 vb_dump 路径，优先级最高 */
    private String vbDumpPath;

    /** 可选：显式指定 vb_restore 路径，优先级最高 */
    private String vbRestorePath;

    private List<String> excludedSchemas = new ArrayList<>();

    public String getStagingRoot() {
        return stagingRoot;
    }

    public void setStagingRoot(String stagingRoot) {
        this.stagingRoot = stagingRoot;
    }

    public String getReportsRoot() {
        return reportsRoot;
    }

    public void setReportsRoot(String reportsRoot) {
        this.reportsRoot = reportsRoot;
    }

    public String getLibRoot() {
        return libRoot;
    }

    public void setLibRoot(String libRoot) {
        this.libRoot = libRoot;
    }

    public String getToolsRoot() {
        return toolsRoot;
    }

    public void setToolsRoot(String toolsRoot) {
        this.toolsRoot = toolsRoot;
    }

    public String getGausshome() {
        return gausshome;
    }

    public void setGausshome(String gausshome) {
        this.gausshome = gausshome;
    }

    public String getVbDumpPath() {
        return vbDumpPath;
    }

    public void setVbDumpPath(String vbDumpPath) {
        this.vbDumpPath = vbDumpPath;
    }

    public String getVbRestorePath() {
        return vbRestorePath;
    }

    public void setVbRestorePath(String vbRestorePath) {
        this.vbRestorePath = vbRestorePath;
    }

    public List<String> getExcludedSchemas() {
        return excludedSchemas;
    }

    public void setExcludedSchemas(List<String> excludedSchemas) {
        this.excludedSchemas = excludedSchemas;
    }
}
