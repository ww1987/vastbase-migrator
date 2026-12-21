package com.vastbase.migrator.migrate;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.infra.crypto.AesGcmCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class MigrateServiceTest {

    @Autowired
    private MigrateService migrateService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AesGcmCipher cipher;

    private long sourceId;
    private long targetId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM migrate_table_progress");
        jdbc.update("DELETE FROM migrate_task");
        jdbc.update("DELETE FROM db_connection WHERE name LIKE 'mig-test-%'");
        jdbc.update("INSERT INTO db_connection (name, role, host, port, database, schema, username, password_cipher) "
                + "VALUES (?, 'SOURCE', '127.0.0.1', 1, 'appdb', 'app', 'testowner', ?)",
                "mig-test-src", cipher.encrypt("pwd"));
        sourceId = jdbc.queryForObject("SELECT id FROM db_connection WHERE name = ?", Long.class, "mig-test-src");
        jdbc.update("INSERT INTO db_connection (name, role, host, port, database, schema, username, password_cipher) "
                + "VALUES (?, 'TARGET', '127.0.0.1', 1, 'appdb', 'app', 'testowner', ?)",
                "mig-test-dst", cipher.encrypt("pwd"));
        targetId = jdbc.queryForObject("SELECT id FROM db_connection WHERE name = ?", Long.class, "mig-test-dst");
    }

    @Test
    void precheckFailureReturnsItemsAndDoesNotCreateTask() {
        MigrateService.CreateResult result = migrateService.create(
                sourceId, targetId, "app", List.of(), List.of(), 2, true);

        assertThat(result.passed()).isFalse();
        assertThat(result.migrateTaskId()).isNull();
        assertThat(result.items()).hasSize(4);
        assertThat(result.items().stream().map(PrecheckService.CheckItem::check))
                .containsExactly("CLI_VERSION", "DB_CONN", "DISK_SPACE", "COMPAT_MODE");
        assertThat(result.items().stream().anyMatch(i -> !i.passed())).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM migrate_task", Integer.class)).isZero();
    }

    @Test
    void rejectsInvalidParallelismAndBlankSchema() {
        assertThatThrownBy(() -> migrateService.create(sourceId, targetId, "app", List.of(), List.of(), 17, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("并行度");
        assertThatThrownBy(() -> migrateService.create(sourceId, targetId, " ", List.of(), List.of(), 4, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("schemaName");
    }
}
