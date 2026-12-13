<template>
  <div class="tp" :class="{ 'tp--done': finished }">
    <div class="tp-head">
      <span class="rc-mono tp-id">{{ taskId }}</span>
      <span v-if="status?.caseId" class="tp-case">订单 <span class="rc-mono">{{ status.caseId }}</span></span>
      <span class="rc-badge" :class="STATE_BADGE[state] || 'rc-badge--idle'">
        <span v-if="state === 'running'" class="rc-dot"></span>{{ STATE_LABEL[state] || state || '读取中' }}
      </span>
      <el-button class="tp-link" size="small" link type="primary" @click="router.push('/task')">任务大盘</el-button>
    </div>

    <template v-if="status">
      <el-progress :percentage="Math.round(status.progress || 0)" :stroke-width="6"
                   :status="state === 'completed' ? 'success' : undefined" />
      <div v-if="status.autoTechnicianFlow" class="tp-flow">
        <span v-for="(n, i) in FLOW" :key="n.key" class="tp-node"
              :class="{ 'tp-node--on': status[n.key], 'tp-node--skip': i > stopIndex }">
          <span class="tp-node-dot"></span>{{ n.label }}<span v-if="i > stopIndex" class="tp-skip">不走</span>
        </span>
      </div>
      <div class="tp-meta">
        <span>已上报 {{ status.reportedCount }} / {{ status.totalPoints }} 点</span>
        <span v-if="!finished && status.remainingTime">剩余约 {{ formatLeft(status.remainingTime) }}</span>
        <span v-if="status.photoMessage" class="tp-photo">{{ status.photoMessage }}</span>
      </div>
      <div v-if="status.vehPositionNote" class="tp-note">{{ status.vehPositionNote }}</div>
      <div v-if="status.flowError" class="tp-error">技师步骤失败：{{ status.flowError }}</div>
      <div v-if="status.stageNote" class="tp-note" :class="{ 'tp-error': status.stageNote.includes('失败') }">报备：{{ status.stageNote }}</div>
      <div v-if="status.lastReportSuccess === false && status.lastReportMsg" class="tp-error">
        最近一次上报失败：{{ status.lastReportMsg }}
      </div>
      <div v-if="finished && status.autoTechnicianFlow && reachedStop && status.stopAfter" class="tp-note">
        已按要求停在「{{ FLOW[stopIndex].label }}」，平台上订单停在这一步，技师仍挂着这单
      </div>
      <div v-if="finished && status.autoTechnicianFlow && !reachedStop" class="tp-error">
        模拟结束了但没走到「{{ FLOW[stopIndex].label }}」，技师步骤可能失败了，去任务大盘看日志
      </div>
    </template>
    <div v-else-if="error" class="tp-error">{{ error }}</div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, onActivated, onDeactivated } from 'vue'
import { useRouter } from 'vue-router'
import http from '@/api/http'
import type { TaskStatus } from '@/types/task'

/**
 * AI助手里「确认执行」启动的模拟任务的实时进度：每 5 s 拉一次 /api/task/status，
 * 跑完（completed / stopped）或任务查不到就停；页面被 keep-alive 切走时也停，回来再接着拉。
 */
const props = defineProps<{ taskId: string }>()

const POLL_MS = 5000
const FLOW = [
  { key: 'signed', label: '签收' },
  { key: 'arrived', label: '到达' },
  { key: 'started', label: '开始' },
  { key: 'completed', label: '完成' },
] as const
const STATE_LABEL: Record<string, string> = {
  idle: '待启动', running: '模拟中', paused: '已暂停', stopped: '已停止', completed: '已跑完',
}
const STATE_BADGE: Record<string, string> = {
  idle: 'rc-badge--idle', running: 'rc-badge--running', paused: 'rc-badge--paused',
  stopped: 'rc-badge--danger', completed: 'rc-badge--running',
}

const router = useRouter()
const status = ref<TaskStatus | null>(null)
const error = ref('')
const state = computed(() => String(status.value?.state || ''))
const finished = computed(() => state.value === 'completed' || state.value === 'stopped')
/** 停止点在 FLOW 里的下标：signed 0 / arrived 1 / started 2 / 走完全程 3 */
const stopIndex = computed(() => {
  const i = FLOW.findIndex((n) => n.key === status.value?.stopAfter)
  return i >= 0 ? i : FLOW.length - 1
})
const reachedStop = computed(() => !!status.value?.[FLOW[stopIndex.value].key])

let timer: ReturnType<typeof setTimeout> | undefined
let failures = 0
let active = true

async function poll() {
  timer = undefined
  try {
    const res = await http.request<never, { data: TaskStatus }>({
      method: 'get', url: '/api/task/status', params: { taskId: props.taskId }, silent: true, timeout: 8000,
    })
    status.value = res.data
    error.value = ''
    failures = 0
  } catch (e: any) {
    failures++
    error.value = e?.response?.data?.msg || e?.message || '读取任务状态失败'
    // 任务不存在（被清理 / 后端换库）或连续失败，就别一直拉了
    if (failures >= 3) return
  }
  if (!finished.value && active) timer = setTimeout(poll, POLL_MS)
}

function stop() {
  if (timer) clearTimeout(timer)
  timer = undefined
}

function formatLeft(seconds: number) {
  if (seconds < 60) return `${seconds} 秒`
  const m = Math.floor(seconds / 60)
  return m < 60 ? `${m} 分钟` : `${Math.floor(m / 60)} 小时 ${m % 60} 分`
}

onMounted(poll)
onUnmounted(() => { active = false; stop() })
onDeactivated(() => { active = false; stop() })
onActivated(() => {
  active = true
  if (!timer && !finished.value && failures < 3) poll()
})
</script>

<style scoped>
.tp { margin-top: 8px; padding: 10px 12px; border: 1px solid var(--rc-border); border-radius: 10px; background: var(--rc-surface-2); max-width: 560px; display: flex; flex-direction: column; gap: 8px; }
.tp--done { opacity: 0.9; }
.tp-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 13px; }
.tp-id { font-weight: 600; }
.tp-case { color: var(--rc-text-2); }
.tp-link { margin-left: auto; }
.tp-flow { display: flex; gap: 14px; flex-wrap: wrap; font-size: 12px; color: var(--rc-text-3); }
.tp-node { display: inline-flex; align-items: center; gap: 5px; }
.tp-node-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--rc-border); }
.tp-node--on { color: var(--rc-text); }
.tp-node--on .tp-node-dot { background: var(--rc-success); }
.tp-meta { display: flex; gap: 14px; flex-wrap: wrap; font-size: 12px; color: var(--rc-text-2); }
.tp-photo { color: var(--rc-text); }
.tp-node--skip { opacity: 0.45; }
.tp-skip { margin-left: 3px; font-size: 11px; }
.tp-note { font-size: 12px; color: var(--rc-text-2); }
.tp-error { font-size: 12px; color: var(--rc-danger); }
</style>
