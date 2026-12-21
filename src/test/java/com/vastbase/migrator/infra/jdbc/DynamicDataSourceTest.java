package com.vastbase.migrator.infra.jdbc;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DynamicDataSourceTest {

    private final DynamicDataSource ds = new DynamicDataSource(
            new com.vastbase.migrator.infra.driver.DriverLoader(null));

    private static final String H2 = "jdbc:h2:mem:dstest;DB_CLOSE_DELAY=-1";

    @Test
    void connectionExecutesSelect1() throws SQLException {
        try (Connection conn = ds.getConnection(H2, "sa", "");
             var st = conn.createStatement();
             var rs = st.executeQuery("SELECT 1")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void eachCallCreatesNewConnectionAndClosedConnectionIsUnusable() throws SQLException {
        Connection conn1 = ds.getConnection(H2, "sa", "");
        conn1.close();

        Connection conn2 = ds.getConnection(H2, "sa", "");
        assertThat(conn2).isNotSameAs(conn1);

        // 已关闭的连接不可再用（验证无连接池缓存、用完即关）
        assertThatThrownBy(conn1::createStatement).isInstanceOf(SQLException.class);
        conn2.close();
    }
}
