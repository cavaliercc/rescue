<template>
  <el-dialog
    :model-value="modelValue" title="替救援公司接单" width="min(900px, 94vw)" top="4vh" append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p class="pd-intro">
      平台建单后会自动把订单预派给几家救援公司，各家调度选一位在线的技师、报一个预计到达时间来接单。
      只有配了调度账号的公司能在这里替它接，每家每单只能接一次。
    </p>

    <div v-if="error" class="pd-error">
      没读出来：{{ error }}
      <el-button link type="primary" @click="load">重试</el-button>
    </div>
    <p v-else-if="loading" class="pd-loading"><el-icon class="is-loading"><Loading /></el-icon>正在向平台查 {{ orders.length }} 单的预派单名单…</p>
    <template v-else>
      <p v-for="a in badAccounts" :key="a" class="pd-warn">调度账号 {{ a }} 登录失败，它那家公司的单接不了</p>
      <div v-if="notes.length" class="pd-notes">
        <div v-for="n in notes" :key="n">{{ n }}</div>
        <el-button link type="primary" size="small" @click="load">再查一次</el-button>
        <span class="pd-muted">刚建的单要等几秒平台才会预派</span>
      </div>

      <!-- 按公司统一选 -->
      <section v-if="orgs.length" class="pd-orgs">
        <div class="rc-panel-title">按公司统一选 <span class="rc-sub">改了马上套到下面还没接的单上</span></div>
        <div v-for="o in orgs" :key="o.orgId" class="pd-line">
          <div class="pd-org">
            <b>{{ o.orgName || o.orgId }}</b>
            <span class="pd-muted">{{ o.count }} 单 · <span :class="{ 'pd-warn': !vehs(o.orgId).length }">{{ vehs(o.orgId).length ? `${vehs(o.orgId).length} 位技师在线` : '没有在线的技师' }}</span></span>
          </div>
          <div class="pd-choice">
            <el-select v-model="o.vehId" class="pd-tech" :aria-label="`${o.orgName} 统一派的技师`" @change="fillVeh(o)">
              <el-option label="轮流，每单换一位" value="rr" />
              <el-option v-for="v in vehs(o.orgId)" :key="v.vehId" :label="vehLabel(v)" :value="v.vehId" />
            </el-select>
            <el-select v-model="o.minutes" class="pd-minutes" :aria-label="`${o.orgName} 统一报的预计到达`" @change="fillMinutes(o)">
              <el-option label="时间随机" value="random" />
              <el-option v-for="m in arriveOptions" :key="m.key" :label="m.label" :value="Number(m.key)" />
            </el-select>
          </div>
        </div>
      </section>

      <!-- 一单一单看 -->
      <section v-if="entries.length">
        <div class="pd-list-head">
          <div class="rc-panel-title">明细</div>
          <span class="pd-muted">已接 {{ count('ok') }} · 待接 {{ todo.length }}{{ count('fail') ? `（上次没接上的 ${count('fail')}）` : '' }}</span>
          <el-checkbox v-if="others" v-model="showAll" size="small">显示没有账号的公司（{{ others }} 条）</el-checkbox>
        </div>
        <div class="pd-list">
          <article v-for="g in groups" :key="g.caseId" class="pd-order">
            <header><b class="rc-mono">{{ g.vehNo }}</b><span class="rc-mono pd-muted">{{ g.caseId }}</span></header>
            <div v-for="e in g.entries" :key="e.orgId" class="pd-line">
              <div class="pd-org">
                <span>{{ e.orgName || e.orgId }}</span>
                <span v-if="e.deadline" class="pd-muted" :class="{ 'pd-warn': e.state !== 'ok' && isPast(e.deadline) }">
                  截止 {{ e.deadline.slice(5, 16) }}{{ isPast(e.deadline) ? '（已过）' : '' }}
                </span>
              </div>
              <!-- 下拉框只给正在改的那一条：几百条都放上，浏览器要卡十几秒 -->
              <div v-if="editing === e" class="pd-choice">
                <el-select v-model="e.vehId" class="pd-tech" placeholder="选技师和车" :aria-label="`${g.vehNo} 派的技师`" @change="setVeh(e, vehs(e.orgId).find((v) => v.vehId === e.vehId))">
                  <el-option v-for="v in vehs(e.orgId)" :key="v.vehId" :label="vehLabel(v)" :value="v.vehId" />
                </el-select>
                <el-select v-model="e.minutes" class="pd-minutes" placeholder="预计到达" :aria-label="`${g.vehNo} 的预计到达`">
                  <el-option v-for="m in arriveOptions" :key="m.key" :label="m.label" :value="Number(m.key)" />
                </el-select>
                <el-button link type="primary" @click="editing = null">好了</el-button>
              </div>
              <div v-else-if="editable(e)" class="pd-choice">
                <span :class="{ 'pd-warn': !e.vehId }">{{ e.vehId ? `${e.jisName} · ${e.vehNo}` : '没选技师' }}</span>
                <span :class="{ 'pd-warn': !e.minutes }">{{ e.minutes ? arriveLabel(e.minutes) : '没选预计到达' }}</span>
                <el-button link type="primary" :aria-label="`改 ${g.vehNo} ${e.orgName} 的技师和预计到达`" @click="editing = e">改</el-button>
              </div>
              <div v-else class="pd-choice pd-taken">
                <span class="rc-badge" :class="PRE_BADGE[e.state]">{{ e.state === 'todo' ? '还没接' : PRE_LABEL[e.state] }}</span>
                <span>{{ e.state === 'ok' ? `${e.jisName} · ${e.vehNo} · ${arriveLabel(e.minutes)}` : e.message }}</span>
              </div>
              <p v-if="e.state === 'fail'" class="pd-row-msg">上次没接上：{{ e.message }}</p>
            </div>
          </article>
        </div>
      </section>
    </template>

    <template #footer>
      <div class="pd-footer">
        <span v-if="todo.length > ready.length" class="pd-warn pd-left">还有 {{ todo.length - ready.length }} 条没选技师或预计到达，这次不会报</span>
        <span v-if="ready.length > 1" class="pd-muted">
          每条间隔
          <el-input-number v-model="intervalMs" :min="0" :max="10000" :step="200" :controls="false" size="small" class="pd-interval" aria-label="每条间隔毫秒" />
          毫秒
        </span>
        <el-button @click="emit('update:modelValue', false)">取消</el-button>
        <el-button type="primary" :loading="starting" :disabled="loading || !ready.length" @click="emit('start', ready, intervalMs ?? 500)">接单 {{ ready.length }} 条</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { Loading } from '@element-plus/icons-vue'
import { multiOrderApi, type AcceptPlan, type DispatchableVeh, type PreEntry } from '@/api/multiOrder'
import { PRE_BADGE, PRE_LABEL } from '@/constants/batch'

/** 选好各单由哪位技师接、报多久到。只管选，提交和进度在待发列表页（后台做，关掉页面也继续） */
const props = defineProps<{
  modelValue: boolean
  orders: Array<{ caseId: string; vehNo: string }>
  starting: boolean
}>()
const emit = defineEmits<{
  'update:modelValue': [boolean]
  /** 名单读回来了：平台上已经接过的，后端已经记到列表上 */
  loaded: []
  start: [entries: PreEntry[], intervalMs: number]
}>()

/** 一家公司统一用的选择；rr = 轮流，random = 随机 */
interface OrgChoice {
  orgId: number
  orgName: string
  count: number
  vehId: number | 'rr'
  minutes: number | 'random'
}

const CHOICE_KEY = 'preDispatchDefaults'

const accounts = ref<AcceptPlan['accounts']>([])
const arriveOptions = ref<AcceptPlan['arriveOptions']>([])
const vehicles = ref<AcceptPlan['vehicles']>({})
const entries = ref<PreEntry[]>([])
const notes = ref<string[]>([])
const orgs = ref<OrgChoice[]>([])
const loading = ref(false)
const error = ref('')
const showAll = ref(false)
const intervalMs = ref<number | undefined>(500)
/** 正在单独改的那一条 */
const editing = shallowRef<PreEntry | null>(null)

/** 还没接、而且有它的调度账号 */
const editable = (e: PreEntry) => e.hasAccount && e.state !== 'ok'
const todo = computed(() => entries.value.filter(editable))
const ready = computed(() => todo.value.filter((e) => e.vehId && e.jisId && e.minutes))
const others = computed(() => entries.value.filter((e) => !e.hasAccount).length)
const count = (state: PreEntry['state']) => entries.value.filter((e) => e.hasAccount && e.state === state).length
const badAccounts = computed(() => accounts.value.filter((a) => !a.ok).map((a) => a.loginName))

const groups = computed(() => props.orders
  .map((o) => ({ ...o, entries: entries.value.filter((e) => e.caseId === o.caseId && (showAll.value || e.hasAccount)) }))
  .filter((g) => g.entries.length))

const vehs = (orgId: number): DispatchableVeh[] => vehicles.value[orgId] ?? []
const vehLabel = (v: DispatchableVeh) => `${v.jisName || v.jisId} · ${v.vehNo}`
const arriveLabel = (minutes?: number) => arriveOptions.value.find((o) => Number(o.key) === minutes)?.label ?? `${minutes} 分钟`

/** 平台给的是北京时间 */
const isPast = (time: string) => new Date(`${time.replace(' ', 'T')}+08:00`).getTime() < Date.now()

// ── 读名单 ──

/** 每次读加一：关掉再开、连点重试时，先前那次的结果就不用了 */
let asked = 0

watch(() => props.modelValue, (open) => {
  asked++
  loading.value = false
  if (open) void load()
})

async function load() {
  const at = ++asked
  loading.value = true
  error.value = ''
  entries.value = []
  editing.value = null
  try {
    const plan = await multiOrderApi.acceptPlan(props.orders.map((o) => o.caseId))
    if (at !== asked) return
    accounts.value = plan.accounts
    arriveOptions.value = plan.arriveOptions
    vehicles.value = plan.vehicles
    entries.value = plan.entries
    notes.value = plan.notes
    orgs.value = choices()
    for (const o of orgs.value) {
      fillVeh(o)
      fillMinutes(o)
    }
    emit('loaded')
  } catch (e) {
    if (at === asked) error.value = (e as Error).message || '网络错误'
  } finally {
    if (at === asked) loading.value = false
  }
}

// ── 按公司统一选 ──

function saved(): Record<string, Partial<OrgChoice>> {
  try {
    return JSON.parse(localStorage.getItem(CHOICE_KEY) || '{}')
  } catch {
    return {} // 存的内容坏了就用默认值
  }
}

/** 有单要接的公司；上次的选择还能用就沿用 */
function choices(): OrgChoice[] {
  const last = saved()
  const out = new Map<number, OrgChoice>()
  for (const e of todo.value) {
    const had = out.get(e.orgId)
    if (had) {
      had.count++
      continue
    }
    const { vehId, minutes } = last[e.orgId] ?? {}
    out.set(e.orgId, {
      orgId: e.orgId, orgName: e.orgName, count: 1,
      vehId: vehs(e.orgId).some((v) => v.vehId === vehId) ? vehId! : 'rr',
      minutes: arriveOptions.value.some((o) => Number(o.key) === minutes) ? minutes! : 'random',
    })
  }
  return [...out.values()]
}

function remember(o: OrgChoice) {
  localStorage.setItem(CHOICE_KEY, JSON.stringify({ ...saved(), [o.orgId]: { vehId: o.vehId, minutes: o.minutes } }))
}

function setVeh(e: PreEntry, v?: DispatchableVeh) {
  Object.assign(e, { vehId: v?.vehId, jisId: v?.jisId ?? '', jisName: v?.jisName ?? '', vehNo: v?.vehNo ?? '' })
}

function fillVeh(o: OrgChoice) {
  const list = vehs(o.orgId)
  todo.value.filter((e) => e.orgId === o.orgId).forEach((e, i) =>
    setVeh(e, o.vehId === 'rr' ? list[i % list.length] : list.find((v) => v.vehId === o.vehId)))
  remember(o)
}

function fillMinutes(o: OrgChoice) {
  const all = arriveOptions.value.map((m) => Number(m.key))
  for (const e of todo.value) {
    if (e.orgId === o.orgId) e.minutes = o.minutes === 'random' ? all[Math.floor(Math.random() * all.length)] : o.minutes
  }
  remember(o)
}
</script>

<style scoped>
.pd-intro { margin: 0 0 12px; font-size: 13px; line-height: 1.7; color: var(--rc-text-2); }
.pd-loading { display: flex; align-items: center; gap: 8px; margin: 24px 0; font-size: 14px; color: var(--rc-text-2); }
.pd-error { margin-bottom: 10px; font-size: 13px; color: var(--rc-danger); }
.pd-notes { margin-bottom: 12px; padding: 8px 12px; font-size: 13px; line-height: 1.7; color: var(--rc-text); background: var(--rc-warning-soft); border-radius: var(--rc-radius-sm); }
.pd-muted { font-size: 12px; color: var(--rc-text-2); }
.pd-warn { font-size: 12px; color: var(--rc-warning); }

.pd-orgs { margin-bottom: 16px; padding: 12px; background: var(--rc-surface-2); border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); }
.pd-line { display: flex; align-items: center; gap: 4px 12px; flex-wrap: wrap; padding: 6px 0; font-size: 13px; line-height: 1.5; color: var(--rc-text); }
.pd-org { flex: 1 1 200px; display: flex; flex-direction: column; }
.pd-choice { flex: 1 1 400px; display: flex; align-items: center; gap: 6px 12px; flex-wrap: wrap; }
.pd-choice .el-button { margin: 0; }
.pd-tech { flex: 1 1 180px; }
.pd-minutes { flex: 1 1 130px; }
.pd-taken { color: var(--rc-text-2); }
.pd-row-msg { flex-basis: 100%; margin: 0; font-size: 12px; color: var(--rc-danger); }

.pd-list-head { display: flex; align-items: center; gap: 4px 12px; flex-wrap: wrap; margin-bottom: 6px; }
.pd-list { max-height: 44vh; overflow-y: auto; border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); }
.pd-order { padding: 8px 12px; content-visibility: auto; contain-intrinsic-size: auto 110px; }
.pd-order + .pd-order { border-top: 1px solid var(--rc-border); }
.pd-order header { display: flex; align-items: baseline; gap: 10px; color: var(--rc-text); }

.pd-footer { display: flex; align-items: center; justify-content: flex-end; gap: 8px 12px; flex-wrap: wrap; }
.pd-footer .el-button { margin: 0; }
.pd-left { margin-right: auto; text-align: left; }
.pd-interval { width: 70px; }

@media (max-width: 768px) {
  .pd-list { max-height: none; }
}
</style>
