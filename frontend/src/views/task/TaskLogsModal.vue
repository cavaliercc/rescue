<template>
  <el-dialog v-model="visible" title="任务执行日志" width="840px" destroy-on-close append-to-body>
    <!-- 金字塔结论先行：顶层统计与最新异常摘录 -->
    <div class="logs-bar">
      <div class="logs-task">
        <span class="rc-eyebrow">TASK</span>
        <span class="rc-mono logs-task-id">{{ taskId }}</span>
        <span class="rc-badge rc-badge--running">成功 {{ okCount }}</span>
        <span v-if="failCount > 0" class="rc-badge rc-badge--danger">失败 {{ failCount }}</span>
      </div>
      <div class="logs-ops">
        <el-checkbox v-model="onlyFail" size="small">仅看失败</el-checkbox>
        <el-button size="small" @click="fetchLogs" :loading="loading">刷新</el-button>
      </div>
    </div>

    <div v-if="latestFail" class="logs-verdict">
      <el-icon><WarningFilled /></el-icon>
      <span>最近异常（#{{ latestFail.seq }} · {{ latestFail.timestamp }}）：{{ latestFail.responseMsg || '上报失败' }}</span>
    </div>

    <el-table :data="visibleLogs" border stripe max-height="400" v-loading="loading" size="small">
      <el-table-column prop="seq" label="序号" width="70" align="center" />
      <el-table-column prop="timestamp" label="时间" width="160" />
      <el-table-column label="坐标 (经度, 纬度)" width="200">
        <template #default="{ row }">
          <span class="rc-mono">{{ row.lon }}, {{ row.lat }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="success" label="状态" width="90" align="center">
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
import { computed, ref, watch } from 'vue'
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
const onlyFail = ref(false)
watch(() => props.modelValue, (val) => {
  visible.value = val
  if (val && props.taskId) {
    currentPage.value = 1
    onlyFail.value = false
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

const okCount = computed(() => logs.value.filter((l) => l.success).length)
const failCount = computed(() => logs.value.filter((l) => !l.success).length)
const latestFail = computed(() => logs.value.find((l) => !l.success) || null)
const visibleLogs = computed(() => (onlyFail.value ? logs.value.filter((l) => !l.success) : logs.value))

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
  display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap;
  margin-bottom: 12px; padding-bottom: 12px;
  border-bottom: 1px solid var(--rc-border);
}
.logs-task { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.logs-task-id { font-size: 14px; font-weight: 700; color: var(--rc-text); }
.logs-ops { display: flex; align-items: center; gap: 12px; }
.logs-verdict {
  display: flex; align-items: center; gap: 8px;
  margin-bottom: 12px; padding: 8px 12px; border-radius: 10px;
  background: var(--rc-danger-soft);
  border: 1px solid color-mix(in srgb, var(--rc-danger) 35%, transparent);
  color: var(--rc-danger); font-size: 12px; font-weight: 600;
}
.logs-pager { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
