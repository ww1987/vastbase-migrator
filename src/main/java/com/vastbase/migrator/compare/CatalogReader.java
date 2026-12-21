package com.vastbase.migrator.compare;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 目录数据读取器：执行 CatalogSql 得 Map<objKey, definition>。
 * 单 schema 比对（连接配置的 schema 字段）。
 */
public class CatalogReader implements CompareEngine.DimensionReader {

    private final Connection conn;
    private final String schema;
    private final List<String> excludedSchemas;

    public CatalogReader(Connection conn, String schema, List<String> excludedSchemas) {
        this.conn = conn;
        this.schema = schema;
        this.excludedSchemas = excludedSchemas;
    }

    @Override
    public Map<String, String> read(String dimension) {
        if (CatalogSql.isExcludedSchema(schema, excludedSchemas)) {
            return Map.of();
        }
        String sql = CatalogSql.sqlFor(dimension);
        Map<String, String> result = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql.replace("?", "'" + schema.replace("'", "''") + "'"))) {
            while (rs.next()) {
                String objSchema = rs.getString("obj_schema");
                String objName = rs.getString("obj_name");
                String definition = rs.getString("definition");
                if (definition != null) {
                    result.put(objSchema + "." + objName, definition);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("维度 " + dimension + " 目录查询失败，请检查数据库连接及账号访问权限", e);
        }
        return result;
    }
}
