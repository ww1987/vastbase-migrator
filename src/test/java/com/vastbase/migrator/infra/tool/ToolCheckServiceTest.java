package com.vastbase.migrator.infra.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ToolCheckServiceTest {

    @TempDir
    Path root;

    @Test
    void reportsMissingToolsWithGuidance() {
        var resolver = new VastbaseToolResolver(root.resolve("tools"), null, null,
                "Windows 11", "amd64", Map.of());
        var service = new ToolCheckService(resolver);

        var response = service.checkAll();

        assertThat(response.platform()).isEqualTo("windows-x64");
        assertThat(response.tools()).hasSize(2);
        assertThat(response.tools()).allMatch(t -> !t.available());
        assertThat(response.tools().get(0).name()).isEqualTo("vb_dump");
        assertThat(response.tools().get(0).message()).contains("vb_dump");
        assertThat(response.tools().get(1).name()).isEqualTo("vb_restore");
        assertThat(response.tools().get(1).message()).contains("vb_restore");
    }
}
