<template>
  <el-dialog
    :model-value="modelValue" title="多任务预派单" width="1020px" top="4vh"
    append-to-body :close-on-click-modal="false" @update:model-value="close"
  >
    <div class="pd-sub">
      平台建单后会自动把订单预派给几家救援公司，各家调度在截止前接单：选一组在线的<b>技师 + 车</b>，报<b>预计到达时长</b>。
      接单只认那家公司自己的调度账号，所以只有配了账号的公司能报。
      <div class="pd-accounts">
        已配调度账号：
        <template v-if="accounts.length">
          <el-tag
            v-for="a in accounts" :key="a.loginName" size="small" effect="plain"
            :type="a.ok ? 'success' : 'danger'" class="mr-1"
          >{{ a.ok ? `${a.orgId} ${a.orgName}（${a.realName}）` : `${a.loginName} 登录失败` }}</el-tag>
        </template>
        <span v-else>无（在 .env 的 EXTERNAL_RESCUE_SUPPLIER_* 里配）</span>
      </div>
    </div>

    <!-- 各公司默认值 -->
    <div v-if="orgDefaults.length" class="pd-section">
      <div class="pd-section-head">
        <span class="rc-panel-title">默认值（按公司）</span>
        <el-button size="small" :disabled="submitting" @click="applyDefaults">应用到待提交的明细</el-button>
      </div>
      <el-table :data="orgDefaults" border size="small">
        <el-table-column label="救援公司" min-width="200">
          <template #default="{ row }">
            <span class="rc-mono">{{ row.orgId }}</span> · {{ row.orgName }}
            <span class="pd-muted">（{{ row.count }} 单）</span>
          </template>
        </el-table-column>
        <el-table-column label="调度技师" width="260">
          <template #default="{ row }">
            <el-select v-model="row.vehId" size="small" style="width: 100%">
              <el-option label="轮流分配（每单换一位）" value="rr" />
              <el-option
                v-for="v in vehiclesByOrg[row.orgId] || []" :key="v.vehId"
                :label="vehLabel(v)" :value="v.vehId"
              />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="预计到达" width="180">
          <template #default="{ row }">
            <el-select v-model="row.minutes" size="small" style="width: 100%">
              <el-option label="随机" value="random" />
              <el-option v-for="o in arriveOptions" :key="o.key" :label="o.label" :value="Number(o.key)" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="可派技师" min-width="90">
          <template #default="{ row }">
            <span :class="{ 'pd-warn': !(vehiclesByOrg[row.orgId] || []).length }">
              {{ (vehiclesByOrg[row.orgId] || []).length }} 组
            </span>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- 明细 -->
    <div class="pd-section">
      <div class="pd-section-head">
        <span class="rc-panel-title">预派单明细</span>
        <span class="pd-stat">
          <el-checkbox v-model="showAll" size="small">显示没有账号的公司</el-checkbox>
          共 {{ visible.length }} 条 · 成功 {{ stat.ok }} · 失败 {{ stat.fail }} · 待提交 {{ stat.todo }}
          <el-button link size="small" type="primary" :loading="loading" :disabled="submitting" @click="load">刷新</el-button>
        </span>
      </div>
      <div v-if="loadErrors.length" class="pd-errors">
        <div v-for="e in loadErrors" :key="e">{{ e }}</div>
      </div>
      <el-table v-loading="loading" :data="visible" border size="small" max-height="380" :span-method="spanByCase">
        <el-table-column label="订单" width="140">
          <template #default="{ row }">
            <div class="rc-mono">{{ row.caseId }}</div>
            <div class="pd-muted">{{ vehNoOf(row.caseId) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="救援公司" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <div><span class="rc-mono">{{ row.orgId }}</span> · {{ row.orgName }}</div>
            <div v-if="row.deadline" class="pd-muted" :class="{ 'pd-warn': isPast(row.deadline) }">
              截止 {{ row.deadline.slice(11) }}{{ isPast(row.deadline) ? '（已过）' : '' }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="调度技师" width="230">
          <template #default="{ row }">
            <span v-if="!editable(row)" class="pd-muted">{{ row.jisName ? `${row.jisName} · ${row.vehNo}` : '—' }}</span>
            <el-select
              v-else v-model="row.vehId" size="small" style="width: 100%" placeholder="选技师 + 车"
              @change="onPickVeh(row)"
            >
              <el-option
                v-for="v in vehiclesByOrg[row.orgId] || []" :key="v.vehId"
                :label="vehLabel(v)" :value="v.vehId"
              />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="预计到达" width="140">
          <template #default="{ row }">
            <span v-if="!editable(row)" class="pd-muted">{{ row.minutes ? arriveLabel(row.minutes) : '—' }}</span>
            <el-select v-else v-model="row.minutes" size="small" style="width: 100%" placeholder="选时长">
              <el-option v-for="o in arriveOptions" :key="o.key" :label="o.label" :value="Number(o.key)" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="结果" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <el-tag size="small" :type="tagType(row.status)">{{ statusText(row.status) }}</el-tag>
            <div v-if="row.message" class="pd-muted" :title="row.message">{{ row.message }}</div>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty
            :description="loading ? '加载中…' : '这些订单还没有预派单记录（刚建的单稍等几秒点「刷新」）'"
            :image-size="50"
          />
        </template>
      </el-table>
    </div>

    <template #footer>
      <div class="pd-footer">
        <span class="pd-muted">
          提交间隔
          <el-input-number v-model="intervalMs" :min="0" :max="10000" :step="200" :controls="false" size="small" style="width: 80px" />
          ms
        </span>
        <el-progress
          v-if="submitting || progress.total"
          :percentage="progress.total ? Math.round((progress.done / progress.total) * 100) : 0"
          :stroke-width="6" style="width: 160px"
        />
        <el-button v-if="submitting" @click="aborted = true">停止</el-button>
        <el-button v-else @click="close(false)">关闭</el-button>
        <el-button type="primary" :loading="submitting" :disabled="!stat.todo || loading" @click="submit">
          提交 {{ stat.todo }} 条
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, reactive, computed, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  preDispatchApi,
  type ArriveOption,
  type DispatchableVeh,
  type PreDispatchEntry,
  type SupplierAccountInfo,
} from '@/api/preDispatch'

interface OrderBrief {
  caseId: string
  vehNo: string
}

/** 一家（有账号的）公司的默认值：vehId='rr' 轮流分配，minutes='random' 随机 */
interface OrgDefault {
  orgId: number
  orgName: string
  count: number
  vehId: number | 'rr'
  minutes: number | 'random'
}

const props = defineProps<{
  modelValue: boolean
  orders: OrderBrief[]
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  /** 每条明细有结果（含打开时平台上已接过的）就抛给页面，行上显示各公司的接单情况 */
  result: [entry: PreDispatchEntry]
}>()

const DEFAULTS_KEY = 'preDispatchDefaults'

const accounts = ref<SupplierAccountInfo[]>([])
const arriveOptions = ref<ArriveOption[]>([])
const entries = ref<PreDispatchEntry[]>([])
const vehiclesByOrg = reactive<Record<number, DispatchableVeh[]>>({})
const orgDefaults = ref<OrgDefault[]>([])
const loadErrors = ref<string[]>([])
const showAll = ref(false)
const loading = ref(false)
const submitting = ref(false)
const aborted = ref(false)
const intervalMs = ref(500)
const progress = reactive({ done: 0, total: 0 })

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

const visible = computed(() => (showAll.value ? entries.value : entries.value.filter((e) => e.hasAccount)))

const stat = computed(() => ({
  ok: entries.value.filter((e) => e.status === 'ok').length,
  fail: entries.value.filter((e) => e.status === 'fail').length,
  todo: entries.value.filter((e) => e.status === 'pending' || e.status === 'fail').length,
}))

watch(() => props.modelValue, (open) => {
  if (!open) return
  progress.done = progress.total = 0
  if (!arriveOptions.value.length) preDispatchApi.arriveOptions().then((v) => (arriveOptions.value = v || [])).catch(() => {})
  preDispatchApi.accounts().then((v) => (accounts.value = v || [])).catch(() => {})
  load()
})

/** 拉每单的预派单名单 → 明细；再按公司拉一次可派的技师 + 车，铺上默认值 */
async function load() {
  loading.value = true
  loadErrors.value = []
  const next: PreDispatchEntry[] = []
  try {
    for (const o of props.orders) {
      try {
        const list = await preDispatchApi.info(o.caseId)
        if (!list?.length) loadErrors.value.push(`${o.caseId}：平台上还没有预派单记录`)
        for (const r of list || []) {
          const accepted = !!r.jisId
          next.push({
            caseId: o.caseId,
            orgId: r.caseToOrgId,
            orgName: r.caseToOrgName,
            deadline: r.acceptOrderStopTime || '',
            hasAccount: r.hasAccount,
            vehId: accepted ? r.vehId : undefined,
            jisId: r.jisId || '',
            jisName: r.jisName || '',
            vehNo: r.vehNo || '',
            minutes: accepted ? r.maybeArriveMinutes : undefined,
            status: accepted ? 'ok' : r.hasAccount ? 'pending' : 'skip',
            message: accepted
              ? `平台上已接单（${r.reportAcctName || ''} ${r.reportTime || ''}）`.replace('（ ）', '')
              : r.hasAccount ? '' : '没有这家的调度账号',
          })
        }
      } catch (e) {
        loadErrors.value.push(`${o.caseId}：${e instanceof Error ? e.message : String(e)}`)
      }
    }
    entries.value = next
    next.filter((e) => e.status === 'ok').forEach((e) => emit('result', { ...e }))
    await loadVehicles()
    buildOrgDefaults()
    applyDefaults()
  } finally {
    loading.value = false
  }
}

async function loadVehicles() {
  const orgs = new Map<number, string>()
  for (const e of entries.value) if (e.hasAccount && !orgs.has(e.orgId)) orgs.set(e.orgId, e.caseId)
  for (const [orgId, caseId] of orgs) {
    if (vehiclesByOrg[orgId]?.length) continue
    try {
      vehiclesByOrg[orgId] = (await preDispatchApi.vehicles(orgId, caseId)) || []
    } catch {
      vehiclesByOrg[orgId] = []
    }
  }
}

function buildOrgDefaults() {
  let saved: Record<string, { vehId: number | 'rr'; minutes: number | 'random' }> = {}
  try {
    saved = JSON.parse(localStorage.getItem(DEFAULTS_KEY) || '{}')
  } catch { /* 用默认 */ }
  const byOrg = new Map<number, OrgDefault>()
  for (const e of entries.value) {
    if (!e.hasAccount) continue
    const d = byOrg.get(e.orgId)
    if (d) {
      d.count++
      continue
    }
    const s = saved[e.orgId]
    const vehOk = s && (s.vehId === 'rr' || (vehiclesByOrg[e.orgId] || []).some((v) => v.vehId === s.vehId))
    byOrg.set(e.orgId, {
      orgId: e.orgId,
      orgName: e.orgName,
      count: 1,
      vehId: vehOk ? s.vehId : 'rr',
      minutes: s?.minutes ?? 'random',
    })
  }
  orgDefaults.value = [...byOrg.values()]
}

watch(orgDefaults, (v) => {
  try {
    const out: Record<number, { vehId: number | 'rr'; minutes: number | 'random' }> = {}
    for (const d of v) out[d.orgId] = { vehId: d.vehId, minutes: d.minutes }
    localStorage.setItem(DEFAULTS_KEY, JSON.stringify(out))
  } catch { /* 存不了就算了 */ }
}, { deep: true })

/** 按公司默认值填待提交 / 失败的明细；轮流分配在同一家公司内按订单顺序换技师 */
function applyDefaults() {
  const turn = new Map<number, number>()
  for (const e of entries.value) {
    if (!editable(e)) continue
    const d = orgDefaults.value.find((x) => x.orgId === e.orgId)
    const vehs = vehiclesByOrg[e.orgId] || []
    if (!d) continue
    let veh: DispatchableVeh | undefined
    if (d.vehId === 'rr') {
      const i = turn.get(e.orgId) ?? 0
      veh = vehs.length ? vehs[i % vehs.length] : undefined
      turn.set(e.orgId, i + 1)
    } else {
      veh = vehs.find((v) => v.vehId === d.vehId)
    }
    setVeh(e, veh)
    e.minutes = d.minutes === 'random' ? randomMinutes() : d.minutes
  }
}

function randomMinutes(): number | undefined {
  const opts = arriveOptions.value
  return opts.length ? Number(opts[Math.floor(Math.random() * opts.length)].key) : undefined
}

function setVeh(e: PreDispatchEntry, v: DispatchableVeh | undefined) {
  e.vehId = v?.vehId
  e.jisId = v?.jisId || ''
  e.jisName = v?.jisName || ''
  e.vehNo = v?.vehNo || ''
}

function onPickVeh(e: PreDispatchEntry) {
  setVeh(e, (vehiclesByOrg[e.orgId] || []).find((v) => v.vehId === e.vehId))
}

function editable(e: PreDispatchEntry) {
  return e.status === 'pending' || e.status === 'fail'
}

async function submit() {
  const targets = entries.value.filter(editable)
  const missing = targets.find((e) => !e.vehId || !e.jisId || !e.minutes)
  if (missing) {
    ElMessage.warning(`订单 ${missing.caseId} / 公司 ${missing.orgId} 还没选技师或预计到达`)
    return
  }
  submitting.value = true
  aborted.value = false
  progress.done = 0
  progress.total = targets.length
  try {
    for (const e of targets) {
      if (aborted.value) break
      e.status = 'sending'
      e.message = ''
      try {
        e.message = await preDispatchApi.submit({
          caseId: e.caseId,
          orgId: e.orgId,
          jisId: e.jisId,
          vehId: e.vehId!,
          maybeArriveMinutes: e.minutes!,
        }) || ''
        e.status = 'ok'
      } catch (err) {
        e.status = 'fail'
        e.message = err instanceof Error ? err.message : String(err)
      }
      emit('result', { ...e })
      progress.done++
      if (intervalMs.value > 0 && progress.done < progress.total) await sleep(intervalMs.value)
    }
  } finally {
    submitting.value = false
  }
  const fail = targets.filter((e) => e.status === 'fail').length
  const tail = aborted.value ? '（已停止）' : ''
  if (fail) ElMessage.warning(`预派单完成${tail}：成功 ${progress.done - fail} 条，失败 ${fail} 条`)
  else ElMessage.success(`预派单完成${tail}：成功 ${progress.done} 条`)
}

function vehLabel(v: DispatchableVeh) {
  return `${v.jisName || v.jisId} · ${v.vehNo}`
}

function arriveLabel(minutes: number) {
  return arriveOptions.value.find((o) => Number(o.key) === minutes)?.label ?? `${minutes} 分钟`
}

function vehNoOf(caseId: string): string {
  return props.orders.find((o) => o.caseId === caseId)?.vehNo ?? ''
}

function isPast(time: string) {
  const t = new Date(time.replace(' ', 'T')).getTime()
  return !Number.isNaN(t) && t < Date.now()
}

/** 同一单的几家公司挨着排，订单列合并成一格 */
function spanByCase({ rowIndex, columnIndex }: { rowIndex: number; columnIndex: number }) {
  if (columnIndex !== 0) return { rowspan: 1, colspan: 1 }
  const list = visible.value
  const id = list[rowIndex].caseId
  if (rowIndex > 0 && list[rowIndex - 1].caseId === id) return { rowspan: 0, colspan: 0 }
  let n = 1
  while (rowIndex + n < list.length && list[rowIndex + n].caseId === id) n++
  return { rowspan: n, colspan: 1 }
}

function statusText(s: PreDispatchEntry['status']) {
  return { pending: '待提交', sending: '提交中', ok: '已接单', fail: '失败', skip: '无账号' }[s]
}

function tagType(s: PreDispatchEntry['status']) {
  return ({ pending: 'info', sending: 'warning', ok: 'success', fail: 'danger', skip: 'info' } as const)[s]
}

function close(value: boolean) {
  if (!value && submitting.value) {
    ElMessage.warning('正在提交，先点「停止」')
    return
  }
  emit('update:modelValue', value)
}
</script>

<style scoped>
.pd-sub {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-bottom: 12px;
  line-height: 1.6;
}
.pd-accounts {
  margin-top: 6px;
}
.pd-section + .pd-section {
  margin-top: 16px;
}
.pd-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.pd-muted,
.pd-stat {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.pd-stat {
  display: flex;
  align-items: center;
  gap: 10px;
}
.pd-warn {
  color: var(--el-color-danger);
}
.pd-errors {
  font-size: 12px;
  color: var(--el-color-warning);
  margin-bottom: 6px;
}
.pd-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}
</style>
