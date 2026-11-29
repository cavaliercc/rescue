<template>
  <div class="ag">
    <div class="ag-head">
      <div>
        <span class="rc-eyebrow">NL CONTROL · 自然语言控制</span>
        <h2 class="ag-title">自然语言控制</h2>
      </div>
      <div class="ag-head-right">
        <span v-if="config" class="rc-badge" :class="config.configured ? 'rc-badge--running' : 'rc-badge--danger'">
          <span class="rc-dot"></span>
          {{ config.configured ? `${config.model} · ${config.host}` : '大模型未配置' }}
        </span>
        <el-tooltip v-if="config" placement="bottom-end" :show-after="200">
          <template #content>
            <div class="ag-tools-tip">
              <div v-for="t in config.tools" :key="t.name"><b>{{ t.name }}</b>　{{ t.description }}</div>
            </div>
          </template>
          <span class="rc-badge rc-badge--info">{{ config.tools.length }} 个工具（只读）</span>
        </el-tooltip>
        <el-button size="small" :disabled="sending || !turns.length" @click="clearChat">清空对话</el-button>
      </div>
    </div>

    <el-alert
      v-if="config && !config.configured"
      type="warning" :closable="false" show-icon
      :title="`在服务器 .env 里填 ${config.missing} 后重启后端即可使用（OpenAI 兼容协议，模型需支持 function calling）`"
    />
    <el-alert v-if="configError" type="error" :closable="false" show-icon :title="configError" />

    <div ref="listEl" class="ag-list rc-card">
      <div v-if="!turns.length" class="ag-empty">
        <div class="ag-empty-title">用一句话查订单、任务和报备</div>
        <div class="ag-empty-sub">当前只有查询能力；建单、派单、启动模拟会在下一阶段加入（执行前会先让你确认）。</div>
        <div class="ag-examples">
          <button v-for="ex in EXAMPLES" :key="ex" type="button" class="ag-example" @click="useExample(ex)">{{ ex }}</button>
        </div>
      </div>

      <div v-for="(t, i) in turns" :key="i" class="ag-turn" :class="`ag-turn--${t.role}`">
        <div class="ag-bubble" :class="{ 'ag-bubble--error': t.error }">{{ t.content }}</div>
        <el-collapse v-if="t.steps?.length" class="ag-steps">
          <el-collapse-item :name="i">
            <template #title>
              <span class="ag-steps-title">调用了 {{ t.steps.length }} 次工具<span v-if="failedCount(t)" class="ag-steps-fail">，{{ failedCount(t) }} 次失败</span></span>
            </template>
            <div v-for="(s, j) in t.steps" :key="j" class="ag-step">
              <div class="ag-step-head">
                <span class="rc-badge" :class="s.ok ? 'rc-badge--running' : 'rc-badge--danger'">{{ s.ok ? '成功' : '失败' }}</span>
                <span class="rc-mono">{{ s.tool }}</span>
                <span class="rc-mono ag-step-args">{{ s.arguments || '{}' }}</span>
                <span class="ag-step-took">{{ s.tookMs }} ms</span>
              </div>
              <div v-if="s.error" class="ag-step-error">{{ s.error }}</div>
              <pre v-else-if="s.preview" class="ag-step-pre">{{ s.preview }}</pre>
            </div>
          </el-collapse-item>
        </el-collapse>
      </div>

      <div v-if="sending" class="ag-turn ag-turn--assistant">
        <div class="ag-bubble ag-thinking"><span class="rc-pulse"></span>思考中，可能要查平台，稍等…</div>
      </div>
    </div>

    <div class="ag-input rc-card">
      <el-input
        v-model="draft" type="textarea" :autosize="{ minRows: 2, maxRows: 6 }" resize="none"
        placeholder="例如：2611032700003 现在什么状态？（Enter 发送，Shift+Enter 换行）"
        :disabled="sending" @keydown.enter="onEnter"
      />
      <el-button type="primary" :loading="sending" :disabled="!draft.trim()" @click="send">发送</el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, nextTick, watch } from 'vue'
import { useRouter } from 'vue-router'
import { agentApi, AgentAuthError, type AgentConfig, type AgentMessage, type AgentStep } from '@/api/agent'
import { useAuthStore } from '@/stores/auth'

interface Turn {
  role: 'user' | 'assistant'
  content: string
  steps?: AgentStep[]
  /** 本地失败提示，不回传给模型 */
  error?: boolean
}

const STORAGE_KEY = 'agentChat'
const EXAMPLES = [
  '平台现在连得通吗？',
  '今天建了哪些订单？',
  '2611032700003 现在什么状态，派给谁了？',
  '现在有哪些模拟任务在跑？',
  '客户 1069 故障单能报哪些报备场景？',
]

const router = useRouter()
const auth = useAuthStore()
const config = ref<AgentConfig | null>(null)
const configError = ref('')
const turns = ref<Turn[]>(loadTurns())
const draft = ref('')
const sending = ref(false)
const listEl = ref<HTMLElement | null>(null)

function loadTurns(): Turn[] {
  try {
    const raw = JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]')
    return Array.isArray(raw) ? raw : []
  } catch {
    return []
  }
}

watch(turns, (v) => localStorage.setItem(STORAGE_KEY, JSON.stringify(v.slice(-60))), { deep: true })

function failedCount(t: Turn) {
  return (t.steps || []).filter((s) => !s.ok).length
}

async function scrollToBottom() {
  await nextTick()
  listEl.value?.scrollTo({ top: listEl.value.scrollHeight, behavior: 'smooth' })
}

function onAuthLost() {
  auth.logout()
  router.push('/welcome')
}

async function loadConfig() {
  try {
    config.value = await agentApi.config()
    configError.value = ''
  } catch (e) {
    if (e instanceof AgentAuthError) return onAuthLost()
    configError.value = `读取配置失败：${(e as Error).message}`
  }
}

function useExample(ex: string) {
  draft.value = ex
  send()
}

function onEnter(e: Event | KeyboardEvent) {
  const ke = e as KeyboardEvent
  if (ke.shiftKey || ke.isComposing) return
  ke.preventDefault()
  send()
}

async function send() {
  const text = draft.value.trim()
  if (!text || sending.value) return
  turns.value.push({ role: 'user', content: text })
  draft.value = ''
  sending.value = true
  scrollToBottom()
  // 只把正常的文本往返交给模型，本地错误提示不算对话内容
  const history: AgentMessage[] = turns.value
    .filter((t) => !t.error)
    .map((t) => ({ role: t.role, content: t.content }))
  try {
    const res = await agentApi.chat(history)
    turns.value.push({ role: 'assistant', content: res.reply || '（模型没有给出文字答复）', steps: res.steps })
  } catch (e) {
    if (e instanceof AgentAuthError) return onAuthLost()
    turns.value.push({ role: 'assistant', content: (e as Error).message, error: true })
  } finally {
    sending.value = false
    scrollToBottom()
  }
}

function clearChat() {
  turns.value = []
}

onMounted(() => {
  loadConfig()
  scrollToBottom()
})
</script>

<style scoped>
.ag { display: flex; flex-direction: column; gap: 12px; height: 100%; min-height: 0; }
.ag-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.ag-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.ag-head-right { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ag-tools-tip { max-width: 420px; display: flex; flex-direction: column; gap: 4px; line-height: 1.5; }

.ag-list { flex: 1; min-height: 240px; overflow-y: auto; padding: 16px; display: flex; flex-direction: column; gap: 14px; }
.ag-empty { margin: auto; text-align: center; display: flex; flex-direction: column; gap: 8px; align-items: center; }
.ag-empty-title { font-size: 16px; font-weight: 700; color: var(--rc-text); }
.ag-empty-sub { font-size: 12px; color: var(--rc-text-3); max-width: 460px; }
.ag-examples { display: flex; flex-wrap: wrap; gap: 8px; justify-content: center; margin-top: 8px; max-width: 640px; }
.ag-example {
  border: 1px solid var(--rc-border); background: var(--rc-surface-2); color: var(--rc-text-2);
  border-radius: 999px; padding: 6px 12px; font-size: 13px; cursor: pointer; transition: border-color 0.2s, color 0.2s;
}
.ag-example:hover { border-color: var(--rc-primary); color: var(--rc-primary); }

.ag-turn { display: flex; flex-direction: column; gap: 6px; max-width: 82%; }
.ag-turn--user { align-self: flex-end; align-items: flex-end; }
.ag-turn--assistant { align-self: flex-start; }
.ag-bubble {
  white-space: pre-wrap; word-break: break-word; line-height: 1.65; font-size: 14px;
  padding: 10px 14px; border-radius: var(--rc-radius-sm); color: var(--rc-text);
  background: var(--rc-surface-2); border: 1px solid var(--rc-border);
}
.ag-turn--user .ag-bubble { background: var(--rc-primary); border-color: var(--rc-primary); color: #fff; }
.ag-bubble--error { background: var(--rc-danger-soft); border-color: var(--rc-danger); color: var(--rc-danger); }
.ag-thinking { display: inline-flex; align-items: center; gap: 10px; color: var(--rc-text-2); }

.ag-steps { width: 100%; min-width: 320px; border: none; }
.ag-steps :deep(.el-collapse-item__header) { height: 30px; background: transparent; border: none; }
.ag-steps :deep(.el-collapse-item__wrap) { background: transparent; border: none; }
.ag-steps :deep(.el-collapse-item__content) { padding-bottom: 4px; }
.ag-steps-title { font-size: 12px; color: var(--rc-text-3); }
.ag-steps-fail { color: var(--rc-danger); }
.ag-step { border-left: 2px solid var(--rc-border); padding: 4px 0 6px 10px; margin-bottom: 6px; }
.ag-step-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12px; }
.ag-step-args { color: var(--rc-text-3); word-break: break-all; }
.ag-step-took { color: var(--rc-text-3); margin-left: auto; }
.ag-step-error { font-size: 12px; color: var(--rc-danger); margin-top: 4px; }
.ag-step-pre {
  margin-top: 4px; max-height: 220px; overflow: auto; font-size: 11px; line-height: 1.5;
  background: var(--rc-surface-3); border-radius: 6px; padding: 8px; white-space: pre-wrap; word-break: break-all;
}

.ag-input { display: flex; gap: 10px; align-items: flex-end; padding: 12px; }
.ag-input :deep(.el-textarea) { flex: 1; }

@media (max-width: 768px) {
  .ag-turn { max-width: 100%; }
  .ag-steps { min-width: 0; }
}
</style>
