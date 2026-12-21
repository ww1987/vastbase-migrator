package com.vastbase.migrator.connection;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class ConnectionServiceTest {

    @Autowired
    private ConnectionService service;

    @Test
    void h2ConnectionSucceedsWithDriverInfo() {
        ConnectionService.TestResult r = service.testConnection(
                "jdbc:h2:mem:conntest;DB_CLOSE_DELAY=-1", "sa", "");

        assertThat(r.isConnected()).isTrue();
        assertThat(r.getDriverName()).isNotBlank();
        assertThat(r.getDbVersion()).isNotBlank();
        assertThat(r.getWarnings()).isEmpty();
    }

    @Test
    void unreachableHostClassifiedAs1001() {
        // 端口 1 无监听 → 快速 connection refused
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        service.testConnection("jdbc:postgresql://127.0.0.1:1/appdb", "u", "p"))
                .isInstanceOf(com.vastbase.migrator.common.BusinessException.class)
                .satisfies(e -> assertThat(((com.vastbase.migrator.common.BusinessException) e).getCode()).isEqualTo(1001))
                .hasMessageContaining("网络不可达")
                .hasMessageNotContaining("refused");
    }

    @Test
    void wrongCredentialsClassifiedAs1002() {
        // H2 内存库已知用户 sa/空密码，错误密码 → 认证失败
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        service.testConnection("jdbc:h2:mem:conntest;DB_CLOSE_DELAY=-1", "sa", "wrong-password"))
                .isInstanceOf(com.vastbase.migrator.common.BusinessException.class)
                .satisfies(e -> assertThat(((com.vastbase.migrator.common.BusinessException) e).getCode()).isEqualTo(1002))
                .hasMessageContaining("lib/");
    }

    @Test
    void invalidUrlClassifiedAs1003() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        service.testConnection("jdbc:invalid-protocol://x/db", "u", "p"))
                .isInstanceOf(com.vastbase.migrator.common.BusinessException.class)
                .satisfies(e -> assertThat(((com.vastbase.migrator.common.BusinessException) e).getCode()).isEqualTo(1003));
    }

    @Test
    void compatibilityWarningsBuiltStatically() {
        List<String> mismatch = ConnectionService.buildCompatibilityWarnings("A", "Oracle");
        assertThat(mismatch).hasSize(1);
        assertThat(mismatch.get(0)).contains("dbcompatibility 不一致").contains("A").contains("Oracle");

        assertThat(ConnectionService.buildCompatibilityWarnings("A", "A")).isEmpty();
        assertThat(ConnectionService.buildCompatibilityWarnings(null, "A")).isEmpty();
    }
}
