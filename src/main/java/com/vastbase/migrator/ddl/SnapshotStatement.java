package com.vastbase.migrator.ddl;

/** 快照中的单条恢复语句；stage 决定跨对象恢复排序（与 CREATE 批次对齐） */
public record SnapshotStatement(String stage, int seq, String sql) {
}
