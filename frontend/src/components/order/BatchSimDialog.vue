<template>
  <el-dialog
    :model-value="modelValue" title="批量模拟" width="min(700px, 94vw)" append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p class="bs-est">
      <b>{{ rows.length }}</b> 单，<template v-if="picked.length">
        {{ estimate.queues }} 位技师{{ estimate.queues > 1 ? '同时跑' : '来跑' }}<template v-if="estimate.each > 1">、每人最多排 {{ estimate.each }} 单</template>，大约
        <b>{{ duration(estimate.minutes) }}</b> 跑完。
      </template><template v-else>还没选技师。</template>
      开始后在后台跑，关掉页面也会继续。
    </p>

    <el-tabs v-model="tab">
      <el-tab-pane label="技师与调度" name="tech">
        <div v-if="techError" class="bs-tech-error">
          技师名单读取失败：{{ techError }}
          <el-button link type="primary" @click="loadTechs">重试</el-button>
        </div>
        <p v-else-if="!techs.length" class="bs-hint">正在读取技师名单，第一次要几秒…</p>
        <template v-else>
          <p class="bs-hint">一位技师同时只能跑一单，多选几位就同时开跑，剩下的自动排队。已经调度过的单仍由原来的技师跑。</p>
          <el-checkbox-group v-model="sim.techs" class="bs-techs">
            <el-checkbox v-for="t in techs" :key="t.key" :value="t.key" :disabled="t.banned" class="bs-tech">
              <span class="bs-tech-name">{{ t.name }}</span>
              <span class="bs-tech-note">{{ techNote(t) }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </template>

        <el-button link type="primary" class="bs-more" @click="more = !more">{{ more ? '收起调度选项' : '更多调度选项' }}</el-button>
        <el-form v-show="more" :model="sim" label-position="top" class="bs-grid">
          <el-form-item label="别家已签收的单">
            <el-switch v-model="sim.takeBack" />
            <span class="bs-inline">{{ sim.takeBack ? '收回来再派，对方的救援任务会取消' : '不动它，那一单记失败' }}</span>
          </el-form-item>
          <el-form-item label="调度项目">
            <el-select v-model="sim.dispatchCategory" class="w-full">
              <el-option label="保持订单原项目" value="" />
              <el-option v-for="c in RESCUE_CATEGORIES" :key="c.value" :label="c.label" :value="c.value" />
            </el-select>
            <span v-if="sim.dispatchCategory !== ''" class="bs-warn">平台会把订单的救援项目改成这个</span>
          </el-form-item>
          <el-form-item label="预计到达（分钟）">
            <el-input-number v-model="sim.estArrDur" :min="1" :max="600" controls-position="right" class="w-full" />
          </el-form-item>
          <el-form-item label="救援车辆ID">
            <el-input v-model.trim="sim.vehId" placeholder="不填就用技师绑定的车" clearable />
          </el-form-item>
          <el-form-item label="派给救援公司ID">
            <el-input v-model.trim="sim.rescueOrgId" placeholder="不填就派给技师所在的公司" clearable />
          </el-form-item>
          <el-form-item label="所属公司名称">
            <el-input v-model.trim="sim.companyName" placeholder="选填，位置上报里带的名称" clearable />
          </el-form-item>
        </el-form>
      </el-tab-pane>

      <el-tab-pane label="路线与照片" name="route">
        <el-form :model="sim" label-position="top" class="bs-grid">
          <el-form-item label="速度（km/h）">
            <el-input-number v-model="sim.speed" :min="5" :max="200" :step="10" controls-position="right" class="w-full" />
          </el-form-item>
          <el-form-item label="上报间隔（秒）">
            <el-input-number v-model="sim.interval" :min="5" :max="600" :step="5" controls-position="right" class="w-full" />
          </el-form-item>
          <el-form-item label="没有目的地的单，随机跑（km）">
            <el-input-number v-model="sim.randomDestKm" :min="0.5" :max="100" :step="1" :precision="1" controls-position="right" class="w-full" />
          </el-form-item>
          <el-form-item label="自动技师流程">
            <el-switch v-model="sim.autoTechnicianFlow" />
            <span class="bs-inline">按进度自动 签收 / 到达 / 开始 / 完成</span>
          </el-form-item>
          <el-form-item label="救援中上传照片">
            <el-switch v-model="sim.uploadPhotos" :disabled="!sim.autoTechnicianFlow" />
            <span class="bs-inline">{{ sim.autoTechnicianFlow ? '按拍照步骤分段上传，传完才点下一步' : '要先开自动技师流程' }}</span>
          </el-form-item>
        </el-form>
      </el-tab-pane>

      <el-tab-pane name="report">
        <template #label>模拟报备<el-tag v-if="report.enabled" size="small" type="success" class="ml-1">已开</el-tag></template>
        <el-form :model="report" label-position="top" class="bs-grid">
          <el-form-item label="每单报备一次" class="bs-wide">
            <el-switch v-model="report.enabled" />
            <span class="bs-inline">供应商在救援过程中提交一次报备，结果记在「报备场景配置 → 模拟记录」</span>
          </el-form-item>
          <template v-if="report.enabled">
            <el-form-item label="报备类型">
              <el-cascader
                v-model="report.categoryPath" :options="categoryOptions" :props="{ checkStrictly: true, expandTrigger: 'hover' }"
                clearable class="w-full" placeholder="全部类型（按来源 / 服务类型匹配）" @change="report.sceneId = ''"
              />
              <span class="bs-inline bs-inline--row">
                {{ reportLoading ? '配置加载中…' : reportError || `平台配置：客户 ${orgId}` }}
                <el-button link type="primary" size="small" @click="loadReport(true)">刷新</el-button>
              </span>
            </el-form-item>
            <el-form-item label="场景">
              <el-select v-model="report.sceneId" class="w-full" filterable>
                <el-option label="自动匹配（按订单来源 / 服务类型）" value="" />
                <el-option v-for="(sc, i) in sceneOptions" :key="sc.id + '-' + i" :label="sc.label" :value="sc.id" :disabled="sc.disabled" />
              </el-select>
              <el-checkbox v-if="report.sceneId === ''" v-model="report.random">多个场景都适用时随机挑</el-checkbox>
            </el-form-item>
            <el-form-item label="什么时候报" class="bs-wide">
              <el-radio-group v-model="report.trigger">
                <el-radio v-for="t in REPORT_TRIGGERS" :key="t.value" :value="t.value" :disabled="t.value !== 'start' && !sim.autoTechnicianFlow">{{ t.label }}</el-radio>
              </el-radio-group>
            </el-form-item>
            <template v-if="inputKind === 'book'">
              <el-form-item label="预约时间">
                <el-date-picker
                  v-model="report.bookTime" type="datetime" class="w-full" value-format="YYYY-MM-DD HH:mm:ss" format="YYYY-MM-DD HH:mm"
                  :disabled-date="(d: Date) => d.getTime() < Date.now() - 86400000" placeholder="不填就每单随机 1~24 小时后"
                />
                <span class="bs-inline bs-inline--row">排在后面的单轮到时可能已经过了这个时间，单多时建议不填</span>
              </el-form-item>
            </template>
            <template v-else>
              <template v-if="inputKind === 'subsidy'">
                <el-form-item label="补贴子类型">
                  <el-select v-model="report.subType" class="w-full" clearable placeholder="随机">
                    <el-option v-for="t in subTypes" :key="t.key" :label="t.value" :value="t.key" />
                  </el-select>
                </el-form-item>
                <el-form-item label="补贴金额（元）">
                  <el-input-number v-model="report.amount" :min="0" :precision="2" :step="10" controls-position="right" class="w-full" placeholder="不填就 50~300 随机" />
                </el-form-item>
                <el-form-item label="预估里程（km）">
                  <el-input-number v-model="report.mile" :min="0" :precision="2" :step="1" controls-position="right" class="w-full" placeholder="不填就随机" />
                </el-form-item>
              </template>
              <el-form-item label="报备内容" class="bs-wide">
                <el-input v-model="report.remark" type="textarea" :rows="2" maxlength="200" show-word-limit placeholder="不填就按场景自动生成" />
              </el-form-item>
            </template>
            <el-form-item label="同步到平台" class="bs-wide">
              <el-switch v-model="report.syncPlatform" />
              <span class="bs-inline" :class="{ 'bs-warn': !report.syncPlatform }">
                {{ report.syncPlatform ? '用供应商账号在平台上提交真实的报备记录' : '只在本系统内模拟，平台上不会有报备记录' }}
              </span>
            </el-form-item>
          </template>
        </el-form>
      </el-tab-pane>
    </el-tabs>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="starting" :disabled="!picked.length" @click="start">开始模拟 {{ rows.length }} 单</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { multiOrderApi, type OrderRow, type SimulateRequest, type TechOption } from '@/api/multiOrder'
import { REPORT_TRIGGERS } from '@/api/report'
import { RESCUE_CATEGORIES } from '@/constants/rescue'
import { useReportOptions } from '@/composables/useReportOptions'
import { haversineMeters } from '@/utils/amap'

/** 批量模拟的参数：谁来跑、怎么跑、要不要报备。只管填参数，启动和进度在待发列表页 */
const props = defineProps<{
  modelValue: boolean
  rows: OrderRow[]
  starting: boolean
  /** 列表里的单没记来源时（老数据）用页面上填的 */
  fallbackOrgId?: number
}>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; start: [SimulateRequest] }>()

const SIM_KEY = 'multiOrderSim'

const tab = ref<'tech' | 'route' | 'report'>('tech')
const more = ref(false)
const sim = reactive({
  techs: ['hu', 'chen'] as string[],
  speed: 60,
  interval: 10,
  randomDestKm: 5,
  autoTechnicianFlow: true,
  uploadPhotos: true,
  estArrDur: 20,
  companyName: '',
  // 下面几项会改动平台上的单，不沿用上次的选择
  dispatchCategory: '' as number | '',
  vehId: '',
  rescueOrgId: '',
  takeBack: false,
})

// ── 技师 ──

const techs = ref<TechOption[]>([])
const techError = ref('')
/** 选中且现在还能用的 */
const picked = computed(() => techs.value.filter((t) => sim.techs.includes(t.key) && !t.banned))

function techNote(t: TechOption): string {
  const parts = [t.app ? 'App 账号' : '客服代点，平台上没有轨迹']
  if (!t.own) parts.push(`救援公司 ${t.orgId}`)
  if (t.banned) parts.push('被平台禁止接单')
  else if (t.busyWith.length) parts.push(`正在跑 ${t.busyWith[0]}，会等它跑完`)
  return parts.join(' · ')
}

async function loadTechs() {
  techError.value = ''
  try {
    techs.value = await multiOrderApi.techs()
  } catch (e) {
    if (!techs.value.length) techError.value = (e as Error).message || '网络错误'
  }
}

// ── 报备 ──

const orgId = computed(() => props.rows.find((r) => r.cond?.caseFromOrgId)?.cond?.caseFromOrgId ?? props.fallbackOrgId)
const rescueType = computed(() => props.rows.find((r) => r.cond)?.cond?.rescueType ?? 1)
const {
  report, categoryOptions, sceneOptions, subTypes, inputKind, loading: reportLoading, error: reportError,
  load: loadReport, bookTimePassed, params: reportParams, restore: restoreReport,
} = useReportOptions(() => orgId.value, () => rescueType.value)

// ── 预计时长 ──

/** 派单 / 调度 / 规划路线，加上发现上一单跑完的轮询间隔 */
const START_SEC = 20
/** 分段拍照上传拖慢的时间 */
const PHOTO_SEC = 35

function kmOf(r: OrderRow): number {
  if (r.distanceKm > 0) return r.distanceKm
  if (!r.expdestLon) return sim.randomDestKm
  // 加进来的已有订单不知道驾车里程，按直线距离放大估
  return (haversineMeters(Number(r.rescueLon), Number(r.rescueLat), Number(r.expdestLon), Number(r.expdestLat)) / 1000) * 1.3
}

const estimate = computed(() => {
  const queues = Math.max(1, Math.min(picked.value.length, props.rows.length))
  const load = Array<number>(queues).fill(0)
  props.rows.forEach((r, i) => {
    load[i % queues] += (Math.max(0.5, kmOf(r)) / (sim.speed || 60)) * 3600 + START_SEC
      + (sim.autoTechnicianFlow && sim.uploadPhotos ? PHOTO_SEC : 0)
  })
  return { queues, each: Math.ceil(props.rows.length / queues), minutes: Math.max(1, Math.round(Math.max(...load) / 60)) }
})

function duration(minutes: number): string {
  const h = Math.floor(minutes / 60)
  const m = minutes % 60
  return h ? `${h} 小时${m ? ` ${m} 分钟` : ''}` : `${m} 分钟`
}

// ── 打开 / 开始 ──

const REMEMBER = ['techs', 'speed', 'interval', 'randomDestKm', 'autoTechnicianFlow', 'uploadPhotos', 'estArrDur', 'companyName'] as const

function loadSaved() {
  try {
    const saved = JSON.parse(localStorage.getItem(SIM_KEY) || '{}')
    for (const k of REMEMBER) if (saved[k] !== undefined && saved[k] !== null) (sim as Record<string, unknown>)[k] = saved[k]
    restoreReport(saved.report)
  } catch {
    // 存的内容坏了就用默认值
  }
}
loadSaved()

watch(() => props.modelValue, (open) => {
  if (!open) return
  void loadTechs()
  if (report.enabled) void loadReport()
}, { immediate: true })
watch(() => report.enabled, (on) => { if (on) void loadReport() })

function start() {
  if (bookTimePassed()) {
    tab.value = 'report'
    ElMessage.warning('预约时间已经过去了，请重新选择，或清空让它随机')
    return
  }
  for (const [value, name] of [[sim.vehId, '救援车辆ID'], [sim.rescueOrgId, '救援公司ID']] as const) {
    if (value && !/^\d+$/.test(value)) {
      tab.value = 'tech'
      more.value = true
      ElMessage.warning(`${name}要填数字`)
      return
    }
  }
  localStorage.setItem(SIM_KEY, JSON.stringify({ ...Object.fromEntries(REMEMBER.map((k) => [k, sim[k]])), report }))
  emit('start', {
    caseIds: props.rows.map((r) => r.caseId),
    techs: picked.value.map((t) => t.key),
    rescueOrgId: sim.rescueOrgId ? Number(sim.rescueOrgId) : undefined,
    speedKmh: sim.speed,
    intervalSeconds: sim.interval,
    randomDestKm: sim.randomDestKm,
    autoTechnicianFlow: sim.autoTechnicianFlow,
    uploadPhotos: sim.autoTechnicianFlow && sim.uploadPhotos,
    options: {
      dispatchCategory: sim.dispatchCategory === '' ? undefined : sim.dispatchCategory,
      vehId: sim.vehId || undefined,
      companyName: sim.companyName || undefined,
      estArrDur: sim.estArrDur,
      takeBack: sim.takeBack,
      report: reportParams(sim.autoTechnicianFlow),
    },
  })
}
</script>

<style scoped>
.bs-est {
  margin: 0 0 8px; padding: 10px 12px; font-size: 13px; line-height: 1.7; color: var(--rc-text-2);
  background: var(--rc-surface-2); border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm);
}
.bs-est b { color: var(--rc-text); font-weight: 700; }
.bs-hint { margin: 0 0 10px; font-size: 13px; line-height: 1.6; color: var(--rc-text-2); }
.bs-tech-error { margin-bottom: 10px; font-size: 13px; color: var(--rc-danger); }
.bs-techs { display: grid; grid-template-columns: repeat(auto-fill, minmax(230px, 1fr)); gap: 8px; max-height: 260px; overflow-y: auto; }
.bs-tech { height: auto; min-height: 44px; margin: 0; padding: 6px 10px; border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); white-space: normal; }
.bs-tech.is-checked { border-color: var(--rc-primary); background: var(--rc-primary-soft); }
.bs-tech :deep(.el-checkbox__label) { display: flex; flex-direction: column; line-height: 1.4; }
.bs-tech-name { font-size: 14px; font-weight: 600; color: var(--rc-text); }
.bs-tech-note { font-size: 12px; color: var(--rc-text-2); }
.bs-more { margin: 12px 0 4px; }
.bs-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(230px, 1fr)); gap: 0 16px; }
.bs-grid :deep(.el-form-item) { margin-bottom: 14px; }
.bs-wide { grid-column: 1 / -1; }
.bs-inline { margin-left: 10px; font-size: 12px; line-height: 1.5; color: var(--rc-text-2); }
.bs-inline--row { margin-left: 0; }
.bs-warn { font-size: 12px; line-height: 1.5; color: var(--rc-warning); }
</style>
