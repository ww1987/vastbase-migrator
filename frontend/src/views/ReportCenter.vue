<template>
  <div>
    <div class="toolbar">
      <span class="label">报告类型：</span>
      <el-select v-model="typeFilter" style="width: 160px" placeholder="全部类型" clearable @change="load">
        <el-option label="比对报告 (COMPARE)" value="COMPARE" />
        <el-option label="迁移校验报告 (MIGRATE)" value="MIGRATE" />
      </el-select>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-table :data="reports" v-loading="loading" border>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="taskId" label="关联任务" width="110" />
      <el-table-column prop="type" label="类型" width="110">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ row.type }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="fileName" label="文件名" min-width="260" />
      <el-table-column prop="createdAt" label="生成时间" width="160" />
      <el-table-column label="操作" width="110" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" link @click="download(row)">下载</el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="!loading && !reports.length" description="暂无报告" />
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import http from '../api/http'

const reports = ref([])
const loading = ref(false)
const typeFilter = ref('')

async function load() {
  loading.value = true
  try {
    reports.value = await http.get('/reports', { params: typeFilter.value ? { type: typeFilter.value } : {} })
  } finally {
    loading.value = false
  }
}

/** 下载接口直接返回 HTML 文件流（非统一响应包），新窗口打开由浏览器下载/展示 */
function download(row) {
  window.open(`/api/reports/${row.id}/download`, '_blank')
}

onMounted(load)
</script>

<style scoped>
.toolbar { display: flex; align-items: center; gap: 12px; margin-bottom: 12px; }
.label { color: #606266; }
</style>
