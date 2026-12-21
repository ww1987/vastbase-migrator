<template>
  <div>
    <div class="toolbar">
      <el-button @click="load">刷新</el-button>
      <el-button type="primary" plain @click="router.push('/migrate')">返回迁移任务</el-button>
    </div>

    <el-table :data="verifyTasks" border size="small" highlight-current-row @row-click="selectTask">
      <el-table-column prop="id" label="校验ID" width="80" />
      <el-table-column prop="migrateTaskId" label="迁移任务" width="100" />
      <el-table-column prop="taskId" label="关联任务" width="100" />
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="createdAt" label="发起时间" width="180" />
      <el-table-column label="操作" width="120">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click.stop="selectTask(row)">查看结果</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-card v-if="selected" class="detail-card">
      <template #header>
        <div class="detail-header">
          <span>校验任务 #{{ selected.id }}（迁移任务 #{{ selected.migrateTaskId }}）</span>
          <el-tag :type="statusTag(taskStatus || selected.status)">{{ statusText(taskStatus || selected.status) }}</el-tag>
          <el-button v-if="reportId" size="small" type="success" link @click="downloadReport">下载迁移校验报告</el-button>
        </div>
      </template>

      <div v-if="taskStatus === 'RUNNING' || taskStatus === 'PENDING'" class="running-box">
        <el-progress :percentage="progressPercent" :format="() => taskProgress || statusText(taskStatus)" />
        <div class="hint">校验执行中，自动刷新结果…</div>
      </div>
      <div v-if="taskError" class="error-box">错误：{{ taskError }}</div>

      <div class="filters">
        <el-select v-model="statusFilter" clearable placeholder="全部状态" style="width: 200px" @change="reloadResult(1)">
          <el-option label="一致 (MATCH)" value="MATCH" />
          <el-option label="行数不一致 (ROW_MISMATCH)" value="ROW_MISMATCH" />
          <el-option label="checksum 不一致 (CHECKSUM_MISMATCH)" value="CHECKSUM_MISMATCH" />
          <el-option label="校验异常 (ERROR)" value="ERROR" />
        </el-select>
      </div>

      <el-table :data="records" v-loading="resultLoading" border>
        <el-table-column prop="tableName" label="表名" min-width="140" />
        <el-table-column prop="sourceRows" label="源库行数" width="110" />
        <el-table-column prop="targetRows" label="目标库行数" width="110" />
        <el-table-column label="状态" width="180">
          <template #default="{ row }">
            <el-tag :type="resultTag(row.status)" effect="plain">{{ resultText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="checksum 校验" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="checksumTag(row)" effect="plain">{{ checksumText(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="采样 / 差异" min-width="260">
          <template #default="{ row }">
            <span class="checksum-summary" :class="checksumClass(row)">{{ checksumSummary(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="明细" min-width="260" show-overflow-tooltip />
      </el-table>
      <el-pagination
        class="pager"
        layout="total, prev, pager, next"
        :total="total"
        :page-size="pageSize"
        :current-page="page"
        @current-change="(p) => { page = p; loadResult() }"
      />
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getVerifyResult, listVerifyTasks } from '../api/verify'
import { getTaskStatus } from '../api/task'
import http from '../api/http'

const route = useRoute()
const router = useRouter()
const verifyTasks = ref([])
const selected = ref(null)
const records = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const statusFilter = ref('')
const resultLoading = ref(false)
const taskStatus = ref(null)
const taskProgress = ref('')
const taskError = ref(null)
const reportId = ref(null)
const progressPercent = ref(0)

let pollTimer = null
let reportTimer = null

const statusText = (s) => ({ PENDING: '排队中', RUNNING: '执行中', COMPLETED: '已完成', FAILED: '失败', CANCELLED: '已取消' }[s] || s || '-')
const statusTag = (s) => ({ PENDING: 'info', RUNNING: 'primary', COMPLETED: 'success', FAILED: 'danger', CANCELLED: 'warning' }[s] || 'info')
const resultText = (s) => ({
  MATCH: '一致', ROW_MISMATCH: '行数不一致', CHECKSUM_MISMATCH: 'checksum 不一致', ERROR: '校验异常'
}[s] || s)
const resultTag = (s) => ({ MATCH: 'success', ROW_MISMATCH: 'danger', CHECKSUM_MISMATCH: 'danger', ERROR: 'warning' }[s] || 'info')

const hasChecksum = (row) => row.checksumSource != null || row.checksumTarget != null
const checksumMatch = (row) => row.checksumSource != null && row.checksumTarget != null
  && row.checksumSource === row.checksumTarget
const checksumText = (row) => {
  if (!hasChecksum(row)) return '未抽检'
  return checksumMatch(row) ? '一致' : '不一致'
}
const checksumTag = (row) => {
  if (!hasChecksum(row)) return 'info'
  return checksumMatch(row) ? 'success' : 'danger'
}
const checksumClass = (row) => {
  if (!hasChecksum(row)) return 'none'
  return checksumMatch(row) ? 'match' : 'mismatch'
}
const checksumSummary = (row) => {
  if (!hasChecksum(row)) return '仅行数比对'
  const match = checksumMatch(row)
  if (row.checksumMode === 'SHARD' && row.checksumSampled != null) {
    if (!row.checksumTotal) return match ? '空表，无差异' : '空表校验存在差异'
    const scope = `采样 ${row.checksumSampled}/${row.checksumTotal} 个分片`
    if (match) return scope + '，全部一致'
    const diff = row.checksumDiff != null ? `${row.checksumDiff} 个分片不一致` : '存在分片不一致'
    return `${scope}，${diff}`
  }
  if (row.checksumMode === 'ROW' && row.checksumSampled != null) {
    const scope = `采样 ${row.checksumSampled} 行`
    if (match) return scope + '，全部一致'
    const diff = row.checksumDiff != null ? `${row.checksumDiff} 行不一致` : '聚合结果不一致（未定位差异行数）'
    return `${scope}，${diff}`
  }
  return match ? '已比对，结果一致' : '已比对，结果不一致'
}

async function load() {
  const migrateTaskId = route.query.migrateTaskId
  verifyTasks.value = await listVerifyTasks(migrateTaskId)
  let target = null
  if (route.query.verifyTaskId) {
    target = verifyTasks.value.find((v) => String(v.id) === String(route.query.verifyTaskId))
  }
  if (!target && verifyTasks.value.length) target = verifyTasks.value[0]
  if (target) await selectTask(target)
}

async function selectTask(row) {
  stopPolling()
  selected.value = row
  taskStatus.value = row.status
  taskError.value = null
  taskProgress.value = ''
  reportId.value = null
  page.value = 1
  statusFilter.value = ''
  await reloadResult(1)
  await refreshTaskStatus()
  startPollingIfNeeded()
}

async function reloadResult(p) {
  page.value = p || 1
  await loadResult()
}

async function loadResult() {
  if (!selected.value) return
  resultLoading.value = true
  try {
    const r = await getVerifyResult(selected.value.id, {
      page: page.value, size: pageSize.value, status: statusFilter.value || undefined
    })
    records.value = r.records || []
    total.value = r.total || 0
    taskStatus.value = r.status || taskStatus.value
  } finally {
    resultLoading.value = false
  }
}

async function refreshTaskStatus() {
  if (!selected.value || !selected.value.taskId) return
  try {
    const st = await getTaskStatus(selected.value.taskId)
    taskStatus.value = st.status
    taskProgress.value = st.progress || ''
    taskError.value = st.error
    const m = /(\d+)\s*\/\s*(\d+)/.exec(taskProgress.value)
    if (m) progressPercent.value = Math.round(Number(m[1]) / Number(m[2]) * 100)
    if (st.status === 'COMPLETED' || st.status === 'FAILED' || st.status === 'CANCELLED') {
      stopPolling()
      await loadResult()
      await loadReport()
    }
  } catch (e) {
    stopPolling()
  }
}

async function loadReport(attempt = 0) {
  if (!selected.value || !selected.value.taskId) return
  const taskId = selected.value.taskId
  let list = null
  try {
    list = await http.get('/reports', { params: { taskId, type: 'MIGRATE' } })
  } catch (e) { /* 报告可能尚未生成 */ }
  if (!selected.value || selected.value.taskId !== taskId) return
  if (list && list.length) {
    reportId.value = list[list.length - 1].id
    return
  }
  // 后端先置 COMPLETED 再执行报告收尾，存在短暂窗口，未查到报告时继续轮询几次
  if (taskStatus.value === 'COMPLETED' && attempt < 10) {
    reportTimer = setTimeout(() => loadReport(attempt + 1), 500)
  }
}

function startPollingIfNeeded() {
  if (taskStatus.value === 'RUNNING' || taskStatus.value === 'PENDING') {
    pollTimer = setInterval(refreshTaskStatus, 1500)
  } else if (taskStatus.value === 'COMPLETED') {
    loadReport()
  }
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
  if (reportTimer) {
    clearTimeout(reportTimer)
    reportTimer = null
  }
}

function downloadReport() {
  window.open(`/api/reports/${reportId.value}/download`, '_blank')
}

onMounted(load)
onUnmounted(stopPolling)
</script>

<style scoped>
.toolbar { margin-bottom: 12px; display: flex; gap: 8px; }
.detail-card { margin-top: 16px; }
.detail-header { display: flex; align-items: center; gap: 12px; }
.running-box { margin-bottom: 12px; }
.hint { color: #909399; font-size: 12px; margin-top: 6px; }
.error-box { color: #f56c6c; background: #fef0f0; padding: 8px 12px; border-radius: 4px; margin-bottom: 10px; }
.filters { margin-bottom: 12px; }
.pager { margin-top: 12px; justify-content: flex-end; }
.checksum-summary { font-size: 13px; }
.checksum-summary.match { color: #67c23a; }
.checksum-summary.mismatch { color: #f56c6c; font-weight: 600; }
.checksum-summary.none { color: #909399; }
</style>
