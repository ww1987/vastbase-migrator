<template>
  <div>
    <div class="toolbar">
      <el-button type="primary" @click="openCreate">新增连接</el-button>
      <el-button @click="load">刷新</el-button>
      <el-button @click="openToolCheck">验证服务端工具</el-button>
    </div>

    <el-table :data="list" v-loading="loading" border>
      <el-table-column prop="name" label="名称" min-width="120" />
      <el-table-column label="角色" width="90">
        <template #default="{ row }">
          <el-tag :type="row.role === 'SOURCE' ? 'warning' : 'success'">
            {{ row.role === 'SOURCE' ? '源库' : '目标库' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="地址" min-width="160">
        <template #default="{ row }">{{ row.host }}:{{ row.port }}</template>
      </el-table-column>
      <el-table-column prop="database" label="数据库" min-width="110" />
      <el-table-column prop="schema" label="数据库名" width="100" />
      <el-table-column prop="username" label="用户名" width="110" />
      <el-table-column label="密码" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.hasPassword" type="success" effect="plain">已设置</el-tag>
          <el-tag v-else type="info" effect="plain">未设置</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="updatedAt" label="更新时间" width="160" />
      <el-table-column label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" link @click="testRow(row)">测试</el-button>
          <el-button size="small" link @click="openEdit(row)">编辑</el-button>
          <el-button size="small" type="danger" link @click="removeRow(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="dialogVisible" :title="isEdit ? '编辑连接' : '新增连接'" width="520px">
      <el-form :model="form" label-width="90px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" placeholder="连接名称" />
        </el-form-item>
        <el-form-item label="角色" required>
          <el-select v-model="form.role" style="width: 100%">
            <el-option label="源库" value="SOURCE" />
            <el-option label="目标库" value="TARGET" />
          </el-select>
        </el-form-item>
        <el-form-item label="主机" required>
          <el-input v-model="form.host" placeholder="IP 或主机名" />
        </el-form-item>
        <el-form-item label="端口" required>
          <el-input-number v-model="form.port" :min="1" :max="65535" style="width: 100%" />
        </el-form-item>
        <el-form-item label="数据库" required>
          <el-input v-model="form.database" />
        </el-form-item>
        <el-form-item label="数据库名">
          <el-input v-model="form.schema" placeholder="比对的目标数据库名，默认 public" />
        </el-form-item>
        <el-form-item label="用户名" required>
          <el-input v-model="form.username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            :placeholder="isEdit ? '留空表示不修改' : '请输入密码'"
          />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="testResult"
        :title="testResult.connected ? `连接成功：${testResult.driverName}` : '连接失败'"
        :type="testResult.connected ? 'success' : 'error'"
        :closable="false"
        class="test-result"
      >
        <div v-if="testResult.connected">
          <div>版本：{{ testResult.dbVersion || '-' }}</div>
          <div>兼容模式：{{ testResult.dbCompatibility || '-' }}</div>
          <div v-if="testResult.warnings && testResult.warnings.length">
            警告：{{ testResult.warnings.join('；') }}
          </div>
        </div>
      </el-alert>

      <template #footer>
        <el-button @click="testForm" :loading="testing">测试</el-button>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="toolDialogVisible" title="服务端工具验证" width="860px">
      <div class="toolbar" style="display: flex; justify-content: space-between; align-items: center">
        <span>当前平台：{{ toolResult?.platform || '-' }}</span>
        <div>
          <el-button size="small" @click="showPathSettings = !showPathSettings">
            {{ showPathSettings ? '收起部署路径设置' : '设置部署路径' }}
          </el-button>
          <el-button size="small" :loading="toolChecking" @click="runToolCheck">重新验证</el-button>
        </div>
      </div>

      <div v-if="showPathSettings" class="path-setting-box">
        <el-alert type="info" :closable="false" class="path-tip">
          <template #title>设置方法</template>
          <div>1. 填写数据库部署机上 Vastbase 的安装目录（即 <code>GAUSSHOME</code> 目录），例如 <code>/home/vastbase/vastbase</code>。</div>
          <div>2. 程序会自动在该目录下拼接 <code>bin/vb_dump</code>、<code>bin/vb_restore</code>，无需填写具体工具文件路径。</div>
          <div>3. 留空保存则继续按 <code>GAUSSHOME</code> 环境变量 → 内置 <code>tools/平台</code> → 系统 <code>PATH</code> 顺序自动查找。</div>
          <div>4. 点击「保存并验证」后配置会持久化并立即执行 <code>--version</code> 验证；要恢复自动查找，清空输入保存即可。</div>
        </el-alert>
        <el-form :model="pathForm" label-width="160px">
          <el-form-item label="数据库部署路径">
            <el-input
              v-model="pathForm.vastbaseHome"
              clearable
              placeholder="例如：/home/vastbase/vastbase（自动拼接 bin/vb_dump、bin/vb_restore）"
            />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="savingPaths" @click="saveToolHome">保存并验证</el-button>
            <el-button @click="clearPathForm">清空输入</el-button>
          </el-form-item>
        </el-form>
      </div>

      <el-table :data="toolResult?.tools || []" v-loading="toolChecking" border>
        <el-table-column prop="name" label="工具" width="110" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.available ? 'success' : 'danger'">
              {{ row.available ? '可用' : '不可用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="source" label="来源" width="110" />
        <el-table-column prop="path" label="路径" min-width="220" show-overflow-tooltip />
        <el-table-column prop="version" label="版本输出" min-width="180" show-overflow-tooltip />
        <el-table-column prop="message" label="说明" min-width="240" show-overflow-tooltip />
      </el-table>
      <el-alert
        v-if="toolResult && toolResult.tools && toolResult.tools.some((t) => !t.available)"
        title="存在不可用的工具，请按说明检查 GAUSSHOME/显式路径、执行权限或依赖库"
        type="error"
        :closable="false"
        style="margin-top: 12px"
      />
    </el-dialog>
  </div>
</template>

<script setup>
import { h, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createConnection, deleteConnection, listConnections, testConnection, testSavedConnection, updateConnection } from '../api/connection'
import { checkTools, updateVastbaseHome } from '../api/tool'

const list = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const isEdit = ref(false)
const saving = ref(false)
const testing = ref(false)
const testResult = ref(null)
const toolDialogVisible = ref(false)
const toolChecking = ref(false)
const showPathSettings = ref(false)
const savingPaths = ref(false)
const toolResult = ref(null)
const pathForm = reactive({ vastbaseHome: '' })
let editId = null

const emptyForm = () => ({
  name: '',
  role: 'SOURCE',
  host: '',
  port: 5432,
  database: '',
  schema: '',
  username: '',
  password: ''
})
const form = reactive(emptyForm())

async function load() {
  loading.value = true
  try {
    list.value = await listConnections()
  } finally {
    loading.value = false
  }
}

function openCreate() {
  isEdit.value = false
  editId = null
  Object.assign(form, emptyForm())
  testResult.value = null
  dialogVisible.value = true
}

function openEdit(row) {
  isEdit.value = true
  editId = row.id
  Object.assign(form, emptyForm(), {
    name: row.name,
    role: row.role,
    host: row.host,
    port: row.port,
    database: row.database,
    schema: row.schema,
    username: row.username,
    password: ''
  })
  testResult.value = null
  dialogVisible.value = true
}

function validate() {
  if (!form.name || !form.host || !form.database || !form.username) {
    ElMessage.warning('请填写名称、主机、数据库、用户名')
    return false
  }
  if (!isEdit.value && !form.password) {
    ElMessage.warning('新增连接必须填写密码')
    return false
  }
  return true
}

async function testForm() {
  if (!form.host || !form.database || !form.username) {
    ElMessage.warning('请先填写主机、数据库、用户名')
    return
  }
  testing.value = true
  try {
    testResult.value = await testConnection({ ...form })
  } catch (e) {
    testResult.value = null
  } finally {
    testing.value = false
  }
}

async function save() {
  if (!validate()) return
  saving.value = true
  try {
    if (isEdit.value) {
      await updateConnection(editId, { ...form, password: form.password || null })
      ElMessage.success('保存成功')
    } else {
      await createConnection({ ...form })
      ElMessage.success('新增成功')
    }
    dialogVisible.value = false
    await load()
  } finally {
    saving.value = false
  }
}

async function removeRow(row) {
  try {
    await ElMessageBox.confirm(`确认删除连接「${row.name}」？`, '删除确认', { type: 'warning' })
  } catch {
    return
  }
  await deleteConnection(row.id)
  ElMessage.success('已删除')
  await load()
}

/** 行内测试：使用已保存的连接信息（服务端解密密码） */
async function testRow(row) {
  try {
    const r = await testSavedConnection(row.id)
    if (r && r.connected) {
      const lines = [
        `驱动：${r.driverName || '-'}`,
        `版本：${r.dbVersion || '-'}`,
        `兼容模式：${r.dbCompatibility || '-'}`
      ]
      if (r.warnings && r.warnings.length) lines.push(`警告：${r.warnings.join('；')}`)
      ElMessageBox.alert(h('div', lines.map((line) => h('div', line))), `${row.name} 连接成功`, { type: 'success' })
    } else {
      ElMessage.warning('连接未成功，请检查连接信息')
    }
  } catch (e) {
    // 失败分类信息由 http 拦截器统一弹出
  }
}

function openToolCheck() {
  toolDialogVisible.value = true
  showPathSettings.value = false
  runToolCheck()
}

function syncPathForm(result) {
  pathForm.vastbaseHome = result?.vastbaseHome || ''
}

async function runToolCheck() {
  toolChecking.value = true
  try {
    toolResult.value = await checkTools()
    syncPathForm(toolResult.value)
  } catch (e) {
    toolResult.value = null
  } finally {
    toolChecking.value = false
  }
}

async function saveToolHome() {
  savingPaths.value = true
  try {
    toolResult.value = await updateVastbaseHome({
      vastbaseHome: pathForm.vastbaseHome
    })
    syncPathForm(toolResult.value)
    ElMessage.success('部署路径已保存并完成验证')
  } catch (e) {
    // 校验失败信息由 http 拦截器统一弹出
  } finally {
    savingPaths.value = false
  }
}

function clearPathForm() {
  pathForm.vastbaseHome = ''
}

onMounted(load)
</script>

<style scoped>
.toolbar { margin-bottom: 12px; }
.path-setting-box {
  border: 1px solid #ebeef5;
  border-radius: 4px;
  padding: 12px 16px 4px;
  margin-bottom: 12px;
  background: #fafafa;
}
.path-tip { margin-bottom: 12px; }
.path-tip div { line-height: 1.8; }
.test-result { margin-top: 8px; }
</style>
