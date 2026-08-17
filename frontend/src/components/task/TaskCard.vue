<template>
  <div class="tcard rc-card" :class="`tcard--${task.state}`">
    <!-- 头部 -->
    <div class="tcard-head">
      <div class="tcard-id">
        <span class="tcard-id-label">订单</span>
        <span class="tcard-id-val rc-mono">{{ task.caseId }}</span>
      </div>
      <span class="rc-badge" :class="badgeClass">
        <span class="rc-dot"></span>{{ stateLabel }}
      </span>
    </div>

    <div class="tcard-meta">
      <span class="tcard-taskid rc-mono">{{ task.taskId }}</span>
      <span v-if="task.autoTechnicianFlow" class="rc-badge rc-badge--info" style="padding:1px 8px">自动流程</span>
    </div>

    <!-- 进度 -->
    <div class="tcard-progress">
      <div class="tcard-progress-row">
        <span class="tcard-pct rc-mono">{{ task.progress || 0 }}%</span>
        <span class="tcard-coords rc-mono">{{ task.reportedCount || 0 }} / {{ task.totalPoints || 0 }} 坐标</span>
      </div>
      <div class="tcard-track">
        <div class="tcard-fill" :class="`tcard-fill--${task.state}`" :style="{ width: (task.progress || 0) + '%' }"></div>
      </div>
    </div>

    <!-- 底部信息 -->
    <div class="tcard-info">
      <div class="tcard-info-item">
        <span class="tcard-info-label">预计剩余</span>
        <span class="tcard-info-val rc-mono">{{ formatTime(task.remainingTime || 0) }}</span>
      </div>
      <div v-if="task.autoTechnicianFlow" class="tcard-steps">
        <span class="tstep" :class="{ 'tstep--on': task.signed }">签收</span>
        <span class="tstep" :class="{ 'tstep--on': task.arrived }">到达</span>
        <span class="tstep" :class="{ 'tstep--on': task.started }">开始</span>
        <span class="tstep" :class="{ 'tstep--on': task.completed }">完成</span>
      </div>
      <div v-else class="tcard-info-item">
        <span class="tcard-info-label">最后上报</span>
        <span class="tcard-info-val rc-mono">{{ task.lastReportTime || '无' }}</span>
      </div>
    </div>

    <!-- 操作 -->
    <div class="tcard-actions">
      <el-button v-if="task.state === 'running'" size="small" type="warning" plain @click="$emit('pause', task.taskId)">暂停</el-button>
      <el-button v-if="task.state === 'paused'" size="small" type="success" plain @click="$emit('resume', task.taskId)">继续</el-button>
      <el-button v-if="['running', 'paused'].includes(task.state)" size="small" type="danger" plain @click="$emit('stop', task.taskId)">停止</el-button>
      <el-button size="small" @click="$emit('view-logs', task.taskId)">日志</el-button>
      <div class="tcard-actions-spacer"></div>
      <el-button size="small" type="primary" plain :loading="uploading" @click="handleUpload">自动上传照片</el-button>
    </div>
  </div>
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

const stateLabel = computed(() => stateMap[props.task.state]?.label || props.task.state)

const badgeMap: Record<string, string> = {
  idle: 'rc-badge--idle',
  running: 'rc-badge--running',
  paused: 'rc-badge--paused',
  stopped: 'rc-badge--danger',
  completed: 'rc-badge--running',
  error: 'rc-badge--danger',
}
const badgeClass = computed(() => badgeMap[props.task.state] || 'rc-badge--idle')

function formatTime(seconds: number): string {
  if (seconds <= 0) return '0秒'
  if (seconds < 60) return `${seconds}秒`
  const m = Math.floor(seconds / 60)
  const s = seconds % 60
  return s > 0 ? `${m}分${s}秒` : `${m}分`
}
</script>

<style scoped>
.tcard {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px;
  position: relative;
  overflow: hidden;
  transition: box-shadow 0.2s, transform 0.2s, border-color 0.2s;
}
.tcard::before {
  content: '';
  position: absolute; left: 0; top: 0; bottom: 0; width: 3px;
  background: var(--rc-border-strong);
}
.tcard--running::before { background: var(--rc-success); }
.tcard--paused::before { background: var(--rc-warning); }
.tcard--stopped::before, .tcard--error::before { background: var(--rc-danger); }
.tcard--completed::before { background: var(--rc-primary); }
.tcard:hover {
  box-shadow: var(--rc-shadow-lg), var(--rc-glow-primary);
  transform: translateY(-2px);
  border-color: color-mix(in srgb, var(--rc-primary) 40%, var(--rc-border));
}
.tcard--running {
  box-shadow: var(--rc-shadow), 0 0 28px -14px rgba(52, 211, 153, 0.55);
}
.tcard--running::before {
  box-shadow: 0 0 12px var(--rc-success);
}

.tcard-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.tcard-id { display: flex; align-items: baseline; gap: 8px; min-width: 0; }
.tcard-id-label { font-size: 11px; color: var(--rc-text-3); }
.tcard-id-val { font-size: 18px; font-weight: 700; color: var(--rc-text); }

.tcard-meta { display: flex; align-items: center; gap: 10px; }
.tcard-taskid { font-size: 11px; color: var(--rc-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.tcard-progress { display: flex; flex-direction: column; gap: 7px; }
.tcard-progress-row { display: flex; align-items: baseline; justify-content: space-between; }
.tcard-pct { font-size: 15px; font-weight: 700; color: var(--rc-text); }
.tcard-coords { font-size: 11px; color: var(--rc-text-3); }
.tcard-track { height: 8px; border-radius: 999px; background: var(--rc-surface-3); overflow: hidden; }
.tcard-fill { height: 100%; border-radius: 999px; background: var(--rc-border-strong); transition: width 0.5s ease; }
.tcard-fill--running {
  background: linear-gradient(90deg, #059669, #34d399 55%, #22d3ee);
  box-shadow: 0 0 12px rgba(52, 211, 153, 0.45);
}
.tcard-fill--paused { background: linear-gradient(90deg, #d97706, #f59e0b); }
.tcard-fill--completed { background: linear-gradient(90deg, #2563eb, #22d3ee); }
.tcard-fill--stopped, .tcard-fill--error { background: linear-gradient(90deg, #dc2626, #f87171); }

.tcard-info {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  padding-top: 12px; border-top: 1px solid var(--rc-border);
}
.tcard-info-item { display: flex; align-items: baseline; gap: 6px; }
.tcard-info-label { font-size: 11px; color: var(--rc-text-3); }
.tcard-info-val { font-size: 12px; font-weight: 600; color: var(--rc-text-2); }

.tcard-steps { display: flex; gap: 6px; }
.tstep {
  font-size: 11px; padding: 2px 8px; border-radius: 6px;
  color: var(--rc-text-3); background: var(--rc-surface-3);
  border: 1px solid var(--rc-border);
}
.tstep--on {
  color: var(--rc-success); background: var(--rc-success-soft);
  border-color: color-mix(in srgb, var(--rc-success) 30%, transparent);
}

.tcard-actions { display: flex; align-items: center; gap: 8px; padding-top: 12px; border-top: 1px solid var(--rc-border); flex-wrap: wrap; }
.tcard-actions-spacer { flex: 1; }
</style>
