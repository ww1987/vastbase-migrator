package com.vastbase.migrator.infra.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;

/**
 * Vastbase 客户端工具路径解析：
 * 1. 配置的显式路径（app.vb-dump-path / app.vb-restore-path）
 * 2. 数据库部署目录（页面设置的目录 / app.gausshome / GAUSSHOME 环境变量）下自动拼接 bin/vb_dump[.exe]
 * 3. 随项目部署包分发的内置路径 tools/{windows-x64|linux-x64}/vb_dump[.exe]
 * 4. 系统 PATH 兜底
 */
public class VastbaseToolResolver {

    public static final String DUMP = "vb_dump";
    public static final String RESTORE = "vb_restore";

    private final Path toolsRoot;
    private final String vbDumpPath;
    private final String vbRestorePath;
    private volatile String vastbaseHomeOverride;
    private final String gausshomeConfig;
    private final String osName;
    private final String osArch;
    private final Map<String, String> env;

    public VastbaseToolResolver(Path toolsRoot, String vbDumpPath, String vbRestorePath, String gausshome) {
        this(toolsRoot, vbDumpPath, vbRestorePath, gausshome,
                System.getProperty("os.name", ""), System.getProperty("os.arch", ""), System.getenv());
    }

    VastbaseToolResolver(Path toolsRoot, String vbDumpPath, String vbRestorePath,
                         String osName, String osArch, Map<String, String> env) {
        this(toolsRoot, vbDumpPath, vbRestorePath, null, osName, osArch, env);
    }

    VastbaseToolResolver(Path toolsRoot, String vbDumpPath, String vbRestorePath, String gausshome,
                         String osName, String osArch, Map<String, String> env) {
        this.toolsRoot = toolsRoot == null ? null : toolsRoot.toAbsolutePath().normalize();
        this.vbDumpPath = normalizeBlank(vbDumpPath);
        this.vbRestorePath = normalizeBlank(vbRestorePath);
        this.gausshomeConfig = normalizeBlank(gausshome);
        this.osName = osName == null ? "" : osName;
        this.osArch = osArch == null ? "" : osArch;
        this.env = env == null ? Map.of() : env;
    }

    public ToolInfo resolveDump() {
        return resolve(DUMP, vbDumpPath);
    }

    public ToolInfo resolveRestore() {
        return resolve(RESTORE, vbRestorePath);
    }

    /** 运行期更新页面设置的数据库部署目录（GAUSSHOME），空值表示不覆盖、继续按配置/环境变量解析 */
    public synchronized void updateVastbaseHome(String home) {
        this.vastbaseHomeOverride = normalizeBlank(home);
    }

    /** 当前生效的数据库部署目录（页面设置优先，其次配置/环境变量 GAUSSHOME） */
    public String getEffectiveVastbaseHome() {
        return firstNonBlank(vastbaseHomeOverride, gausshomeConfig, env.get("GAUSSHOME"));
    }

    private static String normalizeBlank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 当前系统对应的内置目录名，如 windows-x64 / linux-x64 */
    public String platformDir() {
        String lowerOs = osName.toLowerCase(Locale.ROOT);
        String lowerArch = osArch.toLowerCase(Locale.ROOT);
        String os = lowerOs.contains("win") ? "windows" : (lowerOs.contains("linux") ? "linux" : lowerOs.replaceAll("\\s+", "-"));
        boolean arm = lowerArch.contains("aarch64") || lowerArch.contains("arm64");
        return os + "-" + (arm ? "arm64" : "x64");
    }

    /** 内置工具相对/绝对路径（不检查存在性） */
    public Path bundledPath(String toolName) {
        if (toolsRoot == null) {
            return null;
        }
        return toolsRoot.resolve(platformDir()).resolve(executableName(toolName));
    }

    /** 为内置工具准备运行环境：把工具所在目录加入 PATH / LD_LIBRARY_PATH，便于加载同目录依赖库 */
    public void applyToolEnvironment(ProcessBuilder pb, ToolInfo tool) {
        if (pb == null || tool == null || !tool.available() || tool.path() == null) {
            return;
        }
        if (!"BUNDLED".equals(tool.source()) && !"GAUSSHOME".equals(tool.source())
                && !"CONFIG".equals(tool.source())) {
            return;
        }
        Path dir = tool.path().toAbsolutePath().normalize().getParent();
        if (dir == null) {
            return;
        }
        Map<String, String> targetEnv = pb.environment();
        prependPath(targetEnv, "PATH", dir.toString());
        if (!isWindows()) {
            Path libDir = dir.resolveSibling("lib");
            if (Files.isDirectory(libDir)) {
                prependPath(targetEnv, "LD_LIBRARY_PATH", libDir.toString());
            }
            prependPath(targetEnv, "LD_LIBRARY_PATH", dir.toString());
            if ("bin".equals(String.valueOf(dir.getFileName())) && dir.getParent() != null) {
                targetEnv.putIfAbsent("GAUSSHOME", dir.getParent().toString());
            }
        }
    }

    /** 部署目录下自动拼接的工具路径：<home>/bin/<tool>[.exe] */
    Path toolPathUnderHome(String home, String toolName) {
        return Paths.get(home.trim()).resolve("bin").resolve(executableName(toolName))
                .toAbsolutePath().normalize();
    }

    private ToolInfo resolve(String toolName, String configuredPath) {
        if (configuredPath != null && !configuredPath.isBlank()) {
            Path p = Paths.get(configuredPath.trim()).toAbsolutePath().normalize();
            return check(toolName, p, "CONFIG",
                    "配置的 " + toolName + " 路径不存在或不可执行: " + p);
        }
        String overrideHome = normalizeBlank(vastbaseHomeOverride);
        String gausshome = firstNonBlank(overrideHome, gausshomeConfig, env.get("GAUSSHOME"));
        if (gausshome != null) {
            Path serverTool = toolPathUnderHome(gausshome, toolName);
            if (Files.isRegularFile(serverTool)) {
                return check(toolName, serverTool, "GAUSSHOME",
                        "GAUSSHOME 下的 " + toolName + " 不可执行（请检查权限或依赖）: " + serverTool);
            }
            if (overrideHome != null) {
                return new ToolInfo(toolName, serverTool, "GAUSSHOME", false,
                        "已设置数据库部署路径 " + gausshome + "，但未找到自动拼接的 " + toolName + ": " + serverTool
                                + "。请确认填写的是 Vastbase 安装目录（GAUSSHOME，其下应有 bin 目录）");
            }
        }
        Path bundled = bundledPath(toolName);
        if (bundled != null && Files.isRegularFile(bundled)) {
            return check(toolName, bundled, "BUNDLED",
                    "内置 " + toolName + " 不可执行（Linux 请确认已 chmod +x）: " + bundled);
        }
        Path fromPath = findInPath(toolName);
        if (fromPath != null) {
            return check(toolName, fromPath, "PATH",
                    "系统 PATH 中的 " + toolName + " 不可执行: " + fromPath);
        }
        String expected = bundled == null ? "" : bundled.toString();
        return new ToolInfo(toolName, bundled, "MISSING", false,
                "未找到 " + toolName + "，请设置服务器 GAUSSHOME（或配置 app.gausshome/app."
                        + (DUMP.equals(toolName) ? "vb-dump-path" : "vb-restore-path")
                        + "），或将对应系统版本放入内置目录 " + expected);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private ToolInfo check(String toolName, Path path, String source, String unavailableMessage) {
        if (isExecutableRegularFile(path)) {
            return new ToolInfo(toolName, path, source, true, "使用 " + source + " 工具: " + path);
        }
        return new ToolInfo(toolName, path, source, false, unavailableMessage);
    }

    /** Linux 下检查可执行权限；不支持 POSIX 权限的文件系统只检查是否为普通文件 */
    private boolean isExecutableRegularFile(Path path) {
        if (!Files.isRegularFile(path)) {
            return false;
        }
        try {
            if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
                return Files.isExecutable(path);
            }
        } catch (IOException ignored) {
            // 无法获取权限信息时交给后续 --version 预检兜底
        }
        return true;
    }

    private Path findInPath(String toolName) {
        String pathEnv = env.getOrDefault("PATH", "");
        if (pathEnv.isBlank()) {
            return null;
        }
        String exe = executableName(toolName);
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (dir == null || dir.isBlank()) {
                continue;
            }
            try {
                Path candidate = Paths.get(dir).resolve(exe);
                if (Files.isRegularFile(candidate)) {
                    return candidate.toAbsolutePath().normalize();
                }
            } catch (RuntimeException ignored) {
                // 非法 PATH 片段忽略
            }
        }
        return null;
    }

    private String executableName(String toolName) {
        return isWindows() ? toolName + ".exe" : toolName;
    }

    private boolean isWindows() {
        return osName.toLowerCase(Locale.ROOT).contains("win");
    }

    private static void prependPath(Map<String, String> env, String key, String value) {
        String existing = env.get(key);
        if (existing == null || existing.isBlank()) {
            env.put(key, value);
        } else if (!existing.startsWith(value + java.io.File.pathSeparator)) {
            env.put(key, value + java.io.File.pathSeparator + existing);
        }
    }

    public record ToolInfo(String name, Path path, String source, boolean available, String message) {
        public Path requirePath() {
            if (!available || path == null) {
                throw new IllegalStateException(message);
            }
            return path;
        }
    }
}
