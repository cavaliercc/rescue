<template>
  <div class="bp">
    <div class="bp-head">
      <span class="rc-mono bp-id">{{ batchId }}</span>
      <span class="rc-badge" :class="STATE_BADGE[state] || 'rc-badge--idle'">
        <span v-if="state === 'running'" class="rc-dot"></span>{{ STATE_LABEL[state] || '读取中' }}
      </span>
      <span v-if="status" class="bp-counts">{{ countText }}</span>
      <el-button
        v-if="state === 'running'" class="bp-stop" size="small" type="danger" plain :loading="stopping"
        @click="onStop"
      >停止批量</el-button>
    </div>

    <div v-if="status" class="bp-rows">
      <div v-for="it in status.items" :key="it.caseId" class="bp-row">
        <div class="bp-row-main">
          <span class="rc-mono">{{ it.caseId }}</span>
          <span class="bp-tech">{{ it.tech }}<span v-if="it.bound" class="bp-bound">（已调度）</span></span>
          <span class="rc-badge" :class="ITEM_BADGE[it.state]">{{ ITEM_LABEL[it.state] }}</span>
          <span v-if="it.taskId && it.state === 'running'" class="bp-progress">{{ Math.round(it.progress || 0) }}%</span>
        </div>
        <div v-if="it.taskId" class="bp-flow">
          <span v-for="n in FLOW" :key="n.key" class="bp-node" :class="{ 'bp-node--on': it[n.key] }">
            <span class="bp-node-dot"></span>{{ n.label }}
          </span>
          <span v-if="it.photoMessage" class="bp-photo">{{ it.photoMessage }}</span>
        </div>
        <div v-if="it.message && (it.state !== 'done' || it.stopAfter || !it.taskId)" class="bp-msg" :class="{ 'bp-msg--error': it.state === 'failed' }">{{ it.message }}</div>
      </div>
    </div>
    <div v-else-if="error" class="bp-msg bp-msg--error">{{ error }}</div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, onActivated, onDeactivated } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { agentApi, AgentAuthError, type BatchStatus } from '@/api/agent'

/**
 * AI助手里「确认执行」启动的批量模拟：每 5 s 拉一次批次进度，结束（finished / stopped）或连续失败 3 次就停；
 * keep-alive 切走时暂停。「停止批量」只是不再启动后面的单，在跑的任务照常跑完。
 */
const props = defineProps<{ batchId: string }>()
const emit = defineEmits<{ authLost: [] }>()

const POLL_MS = 5000
const FLOW = [
  { key: 'signed', label: '签收' },
  { key: 'arrived', label: '到达' },
  { key: 'started', label: '开始' },
  { key: 'completed', label: '完成' },
] as const
const STATE_LABEL: Record<string, string> = { running: '批量进行中', stopping: '停止中', stopped: '已停止', finished: '已结束' }
const STATE_BADGE: Record<string, string> = {
  running: 'rc-badge--running', stopping: 'rc-badge--paused', stopped: 'rc-badge--idle', finished: 'rc-badge--running',
}
const ITEM_LABEL: Record<string, string> = {
  waiting: '排队中', starting: '启动中', running: '模拟中', done: '已跑完', failed: '失败', skipped: '已跳过',
}
const ITEM_BADGE: Record<string, string> = {
  waiting: 'rc-badge--idle', starting: 'rc-badge--paused', running: 'rc-badge--running',
  done: 'rc-badge--running', failed: 'rc-badge--danger', skipped: 'rc-badge--idle',
}

const status = ref<BatchStatus | null>(null)
const error = ref('')
const stopping = ref(false)
const state = computed(() => status.value?.state || '')
const ended = computed(() => state.value === 'finished' || state.value === 'stopped')
const countText = computed(() => {
  const c = status.value?.counts || {}
  const parts = [
    c.done ? `跑完 ${c.done}` : '', c.running ? `模拟中 ${c.running}` : '', c.starting ? `启动中 ${c.starting}` : '',
    c.waiting ? `排队 ${c.waiting}` : '', c.failed ? `失败 ${c.failed}` : '', c.skipped ? `跳过 ${c.skipped}` : '',
  ].filter(Boolean)
  return `${status.value?.items.length ?? 0} 单：${parts.join('，')}`
})

let timer: ReturnType<typeof setTimeout> | undefined
let failures = 0
let active = true

async function poll() {
  timer = undefined
  try {
    status.value = await agentApi.batch(props.batchId)
    error.value = ''
    failures = 0
  } catch (e) {
    if (e instanceof AgentAuthError) return emit('authLost')
    failures++
    error.value = (e as Error).message
    if (failures >= 3) return
  }
  if (!ended.value && active) timer = setTimeout(poll, POLL_MS)
}

async function onStop() {
  try {
    await ElMessageBox.confirm('不再启动后面排队的单，正在模拟的任务会照常跑完。确定停止？', '停止批量模拟', {
      type: 'warning', confirmButtonText: '停止批量', cancelButtonText: '再想想',
    })
  } catch {
    return
  }
  stopping.value = true
  try {
    status.value = await agentApi.stopBatch(props.batchId)
  } catch (e) {
    if (e instanceof AgentAuthError) return emit('authLost')
    ElMessage.error((e as Error).message)
  } finally {
    stopping.value = false
  }
}

function stop() {
  if (timer) clearTimeout(timer)
  timer = undefined
}

onMounted(poll)
onUnmounted(() => { active = false; stop() })
onDeactivated(() => { active = false; stop() })
onActivated(() => {
  active = true
  if (!timer && !ended.value && failures < 3) poll()
})
</script>

<style scoped>
.bp { margin-top: 8px; padding: 10px 12px; border: 1px solid var(--rc-border); border-radius: 10px; background: var(--rc-surface-2); max-width: 640px; display: flex; flex-direction: column; gap: 8px; }
.bp-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 13px; }
.bp-id { font-weight: 600; }
.bp-counts { color: var(--rc-text-2); font-size: 12px; }
.bp-stop { margin-left: auto; }
.bp-rows { display: flex; flex-direction: column; gap: 6px; }
.bp-row { padding: 6px 8px; border-radius: 8px; background: var(--rc-surface); display: flex; flex-direction: column; gap: 4px; }
.bp-row-main { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; font-size: 13px; }
.bp-tech { color: var(--rc-text-2); }
.bp-bound { color: var(--rc-text-3); font-size: 12px; }
.bp-progress { font-size: 12px; color: var(--rc-text-2); }
.bp-flow { display: flex; gap: 12px; flex-wrap: wrap; font-size: 12px; color: var(--rc-text-3); }
.bp-node { display: inline-flex; align-items: center; gap: 5px; }
.bp-node-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--rc-border); }
.bp-node--on { color: var(--rc-text); }
.bp-node--on .bp-node-dot { background: var(--rc-success); }
.bp-photo { color: var(--rc-text); }
.bp-msg { font-size: 12px; color: var(--rc-text-2); }
.bp-msg--error { color: var(--rc-danger); }
</style>
