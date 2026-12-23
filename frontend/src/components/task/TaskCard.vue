<template>
  <div class="tcard rc-card" :class="[`tcard--${task.state}`, { 'tcard--anom': !!anomalyReason }]">
    <!-- 头部：订单号 + 通道剪影 + 状态轮廓徽标 -->
    <div class="tcard-head">
      <div class="tcard-id">
        <span class="tcard-chan" :class="isH5 ? 'is-h5' : 'is-app'" :title="isH5 ? 'H5 线下技师通道' : isKefu ? '技师没有 App 账号，步骤由客服账号代点' : '技师 App 通道'">
          <svg v-if="isH5" viewBox="0 0 16 16" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.6">
            <path d="M6.5 9.5l3-3M5 7l-1.5 1.5a2.1 2.1 0 003 3L8 10m1-6l1.5-1.5a2.1 2.1 0 013 3L12 7" stroke-linecap="round"/>
          </svg>
          <svg v-else viewBox="0 0 16 16" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.5">
            <rect x="4" y="1.5" width="8" height="13" rx="1.6"/>
            <line x1="7" y1="12" x2="9" y2="12" stroke-linecap="round"/>
          </svg>
          {{ isH5 ? 'H5' : isKefu ? '客服' : 'APP' }}
        </span>
        <span class="tcard-id-val rc-mono">{{ task.caseId }}</span>
      </div>

      <!-- 剪影双编码：形状 + 颜色同时区分状态 -->
      <span class="rc-badge" :class="badgeClass">
        <svg v-if="anomalyReason" viewBox="0 0 14 14" width="11" height="11" fill="currentColor" aria-hidden="true">
          <path d="M7 1.5L13 12H1L7 1.5zM6.3 5.5v3h1.4v-3H6.3zm0 4v1.3h1.4V9.5H6.3z"/>
        </svg>
        <svg v-else-if="task.state === 'paused'" viewBox="0 0 14 14" width="10" height="10" fill="currentColor" aria-hidden="true">
          <rect x="2.5" y="2" width="3" height="10" rx="1"/><rect x="8.5" y="2" width="3" height="10" rx="1"/>
        </svg>
        <svg v-else-if="task.state === 'completed'" viewBox="0 0 14 14" width="11" height="11" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
          <path d="M2.5 7.5l3 3 6-6.5" stroke-linecap="round" stroke-linejoin="round"/>
        </svg>
        <span v-else class="rc-dot"></span>
        {{ stateLabel }}
      </span>
    </div>

    <!-- 金字塔结论先行：异常/拍照阻塞诊断条 -->
    <div v-if="anomalyReason" class="tcard-alert">
      <el-icon :size="14"><WarningFilled /></el-icon>
      <span class="tcard-alert-text" :title="anomalyReason">{{ anomalyReason }}</span>
    </div>

    <div class="tcard-meta">
      <span class="tcard-taskid rc-mono">{{ task.taskId }}</span>
      <span v-if="task.autoTechnicianFlow" class="rc-badge rc-badge--info" style="padding:1px 7px; font-size:12px">自动流程</span>
      <span v-if="task.uploadPhotos" class="tcard-photo-chip" :title="task.photoMessage || '已开启分步传照片'">
        <svg viewBox="0 0 16 16" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M2 5.5A1.5 1.5 0 013.5 4h1.3l1-1.5h4.4l1 1.5h1.3A1.5 1.5 0 0114 5.5v6A1.5 1.5 0 0112.5 13h-9A1.5 1.5 0 012 11.5v-6z"/>
          <circle cx="8" cy="8.5" r="2.2"/>
        </svg>
        {{ task.photoMessage || '分步传照' }}
      </span>
    </div>
    <div v-if="task.vehPositionNote" class="tcard-veh" :title="task.vehPositionNote">{{ task.vehPositionNote }}</div>

    <!-- 进度条（剪影纹理：运行流光 / 暂停斜纹 / 异常警戒） -->
    <div class="tcard-progress">
      <div class="tcard-progress-row">
        <span class="tcard-pct rc-mono">{{ task.progress || 0 }}%</span>
        <span class="tcard-coords rc-mono">{{ task.reportedCount || 0 }} / {{ task.totalPoints || 0 }} 坐标</span>
      </div>
      <div class="tcard-track">
        <div
          class="tcard-fill"
          :class="[`tcard-fill--${task.state}`, { 'tcard-fill--anom': !!anomalyReason }]"
          :style="{ width: (task.progress || 0) + '%' }"
        ></div>
      </div>
    </div>

    <!-- 底部信息：4 节点含预备呼吸态 -->
    <div class="tcard-info">
      <div class="tcard-info-item">
        <span class="tcard-info-label">预计剩余</span>
        <span class="tcard-info-val rc-mono">{{ formatTime(task.remainingTime || 0) }}</span>
      </div>
      <div v-if="task.autoTechnicianFlow" class="tcard-steps">
        <span class="tstep" :class="stepClass('signed')">签收</span>
        <span class="tstep" :class="stepClass('arrived')">到达</span>
        <span class="tstep" :class="stepClass('started')">开始</span>
        <span class="tstep" :class="stepClass('completed')">完成</span>
      </div>
      <div v-else class="tcard-info-item">
        <span class="tcard-info-label">最后上报</span>
        <span class="tcard-info-val rc-mono">{{ task.lastReportTime?.slice(11) || '无' }}</span>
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

const isH5 = computed(() => (props.task.channel || 'APP').toUpperCase() === 'H5')
const isKefu = computed(() => (props.task.channel || '').toUpperCase() === 'KEFU')

/** 金字塔结论先行：把常见静默失败提炼成一句话 */
const anomalyReason = computed(() => {
  const t = props.task
  if (t.autoTechnicianFlow && (t.progress ?? 0) >= 100 && !t.completed) {
    if (!t.signed) return '轨迹已跑完但未签收（可能技师身份/令牌不匹配或被占用）'
    if (t.uploadPhotos && t.photoMessage && !t.photoMessage.includes('完成')) {
      return `等待照片上传门控：${t.photoMessage}`
    }
    return '轨迹 100% 但技师未完成，请点「日志」排查节点报错'
  }
  if ((t.reportedCount ?? 0) > 0 && t.lastReportSuccess === false) {
    return `最近位置上报失败：${t.lastReportMsg || '请查看日志详情'}`
  }
  return ''
})

/** 动画预备态：高亮下一个待激活的技师节点 */
const nextPendingStep = computed<'signed' | 'arrived' | 'started' | 'completed' | null>(() => {
  const t = props.task
  if (!t.autoTechnicianFlow || t.state !== 'running') return null
  if (!t.signed) return 'signed'
  if (!t.arrived) return 'arrived'
  if (!t.started) return 'started'
  if (!t.completed) return 'completed'
  return null
})

function stepClass(key: 'signed' | 'arrived' | 'started' | 'completed') {
  return {
    'tstep--on': !!props.task[key],
    'tstep--next': !props.task[key] && nextPendingStep.value === key,
  }
}

const stateMap: Record<string, { label: string }> = {
  idle: { label: '未运行' },
  running: { label: '运行中' },
  paused: { label: '已暂停' },
  stopped: { label: '已停止' },
  completed: { label: '已完成' },
  error: { label: '出错' },
}

const stateLabel = computed(() => {
  if (anomalyReason.value) return '需排查'
  return stateMap[props.task.state]?.label || props.task.state
})

const badgeMap: Record<string, string> = {
  idle: 'rc-badge--idle',
  running: 'rc-badge--running',
  paused: 'rc-badge--paused',
  stopped: 'rc-badge--danger',
  completed: 'rc-badge--info',
  error: 'rc-badge--danger',
}
const badgeClass = computed(() => (anomalyReason.value ? 'rc-badge--danger' : badgeMap[props.task.state] || 'rc-badge--idle'))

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
  gap: 12px;
  padding: 16px 18px;
  position: relative;
  overflow: hidden;
  transition: box-shadow 0.2s, transform 0.2s, border-color 0.2s;
}
.tcard::before {
  content: '';
  position: absolute; left: 0; top: 0; bottom: 0; width: 3px;
  background: var(--rc-border-strong);
}
.tcard--running::before { background: var(--rc-success); box-shadow: 0 0 12px var(--rc-success); }
.tcard--paused::before { background: var(--rc-warning); }
.tcard--stopped::before, .tcard--error::before { background: var(--rc-danger); }
.tcard--completed::before { background: var(--rc-primary); }
.tcard--anom {
  border-style: dashed;
  border-color: color-mix(in srgb, var(--rc-danger) 55%, var(--rc-border));
}
.tcard--anom::before { background: var(--rc-danger); width: 4px; }
.tcard:hover {
  box-shadow: var(--rc-shadow-lg), var(--rc-glow-primary);
  transform: translateY(-2px);
  border-color: color-mix(in srgb, var(--rc-primary) 40%, var(--rc-border));
}
.tcard--running {
  box-shadow: var(--rc-shadow), 0 0 28px -14px rgba(52, 211, 153, 0.55);
}

.tcard-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.tcard-id { display: flex; align-items: center; gap: 8px; min-width: 0; }
.tcard-chan {
  display: inline-flex; align-items: center; gap: 4px;
  padding: 2px 6px; border-radius: 6px;
  font-size: 12px; font-weight: 700; font-family: var(--rc-mono);
  flex: none;
}
.tcard-chan.is-app { background: var(--rc-primary-soft); color: var(--rc-primary); }
.tcard-chan.is-h5 { background: var(--rc-cyan-soft); color: var(--rc-cyan); }
.tcard-id-val { font-size: 17px; font-weight: 700; color: var(--rc-text); }

.tcard-alert {
  display: flex; align-items: center; gap: 6px;
  padding: 6px 10px; border-radius: 8px;
  background: var(--rc-danger-soft);
  border: 1px solid color-mix(in srgb, var(--rc-danger) 30%, transparent);
  color: var(--rc-danger);
  font-size: 12px; font-weight: 600;
}
.tcard-alert-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.tcard-meta { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.tcard-taskid { font-size: 12px; color: var(--rc-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tcard-photo-chip {
  display: inline-flex; align-items: center; gap: 4px;
  padding: 1px 7px; border-radius: 999px;
  font-size: 12px; color: var(--rc-cyan); background: var(--rc-cyan-soft);
  max-width: 170px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}

.tcard-veh { font-size: 12px; color: var(--rc-text-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.tcard-progress { display: flex; flex-direction: column; gap: 7px; }
.tcard-progress-row { display: flex; align-items: baseline; justify-content: space-between; }
.tcard-pct { font-size: 15px; font-weight: 700; color: var(--rc-text); }
.tcard-coords { font-size: 12px; color: var(--rc-text-3); }
.tcard-track { height: 8px; border-radius: 999px; background: var(--rc-surface-3); overflow: hidden; }
.tcard-fill {
  height: 100%; border-radius: 999px; background: var(--rc-border-strong);
  transition: width 0.5s var(--rc-ease);
}
.tcard-fill--running {
  background: linear-gradient(90deg, #059669, #34d399 55%, #22d3ee);
  box-shadow: 0 0 12px rgba(52, 211, 153, 0.45);
}
.tcard-fill--paused {
  background: repeating-linear-gradient(
    -45deg,
    #d97706,
    #d97706 6px,
    #f59e0b 6px,
    #f59e0b 12px
  );
}
.tcard-fill--completed { background: linear-gradient(90deg, #2563eb, #22d3ee); }
.tcard-fill--stopped, .tcard-fill--error, .tcard-fill--anom {
  background: repeating-linear-gradient(
    -45deg,
    #dc2626,
    #dc2626 6px,
    #f87171 6px,
    #f87171 12px
  );
}

.tcard-info {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  padding-top: 10px; border-top: 1px solid var(--rc-border);
}
.tcard-info-item { display: flex; align-items: baseline; gap: 6px; }
.tcard-info-label { font-size: 12px; color: var(--rc-text-3); }
.tcard-info-val { font-size: 12px; font-weight: 600; color: var(--rc-text-2); }

.tcard-steps { display: flex; gap: 6px; }
.tstep {
  font-size: 12px; padding: 2px 8px; border-radius: 6px;
  color: var(--rc-text-3); background: var(--rc-surface-3);
  border: 1px solid var(--rc-border);
  transition: all 0.25s var(--rc-ease);
}
.tstep--on {
  color: var(--rc-success); background: var(--rc-success-soft);
  border-color: color-mix(in srgb, var(--rc-success) 35%, transparent);
  font-weight: 600;
}
.tstep--next {
  color: var(--rc-cyan);
  border-color: color-mix(in srgb, var(--rc-cyan) 60%, transparent);
  animation: tstep-breathe 2s ease-in-out infinite;
}
@keyframes tstep-breathe {
  0%, 100% { box-shadow: 0 0 0 0 rgba(34, 211, 238, 0.35); }
  50% { box-shadow: 0 0 0 4px rgba(34, 211, 238, 0.08); }
}

.tcard-actions { display: flex; align-items: center; gap: 8px; padding-top: 10px; border-top: 1px solid var(--rc-border); flex-wrap: wrap; }
.tcard-actions-spacer { flex: 1; }
</style>
