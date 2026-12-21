package com.vastbase.migrator.compare;

/**
 * 单条差异记录（compare_diff 行对应物）。
 */
public record Diff(String dimension, String objSchema, String objName,
                   String diffType, String sourceDef, String targetDef) {
}
