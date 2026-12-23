<!-- 任务进度：进度条、上报次数、剩余时间、当前位置，以及自动技师流程走到哪一步 -->
<template>
  <el-card shadow="never">
    <template #header>
      <span class="font-semibold text-rc-1">任务进度</span>
      <span class="text-xs text-rc-3 ml-2">{{ status.taskId }}</span>
    </template>

    <CanvasProgress
      :percentage="status.progress"
      :status="state === 'paused' || state === 'stopped' ? 'warning' : state === 'completed' ? 'success' : 'active'"
      class="mb-4"
    />

    <div class="grid grid-cols-2 gap-3 text-sm">
      <div class="stat-item">
        <span class="stat-label">已上报</span>
        <span class="stat-value">{{ status.reportedCount }} / {{ status.totalPoints }} 次</span>
      </div>
      <div class="stat-item">
        <span class="stat-label">剩余时间</span>
        <span class="stat-value">{{ formatDuration(status.remainingTime) }}</span>
      </div>
      <div class="stat-item">
        <span class="stat-label">当前位置</span>
        <span class="stat-value text-xs">
          {{ status.currentPosition?.lon }}, {{ status.currentPosition?.lat }}
        </span>
      </div>
      <div class="stat-item">
        <span class="stat-label">上次上报</span>
        <span class="stat-value">
          <template v-if="status.lastReportTime">
            <el-icon v-if="status.lastReportSuccess" class="text-rc-success"><SuccessFilled /></el-icon>
            <el-icon v-else class="text-rc-danger"><CircleCloseFilled /></el-icon>
          </template>
          {{ status.lastReportTime?.slice(11) || '-' }}
        </span>
      </div>
    </div>

    <div v-if="status.autoTechnicianFlow" class="mt-4 pt-3 border-t border-gray-100 dark:border-slate-800">
      <div class="text-xs text-rc-3 mb-2">自动技师流程进度</div>
      <div class="flex gap-2">
        <el-tag v-for="step in STEPS" :key="step.key" :type="status[step.key] ? 'success' : 'info'" :effect="status[step.key] ? 'dark' : 'plain'" size="small">
          <el-icon v-if="status[step.key]" class="mr-1"><CircleCheck /></el-icon>
          {{ step.label }}
        </el-tag>
      </div>
      <div v-if="status.uploadPhotos" class="text-xs text-rc-3 mt-2">
        照片：{{ status.photoMessage || '等待到达后上传' }}
      </div>
    </div>
    <div v-if="status.vehPositionNote" class="text-xs text-rc-3 mt-2">
      {{ status.vehPositionNote }}
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { CircleCheck, CircleCloseFilled, SuccessFilled } from '@element-plus/icons-vue'
import CanvasProgress from './CanvasProgress.vue'
import { formatDuration } from '@/utils/format'
import type { TaskState, TaskStatus } from '@/types/task'

defineProps<{ status: TaskStatus; state: TaskState }>()

const STEPS = [
  { key: 'signed', label: '签收' },
  { key: 'arrived', label: '到达' },
  { key: 'started', label: '开始' },
  { key: 'completed', label: '完成' },
] as const
</script>

<style scoped>
.stat-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  background: var(--rc-surface-2);
  border: 1px solid var(--rc-border);
  border-radius: var(--rc-radius-sm);
  padding: 10px 12px;
}
.stat-label { font-size: 12px; color: var(--rc-text-3); }
.stat-value {
  font-size: 14px;
  font-weight: 600;
  color: var(--rc-text);
  display: flex;
  align-items: center;
  gap: 4px;
  font-variant-numeric: tabular-nums;
}
</style>
