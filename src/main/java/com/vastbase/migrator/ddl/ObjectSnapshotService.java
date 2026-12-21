package com.vastbase.migrator.ddl;

import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 目标库对象定义快照采集：在 DROP 之前按对象采集完整结构和子对象，生成带阶段的有序恢复语句。
 * 支持 PostgreSQL / openGauss / Vastbase（JDBC 元数据识别）；其他数据库返回 supported=false 由调用方降级。
 */
@Service
public class ObjectSnapshotService {

    /** 恢复语句阶段顺序（与 DdlGenerator CREATE 批次对齐） */
    private static final Map<String, Integer> STAGE_ORDER = Map.of(
            "TYPE", 1, "SEQUENCE", 2, "TABLE", 3, "INDEX", 4, "CONSTRAINT", 5,
            "VIEW", 6, "FUNCTION", 7, "TRIGGER", 8, "PRIVILEGE", 9, "COMMENT", 10);

    public static int stageRank(String stage) {
        return STAGE_ORDER.getOrDefault(stage == null ? "" : stage, 99);
    }

    public boolean supportsSnapshot(Connection conn) throws SQLException {
        String product = conn.getMetaData().getDatabaseProductName();
        if (product == null) {
            return false;
        }
        String p = product.toLowerCase();
        return p.contains("postgresql") || p.contains("opengauss") || p.contains("vastbase") || p.contains("gauss");
    }

    /**
     * 采集单个对象的完整快照。采集失败/目录能力不满足时抛 SQLException，由调用方中止 DDL 执行。
     */
    public List<SnapshotStatement> capture(Connection conn, String dimension, String objSchema,
                                           String objName, String targetDef) throws SQLException {
        Stmts out = new Stmts();
        switch (dimension) {
            case "TABLE" -> captureTable(conn, objSchema, baseName(objSchema, objName), out);
            case "VIEW" -> captureView(conn, objSchema, baseName(objSchema, objName), out);
            case "INDEX" -> captureIndex(conn, objSchema, baseName(objSchema, objName), out);
            case "SEQUENCE" -> captureSequence(conn, objSchema, baseName(objSchema, objName), targetDef, out);
            case "TYPE" -> captureType(conn, objSchema, baseName(objSchema, objName), out);
            case "FUNCTION" -> captureFunction(conn, objSchema, objName, out);
            case "TRIGGER" -> captureTrigger(conn, objSchema, objName, out);
            case "CONSTRAINT" -> captureConstraint(conn, objSchema, objName, out);
            case "PRIVILEGE" -> capturePrivilege(conn, objSchema, objName, out);
            case "COMMENT" -> captureComment(conn, objSchema, objName, targetDef, out);
            default -> throw new SQLException("不支持快照的对象维度: " + dimension);
        }
        return out.list;
    }

    // ---------- TABLE ----------

    private void captureTable(Connection conn, String schema, String table, Stmts out) throws SQLException {
        boolean hasIdentity = hasPgColumn(conn, "pg_attribute", "attidentity");
        boolean hasGenerated = hasPgColumn(conn, "pg_attribute", "attgenerated");
        boolean hasAttAcl = hasPgColumn(conn, "pg_attribute", "attacl");
        boolean hasRelAcl = hasPgColumn(conn, "pg_class", "relacl");
        boolean hasRelOptions = hasPgColumn(conn, "pg_class", "reloptions");
        boolean hasRelPersistence = hasPgColumn(conn, "pg_class", "relpersistence");
        boolean hasRelTablespace = hasPgColumn(conn, "pg_class", "reltablespace");
        boolean hasRelIsPartition = hasPgColumn(conn, "pg_class", "relispartition");
        boolean hasRelPartBound = hasPgColumn(conn, "pg_class", "relpartbound");

        String sql = "SELECT c.oid, c.relkind, "
                + (hasRelPersistence ? "c.relpersistence" : "'p'") + " AS persistence, "
                + (hasRelOptions ? "array_to_string(c.reloptions, ', ')" : "NULL") + " AS options, "
                + (hasRelTablespace ? "COALESCE((SELECT spcname FROM pg_tablespace WHERE oid = c.reltablespace), '')" : "''")
                + " AS tablespace, "
                + (hasRelIsPartition ? "c.relispartition" : "FALSE") + " AS is_partition, "
                + (hasRelPartBound && hasRelIsPartition
                        ? "CASE WHEN c.relispartition THEN pg_get_expr(c.relpartbound, c.oid) ELSE NULL END"
                        : "NULL") + " AS part_bound, "
                + "pg_get_userbyid(c.relowner) AS owner, "
                + (hasRelAcl ? "array_to_string(c.relacl, ',')" : "NULL") + " AS acl, "
                + "obj_description(c.oid, 'pg_class') AS comment "
                + "FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname = ? AND c.relname = ?";
        List<RelRow> rels = query(conn, sql, rs -> new RelRow(
                rs.getLong("oid"), rs.getString("relkind"), rs.getString("persistence"),
                rs.getString("options"), rs.getString("tablespace"), rs.getBoolean("is_partition"),
                rs.getString("part_bound"), rs.getString("owner"), rs.getString("acl"),
                rs.getString("comment")), schema, table);
        if (rels.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的表: " + schema + "." + table);
        }
        RelRow rel = rels.get(0);
        String qname = qn(schema, table);
        boolean unlogged = "u".equals(rel.persistence);
        String prefix = unlogged ? "CREATE UNLOGGED TABLE " : "CREATE TABLE ";

        // 属主序列（serial 需先建；identity 列随建表内建，仅恢复当前值）
        List<OwnedSeq> owned = queryOwnedSequences(conn, rel.oid);
        List<String> identitySetvals = new ArrayList<>();
        for (OwnedSeq seq : owned) {
            if ("i".equals(seq.deptype)) {
                String setval = sequenceStateSql(conn, seq.seqSchema, seq.seqName);
                if (setval != null) {
                    identitySetvals.add(setval);
                }
            } else {
                appendSequenceCreate(conn, seq.seqSchema, seq.seqName, null, out);
            }
        }

        if (rel.isPartition && rel.partBound != null) {
            List<String[]> parents = query(conn, """
                    SELECT pn.nspname, pc.relname FROM pg_inherits i
                    JOIN pg_class pc ON pc.oid = i.inhparent
                    JOIN pg_namespace pn ON pn.oid = pc.relnamespace
                    WHERE i.inhrelid = CAST(? AS oid) ORDER BY i.inhseqno LIMIT 1""",
                    rs -> new String[]{rs.getString(1), rs.getString(2)}, rel.oid);
            if (parents.isEmpty()) {
                throw new SQLException("分区表缺少父表信息: " + schema + "." + table);
            }
            String parent = qn(parents.get(0)[0], parents.get(0)[1]);
            out.add("TABLE", prefix + qname + " PARTITION OF " + parent + " " + rel.partBound);
        } else {
            String sqlCols;
            if (hasIdentity || hasGenerated || hasAttAcl) {
                String ident = hasIdentity ? "a.attidentity" : "''";
                String gen = hasGenerated ? "a.attgenerated" : "''";
                String acl = hasAttAcl ? "array_to_string(a.attacl, ',')" : "NULL";
                sqlCols = "SELECT a.attname, format_type(a.atttypid, a.atttypmod) AS coltype, a.attnotnull, "
                        + "pg_get_expr(ad.adbin, ad.adrelid) AS defexpr, " + ident + " AS identity, "
                        + gen + " AS generated, col_description(a.attrelid, a.attnum) AS comment, "
                        + acl + " AS attacl FROM pg_attribute a "
                        + "LEFT JOIN pg_attrdef ad ON ad.adrelid = a.attrelid AND ad.adnum = a.attnum "
                        + "WHERE a.attrelid = CAST(? AS oid) AND a.attnum > 0 AND NOT a.attisdropped ORDER BY a.attnum";
            } else {
                sqlCols = "SELECT a.attname, format_type(a.atttypid, a.atttypmod) AS coltype, a.attnotnull, "
                        + "pg_get_expr(ad.adbin, ad.adrelid) AS defexpr, '' AS identity, '' AS generated, "
                        + "col_description(a.attrelid, a.attnum) AS comment, NULL AS attacl "
                        + "FROM pg_attribute a "
                        + "LEFT JOIN pg_attrdef ad ON ad.adrelid = a.attrelid AND ad.adnum = a.attnum "
                        + "WHERE a.attrelid = CAST(? AS oid) AND a.attnum > 0 AND NOT a.attisdropped ORDER BY a.attnum";
            }
            List<ColRow> cols = query(conn, sqlCols, rs -> new ColRow(
                    rs.getString("attname"), rs.getString("coltype"), rs.getBoolean("attnotnull"),
                    rs.getString("defexpr"), rs.getString("identity"), rs.getString("generated"),
                    rs.getString("comment"), rs.getString("attacl")), rel.oid);
            List<String> defs = new ArrayList<>();
            for (ColRow c : cols) {
                StringBuilder d = new StringBuilder(qi(c.name)).append(' ').append(c.colType);
                if (c.notNull) {
                    d.append(" NOT NULL");
                }
                boolean hasDefault = c.defaultExpr != null && !c.defaultExpr.isBlank();
                if ("s".equals(c.generated) && hasDefault) {
                    d.append(" GENERATED ALWAYS AS (").append(c.defaultExpr).append(") STORED");
                } else if ("a".equals(c.identity)) {
                    d.append(" GENERATED ALWAYS AS IDENTITY");
                } else if ("d".equals(c.identity)) {
                    d.append(" GENERATED BY DEFAULT AS IDENTITY");
                } else if (hasDefault) {
                    d.append(" DEFAULT ").append(c.defaultExpr);
                }
                defs.add(d.toString());
            }
            StringBuilder create = new StringBuilder(prefix).append(qname);
            if (defs.isEmpty()) {
                create.append(" ()");
            } else {
                create.append(" (").append(String.join(", ", defs)).append(")");
            }
            if ("p".equals(rel.relkind)) {
                String partKey = queryOneString(conn, "SELECT pg_get_partkeydef(CAST(? AS oid))", rel.oid);
                if (partKey == null || partKey.isBlank()) {
                    throw new SQLException("无法采集分区键定义: " + qname);
                }
                create.append(" PARTITION BY ").append(partKey);
            }
            if (rel.options != null && !rel.options.isBlank()) {
                create.append(" WITH (").append(rel.options).append(')');
            }
            if (rel.tablespace != null && !rel.tablespace.isBlank()) {
                create.append(" TABLESPACE ").append(qi(rel.tablespace));
            }
            out.add("TABLE", create.toString());
            for (String setval : identitySetvals) {
                out.add("TABLE", setval);
            }
            // 列注释 / 列级授权
            for (ColRow c : cols) {
                if (c.comment != null) {
                    out.add("COMMENT", "COMMENT ON COLUMN " + qname + "." + qi(c.name) + " IS " + lit(c.comment));
                }
                if (c.attAcl != null && !c.attAcl.isBlank()) {
                    appendColumnGrants(out, qname, c.name, c.attAcl);
                }
            }
        }

        // 约束
        List<String[]> constraints = query(conn, """
                SELECT con.conname, pg_get_constraintdef(con.oid) AS def
                FROM pg_constraint con WHERE con.conrelid = CAST(? AS oid) AND con.contype IN ('p','u','f','c','x')
                ORDER BY con.contype, con.conname""",
                rs -> new String[]{rs.getString("conname"), rs.getString("def")}, rel.oid);
        for (String[] c : constraints) {
            out.add("CONSTRAINT", "ALTER TABLE " + qname + " ADD CONSTRAINT " + qi(c[0]) + " " + c[1]);
        }
        // 索引（排除约束支撑索引）
        List<String> indexes = query(conn, """
                SELECT pg_get_indexdef(i.indexrelid) AS def FROM pg_index i
                WHERE i.indrelid = CAST(? AS oid) AND NOT EXISTS (
                    SELECT 1 FROM pg_constraint con WHERE con.conindid = i.indexrelid)
                ORDER BY 1""", rs -> rs.getString("def"), rel.oid);
        for (String def : indexes) {
            out.add("INDEX", stripTrailingSemicolon(def));
        }
        // 触发器与规则
        appendTriggers(conn, rel.oid, qname, out);
        appendRules(conn, rel.oid, out);

        if (rel.comment != null) {
            out.add("COMMENT", "COMMENT ON TABLE " + qname + " IS " + lit(rel.comment));
        }
        if (rel.owner != null) {
            out.add("PRIVILEGE", "ALTER TABLE " + qname + " OWNER TO " + qi(rel.owner));
        }
        appendGrants(out, "TABLE", qname, rel.acl, false);
    }

    private record RelRow(long oid, String relkind, String persistence, String options, String tablespace,
                          boolean isPartition, String partBound, String owner, String acl, String comment) {
    }

    private record ColRow(String name, String colType, boolean notNull, String defaultExpr, String identity,
                          String generated, String comment, String attAcl) {
    }

    private record OwnedSeq(String seqSchema, String seqName, String deptype) {
    }

    private List<OwnedSeq> queryOwnedSequences(Connection conn, long relOid) {
        try {
            return query(conn, """
                    SELECT ns.nspname AS seq_schema, s.relname AS seq_name, d.deptype
                    FROM pg_depend d
                    JOIN pg_class s ON s.oid = d.objid AND s.relkind = 'S'
                    JOIN pg_namespace ns ON ns.oid = s.relnamespace
                    WHERE d.refobjid = CAST(? AS oid) AND d.classid = 'pg_class'::regclass
                      AND d.refclassid = 'pg_class'::regclass AND d.deptype IN ('a','i')""",
                    rs -> new OwnedSeq(rs.getString("seq_schema"), rs.getString("seq_name"),
                            rs.getString("deptype")), relOid);
        } catch (SQLException e) {
            // openGauss 旧版本依赖类型差异：忽略属主序列，后续按需人工补
            return List.of();
        }
    }

    // ---------- VIEW ----------

    private void captureView(Connection conn, String schema, String view, Stmts out) throws SQLException {
        boolean hasRelAcl = hasPgColumn(conn, "pg_class", "relacl");
        boolean hasRelOptions = hasPgColumn(conn, "pg_class", "reloptions");
        String sql = "SELECT c.oid, "
                + (hasRelOptions ? "array_to_string(c.reloptions, ', ')" : "NULL") + " AS options, "
                + "pg_get_userbyid(c.relowner) AS owner, "
                + (hasRelAcl ? "array_to_string(c.relacl, ',')" : "NULL") + " AS acl, "
                + "obj_description(c.oid, 'pg_class') AS comment, "
                + "pg_get_viewdef(c.oid, true) AS def "
                + "FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('v','m')";
        List<RelRow> rows = query(conn, sql, rs -> new RelRow(
                rs.getLong("oid"), "v", "p", rs.getString("options"), "", false, null,
                rs.getString("owner"), rs.getString("acl"), rs.getString("comment")), schema, view);
        if (rows.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的视图: " + schema + "." + view);
        }
        String qname = qn(schema, view);
        String def = queryOneString(conn, "SELECT pg_get_viewdef(CAST(? AS oid), true)", rows.get(0).oid);
        if (def == null) {
            throw new SQLException("无法采集视图定义: " + qname);
        }
        String options = rows.get(0).options;
        String create = "CREATE VIEW " + qname
                + (options == null || options.isBlank() ? "" : " WITH (" + options + ")")
                + " AS " + stripTrailingSemicolon(def);
        out.add("VIEW", create);
        appendTriggers(conn, rows.get(0).oid, qname, out);
        appendRules(conn, rows.get(0).oid, out);
        if (rows.get(0).comment != null) {
            out.add("COMMENT", "COMMENT ON VIEW " + qname + " IS " + lit(rows.get(0).comment));
        }
        if (rows.get(0).owner != null) {
            out.add("PRIVILEGE", "ALTER VIEW " + qname + " OWNER TO " + qi(rows.get(0).owner));
        }
        appendGrants(out, "TABLE", qname, rows.get(0).acl, false);
    }

    private void appendRules(Connection conn, long relOid, Stmts out) throws SQLException {
        List<String> rules = query(conn, """
                SELECT pg_get_ruledef(r.oid) AS def FROM pg_rewrite r
                WHERE r.ev_class = CAST(? AS oid) AND r.rulename <> '_RETURN' ORDER BY r.rulename""",
                rs -> rs.getString("def"), relOid);
        for (String rule : rules) {
            out.add("VIEW", stripTrailingSemicolon(rule));
        }
    }

    private void appendTriggers(Connection conn, long relOid, String qname, Stmts out) throws SQLException {
        boolean hasEnabled = hasPgColumn(conn, "pg_trigger", "tgenabled");
        String sql = "SELECT t.tgname, pg_get_triggerdef(t.oid) AS def, "
                + (hasEnabled ? "t.tgenabled" : "'O'") + " AS enabled, "
                + "obj_description(t.oid, 'pg_trigger') AS comment "
                + "FROM pg_trigger t WHERE t.tgrelid = CAST(? AS oid) AND NOT t.tgisinternal ORDER BY t.tgname";
        List<TriggerRow> rows = query(conn, sql, rs -> new TriggerRow(
                rs.getString("tgname"), rs.getString("def"), rs.getString("enabled"),
                rs.getString("comment")), relOid);
        for (TriggerRow t : rows) {
            out.add("TRIGGER", stripTrailingSemicolon(t.def));
            String action = switch (t.enabled == null ? "O" : t.enabled) {
                case "D" -> "DISABLE TRIGGER ";
                case "R" -> "ENABLE REPLICA TRIGGER ";
                case "A" -> "ENABLE ALWAYS TRIGGER ";
                default -> null;
            };
            if (action != null) {
                out.add("TRIGGER", "ALTER TABLE " + qname + " " + action + qi(t.name));
            }
            if (t.comment != null) {
                out.add("COMMENT", "COMMENT ON TRIGGER " + qi(t.name) + " ON " + qname + " IS " + lit(t.comment));
            }
        }
    }

    private record TriggerRow(String name, String def, String enabled, String comment) {
    }

    // ---------- INDEX / SEQUENCE / TYPE / FUNCTION ----------

    private void captureIndex(Connection conn, String schema, String index, Stmts out) throws SQLException {
        List<Long> oids = query(conn, """
                SELECT c.oid FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ? AND c.relkind = 'i'""",
                rs -> rs.getLong(1), schema, index);
        if (oids.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的索引: " + schema + "." + index);
        }
        String def = queryOneString(conn, "SELECT pg_get_indexdef(CAST(? AS oid))", oids.get(0));
        String comment = queryOneString(conn, "SELECT obj_description(CAST(? AS oid), 'pg_class')", oids.get(0));
        out.add("INDEX", stripTrailingSemicolon(def));
        if (comment != null) {
            out.add("COMMENT", "COMMENT ON INDEX " + qn(schema, index) + " IS " + lit(comment));
        }
    }

    private void captureSequence(Connection conn, String schema, String seq, String targetDef, Stmts out)
            throws SQLException {
        appendSequenceCreate(conn, schema, seq, targetDef, out);
    }

    private void appendSequenceCreate(Connection conn, String schema, String seq, String fallbackDef, Stmts out)
            throws SQLException {
        String qname = qn(schema, seq);
        String createSql = null;
        if (hasPgView(conn, "pg_sequences")) {
            List<Map<String, Object>> rows = query(conn, """
                    SELECT data_type, start_value, min_value, max_value, increment_by, cycle, cache_size
                    FROM pg_sequences WHERE schemaname = ? AND sequencename = ?""",
                    rs -> {
                        Map<String, Object> m = new java.util.LinkedHashMap<>();
                        m.put("data_type", rs.getString("data_type"));
                        m.put("start_value", rs.getObject("start_value"));
                        m.put("min_value", rs.getObject("min_value"));
                        m.put("max_value", rs.getObject("max_value"));
                        m.put("increment_by", rs.getObject("increment_by"));
                        m.put("cycle", rs.getObject("cycle"));
                        m.put("cache_size", rs.getObject("cache_size"));
                        return m;
                    }, schema, seq);
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                StringBuilder sb = new StringBuilder("CREATE SEQUENCE ").append(qname);
                if (r.get("data_type") != null) {
                    sb.append(" AS ").append(r.get("data_type"));
                }
                appendSeqOption(sb, "INCREMENT BY", r.get("increment_by"));
                appendSeqOption(sb, "MINVALUE", r.get("min_value"));
                appendSeqOption(sb, "MAXVALUE", r.get("max_value"));
                appendSeqOption(sb, "START WITH", r.get("start_value"));
                appendSeqOption(sb, "CACHE", r.get("cache_size"));
                Object cycle = r.get("cycle");
                boolean isCycle = Boolean.TRUE.equals(cycle)
                        || (cycle instanceof Number n && n.intValue() == 1)
                        || "YES".equalsIgnoreCase(String.valueOf(cycle))
                        || "t".equalsIgnoreCase(String.valueOf(cycle));
                sb.append(isCycle ? " CYCLE" : " NO CYCLE");
                createSql = sb.toString();
            }
        }
        if (createSql == null) {
            createSql = "CREATE SEQUENCE " + qname
                    + (fallbackDef == null || fallbackDef.isBlank() ? "" : " " + fallbackDef);
        }
        out.add("SEQUENCE", createSql);
        String state = sequenceStateSql(conn, schema, seq);
        if (state != null) {
            out.add("SEQUENCE", state);
        }
        String owner = queryOneString(conn, """
                SELECT pg_get_userbyid(c.relowner) FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ? AND c.relkind = 'S'""", schema, seq);
        String acl = queryOneString(conn, """
                SELECT array_to_string(c.relacl, ',') FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ? AND c.relkind = 'S'""", schema, seq);
        String comment = queryOneString(conn, """
                SELECT obj_description(c.oid, 'pg_class') FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ? AND c.relkind = 'S'""", schema, seq);
        if (owner != null) {
            out.add("PRIVILEGE", "ALTER SEQUENCE " + qname + " OWNER TO " + qi(owner));
        }
        appendGrants(out, "TABLE", qname, acl, false);
        if (comment != null) {
            out.add("COMMENT", "COMMENT ON SEQUENCE " + qname + " IS " + lit(comment));
        }
    }

    private static void appendSeqOption(StringBuilder sb, String keyword, Object value) {
        if (value != null) {
            sb.append(' ').append(keyword).append(' ').append(value);
        }
    }

    private String sequenceStateSql(Connection conn, String schema, String seq) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT last_value, is_called FROM " + qn(schema, seq));
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                long lastValue = rs.getLong(1);
                boolean isCalled = rs.getBoolean(2);
                return "SELECT setval(" + lit(qn(schema, seq)) + ", " + lastValue + ", " + isCalled + ")";
            }
        }
        return null;
    }

    private void captureType(Connection conn, String schema, String typeName, Stmts out) throws SQLException {
        List<Map<String, Object>> types = query(conn, """
                SELECT t.oid, t.typtype, t.typrelid, pg_get_userbyid(t.typowner) AS owner,
                       array_to_string(t.typacl, ',') AS acl, obj_description(t.oid, 'pg_type') AS comment
                FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ? AND t.typname = ? AND t.typtype IN ('c','e')
                  AND NOT EXISTS (SELECT 1 FROM pg_class c2 WHERE c2.reltype = t.oid AND c2.relkind <> 'c')""",
                rs -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("oid", rs.getLong("oid"));
                    m.put("typtype", rs.getString("typtype"));
                    m.put("typrelid", rs.getObject("typrelid"));
                    m.put("owner", rs.getString("owner"));
                    m.put("acl", rs.getString("acl"));
                    m.put("comment", rs.getString("comment"));
                    return m;
                }, schema, typeName);
        if (types.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的类型: " + schema + "." + typeName);
        }
        Map<String, Object> t = types.get(0);
        long oid = ((Number) t.get("oid")).longValue();
        String qname = qn(schema, typeName);
        if ("e".equals(t.get("typtype"))) {
            List<String> labels = query(conn, """
                    SELECT enumlabel FROM pg_enum WHERE enumtypid = CAST(? AS oid) """
                    + "ORDER BY enumsortorder", rs -> rs.getString(1), oid);
            List<String> quoted = new ArrayList<>();
            for (String label : labels) {
                quoted.add(lit(label));
            }
            out.add("TYPE", "CREATE TYPE " + qname + " AS ENUM (" + String.join(", ", quoted) + ")");
        } else {
            long typrelid = ((Number) t.get("typrelid")).longValue();
            List<String> attrs = query(conn, """
                    SELECT a.attname, format_type(a.atttypid, a.atttypmod) AS coltype
                    FROM pg_attribute a WHERE a.attrelid = CAST(? AS oid) AND a.attnum > 0 AND NOT a.attisdropped
                    ORDER BY a.attnum""",
                    rs -> qi(rs.getString("attname")) + " " + rs.getString("coltype"), typrelid);
            out.add("TYPE", "CREATE TYPE " + qname + " AS (" + String.join(", ", attrs) + ")");
        }
        if (t.get("owner") != null) {
            out.add("PRIVILEGE", "ALTER TYPE " + qname + " OWNER TO " + qi((String) t.get("owner")));
        }
        appendGrants(out, "TYPE", qname, (String) t.get("acl"), false);
        if (t.get("comment") != null) {
            out.add("COMMENT", "COMMENT ON TYPE " + qname + " IS " + lit((String) t.get("comment")));
        }
    }

    private void captureFunction(Connection conn, String schema, String objName, Stmts out) throws SQLException {
        String base = baseNameOfFunction(objName);
        String args = argsOfFunction(objName);
        List<Map<String, Object>> rows = query(conn, """
                SELECT p.oid, pg_get_function_identity_arguments(p.oid) AS args,
                       pg_get_functiondef(p.oid) AS def, pg_get_userbyid(p.proowner) AS owner,
                       array_to_string(p.proacl, ',') AS acl
                FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                WHERE n.nspname = ? AND p.proname = ?
                  AND pg_get_function_identity_arguments(p.oid) = ?""",
                rs -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("oid", rs.getLong("oid"));
                    m.put("args", rs.getString("args"));
                    m.put("def", rs.getString("def"));
                    m.put("owner", rs.getString("owner"));
                    m.put("acl", rs.getString("acl"));
                    return m;
                }, schema, base, args);
        if (rows.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的函数: " + schema + "." + objName);
        }
        Map<String, Object> fn = rows.get(0);
        long oid = ((Number) fn.get("oid")).longValue();
        String signature = qn(schema, base) + "(" + fn.get("args") + ")";
        out.add("FUNCTION", DdlGenerator.normalizeFunctionDef((String) fn.get("def")));
        if (fn.get("owner") != null) {
            out.add("PRIVILEGE", "ALTER FUNCTION " + signature + " OWNER TO " + qi((String) fn.get("owner")));
        }
        appendGrants(out, "FUNCTION", signature, (String) fn.get("acl"), true);
        String comment = queryOneString(conn, "SELECT obj_description(CAST(? AS oid), 'pg_proc')", oid);
        if (comment != null) {
            out.add("COMMENT", "COMMENT ON FUNCTION " + signature + " IS " + lit(comment));
        }
    }

    // ---------- TRIGGER / CONSTRAINT / PRIVILEGE / COMMENT ----------

    private void captureTrigger(Connection conn, String schema, String objName, Stmts out) throws SQLException {
        int dot = objName == null ? -1 : objName.lastIndexOf('.');
        if (dot <= 0) {
            throw new SQLException("触发器对象名缺少宿主表信息: " + objName);
        }
        String table = objName.substring(0, dot);
        String trigger = objName.substring(dot + 1);
        List<Map<String, Object>> rows = query(conn, """
                SELECT t.oid, pg_get_triggerdef(t.oid) AS def,
                       %s AS enabled, obj_description(t.oid, 'pg_trigger') AS comment
                FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ? AND t.tgname = ? AND NOT t.tgisinternal""".formatted(
                hasPgColumn(conn, "pg_trigger", "tgenabled") ? "t.tgenabled" : "'O'"),
                rs -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("oid", rs.getLong("oid"));
                    m.put("def", rs.getString("def"));
                    m.put("enabled", rs.getString("enabled"));
                    m.put("comment", rs.getString("comment"));
                    return m;
                }, schema, table, trigger);
        if (rows.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的触发器: " + schema + "." + objName);
        }
        Map<String, Object> t = rows.get(0);
        String qTable = qn(schema, table);
        out.add("TRIGGER", stripTrailingSemicolon((String) t.get("def")));
        String enabled = (String) t.get("enabled");
        String action = "D".equals(enabled) ? "DISABLE TRIGGER "
                : "R".equals(enabled) ? "ENABLE REPLICA TRIGGER "
                : "A".equals(enabled) ? "ENABLE ALWAYS TRIGGER " : null;
        if (action != null) {
            out.add("TRIGGER", "ALTER TABLE " + qTable + " " + action + qi(trigger));
        }
        if (t.get("comment") != null) {
            out.add("COMMENT", "COMMENT ON TRIGGER " + qi(trigger) + " ON " + qTable + " IS "
                    + lit((String) t.get("comment")));
        }
    }

    private void captureConstraint(Connection conn, String schema, String objName, Stmts out) throws SQLException {
        int dot = objName == null ? -1 : objName.lastIndexOf('.');
        if (dot <= 0) {
            throw new SQLException("约束对象名缺少宿主表信息: " + objName);
        }
        String table = objName.substring(0, dot);
        String constraint = objName.substring(dot + 1);
        List<String[]> rows = query(conn, """
                SELECT con.conname, pg_get_constraintdef(con.oid) AS def
                FROM pg_constraint con JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ? AND con.conname = ?""",
                rs -> new String[]{rs.getString("conname"), rs.getString("def")}, schema, table, constraint);
        if (rows.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的约束: " + schema + "." + objName);
        }
        out.add("CONSTRAINT", "ALTER TABLE " + qn(schema, table) + " ADD CONSTRAINT " + qi(rows.get(0)[0])
                + " " + rows.get(0)[1]);
    }

    private void capturePrivilege(Connection conn, String schema, String objName, Stmts out) throws SQLException {
        if (objName != null && objName.contains("(")) {
            String base = baseNameOfFunction(objName);
            String args = argsOfFunction(objName);
            List<Map<String, Object>> rows = query(conn, """
                    SELECT p.oid, pg_get_function_identity_arguments(p.oid) AS args,
                           pg_get_userbyid(p.proowner) AS owner, array_to_string(p.proacl, ',') AS acl
                    FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                    WHERE n.nspname = ? AND p.proname = ?
                      AND pg_get_function_identity_arguments(p.oid) = ?""",
                    rs -> {
                        Map<String, Object> m = new java.util.LinkedHashMap<>();
                        m.put("args", rs.getString("args"));
                        m.put("owner", rs.getString("owner"));
                        m.put("acl", rs.getString("acl"));
                        return m;
                    }, schema, base, args);
            if (rows.isEmpty()) {
                throw new SQLException("目标库中未找到待快照的函数权限对象: " + schema + "." + objName);
            }
            Map<String, Object> r = rows.get(0);
            String signature = qn(schema, base) + "(" + r.get("args") + ")";
            if (r.get("owner") != null) {
                out.add("PRIVILEGE", "ALTER FUNCTION " + signature + " OWNER TO " + qi((String) r.get("owner")));
            }
            appendGrants(out, "FUNCTION", signature, (String) r.get("acl"), true);
            return;
        }
        String table = baseName(schema, objName);
        List<Map<String, Object>> rows = query(conn, """
                SELECT pg_get_userbyid(c.relowner) AS owner, array_to_string(c.relacl, ',') AS acl
                FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ?""",
                rs -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("owner", rs.getString("owner"));
                    m.put("acl", rs.getString("acl"));
                    return m;
                }, schema, table);
        if (rows.isEmpty()) {
            throw new SQLException("目标库中未找到待快照的权限对象: " + schema + "." + table);
        }
        Map<String, Object> r = rows.get(0);
        String qname = qn(schema, table);
        if (r.get("owner") != null) {
            out.add("PRIVILEGE", "ALTER TABLE " + qname + " OWNER TO " + qi((String) r.get("owner")));
        }
        appendGrants(out, "TABLE", qname, (String) r.get("acl"), false);
    }

    private void captureComment(Connection conn, String schema, String objName, String targetDef, Stmts out)
            throws SQLException {
        if (targetDef == null || targetDef.isBlank()) {
            throw new SQLException("缺少 COMMENT 目标定义，无法生成注释恢复语句: " + schema + "." + objName);
        }
        String sql = DdlGenerator.createStatementFor("COMMENT", schema + "." + objName, targetDef);
        if (sql == null || sql.isBlank()) {
            throw new SQLException("无法生成注释恢复语句: " + schema + "." + objName);
        }
        out.add("COMMENT", sql);
    }

    // ---------- ACL / 工具方法 ----------

    private void appendGrants(Stmts out, String objectKeyword, String quotedTarget, String acl, boolean function) {
        if (acl == null || acl.isBlank()) {
            return;
        }
        Map<String, DdlGenerator.AclGrant> grants = DdlGenerator.parseAcl(acl);
        if (function && !grants.containsKey("")) {
            out.add("PRIVILEGE", "REVOKE ALL ON FUNCTION " + quotedTarget + " FROM PUBLIC");
        }
        for (Map.Entry<String, DdlGenerator.AclGrant> e : grants.entrySet()) {
            String grantee = e.getKey().isEmpty() ? "PUBLIC" : e.getKey();
            DdlGenerator.AclGrant grant = e.getValue();
            List<String> plain = new ArrayList<>();
            List<String> withOption = new ArrayList<>();
            for (String p : grant.privs) {
                String kw = DdlGenerator.privilegeKeyword(p.charAt(0));
                if (kw == null) {
                    continue;
                }
                if (grant.grantOptions.contains(p)) {
                    withOption.add(kw);
                } else {
                    plain.add(kw);
                }
            }
            if (!plain.isEmpty()) {
                out.add("PRIVILEGE", "GRANT " + String.join(", ", plain) + " ON " + objectKeyword + " "
                        + quotedTarget + " TO " + grantee);
            }
            if (!withOption.isEmpty()) {
                out.add("PRIVILEGE", "GRANT " + String.join(", ", withOption) + " ON " + objectKeyword + " "
                        + quotedTarget + " TO " + grantee + " WITH GRANT OPTION");
            }
        }
    }

    private void appendColumnGrants(Stmts out, String quotedTable, String column, String acl) {
        Map<String, DdlGenerator.AclGrant> grants = DdlGenerator.parseAcl(acl);
        for (Map.Entry<String, DdlGenerator.AclGrant> e : grants.entrySet()) {
            String grantee = e.getKey().isEmpty() ? "PUBLIC" : e.getKey();
            DdlGenerator.AclGrant grant = e.getValue();
            List<String> plain = new ArrayList<>();
            List<String> withOption = new ArrayList<>();
            for (String p : grant.privs) {
                String kw = DdlGenerator.privilegeKeyword(p.charAt(0));
                if (kw == null) {
                    continue;
                }
                String item = kw + " (" + qi(column) + ")";
                if (grant.grantOptions.contains(p)) {
                    withOption.add(item);
                } else {
                    plain.add(item);
                }
            }
            if (!plain.isEmpty()) {
                out.add("PRIVILEGE", "GRANT " + String.join(", ", plain) + " ON TABLE " + quotedTable
                        + " TO " + grantee);
            }
            if (!withOption.isEmpty()) {
                out.add("PRIVILEGE", "GRANT " + String.join(", ", withOption) + " ON TABLE " + quotedTable
                        + " TO " + grantee + " WITH GRANT OPTION");
            }
        }
    }

    private static String baseName(String schema, String objName) {
        if (schema != null && objName != null && objName.startsWith(schema + ".")) {
            return objName.substring(schema.length() + 1);
        }
        return objName;
    }

    private static String baseNameOfFunction(String objName) {
        int idx = objName == null ? -1 : objName.indexOf('(');
        return idx >= 0 ? objName.substring(0, idx) : objName;
    }

    private static String argsOfFunction(String objName) {
        int open = objName == null ? -1 : objName.indexOf('(');
        int close = objName == null ? -1 : objName.lastIndexOf(')');
        return open >= 0 && close > open ? objName.substring(open + 1, close) : "";
    }

    private static String stripTrailingSemicolon(String sql) {
        if (sql == null) {
            return "";
        }
        String s = sql.strip();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        return s;
    }

    private static String qi(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    private static String qn(String schema, String name) {
        return schema == null || schema.isBlank() ? qi(name) : qi(schema) + "." + qi(name);
    }

    private static String lit(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private boolean hasPgColumn(Connection conn, String table, String column) throws SQLException {
        Integer n = queryOneInt(conn, """
                SELECT COUNT(*) FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'pg_catalog' AND c.relname = ? AND a.attname = ? AND NOT a.attisdropped""",
                table, column);
        return n != null && n > 0;
    }

    private boolean hasPgView(Connection conn, String name) {
        try {
            Integer n = queryOneInt(conn, """
                    SELECT COUNT(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                    WHERE n.nspname = 'pg_catalog' AND c.relname = ?""", name);
            return n != null && n > 0;
        } catch (SQLException e) {
            return false;
        }
    }

    private Integer queryOneInt(Connection conn, String sql, Object... params) throws SQLException {
        List<Integer> rows = query(conn, sql, rs -> rs.getInt(1), params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String queryOneString(Connection conn, String sql, Object... params) throws SQLException {
        List<String> rows = query(conn, sql, rs -> rs.getString(1), params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @FunctionalInterface
    private interface RowHandler<T> {
        T map(ResultSet rs) throws SQLException;
    }

    private <T> List<T> query(Connection conn, String sql, RowHandler<T> handler, Object... params)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                List<T> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(handler.map(rs));
                }
                return rows;
            }
        }
    }

    private static final class Stmts {
        private final List<SnapshotStatement> list = new ArrayList<>();
        private int seq;

        private void add(String stage, String sql) {
            if (sql != null && !sql.isBlank()) {
                list.add(new SnapshotStatement(stage, ++seq, sql));
            }
        }
    }
}
