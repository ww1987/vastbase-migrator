<template>
  <div>
    <div class="toolbar">
      <span class="label">复检任务：</span>
      <el-select v-model="recheckId" style="width: 320px" placeholder="选择已完成的复检任务" @change="loadView">
        <el-option
          v-for="t in recheckTasks"
          :key="t.id"
          :label="`#${t.id}（复检原任务 #${t.recheckOf}）`"
          :value="t.id"
        />
      </el-select>
    </div>

    <el-empty v-if="recheckId && !view" description="选择复检任务查看闭环结果" />

    <template v-if="view">
      <el-alert
        v-if="view.closed"
        title="闭环完成：原差异已全部解决，复检未发现新差异"
        type="success"
        :closable="false"
        class="banner"
      />
      <el-alert
        v-else
        :title="`闭环进行中：原差异 ${view.originalCount} 条，已解决 ${view.resolvedCount} 条`"
        type="warning"
        :closable="false"
        class="banner"
      />

      <h4>原任务差异（原任务 #{{ view.originalId }}）</h4>
      <el-table :data="view.originalDiffs" border size="small">
        <el-table-column prop="objKey" label="对象" min-width="180" />
        <el-table-column prop="dimension" label="维度" width="110" />
        <el-table-column label="差异类型" width="140">
          <template #default="{ row }">{{ diffText(row.diffType) }}</template>
        </el-table-column>
        <el-table-column label="复检结果" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.resolved" type="success" size="small">已解决</el-tag>
            <el-tag v-else type="danger" size="small">仍存在</el-tag>
          </template>
        </el-table-column>
      </el-table>

      <h4>复检差异（复检任务 #{{ view.recheckId }}，共 {{ (view.recheckDiffs || []).length }} 条）</h4>
      <el-table :data="view.recheckDiffs" border size="small">
        <el-table-column prop="objKey" label="对象" min-width="180" />
        <el-table-column prop="dimension" label="维度" width="110" />
        <el-table-column label="差异类型" width="140">
          <template #default="{ row }">{{ diffText(row.diffType) }}</template>
        </el-table-column>
      </el-table>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { listCompareTasks, recheckView } from '../api/compare'

const route = useRoute()
const recheckTasks = ref([])
const recheckId = ref(null)
const view = ref(null)

const diffText = (t) => ({
  MISSING_IN_TARGET: '目标库缺失', DEF_MISMATCH: '定义不一致', EXTRA_IN_TARGET: '目标库多余'
}[t] || t)

async function loadContext() {
  const tasks = await listCompareTasks()
  recheckTasks.value = tasks.filter((t) => t.recheckOf && t.status === 'COMPLETED')
  const fromQuery = Number(route.query.compareTaskId)
  if (fromQuery && recheckTasks.value.some((t) => t.id === fromQuery)) {
    recheckId.value = fromQuery
    await loadView()
  }
}

async function loadView() {
  if (!recheckId.value) return
  view.value = await recheckView(recheckId.value)
}

onMounted(loadContext)
</script>

<style scoped>
.toolbar { display: flex; align-items: center; gap: 12px; margin-bottom: 16px; }
.label { color: #606266; }
.banner { margin-bottom: 16px; }
h4 { margin: 16px 0 8px; }
</style>
