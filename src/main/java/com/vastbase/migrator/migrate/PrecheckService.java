package com.vastbase.migrator.migrate;

import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.staging.StagingManager;
import com.vastbase.migrator.infra.tool.ToolCheckService;
import com.vastbase.migrator.model.DbConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 迁移任务四项预检（AC-402）：CLI_VERSION / DB_CONN / DISK_SPACE / COMPAT_MODE。
 */
@Service
public class PrecheckService {

    private static final Logger log = LoggerFactory.getLogger(PrecheckService.class);

    private final ConnectionService connectionService;
    private final ToolCheckService toolCheckService;
    private final MigrationCatalog catalog;
    private final StagingManager stagingManager;

    public PrecheckService(ConnectionService connectionService, ToolCheckService toolCheckService,
                           MigrationCatalog catalog, StagingManager stagingManager) {
        this.connectionService = connectionService;
        this.toolCheckService = toolCheckService;
        this.catalog = catalog;
        this.stagingManager = stagingManager;
    }

    public record CheckItem(String check, boolean passed, String detail) {
    }

    public record PrecheckResult(boolean passed, List<CheckItem> items) {
    }

    public PrecheckResult precheck(long sourceConnId, long targetConnId, String schemaName,
                                   List<String> selectedTables, List<String> excludedTables) {
        List<CheckItem> items = new ArrayList<>();
        items.add(checkCli());
        DbConnection source = connectionService.get(sourceConnId);
        DbConnection target = connectionService.get(targetConnId);
        items.add(checkDbConn(source, target, schemaName, selectedTables));
        items.add(checkDisk(source, schemaName, selectedTables, excludedTables));
        items.add(checkCompat(source, target));
        boolean passed = items.stream().allMatch(CheckItem::passed);
        return new PrecheckResult(passed, items);
    }

    private CheckItem checkCli() {
        try {
            ToolCheckService.CheckResponse resp = toolCheckService.checkAll();
            boolean ok = resp.tools().stream().allMatch(ToolCheckService.ToolCheckResult::available);
            String detail = resp.tools().stream()
                    .map(t -> t.name() + ": " + (t.available() ? (t.version() == null ? "可用" : t.version()) : t.message()))
                    .reduce((a, b) -> a + "；" + b).orElse("未找到工具");
            return new CheckItem("CLI_VERSION", ok, detail);
        } catch (Exception e) {
            log.warn("工具版本检查失败", e);
            return new CheckItem("CLI_VERSION", false, "工具版本检查失败，请检查 vb_dump/vb_restore 工具路径与执行权限");
        }
    }

    private CheckItem checkDbConn(DbConnection source, DbConnection target, String schemaName,
                                  List<String> selectedTables) {
        List<String> problems = new ArrayList<>();
        try (Connection sc = catalog.open(source);
             Connection tc = catalog.open(target)) {
            boolean sourceSchemaExists = catalog.schemaExists(sc, schemaName);
            if (!sourceSchemaExists) {
                problems.add("源库 schema 不存在: " + schemaName);
            }
            if (!catalog.schemaExists(tc, schemaName)) {
                problems.add("目标库 schema 不存在: " + schemaName);
            }
            if (sourceSchemaExists && selectedTables != null && !selectedTables.isEmpty()) {
                List<String> sourceTables = catalog.listTables(sc, schemaName);
                List<String> missing = selectedTables.stream().filter(t -> !sourceTables.contains(t)).toList();
                if (!missing.isEmpty()) {
                    problems.add("源库 schema 中不存在所选表: " + String.join(", ", missing));
                }
            }
            return new CheckItem("DB_CONN", problems.isEmpty(),
                    problems.isEmpty() ? "源库/目标库连接正常，schema " + schemaName + " 均存在" : String.join("；", problems));
        } catch (Exception e) {
            log.warn("预检数据库连接失败 sourceConnId={} targetConnId={}",
                    source.getId(), target.getId(), e);
            return new CheckItem("DB_CONN", false, "数据库连接失败，请检查源库/目标库连接配置、账号密码及网络是否可用");
        }
    }

    private CheckItem checkDisk(DbConnection source, String schemaName,
                                List<String> selectedTables, List<String> excludedTables) {
        try (Connection sc = catalog.open(source)) {
            Map<String, Long> sizes = catalog.tableSizes(sc, schemaName);
            if (selectedTables != null && !selectedTables.isEmpty()) {
                sizes.keySet().retainAll(selectedTables);
            }
            if (excludedTables != null) {
                excludedTables.forEach(sizes::remove);
            }
            // 磁盘预算分批迁移：批内 dump 完成后逐表 restore 并清理，至少需容纳最大单表
            long required = sizes.values().stream().mapToLong(Long::longValue).max().orElse(0L);
            Path root = stagingManager.getStagingRoot();
            Files.createDirectories(root);
            long usable = Files.getFileStore(root).getUsableSpace();
            boolean passed = usable >= required;
            String detail = passed
                    ? "磁盘预算分批迁移，最大单表估算约 " + humanSize(required) + "，staging 剩余 " + humanSize(usable)
                    : "磁盘预算分批迁移，最大单表估算约 " + humanSize(required) + "，staging 剩余 " + humanSize(usable)
                    + "，缺口约 " + humanSize(Math.max(0, required - usable));
            return new CheckItem("DISK_SPACE", passed, detail);
        } catch (Exception e) {
            log.warn("预检磁盘空间估算失败 schema={}", schemaName, e);
            return new CheckItem("DISK_SPACE", false, "磁盘空间估算失败，请检查源库连接及 staging 目录权限");
        }
    }

    private CheckItem checkCompat(DbConnection source, DbConnection target) {
        try (Connection sc = catalog.open(source);
             Connection tc = catalog.open(target)) {
            String sourceMode = ConnectionService.queryCompatibility(sc);
            String targetMode = ConnectionService.queryCompatibility(tc);
            boolean passed = sourceMode != null && targetMode != null && sourceMode.equalsIgnoreCase(targetMode);
            if (passed) {
                return new CheckItem("COMPAT_MODE", true, "源库/目标库均为 " + sourceMode + " 模式");
            }
            return new CheckItem("COMPAT_MODE", false,
                    "兼容模式不一致或无法获取：源库=" + sourceMode + "，目标库=" + targetMode);
        } catch (Exception e) {
            log.warn("预检兼容模式失败", e);
            return new CheckItem("COMPAT_MODE", false, "兼容模式检查失败，请检查源库/目标库连接及账号权限");
        }
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format("%.1f MB", mb);
        }
        double gb = mb / 1024.0;
        if (gb < 1024) {
            return String.format("%.2f GB", gb);
        }
        return String.format("%.2f TB", gb / 1024.0);
    }
}
