<template>
  <div>
    <div class="toolbar">
      <el-button type="primary" @click="openCreate">发起比对</el-button>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-table :data="tasks" v-loading="loading" border @row-click="showDetail">
      <el-table-column prop="id" label="任务ID" width="80" />
      <el-table-column label="源库/目标库" min-width="140">
        <template #default="{ row }">{{ connName(row.sourceConnId) }} → {{ connName(row.targetConnId) }}</template>
      </el-table-column>
      <el-table-column label="类型" width="100">
        <template #default="{ row }">
          <el-tag v-if="row.recheckOf" type="warning" effect="plain">复检 (原#{{ row.recheckOf }})</el-tag>
          <el-tag v-else effect="plain">比对</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="汇总" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ summaryBrief(row.summary) }}</template>
      </el-table-column>
      <el-table-column prop="createdAt" label="创建时间" width="160" />
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" link @click.stop="showDetail(row)">明细</el-button>
          <el-button
            v-if="row.status === 'COMPLETED' && !row.recheckOf"
            size="small" type="warning" link @click.stop="recheckTask(row)"
          >复检</el-button>
          <el-button
            v-if="row.recheckOf && row.status === 'COMPLETED'"
            size="small" type="success" link @click.stop="goRecheck(row)"
          >复检结果</el-button>
          <el-button
            v-if="row.status === 'COMPLETED'"
            size="small" type="success" link @click.stop="goDdl(row)"
          >DDL 补建</el-button>
          <el-button
            v-if="row.taskId && row.status === 'RUNNING'"
            size="small" type="danger" link @click.stop="cancel(row)"
          >取消</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 明细区：进行中显示进度与日志，完成后显示差异列表 -->
    <el-card v-if="detail" class="detail-card">
      <template #header>
        <div class="detail-header">
          <span>比对任务 #{{ detail.id }} 明细</span>
          <el-tag :type="statusTag(detail.status)">{{ statusText(detail.status) }}</el-tag>
        </div>
      </template>

      <div v-if="detail.summary && detail.status !== 'RUNNING' && detail.status !== 'PENDING'" class="summary">
        <template v-if="detailSummary">
          <div class="summary-head">共发现差异 <b>{{ detailSummary.totalDiffs }}</b> 条</div>
          <div v-if="detailSummary.dims.length" class="summary-dims">
            <el-tag
              v-for="d in detailSummary.dims"
              :key="d.key"
              type="warning"
              effect="plain"
              size="small"
            >{{ d.label }}：{{ d.diffs }} 条</el-tag>
          </div>
          <div v-else class="summary-empty">各维度均未发现差异</div>
        </template>
        <template v-else>{{ detail.summary }}</template>
      </div>

      <!-- 进行中：进度 + 日志（2 秒轮询） -->
      <div v-if="detail.taskId && (detail.status === 'RUNNING' || detail.status === 'PENDING')">
        <el-progress
          v-if="taskStatus && taskStatus.progress"
          :percentage="progressPercent(taskStatus.progress)"
          :format="() => taskStatus.progress"
          style="margin-bottom: 12px"
        />
        <div class="log-box">
          <div v-for="log in logs" :key="log.seq" class="log-line">[{{ log.seq }}] {{ log.content }}</div>
        </div>
      </div>

      <!-- 已完成：差异明细 -->
      <template v-if="detail.status === 'COMPLETED' || detail.status === 'FAILED'">
        <div class="filters">
          <el-select v-model="diffFilter.dimension" placeholder="全部维度" clearable style="width: 160px" @change="loadDiffs">
            <el-option v-for="d in DIMENSIONS" :key="d" :label="d" :value="d" />
          </el-select>
          <el-select v-model="diffFilter.diffType" placeholder="全部差异类型" clearable style="width: 200px" @change="loadDiffs">
            <el-option label="目标库缺失 (MISSING_IN_TARGET)" value="MISSING_IN_TARGET" />
            <el-option label="定义不一致 (DEF_MISMATCH)" value="DEF_MISMATCH" />
            <el-option label="目标库多余 (EXTRA_IN_TARGET)" value="EXTRA_IN_TARGET" />
          </el-select>
        </div>

        <el-table :data="diffs" v-loading="diffLoading" border>
          <el-table-column prop="dimension" label="维度" width="110" />
          <el-table-column prop="objSchema" label="数据库名" width="120" />
          <el-table-column prop="objName" label="对象名" min-width="140" />
          <el-table-column label="差异类型" width="150">
            <template #default="{ row }">
              <el-tag :type="diffTag(row.diffType)">{{ diffText(row.diffType) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="已解决" width="90">
            <template #default="{ row }">
              <el-tag v-if="row.resolved" type="success" effect="plain">已解决</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="定义对比" min-width="280">
            <template #default="{ row }">
              <el-popover trigger="click" width="520">
                <template #reference>
                  <el-button size="small" link type="primary">查看定义</el-button>
                </template>
                <div class="def-box">
                  <div class="def-title">源库定义</div>
                  <pre>{{ row.sourceDef || '（无）' }}</pre>
                  <div class="def-title">目标库定义</div>
                  <pre>{{ row.targetDef || '（无）' }}</pre>
                </div>
              </el-popover>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination
          class="pager"
          layout="total, prev, pager, next"
          :total="diffTotal"
          :page-size="diffFilter.size"
          :current-page="diffFilter.page"
          @current-change="(p) => { diffFilter.page = p; loadDiffs() }"
        />
      </template>
    </el-card>

    <!-- 发起比对对话框 -->
    <el-dialog v-model="createVisible" title="发起比对" width="440px">
      <el-form label-width="90px">
        <el-form-item label="源库连接" required>
          <el-select v-model="createForm.sourceConnId" style="width: 100%" placeholder="选择源库连接">
            <el-option v-for="c in connections" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="目标库连接" required>
          <el-select v-model="createForm.targetConnId" style="width: 100%" placeholder="选择目标库连接">
            <el-option v-for="c in connections" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">开始比对</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRouter } from 'vue-router'
import { cancelTask, getTaskLogs, getTaskStatus } from '../api/task'
import { createCompareTask, listCompareTasks, listDiffs, recheck } from '../api/compare'
import { listConnections } from '../api/connection'
import { parseSummary, summaryBrief } from '../utils/summary'

const DIMENSIONS = ['TABLE', 'CONSTRAINT', 'INDEX', 'SEQUENCE', 'VIEW', 'FUNCTION', 'TRIGGER', 'TYPE', 'PRIVILEGE', 'COMMENT']

const tasks = ref([])
const connections = ref([])
const loading = ref(false)
const detail = ref(null)
const logs = ref([])
const taskStatus = ref(null)
const diffs = ref([])
const diffTotal = ref(0)
const diffLoading = ref(false)
const createVisible = ref(false)
const creating = ref(false)
const createForm = reactive({ sourceConnId: null, targetConnId: null })
const diffFilter = reactive({ dimension: '', diffType: '', page: 1, size: 10 })

let pollTimer = null
let lastLogSeq = 0

const routerNav = useRouter()
const goDdl = (row) => routerNav.push({ path: '/ddl', query: { compareTaskId: row.id } })
const goRecheck = (row) => routerNav.push({ path: '/recheck', query: { compareTaskId: row.id } })

async function recheckTask(row) {
  try {
    await ElMessageBox.confirm(`对任务 #${row.id} 发起复检？将创建新比对任务并入队执行`, '复检确认', { type: 'info' })
  } catch {
    return
  }
  await recheck(row.id)
  ElMessage.success('复检任务已提交')
  await load()
}

const detailSummary = computed(() => parseSummary(detail.value && detail.value.summary))
const connMap = computed(() => Object.fromEntries(connections.value.map((c) => [c.id, c.name])))
const connName = (id) => connMap.value[id] || ('#' + id)

const statusText = (s) => ({
  PENDING: '排队中', RUNNING: '执行中', COMPLETED: '已完成', FAILED: '失败', CANCELLED: '已取消'
}[s] || s)
const statusTag = (s) => ({
  PENDING: 'info', RUNNING: 'primary', COMPLETED: 'success', FAILED: 'danger', CANCELLED: 'warning'
}[s] || 'info')
const diffText = (t) => ({
  MISSING_IN_TARGET: '目标库缺失', DEF_MISMATCH: '定义不一致', EXTRA_IN_TARGET: '目标库多余'
}[t] || t)
const diffTag = (t) => ({
  MISSING_IN_TARGET: 'warning', DEF_MISMATCH: 'danger', EXTRA_IN_TARGET: 'info'
}[t] || 'info')

/** progress 文本形如 "3/10" */
const progressPercent = (p) => {
  const m = /^(\d+)\s*\/\s*(\d+)$/.exec(p)
  if (m) return Math.round((Number(m[1]) / Number(m[2])) * 100)
  return 0
}

async function load() {
  loading.value = true
  try {
    tasks.value = await listCompareTasks()
    connections.value = await listConnections()
  } finally {
    loading.value = false
  }
}

async function submitCreate() {
  if (!createForm.sourceConnId || !createForm.targetConnId) {
    ElMessage.warning('请选择源库与目标库连接')
    return
  }
  if (createForm.sourceConnId === createForm.targetConnId) {
    ElMessage.warning('源库与目标库不能相同')
    return
  }
  creating.value = true
  try {
    await createCompareTask({ ...createForm })
    ElMessage.success('比对任务已提交')
    createVisible.value = false
    await load()
  } finally {
    creating.value = false
  }
}

function openCreate() {
  createForm.sourceConnId = null
  createForm.targetConnId = null
  createVisible.value = true
}

function showDetail(row) {
  stopPolling()
  detail.value = row
  logs.value = []
  lastLogSeq = 0
  taskStatus.value = null
  diffFilter.dimension = ''
  diffFilter.diffType = ''
  diffFilter.page = 1
  if (row.taskId && (row.status === 'RUNNING' || row.status === 'PENDING')) {
    startPolling()
  } else if (row.status === 'COMPLETED') {
    loadDiffs()
  }
}

function startPolling() {
  pollTimer = setInterval(pollOnce, 2000)
  pollOnce()
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

async function pollOnce() {
  if (!detail.value || !detail.value.taskId) return
  const taskId = detail.value.taskId
  try {
    const st = await getTaskStatus(taskId)
    taskStatus.value = st
    detail.value.status = st.status
    const newLogs = await getTaskLogs(taskId, lastLogSeq)
    if (newLogs.length) {
      logs.value.push(...newLogs)
      lastLogSeq = newLogs[newLogs.length - 1].seq
    }
    if (st.status === 'COMPLETED') {
      stopPolling()
      ElMessage.success('比对完成')
      await load()
      detail.value = { ...detail.value, status: 'COMPLETED', summary: tasks.value.find((t) => t.id === detail.value.id)?.summary }
      loadDiffs()
    } else if (st.status === 'FAILED' || st.status === 'CANCELLED') {
      stopPolling()
      await load()
    }
  } catch (e) {
    stopPolling()
  }
}

async function loadDiffs() {
  if (!detail.value) return
  diffLoading.value = true
  try {
    const r = await listDiffs(detail.value.id, {
      dimension: diffFilter.dimension || undefined,
      diffType: diffFilter.diffType || undefined,
      page: diffFilter.page,
      size: diffFilter.size
    })
    diffs.value = r.records
    diffTotal.value = r.total
  } finally {
    diffLoading.value = false
  }
}

async function cancel(row) {
  await cancelTask(row.taskId)
  ElMessage.success('已请求取消')
  await load()
}

onMounted(load)
onUnmounted(stopPolling)
</script>

<style scoped>
.toolbar { margin-bottom: 12px; }
.detail-card { margin-top: 16px; }
.detail-header { display: flex; align-items: center; gap: 12px; }
.summary { padding: 8px 12px; background: #f5f7fa; border-radius: 4px; margin-bottom: 12px; }
.summary-head { margin-bottom: 6px; }
.summary-dims { display: flex; flex-wrap: wrap; gap: 6px; }
.summary-empty { color: #67c23a; }
.filters { display: flex; gap: 12px; margin-bottom: 12px; }
.pager { margin-top: 12px; justify-content: flex-end; }
.log-box { max-height: 240px; overflow: auto; background: #1e1e1e; color: #d4d4d4; padding: 8px 12px; border-radius: 4px; font-family: Consolas, monospace; font-size: 12px; }
.log-line { line-height: 1.6; white-space: pre-wrap; }
.def-box pre { background: #f5f7fa; padding: 8px; border-radius: 4px; max-height: 200px; overflow: auto; font-size: 12px; white-space: pre-wrap; word-break: break-all; margin: 0 0 8px; }
.def-title { font-weight: bold; margin-bottom: 4px; }
</style>
