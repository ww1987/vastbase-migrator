<template>
  <div>
    <div class="toolbar">
      <span class="label">比对任务：</span>
      <el-select v-model="compareTaskId" style="width: 320px" placeholder="选择已完成的比对任务" @change="loadDdl">
        <el-option
          v-for="t in completedTasks"
          :key="t.id"
          :label="`#${t.id} ${summaryText(t)}`"
          :value="t.id"
        />
      </el-select>
      <el-button
        v-if="compareTaskId && !items.length && !generating"
        type="primary" @click="generate"
      >生成补建脚本</el-button>
      <el-button
        v-if="items.length && pendingCount > 0"
        type="success" :disabled="running" @click="execute"
      >执行补建{{ hasExecuted ? '（剩余条目）' : '' }}</el-button>
      <el-button @click="loadDdl">刷新</el-button>
    </div>

    <el-alert
      v-if="execSummary"
      :title="execSummary"
      :type="execFailedCount > 0 ? 'error' : (manualCount > 0 ? 'warning' : 'success')"
      :closable="false"
      class="exec-summary"
    />
    <el-alert
      v-if="manualCount > 0"
      :title="`存在 ${manualCount} 条无法安全自动处理的条目，已标记为人工处理，请查看对应条目的指导说明`"
      type="warning"
      :closable="false"
      class="exec-summary"
    />

    <el-empty v-if="compareTaskId && !items.length && !generating"
              description="尚未生成补建脚本，点击「生成补建脚本」开始" />

    <!-- 批次列表 -->
    <el-collapse v-if="batches.length" v-model="openBatches">
      <el-collapse-item v-for="b in batches" :key="b.batchNo" :name="b.batchNo">
        <template #title>
          <div class="batch-title">
            <span class="batch-no">批次 {{ b.batchNo }}</span>
            <el-tag size="small" effect="plain">{{ b.objType }}</el-tag>
            <span class="batch-count">{{ b.items.length }} 条</span>
            <el-tag :type="b.statusTag" size="small">{{ b.statusText }}</el-tag>
            <el-button
              size="small" link type="primary"
              @click.stop="download(b.batchNo)"
            >下载批次脚本</el-button>
          </div>
        </template>

        <el-table :data="b.items" border size="small">
          <el-table-column label="阶段" width="80">
            <template #default="{ row }">{{ phaseText(row.phase) }}</template>
          </el-table-column>
          <el-table-column prop="objType" label="对象" width="140" show-overflow-tooltip />
          <el-table-column prop="sqlText" label="DDL 语句" min-width="280" show-overflow-tooltip />
          <el-table-column label="执行状态" width="100">
            <template #default="{ row }">
              <el-tag :type="execTag(row.execStatus)" size="small">{{ execText(row.execStatus) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="execError" label="错误" min-width="160" show-overflow-tooltip />
          <el-table-column label="标记" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.edited" size="small" type="warning" effect="plain">已编辑</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" width="150" show-overflow-tooltip />
          <el-table-column label="操作" width="130" fixed="right">
            <template #default="{ row }">
              <el-button size="small" link type="primary" @click="openEdit(row)">编辑</el-button>
              <el-button
                v-if="row.execStatus === 'FAILED'"
                size="small" link type="warning" @click="retry(row)"
              >重试</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-collapse-item>
    </el-collapse>

    <!-- 执行进度 -->
    <el-card v-if="running" class="progress-card">
      <template #header>补建执行中…</template>
      <el-progress v-if="taskStatus && taskStatus.progress" :percentage="100" :format="() => taskStatus.progress" />
      <div class="log-box">
        <div v-for="log in logs" :key="log.seq" class="log-line">[{{ log.seq }}] {{ log.content }}</div>
      </div>
    </el-card>

    <!-- 单条编辑对话框 -->
    <el-dialog v-model="editVisible" title="编辑 DDL 语句（仅允许 1 条语句）" width="640px">
      <el-input v-model="editSql" type="textarea" :rows="10" placeholder="输入替换后的 SQL（单条语句）" />
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { listCompareTasks } from '../api/compare'
import { cancelTask, getTaskLogs, getTaskStatus } from '../api/task'
import {
  downloadBatch, executeDdl, generateDdl, listDdl, replaceDdl, retryDdl
} from '../api/ddl'
import { parseSummary } from '../utils/summary'

const route = useRoute()

const completedTasks = ref([])
const compareTaskId = ref(null)
const items = ref([])
const generating = ref(false)
const running = ref(false)
const logs = ref([])
const taskStatus = ref(null)
const execSummary = ref('')
const openBatches = ref([])
const editVisible = ref(false)
const editSql = ref('')
const saving = ref(false)
let editId = null
let pollTimer = null
let lastLogSeq = 0
let pendingTaskId = null
let pollMode = 'generate'

const hasExecuted = computed(() => items.value.some((i) => i.execStatus))
const pendingCount = computed(() => items.value.filter((i) => !i.execStatus).length)

/** 按批次分组 */
const batches = computed(() => {
  const map = new Map()
  for (const it of items.value) {
    if (!map.has(it.batchNo)) {
      map.set(it.batchNo, { batchNo: it.batchNo, objType: it.objType, items: [] })
    }
    map.get(it.batchNo).items.push(it)
  }
  return [...map.values()].map((b) => {
    const failed = b.items.filter((i) => i.execStatus === 'FAILED').length
    const success = b.items.filter((i) => i.execStatus === 'SUCCESS').length
    const manual = b.items.filter((i) => i.execStatus === 'MANUAL').length
    let statusText = '未执行'
    let statusTag = 'info'
    if (failed > 0) {
      statusText = `失败 ${failed}`
      statusTag = 'danger'
    } else if (manual === b.items.length) {
      statusText = `需人工 ${manual}`
      statusTag = 'warning'
    } else if (manual > 0) {
      statusText = `含人工 ${manual}`
      statusTag = 'warning'
    } else if (success === b.items.length) {
      statusText = '全部成功'
      statusTag = 'success'
    } else if (success > 0) {
      statusText = '部分成功'
      statusTag = 'warning'
    }
    return { ...b, statusText, statusTag }
  }).sort((a, b) => a.batchNo - b.batchNo)
})

const execFailedCount = computed(() => items.value.filter((i) => i.execStatus === 'FAILED').length)
const manualCount = computed(() => items.value.filter((i) => i.execStatus === 'MANUAL').length)

const execText = (s) => ({ SUCCESS: '成功', FAILED: '失败', MANUAL: '人工处理', PENDING: '待执行' }[s] || '未执行')
const execTag = (s) => ({ SUCCESS: 'success', FAILED: 'danger', MANUAL: 'warning', PENDING: 'info' }[s] || 'info')
const phaseText = (p) => ({ DROP: '删除', CREATE: '补建', MANUAL: '人工', RECOVER: '恢复' }[p] || p)
const summaryText = (t) => {
  const info = parseSummary(t.summary)
  return info ? `（共 ${info.totalDiffs} 条差异）` : ''
}

async function loadContext() {
  const tasks = await listCompareTasks()
  completedTasks.value = tasks.filter((t) => t.status === 'COMPLETED')
  const fromQuery = Number(route.query.compareTaskId)
  if (fromQuery && completedTasks.value.some((t) => t.id === fromQuery)) {
    compareTaskId.value = fromQuery
    await loadDdl()
  }
}

async function loadDdl() {
  if (!compareTaskId.value) return
  items.value = await listDdl(compareTaskId.value)
  openBatches.value = batches.value.map((b) => b.batchNo)
}

async function generate() {
  generating.value = true
  try {
    const r = await generateDdl(compareTaskId.value)
    pendingTaskId = r.taskId
    pollMode = 'generate'
    startPolling()
  } catch (e) {
    generating.value = false
  }
}

async function execute() {
  running.value = true
  execSummary.value = ''
  try {
    const r = await executeDdl(compareTaskId.value)
    pendingTaskId = r.taskId
    pollMode = 'execute'
    logs.value = []
    lastLogSeq = 0
    startPolling()
  } catch (e) {
    running.value = false
  }
}

function startPolling() {
  stopPolling()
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
  if (!pendingTaskId) return
  try {
    const st = await getTaskStatus(pendingTaskId)
    taskStatus.value = st
    const newLogs = await getTaskLogs(pendingTaskId, lastLogSeq)
    if (newLogs.length) {
      logs.value.push(...newLogs)
      lastLogSeq = newLogs[newLogs.length - 1].seq
    }
    if (st.status === 'COMPLETED' || st.status === 'FAILED' || st.status === 'CANCELLED') {
      stopPolling()
      if (pollMode === 'generate') {
        generating.value = false
        if (st.status === 'COMPLETED') {
          ElMessage.success('补建脚本生成完成')
        } else if (st.status === 'FAILED') {
          ElMessage.error(st.error || '补建脚本生成失败')
        }
      } else {
        running.value = false
        if (st.status === 'FAILED') {
          execSummary.value = st.error || '任务执行失败'
        } else if (st.progress) {
          execSummary.value = st.progress
        }
        ElMessage[st.status === 'COMPLETED' && execFailedCount.value === 0 ? 'success' : 'warning']('补建执行结束')
      }
      await loadDdl()
    }
  } catch (e) {
    stopPolling()
    generating.value = false
    running.value = false
  }
}

async function download(batch) {
  const r = await downloadBatch(compareTaskId.value, batch)
  const blob = new Blob([r.content], { type: 'text/sql;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = r.fileName
  a.click()
  URL.revokeObjectURL(url)
}

function openEdit(row) {
  editId = row.id
  editSql.value = row.sqlText
  editVisible.value = true
}

async function saveEdit() {
  saving.value = true
  try {
    await replaceDdl(compareTaskId.value, editId, editSql.value)
    ElMessage.success('已替换（标记为已编辑）')
    editVisible.value = false
    await loadDdl()
  } catch (e) {
    // 单条校验错误由拦截器弹出
  } finally {
    saving.value = false
  }
}

async function retry(row) {
  const r = await retryDdl(compareTaskId.value, row.id)
  if (r.success) {
    ElMessage.success('重试成功')
  } else {
    ElMessage.error('重试仍失败：' + (r.error || ''))
  }
  await loadDdl()
}

onMounted(loadContext)
onUnmounted(stopPolling)
</script>

<style scoped>
.toolbar { display: flex; align-items: center; gap: 12px; margin-bottom: 12px; flex-wrap: wrap; }
.label { color: #606266; }
.exec-summary { margin-bottom: 12px; }
.batch-title { display: flex; align-items: center; gap: 10px; }
.batch-no { font-weight: bold; }
.batch-count { color: #909399; }
.progress-card { margin-top: 16px; }
.log-box { max-height: 240px; overflow: auto; background: #1e1e1e; color: #d4d4d4; padding: 8px 12px; border-radius: 4px; font-family: Consolas, monospace; font-size: 12px; margin-top: 12px; }
.log-line { line-height: 1.6; white-space: pre-wrap; }
</style>
