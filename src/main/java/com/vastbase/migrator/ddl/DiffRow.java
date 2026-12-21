package com.vastbase.migrator.ddl;

/**
 * compare_diff 行的轻量投影（DdlGenerator 输入）。
 */
public record DiffRow(long id, String dimension, String objSchema, String objName,
                      String diffType, String sourceDef, String targetDef) {

    public DiffRow(long id, String dimension, String objSchema, String objName,
                   String diffType, String sourceDef) {
        this(id, dimension, objSchema, objName, diffType, sourceDef, null);
    }

    public String objKey() {
        return objSchema == null ? objName : objSchema + "." + objName;
    }
}
