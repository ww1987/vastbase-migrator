<template>
  <div class="dashboard" v-loading="loading">
    <div class="page-head">
      <div>
        <h2>迁移概览</h2>
        <p class="sub">源库 → 目标库 全流程关键指标</p>
      </div>
      <el-button @click="load">刷新</el-button>
    </div>

    <div class="kpi-grid">
      <div class="kpi-card clickable" @click="router.push('/connections')">
        <div class="kpi-label">数据库连接</div>
        <div class="kpi-value">{{ connections.length }}</div>
        <div class="kpi-sub">源库 {{ connCounts.SOURCE }} · 目标库 {{ connCounts.TARGET }}</div>
      </div>
      <div class="kpi-card clickable" @click="router.push('/compare')">
        <div class="kpi-label">比对任务</div>
        <div class="kpi-value">{{ compareTasks.length }}</div>
        <div class="kpi-sub">已完成 {{ compareCompleted }} · 最近差异 {{ latestDiffTotal }} 条</div>
      </div>
      <div class="kpi-card clickable" @click="router.push('/migrate')">
        <div class="kpi-label">迁移任务</div>
        <div class="kpi-value">{{ migrateTasks.length }}</div>
        <div class="kpi-sub">产物总计 {{ formatSize(migrateSizeTotal) }}</div>
      </div>
      <div class="kpi-card clickable" @click="router.push('/verify')">
        <div class="kpi-label">一致性校验</div>
        <div class="kpi-value">{{ verifyTasks.length }}</div>
        <div class="kpi-sub">已完成 {{ verifyCompleted }} · 最近一致率 {{ latestVerify && verifyTotal ? passRateText : '-' }}</div>
      </div>
      <div class="kpi-card clickable" @click="router.push('/reports')">
        <div class="kpi-label">生成报告</div>
        <div class="kpi-value">{{ reports.length }}</div>
        <div class="kpi-sub">比对 {{ reportCounts.COMPARE }} · 迁移校验 {{ reportCounts.MIGRATE }}</div>
      </div>
    </div>

    <div class="chart-grid">
      <el-card shadow="never" class="chart-card">
        <template #header>
          <div class="card-head">
            <span>任务状态总览</span>
            <span class="muted">比对 / 迁移 / 校验</span>
          </div>
        </template>
        <div class="status-flows">
          <div v-for="flow in statusFlows" :key="flow.label" class="status-row">
            <div class="status-head">
              <span class="status-label">{{ flow.label }}</span>
              <span class="muted">{{ flow.total }} 个任务</span>
            </div>
            <div class="stack-bar">
              <template v-if="flow.total">
                <div
                  v-for="seg in flow.segments"
                  :key="seg.key"
                  class="stack-seg"
                  :style="{ width: seg.pct + '%', background: seg.color }"
                  :title="`${seg.label}：${seg.count}`"
                ><span v-if="seg.pct >= 9">{{ seg.count }}</span></div>
              </template>
              <div v-else class="stack-empty">暂无任务</div>
            </div>
          </div>
        </div>
        <div class="legend">
          <div v-for="s in statusLegend" :key="s.key" class="legend-item">
            <i class="dot" :style="{ background: s.color }"></i>{{ s.label }}
          </div>
        </div>
      </el-card>

      <el-card shadow="never" class="chart-card">
        <template #header>
          <div class="card-head">
            <div>
              <span>比对差异维度分布</span>
              <span v-if="latestCompare" class="muted">任务 #{{ latestCompare.id }} · 共 {{ latestDiffTotal }} 条差异</span>
            </div>
            <el-button link type="primary" @click="router.push('/compare')">查看比对</el-button>
          </div>
        </template>
        <template v-if="latestCompare && diffBars.length">
          <div class="vchart">
            <div v-for="d in diffBars" :key="d.key" class="vbar-col">
              <div class="vbar-wrap">
                <span class="vbar-val">{{ d.diffs }}</span>
                <div class="vbar" :style="{ height: (d.diffs / maxDiff * 100) + '%' }"></div>
              </div>
              <div class="vbar-label">{{ d.label }}</div>
            </div>
          </div>
        </template>
        <el-empty
          v-else-if="latestCompare"
          description="最近一次比对未发现差异"
          :image-size="60"
        />
        <el-empty v-else description="暂无已完成的比对任务" :image-size="60" />
      </el-card>

      <el-card shadow="never" class="chart-card">
        <template #header>
          <div class="card-head">
            <div>
              <span>迁移产物大小</span>
              <span class="muted">最近 {{ sizeBars.length }} 个有产物的任务</span>
            </div>
            <el-button link type="primary" @click="router.push('/migrate')">查看迁移</el-button>
          </div>
        </template>
        <div v-if="sizeBars.length" class="hbars">
          <div v-for="b in sizeBars" :key="b.id" class="hbar-row">
            <div class="hbar-label" :title="`任务 #${b.id} ${b.schema || ''}`">#{{ b.id }} {{ b.schema || '-' }}</div>
            <div class="hbar-track">
              <div class="hbar-fill" :style="{ width: b.pct + '%' }"></div>
            </div>
            <div class="hbar-val">{{ formatSize(b.size) }}</div>
          </div>
        </div>
        <el-empty v-else description="暂无带产物的迁移任务" :image-size="60" />
      </el-card>

      <el-card shadow="never" class="chart-card">
        <template #header>
          <div class="card-head">
            <div>
              <span>最新一致性校验结果</span>
              <span v-if="latestVerify" class="muted">校验任务 #{{ latestVerify.id }}（迁移任务 #{{ latestVerify.migrateTaskId }}）</span>
            </div>
            <el-button link type="primary" @click="router.push('/verify')">查看校验</el-button>
          </div>
        </template>
        <template v-if="latestVerify && verifyTotal">
          <div class="verify-body">
            <div class="donut-wrap">
              <svg viewBox="0 0 140 140" class="donut">
                <circle cx="70" cy="70" r="52" fill="none" stroke="#eef0f4" stroke-width="18" />
                <circle
                  v-for="seg in verifySegments"
                  :key="seg.key"
                  cx="70"
                  cy="70"
                  r="52"
                  fill="none"
                  :stroke="seg.color"
                  stroke-width="18"
                  pathLength="100"
                  :stroke-dasharray="seg.pct + ' ' + (100 - seg.pct)"
                  :stroke-dashoffset="-seg.offset"
                  transform="rotate(-90 70 70)"
                />
              </svg>
              <div class="donut-center">
                <div class="donut-value">{{ passRateText }}</div>
                <div class="donut-label">一致率</div>
              </div>
            </div>
            <div class="verify-legend">
              <div v-for="s in verifySegments" :key="s.key" class="verify-legend-row">
                <span class="legend-name"><i class="dot" :style="{ background: s.color }"></i>{{ s.label }}</span>
                <span class="verify-count">{{ s.count }} 张（{{ formatPct(s.pct) }}）</span>
              </div>
              <div class="verify-total muted">共校验 {{ verifyTotal }} 张表</div>
            </div>
          </div>
        </template>
        <el-empty
          v-else-if="latestVerify"
          description="该校验任务暂无结果"
          :image-size="60"
        />
        <el-empty v-else description="暂无已完成的校验任务" :image-size="60" />
      </el-card>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { listConnections } from '../api/connection'
import { listCompareTasks } from '../api/compare'
import { listMigrateTasks } from '../api/migrate'
import { getVerifyResult, listVerifyTasks } from '../api/verify'
import http from '../api/http'
import { parseSummary } from '../utils/summary'

const STATUS_META = {
  NOT_STARTED: { label: '未启动', color: '#c0c4cc' },
  PENDING: { label: '排队中', color: '#909399' },
  RUNNING: { label: '执行中', color: '#409eff' },
  COMPLETED: { label: '已完成', color: '#67c23a' },
  FAILED: { label: '失败', color: '#f56c6c' },
  CANCELLED: { label: '已取消', color: '#e6a23c' }
}
const STATUS_ORDER = ['NOT_STARTED', 'PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED']

const VERIFY_META = {
  MATCH: { label: '一致', color: '#67c23a' },
  ROW_MISMATCH: { label: '行数不一致', color: '#f56c6c' },
  CHECKSUM_MISMATCH: { label: 'checksum 不一致', color: '#e6a23c' },
  ERROR: { label: '校验异常', color: '#909399' }
}
const VERIFY_ORDER = ['MATCH', 'ROW_MISMATCH', 'CHECKSUM_MISMATCH', 'ERROR']

const router = useRouter()
const loading = ref(false)
const connections = ref([])
const compareTasks = ref([])
const migrateTasks = ref([])
const verifyTasks = ref([])
const reports = ref([])
const verifyCounts = ref(null)

function formatSize(bytes) {
  const n = Number(bytes) || 0
  if (n <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let v = n
  let i = 0
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024
    i++
  }
  return `${v >= 100 || i === 0 ? Math.round(v) : v.toFixed(1)} ${units[i]}`
}
const formatPct = (p) => `${p >= 100 ? 100 : Math.round(p * 10) / 10}%`

const connCounts = computed(() => ({
  SOURCE: connections.value.filter((c) => c.role === 'SOURCE').length,
  TARGET: connections.value.filter((c) => c.role === 'TARGET').length
}))
const reportCounts = computed(() => ({
  COMPARE: reports.value.filter((r) => r.type === 'COMPARE').length,
  MIGRATE: reports.value.filter((r) => r.type === 'MIGRATE').length
}))

const compareCompleted = computed(() => compareTasks.value.filter((t) => t.status === 'COMPLETED').length)
const verifyCompleted = computed(() => verifyTasks.value.filter((v) => v.status === 'COMPLETED').length)

const latestCompare = computed(
  () => compareTasks.value.find((t) => t.status === 'COMPLETED' && t.summary) || null
)
const latestSummary = computed(() => (latestCompare.value ? parseSummary(latestCompare.value.summary) : null))
const latestDiffTotal = computed(() => (latestSummary.value ? latestSummary.value.totalDiffs : 0))
const diffBars = computed(() => {
  if (!latestSummary.value) return []
  return [...latestSummary.value.dims].sort((a, b) => b.diffs - a.diffs)
})
const maxDiff = computed(() => Math.max(1, ...diffBars.value.map((d) => d.diffs)))

const migrateSizeTotal = computed(() =>
  migrateTasks.value.reduce((sum, t) => sum + (Number(t.dumpSizeBytes) || 0), 0)
)
const sizeBars = computed(() => {
  const rows = migrateTasks.value.filter((t) => Number(t.dumpSizeBytes) > 0).slice(0, 6)
  const max = Math.max(1, ...rows.map((t) => Number(t.dumpSizeBytes)))
  return rows.map((t) => ({
    id: t.id,
    schema: t.schemaName,
    size: Number(t.dumpSizeBytes),
    pct: Math.max(2, (Number(t.dumpSizeBytes) / max) * 100)
  }))
})

const statusLegend = STATUS_ORDER.map((key) => ({ key, ...STATUS_META[key] }))
const statusFlows = computed(() => {
  const build = (label, list) => {
    const counts = {}
    for (const row of list) {
      const key = row.status || 'NOT_STARTED'
      counts[key] = (counts[key] || 0) + 1
    }
    const total = list.length
    const segments = STATUS_ORDER.filter((k) => counts[k]).map((k) => ({
      key: k,
      ...STATUS_META[k],
      count: counts[k],
      pct: total ? (counts[k] / total) * 100 : 0
    }))
    return { label, total, segments }
  }
  return [
    build('对象比对', compareTasks.value),
    build('数据迁移', migrateTasks.value),
    build('一致性校验', verifyTasks.value)
  ]
})

const latestVerify = computed(
  () => verifyTasks.value.find((v) => v.status === 'COMPLETED') || null
)
const verifyTotal = computed(() =>
  verifyCounts.value ? VERIFY_ORDER.reduce((sum, k) => sum + (verifyCounts.value[k] || 0), 0) : 0
)
const passRate = computed(() => {
  if (!verifyTotal.value) return 0
  return ((verifyCounts.value.MATCH || 0) / verifyTotal.value) * 100
})
const passRateText = computed(() => {
  const r = Math.round(passRate.value * 10) / 10
  return `${Number.isInteger(r) ? r : r.toFixed(1)}%`
})
const verifySegments = computed(() => {
  const total = verifyTotal.value
  if (!total) return []
  let offset = 0
  return VERIFY_ORDER.filter((k) => verifyCounts.value[k] > 0).map((k) => {
    const count = verifyCounts.value[k] || 0
    const pct = (count / total) * 100
    const seg = { key: k, ...VERIFY_META[k], count, pct, offset }
    offset += pct
    return seg
  })
})

async function load() {
  loading.value = true
  verifyCounts.value = null
  try {
    const [conns, compares, migrates, verifies, reps] = await Promise.all([
      listConnections(),
      listCompareTasks(),
      listMigrateTasks(),
      listVerifyTasks(),
      http.get('/reports')
    ])
    connections.value = conns || []
    compareTasks.value = compares || []
    migrateTasks.value = migrates || []
    verifyTasks.value = verifies || []
    reports.value = reps || []

    if (latestVerify.value) {
      const results = await Promise.all(
        VERIFY_ORDER.map((status) =>
          getVerifyResult(latestVerify.value.id, { page: 1, size: 1, status })
        )
      )
      verifyCounts.value = Object.fromEntries(
        VERIFY_ORDER.map((status, i) => [status, (results[i] && results[i].total) || 0])
      )
    }
  } catch (e) {
    // http 拦截器已统一提示错误
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.dashboard { padding-bottom: 24px; }
.page-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.page-head h2 { margin: 0 0 4px; font-size: 20px; color: #303133; }
.sub { margin: 0; font-size: 13px; color: #909399; }
.muted { font-size: 12px; color: #909399; font-weight: normal; }

.kpi-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); gap: 14px; margin-bottom: 16px; }
.kpi-card { background: #fff; border: 1px solid #ebeef5; border-radius: 8px; padding: 14px 18px; }
.kpi-card.clickable { cursor: pointer; transition: border-color .2s, box-shadow .2s; }
.kpi-card.clickable:hover { border-color: #c6e2ff; box-shadow: 0 2px 10px rgba(64, 158, 255, .12); }
.kpi-label { font-size: 13px; color: #606266; }
.kpi-value { font-size: 28px; font-weight: 600; color: #303133; line-height: 1.5; }
.kpi-sub { font-size: 12px; color: #909399; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

.chart-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
@media (max-width: 1100px) { .chart-grid { grid-template-columns: 1fr; } }
.chart-card { min-height: 320px; }
.chart-card :deep(.el-card__header) { padding: 12px 16px; }
.card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 14px; font-weight: 600; color: #303133; }
.card-head .muted { margin-left: 8px; }

.status-flows { display: flex; flex-direction: column; gap: 18px; padding: 6px 0 4px; }
.status-head { display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 6px; }
.status-label { font-size: 13px; color: #606266; }
.stack-bar { display: flex; height: 26px; background: #f5f7fa; border-radius: 6px; overflow: hidden; }
.stack-seg { display: flex; align-items: center; justify-content: center; min-width: 2px; color: #fff; font-size: 12px; transition: width .3s; }
.stack-empty { width: 100%; display: flex; align-items: center; justify-content: center; font-size: 12px; color: #c0c4cc; }
.legend { display: flex; flex-wrap: wrap; gap: 6px 16px; margin-top: 14px; padding-top: 12px; border-top: 1px solid #f0f2f5; }
.legend-item { display: flex; align-items: center; font-size: 12px; color: #606266; }
.dot { display: inline-block; width: 8px; height: 8px; border-radius: 50%; margin-right: 6px; flex-shrink: 0; }

.vchart { display: flex; align-items: flex-end; gap: 10px; height: 220px; padding: 12px 4px 0; overflow-x: auto; }
.vbar-col { flex: 1 0 44px; display: flex; flex-direction: column; align-items: center; height: 100%; min-width: 44px; }
.vbar-wrap { flex: 1; width: 100%; display: flex; flex-direction: column; align-items: center; justify-content: flex-end; min-height: 0; }
.vbar-val { font-size: 12px; color: #606266; margin-bottom: 4px; }
.vbar { width: 62%; max-width: 34px; min-height: 4px; border-radius: 4px 4px 0 0; background: linear-gradient(180deg, #79bbff, #409eff); transition: height .3s; }
.vbar-label { margin-top: 8px; font-size: 12px; color: #606266; white-space: nowrap; }

.hbars { display: flex; flex-direction: column; gap: 16px; padding: 8px 0; }
.hbar-row { display: grid; grid-template-columns: 110px 1fr 76px; align-items: center; gap: 10px; }
.hbar-label { font-size: 12px; color: #606266; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.hbar-track { height: 16px; background: #f0f2f5; border-radius: 8px; overflow: hidden; }
.hbar-fill { height: 100%; border-radius: 8px; background: linear-gradient(90deg, #95d475, #67c23a); transition: width .3s; }
.hbar-val { font-size: 12px; color: #606266; text-align: right; white-space: nowrap; }

.verify-body { display: flex; align-items: center; gap: 28px; padding: 10px 8px; }
.donut-wrap { position: relative; width: 170px; height: 170px; flex-shrink: 0; }
.donut { width: 100%; height: 100%; }
.donut-center { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; }
.donut-value { font-size: 26px; font-weight: 600; color: #303133; line-height: 1.2; }
.donut-label { font-size: 12px; color: #909399; margin-top: 2px; }
.verify-legend { flex: 1; display: flex; flex-direction: column; gap: 10px; min-width: 0; }
.verify-legend-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 13px; color: #606266; }
.legend-name { display: flex; align-items: center; }
.verify-count { color: #303133; }
.verify-total { padding-top: 8px; border-top: 1px solid #f0f2f5; }
</style>
