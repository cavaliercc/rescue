<template>
  <div class="db">
    <!-- ── 金字塔塔尖：1 秒全局健康结论条 ───────────────────────────── -->
    <section class="rc-card db-apex" :class="`db-apex--${verdict.tone}`">
      <div class="db-apex-main">
        <div class="db-apex-title-row">
          <span class="db-verdict-icon" aria-hidden="true">
            <el-icon v-if="verdict.tone === 'ok'" :size="18"><CircleCheckFilled /></el-icon>
            <el-icon v-else-if="verdict.tone === 'warn'" :size="18"><WarningFilled /></el-icon>
            <el-icon v-else :size="18"><CircleCloseFilled /></el-icon>
          </span>
          <div>
            <div class="rc-eyebrow">RESCUE OPERATIONS · 实时指挥结论</div>
            <h1 class="db-apex-headline">{{ verdict.headline }}</h1>
          </div>
        </div>
        <p class="db-apex-sub">{{ verdict.detail }}</p>
      </div>

      <div class="db-apex-signals">
        <button type="button" class="db-sig" :class="`is-${pingTone}`" @click="refreshPing" :disabled="pinging">
          <span class="db-sig-shape" aria-hidden="true"></span>
          <span class="db-sig-lbl">SOS 平台</span>
          <span class="db-sig-val rc-mono">{{ pingText }}</span>
        </button>
        <div class="db-sig" :class="`is-${tokenTone}`">
          <span class="db-sig-shape" aria-hidden="true"></span>
          <span class="db-sig-lbl">外部令牌</span>
          <span class="db-sig-val">{{ tokenText }}</span>
        </div>
        <div class="db-sig is-neutral">
          <span class="db-sig-lbl">系统时钟</span>
          <span class="db-sig-val rc-mono">{{ clock }}</span>
        </div>
        <el-button size="small" :loading="refreshing" @click="refreshAll">
          <el-icon class="mr-1"><Refresh /></el-icon>刷新全景
        </el-button>
      </div>
    </section>

    <!-- ── 金字塔塔身：4 个真实核心 KPI（点击直达） ──────────────────── -->
    <section class="db-kpis rc-stagger">
      <button
        v-for="kpi in kpis"
        :key="kpi.key"
        type="button"
        class="rc-card db-kpi"
        :class="[`db-kpi--${kpi.tone}`, { 'is-alert': kpi.alert }]"
        @click="go(kpi.path)"
      >
        <div class="db-kpi-top">
          <span class="db-kpi-label">{{ kpi.label }}</span>
          <span class="db-kpi-icon">
            <el-icon :size="18"><component :is="kpi.icon" /></el-icon>
          </span>
        </div>
        <div class="db-kpi-mid">
          <span class="rc-metric">{{ kpi.value }}</span>
          <span class="db-kpi-unit">{{ kpi.unit }}</span>
        </div>
        <div class="db-kpi-foot">
          <span>{{ kpi.hint }}</span>
          <el-icon class="db-kpi-arrow"><ArrowRight /></el-icon>
        </div>
      </button>
    </section>

    <!-- ── 塔身中段（F 型左主右辅）：实时任务速览 + 车辆临期预警 ─────── -->
    <section class="db-mid">
      <!-- 左：活动与异常任务速览 -->
      <div class="rc-card db-panel">
        <div class="rc-section-head">
          <div class="rc-panel-title">
            实时任务脉搏
            <span class="rc-sub">异常任务自动置顶，点击进入大盘管控</span>
          </div>
          <div class="db-panel-ops">
            <el-button size="small" type="primary" plain @click="go('/task')">进入任务大盘 →</el-button>
          </div>
        </div>

        <div v-if="topTasks.length === 0" class="db-empty">
          <el-icon :size="26" class="db-empty-ico"><LocationInformation /></el-icon>
          <div class="db-empty-title">当前无活动模拟任务</div>
          <div class="db-empty-desc">可直接发起单任务轨迹模拟，或在多订单页批量建单并轮转派发。</div>
          <div class="db-empty-btns">
            <el-button size="small" type="primary" @click="go('/task-single')">单任务模拟</el-button>
            <el-button size="small" @click="go('/order-multi')">多订单发起</el-button>
            <el-button size="small" @click="go('/task-h5')">H5 模拟</el-button>
          </div>
        </div>

        <div v-else class="db-task-list">
          <button
            v-for="t in topTasks"
            :key="t.taskId"
            type="button"
            class="db-task-row"
            :class="{ 'is-anom': isTaskAnomalous(t) }"
            @click="go('/task')"
          >
            <div class="db-task-left">
              <span class="db-chan-chip" :class="t.channel === 'H5' ? 'is-h5' : 'is-app'">
                {{ t.channel === 'H5' ? 'H5' : t.channel === 'KEFU' ? '客服' : 'APP' }}
              </span>
              <span class="db-task-case rc-mono">{{ t.caseId }}</span>
              <span v-if="isTaskAnomalous(t)" class="rc-badge rc-badge--danger">异常</span>
              <span v-else-if="t.state === 'running'" class="rc-badge rc-badge--running">运行中</span>
              <span v-else-if="t.state === 'paused'" class="rc-badge rc-badge--paused">已暂停</span>
              <span v-else class="rc-badge rc-badge--info">已完成</span>
            </div>
            <div class="db-task-mid">
              <div class="db-mini-track">
                <div class="db-mini-fill" :style="{ width: `${t.progress || 0}%` }"></div>
              </div>
              <span class="rc-mono db-task-pct">{{ t.progress || 0 }}%</span>
            </div>
            <div class="db-task-steps" v-if="t.autoTechnicianFlow">
              <span class="db-dot" :class="{ on: t.signed }" title="签收">签</span>
              <span class="db-dot" :class="{ on: t.arrived }" title="到达">到</span>
              <span class="db-dot" :class="{ on: t.started }" title="开始">始</span>
              <span class="db-dot" :class="{ on: t.completed }" title="完成">完</span>
            </div>
          </button>
        </div>
      </div>

      <!-- 右：车辆临期与审批提醒 -->
      <div class="rc-card db-panel">
        <div class="rc-section-head">
          <div class="rc-panel-title">
            车辆临期与审批
            <span class="rc-sub">30 天内到期及待审</span>
          </div>
          <el-button link type="primary" size="small" @click="go('/vehicle-supplier')">车辆管理 →</el-button>
        </div>

        <div class="db-rem-grid">
          <button
            v-for="r in vehicleReminders"
            :key="r.title"
            type="button"
            class="db-rem"
            :class="[r.value > 0 ? `is-${r.tone}` : 'is-zero']"
            @click="go(r.path)"
          >
            <div class="db-rem-info">
              <div class="db-rem-title">{{ r.title }}</div>
              <div class="db-rem-desc">{{ r.desc }}</div>
            </div>
            <div class="db-rem-num">
              <span class="rc-mono">{{ r.value }}</span>
              <small>辆</small>
            </div>
          </button>
        </div>
      </div>
    </section>

    <!-- ── 金字塔塔基：高频工作流快捷操作台 ─────────────────────────── -->
    <section class="rc-card db-panel">
      <div class="rc-section-head">
        <div class="rc-panel-title">
          高频工作流入口
          <span class="rc-sub">按日常演练与测试路径编排</span>
        </div>
      </div>
      <div class="db-quick-grid">
        <button
          v-for="q in quickLinks"
          :key="q.path"
          type="button"
          class="db-quick"
          @click="go(q.path)"
        >
          <span class="db-quick-ico" :style="{ '--q-color': q.color }">
            <el-icon :size="20"><component :is="q.icon" /></el-icon>
          </span>
          <div class="db-quick-body">
            <div class="db-quick-title">{{ q.title }}</div>
            <div class="db-quick-desc">{{ q.desc }}</div>
          </div>
        </button>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { taskApi } from '@/api/task'
import { reportApi } from '@/api/report'
import { useVehicleStore } from '@/stores/vehicle'
import { useExternalTokenStore } from '@/stores/externalToken'
import type { TaskStatus } from '@/types/task'

const router = useRouter()
const go = (path: string) => router.push(path)

const vehicleStore = useVehicleStore()
const tokenStore = useExternalTokenStore()

const tasks = ref<TaskStatus[]>([])
const pendingCs = ref(0)
const refreshing = ref(false)
const pinging = ref(false)
const pingInfo = ref<{ status: string; elapsedMs?: number } | null>(null)

function isTaskAnomalous(t: TaskStatus): boolean {
  const stalledComplete = t.autoTechnicianFlow && (t.progress ?? 0) >= 100 && !t.completed
  const reportErr = t.reportedCount > 0 && t.lastReportSuccess === false
  return stalledComplete || reportErr || t.state === 'stopped'
}

const runningTasks = computed(() => tasks.value.filter((t) => t.state === 'running'))
const anomalousTasks = computed(() => tasks.value.filter((t) => isTaskAnomalous(t)))

const topTasks = computed(() => {
  return [...tasks.value]
    .sort((a, b) => {
      const score = (t: TaskStatus) =>
        isTaskAnomalous(t) ? 0 : t.state === 'running' ? 1 : t.state === 'paused' ? 2 : 3
      return score(a) - score(b)
    })
    .slice(0, 5)
})

const pingTone = computed<'ok' | 'warn' | 'danger' | 'neutral'>(() => {
  if (!pingInfo.value) return 'neutral'
  if (pingInfo.value.status === 'reachable') return 'ok'
  return 'danger'
})
const pingText = computed(() => {
  if (pinging.value) return '探测中…'
  if (!pingInfo.value) return '待检测'
  if (pingInfo.value.status === 'reachable') return `连通 ${pingInfo.value.elapsedMs ?? 0}ms`
  if (pingInfo.value.status === 'connect_timeout') return '连接超时'
  return '不可达'
})

const tokenTone = computed<'ok' | 'warn' | 'danger' | 'neutral'>(() => {
  const ind = tokenStore.indicator
  if (ind === 'bad') return 'danger'
  if (ind === 'ok') return 'ok'
  if (ind === 'manual') return 'warn'
  return 'ok'
})
const tokenText = computed(() => {
  const map = { auto: '自动登录', manual: '手动待验', ok: '手动有效', bad: '已被拒绝' } as const
  return map[tokenStore.indicator]
})

const verdict = computed(() => {
  const issues: string[] = []
  if (pingInfo.value && pingInfo.value.status !== 'reachable') issues.push('外部 SOS 平台网络不可达')
  if (tokenStore.indicator === 'bad') issues.push('手动坐席令牌已被平台拒绝')
  if (anomalousTasks.value.length > 0) issues.push(`${anomalousTasks.value.length} 个模拟任务存在异常/卡滞`)
  if (pendingCs.value > 0) issues.push(`${pendingCs.value} 条报备待客服介入`)

  if (issues.length === 0) {
    return {
      tone: 'ok' as const,
      headline: runningTasks.value.length > 0
        ? `系统运行平稳 · 当前 ${runningTasks.value.length} 个任务在途`
        : '系统就绪 · 各通道与外部依赖正常',
      detail: '所有已检测链路无阻断异常，可直接发起订单、运行轨迹模拟或执行报备验证。',
    }
  }
  const severe = (pingInfo.value && pingInfo.value.status !== 'reachable')
    || tokenStore.indicator === 'bad'
    || anomalousTasks.value.length > 0
  return {
    tone: severe ? ('danger' as const) : ('warn' as const),
    headline: `检测到 ${issues.length} 项待关注状态`,
    detail: issues.join('；') + '。',
  }
})

const vehicleAlertTotal = computed(
  () =>
    (vehicleStore.reminders.inspectionSoon || 0)
    + (vehicleStore.reminders.policySoon || 0)
    + (vehicleStore.reminders.notUpdated || 0),
)

const kpis = computed(() => [
  {
    key: 'tasks',
    label: '在途 / 活动任务',
    value: runningTasks.value.length,
    unit: `/ ${tasks.value.length} 总计`,
    hint: anomalousTasks.value.length > 0 ? `${anomalousTasks.value.length} 个任务需排查异常` : '进入任务监控大盘',
    icon: 'DataBoard',
    tone: anomalousTasks.value.length > 0 ? 'danger' : 'primary',
    alert: anomalousTasks.value.length > 0,
    path: '/task',
  },
  {
    key: 'cs',
    label: '待客服处理报备',
    value: pendingCs.value,
    unit: '条',
    hint: pendingCs.value > 0 ? '点击前往模拟记录处理' : '暂无积压报备异常',
    icon: 'ChatDotSquare',
    tone: pendingCs.value > 0 ? 'warning' : 'success',
    alert: pendingCs.value > 0,
    path: '/report-scene',
  },
  {
    key: 'vehWarn',
    label: '车辆临期 / 未更新',
    value: vehicleAlertTotal.value,
    unit: '辆',
    hint: '年检、保单 30 天临期与缺资料',
    icon: 'Van',
    tone: vehicleAlertTotal.value > 0 ? 'warning' : 'info',
    alert: false,
    path: '/vehicle-supplier',
  },
  {
    key: 'vehApprove',
    label: '待平台审批车辆',
    value: vehicleStore.reminders.pendingAll || 0,
    unit: '辆',
    hint: '供应商已提交等待审核',
    icon: 'Stamp',
    tone: (vehicleStore.reminders.pendingAll || 0) > 0 ? 'info' : 'success',
    alert: false,
    path: '/vehicle-platform?tab=pending',
  },
])

const vehicleReminders = computed(() => [
  {
    title: '年检临期（1个月）',
    desc: '更新年检有效期及附件',
    value: vehicleStore.reminders.inspectionSoon,
    path: '/vehicle-supplier?soon=inspection',
    tone: 'warning',
  },
  {
    title: '保单临期（1个月）',
    desc: '更新交强/商业/货物险保单',
    value: vehicleStore.reminders.policySoon,
    path: '/vehicle-supplier?soon=policy',
    tone: 'warning',
  },
  {
    title: '车辆信息未更新',
    desc: '补充基础资料、证照及附件',
    value: vehicleStore.reminders.notUpdated,
    path: '/vehicle-supplier?tab=not_updated',
    tone: 'danger',
  },
  {
    title: '待审批车辆',
    desc: '平台侧核验与审批通过',
    value: vehicleStore.reminders.pendingAll,
    path: '/vehicle-platform?tab=pending',
    tone: 'info',
  },
])

const quickLinks = [
  { title: '多订单发起', desc: '按地市撒点批量建单与轮转模拟', path: '/order-multi', icon: 'CopyDocument', color: '#3b82f6' },
  { title: '单任务模拟', desc: 'App 通道轨迹上报与技师全流程', path: '/task-single', icon: 'LocationInformation', color: '#10b981' },
  { title: 'H5 模拟', desc: '派线下与短信验证码技师履约', path: '/task-h5', icon: 'Cellphone', color: '#06b6d4' },
  { title: '多任务预派单', desc: '批量供应商预派单抢单接单', path: '/order-predispatch', icon: 'Share', color: '#8b5cf6' },
  { title: '报备场景配置', desc: '平台配置树、规则体检与模拟记录', path: '/report-scene', icon: 'Setting', color: '#f59e0b' },
  { title: '报备用例批量', desc: '导入 Excel 批量跑测与归因分析', path: '/report-batch', icon: 'UploadFilled', color: '#ec4899' },
  { title: '订单查询', desc: '按条件查询工单状态与详情', path: '/order-query', icon: 'Search', color: '#0ea5e9' },
  { title: '一体化事故单', desc: '理赔侧事故单报文组装与发起', path: '/order-claim', icon: 'Warning', color: '#ef4444' },
]

async function refreshPing() {
  pinging.value = true
  try {
    pingInfo.value = await taskApi.pingExternal()
  } catch {
    pingInfo.value = { status: 'unreachable' }
  } finally {
    pinging.value = false
  }
}

async function refreshAll() {
  refreshing.value = true
  try {
    await Promise.allSettled([
      taskApi.getAllStatus().then((list) => { tasks.value = list || [] }),
      reportApi.records({ status: 'cs_pending', page: 1, limit: 1 }).then((r) => { pendingCs.value = r?.total ?? 0 }),
      vehicleStore.loadReminders(),
      tokenStore.load(),
      refreshPing(),
    ])
  } finally {
    refreshing.value = false
  }
}

const clock = ref('')
let clockTimer: number | null = null
let pollTimer: number | null = null
function tick() {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  clock.value = `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

onMounted(() => {
  tick()
  clockTimer = window.setInterval(tick, 1000)
  refreshAll()
  pollTimer = window.setInterval(() => {
    taskApi.getAllStatus().then((list) => { tasks.value = list || [] }).catch(() => {})
  }, 15_000)
})
onUnmounted(() => {
  if (clockTimer) window.clearInterval(clockTimer)
  if (pollTimer) window.clearInterval(pollTimer)
})
</script>

<style scoped>
.db {
  display: flex;
  flex-direction: column;
  gap: 16px;
  max-width: 1440px;
  margin: 0 auto;
}

/* ── 金字塔塔尖 ─────────────────────────────────────── */
.db-apex {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 20px;
  flex-wrap: wrap;
  border-left: 4px solid var(--rc-success);
}
.db-apex--warn { border-left-color: var(--rc-warning); }
.db-apex--danger {
  border-left-color: var(--rc-danger);
  border-color: color-mix(in srgb, var(--rc-danger) 35%, var(--rc-border));
}
.db-apex-main { min-width: 240px; flex: 1; }
.db-apex-title-row { display: flex; align-items: center; gap: 12px; }
.db-verdict-icon {
  width: 36px; height: 36px; border-radius: 10px; flex: none;
  display: grid; place-items: center;
  background: var(--rc-success-soft); color: var(--rc-success);
}
.db-apex--warn .db-verdict-icon { background: var(--rc-warning-soft); color: var(--rc-warning); }
.db-apex--danger .db-verdict-icon { background: var(--rc-danger-soft); color: var(--rc-danger); }
.db-apex-headline { font-size: 18px; font-weight: 800; color: var(--rc-text); margin: 2px 0 0; line-height: 1.25; }
.db-apex-sub { font-size: 12px; color: var(--rc-text-2); margin: 6px 0 0 48px; }

.db-apex-signals { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.db-sig {
  display: inline-flex; align-items: center; gap: 7px;
  padding: 6px 11px; border-radius: 10px;
  border: 1px solid var(--rc-border); background: var(--rc-surface-2);
  font-size: 12px; color: var(--rc-text-2);
}
button.db-sig { cursor: pointer; transition: border-color 0.2s, transform 0.15s; }
button.db-sig:hover { border-color: var(--rc-primary); }
.db-sig-shape { width: 7px; height: 7px; border-radius: 50%; background: var(--rc-text-3); }
.db-sig.is-ok .db-sig-shape { background: var(--rc-success); box-shadow: 0 0 8px var(--rc-success); }
.db-sig.is-warn .db-sig-shape { background: var(--rc-warning); border-radius: 2px; }
.db-sig.is-danger { border-color: color-mix(in srgb, var(--rc-danger) 45%, var(--rc-border)); background: var(--rc-danger-soft); }
.db-sig.is-danger .db-sig-shape { background: var(--rc-danger); transform: rotate(45deg); border-radius: 1px; }
.db-sig-lbl { color: var(--rc-text-3); font-size: 12px; }
.db-sig-val { font-weight: 700; color: var(--rc-text); }
.db-sig.is-danger .db-sig-val { color: var(--rc-danger); }

/* ── 金字塔塔身 KPI ─────────────────────────────────── */
.db-kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}
.db-kpi {
  text-align: left;
  padding: 16px 18px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 10px;
  position: relative;
  overflow: hidden;
}
.db-kpi:hover {
  transform: translateY(-2px);
  border-color: color-mix(in srgb, var(--rc-primary) 45%, var(--rc-border));
}
.db-kpi.is-alert {
  border-color: color-mix(in srgb, var(--rc-danger) 45%, var(--rc-border));
}
.db-kpi-top { display: flex; align-items: center; justify-content: space-between; }
.db-kpi-label { font-size: 12px; font-weight: 600; color: var(--rc-text-2); }
.db-kpi-icon {
  width: 34px; height: 34px; border-radius: 10px;
  display: grid; place-items: center;
  background: var(--rc-primary-soft); color: var(--rc-primary);
}
.db-kpi--success .db-kpi-icon { background: var(--rc-success-soft); color: var(--rc-success); }
.db-kpi--warning .db-kpi-icon { background: var(--rc-warning-soft); color: var(--rc-warning); }
.db-kpi--danger .db-kpi-icon { background: var(--rc-danger-soft); color: var(--rc-danger); }
.db-kpi--info .db-kpi-icon { background: var(--rc-cyan-soft); color: var(--rc-cyan); }
.db-kpi-mid { display: flex; align-items: baseline; gap: 6px; }
.db-kpi-unit { font-size: 12px; color: var(--rc-text-3); }
.db-kpi-foot {
  display: flex; align-items: center; justify-content: space-between;
  font-size: 12px; color: var(--rc-text-3);
  padding-top: 8px; border-top: 1px dashed var(--rc-border);
}
.db-kpi-arrow { transition: transform 0.2s var(--rc-ease); }
.db-kpi:hover .db-kpi-arrow { transform: translateX(3px); color: var(--rc-primary); }

/* ── 中段两栏 ───────────────────────────────────────── */
.db-mid {
  display: grid;
  grid-template-columns: 1.35fr 1fr;
  gap: 16px;
}
.db-panel { padding: 16px 18px; }
.db-panel-ops { display: flex; gap: 8px; }

.db-empty {
  display: flex; flex-direction: column; align-items: center; text-align: center;
  padding: 28px 16px; gap: 8px;
}
.db-empty-ico { color: var(--rc-primary); opacity: 0.8; }
.db-empty-title { font-size: 14px; font-weight: 700; color: var(--rc-text); }
.db-empty-desc { font-size: 12px; color: var(--rc-text-3); max-width: 380px; }
.db-empty-btns { display: flex; gap: 8px; flex-wrap: wrap; margin-top: 6px; }

.db-task-list { display: flex; flex-direction: column; gap: 8px; }
.db-task-row {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 10px 12px; border-radius: 10px;
  border: 1px solid var(--rc-border); background: var(--rc-surface-2);
  cursor: pointer; text-align: left; width: 100%;
  transition: border-color 0.18s, background 0.18s;
}
.db-task-row:hover { border-color: var(--rc-primary); }
.db-task-row.is-anom {
  border-style: dashed;
  border-color: color-mix(in srgb, var(--rc-danger) 55%, var(--rc-border));
  background: var(--rc-danger-soft);
}
.db-task-left { display: flex; align-items: center; gap: 8px; min-width: 0; }
.db-chan-chip {
  font-size: 12px; font-weight: 700; padding: 1px 6px; border-radius: 5px;
  font-family: var(--rc-mono);
}
.db-chan-chip.is-app { background: var(--rc-primary-soft); color: var(--rc-primary); }
.db-chan-chip.is-h5 { background: var(--rc-cyan-soft); color: var(--rc-cyan); }
.db-task-case { font-size: 13px; font-weight: 700; color: var(--rc-text); }
.db-task-mid { display: flex; align-items: center; gap: 8px; flex: 1; max-width: 170px; }
.db-mini-track { flex: 1; height: 6px; border-radius: 999px; background: var(--rc-surface-3); overflow: hidden; }
.db-mini-fill { height: 100%; border-radius: 999px; background: linear-gradient(90deg, var(--rc-primary), var(--rc-cyan)); }
.db-task-pct { font-size: 12px; color: var(--rc-text-2); width: 34px; text-align: right; }
.db-task-steps { display: flex; gap: 4px; }
.db-dot {
  font-size: 12px; padding: 1px 5px; border-radius: 4px;
  background: var(--rc-surface-3); color: var(--rc-text-3);
  border: 1px solid var(--rc-border);
}
.db-dot.on { background: var(--rc-success-soft); color: var(--rc-success); border-color: color-mix(in srgb, var(--rc-success) 35%, transparent); }

/* ── 车辆临期卡 ─────────────────────────────────────── */
.db-rem-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.db-rem {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  padding: 12px 14px; border-radius: 12px; text-align: left; cursor: pointer;
  border: 1px solid var(--rc-border); background: var(--rc-surface-2);
  transition: transform 0.18s var(--rc-ease), border-color 0.18s;
}
.db-rem:hover { transform: translateY(-1px); border-color: var(--rc-primary); }
.db-rem.is-warning { background: var(--rc-warning-soft); border-color: color-mix(in srgb, var(--rc-warning) 35%, var(--rc-border)); }
.db-rem.is-danger { background: var(--rc-danger-soft); border-color: color-mix(in srgb, var(--rc-danger) 35%, var(--rc-border)); }
.db-rem.is-info { background: var(--rc-primary-soft); border-color: color-mix(in srgb, var(--rc-primary) 35%, var(--rc-border)); }
.db-rem-info { min-width: 0; }
.db-rem-title { font-size: 13px; font-weight: 700; color: var(--rc-text); }
.db-rem-desc { font-size: 12px; color: var(--rc-text-2); margin-top: 2px; text-wrap: balance; }
.db-rem-num { display: flex; align-items: baseline; gap: 2px; flex: none; font-size: 22px; font-weight: 800; color: var(--rc-text); }
.db-rem.is-warning .db-rem-num { color: var(--rc-warning); }
.db-rem.is-danger .db-rem-num { color: var(--rc-danger); }
.db-rem.is-info .db-rem-num { color: var(--rc-primary); }
.db-rem.is-zero .db-rem-num { color: var(--rc-text-3); }
.db-rem-num small { font-size: 12px; font-weight: 500; color: var(--rc-text-3); }

/* ── 快捷入口 ───────────────────────────────────────── */
.db-quick-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}
.db-quick {
  display: flex; align-items: flex-start; gap: 12px;
  padding: 13px 14px; border-radius: 12px; text-align: left; cursor: pointer;
  border: 1px solid var(--rc-border); background: var(--rc-surface-2);
  transition: transform 0.18s var(--rc-ease), border-color 0.18s, box-shadow 0.18s;
}
.db-quick:hover {
  transform: translateY(-2px);
  border-color: color-mix(in srgb, var(--rc-primary) 45%, var(--rc-border));
  box-shadow: var(--rc-shadow);
}
.db-quick-ico {
  width: 38px; height: 38px; border-radius: 10px; flex: none;
  display: grid; place-items: center;
  color: var(--q-color);
  background: color-mix(in srgb, var(--q-color) 14%, transparent);
}
.db-quick-body { min-width: 0; }
.db-quick-title { font-size: 13px; font-weight: 700; color: var(--rc-text); }
.db-quick-desc { font-size: 12px; color: var(--rc-text-3); margin-top: 3px; line-height: 1.45; }

@media (max-width: 1100px) {
  .db-kpis { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .db-mid { grid-template-columns: 1fr; }
  .db-quick-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 640px) {
  .db-kpis, .db-quick-grid { gap: 10px; }
  .db-quick { align-items: center; gap: 10px; padding: 10px; }
  .db-quick-desc { display: none; }
  .db-apex-sub { margin-left: 0; }
  .db-task-row { flex-wrap: wrap; }
}
</style>
