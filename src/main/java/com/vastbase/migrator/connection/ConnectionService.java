package com.vastbase.migrator.connection;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.infra.crypto.AesGcmCipher;
import com.vastbase.migrator.infra.driver.DriverLoader;
import com.vastbase.migrator.model.DbConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
public class ConnectionService {

    private static final Logger log = LoggerFactory.getLogger(ConnectionService.class);

    private final JdbcTemplate jdbc;
    private final AesGcmCipher cipher;
    private final com.vastbase.migrator.infra.driver.DriverLoader driverLoader;

    public ConnectionService(JdbcTemplate jdbc, AesGcmCipher cipher, DriverLoader driverLoader) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.driverLoader = driverLoader;
    }

    public List<DbConnection> list() {
        return jdbc.query("SELECT * FROM db_connection ORDER BY id", MAPPER);
    }

    public DbConnection get(long id) {
        List<DbConnection> list = jdbc.query("SELECT * FROM db_connection WHERE id = ?", MAPPER, id);
        if (list.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "连接不存在: " + id);
        }
        return list.get(0);
    }

    public long create(DbConnection c, String plainPassword) {
        requireName(c.getName());
        validateForSave(c);
        if (plainPassword == null) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "新增连接必须填写密码");
        }
        try {
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO db_connection (name, role, host, port, database, schema, username, password_cipher) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, c.getName());
                ps.setString(2, c.getRole());
                ps.setString(3, c.getHost());
                ps.setInt(4, c.getPort());
                ps.setString(5, c.getDatabase());
                ps.setString(6, c.getSchema());
                ps.setString(7, c.getUsername());
                ps.setString(8, cipher.encrypt(plainPassword));
                return ps;
            }, kh);
            Object rawKey = kh.getKeys() == null ? null : kh.getKeys().get("ID");
            if (rawKey == null) {
                for (var e : kh.getKeys().entrySet()) {
                    if ("id".equalsIgnoreCase(e.getKey())) {
                        rawKey = e.getValue();
                        break;
                    }
                }
            }
            if (rawKey instanceof Number n) {
                return n.longValue();
            }
            throw new IllegalStateException("db_connection 主键生成失败");
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "连接名称已存在: " + c.getName());
        }
    }

    public void update(long id, DbConnection c, String plainPassword) {
        get(id);
        requireName(c.getName());
        validateForSave(c);
        try {
            if (plainPassword == null || plainPassword.isEmpty()) {
                jdbc.update("UPDATE db_connection SET name=?, role=?, host=?, port=?, database=?, schema=?, "
                                + "username=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        c.getName(), c.getRole(), c.getHost(), c.getPort(), c.getDatabase(),
                        c.getSchema(), c.getUsername(), id);
            } else {
                jdbc.update("UPDATE db_connection SET name=?, role=?, host=?, port=?, database=?, schema=?, "
                                + "username=?, password_cipher=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        c.getName(), c.getRole(), c.getHost(), c.getPort(), c.getDatabase(),
                        c.getSchema(), c.getUsername(), cipher.encrypt(plainPassword), id);
            }
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "连接名称已存在: " + c.getName());
        }
    }

    public void delete(long id) {
        get(id);
        jdbc.update("DELETE FROM db_connection WHERE id = ?", id);
    }

    private void requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "连接名称不能为空");
        }
    }

    private static void validateForSave(DbConnection c) {
        if (!"SOURCE".equals(c.getRole()) && !"TARGET".equals(c.getRole())) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "连接角色必须为 SOURCE 或 TARGET");
        }
        validateUsername(c.getUsername());
        validateJdbcParams(c.getHost(), c.getPort(), c.getDatabase());
        if (c.getSchema() != null && c.getSchema().isBlank()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "数据库名不能为空白");
        }
    }

    public static void validateUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "用户名不能为空");
        }
        if (containsUrlMeta(username)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "用户名包含非法字符");
        }
    }

    /** 校验 JDBC URL 拼接参数，防止通过 host/database 注入连接参数 */
    public static void validateJdbcParams(String host, Integer port, String database) {
        if (host == null || host.isBlank() || containsUrlMeta(host)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "主机地址非法");
        }
        if (port == null || port < 1 || port > 65535) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "端口必须在 1~65535 之间");
        }
        if (database == null || database.isBlank() || containsUrlMeta(database)) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "数据库名非法");
        }
    }

    private static boolean containsUrlMeta(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)
                    || ch == '/' || ch == '?' || ch == '#' || ch == '&' || ch == '='
                    || ch == '\\' || ch == '\'' || ch == '"' || ch == ';') {
                return true;
            }
        }
        return false;
    }

    // ---------- 连通性测试（技术方案 §4 / §5.6，AC-102/103） ----------

    /** 连通性测试结果 */
    public static class TestResult {
        private boolean connected;
        private String driverName;
        private String dbVersion;
        private String dbCompatibility;
        private List<String> warnings = new ArrayList<>();

        public boolean isConnected() {
            return connected;
        }

        public void setConnected(boolean connected) {
            this.connected = connected;
        }

        public String getDriverName() {
            return driverName;
        }

        public void setDriverName(String driverName) {
            this.driverName = driverName;
        }

        public String getDbVersion() {
            return dbVersion;
        }

        public void setDbVersion(String dbVersion) {
            this.dbVersion = dbVersion;
        }

        public String getDbCompatibility() {
            return dbCompatibility;
        }

        public void setDbCompatibility(String dbCompatibility) {
            this.dbCompatibility = dbCompatibility;
        }

        public List<String> getWarnings() {
            return warnings;
        }

        public void setWarnings(List<String> warnings) {
            this.warnings = warnings;
        }
    }

    /** 对已保存连接的连通性测试（服务端解密已存密码） */
    public TestResult testSaved(long id) {
        DbConnection c = get(id);
        String url = buildJdbcUrl(c.getHost(), c.getPort(), c.getDatabase());
        String password = c.getPasswordCipher() == null || c.getPasswordCipher().isEmpty()
                ? null : cipher.decrypt(c.getPasswordCipher());
        return testConnection(url, c.getUsername(), password);
    }

    /** PG 系标准连接 URL */
    public static String buildJdbcUrl(String host, int port, String database) {
        return "jdbc:postgresql://" + host + ":" + port + "/" + database;
    }

    /**
     * 连通性测试：成功返回版本/兼容模式；失败按三类抛 BusinessException：
     * 1001 网络不可达 / 1002 认证失败 / 1003 驱动不兼容。
     */
    public TestResult testConnection(String url, String username, String password) {
        try (Connection conn = driverLoader.connect(url, username, password)) {
            TestResult r = new TestResult();
            r.setConnected(true);
            r.setDriverName(conn.getMetaData().getDriverName());
            r.setDbVersion(conn.getMetaData().getDatabaseProductVersion());
            r.setDbCompatibility(queryCompatibility(conn));
            return r;
        } catch (SQLException e) {
            int code = classifyFailure(e);
            throw new BusinessException(code, failureMessage(code, e));
        }
    }

    /** 兼容模式不一致警告（阶段二 AC-402 复用） */
    public static List<String> buildCompatibilityWarnings(String sourceMode, String targetMode) {
        if (sourceMode != null && targetMode != null && !sourceMode.equalsIgnoreCase(targetMode)) {
            return List.of("源库/目标库 dbcompatibility 不一致：源库=" + sourceMode
                    + " 模式, 目标库=" + targetMode + " 模式，比对可能出现假差异");
        }
        return List.of();
    }

    /**
     * openGauss/Vastbase 兼容模式：openGauss 参数名 dbcompatibility，
     * Vastbase G100 参数名 sql_compatibility，两者取 pg_settings 中实际存在的一个。
     */
    public static String queryCompatibility(Connection conn) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT setting FROM pg_settings WHERE name IN ('dbcompatibility', 'sql_compatibility')")) {
            return rs.next() ? rs.getString(1) : null;
        } catch (SQLException e) {
            return null;
        }
    }

    private int classifyFailure(SQLException e) {
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (msg.contains("refused") || msg.contains("connect timed out")
                || msg.contains("timeout") || msg.contains("unreachable") || msg.contains("socket")) {
            return ResultCode.CONN_UNREACHABLE;
        }
        if ("28000".equals(e.getSQLState()) || DriverLoader.isAuthCompatibilityFailure(e)) {
            return ResultCode.CONN_AUTH_FAILED;
        }
        return ResultCode.CONN_DRIVER_INCOMPATIBLE;
    }

    /** 三类错误响应文案（DdlExecutor 等复用），原始异常详情仅记录到服务端日志 */
    public static String failureMessageFor(int code, SQLException e) {
        log.warn("数据库连接失败 code={} detail={}", code, e == null ? null : e.getMessage(), e);
        return switch (code) {
            case ResultCode.CONN_UNREACHABLE ->
                    "网络不可达，请检查主机地址、端口、网络连通性及数据库服务是否已启动";
            case ResultCode.CONN_AUTH_FAILED ->
                    "认证失败，请检查用户名和密码；若为 openGauss/Vastbase 口令加密与驱动不兼容，请将 Vastbase 官方 JDBC jar 放入 lib/ 目录后重试";
            default -> "驱动不兼容或连接失败，请检查 JDBC 驱动与连接配置";
        };
    }

    private String failureMessage(int code, SQLException e) {
        return failureMessageFor(code, e);
    }

    private static final RowMapper<DbConnection> MAPPER = (rs, i) -> {
        DbConnection c = new DbConnection();
        c.setId(rs.getLong("id"));
        c.setName(rs.getString("name"));
        c.setRole(rs.getString("role"));
        c.setHost(rs.getString("host"));
        c.setPort(rs.getInt("port"));
        c.setDatabase(rs.getString("database"));
        c.setSchema(rs.getString("schema"));
        c.setUsername(rs.getString("username"));
        c.setPasswordCipher(rs.getString("password_cipher"));
        c.setCreatedAt(toLdt(rs.getTimestamp("created_at")));
        c.setUpdatedAt(toLdt(rs.getTimestamp("updated_at")));
        return c;
    };

    private static java.time.LocalDateTime toLdt(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
