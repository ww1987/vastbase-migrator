package com.vastbase.migrator.infra.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class VastbaseToolResolverTest {

    @TempDir
    Path root;

    @Test
    void resolvesWindowsBundledExecutables() throws Exception {
        Path dir = Files.createDirectories(root.resolve("windows-x64"));
        Files.writeString(dir.resolve("vb_dump.exe"), "stub");
        Files.writeString(dir.resolve("vb_restore.exe"), "stub");

        var resolver = new VastbaseToolResolver(root, null, null, "Windows 11", "amd64", Map.of());

        assertThat(resolver.platformDir()).isEqualTo("windows-x64");
        var dump = resolver.resolveDump();
        assertThat(dump.available()).isTrue();
        assertThat(dump.source()).isEqualTo("BUNDLED");
        assertThat(dump.path()).isEqualTo(dir.resolve("vb_dump.exe"));
        assertThat(resolver.resolveRestore().available()).isTrue();
    }

    @Test
    void resolvesLinuxBundledExecutables() throws Exception {
        Path dir = Files.createDirectories(root.resolve("linux-x64"));
        Files.writeString(dir.resolve("vb_dump"), "stub");

        var resolver = new VastbaseToolResolver(root, null, null, "Linux", "amd64", Map.of());

        assertThat(resolver.platformDir()).isEqualTo("linux-x64");
        var dump = resolver.resolveDump();
        assertThat(dump.available()).isTrue();
        assertThat(dump.path()).isEqualTo(dir.resolve("vb_dump"));
    }

    @Test
    void usesServerGausshomeBeforeBundled() throws Exception {
        Path gausshome = root.resolve("gausshome");
        Path bin = Files.createDirectories(gausshome.resolve("bin"));
        Files.writeString(bin.resolve("vb_dump.exe"), "stub");
        Files.writeString(bin.resolve("vb_restore.exe"), "stub");
        Path bundled = Files.createDirectories(root.resolve("tools").resolve("windows-x64"));
        Files.writeString(bundled.resolve("vb_dump.exe"), "stub");

        var resolver = new VastbaseToolResolver(root.resolve("tools"), null, null,
                gausshome.toString(), "Windows 11", "amd64", Map.of());

        var dump = resolver.resolveDump();
        assertThat(dump.available()).isTrue();
        assertThat(dump.source()).isEqualTo("GAUSSHOME");
        assertThat(dump.path()).isEqualTo(bin.resolve("vb_dump.exe").toAbsolutePath().normalize());
    }

    @Test
    void usesGausshomeFromEnvironmentWhenConfigEmpty() throws Exception {
        Path gausshome = root.resolve("env-gausshome");
        Path bin = Files.createDirectories(gausshome.resolve("bin"));
        Files.writeString(bin.resolve("vb_dump.exe"), "stub");

        var resolver = new VastbaseToolResolver(root.resolve("tools"), null, null, "",
                "Windows 11", "amd64", Map.of("GAUSSHOME", gausshome.toString()));

        assertThat(resolver.resolveDump().source()).isEqualTo("GAUSSHOME");
        assertThat(resolver.resolveDump().available()).isTrue();
    }

    @Test
    void configuredPathOverridesBundled() throws Exception {
        Path custom = root.resolve("custom").resolve("vb_dump");
        Files.createDirectories(custom.getParent());
        Files.writeString(custom, "stub");

        var resolver = new VastbaseToolResolver(root, custom.toString(), null, "Windows 11", "amd64", Map.of());

        var dump = resolver.resolveDump();
        assertThat(dump.available()).isTrue();
        assertThat(dump.source()).isEqualTo("CONFIG");
        assertThat(dump.path()).isEqualTo(custom.toAbsolutePath().normalize());
    }

    @Test
    void fallsBackToPathAndReportsMissingWithGuidance() throws Exception {
        Path bin = Files.createDirectories(root.resolve("bin"));
        Files.writeString(bin.resolve("vb_dump.exe"), "stub");
        var resolver = new VastbaseToolResolver(root.resolve("tools"), null, null, "Windows 11", "amd64",
                Map.of("PATH", bin.toString()));

        var dump = resolver.resolveDump();
        assertThat(dump.available()).isTrue();
        assertThat(dump.source()).isEqualTo("PATH");

        var restore = resolver.resolveRestore();
        assertThat(restore.available()).isFalse();
        assertThat(restore.message()).contains("vb_restore").contains("tools");
    }
}
