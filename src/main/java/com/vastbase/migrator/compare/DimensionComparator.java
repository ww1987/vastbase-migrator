package com.vastbase.migrator.compare;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 维度差集三分类（技术方案 §5.1）：
 * 源有目标无 → MISSING_IN_TARGET；目标有源无 → EXTRA_IN_TARGET；两侧定义不同 → DEF_MISMATCH。
 * TABLE 维度按列集合比较（顺序无关），FUNCTION 维度规范化后全文比较，其余维度定义文本直接比较。
 */
public final class DimensionComparator {

    private DimensionComparator() {
    }

    /** objKey = schema + "." + name；两侧 Map<objKey, definition> 求差集分类 */
    public static List<Diff> compare(String dimension, Map<String, String> source, Map<String, String> target) {
        List<Diff> diffs = new ArrayList<>();
        Set<String> allKeys = new LinkedHashSet<>();
        allKeys.addAll(source.keySet());
        allKeys.addAll(target.keySet());

        for (String key : allKeys) {
            String srcDef = source.get(key);
            String tgtDef = target.get(key);
            if (srcDef != null && tgtDef == null) {
                diffs.add(diff(dimension, key, "MISSING_IN_TARGET", srcDef, null));
            } else if (srcDef == null) {
                diffs.add(diff(dimension, key, "EXTRA_IN_TARGET", null, tgtDef));
            } else if (!definitionEquals(dimension, srcDef, tgtDef)) {
                diffs.add(diff(dimension, key, "DEF_MISMATCH", srcDef, tgtDef));
            }
        }
        return diffs;
    }

    private static Diff diff(String dimension, String objKey, String type, String srcDef, String tgtDef) {
        int dot = objKey.indexOf('.');
        String schema = dot > 0 ? objKey.substring(0, dot) : null;
        String name = dot > 0 ? objKey.substring(dot + 1) : objKey;
        return new Diff(dimension, schema, name, type, srcDef, tgtDef);
    }

    private static boolean definitionEquals(String dimension, String srcDef, String tgtDef) {
        if ("TABLE".equals(dimension)) {
            return columnSetsEqual(srcDef, tgtDef);
        }
        return normalize(srcDef).equals(normalize(tgtDef));
    }

    /** TABLE 定义为 "col type, col type" 逗号串，按列集合比较（顺序无关） */
    private static boolean columnSetsEqual(String srcDef, String tgtDef) {
        Set<String> srcCols = toColumnSet(srcDef);
        Set<String> tgtCols = toColumnSet(tgtDef);
        return srcCols.equals(tgtCols);
    }

    private static Set<String> toColumnSet(String def) {
        Set<String> cols = new LinkedHashSet<>();
        for (String part : def.split(",")) {
            String normalized = normalize(part);
            if (!normalized.isEmpty()) {
                cols.add(normalized);
            }
        }
        return cols;
    }

    /** 定义规范化：去行首尾空白、统一空行、压缩内部空白 */
    static String normalize(String def) {
        if (def == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : def.split("\n")) {
            String trimmed = line.strip();
            if (!trimmed.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(trimmed.replaceAll("\\s+", " "));
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }
}
