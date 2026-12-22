<template>
  <div class="ag">
    <div class="ag-head">
      <div>
        <span class="rc-eyebrow">AI ASSISTANT · AI助手</span>
        <h2 class="ag-title">AI助手</h2>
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
          <span class="rc-badge rc-badge--info">{{ config.tools.length }} 个工具（{{ writeToolCount }} 个需确认）</span>
        </el-tooltip>
        <el-tooltip placement="bottom" :show-after="200"
                    content="开了之后，写操作（建单、派单、模拟、报备、空驶…）预检通过就直接执行，不再弹确认卡；取消订单和核算类始终要你点确认。每轮最多自动执行 12 个。平台订单删不掉，慎用">
          <el-switch v-model="autoConfirm" size="small" active-text="免确认" />
        </el-tooltip>
        <el-button size="small" @click="historyOpen = true">操作记录</el-button>
        <el-button v-if="config?.notify" size="small" :loading="testingNotify" @click="testNotify">测试{{ config.notify }}通知</el-button>
        <el-button size="small" @click="chatsOpen = true">历史对话</el-button>
        <el-button size="small" :disabled="busy || !turns.length" @click="startNew">新对话</el-button>
        <span v-if="saveFailed" class="ag-save-tip">对话没存到服务器，稍后自动重试</span>
      </div>
    </div>

    <el-alert
      v-if="config && !config.configured"
      type="warning" :closable="false" show-icon
      :title="`在服务器 .env 里填 ${config.missing} 后重启后端即可使用（OpenAI 兼容协议，模型需支持 function calling）`"
    />
    <el-alert
      v-if="config && config.amapConfigured === false"
      type="warning" :closable="false" show-icon
      title="后端未配置高德 Web 服务 key（.env 的 AMAP_SERVICE_KEY），跑模拟时规划不了路线"
    />
    <el-alert v-if="configError" type="error" :closable="false" show-icon :title="configError" />

    <div ref="listEl" class="ag-list rc-card">
      <div v-if="!turns.length" class="ag-empty">
        <div class="ag-empty-title">用一句话查订单、跑模拟、控制任务</div>
        <div class="ag-empty-sub">建单、派单、调度、跑模拟、报备、暂停 / 停止任务这类会动平台的操作，都会先列出要做什么，你点「确认执行」才会真的执行。</div>
        <div class="ag-examples">
          <button v-for="ex in EXAMPLES" :key="ex.text" type="button" class="ag-example" @click="useExample(ex)">{{ ex.text }}</button>
        </div>
      </div>

      <div v-for="(t, i) in turns" :key="i" class="ag-turn" :class="`ag-turn--${t.role}`">
        <div class="ag-bubble" :class="{ 'ag-bubble--error': t.error, 'ag-bubble--note': t.note }">{{ t.content }}</div>
        <div v-if="t.role === 'user'" class="ag-turn-ops">
          <button type="button" class="ag-link" :disabled="sending" @click="sendText(t.content)">再发一次</button>
          <button type="button" class="ag-link" @click="openSave(t.content)">存为常用</button>
        </div>
        <TaskProgressCard v-if="t.taskId" :task-id="t.taskId" />
        <BatchProgressCard v-if="t.batchId" :batch-id="t.batchId" @auth-lost="onAuthLost" />
        <div v-for="a in t.actions || []" :key="a.id" class="ag-action" :class="`ag-action--${a.state}`">
          <div class="ag-action-head">
            <span class="ag-action-title">{{ a.title }}</span>
            <span class="rc-badge" :class="ACTION_BADGE[a.state]">{{ ACTION_LABEL[a.state] }}</span>
          </div>
          <div class="ag-action-summary">{{ a.summary }}</div>
          <div v-if="a.state === 'pending' || a.state === 'running'" class="ag-action-btns">
            <el-button size="small" type="primary" :loading="a.state === 'running'" @click="confirmAction(a)">确认执行</el-button>
            <el-button size="small" :disabled="a.state === 'running'" @click="cancelAction(a)">取消</el-button>
            <span v-if="a.state === 'running'" class="ag-action-hint">{{ RUNNING_HINT[a.tool] || '执行中：派单调度、启动任务，可能要十几秒…' }}</span>
          </div>
        </div>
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
        <div class="ag-bubble ag-thinking">
          <div class="ag-thinking-head">
            <span class="rc-pulse"></span>
            <span>{{ liveStage }}</span>
          </div>
          <div v-if="liveTools.length" class="ag-live-tools">
            <span
              v-for="(lt, idx) in liveTools"
              :key="idx"
              class="ag-live-chip"
              :class="lt.state === 'running' ? 'ag-live-chip--run' : (lt.ok ? 'ag-live-chip--ok' : 'ag-live-chip--fail')"
            >
              <template v-if="lt.state === 'running'">● {{ lt.label }}…</template>
              <template v-else>{{ lt.ok ? '✓' : '✗' }} {{ lt.label }} {{ lt.tookMs }}ms</template>
            </span>
          </div>
        </div>
      </div>
    </div>

    <ConversationDrawer
      ref="chatsRef" v-model="chatsOpen" :current-id="currentChatId" :busy="busy"
      @open="openChat" @remove="removeChat" @auth-lost="onAuthLost"
    />
    <ActionHistoryDrawer v-model="historyOpen" @auth-lost="onAuthLost" />

    <div v-if="templates.length" class="ag-tpls" role="group" aria-label="常用指令">
      <span class="ag-tpls-label">常用</span>
      <span v-for="tp in templates" :key="tp.id" class="ag-tpl">
        <button
          type="button" class="ag-example ag-tpl-btn" :disabled="sending || managing"
          :title="tp.send ? `点一下直接发送：${tp.text}` : `填进输入框：${tp.text}`" @click="useTemplate(tp)"
        >{{ tp.send ? '' : '✎ ' }}{{ tp.text }}</button>
        <button v-if="managing" type="button" class="ag-tpl-del" :aria-label="`删除常用指令：${tp.text}`" @click="removeTemplate(tp)">×</button>
      </span>
      <button type="button" class="ag-link" @click="managing = !managing">{{ managing ? '完成' : '管理' }}</button>
    </div>

    <el-dialog v-model="saveOpen" title="存为常用指令" width="min(480px, 92vw)">
      <el-input v-model="saveText" type="textarea" :autosize="{ minRows: 2, maxRows: 6 }" maxlength="500" show-word-limit />
      <el-checkbox v-model="saveSend" class="ag-save-send">点一下直接发送（不勾就填进输入框，改完再发）</el-checkbox>
      <div v-if="saveSend && autoConfirm" class="ag-save-tip">你开着「免确认」：点一下就会直接执行，建单这类操作撤不回来。</div>
      <template #footer>
        <el-button @click="saveOpen = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="!saveText.trim()" @click="saveTemplate">保存</el-button>
      </template>
    </el-dialog>

    <div class="ag-input rc-card">
      <el-input
        v-model="draft" type="textarea" :autosize="{ minRows: 2, maxRows: 6 }" resize="none"
        placeholder="例如：2611032700003 现在什么状态？（Enter 发送，Shift+Enter 换行）"
        :disabled="sending" @keydown.enter="onEnter"
      />
      <el-button class="ag-save-btn" :disabled="!draft.trim()" @click="openSave(draft)">存为常用</el-button>
      <el-button type="primary" :loading="sending" :disabled="!draft.trim()" @click="send">发送</el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, nextTick, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { agentApi, AgentAuthError, type AgentAction, type AgentConfig, type AgentMessage, type AgentProgressEvent, type AgentStep, type AgentTemplate } from '@/api/agent'
import { useAuthStore } from '@/stores/auth'
import TaskProgressCard from '@/components/agent/TaskProgressCard.vue'
import BatchProgressCard from '@/components/agent/BatchProgressCard.vue'
import ActionHistoryDrawer from '@/components/agent/ActionHistoryDrawer.vue'
import ConversationDrawer from '@/components/agent/ConversationDrawer.vue'
import { useAgentConversation } from '@/utils/agentConversation'
import type { AgentNotice } from '@/api/agent'
import { NOTICE_EVENT } from '@/utils/agentNotices'

/** unknown：执行时页面关了 / 在别处打开，拿不到结果 */
type ActionState = 'pending' | 'running' | 'done' | 'failed' | 'cancelled' | 'unknown'

interface ActionView extends Omit<AgentAction, 'state'> {
  state: ActionState
}

interface Turn {
  role: 'user' | 'assistant'
  content: string
  steps?: AgentStep[]
  actions?: ActionView[]
  /** 本地失败提示，不回传给模型 */
  error?: boolean
  /** 确认 / 取消后追加的结果说明（会回传给模型，让它知道执行了没有） */
  note?: boolean
  /** 这次执行启动了模拟任务：下面挂实时进度卡 */
  taskId?: string
  /** 这次执行启动了批量模拟：下面挂批次进度卡 */
  batchId?: string
}

const RUNNING_HINT: Record<string, string> = {
  create_orders: '执行中：逐单提交到平台，有后续派单 / 模拟的接着做…',
  reorder_case: '执行中：按原单重新下单…',
  update_rescue_category: '执行中：修改服务项目…',
  update_address: '执行中：更新订单地址…',
  arrive_order: '执行中：提交到达并同步上游…',
  update_book_time: '执行中：修改预约时间…',
  add_rescue_case: '执行中：提交追加救援…',
  simulate_orders: '启动批量…',
  submit_report: '提交报备到平台…',
  resume_order: '重新登录技师、接着跑…',
  h5_prepare: '派线下技师、生成 H5 链接、发验证码…',
  h5_start: '校验验证码、H5 签收、启动任务…',
  cancel_task: '撤回技师…',
  dispatch_order: '派单 / 调度中…',
  empty_run: '提交空驶到平台…',
  retract_order: '收回订单中…',
  cancel_order: '整单取消中…',
  task_control: '执行中…',
  cancel_orders: '逐单取消中…',
  audit_order: '核算审核中（补照片 / 绑定 / 提交）…',
  settle_order: '核算链执行中（供应商提交 → 平台审核 → 客户确认 → 结算）…',
  settle_orders: '批量核算排队中…',
  cancel_settle: '撤销排队的结算…',
  return_cost: '核算退回中…',
  skip_cost: '标不结算中…',
  add_duty_record: '提交值班记录…',
  respond_order: '提交异常响应…',
}

const ACTION_LABEL: Record<ActionState, string> = {
  pending: '待确认', running: '执行中', done: '已执行', failed: '执行失败', cancelled: '已取消', unknown: '结果未知，见操作记录',
}
const ACTION_BADGE: Record<ActionState, string> = {
  pending: 'rc-badge--paused', running: 'rc-badge--running', done: 'rc-badge--running',
  failed: 'rc-badge--danger', cancelled: 'rc-badge--idle', unknown: 'rc-badge--paused',
}

/** send=false 的只填进输入框，等用户补上订单号 */
const EXAMPLES = [
  { text: '平台现在连得通吗？', send: true },
  { text: '今天建了哪些订单？', send: true },
  { text: '现在有哪些模拟任务在跑？', send: true },
  { text: '在南京建 2 单搭电', send: true },
  { text: '在南京建 2 单拖车并启动模拟', send: true },
  { text: '用胡伟把订单 跑一遍模拟', send: false },
  { text: '把这几单批量模拟：', send: false },
  { text: '给订单 报备「客户等不及」', send: false },
  { text: '把订单 接着跑完', send: false },
  { text: '技师现在空吗？', send: true },
  { text: '把订单 派给 1057，调度给胡伟', send: false },
  { text: '用胡伟把订单 跑完，到达时报备客户等不及', send: false },
  { text: '暂停任务 ', send: false },
  { text: '客户 1069 故障单能报哪些报备场景？', send: true },
]

const router = useRouter()
const auth = useAuthStore()
const config = ref<AgentConfig | null>(null)
const configError = ref('')
const { turns, saveFailed, sync, startNew, open, remove, currentId } = useAgentConversation<Turn>(
  auth.username || '', settleTurns, () => onAuthLost(),
)
const chatsOpen = ref(false)
const currentChatId = ref('')
const chatsRef = ref<InstanceType<typeof ConversationDrawer> | null>(null)
watch(chatsOpen, (v) => {
  if (v) currentChatId.value = currentId()
})
const draft = ref('')
const historyOpen = ref(false)
const AUTO_KEY = 'agentAutoConfirm'
const autoConfirm = ref(readAuto())
function readAuto() {
  try {
    return localStorage.getItem(AUTO_KEY) === '1'
  } catch {
    return false
  }
}
watch(autoConfirm, (v) => {
  try {
    localStorage.setItem(AUTO_KEY, v ? '1' : '0')
  } catch {
    // 存不了就只在本次打开有效
  }
})
const sending = ref(false)
/** 等回复 / 等执行结果时不能换对话，不然结果会写进别的对话里 */
const busy = computed(() => sending.value || turns.value.some((t) => t.actions?.some((a) => a.state === 'running')))
const liveStage = ref('正在理解指令…')
const liveTools = ref<{ tool: string; label: string; state: 'running' | 'done'; ok?: boolean; tookMs?: number }[]>([])
const listEl = ref<HTMLElement | null>(null)
const writeToolCount = computed(() => (config.value?.tools || []).filter((t) => t.write).length)

/** 存下来时正在执行的，现在已经等不到结果了：标成未知，让人去操作记录核对，别当失败重做 */
function settleTurns(raw: Turn[]): Turn[] {
  for (const t of raw) for (const a of t.actions || []) if (a.state === 'running') a.state = 'unknown'
  return raw
}

async function openChat(id: string) {
  try {
    await open(id)
    chatsOpen.value = false
    scrollToBottom()
  } catch (e) {
    if (e instanceof AgentAuthError) return onAuthLost()
    ElMessage.error((e as Error).message)
  }
}

async function removeChat(id: string) {
  try {
    await remove(id)
    currentChatId.value = currentId()
    await chatsRef.value?.reload()
  } catch (e) {
    if (e instanceof AgentAuthError) return onAuthLost()
    ElMessage.error(`没删掉：${(e as Error).message}`)
  }
}

function failedCount(t: Turn) {
  return (t.steps || []).filter((s) => !s.ok).length
}

async function scrollToBottom() {
  await nextTick()
  listEl.value?.scrollTo({ top: listEl.value.scrollHeight, behavior: 'smooth' })
}

function onAuthLost() {
  // 几个请求会同时收到 401，只跳一次
  if (!auth.isLoggedIn) return
  auth.logout()
  router.push({ path: '/welcome', query: { expired: '1', redirect: router.currentRoute.value.fullPath } })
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

function useExample(ex: { text: string; send: boolean }) {
  draft.value = ex.text
  if (ex.send) send()
}

/** 执行结果压成一两行：模拟一单回 done 步骤列表，任务控制回任务状态 */
function describeResult(r: unknown): string {
  if (r && typeof r === 'object') {
    const o = r as Record<string, any>
    if (typeof o.done === 'string') return o.done
    if (Array.isArray(o.done)) {
      const tail = o.estimatedMinutes ? `\n预计约 ${o.estimatedMinutes} 分钟跑完，进度见下方。` : ''
      return o.done.join('\n') + tail
    }
    if (o.state) return `任务 ${o.taskId ?? ''} 当前状态 ${o.state}，进度 ${o.progress ?? 0}%`
  }
  return typeof r === 'string' ? r : JSON.stringify(r)
}

/** 执行成功后的结果说明；带 taskId / batchId 的挂进度卡 */
function pushResultNote(title: string, res: unknown) {
  const o = res && typeof res === 'object' ? (res as Record<string, unknown>) : {}
  const taskId = typeof o.taskId === 'string' ? o.taskId : undefined
  const batchId = typeof o.batchId === 'string' ? o.batchId : undefined
  turns.value.push({ role: 'assistant', note: true, content: `【已执行】${title}\n${describeResult(res)}`, taskId, batchId })
}

async function confirmAction(a: ActionView) {
  if (a.state !== 'pending') return
  a.state = 'running'
  try {
    const res = await agentApi.confirm(a.id)
    a.state = 'done'
    pushResultNote(a.title, res)
  } catch (e) {
    if (e instanceof AgentAuthError) return onAuthLost()
    a.state = 'failed'
    turns.value.push({ role: 'assistant', note: true, content: `【执行失败】${a.title}\n${(e as Error).message}` })
  }
  scrollToBottom()
}

async function cancelAction(a: ActionView) {
  if (a.state !== 'pending') return
  a.state = 'cancelled'
  turns.value.push({ role: 'assistant', note: true, content: `【已取消】${a.title}` })
  try {
    await agentApi.cancel(a.id)
  } catch {
    // 后端那条可能已过期，前端已经标成取消，不再提示
  }
  scrollToBottom()
}

function onEnter(e: Event | KeyboardEvent) {
  const ke = e as KeyboardEvent
  if (ke.shiftKey || ke.isComposing) return
  ke.preventDefault()
  send()
}

const testingNotify = ref(false)
async function testNotify() {
  testingNotify.value = true
  try {
    await agentApi.testNotify()
    ElMessage.success('已发出，去群里看看')
  } catch (e) {
    if (e instanceof AgentAuthError) return onAuthLost()
    ElMessage.error((e as Error).message)
  } finally {
    testingNotify.value = false
  }
}

// ── 常用指令 ──
const templates = ref<AgentTemplate[]>([])
const managing = ref(false)
const saveOpen = ref(false)
const saveText = ref('')
const saveSend = ref(true)
const saving = ref(false)

/** 常用指令的请求：登录过期照常退出，其余弹提示；成功就换成最新列表 */
async function syncTemplates(req: Promise<AgentTemplate[]>): Promise<boolean> {
  try {
    templates.value = await req
    if (!templates.value.length) managing.value = false
    return true
  } catch (e) {
    if (e instanceof AgentAuthError) onAuthLost()
    else ElMessage.error(`常用指令：${(e as Error).message}`)
    return false
  }
}

function openSave(text: string) {
  saveText.value = text.trim()
  // 带具体订单号的下次多半要换号，默认只填进输入框
  saveSend.value = !/\d{13}/.test(text)
  saveOpen.value = true
}

async function saveTemplate() {
  saving.value = true
  if (await syncTemplates(agentApi.saveTemplate(saveText.value.trim(), saveSend.value))) saveOpen.value = false
  saving.value = false
}

function removeTemplate(tp: AgentTemplate) {
  return syncTemplates(agentApi.deleteTemplate(tp.id))
}

function useTemplate(tp: AgentTemplate) {
  if (tp.send) sendText(tp.text)
  else draft.value = tp.text
}

async function send() {
  const text = draft.value.trim()
  if (!text || sending.value) return
  draft.value = ''
  await sendText(text)
}

/** 直接发一句，不动输入框里没发的内容 */
async function sendText(text: string) {
  if (sending.value) return
  turns.value.push({ role: 'user', content: text })
  sending.value = true
  liveStage.value = '正在理解指令…'
  liveTools.value = []
  scrollToBottom()
  // 只把正常的文本往返交给模型，本地错误提示不算对话内容
  const history: AgentMessage[] = turns.value
    .filter((t) => !t.error)
    .map((t) => ({ role: t.role, content: t.content }))
  const onProgress = (ev: AgentProgressEvent) => {
    if (ev.type === 'status') {
      liveStage.value = ev.message || '处理中…'
    } else if (ev.type === 'tool_start') {
      liveStage.value = `${ev.label}…`
      liveTools.value.push({ tool: ev.tool, label: ev.label, state: 'running' })
    } else if (ev.type === 'tool_done') {
      const target = [...liveTools.value].reverse().find((x) => x.tool === ev.tool && x.state === 'running')
      if (target) {
        target.state = 'done'
        target.ok = ev.ok
        target.tookMs = ev.tookMs
      } else {
        liveTools.value.push({ tool: ev.tool, label: ev.label, state: 'done', ok: ev.ok, tookMs: ev.tookMs })
      }
    }
    scrollToBottom()
  }
  try {
    const res = await agentApi.chatStream(history, autoConfirm.value, onProgress)
    const actions = (res.actions || []).map((a) => ({ ...a, state: (a.state || 'pending') as ActionState }))
    turns.value.push({
      role: 'assistant',
      content: res.reply || '（模型没有给出文字答复）',
      steps: res.steps,
      actions,
    })
    // 免确认模式下后端已经执行了的：和手动点确认一样追加结果说明（随历史回传给模型）+ 进度卡
    for (const a of actions) {
      if (a.state === 'done') pushResultNote(a.title, a.result)
      else if (a.state === 'failed') turns.value.push({ role: 'assistant', note: true, content: `【执行失败】${a.title}\n${a.error || ''}` })
    }
  } catch (e) {
    if (e instanceof AgentAuthError) return onAuthLost()
    turns.value.push({ role: 'assistant', content: (e as Error).message, error: true })
  } finally {
    sending.value = false
    liveTools.value = []
    scrollToBottom()
  }
}

/** 后台结算 / 批量跑完的提醒记进对话（模型也能看到「【后台】」这条，用户接着问就有上下文） */
function onNotice(e: Event) {
  const n = (e as CustomEvent<AgentNotice>).detail
  const label = n.status === 'done' ? '完成' : n.status === 'partial' ? '跑完，有未通过' : n.status === 'failed' ? '失败' : '已撤销'
  turns.value.push({ role: 'assistant', note: true, content: `【后台】${n.title}\n${label}：${n.text}` })
  scrollToBottom()
}

onMounted(() => {
  loadConfig()
  sync().then(scrollToBottom)
  syncTemplates(agentApi.templates())
  scrollToBottom()
  window.addEventListener(NOTICE_EVENT, onNotice)
})
onUnmounted(() => window.removeEventListener(NOTICE_EVENT, onNotice))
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
.ag-bubble--note { border-style: dashed; font-size: 13px; color: var(--rc-text-2); }

.ag-action {
  min-width: 320px; border: 1px solid var(--rc-border); border-left: 3px solid var(--rc-warning);
  border-radius: var(--rc-radius-sm); padding: 10px 12px; background: var(--rc-surface);
  display: flex; flex-direction: column; gap: 6px;
}
.ag-action--running { border-left-color: var(--rc-primary); }
.ag-action--done { border-left-color: var(--rc-success); }
.ag-action--failed { border-left-color: var(--rc-danger); }
.ag-action--unknown { border-left-color: var(--rc-warning); }
.ag-action--cancelled { border-left-color: var(--rc-border); opacity: 0.7; }
.ag-action-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.ag-action-title { font-weight: 700; font-size: 14px; color: var(--rc-text); }
.ag-action-summary { white-space: pre-wrap; font-size: 13px; line-height: 1.65; color: var(--rc-text-2); }
.ag-action-btns { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ag-action-hint { font-size: 12px; color: var(--rc-text-3); }
.ag-thinking { display: flex; flex-direction: column; gap: 8px; color: var(--rc-text-2); }
.ag-thinking-head { display: inline-flex; align-items: center; gap: 10px; }
.ag-live-tools { display: flex; flex-wrap: wrap; gap: 6px; }
.ag-live-chip {
  font-size: 12px; padding: 2px 8px; border-radius: 999px;
  border: 1px solid var(--rc-border); background: var(--rc-surface); color: var(--rc-text-2);
}
.ag-live-chip--run { border-color: var(--rc-primary); color: var(--rc-primary); }
.ag-live-chip--ok { border-color: var(--rc-success); color: var(--rc-success); }
.ag-live-chip--fail { border-color: var(--rc-danger); color: var(--rc-danger); }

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

.ag-turn-ops { display: flex; gap: 12px; }
.ag-link { border: none; background: none; padding: 2px 0; font-size: 12px; color: var(--rc-text-3); cursor: pointer; white-space: nowrap; }
.ag-link:hover:not(:disabled) { color: var(--rc-primary); }
.ag-link:disabled { cursor: not-allowed; opacity: 0.5; }
.ag-tpls { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; max-height: 108px; overflow-y: auto; }
.ag-tpls-label { font-size: 12px; color: var(--rc-text-3); }
.ag-tpl { display: inline-flex; align-items: center; gap: 2px; max-width: 100%; }
.ag-tpl-btn { max-width: 320px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ag-tpl-btn:disabled { cursor: not-allowed; opacity: 0.6; }
.ag-tpl-del { border: none; background: none; color: var(--rc-danger); font-size: 16px; line-height: 1; padding: 4px 6px; cursor: pointer; }
.ag-save-send { margin-top: 10px; }
.ag-save-tip { font-size: 12px; color: var(--rc-warning); margin-top: 4px; }

.ag-input { display: flex; gap: 10px; align-items: flex-end; padding: 12px; }
.ag-input :deep(.el-textarea) { flex: 1; }

@media (max-width: 768px) {
  .ag-turn { max-width: 100%; }
  .ag-save-btn { display: none; }
  .ag-steps, .ag-action { min-width: 0; }
}
</style>
