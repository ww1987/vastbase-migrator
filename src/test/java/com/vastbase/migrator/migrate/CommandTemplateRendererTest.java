package com.vastbase.migrator.migrate;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CommandTemplateRendererTest {

    @Test
    void rendersDumpTemplateWithPositionalDatabaseAndExcludeArgs() {
        String template = "{vbDumpPath} -h {host} -p {port} -U {user} -Fd -j {parallelism} "
                + "--no-synchronized-snapshots -f {dumpDir} -n {schema} {excludeArgs} --pipeline {database}";
        List<String> cmd = CommandTemplateRenderer.render(template,
                Map.of("vbDumpPath", "/opt/vastbase/bin/vb_dump", "host", "127.0.0.1", "port", "5432",
                        "user", "u", "parallelism", "4", "dumpDir", "/tmp/a b/dump", "schema", "app",
                        "database", "appdb"),
                Map.of("excludeArgs", List.of("-T", "app.t2")));

        assertThat(cmd).containsSequence("/opt/vastbase/bin/vb_dump", "-h", "127.0.0.1");
        assertThat(cmd).containsSequence("-Fd", "-j", "4");
        assertThat(cmd).containsSequence("-f", "/tmp/a b/dump");
        assertThat(cmd).containsSequence("-T", "app.t2");
        assertThat(cmd).doesNotContain("-d");
        assertThat(cmd).doesNotContain("-W");
        assertThat(cmd.get(cmd.size() - 1)).isEqualTo("appdb");
        assertThat(cmd).contains("--pipeline");
        assertThat(cmd).contains("--no-synchronized-snapshots");
    }

    @Test
    void dropsEmptyPlaceholderTokens() {
        List<String> cmd = CommandTemplateRenderer.render(
                "{tool} -n {schema} {cleanFlag} {dumpDir}",
                Map.of("tool", "vb_restore", "schema", "app", "cleanFlag", "", "dumpDir", "/tmp/dump"),
                Map.of());
        assertThat(cmd).containsExactly("vb_restore", "-n", "app", "/tmp/dump");
    }

    @Test
    void rendersRestoreTableTemplate() {
        List<String> cmd = CommandTemplateRenderer.render(
                "{vbRestorePath} -d {database} -Fd -j 1 -n {schema} -a -e -t {table} --pipeline {dumpDir}",
                Map.of("vbRestorePath", "vb_restore", "database", "appdb", "schema", "app",
                        "table", "t1", "dumpDir", "/tmp/dump"),
                Map.of());
        assertThat(cmd).containsSequence("-t", "t1", "--pipeline", "/tmp/dump");
        assertThat(cmd).containsSequence("-n", "app", "-a");
        assertThat(cmd).doesNotContain("--clean");
    }
}
