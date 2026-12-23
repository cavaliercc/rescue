<!-- 最近几条位置上报 -->
<template>
  <el-card shadow="never">
    <template #header>
      <span class="font-semibold text-rc-1">上报日志</span>
      <span class="text-xs text-rc-3 ml-2">最新5条，共 {{ total }} 次</span>
    </template>

    <el-table :data="logs" size="small" :row-class-name="rowClass" empty-text="暂无日志">
      <el-table-column label="时间" width="90">
        <template #default="{ row }">
          <span class="text-xs font-mono">{{ row.timestamp?.slice(11, 19) || '-' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="经纬度" min-width="140">
        <template #default="{ row }">
          <span class="text-xs font-mono">{{ row.lon }}, {{ row.lat }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="60" align="center">
        <template #default="{ row }">
          <el-tag :type="row.success ? 'success' : 'danger'" size="small">
            {{ row.success ? '成功' : '失败' }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<script setup lang="ts">
import type { ReportLog } from '@/types/task'

defineProps<{ logs: ReportLog[]; total: number }>()

const rowClass = ({ row }: { row: ReportLog }) => (row.success ? '' : 'log-row-error')
</script>

<style>
.log-row-error td {
  background-color: var(--rc-danger-soft) !important;
  color: var(--rc-danger) !important;
}
</style>
