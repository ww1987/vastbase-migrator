package com.vastbase.migrator.ddl;

/**
 * 生成的单条 DDL（ddl_item 行对应物，Task-16 落库 + staging 写入）。
 */
public record DdlItem(long compareTaskId, Long diffId, int batchNo, String phase,
                      String dimension, String objType, String sqlText, String remark) {
}
