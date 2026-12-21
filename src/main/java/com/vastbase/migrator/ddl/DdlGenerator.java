package com.vastbase.migrator.ddl;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 差异清单 → 补建 DDL（技术方案 §5.2，AC-301）。
 * 批次：batch 0 = DEF_MISMATCH 对象 DROP（依赖倒序，禁用 CASCADE）；
 * batch 1 类型 → 2 序列 → 3 表 → 4 索引 → 5 约束 → 6 视图 → 7 函数 → 8 触发器 → 9 权限。
 * EXTRA_IN_TARGET 不生成任何 DDL（目标库多余对象仅人工处理）。
 */
@Component
public class DdlGenerator {

    /** CREATE 批次：维度 → batch_no */
    private static final Map<String, Integer> CREATE_BATCH = Map.of(
            "TYPE", 1, "SEQUENCE", 2, "TABLE", 3, "INDEX", 4, "CONSTRAINT", 5,
            "VIEW", 6, "FUNCTION", 7, "TRIGGER", 8, "PRIVILEGE", 9, "COMMENT", 10);

    /** DROP 批次内维度顺序：被依赖对象后删（触发器→函数→视图→约束→索引→权限/注释→表→序列→类型） */
    private static final Map<String, Integer> DROP_ORDER = Map.of(
            "TRIGGER", 10, "FUNCTION", 20, "VIEW", 30, "CONSTRAINT", 40, "INDEX", 50,
            "PRIVILEGE", 55, "COMMENT", 56, "TABLE", 60, "SEQUENCE", 70, "TYPE", 80);

    private static final String CYCLE_REMARK = "函数存在循环依赖，按名称排序生成，执行前请人工确认依赖关系";

    /** 需要加双引号才能安全引用的关键字（小写普通标识符保持原样，兼容已有脚本与测试） */
    private static final Set<String> RESERVED_WORDS = Set.of(
            "ALL", "AND", "ANY", "AS", "ASC", "BETWEEN", "BY", "CASE", "CAST", "CHECK", "COLUMN",
            "CONSTRAINT", "CREATE", "CROSS", "CURRENT_DATE", "CURRENT_TIME", "CURRENT_TIMESTAMP",
            "CURRENT_USER", "DEFAULT", "DELETE", "DESC", "DISTINCT", "DROP", "ELSE", "END", "EXCEPT",
            "EXISTS", "FALSE", "FETCH", "FOR", "FOREIGN", "FROM", "FULL", "GRANT", "GROUP", "HAVING",
            "IN", "INDEX", "INNER", "INSERT", "INTERSECT", "INTO", "IS", "JOIN", "KEY", "LEFT", "LIKE",
            "LIMIT", "NATURAL", "NOT", "NULL", "OFFSET", "ON", "OR", "ORDER", "OUTER", "PRIMARY",
            "REFERENCES", "RIGHT", "SELECT", "SET", "TABLE", "THEN", "TO", "TRUE", "UNION", "UNIQUE",
            "UPDATE", "USER", "USING", "VALUES", "VIEW", "WHEN", "WHERE", "WITH");

    public List<DdlItem> generate(long compareTaskId, List<DiffRow> diffs,
                                  Map<String, Long> sequenceLastValues,
                                  Map<String, List<String>> functionDeps,
                                  Map<String, List<String>> tableDeps) {
        return generate(compareTaskId, diffs, sequenceLastValues, functionDeps, tableDeps,
                Map.of(), Map.of(), Map.of());
    }

    /**
     * 生成补建 DDL。viewDeps 为目标库视图依赖（viewKey → 被引用对象 key），
     * targetViews 为目标库视图定义；用于在 DROP TABLE 等操作前先删除依赖视图、随后自动重建。
     * packageDdls 为源库 Vastbase 包定义（包内函数/过程需整体重建）。
     */
    public List<DdlItem> generate(long compareTaskId, List<DiffRow> diffs,
                                  Map<String, Long> sequenceLastValues,
                                  Map<String, List<String>> functionDeps,
                                  Map<String, List<String>> tableDeps,
                                  Map<String, List<String>> viewDeps,
                                  Map<String, DdlFileService.DependentView> targetViews,
                                  Map<String, String> packageDdls) {
        List<DdlItem> items = new ArrayList<>();

        // batch 0: DEF_MISMATCH 的 DROP，按跨维度反依赖顺序；表内按外键依赖倒序（依赖者先删）
        Map<String, List<DiffRow>> dropsByDimension = new LinkedHashMap<>();
        Set<String> defMismatchKeys = new LinkedHashSet<>();
        Map<String, DiffRow> diffByKey = new LinkedHashMap<>();
        for (DiffRow d : diffs) {
            diffByKey.putIfAbsent(d.objKey(), d);
            if ("DEF_MISMATCH".equals(d.diffType())) {
                // 包内函数/过程不能单独 DROP FUNCTION，统一由包整体 CREATE OR REPLACE 覆盖
                if ("FUNCTION".equals(d.dimension()) && packageKeyOfFunction(d.sourceDef()) != null) {
                    continue;
                }
                dropsByDimension.computeIfAbsent(d.dimension(), k -> new ArrayList<>()).add(d);
                defMismatchKeys.add(d.objKey());
            }
        }

        // 依赖待删对象的视图（含目标库多余/未差异视图）：必须先 DROP，待对象重建后再 CREATE
        Set<String> dependentViewKeys = findDependentViews(defMismatchKeys, viewDeps, targetViews);
        Map<String, DiffRow> defMismatchViewRows = new LinkedHashMap<>();
        for (DiffRow d : dropsByDimension.getOrDefault("VIEW", List.of())) {
            defMismatchViewRows.put(d.objKey(), d);
        }
        Set<String> viewsToDrop = new LinkedHashSet<>(defMismatchViewRows.keySet());
        viewsToDrop.addAll(dependentViewKeys);
        List<String> orderedViewDrops = orderViewsForDrop(viewsToDrop, viewDeps);

        List<String> dropDimensions = new ArrayList<>(dropsByDimension.keySet());
        if (!viewsToDrop.isEmpty() && !dropDimensions.contains("VIEW")) {
            dropDimensions.add("VIEW");
        }
        dropDimensions.sort(java.util.Comparator.comparingInt(dim -> DROP_ORDER.getOrDefault(dim, 50)));
        for (String dimension : dropDimensions) {
            if ("VIEW".equals(dimension)) {
                for (String key : orderedViewDrops) {
                    DiffRow row = defMismatchViewRows.get(key);
                    if (row != null) {
                        String sql = dropStatement(row);
                        if (sql != null && !sql.isBlank()) {
                            items.add(new DdlItem(compareTaskId, row.id(), 0, "DROP", row.dimension(), key, sql, null));
                        }
                    } else {
                        DdlFileService.DependentView tv = targetViews.get(key);
                        String relkind = tv == null || tv.relkind() == null ? "v" : tv.relkind();
                        String sql = ("m".equals(relkind) ? "DROP MATERIALIZED VIEW " : "DROP VIEW ")
                                + quoteQualifiedName(key);
                        DiffRow diff = diffByKey.get(key);
                        items.add(new DdlItem(compareTaskId, diff == null ? null : diff.id(), 0, "DROP", "VIEW",
                                key, sql, "依赖清理：重建前先删除目标库依赖视图"));
                    }
                }
                continue;
            }
            List<DiffRow> rows = dropsByDimension.get(dimension);
            if ("TABLE".equals(dimension)) {
                rows = reverseDependencyOrder(rows, tableDeps);
            }
            for (DiffRow d : rows) {
                String sql = dropStatement(d);
                if (sql != null && !sql.isBlank()) {
                    items.add(new DdlItem(compareTaskId, d.id(), 0, "DROP", d.dimension(), d.objKey(), sql, null));
                }
            }
        }

        // CREATE 批次（batch 1~10）：函数维度拓扑排序
        Map<String, List<DiffRow>> byDimension = new LinkedHashMap<>();
        for (DiffRow d : diffs) {
            if (!"MISSING_IN_TARGET".equals(d.diffType()) && !"DEF_MISMATCH".equals(d.diffType())) {
                continue; // EXTRA_IN_TARGET 无 DDL
            }
            byDimension.computeIfAbsent(d.dimension(), k -> new ArrayList<>()).add(d);
        }
        if (!dependentViewKeys.isEmpty()) {
            byDimension.computeIfAbsent("VIEW", k -> new ArrayList<>());
        }
        List<String> orderedDimensions = byDimension.keySet().stream()
                .sorted(java.util.Comparator.comparingInt(d -> CREATE_BATCH.get(d)))
                .toList();

        for (String dimension : orderedDimensions) {
            int batch = CREATE_BATCH.get(dimension);
            List<DiffRow> rows = byDimension.get(dimension);
            if ("SEQUENCE".equals(dimension)) {
                items.addAll(sequenceItems(compareTaskId, rows, sequenceLastValues));
            } else if ("FUNCTION".equals(dimension)) {
                items.addAll(functionItems(compareTaskId, rows, functionDeps, packageDdls));
            } else if ("VIEW".equals(dimension)) {
                items.addAll(viewCreateItems(compareTaskId, rows, dependentViewKeys, targetViews, viewDeps, diffByKey));
            } else {
                for (DiffRow d : rows) {
                    String sql = createStatement(d);
                    if (sql == null || sql.isBlank() || sql.stripLeading().startsWith("--")) {
                        items.add(manualItem(compareTaskId, d, batch, d.objKey(),
                                "无法自动生成该对象的补建语句，请人工处理"));
                    } else {
                        items.add(new DdlItem(compareTaskId, d.id(), batch, "CREATE", d.dimension(), d.objKey(),
                                sql, null));
                    }
                }
            }
        }
        return items;
    }

    /** 找出（递归）依赖待删对象的目标库视图 */
    private Set<String> findDependentViews(Set<String> droppedKeys, Map<String, List<String>> viewDeps,
                                           Map<String, DdlFileService.DependentView> targetViews) {
        if (droppedKeys.isEmpty() || viewDeps == null || viewDeps.isEmpty()) {
            return new LinkedHashSet<>();
        }
        Map<String, Set<String>> dependents = new LinkedHashMap<>();
        viewDeps.forEach((view, refs) -> {
            if (refs == null) {
                return;
            }
            for (String ref : refs) {
                dependents.computeIfAbsent(ref, k -> new LinkedHashSet<>()).add(view);
            }
        });
        Set<String> affected = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>(droppedKeys);
        Set<String> expanded = new HashSet<>();
        while (!queue.isEmpty()) {
            String key = queue.poll();
            if (!expanded.add(key)) {
                continue;
            }
            for (String view : dependents.getOrDefault(key, Set.of())) {
                if (affected.add(view)) {
                    queue.add(view);
                }
            }
        }
        if (targetViews != null) {
            affected.retainAll(targetViews.keySet());
            // 没有完整定义的目标视图不允许自动删除，避免无法重建导致结构丢失
            affected.removeIf(v -> {
                DdlFileService.DependentView tv = targetViews.get(v);
                return tv == null || tv.definition() == null || tv.definition().isBlank();
            });
        } else {
            affected.clear();
        }
        return affected;
    }

    /** 删除顺序：依赖者先删（A 引用 B → A 先于 B） */
    private List<String> orderViewsForDrop(Set<String> views, Map<String, List<String>> viewDeps) {
        List<String> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        List<String> sorted = views.stream().sorted().toList();
        for (String v : sorted) {
            dropVisit(v, views, viewDeps, visited, ordered);
        }
        return ordered;
    }

    private void dropVisit(String v, Set<String> scope, Map<String, List<String>> viewDeps,
                           Set<String> visited, List<String> out) {
        if (!scope.contains(v) || !visited.add(v)) {
            return;
        }
        out.add(v);
        List<String> deps = new ArrayList<>(viewDeps.getOrDefault(v, List.of()));
        deps.sort(java.util.Comparator.naturalOrder());
        for (String dep : deps) {
            if (scope.contains(dep) && !dep.equals(v)) {
                dropVisit(dep, scope, viewDeps, visited, out);
            }
        }
    }

    /** 创建顺序：被依赖者先建（A 引用 B → B 先于 A） */
    private List<String> orderViewsForCreate(Collection<String> views, Map<String, List<String>> viewDeps) {
        List<String> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Set<String> scope = new LinkedHashSet<>(views);
        List<String> sorted = scope.stream().sorted().toList();
        for (String v : sorted) {
            createVisit(v, scope, viewDeps, visited, ordered);
        }
        return ordered;
    }

    private void createVisit(String v, Set<String> scope, Map<String, List<String>> viewDeps,
                             Set<String> visited, List<String> out) {
        if (!scope.contains(v) || !visited.add(v)) {
            return;
        }
        List<String> deps = new ArrayList<>(viewDeps.getOrDefault(v, List.of()));
        deps.sort(java.util.Comparator.naturalOrder());
        for (String dep : deps) {
            if (scope.contains(dep) && !dep.equals(v)) {
                createVisit(dep, scope, viewDeps, visited, out);
            }
        }
        out.add(v);
    }

    /** VIEW 批次：来源差异视图 + 为删除依赖而临时删除的目标库视图（自动重建） */
    private List<DdlItem> viewCreateItems(long compareTaskId, List<DiffRow> rows,
                                          Set<String> dependentViewKeys,
                                          Map<String, DdlFileService.DependentView> targetViews,
                                          Map<String, List<String>> viewDeps,
                                          Map<String, DiffRow> diffByKey) {
        Map<String, DiffRow> rowByKey = new LinkedHashMap<>();
        for (DiffRow d : rows) {
            rowByKey.put(d.objKey(), d);
        }
        Set<String> createKeys = new LinkedHashSet<>(rowByKey.keySet());
        createKeys.addAll(dependentViewKeys);
        List<DdlItem> items = new ArrayList<>();
        for (String key : orderViewsForCreate(createKeys, viewDeps)) {
            DiffRow d = rowByKey.get(key);
            if (d != null) {
                String sql = createStatement(d);
                if (sql != null && !sql.isBlank()) {
                    items.add(new DdlItem(compareTaskId, d.id(), 6, "CREATE", "VIEW", key, sql, null));
                }
                continue;
            }
            DdlFileService.DependentView tv = targetViews.get(key);
            if (tv == null || tv.definition() == null || tv.definition().isBlank()) {
                continue;
            }
            String def = tv.definition().strip();
            while (def.endsWith(";")) {
                def = def.substring(0, def.length() - 1).strip();
            }
            String prefix = ("m".equals(tv.relkind()) ? "CREATE MATERIALIZED VIEW " : "CREATE VIEW ")
                    + quoteQualifiedName(key) + " AS ";
            DiffRow diff = diffByKey.get(key);
            items.add(new DdlItem(compareTaskId, diff == null ? null : diff.id(), 6, "CREATE", "VIEW", key,
                    prefix + def, "依赖重建：目标库原有视图"));
        }
        return items;
    }

    // ---------- 语句生成（openGauss 口径，细节留联调验证） ----------

    static String dropStatement(DiffRow d) {
        String key = d.objKey();
        return switch (d.dimension()) {
            case "TABLE" -> "DROP TABLE " + quoteQualifiedName(key);
            case "VIEW" -> "DROP VIEW " + quoteQualifiedName(key);
            case "FUNCTION" -> "DROP FUNCTION " + quoteFunctionKey(key);
            case "TRIGGER" -> triggerDropStatement(d);
            case "CONSTRAINT" -> {
                String table = constraintTable(d.sourceDef());
                yield "ALTER TABLE " + qualify(d.objSchema(), table)
                        + " DROP CONSTRAINT " + quoteIdentIfNeeded(constraintName(d));
            }
            case "SEQUENCE" -> "DROP SEQUENCE " + quoteQualifiedName(key);
            case "TYPE" -> "DROP TYPE " + quoteQualifiedName(key);
            case "INDEX" -> "DROP INDEX " + quoteQualifiedName(indexIdentifier(d));
            case "COMMENT" -> commentStatement(d, d.sourceDef(), true);
            case "PRIVILEGE" -> privilegeRevokeStatements(d);
            default -> "-- DROP " + d.dimension() + " " + key;
        };
    }

    /** 语句生成（恢复场景复用入口） */
    public static String createStatementFor(String dimension, String objKey, String def) {
        int dot = objKey.indexOf('.');
        DiffRow row = new DiffRow(0, dimension,
                dot > 0 ? objKey.substring(0, dot) : null,
                dot > 0 ? objKey.substring(dot + 1) : objKey, "RESTORE", def);
        return createStatement(row);
    }

    static String createStatement(DiffRow d) {
        String key = d.objKey();
        String def = d.sourceDef() == null ? "" : d.sourceDef();
        return switch (d.dimension()) {
            case "TABLE" -> "CREATE TABLE " + quoteQualifiedName(key) + " (" + def + ")";
            case "VIEW" -> "CREATE VIEW " + quoteQualifiedName(key) + " AS " + def;
            case "INDEX" -> def; // pg_get_indexdef 已是完整 CREATE INDEX
            case "FUNCTION" -> normalizeFunctionDef(def); // pg_get_functiondef 已是完整语句
            case "TRIGGER" -> def; // pg_get_triggerdef 已是完整语句
            case "CONSTRAINT" -> {
                String table = constraintTable(def);
                String constraintDef = def.substring(table.length()).strip();
                yield "ALTER TABLE " + qualify(d.objSchema(), table)
                        + " ADD CONSTRAINT " + quoteIdentIfNeeded(constraintName(d)) + " " + constraintDef;
            }
            case "TYPE" -> def.startsWith("enum")
                    ? "CREATE TYPE " + quoteQualifiedName(key) + " AS " + def.substring("enum ".length())
                    : "CREATE TYPE " + quoteQualifiedName(key) + " AS (" + def + ")";
            case "SEQUENCE" -> "CREATE SEQUENCE " + quoteQualifiedName(key) + " " + def;
            case "PRIVILEGE" -> privilegeGrantStatements(d, def);
            case "COMMENT" -> commentStatement(d, def, false);
            default -> "-- " + d.dimension() + " " + key;
        };
    }

    private List<DdlItem> sequenceItems(long compareTaskId, List<DiffRow> rows,
                                        Map<String, Long> lastValues) {
        List<DdlItem> items = new ArrayList<>();
        for (DiffRow d : rows) {
            items.add(new DdlItem(compareTaskId, d.id(), 2, "CREATE", d.dimension(), d.objKey(),
                    createStatement(d), null));
            Long lastValue = lastValues.get(d.objKey());
            if (lastValue != null) {
                items.add(new DdlItem(compareTaskId, d.id(), 2, "CREATE", d.dimension(), d.objKey(),
                        "SELECT setval('" + quoteQualifiedName(d.objKey()).replace("'", "''") + "', " + lastValue + ")", null));
            }
        }
        return items;
    }

    /** 函数拓扑排序：被依赖者先 CREATE；循环依赖降级为名称排序并写备注 */
    private List<DdlItem> functionItems(long compareTaskId, List<DiffRow> rows,
                                        Map<String, List<String>> deps,
                                        Map<String, String> packageDdls) {
        Map<String, DiffRow> byKey = new LinkedHashMap<>();
        rows.forEach(d -> byKey.put(d.objKey(), d));

        boolean hasCycle = hasCycle(rows, deps);
        List<DiffRow> ordered = hasCycle
                ? rows.stream().sorted(java.util.Comparator.comparing(DiffRow::objKey)).toList()
                : topologicalOrder(rows, deps);

        List<DdlItem> items = new ArrayList<>();
        String remark = hasCycle ? CYCLE_REMARK : null;
        Set<String> emittedPackages = new HashSet<>();
        for (DiffRow d : ordered) {
            // Vastbase 包内函数/过程无法用 CREATE FUNCTION 单独创建，按包整体生成一次
            String packageKey = packageKeyOfFunction(d.sourceDef());
            if (packageKey != null) {
                if (packageDdls != null && packageDdls.containsKey(packageKey)) {
                    if (emittedPackages.add(packageKey)) {
                        items.add(new DdlItem(compareTaskId, d.id(), 7, "CREATE", d.dimension(), packageKey,
                                packageDdls.get(packageKey), "包对象：按包整体重建"));
                    }
                } else if (emittedPackages.add(packageKey)) {
                    items.add(manualItem(compareTaskId, d, 7, packageKey,
                            "检测到 Vastbase 包内函数/过程（" + packageKey + "），无法单独创建，且未从 gs_package 获取到包定义，请人工迁移该包"));
                }
                continue;
            }
            String sql = createStatement(d);
            if (sql == null || sql.isBlank() || sql.stripLeading().startsWith("--")) {
                items.add(manualItem(compareTaskId, d, 7, d.objKey(), "无法自动生成该函数/过程的补建语句，请人工处理"));
            } else {
                items.add(new DdlItem(compareTaskId, d.id(), 7, "CREATE", d.dimension(), d.objKey(), sql, remark));
            }
        }
        return items;
    }

    /** 需人工处理的条目：生成阶段即标记为 MANUAL，执行器自动跳过并展示明确指导 */
    private static DdlItem manualItem(long compareTaskId, DiffRow d, int batch, String objKey, String guidance) {
        return new DdlItem(compareTaskId, d.id(), batch, "MANUAL", d.dimension(), objKey,
                "-- [需人工处理] " + guidance + "\n-- 对象：" + objKey,
                guidance);
    }

    /** 从 pg_get_functiondef 文本解析包内成员所属包 key（schema.package）；非包成员返回 null */
    static String packageKeyOfFunction(String rawDef) {
        String def = normalizeFunctionDef(rawDef);
        if (def == null || !def.contains("PACKAGE")) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?is)CREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:FUNCTION|PROCEDURE)\\s+([^\\s(]+)\\.([^\\s(]+)\\.[^\\s(]+\\s*\\(")
                .matcher(def);
        return m.find() ? m.group(1) + "." + m.group(2) : null;
    }

    private boolean hasCycle(List<DiffRow> rows, Map<String, List<String>> deps) {
        Set<String> keys = new HashSet<>();
        rows.forEach(d -> keys.add(d.objKey()));
        for (DiffRow d : rows) {
            if (reachable(d.objKey(), d.objKey(), deps, keys, new HashSet<>())) {
                return true;
            }
        }
        return false;
    }

    private boolean reachable(String from, String target, Map<String, List<String>> deps,
                              Set<String> keys, Set<String> visited) {
        for (String dep : deps.getOrDefault(from, List.of())) {
            if (dep.equals(target) && keys.contains(dep)) {
                return true;
            }
            if (visited.add(dep) && reachable(dep, target, deps, keys, visited)) {
                return true;
            }
        }
        return false;
    }

    /** 拓扑排序：依赖（被调用者）在前；未知依赖忽略 */
    private List<DiffRow> topologicalOrder(List<DiffRow> rows, Map<String, List<String>> deps) {
        Map<String, DiffRow> byKey = new LinkedHashMap<>();
        rows.forEach(d -> byKey.put(d.objKey(), d));
        Map<String, Integer> inDegree = new LinkedHashMap<>();
        rows.forEach(d -> inDegree.put(d.objKey(), 0));
        for (DiffRow d : rows) {
            for (String dep : deps.getOrDefault(d.objKey(), List.of())) {
                if (byKey.containsKey(dep)) {
                    inDegree.merge(d.objKey(), 1, Integer::sum);
                }
            }
        }
        Deque<DiffRow> ready = new ArrayDeque<>();
        rows.stream()
                .filter(d -> inDegree.get(d.objKey()) == 0)
                .sorted(java.util.Comparator.comparing(DiffRow::objKey))
                .forEach(ready::add);

        List<DiffRow> ordered = new ArrayList<>();
        while (!ready.isEmpty()) {
            DiffRow cur = ready.poll();
            ordered.add(cur);
            for (DiffRow d : rows) {
                if (deps.getOrDefault(d.objKey(), List.of()).contains(cur.objKey())
                        && inDegree.merge(d.objKey(), -1, Integer::sum) == 0) {
                    ready.add(byKey.get(d.objKey()));
                }
            }
        }
        if (ordered.size() < rows.size()) {
            // 拓扑覆盖失败（含环），剩余按名称排序兜底
            Set<String> done = new HashSet<>();
            ordered.forEach(d -> done.add(d.objKey()));
            rows.stream().filter(d -> !done.contains(d.objKey()))
                    .sorted(java.util.Comparator.comparing(DiffRow::objKey))
                    .forEach(ordered::add);
        }
        return ordered;
    }

    /** 表 DROP 依赖倒序：依赖者（引用别人的表）先 DROP */
    private List<DiffRow> reverseDependencyOrder(List<DiffRow> tables,
                                                 Map<String, List<String>> tableDeps) {
        List<DiffRow> ordered = new ArrayList<>();
        Set<String> placed = new HashSet<>();
        // 逐轮放置当前不被其他未放置表引用的表：A 依赖 B → A 先 DROP（先删依赖者解除引用）
        int guard = 0;
        while (ordered.size() < tables.size() && guard++ <= tables.size()) {
            for (DiffRow d : tables) {
                String key = d.objKey();
                if (placed.contains(key)) {
                    continue;
                }
                boolean dependedOnByPending = tables.stream()
                        .anyMatch(t -> !placed.contains(t.objKey())
                                && !t.objKey().equals(key)
                                && tableDeps.getOrDefault(t.objKey(), List.of()).contains(key));
                if (!dependedOnByPending) {
                    ordered.add(d);
                    placed.add(key);
                }
            }
        }
        tables.stream().filter(d -> !placed.contains(d.objKey())).forEach(ordered::add);
        return ordered;
    }

    /** obj_name 现为 "表名.约束名"，取末段为约束名；兼容旧的无表名前缀格式 */
    private static String constraintName(DiffRow d) {
        String name = d.objName();
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    /** obj_name 现为 "表名.触发器名"；兼容旧格式时尝试从 pg_get_triggerdef 文本中提取 ON 后的表名 */
    private static String triggerDropStatement(DiffRow d) {
        String schema = nullSafeSchema(d.objSchema());
        String objName = d.objName() == null ? "" : d.objName();
        String trigger = objName;
        String table = null;
        int dot = objName.lastIndexOf('.');
        if (dot > 0) {
            table = objName.substring(0, dot);
            trigger = objName.substring(dot + 1);
        } else if (d.sourceDef() != null) {
            int on = d.sourceDef().indexOf(" ON ");
            if (on >= 0) {
                String rest = d.sourceDef().substring(on + 4).trim();
                int space = rest.indexOf(' ');
                table = space > 0 ? rest.substring(0, space) : rest;
            }
        }
        if (table == null || table.isBlank()) {
            table = schema;
        } else if (!table.contains(".")) {
            table = schema + "." + table;
        }
        return "DROP TRIGGER " + quoteIdentIfNeeded(trigger) + " ON " + quoteQualifiedName(table);
    }

    private static String indexIdentifier(DiffRow d) {
        String schemaPrefix = d.objSchema() == null ? "" : d.objSchema() + ".";
        String name = d.objName();
        if (!schemaPrefix.isEmpty() && name != null && name.startsWith(schemaPrefix)) {
            name = name.substring(schemaPrefix.length());
        }
        return schemaPrefix + name;
    }

    private static String qualify(String schema, String name) {
        return schema == null || schema.isBlank()
                ? quoteQualifiedName(name)
                : quoteQualifiedName(schema) + "." + quoteQualifiedName(name);
    }

    /** 简单小写标识符保持原样；大写、特殊字符或保留字加双引号，避免生成 SQL 语法/大小写问题 */
    static String quoteIdentIfNeeded(String ident) {
        if (ident == null) {
            return "";
        }
        String trimmed = ident.strip();
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
            return trimmed;
        }
        if (trimmed.matches("[a-z_][a-z0-9_]*") && !RESERVED_WORDS.contains(trimmed.toUpperCase(java.util.Locale.ROOT))) {
            return trimmed;
        }
        return "\"" + trimmed.replace("\"", "\"\"") + "\"";
    }

    static String quoteQualifiedName(String key) {
        if (key == null || key.isBlank()) {
            return "";
        }
        String[] parts = key.strip().split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(quoteIdentIfNeeded(parts[i]));
        }
        return sb.toString();
    }

    /** schema.func(args) → 只引用 schema 和函数名，参数签名保持目录原始输出 */
    static String quoteFunctionKey(String key) {
        if (key == null) {
            return "";
        }
        int paren = key.indexOf('(');
        String name = paren >= 0 ? key.substring(0, paren) : key;
        String args = paren >= 0 ? key.substring(paren) : "";
        return quoteQualifiedName(name) + args;
    }

    /** COMMENT 定义格式为 "<类型码>:<注释文本>"，兼容旧数据的无前缀格式 */
    private static String commentStatement(DiffRow d, String rawDef, boolean clear) {
        String def = rawDef == null ? "" : rawDef;
        String kind = null;
        int colon = def.indexOf(':');
        if (colon > 0 && isCommentKind(def.substring(0, colon))) {
            kind = def.substring(0, colon);
            def = def.substring(colon + 1);
        }
        if (kind == null) {
            kind = d.objName() != null && d.objName().contains(".") ? "COLUMN" : "TABLE";
        }
        String target = qualify(d.objSchema(), d.objName());
        return "COMMENT ON " + commentKeyword(kind) + " " + target + " IS "
                + (clear ? "NULL" : "'" + def.replace("'", "''") + "'");
    }

    private static boolean isCommentKind(String prefix) {
        return prefix.equals("COLUMN") || prefix.equals("r") || prefix.equals("p") || prefix.equals("v")
                || prefix.equals("m") || prefix.equals("S") || prefix.equals("i") || prefix.equals("f");
    }

    private static String commentKeyword(String kind) {
        return switch (kind) {
            case "COLUMN" -> "COLUMN";
            case "r", "p" -> "TABLE";
            case "v" -> "VIEW";
            case "m" -> "MATERIALIZED VIEW";
            case "S" -> "SEQUENCE";
            case "i" -> "INDEX";
            case "f" -> "FOREIGN TABLE";
            default -> "TABLE";
        };
    }

    private static String privilegeTarget(DiffRow d) {
        if (d.objName() != null && d.objName().contains("(")) {
            String path = (d.objSchema() == null || d.objSchema().isBlank() ? "" : quoteQualifiedName(d.objSchema()) + ".")
                    + quoteFunctionKey(d.objName());
            return "FUNCTION " + path;
        }
        return "TABLE " + qualify(d.objSchema(), d.objName());
    }

    /** 从 source ACL 生成补齐授权的 GRANT 语句（DEF_MISMATCH 时按幂等重授处理） */
    private static String privilegeGrantStatements(DiffRow d, String acl) {
        if (acl == null || acl.isBlank()) {
            return null;
        }
        Map<String, AclGrant> grants = parseAcl(acl);
        String target = privilegeTarget(d);
        boolean function = d.objName() != null && d.objName().contains("(");
        List<String> statements = new ArrayList<>();
        if (function && !grants.containsKey("")) {
            // 函数默认对 PUBLIC 授予 EXECUTE，源库显式 ACL 未包含 PUBLIC 时需先撤销默认权限
            statements.add("REVOKE ALL ON " + target + " FROM PUBLIC");
        }
        for (Map.Entry<String, AclGrant> e : grants.entrySet()) {
            String grantee = e.getKey().isEmpty() ? "PUBLIC" : e.getKey();
            AclGrant grant = e.getValue();
            List<String> plain = new ArrayList<>();
            List<String> withOption = new ArrayList<>();
            for (String p : grant.privs) {
                String keyword = privilegeKeyword(p.charAt(0));
                if (keyword == null) {
                    continue;
                }
                if (grant.grantOptions.contains(p)) {
                    withOption.add(keyword);
                } else {
                    plain.add(keyword);
                }
            }
            if (!plain.isEmpty()) {
                statements.add("GRANT " + String.join(", ", plain) + " ON " + target + " TO " + grantee);
            }
            if (!withOption.isEmpty()) {
                statements.add("GRANT " + String.join(", ", withOption) + " ON " + target + " TO " + grantee
                        + " WITH GRANT OPTION");
            }
        }
        return statements.isEmpty() ? null : String.join(";\n", statements);
    }

    /** 按 source/target ACL 差异生成撤销多余权限的 REVOKE 语句（DEF_MISMATCH 的 DROP 阶段） */
    private static String privilegeRevokeStatements(DiffRow d) {
        if (d.targetDef() == null || d.targetDef().isBlank()) {
            return null;
        }
        Map<String, AclGrant> source = parseAcl(d.sourceDef());
        Map<String, AclGrant> target = parseAcl(d.targetDef());
        if (target.isEmpty()) {
            return null;
        }
        String targetObj = privilegeTarget(d);
        List<String> statements = new ArrayList<>();
        for (Map.Entry<String, AclGrant> e : target.entrySet()) {
            String granteeKey = e.getKey();
            String grantee = granteeKey.isEmpty() ? "PUBLIC" : granteeKey;
            AclGrant t = e.getValue();
            AclGrant s = source.get(granteeKey);
            Set<String> sourcePrivs = s == null ? Set.of() : s.privs;
            Set<String> sourceOptions = s == null ? Set.of() : s.grantOptions;
            List<String> extra = new ArrayList<>();
            List<String> optionRevoke = new ArrayList<>();
            for (String p : t.privs) {
                String keyword = privilegeKeyword(p.charAt(0));
                if (keyword == null) {
                    continue;
                }
                if (!sourcePrivs.contains(p)) {
                    extra.add(keyword);
                } else if (t.grantOptions.contains(p) && !sourceOptions.contains(p)) {
                    optionRevoke.add(keyword);
                }
            }
            if (!extra.isEmpty()) {
                statements.add("REVOKE " + String.join(", ", extra) + " ON " + targetObj + " FROM " + grantee);
            }
            if (!optionRevoke.isEmpty()) {
                statements.add("REVOKE GRANT OPTION FOR " + String.join(", ", optionRevoke) + " ON " + targetObj
                        + " FROM " + grantee);
            }
        }
        return statements.isEmpty() ? null : String.join(";\n", statements);
    }

    static final class AclGrant {
        final Set<String> privs = new LinkedHashSet<>();
        final Set<String> grantOptions = new LinkedHashSet<>();
    }

    /** 解析 pg ACL 文本（array_to_string 结果）；忽略对象属主自身条目（grantee==grantor） */
    static Map<String, AclGrant> parseAcl(String acl) {
        Map<String, AclGrant> result = new LinkedHashMap<>();
        if (acl == null || acl.isBlank()) {
            return result;
        }
        for (String item : splitAclItems(acl)) {
            String trimmed = item.trim();
            int eq = indexOutsideQuotes(trimmed, '=');
            if (eq < 0) {
                continue;
            }
            String grantee = trimmed.substring(0, eq).trim();
            String rest = trimmed.substring(eq + 1);
            int slash = rest.indexOf('/');
            String privPart = slash >= 0 ? rest.substring(0, slash) : rest;
            String grantor = slash >= 0 ? rest.substring(slash + 1).trim() : "";
            if (!grantee.isEmpty() && grantee.equals(grantor)) {
                continue;
            }
            AclGrant grant = result.computeIfAbsent(grantee, k -> new AclGrant());
            String last = null;
            for (int i = 0; i < privPart.length(); i++) {
                char c = privPart.charAt(i);
                if (c == '*') {
                    if (last != null) {
                        grant.grantOptions.add(last);
                    }
                } else if (privilegeKeyword(c) != null) {
                    last = String.valueOf(c);
                    grant.privs.add(last);
                } else {
                    last = null;
                }
            }
        }
        return result;
    }

    private static List<String> splitAclItems(String acl) {
        List<String> items = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < acl.length(); i++) {
            char c = acl.charAt(i);
            if (c == '"') {
                if (inQuote && i + 1 < acl.length() && acl.charAt(i + 1) == '"') {
                    current.append("\"\"");
                    i++;
                    continue;
                }
                inQuote = !inQuote;
                current.append(c);
            } else if (c == ',' && !inQuote) {
                items.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            items.add(current.toString());
        }
        return items;
    }

    private static int indexOutsideQuotes(String s, char target) {
        boolean inQuote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') {
                if (inQuote && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                    i++;
                    continue;
                }
                inQuote = !inQuote;
            } else if (!inQuote && c == target) {
                return i;
            }
        }
        return -1;
    }

    static String privilegeKeyword(char c) {
        return switch (c) {
            case 'a' -> "INSERT";
            case 'r' -> "SELECT";
            case 'w' -> "UPDATE";
            case 'd' -> "DELETE";
            case 'D' -> "TRUNCATE";
            case 'x' -> "REFERENCES";
            case 't' -> "TRIGGER";
            case 'X' -> "EXECUTE";
            case 'U' -> "USAGE";
            case 'C' -> "CREATE";
            case 'T' -> "TEMPORARY";
            default -> null;
        };
    }

    private static String constraintTable(String sourceDef) {
        if (sourceDef == null) {
            return "";
        }
        int space = sourceDef.indexOf(' ');
        return space > 0 ? sourceDef.substring(0, space) : sourceDef;
    }

    private static String nullSafeSchema(String schema) {
        return schema == null ? "public" : schema;
    }

    /**
     * 规范化函数定义（兼容 Vastbase）：pg_get_functiondef(oid)::text 可能返回
     * 复合记录文本 (4,"CREATE OR REPLACE FUNCTION ...")，需剥离外层记录包装并反转义；
     * 包内函数定义末尾的独立 "/" 行为 gsql 分隔符，JDBC 执行会报语法错误，需移除。
     */
    public static String normalizeFunctionDef(String def) {
        if (def == null) {
            return null;
        }
        String s = def.strip();
        if (s.startsWith("(") && s.endsWith(")")) {
            int comma = s.indexOf(',');
            if (comma > 1) {
                String prefix = s.substring(1, comma).strip();
                boolean digits = !prefix.isEmpty()
                        && prefix.chars().allMatch(Character::isDigit);
                String rest = s.substring(comma + 1, s.length() - 1).strip();
                if (digits && rest.length() >= 2 && rest.startsWith("\"") && rest.endsWith("\"")) {
                    s = unescapePgRecordField(rest.substring(1, rest.length() - 1));
                }
            }
        }
        s = s.replaceFirst("(?m)\\n\\s*/\\s*$", "").strip();
        return s;
    }

    private static String unescapePgRecordField(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                switch (next) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    case '"', '\\' -> out.append(next);
                    default -> out.append('\\').append(next);
                }
            } else if (c == '"' && i + 1 < raw.length() && raw.charAt(i + 1) == '"') {
                out.append('"');
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
