<template>
  <el-card class="task-card mb-4" shadow="hover">
    <template #header>
      <div class="flex justify-between items-center">
        <div>
          <span class="font-bold text-lg">订单：{{ task.caseId }}</span>
          <el-tag size="small" class="ml-2" :type="stateTagType">{{ stateLabel }}</el-tag>
        </div>
        <div>
          <el-button v-if="task.state === 'running'" size="small" type="warning" plain @click="$emit('pause', task.taskId)">暂停</el-button>
          <el-button v-if="task.state === 'paused'" size="small" type="success" plain @click="$emit('resume', task.taskId)">继续</el-button>
          <el-button v-if="['running', 'paused'].includes(task.state)" size="small" type="danger" plain @click="$emit('stop', task.taskId)">停止</el-button>
          <el-button size="small" @click="$emit('view-logs', task.taskId)">查看日志</el-button>
        </div>
      </div>
    </template>
    
    <div class="text-sm text-gray-600 dark:text-gray-300 grid grid-cols-2 gap-2 mb-3">
      <div><strong>任务编号:</strong> <span class="text-xs">{{ task.taskId }}</span></div>
      <div v-if="task.autoTechnicianFlow"><strong>自动流程:</strong> <el-tag size="small" type="success">已开启</el-tag></div>
    </div>
    
    <div class="flex items-center gap-4 mb-2">
      <div class="flex-1">
        <el-progress 
          :percentage="task.progress || 0" 
          :status="task.state === 'completed' ? 'success' : task.state === ('error' as any) ? 'exception' : ''"
        />
      </div>
      <div class="text-xs text-gray-500 dark:text-gray-400 w-24 text-right">
        {{ task.reportedCount || 0 }} / {{ task.totalPoints || 0 }} 坐标
      </div>
    </div>
    
    <div class="flex justify-between items-center text-xs text-gray-500 dark:text-gray-400 mt-2 border-t pt-2 border-gray-100 dark:border-slate-800">
      <div>预计剩余: {{ formatTime(task.remainingTime || 0) }}</div>
      <div class="flex gap-2" v-if="task.autoTechnicianFlow">
        <el-tag size="small" :type="task.signed ? 'success' : 'info'">签收</el-tag>
        <el-tag size="small" :type="task.arrived ? 'success' : 'info'">到达</el-tag>
        <el-tag size="small" :type="task.started ? 'success' : 'info'">开始</el-tag>
        <el-tag size="small" :type="task.completed ? 'success' : 'info'">完成</el-tag>
      </div>
      <div v-else>最后一次上报时间: {{ task.lastReportTime || '无' }}</div>
    </div>
  
    <div class="mt-3 pt-3 border-t border-gray-100 dark:border-slate-800 flex justify-end">
      <el-button 
        size="small" 
        type="primary" 
        plain 
        :loading="uploading"
        @click="handleUpload"
      >
        自动上传照片
      </el-button>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import type { TaskStatus } from '@/types/task'

const props = defineProps<{
  task: TaskStatus
}>()

const emit = defineEmits<{
  (e: 'pause', id: string): void
  (e: 'resume', id: string): void
  (e: 'stop', id: string): void
  (e: 'view-logs', id: string): void
  (e: 'auto-upload', id: string, caseId: string, done: () => void): void
}>()

const uploading = ref(false)
function handleUpload() {
  uploading.value = true
  emit('auto-upload', props.task.taskId, props.task.caseId, () => {
    uploading.value = false
  })
}

const stateMap: Record<string, { label: string; type: any }> = {
  idle: { label: '未运行', type: 'info' },
  running: { label: '运行中', type: 'success' },
  paused: { label: '已暂停', type: 'warning' },
  stopped: { label: '已停止', type: 'danger' },
  completed: { label: '已完成', type: 'success' },
  error: { label: '出错', type: 'danger' },
}

const stateTagType = computed(() => stateMap[props.task.state]?.type || 'info')
const stateLabel = computed(() => stateMap[props.task.state]?.label || props.task.state)

function formatTime(seconds: number): string {
  if (seconds <= 0) return '0秒'
  if (seconds < 60) return `${seconds}秒`
  const m = Math.floor(seconds / 60)
  const s = seconds % 60
  return s > 0 ? `${m}分${s}秒` : `${m}分`
}
</script>
