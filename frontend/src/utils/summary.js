const DIMENSION_LABELS = {
  TABLE: '表',
  CONSTRAINT: '约束',
  INDEX: '索引',
  SEQUENCE: '序列',
  VIEW: '视图',
  FUNCTION: '函数',
  TRIGGER: '触发器',
  TYPE: '类型',
  PRIVILEGE: '权限',
  COMMENT: '注释'
}

/** 解析 compare_task.summary JSON；仅保留存在差异的维度 */
export function parseSummary(raw) {
  if (!raw) return null
  try {
    const data = typeof raw === 'string' ? JSON.parse(raw) : raw
    const dims = Object.entries(data).map(([key, v]) => ({
      key,
      label: DIMENSION_LABELS[key] || key,
      objects: Number(v && v.objects) || 0,
      diffs: Number(v && v.diffs) || 0
    }))
    return {
      dims: dims.filter((d) => d.diffs > 0),
      totalDiffs: dims.reduce((sum, d) => sum + d.diffs, 0)
    }
  } catch (e) {
    return null
  }
}

/** 列表/下拉用的一句话汇总 */
export function summaryBrief(raw) {
  const info = parseSummary(raw)
  if (!info) return ''
  if (!info.totalDiffs) return '未发现差异'
  return `共 ${info.totalDiffs} 条差异：${info.dims.map((d) => `${d.label} ${d.diffs}`).join('、')}`
}
