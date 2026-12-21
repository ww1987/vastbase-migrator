package com.vastbase.migrator.infra.driver;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ServiceConfigurationError;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.stream.Stream;

/**
 * JDBC 驱动双方案（技术方案 §5.6）：
 * 1. 优先 classpath DriverManager 直连（org.postgresql）
 * 2. 失败且错误特征匹配 openGauss/Vastbase 认证问题（"Authentication"/"sha256"）→
 *    扫描 lib/*.jar 用隔离 URLClassLoader 加载驱动，显式重试连接
 * 3. 两者都失败 → 抛出 SQLException（分类细化在连通性测试 1001/1002/1003）
 */
public class DriverLoader {

    private final Path libDir;
    private volatile Driver libDriver;

    public DriverLoader(Path libDir) {
        this.libDir = libDir == null ? null : libDir.toAbsolutePath().normalize();
    }

    public Connection connect(String url, String username, String password) throws SQLException {
        try {
            return DriverManager.getConnection(url, username, password);
        } catch (SQLException e) {
            if (!isAuthCompatibilityFailure(e)) {
                throw e;
            }
            Driver driver = loadDriverFromLib();
            Properties props = new Properties();
            if (username != null) {
                props.setProperty("user", username);
            }
            if (password != null) {
                props.setProperty("password", password);
            }
            // openGauss/Vastbase 驱动不识别 jdbc:postgresql 前缀，转换为 jdbc:opengauss 重试
            String libUrl = url.replaceFirst("^jdbc:postgresql://", "jdbc:opengauss://");
            Connection conn = driver.connect(libUrl, props);
            if (conn == null) {
                throw new SQLException("lib/ 驱动无法处理该 URL: " + libUrl, e);
            }
            return conn;
        }
    }

    /** openGauss/Vastbase 兼容性错误特征判断（忽略大小写）：
     *  标准 PG JDBC 连 Vastbase 表现为认证协商阶段服务端直接断连（EOF），
     *  或 openGauss 安全策略拒绝（Forbid remote connection），消息特征覆盖中英文。 */
    public static boolean isAuthCompatibilityFailure(SQLException e) {
        if (e == null) {
            return false;
        }
        String lower = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        if (lower.contains("authentication") || lower.contains("sha256")
                || lower.contains("connection attempt failed") || lower.contains("尝试连线已失败")
                || lower.contains("forbid remote connection")) {
            return true;
        }
        // PG JDBC 将 EOF 断连包装为 PSQLException（协议协商失败特征）
        Throwable cause = e.getCause();
        while (cause != null) {
            if (cause instanceof java.io.EOFException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    /** 扫描 lib/*.jar，用隔离 URLClassLoader（parent=platform，避免命中 classpath 中同名 PG 驱动）加载 JDBC 驱动 */
    public Driver loadDriverFromLib() throws SQLException {
        Driver cached = libDriver;
        if (cached != null) {
            return cached;
        }
        if (libDir == null || !Files.isDirectory(libDir)) {
            throw new SQLException("lib/ 目录不存在，无法加载 Vastbase 官方驱动: " + libDir);
        }
        List<URL> jars;
        try (Stream<Path> files = Files.list(libDir)) {
            jars = files.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .map(this::toUrl)
                    .toList();
        } catch (IOException e) {
            throw new SQLException("lib/ 目录扫描失败: " + libDir, e);
        }
        if (jars.isEmpty()) {
            throw new SQLException("lib/ 目录中没有 jar 文件，无法加载 Vastbase 官方驱动: " + libDir);
        }
        URLClassLoader loader = new URLClassLoader(jars.toArray(URL[]::new),
                ClassLoader.getPlatformClassLoader());
        try {
            for (Driver d : ServiceLoader.load(Driver.class, loader)) {
                libDriver = d;
                return d;
            }
        } catch (ServiceConfigurationError err) {
            throw new SQLException("lib/ 驱动加载失败（jar 可能不完整或不兼容）", err);
        }
        throw new SQLException("lib/ jar 中未找到 JDBC 驱动实现（META-INF/services/java.sql.Driver）: " + libDir);
    }

    private URL toUrl(Path p) {
        try {
            return p.toUri().toURL();
        } catch (IOException e) {
            throw new IllegalArgumentException("无法转换为 URL: " + p, e);
        }
    }
}
