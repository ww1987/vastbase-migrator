package com.vastbase.migrator.ddl;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 生产依赖数据来源（技术方案 §5.2）：从源库 catalog 查询
 * 序列 last_value（pg_sequences）、函数调用依赖（pg_depend）、表外键依赖（pg_constraint）。
 * key 均为 schema.name 格式，与 compare_diff.objKey 一致。
 */
public class CatalogDependencySource implements DdlFileService.DependencySource {

    private final Connection conn;
    private final String schema;
    private final Connection targetConn;
    private final String targetSchema;

    public CatalogDependencySource(Connection conn, String schema) {
        this(conn, schema, null, null);
    }

    public CatalogDependencySource(Connection conn, String schema, Connection targetConn, String targetSchema) {
        this.conn = conn;
        this.schema = schema;
        this.targetConn = targetConn;
        this.targetSchema = targetSchema;
    }

    @Override
    public Map<String, Long> sequenceLastValues() {
        // Vastbase 无 pg_sequences；经 pg_sequence_parameters 取 last_value（key = schema.name）
        String sql = """
                SELECT n.nspname || '.' || c.relname AS key, (pg_sequence_parameters(c.oid)).last_value
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relkind = 'S' AND n.nspname = ?""";
        Map<String, Long> result = new HashMap<>();
        try {
            try (var ps = conn.prepareStatement(sql)) {
                ps.setString(1, schema);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long v = rs.getLong("last_value");
                        if (!rs.wasNull()) {
                            result.put(rs.getString("key"), v);
                        }
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("查询源库序列当前值失败，请检查源库连接及序列访问权限", e);
        }
        return result;
    }

    @Override
    public Map<String, List<String>> functionDeps() {
        // 函数调用依赖：pg_depend 中 pg_proc（caller objid）→ pg_proc（callee refobjid）
        String sql = """
                SELECT DISTINCT s.nspname || '.' || caller.proname AS caller,
                       r.nspname || '.' || callee.proname AS callee
                FROM pg_depend d
                JOIN pg_proc caller ON d.classid = 'pg_proc'::regclass AND d.objid = caller.oid
                JOIN pg_proc callee ON d.refclassid = 'pg_proc'::regclass AND d.refobjid = callee.oid
                JOIN pg_namespace s ON s.oid = caller.pronamespace
                JOIN pg_namespace r ON r.oid = callee.pronamespace
                WHERE s.nspname = ? AND d.deptype = 'n'""";
        Map<String, List<String>> result = new HashMap<>();
        try {
            try (var ps = conn.prepareStatement(sql)) {
                ps.setString(1, schema);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.computeIfAbsent(rs.getString("caller"), k -> new java.util.ArrayList<>())
                                .add(rs.getString("callee"));
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("查询源库函数依赖失败，请检查源库连接及目录访问权限", e);
        }
        return result;
    }

    @Override
    public Map<String, List<String>> viewDeps() {
        // 目标库视图/物化视图（pg_rewrite 重写规则）依赖的其它关系对象
        Map<String, List<String>> result = new HashMap<>();
        if (targetConn == null) {
            return result;
        }
        String sql = """
                SELECT DISTINCT vn.nspname || '.' || v.relname AS view_key,
                       rn.nspname || '.' || ref.relname AS ref_key
                FROM pg_depend d
                JOIN pg_rewrite r ON r.oid = d.objid AND d.classid = 'pg_rewrite'::regclass
                JOIN pg_class v ON v.oid = r.ev_class
                JOIN pg_namespace vn ON vn.oid = v.relnamespace
                JOIN pg_class ref ON ref.oid = d.refobjid AND d.refclassid = 'pg_class'::regclass
                JOIN pg_namespace rn ON rn.oid = ref.relnamespace
                WHERE v.relkind IN ('v','m') AND vn.nspname = ? AND ref.oid <> v.oid""";
        try (var ps = targetConn.prepareStatement(sql)) {
            ps.setString(1, targetSchema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.computeIfAbsent(rs.getString("view_key"), k -> new java.util.ArrayList<>())
                            .add(rs.getString("ref_key"));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("查询目标库视图依赖失败，请检查目标库连接及访问权限", e);
        }
        return result;
    }

    @Override
    public Map<String, DdlFileService.DependentView> targetViews() {
        Map<String, DdlFileService.DependentView> result = new HashMap<>();
        if (targetConn == null) {
            return result;
        }
        String sql = """
                SELECT n.nspname || '.' || c.relname AS view_key,
                       pg_get_viewdef(c.oid) AS definition, c.relkind
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relkind IN ('v','m')""";
        try (var ps = targetConn.prepareStatement(sql)) {
            ps.setString(1, targetSchema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String key = rs.getString("view_key");
                    result.put(key, new DdlFileService.DependentView(
                            key, rs.getString("definition"), rs.getString("relkind")));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("查询目标库视图定义失败，请检查目标库连接及访问权限", e);
        }
        return result;
    }

    @Override
    public Map<String, String> packageDdls() {
        Map<String, String> result = new HashMap<>();
        String sql = """
                SELECT n.nspname || '.' || p.pkgname AS package_key, p.pkgname,
                       p.pkgspecsrc, p.pkgbodydeclsrc
                FROM gs_package p
                JOIN pg_namespace n ON n.oid = p.pkgnamespace
                WHERE n.nspname = ?""";
        try (var ps = conn.prepareStatement(sql)) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String key = rs.getString("package_key");
                    String pkgname = rs.getString("pkgname");
                    String spec = stripPackagePrefix(rs.getString("pkgspecsrc"));
                    String body = stripPackagePrefix(rs.getString("pkgbodydeclsrc"));
                    if (spec == null || spec.isBlank()) {
                        continue;
                    }
                    StringBuilder ddl = new StringBuilder();
                    ddl.append("CREATE OR REPLACE PACKAGE ").append(key).append(" AS\n")
                            .append(spec).append(' ').append(pkgname).append(';');
                    if (body != null && !body.isBlank()) {
                        ddl.append("\nCREATE OR REPLACE PACKAGE BODY ").append(key).append(" AS\n")
                                .append(body).append(' ').append(pkgname).append(';');
                    }
                    result.put(key, ddl.toString());
                }
            }
        } catch (SQLException e) {
            // 非 Vastbase/openGauss（无 gs_package）时忽略
            return result;
        }
        return result;
    }

    private static String stripPackagePrefix(String src) {
        if (src == null) {
            return null;
        }
        return src.replaceFirst("^\\s*PACKAGE\\s+DECLARE\\s+", "").strip();
    }

    @Override
    public Map<String, List<String>> tableDeps() {
        // 表外键依赖：引用方 conrelid → 被引用方 confrelid
        String sql = """
                SELECT DISTINCT sn.nspname || '.' || src.relname AS referrer,
                       tn.nspname || '.' || tgt.relname AS referenced
                FROM pg_constraint c
                JOIN pg_class src ON src.oid = c.conrelid
                JOIN pg_class tgt ON tgt.oid = c.confrelid
                JOIN pg_namespace sn ON sn.oid = src.relnamespace
                JOIN pg_namespace tn ON tn.oid = tgt.relnamespace
                WHERE sn.nspname = ? AND c.contype = 'f'""";
        Map<String, List<String>> result = new HashMap<>();
        try {
            try (var ps = conn.prepareStatement(sql)) {
                ps.setString(1, schema);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.computeIfAbsent(rs.getString("referrer"), k -> new java.util.ArrayList<>())
                                .add(rs.getString("referenced"));
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("查询源库表依赖失败，请检查源库连接及目录访问权限", e);
        }
        return result;
    }
}
