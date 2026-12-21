package com.vastbase.migrator.infra.tool;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

/**
 * 数据库部署路径设置：保存到 H2 app_setting（vastbase_home），工具路径由程序自动拼接为 <部署路径>/bin/vb_dump、vb_restore。
 */
@Service
public class ToolSettingsService {

    private static final Logger log = LoggerFactory.getLogger(ToolSettingsService.class);
    private static final String KEY_HOME = "vastbase_home";

    private final JdbcTemplate jdbc;
    private final VastbaseToolResolver resolver;

    public ToolSettingsService(JdbcTemplate jdbc, VastbaseToolResolver resolver) {
        this.jdbc = jdbc;
        this.resolver = resolver;
    }

    /** 应用启动后加载页面保存过的数据库部署路径 */
    @EventListener(ApplicationReadyEvent.class)
    public void loadPersisted() {
        try {
            Map<String, String> saved = new HashMap<>();
            jdbc.query("SELECT setting_key, setting_value FROM app_setting WHERE setting_key = ?",
                    rs -> {
                        saved.put(rs.getString(1), rs.getString(2));
                    }, KEY_HOME);
            if (!saved.containsKey(KEY_HOME)) {
                return;
            }
            resolver.updateVastbaseHome(saved.get(KEY_HOME));
        } catch (Exception e) {
            log.warn("加载数据库部署路径设置失败，将使用 GAUSSHOME 环境变量/内置目录解析", e);
        }
    }

    public void save(String vastbaseHome) {
        String home = normalize(vastbaseHome);
        validate(home);

        jdbc.update("DELETE FROM app_setting WHERE setting_key IN (?, ?, ?)",
                KEY_HOME, "vb_dump_path", "vb_restore_path");
        jdbc.update("INSERT INTO app_setting (setting_key, setting_value) VALUES (?, ?)",
                KEY_HOME, home == null ? "" : home);
        resolver.updateVastbaseHome(home);
    }

    private void validate(String home) {
        if (home == null) {
            return;
        }
        Path homePath = Paths.get(home);
        if (!homePath.isAbsolute()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "数据库部署路径必须填写部署机上的绝对路径: " + home);
        }
        if (!Files.isDirectory(homePath)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "数据库部署路径不存在或不是目录: " + home);
        }
        Path dump = resolver.toolPathUnderHome(home, VastbaseToolResolver.DUMP);
        Path restore = resolver.toolPathUnderHome(home, VastbaseToolResolver.RESTORE);
        if (!Files.isRegularFile(dump) || !Files.isRegularFile(restore)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "数据库部署路径下未找到自动拼接的工具，请确认填写的是 Vastbase 安装目录（GAUSSHOME，其下应有 bin 目录）: "
                            + home + "；期望路径: " + dump + "、" + restore);
        }
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
