package com.vastbase.migrator.infra.jdbc;

import com.vastbase.migrator.infra.driver.DriverLoader;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 动态数据源：按连接参数按需创建连接，用完即关，无连接池（铁律：比对任务一次性使用）。
 */
@Component
public class DynamicDataSource {

    private final DriverLoader driverLoader;

    public DynamicDataSource(DriverLoader driverLoader) {
        this.driverLoader = driverLoader;
    }

    /** 每次调用都新建连接（含 lib/ 驱动兜底逻辑） */
    public Connection getConnection(String url, String username, String password) throws SQLException {
        return driverLoader.connect(url, username, password);
    }
}
