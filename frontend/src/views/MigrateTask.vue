<template>
  <div>
    <div class="toolbar">
      <el-button type="primary" @click="openCreate">新建迁移任务</el-button>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-table :data="tasks" v-loading="loading" border @row-click="showDetail">
      <el-table-column prop="id" label="任务ID" width="80" />
      <el-table-column label="源库 → 目标库" min-width="160">
        <template #default="{ row }">{{ connName(row.sourceConnId) }} → {{ connName(row.targetConnId) }}</template>
      </el-table-column>
      <el-table-column prop="schemaName" label="schema" width="110" />
      <el-table-column prop="parallelism" label="并行度" width="80" />
      <el-table-column label="步骤" width="110">
        <template #default="{ row }">
          <el-tag :type="stepTag(row)">{{ stepText(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="产物大小" width="110">
        <template #default="{ row }">{{ formatSize(row.dumpSizeBytes) }}</template>
      </el-table-column>
      <el-table-column prop="createdAt" label="创建时间" width="170" />
      <el-table-column label="操作" width="260" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click.stop="showDetail(row)">进度</el-button>
          <el-button v-if="!row.taskId" size="small" link type="success" @click.stop="startTask(row)">启动</el-button>
          <el-button v-if="isActive(row)" size="small" link type="danger" @click.stop="cancel(row)">取消</el-button>
          <el-button v-if="canRetry(row)" size="small" link type="warning" @click.stop="retry(row)">重试</el-button>
          <el-button v-if="row.step === 'DONE'" size="small" link type="success" @click.stop="openVerify(row)">发起校验</el-button>
          <el-button v-if="row.taskId && taskDone(row)" size="small" link type="primary" @click.stop="goVerify(row)">校验结果</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-card v-if="detail" class="detail-card">
      <template #header>
        <div class="detail-header">
          <span>迁移任务 #{{ detail.id }}（schema: {{ detail.schemaName }}）</span>
          <el-tag :type="stepTag(detail)">{{ stepLabel(detail) }}</el-tag>
          <span v-if="detail.taskId" class="muted">关联任务 #{{ detail.taskId }} / {{ detail.taskStatus }}</span>
          <el-tag v-if="detail.processAlive" type="success" effect="plain" size="small">进程存活</el-tag>
        </div>
      </template>

      <div class="meta-grid">
        <div>并行度：{{ detail.parallelism }}</div>
        <div>覆盖模式：{{ detail.cleanBeforeRestore ? '是（清空目标表后导入）' : '否' }}</div>
        <div>dump 时间：{{ detail.dumpStartedAt || '-' }} ~ {{ detail.dumpFinishedAt || '-' }}</div>
        <div>restore 时间：{{ detail.restoreStartedAt || '-' }} ~ {{ detail.restoreFinishedAt || '-' }}</div>
        <div>产物大小：{{ formatSize(detail.dumpSizeBytes) }}</div>
      </div>
      <div v-if="detail.taskError" class="error-box">错误：{{ detail.taskError }}</div>

      <div class="actions">
        <el-button v-if="isActive(detail)" size="small" type="danger" @click="cancel(detail)">取消任务</el-button>
        <el-button v-if="canRetry(detail)" size="small" type="warning" @click="retry(detail)">断点重试</el-button>
        <el-button v-if="detail.taskId" size="small" type="primary" @click="openVerify(detail)">发起一致性校验</el-button>
      </div>

      <el-tabs v-model="activeTab">
        <el-tab-pane label="表级进度" name="tables">
          <div class="table-filters">
            <el-input
              v-model="progressKeyword"
              clearable
              placeholder="输入表名搜索"
              style="width: 220px"
            />
            <el-select v-model="progressStatus" clearable placeholder="全部状态" style="width: 170px">
              <el-option label="待处理 (PENDING)" value="PENDING" />
              <el-option label="已完成 (DONE)" value="DONE" />
              <el-option label="失败 (FAILED)" value="FAILED" />
              <el-option label="未知 (UNKNOWN)" value="UNKNOWN" />
            </el-select>
            <span class="muted">共 {{ tables.length }} 张表，匹配 {{ filteredProgressTables.length }} 张</span>
          </div>
          <el-table :data="pagedProgressTables" border size="small">
            <el-table-column prop="tableName" label="表名" min-width="140" />
            <el-table-column prop="sourceRows" label="源库行数" width="110" />
            <el-table-column label="估算大小" width="110">
              <template #default="{ row }">{{ formatSize(row.sourceSizeBytes) }}</template>
            </el-table-column>
            <el-table-column label="dump 状态" width="110">
              <template #default="{ row }"><el-tag size="small" :type="stateTag(row.dumpStatus)">{{ row.dumpStatus }}</el-tag></template>
            </el-table-column>
            <el-table-column label="restore 状态" width="110">
              <template #default="{ row }"><el-tag size="small" :type="stateTag(row.restoreStatus)">{{ row.restoreStatus }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="error" label="错误" min-width="200" show-overflow-tooltip />
            <el-table-column label="操作" width="110" fixed="right">
              <template #default="{ row }">
                <el-button size="small" link type="warning" @click.stop="retryTable(detail, row)">单表重导</el-button>
              </template>
            </el-table-column>
          </el-table>
          <el-pagination
            class="progress-pager"
            layout="total, prev, pager, next"
            :total="filteredProgressTables.length"
            :page-size="progressPageSize"
            :current-page="progressPage"
            @current-change="(p) => { progressPage = p }"
          />
        </el-tab-pane>
        <el-tab-pane label="dump 日志" name="dump">
          <pre class="log-box">{{ dumpLog }}</pre>
        </el-tab-pane>
        <el-tab-pane label="restore 日志" name="restore">
          <pre class="log-box">{{ restoreLog }}</pre>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 新建迁移任务 -->
    <el-dialog v-model="createVisible" title="新建迁移任务" width="560px">
      <el-form label-width="110px">
        <el-form-item label="源库连接" required>
          <el-select v-model="createForm.sourceConnId" style="width: 100%" placeholder="选择源库连接">
            <el-option v-for="c in connections" :key="c.id" :label="c.name + '（' + c.host + ':' + c.port + '）'" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="目标库连接" required>
          <el-select v-model="createForm.targetConnId" style="width: 100%" placeholder="选择目标库连接">
            <el-option v-for="c in connections" :key="c.id" :label="c.name + '（' + c.host + ':' + c.port + '）'" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="schema" required>
          <el-input v-model="createForm.schemaName" placeholder="要迁移的 schema 名称" />
        </el-form-item>
        <el-form-item label="迁移表">
          <div class="table-picker">
            <div class="table-picker-toolbar">
              <el-input
                v-model="tableKeyword"
                clearable
                placeholder="输入表名关键字模糊搜索，可多次搜索，已选表不会清空"
              />
              <el-button size="small" :loading="tablesLoading" @click="loadSourceTables">刷新表列表</el-button>
              <el-upload
                ref="excelUploadRef"
                accept=".xls,.xlsx"
                :show-file-list="false"
                :auto-upload="false"
                :on-change="handleExcelChange"
              >
                <el-button size="small" :loading="excelImporting">上传 Excel 选表</el-button>
              </el-upload>
            </div>
            <div class="table-picker-meta">
              <span>已选 {{ selectedTables.length }} 张</span>
              <span v-if="sourceTables.length" class="muted">
                源库共 {{ sourceTables.length }} 张表，当前匹配 {{ filteredTables.length }} 张
              </span>
              <el-button v-if="selectedTables.length" size="small" link type="danger" @click="selectedTables = []">
                清空已选
              </el-button>
            </div>
            <div v-if="selectedTables.length" class="selected-tags">
              <el-tag v-for="t in selectedTables" :key="t" size="small" closable @close="removeSelected(t)">
                {{ t }}
              </el-tag>
            </div>
            <div class="table-list" v-loading="tablesLoading">
              <div v-if="tablesError" class="error-box">{{ tablesError }}</div>
              <div v-else-if="!sourceTables.length" class="muted table-tip">
                请先选择源库连接并填写 schema，系统将自动加载源库表列表
              </div>
              <div v-else-if="!filteredTables.length" class="muted table-tip">
                未匹配到表名包含 “{{ tableKeyword }}” 的表
              </div>
              <div
                v-for="t in filteredTables"
                :key="t.tableName"
                class="table-row"
                @click="toggleTable(t.tableName)"
              >
                <el-checkbox
                  :model-value="selectedTables.includes(t.tableName)"
                  @click.stop
                  @change="toggleTable(t.tableName)"
                />
                <span class="table-name">{{ t.tableName }}</span>
                <span class="muted">{{ formatSize(t.sizeBytes) }}</span>
              </div>
            </div>
            <div class="muted table-tip">不勾选任何表时默认迁移该 schema 下全部表</div>
          </div>
        </el-form-item>
        <el-form-item label="并行度">
          <el-input-number v-model="createForm.parallelism" :min="1" :max="16" />
          <span class="hint">对应 -j 参数</span>
        </el-form-item>
        <el-form-item label="覆盖模式">
          <el-switch v-model="createForm.cleanBeforeRestore" />
          <span class="hint">开启后 restore 前先清空目标表数据再导入，目标表已有数据将被源库数据替换；二阶段始终以源库为准，不合并旧数据</span>
        </el-form-item>
      </el-form>

      <div v-if="precheckItems.length" class="precheck-box">
        <div class="precheck-title" :class="{ fail: !precheckPassed }">
          预检结果：{{ precheckPassed ? '全部通过' : '未通过' }}
        </div>
        <div v-for="item in precheckItems" :key="item.check" class="precheck-item">
          <el-tag size="small" :type="item.passed ? 'success' : 'danger'">{{ item.check }}</el-tag>
          <span>{{ item.detail }}</span>
        </div>
      </div>

      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">预检并创建</el-button>
      </template>
    </el-dialog>

    <!-- 发起校验 -->
    <el-dialog v-model="verifyVisible" title="发起一致性校验" width="520px">
      <el-form label-width="110px">
        <el-form-item label="checksum 表">
          <el-input v-model="verifyForm.checksumText" placeholder="留空则默认按大小取前 N 张表；多个表名英文逗号分隔" />
        </el-form-item>
        <el-form-item label="抽样比例">
          <el-input-number v-model="verifyForm.sampleRatio" :min="0.01" :max="1" :step="0.1" :precision="2" />
          <span class="hint">数值主键按分片抽样；1 表示全部分片</span>
        </el-form-item>
        <el-form-item label="分片数">
          <el-input-number v-model="verifyForm.shardCount" :min="1" :max="64" />
        </el-form-item>
        <el-form-item label="TopN 大表">
          <el-input-number v-model="verifyForm.topN" :min="1" :max="100" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="verifyVisible = false">取消</el-button>
        <el-button type="primary" :loading="verifying" @click="submitVerify">开始校验</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRouter } from 'vue-router'
import {
  createMigrateTask, getMigrateLog, getMigrateProgress, importExcelTables, listMigrateTasks,
  listSourceTables, retryMigrateTable, retryMigrateTask, startMigrateTask
} from '../api/migrate'
import { createVerifyTask } from '../api/verify'
import { listConnections } from '../api/connection'
import { cancelTask } from '../api/task'

const router = useRouter()
const tasks = ref([])
const connections = ref([])
const loading = ref(false)
const detail = ref(null)
const tables = ref([])
const progressKeyword = ref('')
const progressStatus = ref('')
const progressPage = ref(1)
const progressPageSize = 20
const dumpLog = ref('')
const restoreLog = ref('')
const activeTab = ref('tables')
const dumpOffset = ref(0)
const restoreOffset = ref(0)
const createVisible = ref(false)
const creating = ref(false)
const precheckItems = ref([])
const precheckPassed = ref(false)
const verifyVisible = ref(false)
const verifying = ref(false)
const verifyMigrateTaskId = ref(null)
const sourceTables = ref([])
const selectedTables = ref([])
const tableKeyword = ref('')
const tablesLoading = ref(false)
const tablesError = ref('')
const excelImporting = ref(false)
const excelUploadRef = ref(null)
const createForm = reactive({
  sourceConnId: null, targetConnId: null, schemaName: '',
  parallelism: 8, cleanBeforeRestore: true
})
const verifyForm = reactive({ checksumText: '', sampleRatio: 0.1, shardCount: 8, topN: 5 })

let pollTimer = null
let tableLoadTimer = null
let tableReqSeq = 0

const connMap = computed(() => Object.fromEntries(connections.value.map((c) => [c.id, c.name])))
const connName = (id) => connMap.value[id] || ('#' + id)
const filteredTables = computed(() => {
  const terms = tableKeyword.value.trim().toLowerCase().split(/\s+/).filter(Boolean)
  if (!terms.length) return sourceTables.value
  return sourceTables.value.filter((t) => {
    const name = String(t.tableName).toLowerCase()
    return terms.every((k) => name.includes(k))
  })
})

function tableState(row) {
  if (row.dumpStatus === 'FAILED' || row.restoreStatus === 'FAILED') return 'FAILED'
  if (row.restoreStatus === 'UNKNOWN') return 'UNKNOWN'
  if (row.dumpStatus === 'DONE' && row.restoreStatus === 'DONE') return 'DONE'
  return 'PENDING'
}
const filteredProgressTables = computed(() => {
  const kw = progressKeyword.value.trim().toLowerCase()
  const st = progressStatus.value
  return tables.value.filter((t) => {
    if (kw && !String(t.tableName || '').toLowerCase().includes(kw)) return false
    if (st && tableState(t) !== st) return false
    return true
  })
})
const pagedProgressTables = computed(() => {
  const start = (progressPage.value - 1) * progressPageSize
  return filteredProgressTables.value.slice(start, start + progressPageSize)
})
watch([progressKeyword, progressStatus], () => {
  progressPage.value = 1
})
watch(() => filteredProgressTables.value.length, (len) => {
  const maxPage = Math.max(1, Math.ceil(len / progressPageSize))
  if (progressPage.value > maxPage) progressPage.value = maxPage
})

function formatSize(bytes) {
  if (bytes === null || bytes === undefined) return '-'
  const n = Number(bytes)
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  if (n < 1024 * 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + ' MB'
  return (n / 1024 / 1024 / 1024).toFixed(2) + ' GB'
}

function isActive(row) {
  return row && (row.taskStatus === 'RUNNING' || row.taskStatus === 'PENDING' || row.status === 'RUNNING' || row.status === 'PENDING')
}
function canRetry(row) {
  const s = row.taskStatus || row.status
  return row.taskId && (s === 'FAILED' || s === 'CANCELLED')
}
function taskDone(row) {
  return row.taskStatus === 'COMPLETED' || row.status === 'COMPLETED'
}
const stepText = (row) => {
  if (row.taskStatus === 'CANCELLED') return '已取消'
  if (row.taskStatus === 'FAILED') return '失败'
  if (row.taskStatus === 'RUNNING' || row.taskStatus === 'PENDING') return '执行中'
  return ({ PRECHECK: '待启动', DUMPING: 'dump 中', RESTORING: 'restore 中', DONE: '已完成' })[row.step] || row.step || '-'
}
const stepLabel = (d) => stepText(d)
const stepTag = (row) => {
  if (row.taskStatus === 'FAILED' || row.step === 'FAILED') return 'danger'
  if (row.taskStatus === 'CANCELLED' || row.step === 'CANCELLED') return 'warning'
  if (isActive(row)) return 'primary'
  if (row.step === 'DONE') return 'success'
  return 'info'
}
const stateTag = (s) => ({ DONE: 'success', FAILED: 'danger', UNKNOWN: 'warning', PENDING: 'info', RUNNING: 'primary' }[s] || 'info')

async function load() {
  loading.value = true
  try {
    tasks.value = await listMigrateTasks()
    connections.value = await listConnections()
    if (detail.value) {
      const fresh = tasks.value.find((t) => t.id === detail.value.id)
      if (fresh) detail.value = { ...detail.value, ...fresh }
    }
  } finally {
    loading.value = false
  }
}

function toggleTable(name) {
  const idx = selectedTables.value.indexOf(name)
  if (idx >= 0) selectedTables.value.splice(idx, 1)
  else selectedTables.value.push(name)
}

function removeSelected(name) {
  selectedTables.value = selectedTables.value.filter((t) => t !== name)
}

async function loadSourceTables() {
  const connId = createForm.sourceConnId
  const schema = createForm.schemaName.trim()
  if (!connId || !schema) {
    sourceTables.value = []
    tablesError.value = ''
    return
  }
  const seq = ++tableReqSeq
  tablesLoading.value = true
  tablesError.value = ''
  try {
    const rows = await listSourceTables(connId, schema)
    if (seq !== tableReqSeq) return
    sourceTables.value = rows || []
    const names = new Set(sourceTables.value.map((t) => t.tableName))
    selectedTables.value = selectedTables.value.filter((t) => names.has(t))
  } catch (e) {
    if (seq !== tableReqSeq) return
    sourceTables.value = []
    tablesError.value = (e && e.message) || '加载源库表列表失败'
  } finally {
    if (seq === tableReqSeq) tablesLoading.value = false
  }
}

async function handleExcelChange(uploadFile) {
  const raw = uploadFile && uploadFile.raw
  if (!raw) return
  if (!createForm.sourceConnId) {
    ElMessage.warning('请先选择源库连接')
    excelUploadRef.value?.clearFiles?.()
    return
  }
  const schema = createForm.schemaName.trim()
  if (!schema) {
    ElMessage.warning('请先填写 schema')
    excelUploadRef.value?.clearFiles?.()
    return
  }
  if (!/\.(xls|xlsx)$/i.test(raw.name || '')) {
    ElMessage.warning('仅支持 .xls 或 .xlsx 格式的 Excel 文件')
    excelUploadRef.value?.clearFiles?.()
    return
  }
  excelImporting.value = true
  try {
    const res = await importExcelTables(raw, createForm.sourceConnId, schema)
    const matched = res.matched || []
    const ignored = res.ignored || []
    selectedTables.value = [...matched]
    if (ignored.length) {
      const preview = ignored.slice(0, 5).join('、')
      ElMessage.warning(`已勾选匹配的 ${matched.length} 张表，忽略 ${ignored.length} 个未匹配项：${preview}${ignored.length > 5 ? ' 等' : ''}`)
    } else {
      ElMessage.success(`已勾选匹配的 ${matched.length} 张表`)
    }
  } catch (e) {
    // 错误提示已由 axios 拦截器统一展示
  } finally {
    excelImporting.value = false
    excelUploadRef.value?.clearFiles?.()
  }
}

function scheduleLoadTables(resetSelection) {
  if (tableLoadTimer) {
    clearTimeout(tableLoadTimer)
    tableLoadTimer = null
  }
  if (resetSelection) {
    sourceTables.value = []
    selectedTables.value = []
    tableKeyword.value = ''
    tablesError.value = ''
    tableReqSeq++
  }
  tableLoadTimer = setTimeout(() => {
    tableLoadTimer = null
    loadSourceTables()
  }, 400)
}

watch(
  () => [createForm.sourceConnId, createForm.schemaName],
  ([connId, schema], oldVal) => {
    const oldConn = oldVal ? oldVal[0] : undefined
    const oldSchema = oldVal ? oldVal[1] : undefined
    const changed = connId !== oldConn || schema !== oldSchema
    if (!changed) return
    if (!connId || !String(schema || '').trim()) {
      scheduleLoadTables(true)
      return
    }
    scheduleLoadTables(true)
  }
)

function openCreate() {
  createForm.sourceConnId = null
  createForm.targetConnId = null
  createForm.schemaName = ''
  createForm.parallelism = 8
  createForm.cleanBeforeRestore = true
  sourceTables.value = []
  selectedTables.value = []
  tableKeyword.value = ''
  tablesError.value = ''
  precheckItems.value = []
  precheckPassed.value = false
  createVisible.value = true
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
  if (!createForm.schemaName.trim()) {
    ElMessage.warning('请填写 schema')
    return
  }
  creating.value = true
  try {
    const res = await createMigrateTask({
      sourceConnId: createForm.sourceConnId,
      targetConnId: createForm.targetConnId,
      schemaName: createForm.schemaName.trim(),
      selectedTables: [...selectedTables.value],
      excludedTables: [],
      parallelism: createForm.parallelism,
      cleanBeforeRestore: createForm.cleanBeforeRestore
    })
    precheckItems.value = res.items || []
    precheckPassed.value = true
    ElMessage.success('预检通过，迁移任务已创建')
    createVisible.value = false
    await load()
    await showDetail({ id: res.migrateTaskId })
  } catch (e) {
    if (e && e.code === 4001 && e.data && e.data.items) {
      precheckItems.value = e.data.items
      precheckPassed.value = false
    }
  } finally {
    creating.value = false
  }
}

async function startTask(row) {
  await startMigrateTask(row.id)
  ElMessage.success('迁移任务已启动')
  await load()
  await showDetail(row)
}

async function retry(row) {
  await retryMigrateTask(row.id)
  ElMessage.success('已提交断点重试')
  await load()
  await showDetail(row)
}

async function retryTable(row, tableRow) {
  try {
    await ElMessageBox.confirm(`确认重新 dump 并导入表 ${tableRow.tableName}？`, '单表重导', { type: 'warning' })
  } catch {
    return
  }
  await retryMigrateTable(row.id, tableRow.tableName)
  ElMessage.success('单表重导已提交')
  await load()
  await showDetail(row)
}

async function cancel(row) {
  const taskId = row.taskId || detail.value?.taskId
  if (!taskId) return
  await cancelTask(taskId)
  ElMessage.success('已请求取消')
  await load()
}

function openVerify(row) {
  verifyMigrateTaskId.value = row.id
  verifyForm.checksumText = ''
  verifyForm.sampleRatio = 0.1
  verifyForm.shardCount = 8
  verifyForm.topN = 5
  verifyVisible.value = true
}

async function submitVerify() {
  verifying.value = true
  try {
    const checksumTables = verifyForm.checksumText.split(',').map((s) => s.trim()).filter(Boolean)
    const res = await createVerifyTask({
      migrateTaskId: verifyMigrateTaskId.value,
      checksumTables,
      sampleRatio: verifyForm.sampleRatio,
      shardCount: verifyForm.shardCount,
      topN: verifyForm.topN
    })
    ElMessage.success('校验任务已提交')
    verifyVisible.value = false
    router.push({ path: '/verify', query: { verifyTaskId: res.verifyTaskId } })
  } finally {
    verifying.value = false
  }
}

function goVerify(row) {
  router.push({ path: '/verify', query: { migrateTaskId: row.id } })
}

async function showDetail(row) {
  stopPolling()
  detail.value = { ...row }
  tables.value = []
  progressKeyword.value = ''
  progressStatus.value = ''
  progressPage.value = 1
  dumpLog.value = ''
  restoreLog.value = ''
  dumpOffset.value = 0
  restoreOffset.value = 0
  activeTab.value = 'tables'
  await refreshDetail()
  startPollingIfNeeded()
}

async function refreshDetail() {
  if (!detail.value) return
  const id = detail.value.id
  const prog = await getMigrateProgress(id)
  if (!detail.value || detail.value.id !== id) return
  detail.value = { ...detail.value, ...prog }
  tables.value = prog.tables || []
  await loadLogs()
}

async function loadLogs() {
  if (!detail.value) return
  const id = detail.value.id
  try {
    const d = await getMigrateLog(id, 'dump', dumpOffset.value)
    if (d.content) {
      dumpLog.value += d.content
    }
    dumpOffset.value = d.offset
  } catch (e) { /* 日志文件尚未创建 */ }
  try {
    const r = await getMigrateLog(id, 'restore', restoreOffset.value)
    if (r.content) {
      restoreLog.value += r.content
    }
    restoreOffset.value = r.offset
  } catch (e) { /* 日志文件尚未创建 */ }
}

function startPollingIfNeeded() {
  if (!detail.value) return
  if (isActive(detail.value) || detail.value.step === 'DUMPING' || detail.value.step === 'RESTORING') {
    if (!pollTimer) pollTimer = setInterval(pollOnce, 2000)
  }
}

async function pollOnce() {
  if (!detail.value) return
  const wasActive = isActive(detail.value)
  try {
    await refreshDetail()
    if (wasActive && !isActive(detail.value)) {
      stopPolling()
      await load()
    } else if (!isActive(detail.value)) {
      stopPolling()
    }
  } catch (e) {
    stopPolling()
  }
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

watch(activeTab, () => {
  // 切换日志标签时增量拉取一次
  loadLogs()
})

onMounted(async () => {
  await load()
  const qid = router.currentRoute.value.query.id
  if (qid) {
    const row = tasks.value.find((t) => String(t.id) === String(qid)) || { id: Number(qid) }
    showDetail(row)
  }
})
onUnmounted(() => {
  stopPolling()
  if (tableLoadTimer) clearTimeout(tableLoadTimer)
})
</script>

<style scoped>
.toolbar { margin-bottom: 12px; }
.detail-card { margin-top: 16px; }
.detail-header { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.muted { color: #909399; font-size: 13px; }
.meta-grid { display: grid; grid-template-columns: repeat(2, minmax(260px, 1fr)); gap: 6px 16px; font-size: 13px; color: #606266; margin-bottom: 12px; }
.actions { margin-bottom: 12px; display: flex; gap: 8px; }
.error-box { color: #f56c6c; background: #fef0f0; padding: 8px 12px; border-radius: 4px; margin-bottom: 12px; word-break: break-all; }
.log-box { min-height: 160px; max-height: 360px; overflow: auto; background: #1e1e1e; color: #d4d4d4; padding: 8px 12px; border-radius: 4px; font-family: Consolas, monospace; font-size: 12px; white-space: pre-wrap; margin: 0; }
.hint { margin-left: 10px; color: #909399; font-size: 12px; }
.precheck-box { border: 1px solid #e4e7ed; border-radius: 4px; padding: 10px 12px; margin-top: 8px; max-height: 220px; overflow: auto; }
.precheck-title { font-weight: bold; margin-bottom: 8px; color: #67c23a; }
.precheck-title.fail { color: #f56c6c; }
.precheck-item { display: flex; gap: 8px; align-items: flex-start; font-size: 12px; margin-bottom: 6px; }
.table-filters { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 10px; }
.progress-pager { margin-top: 12px; justify-content: flex-end; }
.table-picker { width: 100%; }
.table-picker-toolbar { display: flex; gap: 8px; align-items: center; }
.table-picker-meta { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-top: 6px; font-size: 12px; color: #606266; }
.selected-tags { display: flex; flex-wrap: wrap; gap: 4px; margin-top: 6px; max-height: 72px; overflow: auto; }
.table-list { margin-top: 8px; max-height: 220px; overflow: auto; border: 1px solid #ebeef5; border-radius: 4px; padding: 2px 8px; }
.table-row { display: flex; align-items: center; gap: 8px; padding: 4px 0; cursor: pointer; }
.table-row:hover { background: #f5f7fa; }
.table-name { flex: 1; font-size: 13px; word-break: break-all; }
.table-tip { padding: 4px 0; }
</style>
