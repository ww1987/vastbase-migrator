package com.vastbase.migrator.migrate;

import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.staging.StagingManager;
import com.vastbase.migrator.infra.tool.ToolCheckService;
import com.vastbase.migrator.model.DbConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PrecheckServiceDiskTest {

    @TempDir
    Path root;

    private static DbConnection conn(long id) {
        DbConnection c = new DbConnection();
        c.setId(id);
        c.setHost("127.0.0.1");
        c.setPort(5432);
        c.setDatabase("appdb");
        c.setUsername("u");
        c.setPasswordCipher("x");
        return c;
    }

    @Test
    void diskEstimateUsesLargestSingleTableInsteadOfSum() throws Exception {
        ConnectionService connectionService = mock(ConnectionService.class);
        ToolCheckService toolCheckService = mock(ToolCheckService.class);
        MigrationCatalog catalog = mock(MigrationCatalog.class);
        StagingManager staging = new StagingManager(root, root.resolve("reports"));
        when(toolCheckService.checkAll()).thenReturn(
                new ToolCheckService.CheckResponse("linux-x64", "/opt", List.of()));
        when(connectionService.get(1L)).thenReturn(conn(1));
        when(connectionService.get(2L)).thenReturn(conn(2));
        when(catalog.open(any())).thenReturn(mock(Connection.class, RETURNS_DEEP_STUBS));
        when(catalog.schemaExists(any(), eq("app"))).thenReturn(true);
        Map<String, Long> sizes = new LinkedHashMap<>();
        sizes.put("t1", 4096L);
        sizes.put("t2", 1024L);
        when(catalog.tableSizes(any(), eq("app"))).thenReturn(sizes);

        PrecheckService service = new PrecheckService(connectionService, toolCheckService, catalog, staging);
        PrecheckService.CheckItem disk = service.precheck(1L, 2L, "app", List.of(), List.of()).items().stream()
                .filter(i -> "DISK_SPACE".equals(i.check()))
                .findFirst().orElseThrow();

        assertThat(disk.passed()).isTrue();
        assertThat(disk.detail()).contains("最大单表估算", "4.0 KB").doesNotContain("5.0 KB");
    }
}
