<template>
  <div class="mo">
    <div>
      <span class="rc-eyebrow">SOS ORDER · {{ isPre ? '批量预派单' : '批量建单' }}</span>
      <h2 class="mo-title">{{ isPre ? '多任务预派单' : '多订单发起' }}</h2>
    </div>

    <!-- 生成条件 -->
    <div class="rc-card mo-cond">
      <div class="mo-cond-head">
        <div class="rc-panel-title">生成条件 <span class="rc-sub">在地市内随机撒点生成救援地址，再按里程反推目的地</span></div>
        <el-button link size="small" @click="condCollapsed = !condCollapsed">{{ condCollapsed ? '展开条件' : '收起条件' }}</el-button>
      </div>
      <OrderCondForm v-show="!condCollapsed" ref="condRef" :form="form" :city-props="cityProps" :city-label="cityLabel" />
      <div class="mo-gen">
        <el-button type="primary" :loading="generating" :disabled="!list.loaded.value || busy" @click="generate">生成 {{ form.count || 0 }} 单</el-button>
        <template v-if="generating">
          <el-button plain @click="genStopped = true">停止生成</el-button>
          <el-progress class="mo-gen-bar" :percentage="percent(gen.done, gen.total)" :stroke-width="8">
            <span class="rc-mono">{{ gen.done }} / {{ gen.total }}</span>
          </el-progress>
        </template>
        <span v-else-if="condCollapsed" class="mo-note">{{ condText(condOf()) }}</span>
      </div>
    </div>

    <!-- 待发列表 -->
    <div ref="listCardRef" class="rc-card mo-list-card">
      <div class="mo-list-head">
        <div class="rc-panel-title">待发列表</div>
        <span v-if="stat.pending" class="rc-badge rc-badge--idle">待提交 {{ stat.pending }}</span>
        <span v-if="stat.created" class="rc-badge rc-badge--running">已建成 {{ stat.created }}</span>
        <span v-if="stat.fail" class="rc-badge rc-badge--danger">失败 {{ stat.fail }}</span>
        <div class="mo-import">
          <el-input v-model="importIds" clearable placeholder="加已有订单：填订单号，多个用逗号分隔" :disabled="busy" @keyup.enter="importOrders">
            <template #append><el-button :loading="importing" :disabled="busy || !list.loaded.value" @click="importOrders">添加</el-button></template>
          </el-input>
        </div>
      </div>

      <div class="mo-actions">
        <!-- 只高亮下一步该点的：先提交，都提交完了再模拟 / 预派单 -->
        <el-button :type="sendable.length ? 'primary' : ''" :loading="sendStarting" :disabled="busy || !sendable.length" @click="submit">提交 {{ sendable.length }} 单</el-button>
        <el-button
          :type="!sendable.length && targets.length ? 'primary' : ''"
          :disabled="busy || !targets.length || !!nextBlock" :title="nextBlock"
          @click="isPre ? openPreDispatch() : (simOpen = true)"
        >
          {{ isPre ? '预派单' : '模拟' }}{{ picked.length ? '选中' : '全部' }} {{ targets.length }} 单
        </el-button>
        <el-button :disabled="!createdIds.length" @click="copyIds">复制订单号</el-button>
        <el-dropdown trigger="click" @command="clean">
          <el-button :disabled="!rows.length || busy">清理<el-icon class="el-icon--right"><ArrowDown /></el-icon></el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="done" :disabled="!finishedRows.length">移走已跑完的 {{ finishedRows.length }} 单</el-dropdown-item>
              <el-dropdown-item command="unsent" :disabled="!unsent.length">删掉没提交的 {{ unsent.length }} 单</el-dropdown-item>
              <el-dropdown-item command="all">全部清空</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>

      <!-- 后台在做的事 -->
      <div v-if="list.error.value" class="mo-bar mo-bar--error">
        {{ list.error.value }}
        <el-button link type="primary" @click="list.loaded.value ? list.flush() : list.load()">重试</el-button>
      </div>
      <div v-if="job && list.sending.value" class="mo-bar">
        <div class="mo-bar-main">
          <b>{{ job.state === 'stopping' ? '正在停止，手上这一单发完就停' : '正在后台提交' }}</b>
          <span class="rc-mono">{{ job.done }} / {{ job.total }}</span>
          <span class="mo-note">关掉页面也会继续</span>
          <el-button v-if="job.state === 'running'" class="mo-bar-stop" size="small" type="danger" plain @click="run(list.stopSending)">停止提交</el-button>
        </div>
        <el-progress :percentage="percent(job.done, job.total)" :stroke-width="6" :show-text="false" />
      </div>
      <div v-else-if="job?.message && job.finishedAt !== hiddenJob" class="mo-bar mo-bar--warn">
        <span>{{ job.message }}</span>
        <el-button link size="small" @click="hiddenJob = job.finishedAt">知道了</el-button>
      </div>
      <div v-if="acceptJob && list.accepting.value" class="mo-bar">
        <div class="mo-bar-main">
          <b>{{ acceptJob.state === 'stopping' ? '正在停止，手上这一条报完就停' : '正在后台接单' }}</b>
          <span class="rc-mono">{{ acceptJob.done }} / {{ acceptJob.total }}</span>
          <span class="mo-note">关掉页面也会继续</span>
          <el-button v-if="acceptJob.state === 'running'" class="mo-bar-stop" size="small" type="danger" plain @click="run(list.stopAccepting)">停止接单</el-button>
        </div>
        <el-progress :percentage="percent(acceptJob.done, acceptJob.total)" :stroke-width="6" :show-text="false" />
      </div>
      <div v-else-if="acceptJob?.message && acceptJob.finishedAt !== hiddenAccept" class="mo-bar mo-bar--warn">
        <span>{{ acceptJob.message }}</span>
        <el-button link size="small" @click="hiddenAccept = acceptJob.finishedAt">知道了</el-button>
      </div>
      <div v-if="simBatch && list.simulating.value" class="mo-bar">
        <div class="mo-bar-main">
          <b>{{ simBatch.state === 'stopping' ? '正在停止，已启动的会跑完' : simBatch.preparing ? '正在检查订单、分配技师' : '正在后台模拟' }}</b>
          <span>{{ countText(simBatch.counts) }}</span>
          <span class="mo-note">关掉页面也会继续</span>
          <el-button link type="primary" size="small" @click="router.push('/task')">去任务管理</el-button>
          <el-button v-if="simBatch.state === 'running'" class="mo-bar-stop" size="small" type="danger" plain @click="stopSim">停止批量</el-button>
        </div>
        <div v-for="n in simBatch.notes" :key="n" class="mo-note">⚠ {{ n }}</div>
      </div>
      <div v-if="otherBatch && !isPre" class="mo-bar">
        <span>「{{ otherBatch.source || 'AI助手' }}」发起的 {{ otherBatch.total }} 单批量模拟还在跑，同一时间只能跑一批，等它跑完再开始这里的。</span>
      </div>

      <!-- 手机：卡片 -->
      <div v-if="narrow" class="mo-cards">
        <label v-if="pickable.length" class="mo-pick-all">
          <el-checkbox :model-value="allPicked" :indeterminate="somePicked" @change="pickAll" /> 全选能{{ isPre ? '预派单' : '模拟' }}的 {{ pickable.length }} 单
        </label>
        <article v-for="(row, i) in rows" :key="row.key" class="mo-item">
          <header class="mo-item-head">
            <el-checkbox v-if="canPick(row)" :model-value="pickedKeys.has(row.key)" :aria-label="`选择第 ${i + 1} 单`" @change="pick(row)" />
            <b class="rc-mono">{{ row.vehNo || '—' }}</b>
            <span class="rc-badge" :class="STATUS_BADGE[row.status]">{{ statusText(row) }}</span>
          </header>
          <div v-if="row.caseId" class="rc-mono mo-case">{{ row.caseId }}</div>
          <div v-if="row.message" class="mo-msg" :class="{ 'mo-msg--error': row.status === 'fail' }">{{ row.message }}</div>
          <PreDispatchResult v-if="pre[row.caseId]" :entries="pre[row.caseId]" />
          <SimStatusCell v-if="!isPre && sim[row.caseId]" :item="sim[row.caseId]" />
          <dl class="mo-item-grid">
            <div><dt>救援项目</dt><dd>{{ categoryText(row) }}</dd></div>
            <div><dt>来源机构</dt><dd>{{ row.cond?.caseFromOrgId ?? '—' }}</dd></div>
            <div class="mo-item-wide"><dt>车主</dt><dd>{{ row.userName }} {{ row.userPhone }}</dd></div>
            <div class="mo-item-wide"><dt>救援地址</dt><dd>{{ row.rescueAddress || '—' }}</dd></div>
            <div v-if="row.expdestAddress" class="mo-item-wide"><dt>目的地{{ row.distanceKm ? `（${row.distanceKm.toFixed(1)} km）` : '' }}</dt><dd>{{ row.expdestAddress }}</dd></div>
          </dl>
          <footer class="mo-item-ops">
            <el-button size="small" @click="detailKey = row.key">详情</el-button>
            <el-button v-if="!row.caseId" size="small" :disabled="busy" @click="regenerate(row)">重新生成</el-button>
            <el-button size="small" type="danger" plain :disabled="busy" @click="remove([row])">{{ row.caseId ? '移走' : '删除' }}</el-button>
          </footer>
        </article>
        <p v-if="!rows.length" class="mo-empty">{{ emptyText }}</p>
      </div>

      <!-- 桌面：表格 -->
      <el-table v-else :data="rows" row-key="key" border stripe size="small" max-height="calc(100vh - 230px)">
        <el-table-column width="46" align="center">
          <template #header>
            <el-checkbox :model-value="allPicked" :indeterminate="somePicked" :disabled="!pickable.length" aria-label="全选" @change="pickAll" />
          </template>
          <template #default="{ row, $index }">
            <el-checkbox :model-value="pickedKeys.has(row.key)" :disabled="!canPick(row)" :aria-label="`选择第 ${$index + 1} 单`" @change="pick(row)" />
          </template>
        </el-table-column>
        <el-table-column type="index" label="#" width="46" align="center" />
        <el-table-column label="订单" width="190">
          <template #default="{ row }">
            <div class="mo-cell-row">
              <b class="rc-mono">{{ row.vehNo || '—' }}</b>
              <span class="rc-badge" :class="STATUS_BADGE[row.status as OrderRow['status']]">{{ statusText(row) }}</span>
            </div>
            <div v-if="row.caseId" class="rc-mono mo-case">{{ row.caseId }}</div>
            <div v-if="row.message" class="mo-msg" :class="{ 'mo-msg--error': row.status === 'fail' }">{{ row.message }}</div>
          </template>
        </el-table-column>
        <el-table-column v-if="isPre" label="预派单" min-width="210">
          <template #default="{ row }"><PreDispatchResult :entries="pre[row.caseId]" /></template>
        </el-table-column>
        <el-table-column v-else label="模拟进度" min-width="210">
          <template #default="{ row }"><SimStatusCell :item="sim[row.caseId]" /></template>
        </el-table-column>
        <el-table-column label="项目 / 车主" width="170">
          <template #default="{ row }">
            <div>{{ categoryText(row) }}<span class="mo-sub"> · 来源 {{ row.cond?.caseFromOrgId ?? '—' }}</span></div>
            <div class="mo-sub">{{ row.userName }} <span class="rc-mono">{{ row.userPhone }}</span></div>
          </template>
        </el-table-column>
        <el-table-column label="救援地址 → 目的地" min-width="270">
          <template #default="{ row }">
            <div>{{ row.rescueAddress || '—' }}</div>
            <div v-if="row.rescueAddress" class="mo-sub">
              <template v-if="row.expdestAddress">→ {{ row.expdestAddress }}<b v-if="row.distanceKm" class="rc-mono mo-km">{{ row.distanceKm.toFixed(1) }} km</b></template>
              <template v-else>没有目的地{{ isPre ? '' : '，模拟时随机' }}</template>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="176" fixed="right">
          <template #default="{ row }">
            <div class="mo-ops">
              <el-button link size="small" @click="detailKey = row.key">详情</el-button>
              <el-button v-if="!row.caseId" link size="small" type="primary" :disabled="busy" @click="regenerate(row)">重新生成</el-button>
              <el-button link size="small" type="danger" :disabled="busy" @click="remove([row])">{{ row.caseId ? '移走' : '删除' }}</el-button>
            </div>
          </template>
        </el-table-column>
        <template #empty><p class="mo-empty">{{ emptyText }}</p></template>
      </el-table>
    </div>

    <OrderDetailDrawer :row="detailRow" :sim="detailRow ? sim[detailRow.caseId] : undefined" @close="detailKey = ''" />
    <BatchSimDialog v-if="!isPre" v-model="simOpen" :rows="targets" :starting="simStarting" :fallback-org-id="form.caseFromOrgId" @start="simulate" />
    <PreDispatchDialog v-else v-model="preOpen" :orders="preOrders" :starting="preStarting" @loaded="list.poll" @start="acceptOrders" />
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'
import { taskApi } from '@/api/task'
import type { OrderCond, OrderRow, PreEntry, SendJob, SimBatch, SimulateRequest } from '@/api/multiOrder'
import type { CreateOrderRequest, OrderDetail } from '@/types/task'
import { RESCUE_CATEGORIES, RESCUE_TYPES } from '@/constants/rescue'
import { countText } from '@/constants/batch'
import { useMultiOrderList } from '@/composables/useMultiOrderList'
import { bodyOf, emptyRow, useOrderGenerator } from '@/composables/useOrderGenerator'
import OrderCondForm from '@/components/order/OrderCondForm.vue'
import SimStatusCell from '@/components/order/SimStatusCell.vue'
import PreDispatchResult from '@/components/order/PreDispatchResult.vue'
import OrderDetailDrawer from '@/components/order/OrderDetailDrawer.vue'
import BatchSimDialog from '@/components/order/BatchSimDialog.vue'
import PreDispatchDialog from '@/components/order/PreDispatchDialog.vue'

/**
 * 生成一批订单 → 提交到平台 → 批量模拟（或预派单）。待发列表存在服务器上，提交、模拟、接单都在后台跑，
 * 这个页面只是看和改那份列表：刷新、关掉、换设备都不影响。只有「生成」在浏览器里做（要调高德），边生成边存。
 */
const props = withDefaults(defineProps<{
  /** predispatch = 多任务预派单页（MultiPreDispatchView 以此复用本页）：建完单后走预派单而不是模拟 */
  mode?: 'order' | 'predispatch'
}>(), { mode: 'order' })
const isPre = computed(() => props.mode === 'predispatch')
const router = useRouter()

const list = useMultiOrderList(props.mode, { sent: onSent, accepted: onAccepted, simulated: onSimulated })
const { rows, job, sim, simBatch, otherBatch, acceptJob, pre } = list
const { form, ready, cityProps, city, cityLabel, condOf, saveCond, loadCond, buildRow } = useOrderGenerator()

const generating = ref(false)
const importing = ref(false)
const sendStarting = ref(false)
/** 这些时候不能改列表 */
const busy = computed(() => generating.value || importing.value || sendStarting.value || list.sending.value)

const narrow = ref(false)
const syncNarrow = () => { narrow.value = window.matchMedia('(max-width: 768px)').matches }
syncNarrow()
onMounted(() => window.addEventListener('resize', syncNarrow))
onBeforeUnmount(() => window.removeEventListener('resize', syncNarrow))

const percent = (done: number, total: number) => (total ? Math.round((done / total) * 100) : 0)

/** 出错时接口层已经弹过提示，这里只管别让它变成未处理的异常 */
async function run(fn: () => Promise<unknown>) {
  try {
    await fn()
  } catch {
    // 已提示
  }
}

// ── 显示 ─────────────────────────────────────────────────────────

const STATUS_BADGE: Record<OrderRow['status'], string> = {
  pending: 'rc-badge--idle', sending: 'rc-badge--paused', ok: 'rc-badge--running', fail: 'rc-badge--danger',
}
function statusText(row: OrderRow): string {
  if (row.imported) return '已有订单'
  return { pending: '待提交', sending: '提交中', ok: '已建成', fail: row.rescueAddress ? '提交失败' : '生成失败' }[row.status]
}
const nameOf = (label?: string) => label?.replace(/^\d+ - /, '') ?? ''
function categoryText(row: OrderRow): string {
  return row.cond ? nameOf(RESCUE_CATEGORIES.find((c) => c.value === row.cond!.rescueCategory)?.label) || String(row.cond.rescueCategory) : '—'
}
function condText(c: OrderCond): string {
  const type = nameOf(RESCUE_TYPES.find((t) => t.value === c.rescueType)?.label)
  const category = nameOf(RESCUE_CATEGORIES.find((x) => x.value === c.rescueCategory)?.label)
  return [city.value?.name, `${type}${category ? ` · ${category}` : ''}`, c.caseFromOrgId ? `来源 ${c.caseFromOrgId}` : ''].filter(Boolean).join('，')
}
const emptyText = computed(() =>
  list.loaded.value ? '还没有订单。填好条件点「生成」，或者在上面填订单号添加已有的单。' : list.error.value ? '列表没读出来' : '正在读取列表…')

/** 能提交：地址生成好了、还没建成（失败的可以重提） */
const isUnsent = (r: OrderRow) => !r.caseId && r.status !== 'ok'
const unsent = computed(() => rows.value.filter(isUnsent))
const sendable = computed(() => unsent.value.filter((r) => r.rescueAddress && r.status !== 'sending'))
const createdIds = computed(() => rows.value.filter((r) => r.caseId).map((r) => r.caseId))
const finishedRows = computed(() => rows.value.filter((r) => sim.value[r.caseId]?.state === 'done'))
const stat = computed(() => ({
  pending: rows.value.filter((r) => r.status === 'pending' || r.status === 'sending').length,
  created: createdIds.value.length,
  fail: rows.value.filter((r) => r.status === 'fail').length,
}))

const detailKey = ref('')
const detailRow = computed(() => rows.value.find((r) => r.key === detailKey.value) ?? null)

// ── 勾选（表格和卡片共用；一单都没勾 = 全部） ─────────────────────

const pickedKeys = ref(new Set<string>())

function canPick(row: OrderRow): boolean {
  if (!row.caseId) return false
  if (isPre.value) return true
  // 没有救援坐标规划不了路线；在跑和跑完的不用再跑，失败 / 跳过的可以重来
  const state = sim.value[row.caseId]?.state
  return !!row.rescueLon && !!row.rescueLat && (!state || state === 'failed' || state === 'skipped')
}
const pickable = computed(() => rows.value.filter(canPick))
const picked = computed(() => pickable.value.filter((r) => pickedKeys.value.has(r.key)))
const targets = computed(() => (picked.value.length ? picked.value : pickable.value))
const allPicked = computed(() => !!pickable.value.length && picked.value.length === pickable.value.length)
const somePicked = computed(() => !!picked.value.length && !allPicked.value)

function pick(row: OrderRow) {
  if (!pickedKeys.value.delete(row.key)) pickedKeys.value.add(row.key)
}
function pickAll() {
  pickedKeys.value = new Set(allPicked.value ? [] : pickable.value.map((r) => r.key))
}

// ── 生成 ─────────────────────────────────────────────────────────

const condRef = ref<InstanceType<typeof OrderCondForm>>()
const listCardRef = ref<HTMLElement>()
const condCollapsed = ref(false)
const gen = reactive({ done: 0, total: 0 })
const genStopped = ref(false)

/** 生成时几秒存一次就够了，不用每单都存一遍整份列表 */
const GEN_SAVE_MS = 4000

/** 条件没填好就展开让人补 */
async function condReady(): Promise<boolean> {
  if (!(await condRef.value?.validate())) {
    condCollapsed.value = false
    return false
  }
  if (!city.value?.center.lon) {
    ElMessage.warning('地市数据还没加载好，请重新选一下地市')
    condCollapsed.value = false
    return false
  }
  return true
}

async function generate() {
  if (!(await condReady())) return
  // 没提交的会被新的替换；已建成的问一下留不留
  let keep: OrderRow[] = []
  if (createdIds.value.length) {
    const running = rows.value.filter((r) => ['waiting', 'starting', 'running'].includes(sim.value[r.caseId]?.state)).length
    try {
      await ElMessageBox.confirm(
        `列表里有 ${createdIds.value.length} 张已建成的订单${running ? `，其中 ${running} 单还在模拟（移走也会继续跑）` : ''}。要移走它们再生成新的吗？平台上的订单不受影响。`,
        '生成新的一批',
        { confirmButtonText: '移走旧的', cancelButtonText: '保留，加在后面', distinguishCancelAndClose: true, type: 'info' },
      )
    } catch (action) {
      if (action !== 'cancel') return
      keep = rows.value.filter((r) => r.caseId)
    }
  }

  saveCond()
  generating.value = true
  genStopped.value = false
  gen.done = 0
  gen.total = form.count
  pickedKeys.value = new Set()
  rows.value.splice(0, rows.value.length, ...keep)
  condCollapsed.value = true
  await nextTick()
  listCardRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  let failsInARow = 0
  try {
    while (gen.done < gen.total && !genStopped.value && failsInARow < 3) {
      const row = await buildRow()
      failsInARow = row.status === 'fail' ? failsInARow + 1 : 0
      rows.value.push(row)
      gen.done++
      list.touch(GEN_SAVE_MS)
    }
  } finally {
    generating.value = false
    await list.flush()
  }
  const failed = unsent.value.filter((r) => r.status === 'fail').length
  if (failsInARow >= 3) ElMessage.error(`连续 ${failsInARow} 单没生成出来，先停了：${rows.value[rows.value.length - 1].message}`)
  else if (failed) ElMessage.warning(`生成了 ${gen.done} 单，其中 ${failed} 单没成功，可以逐单「重新生成」`)
  else ElMessage.success(`已生成 ${gen.done} 单，核对后点「提交」`)
}

async function regenerate(row: OrderRow) {
  if (!(await condReady())) return
  generating.value = true
  gen.done = 0
  gen.total = 1
  try {
    const next = await buildRow()
    const at = rows.value.findIndex((r) => r.key === row.key)
    if (at >= 0) rows.value.splice(at, 1, { ...next, key: row.key })
    gen.done = 1
    list.touch()
  } finally {
    generating.value = false
  }
}

// 改了条件：还没提交的单跟着改（项目、来源、备注……）；地址和目的地要重新生成才会变
watch(() => JSON.stringify(condOf()), () => {
  if (!ready.value || !unsent.value.length || busy.value) return
  for (const r of unsent.value) r.cond = condOf()
  list.touch()
})

// ── 提交 ─────────────────────────────────────────────────────────

const hiddenJob = ref<string | null>()

async function submit() {
  const targetRows = sendable.value
  if (targetRows.some((r) => !r.cond?.caseFromOrgId)) {
    condCollapsed.value = false
    ElMessage.warning('请先填「来源机构ID」')
    return
  }
  try {
    await ElMessageBox.confirm(
      `按「${condText(targetRows[0].cond!)}」在平台上建 ${targetRows.length} 张订单。平台上的订单删不掉，建错了只能取消。`,
      `提交 ${targetRows.length} 单`,
      { confirmButtonText: `提交 ${targetRows.length} 单`, cancelButtonText: '再看看', type: 'warning' },
    )
  } catch {
    return
  }
  sendStarting.value = true
  const bodies: Record<string, CreateOrderRequest> = {}
  for (const r of targetRows) bodies[r.key] = bodyOf(r)
  await run(() => list.send(bodies, form.sendIntervalMs ?? 800))
  sendStarting.value = false
}

function onSent(j: SendJob) {
  const left = j.total - j.done
  const text = `提交完成：建成 ${j.ok} 单${j.fail ? `，失败 ${j.fail} 单` : ''}${left > 0 ? `，没提交 ${left} 单` : ''}`
  if (j.fail || left > 0) ElMessage.warning(text)
  else ElMessage.success(text)
}

async function copyIds() {
  try {
    await navigator.clipboard.writeText(createdIds.value.join('\n'))
    ElMessage.success(`已复制 ${createdIds.value.length} 个订单号`)
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

async function remove(which: OrderRow[]) {
  const created = which.filter((r) => r.caseId).length
  if (created) {
    try {
      await ElMessageBox.confirm(
        `${created} 张已建成的订单会从这个列表里移走，之后要按订单号才能再加回来。平台上的订单和正在跑的${isPre.value ? '接单' : '模拟'}不受影响。`,
        '从列表移走', { confirmButtonText: '移走', cancelButtonText: '取消', type: 'warning' },
      )
    } catch {
      return
    }
  }
  const gone = new Set(which.map((r) => r.key))
  rows.value.splice(0, rows.value.length, ...rows.value.filter((r) => !gone.has(r.key)))
  list.touch()
}

function clean(what: 'done' | 'unsent' | 'all') {
  void remove(what === 'done' ? finishedRows.value : what === 'unsent' ? unsent.value : [...rows.value])
}

// ── 添加已有订单 ──────────────────────────────────────────────────

const importIds = ref('')

function rowFromOrder(d: OrderDetail, caseId: string): OrderRow {
  const hasOrigin = !!d.rescueLon && !!d.rescueLat
  return {
    ...emptyRow(),
    imported: true,
    status: 'ok',
    caseId: String(d.caseId || caseId),
    message: `${d.caseStatusName ?? ''}${hasOrigin ? '' : '（没有救援坐标，不能模拟）'}`,
    cond: { caseFromOrgId: d.caseFromOrgId, rescueType: d.rescueType, rescueCategory: d.rescueCategory ?? 0 },
    vehNo: d.vehNo ?? '',
    userName: d.userName ?? '',
    userPhone: d.userPhone ?? '',
    rescueAddress: d.rescueAddress ?? '',
    rescueLon: d.rescueLon ?? '',
    rescueLat: d.rescueLat ?? '',
    expdestAddress: d.destAddress ?? '',
    expdestLon: d.destLon ?? '',
    expdestLat: d.destLat ?? '',
  }
}

async function importOrders() {
  const ids = [...new Set(importIds.value.split(/[\s,，;；、]+/).filter(Boolean))]
  if (!ids.length) {
    ElMessage.warning('请输入订单号')
    return
  }
  importing.value = true
  let added = 0
  let skipped = 0
  const failed: string[] = []
  try {
    for (const caseId of ids) {
      if (createdIds.value.includes(caseId)) {
        skipped++
        continue
      }
      try {
        rows.value.push(rowFromOrder(await taskApi.queryOrder(caseId), caseId))
        added++
      } catch {
        failed.push(caseId)
      }
    }
  } finally {
    importing.value = false
  }
  if (added) list.touch()
  importIds.value = failed.join(',')
  const text = `添加了 ${added} 单${skipped ? `，${skipped} 单已经在列表里` : ''}${failed.length ? `，${failed.length} 单没查到：${failed.join('、')}` : ''}`
  if (failed.length) ElMessage.warning(text)
  else ElMessage.success(text)
}

// ── 批量模拟 ──────────────────────────────────────────────────────

const simOpen = ref(false)
const simStarting = ref(false)
/** 现在不能开始模拟 / 预派单的原因 */
const nextBlock = computed(() => {
  if (isPre.value) return list.accepting.value ? '上一次接单还没做完' : ''
  return list.simulating.value ? '上一批还在跑，跑完才能再开始' : otherBatch.value ? '有别的批量模拟在跑' : ''
})

async function simulate(body: SimulateRequest) {
  simStarting.value = true
  await run(async () => {
    await list.simulate(body)
    simOpen.value = false
    pickedKeys.value = new Set()
  })
  simStarting.value = false
}

async function stopSim() {
  try {
    await ElMessageBox.confirm('排队的单不再启动，已经启动的会照常跑完。确定停止？', '停止批量模拟', {
      type: 'warning', confirmButtonText: '停止批量', cancelButtonText: '再想想',
    })
  } catch {
    return
  }
  try {
    await list.stopSimulating()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

function onSimulated(b: SimBatch) {
  const text = `批量模拟${b.state === 'stopped' ? '已停止' : '跑完了'}：${countText(b.counts)}`
  if (b.counts.failed) ElMessage.warning(text)
  else ElMessage.success(text)
}

// ── 预派单 ────────────────────────────────────────────────────────

const preOpen = ref(false)
const preStarting = ref(false)
const preOrders = ref<Array<{ caseId: string; vehNo: string }>>([])
const hiddenAccept = ref<string | null>()

function openPreDispatch() {
  preOrders.value = targets.value.map((r) => ({ caseId: r.caseId, vehNo: r.vehNo }))
  preOpen.value = true
}

async function acceptOrders(entries: PreEntry[], intervalMs: number) {
  preStarting.value = true
  await run(async () => {
    await list.accept(entries, intervalMs)
    preOpen.value = false
    pickedKeys.value = new Set()
  })
  preStarting.value = false
}

function onAccepted(j: SendJob) {
  const left = j.total - j.done
  const text = `接单完成：接上 ${j.ok} 条${j.fail ? `，没接上 ${j.fail} 条` : ''}${left > 0 ? `，没提交 ${left} 条` : ''}`
  if (j.fail || left > 0) ElMessage.warning(text)
  else ElMessage.success(text)
}

// ── 打开页面 ──────────────────────────────────────────────────────

onMounted(async () => {
  loadCond()
  // 列表里有没提交的单：条件以单上记的为准（可能是在别的设备上生成的）
  const stop = watch(list.loaded, async (yes) => {
    if (!yes) return
    const cond = unsent.value[0]?.cond
    if (cond) Object.assign(form, cond)
    if (rows.value.length) condCollapsed.value = true
    await nextTick()
    ready.value = true
    stop()
  }, { immediate: false })
})
</script>

<style scoped>
.mo { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.mo-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.mo-note { font-size: 13px; color: var(--rc-text-2); }
.mo-sub { font-size: 12px; color: var(--rc-text-2); }

.mo-cond { padding: 16px 20px; }
.mo-cond-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }
.mo-gen { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.mo-gen-bar { flex: 1; min-width: 160px; }

.mo-list-card { overflow: hidden; flex: none; }
.mo-list-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; padding: 14px 18px 0; }
.mo-import { margin-left: auto; width: min(360px, 100%); }
.mo-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding: 12px 18px 14px; }
.mo-actions .el-button { margin: 0; }

.mo-bar {
  display: flex; flex-direction: column; gap: 6px; padding: 10px 18px; font-size: 13px; line-height: 1.6;
  color: var(--rc-text-2); background: var(--rc-primary-soft); border-top: 1px solid var(--rc-border);
}
.mo-bar b { color: var(--rc-text); font-weight: 700; }
.mo-bar-main { display: flex; align-items: center; gap: 4px 12px; flex-wrap: wrap; }
.mo-bar-stop { margin-left: auto; }
.mo-bar--warn, .mo-bar--error { flex-direction: row; align-items: center; flex-wrap: wrap; }
.mo-bar--warn { color: var(--rc-text); background: var(--rc-warning-soft); }
.mo-bar--error { color: var(--rc-danger); background: var(--rc-danger-soft); }

.mo-ops { display: flex; gap: 10px; white-space: nowrap; }
.mo-ops .el-button { margin: 0; }
.mo-km { margin-left: 6px; white-space: nowrap; font-weight: 600; color: var(--rc-text); }
.mo-cell-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.mo-case { font-size: 13px; color: var(--rc-text); word-break: break-all; }
.mo-msg { font-size: 12px; line-height: 1.5; color: var(--rc-text-2); }
.mo-msg--error { color: var(--rc-danger); }
.mo-empty { margin: 24px 12px; text-align: center; font-size: 14px; line-height: 1.7; color: var(--rc-text-2); }

.mo-cards { display: flex; flex-direction: column; gap: 10px; padding: 12px; border-top: 1px solid var(--rc-border); }
.mo-pick-all { display: flex; align-items: center; gap: 8px; font-size: 13px; color: var(--rc-text-2); }
.mo-item { display: flex; flex-direction: column; gap: 6px; padding: 12px; background: var(--rc-surface-2); border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); }
.mo-item-head { display: flex; align-items: center; gap: 8px; }
.mo-item-head .rc-badge { margin-left: auto; }
.mo-item-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 4px 12px; margin: 4px 0 0; }
.mo-item-grid > div { display: flex; gap: 8px; }
.mo-item-wide { grid-column: 1 / -1; }
.mo-item-grid dt { flex: none; min-width: 48px; font-size: 12px; line-height: 21px; color: var(--rc-text-3); }
.mo-item-grid dd { margin: 0; font-size: 14px; color: var(--rc-text); word-break: break-word; }
.mo-item-ops { display: flex; justify-content: flex-end; gap: 8px; margin-top: 4px; }
.mo-item-ops .el-button { margin: 0; }

@media (max-width: 768px) {
  .mo { height: auto; overflow: visible; }
  .mo-cond { padding: 14px; }
  .mo-cond-head .rc-sub { display: none; }
  .mo-list-head, .mo-actions, .mo-bar { padding-left: 14px; padding-right: 14px; }
}
</style>
