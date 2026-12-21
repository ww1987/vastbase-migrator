package com.vastbase.migrator.migrate;

import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.infra.crypto.AesGcmCipher;
import com.vastbase.migrator.infra.driver.DriverLoader;
import com.vastbase.migrator.infra.jdbc.DynamicDataSource;
import com.vastbase.migrator.model.DbConnection;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 迁移/校验共用的数据库目录查询与标识符处理。
 */
@Service
public class MigrationCatalog {

    private final DynamicDataSource dataSource;
    private final AesGcmCipher cipher;

    public MigrationCatalog(DynamicDataSource dataSource, AesGcmCipher cipher) {
        this.dataSource = dataSource;
        this.cipher = cipher;
    }

    /** 按已保存连接打开 JDBC 连接（解密密码、走驱动兜底） */
    public Connection open(DbConnection c) throws SQLException {
        String url = ConnectionService.buildJdbcUrl(c.getHost(), c.getPort(), c.getDatabase());
        return dataSource.getConnection(url, c.getUsername(), cipher.decrypt(c.getPasswordCipher()));
    }

    public String plainPassword(DbConnection c) {
        return cipher.decrypt(c.getPasswordCipher());
    }

    public boolean schemaExists(Connection conn, String schema) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM pg_namespace WHERE nspname = ?")) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    public List<String> listTables(Connection conn, String schema) throws SQLException {
        List<String> tables = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "WHERE n.nspname = ? AND c.relkind IN ('r','p') ORDER BY c.relname")) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
        }
        return tables;
    }

    public Map<String, Long> tableSizes(Connection conn, String schema) throws SQLException {
        Map<String, Long> sizes = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT c.relname, pg_total_relation_size(c.oid) FROM pg_class c "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "WHERE n.nspname = ? AND c.relkind IN ('r','p') ORDER BY c.relname")) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    sizes.put(rs.getString(1), rs.getLong(2));
                }
            }
        }
        return sizes;
    }

    public long rowCount(Connection conn, String schema, String table) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + qualified(schema, table))) {
            rs.next();
            return rs.getLong(1);
        }
    }

    public List<ColumnInfo> columns(Connection conn, String schema, String table) throws SQLException {
        List<ColumnInfo> cols = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT a.attname, t.typname FROM pg_attribute a "
                        + "JOIN pg_class c ON c.oid = a.attrelid "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "JOIN pg_type t ON t.oid = a.atttypid "
                        + "WHERE n.nspname = ? AND c.relname = ? AND a.attnum > 0 AND NOT a.attisdropped "
                        + "ORDER BY a.attnum")) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    cols.add(new ColumnInfo(rs.getString(1), rs.getString(2)));
                }
            }
        }
        return cols;
    }

    /** 返回按主键定义顺序排列的主键列名；无主键返回空列表 */
    public List<String> primaryKeyColumns(Connection conn, String schema, String table) throws SQLException {
        List<Integer> keyAttnums = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT con.conkey::text FROM pg_constraint con "
                        + "JOIN pg_class c ON c.oid = con.conrelid "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "WHERE con.contype = 'p' AND n.nspname = ? AND c.relname = ?")) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String raw = rs.getString(1);
                    if (raw != null) {
                        for (String part : raw.replace("{", "").replace("}", "").split(",")) {
                            if (!part.isBlank()) {
                                try {
                                    keyAttnums.add(Integer.parseInt(part.trim()));
                                } catch (NumberFormatException ignored) {
                                    // 忽略异常格式
                                }
                            }
                        }
                    }
                }
            }
        }
        if (keyAttnums.isEmpty()) {
            return List.of();
        }
        Map<Integer, String> attnumToName = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT a.attnum, a.attname FROM pg_attribute a "
                        + "JOIN pg_class c ON c.oid = a.attrelid "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "WHERE n.nspname = ? AND c.relname = ? AND a.attnum > 0 AND NOT a.attisdropped")) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    attnumToName.put(rs.getInt(1), rs.getString(2));
                }
            }
        }
        List<String> pk = new ArrayList<>();
        for (Integer attnum : keyAttnums) {
            String name = attnumToName.get(attnum);
            if (name != null) {
                pk.add(name);
            }
        }
        return pk;
    }

    public Set<String> listTablesSet(Connection conn, String schema) throws SQLException {
        return new LinkedHashSet<>(listTables(conn, schema));
    }

    public static String qualified(String schema, String table) {
        return quoteIdent(schema) + "." + quoteIdent(table);
    }

    public static String quoteIdent(String ident) {
        if (ident == null) {
            throw new IllegalArgumentException("标识符不能为空");
        }
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    public record ColumnInfo(String name, String typeName) {
    }
}
