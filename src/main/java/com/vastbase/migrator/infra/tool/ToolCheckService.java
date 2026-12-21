package com.vastbase.migrator.infra.tool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 部署机 Vastbase 服务端工具可用性验证：按解析结果执行 vb_dump --version / vb_restore --version。
 */
@Service
public class ToolCheckService {

    private static final Logger log = LoggerFactory.getLogger(ToolCheckService.class);
    private static final int TIMEOUT_SECONDS = 15;

    private final VastbaseToolResolver resolver;

    public ToolCheckService(VastbaseToolResolver resolver) {
        this.resolver = resolver;
    }

    public CheckResponse checkAll() {
        List<ToolCheckResult> results = new ArrayList<>();
        results.add(check(resolver.resolveDump()));
        results.add(check(resolver.resolveRestore()));
        return new CheckResponse(resolver.platformDir(), resolver.getEffectiveVastbaseHome(), results);
    }

    private ToolCheckResult check(VastbaseToolResolver.ToolInfo info) {
        if (!info.available() || info.path() == null) {
            return new ToolCheckResult(info.name(), false, info.source(), pathString(info.path()),
                    null, null, info.message());
        }
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(info.path().toString(), "--version");
            pb.redirectErrorStream(true);
            resolver.applyToolEnvironment(pb, info);
            process = pb.start();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Process started = process;
            Thread reader = new Thread(() -> {
                try (InputStream in = started.getInputStream()) {
                    in.transferTo(out);
                } catch (IOException ignored) {
                    // 输出读取失败不影响退出码判断
                }
            }, "tool-check-reader");
            reader.setDaemon(true);
            reader.start();

            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new ToolCheckResult(info.name(), false, info.source(), pathString(info.path()),
                        null, null, "执行超时（超过 " + TIMEOUT_SECONDS + " 秒），请确认工具与当前系统/依赖库兼容");
            }
            reader.join(1000);
            String output = out.toString(StandardCharsets.UTF_8).trim();
            int exitCode = process.exitValue();
            if (exitCode == 0 && !output.isBlank()) {
                String version = output.lines().map(String::trim).filter(s -> !s.isEmpty())
                        .findFirst().orElse(output);
                return new ToolCheckResult(info.name(), true, info.source(), pathString(info.path()),
                        version, exitCode, "验证通过：" + info.path());
            }
            if (!output.isBlank()) {
                log.warn("工具版本检查输出异常 name={} exitCode={} output={}", info.name(), exitCode, truncate(output, 1000));
            }
            return new ToolCheckResult(info.name(), false, info.source(), pathString(info.path()),
                    null, exitCode, "工具执行失败（退出码 " + exitCode + "），请检查工具安装与运行环境是否正常");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ToolCheckResult(info.name(), false, info.source(), pathString(info.path()),
                    null, null, "验证被中断");
        } catch (IOException e) {
            log.warn("无法执行工具 name={} path={}", info.name(), info.path(), e);
            return new ToolCheckResult(info.name(), false, info.source(), pathString(info.path()),
                    null, null, "无法执行工具，请检查文件权限、可执行架构及依赖库（LD_LIBRARY_PATH 等）");
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static String pathString(Path path) {
        return path == null ? null : path.toString();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    public record ToolCheckResult(String name, boolean available, String source, String path,
                                  String version, Integer exitCode, String message) {
    }

    public record CheckResponse(String platform, String vastbaseHome, List<ToolCheckResult> tools) {
    }
}
