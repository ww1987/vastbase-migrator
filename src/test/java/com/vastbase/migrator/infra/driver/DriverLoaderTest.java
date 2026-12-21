package com.vastbase.migrator.infra.driver;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DriverLoaderTest {

    // 不用 @TempDir：URLClassLoader 持有 jar 文件锁（Windows），目录留待 JVM 退出后可清
    private final Path tempDir = Path.of("target", "test-driverlib-" + UUID.randomUUID());

    private Path copyH2JarToLib() throws Exception {
        CodeSource cs = org.h2.Driver.class.getProtectionDomain().getCodeSource();
        Path h2Jar = Path.of(cs.getLocation().toURI());
        Path lib = tempDir.resolve("lib");
        Files.createDirectories(lib);
        Files.copy(h2Jar, lib.resolve("h2.jar"), StandardCopyOption.REPLACE_EXISTING);
        return lib;
    }

    @Test
    void authFeatureMessagesAreMatched() {
        assertThat(DriverLoader.isAuthCompatibilityFailure(
                new SQLException("password authentication failed for user \"app\""))).isTrue();
        assertThat(DriverLoader.isAuthCompatibilityFailure(
                new SQLException("sha256 authentication error"))).isTrue();
        assertThat(DriverLoader.isAuthCompatibilityFailure(
                new SQLException("Authentication failure"))).isTrue();
        assertThat(DriverLoader.isAuthCompatibilityFailure(
                new SQLException("Connection refused: 127.0.0.1:5432"))).isFalse();
        assertThat(DriverLoader.isAuthCompatibilityFailure(
                new SQLException("No suitable driver found"))).isFalse();
    }

    @Test
    void loadsDriverFromLibJars() throws Exception {
        Path lib = copyH2JarToLib();
        DriverLoader loader = new DriverLoader(lib);

        Driver driver = loader.loadDriverFromLib();

        assertThat(driver).isNotNull();
        // 隔离 classloader 加载的同名类与 classpath 类是不同 Class 对象，用类名断言
        assertThat(driver.getClass().getName()).isEqualTo("org.h2.Driver");
        try (Connection conn = driver.connect("jdbc:h2:mem:libtest;DB_CLOSE_DELAY=-1", null)) {
            assertThat(conn).isNotNull();
            try (var st = conn.createStatement();
                 var rs = st.executeQuery("SELECT 1")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(1);
            }
        }
        DriverManager.getConnection("jdbc:h2:mem:libtest;DB_CLOSE_DELAY=-1").close();
    }

    @Test
    void missingOrEmptyLibDirThrowsClearError() {
        DriverLoader missing = new DriverLoader(tempDir.resolve("no-such-lib"));
        assertThatThrownBy(missing::loadDriverFromLib)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("lib/");

        DriverLoader empty = new DriverLoader(tempDir);
        assertThatThrownBy(empty::loadDriverFromLib)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("lib/");
    }

    @Test
    void connectViaClasspathDriverSucceeds() throws SQLException {
        DriverLoader loader = new DriverLoader(tempDir.resolve("lib-not-exist"));
        try (Connection conn = loader.connect("jdbc:h2:mem:directtest;DB_CLOSE_DELAY=-1", "sa", "")) {
            assertThat(conn).isNotNull();
        }
    }

    @Test
    void nonAuthFailureIsNotRetriedViaLib() {
        DriverLoader loader = new DriverLoader(tempDir.resolve("lib-not-exist"));
        // 网络类错误不触发 lib 兜底，直接抛出原始异常
        assertThatThrownBy(() -> loader.connect("jdbc:invalid-protocol://x", "u", "p"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("invalid-protocol");
    }
}
