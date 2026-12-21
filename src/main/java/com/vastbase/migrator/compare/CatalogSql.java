package com.vastbase.migrator.compare;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 10 维度目录查询 SQL 常量（技术方案 §5.1，openGauss 5.0.0 内核口径）。
 * 说明：目录 SQL 以 openGauss 系统目录为准编写，真实 Vastbase 校验留联调阶段；
 * 每条 SQL 以 ? 参数化 schema 名；PRIVILEGE 含两个 ?（schema 两次）。
 */
public final class CatalogSql {

    public static final List<String> DIMENSIONS = List.of(
            "TABLE", "CONSTRAINT", "INDEX", "SEQUENCE", "VIEW",
            "FUNCTION", "TRIGGER", "TYPE", "PRIVILEGE", "COMMENT");

    private static final List<String> ALWAYS_EXCLUDED = List.of(
            "pg_catalog", "information_schema", "pg_toast");

    private CatalogSql() {
    }

    /** 表/列/分区：pg_class + pg_attribute + pg_attrdef + pg_partition */
    public static final String TABLE = """
            SELECT n.nspname AS obj_schema, c.relname AS obj_name,
                   string_agg(a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
                       || CASE WHEN a.attnotnull THEN ' NOT NULL' ELSE '' END
                       || CASE WHEN d.adbin IS NOT NULL
                                    AND pg_get_expr(d.adbin, d.adrelid) IS NOT NULL
                               THEN ' DEFAULT ' || pg_get_expr(d.adbin, d.adrelid)
                               ELSE '' END,
                       ', ' ORDER BY a.attnum) AS definition
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
            LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
            WHERE c.relkind IN ('r','p') AND n.nspname = ?
            GROUP BY n.nspname, c.relname""";

    /** 约束：pg_constraint（contype in p/u/f/c）；obj_name 含宿主表名，避免不同表同名约束冲突；definition 前缀表名供 DDL 生成定位 */
    public static final String CONSTRAINT = """
            SELECT n.nspname AS obj_schema, c.relname || '.' || con.conname AS obj_name,
                   c.relname || ' ' || pg_get_constraintdef(con.oid) AS definition
            FROM pg_constraint con
            JOIN pg_class c ON c.oid = con.conrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE con.contype IN ('p','u','f','c') AND n.nspname = ?""";

    /** 索引：pg_index + pg_get_indexdef；排除主键/唯一约束支撑索引（由 CONSTRAINT 维度补建） */
    public static final String INDEX = """
            SELECT n.nspname AS obj_schema, ic.relname AS obj_name,
                   pg_get_indexdef(i.indexrelid) AS definition
            FROM pg_index i
            JOIN pg_class c ON c.oid = i.indrelid
            JOIN pg_class ic ON ic.oid = i.indexrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ? AND NOT EXISTS (
                SELECT 1 FROM pg_constraint con WHERE con.conindid = i.indexrelid)""";

    /**
     * 序列：Vastbase/openGauss 兼容口径 —— pg_class(relkind='S') 列举 + pg_sequence_parameters 取属性
     * （Vastbase G100 无 pg_sequences 视图；属性列名为 start_value/increment/last_value）。
     */
    public static final String SEQUENCE = """
            SELECT n.nspname AS obj_schema, c.relname AS obj_name,
                   'start ' || (pg_sequence_parameters(c.oid)).start_value
                       || ' increment ' || (pg_sequence_parameters(c.oid)).increment AS definition
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE c.relkind = 'S' AND n.nspname = ?""";

    /** 视图：pg_class(relkind in v/m) + pg_get_viewdef */
    public static final String VIEW = """
            SELECT n.nspname AS obj_schema, c.relname AS obj_name,
                   pg_get_viewdef(c.oid) AS definition
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE c.relkind IN ('v','m') AND n.nspname = ?""";

    /** 函数/存储过程：pg_proc + pg_get_functiondef（Vastbase 该函数返回 record，须强转 ::text） */
    public static final String FUNCTION = """
            SELECT n.nspname AS obj_schema,
                   p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')' AS obj_name,
                   pg_get_functiondef(p.oid)::text AS definition
            FROM pg_proc p
            JOIN pg_namespace n ON n.oid = p.pronamespace
            WHERE n.nspname = ?""";

    /** 触发器：pg_trigger（tgisinternal=false）+ pg_get_triggerdef；obj_name 含宿主表名，避免不同表同名触发器冲突 */
    public static final String TRIGGER = """
            SELECT n.nspname AS obj_schema, c.relname || '.' || t.tgname AS obj_name,
                   pg_get_triggerdef(t.oid) AS definition
            FROM pg_trigger t
            JOIN pg_class c ON c.oid = t.tgrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE NOT t.tgisinternal AND n.nspname = ?""";

    /**
     * 类型/枚举：pg_type（typtype in c/e）+ pg_enum / 复合类型属性。
     * 排除与 pg_class 关联的行类型（表/视图/序列等关系对象在 pg_type 中都有同名复合类型，避免误报）；
     * 独立复合类型的 pg_class 行为 relkind='c'，需保留。
     */
    public static final String TYPE = """
            SELECT n.nspname AS obj_schema, t.typname AS obj_name,
                   CASE WHEN t.typtype = 'e'
                        THEN 'enum (' || string_agg(e.enumlabel, ',' ORDER BY e.enumsortorder) || ')'
                        ELSE COALESCE((SELECT string_agg(a.attname || ' ' || format_type(a.atttypid, a.atttypmod), ', ' ORDER BY a.attnum)
                                       FROM pg_attribute a
                                       WHERE a.attrelid = t.typrelid AND a.attnum > 0 AND NOT a.attisdropped), '')
                   END AS definition
            FROM pg_type t
            JOIN pg_namespace n ON n.oid = t.typnamespace
            LEFT JOIN pg_enum e ON e.enumtypid = t.oid
            WHERE t.typtype IN ('c','e') AND n.nspname = ?
              AND NOT EXISTS (SELECT 1 FROM pg_class c2 WHERE c2.reltype = t.oid AND c2.relkind <> 'c')
            GROUP BY n.nspname, t.typname, t.typtype, t.typrelid""";

    /**
     * 权限：pg_class.relacl + pg_proc.proacl（两个 ? 均为 schema）。
     * 排除序列（relkind='S'）——序列 ACL 并入 SEQUENCE 维度口径，避免影子对象误报。
     */
    public static final String PRIVILEGE = """
            SELECT n.nspname AS obj_schema, c.relname AS obj_name,
                   array_to_string(c.relacl, ',') AS definition
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ? AND c.relacl IS NOT NULL AND c.relkind <> 'S'
            UNION ALL
            SELECT n.nspname AS obj_schema,
                   p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')' AS obj_name,
                   array_to_string(p.proacl, ',') AS definition
            FROM pg_proc p
            JOIN pg_namespace n ON n.oid = p.pronamespace
            WHERE n.nspname = ? AND p.proacl IS NOT NULL""";

    /** 注释：pg_description（对象/列级）；definition 以 "<对象类型>:" 前缀携带对象类型供 DDL 生成定位 */
    public static final String COMMENT = """
            SELECT n.nspname AS obj_schema,
                   CASE WHEN d.objsubid > 0 THEN c.relname || '.' || a.attname ELSE c.relname END AS obj_name,
                   (CASE WHEN d.objsubid > 0 THEN 'COLUMN' ELSE CAST(c.relkind AS text) END)
                       || ':' || d.description AS definition
            FROM pg_description d
            JOIN pg_class c ON c.oid = d.objoid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            LEFT JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = d.objsubid
            WHERE n.nspname = ?""";

    public static String sqlFor(String dimension) {
        return switch (dimension) {
            case "TABLE" -> TABLE;
            case "CONSTRAINT" -> CONSTRAINT;
            case "INDEX" -> INDEX;
            case "SEQUENCE" -> SEQUENCE;
            case "VIEW" -> VIEW;
            case "FUNCTION" -> FUNCTION;
            case "TRIGGER" -> TRIGGER;
            case "TYPE" -> TYPE;
            case "PRIVILEGE" -> PRIVILEGE;
            case "COMMENT" -> COMMENT;
            default -> throw new IllegalArgumentException("未知维度: " + dimension);
        };
    }

    /** 各维度 SQL 一览（比对引擎遍历用） */
    public static Map<String, String> all() {
        return Map.ofEntries(
                Map.entry("TABLE", TABLE),
                Map.entry("CONSTRAINT", CONSTRAINT),
                Map.entry("INDEX", INDEX),
                Map.entry("SEQUENCE", SEQUENCE),
                Map.entry("VIEW", VIEW),
                Map.entry("FUNCTION", FUNCTION),
                Map.entry("TRIGGER", TRIGGER),
                Map.entry("TYPE", TYPE),
                Map.entry("PRIVILEGE", PRIVILEGE),
                Map.entry("COMMENT", COMMENT));
    }

    /**
     * schema 排除判定（AC-205）：系统 schema 永远排除（pg_temp_* 前缀），yml 排除清单叠加。
     */
    public static boolean isExcludedSchema(String schema, List<String> configuredExcluded) {
        if (schema == null) {
            return true;
        }
        String lower = schema.toLowerCase(Locale.ROOT);
        if (ALWAYS_EXCLUDED.contains(lower) || lower.startsWith("pg_temp")) {
            return true;
        }
        return configuredExcluded != null && configuredExcluded.contains(schema);
    }
}
