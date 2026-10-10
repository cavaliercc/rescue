<template>
  <el-dialog v-model="visible" title="任务执行日志" width="800px" destroy-on-close append-to-body>
    <div class="logs-bar">
      <div class="logs-task">
        <span class="rc-eyebrow">TASK</span>
        <span class="rc-mono logs-task-id">{{ taskId }}</span>
      </div>
      <el-button size="small" @click="fetchLogs" :loading="loading">刷新</el-button>
    </div>

    <el-table :data="logs" border stripe max-height="400" v-loading="loading" size="small">
      <el-table-column prop="seq" label="序号" width="70" align="center" />
      <el-table-column prop="timestamp" label="时间" width="160" />
      <el-table-column label="坐标 (经度, 纬度)" width="200">
        <template #default="{ row }">
          {{ row.lon }}, {{ row.lat }}
        </template>
      </el-table-column>
      <el-table-column prop="success" label="状态" width="100" align="center">
        <template #default="{ row }">
          <el-tag :type="row.success ? 'success' : 'danger'" size="small">
            {{ row.success ? '成功' : '失败' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="responseMsg" label="响应信息" show-overflow-tooltip />
    </el-table>
    
    <div class="logs-pager">
      <el-pagination
        v-model:current-page="currentPage"
        v-model:page-size="pageSize"
        :total="total"
        layout="total, sizes, prev, pager, next"
        :page-sizes="[10, 20, 50]"
        @current-change="fetchLogs"
        @size-change="fetchLogs"
      />
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { taskApi } from '@/api/task'
import type { ReportLog } from '@/types/task'

const props = defineProps<{
  modelValue: boolean
  taskId: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
}>()

const visible = ref(props.modelValue)
watch(() => props.modelValue, (val) => {
  visible.value = val
  if (val && props.taskId) {
    currentPage.value = 1
    fetchLogs()
  }
})

watch(visible, (val) => {
  emit('update:modelValue', val)
})

const loading = ref(false)
const logs = ref<ReportLog[]>([])
const currentPage = ref(1)
const pageSize = ref(20)
const total = ref(0)

async function fetchLogs() {
  if (!props.taskId) return
  loading.value = true
  try {
    const res = await taskApi.getLogs(props.taskId, currentPage.value, pageSize.value)
    logs.value = res.logs
    total.value = res.total
  } catch (error) {
    console.error('Failed to fetch logs:', error)
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.logs-bar {
  display: flex; align-items: center; justify-content: space-between;
  margin-bottom: 16px; padding-bottom: 12px;
  border-bottom: 1px solid var(--rc-border);
}
.logs-task { display: flex; align-items: center; gap: 10px; }
.logs-task-id { font-size: 14px; font-weight: 700; color: var(--rc-text); }
.logs-pager { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
