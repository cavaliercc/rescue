<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { OrderDetail, TaskStatus } from '@/types/task'
import { taskApi } from '@/api/task'
import { onEsbTokenChanged } from '@/stores/externalToken'
import { planDrivingRoute, resampleRoute, pickDestination } from '@/utils/amap'

defineOptions({ name: 'TaskH5' })

// ── 坐席 token（生成链接 / 派线下 / 派单都用它）──────────────────────────
const esbToken = ref(localStorage.getItem('esb_token') || '')
const tokenHint = ref('页面加载时自动获取')
const tokenLoading = ref(false)
async function fetchToken(force = false) {
  tokenLoading.value = true
  try {
    const res = force ? await taskApi.refreshToken() : await taskApi.autoLogin()
    esbToken.value = res.token
    localStorage.setItem('esb_token', res.token)
    tokenHint.value = res.manual ? '使用顶栏「令牌」里手动填写的令牌' : '已获取坐席令牌'
  } catch {
    tokenHint.value = '获取失败，可稍后重试'
  } finally {
    tokenLoading.value = false
  }
}
if (!esbToken.value) fetchToken()
// 顶栏「令牌」里换了坐席令牌：跟着换
const stopEsbSync = onEsbTokenChanged((token) => {
  esbToken.value = token
  tokenHint.value = token ? '已换成手动填写的令牌' : '手动令牌已清除'
})
onBeforeUnmount(stopEsbSync)

// ── 表单 ───────────────────────────────────────────────────────────────
const STORAGE = 'task_h5_config'
const saved = (() => {
  try { return JSON.parse(localStorage.getItem(STORAGE) || '{}') } catch { return {} }
})()
const form = reactive({
  caseId: saved.caseId ?? '',
  rescueOrgId: saved.rescueOrgId ?? '1057',
  jisName: saved.jisName ?? 'H5测试技师',
  jisPhone: saved.jisPhone ?? '18912979138',
  vehNo: saved.vehNo ?? '',
  estArrDur: saved.estArrDur ?? 20,
  speed: saved.speed ?? 60,
  // 默认 10 秒（原来 30）：没标 iv10 的老配置里的 30 是旧默认，不是自己选的，一并换成 10
  interval: saved.iv10 ? (saved.interval ?? 10) : saved.interval == null || saved.interval === 30 ? 10 : saved.interval,
  randomDestKm: saved.randomDestKm ?? 5,
  uploadPhotos: saved.uploadPhotos ?? true,
})
function persist() {
  localStorage.setItem(STORAGE, JSON.stringify({ ...form, iv10: true }))
}

// ── 订单 ───────────────────────────────────────────────────────────────
const order = ref<OrderDetail | null>(null)
const querying = ref(false)
const originCoord = ref<{ lon: string; lat: string } | null>(null)
const destCoord = ref<{ lon: string; lat: string } | null>(null)
/** true = 该单本身没有目的地，终点是预览时就近随机生成的，只用来跑轨迹（不回传平台） */
const destSimulated = ref(false)
/** 随机终点的逆地理地址（只在 destSimulated 时有值） */
const simDestAddr = ref('')
/** 订单自身是否带目的地（搭电/换胎等非拖吊项目在平台上没有目的地） */
const orderHasDest = computed(() => !!(order.value?.destLon && order.value?.destLat))

async function queryOrder() {
  if (!form.caseId.trim()) { ElMessage.warning('请先输入订单号'); return }
  querying.value = true
  try {
    const d = await taskApi.queryOrder(form.caseId.trim())
    order.value = d
    if (d.vehNo) form.vehNo = d.vehNo
    originCoord.value = d.rescueLon && d.rescueLat ? { lon: d.rescueLon, lat: d.rescueLat } : null
    destCoord.value = d.destLon && d.destLat ? { lon: d.destLon, lat: d.destLat } : null
    destSimulated.value = false
    simDestAddr.value = ''
    routePoints.value = []
    routeInfo.value = null
    ElMessage.success(`已读取订单：${d.rescueCategoryName ?? ''} / ${d.caseStatusName ?? ''}`)
    persist()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    querying.value = false
  }
}

// ── 一键准备：派单 → 派线下 → 生成 H5 链接 ─────────────────────────────
const h5Id = ref('')
const workId = ref('')
const preparing = ref(false)
const prepHint = ref('')

async function lookupWorkId(caseId: string): Promise<string | undefined> {
  try {
    const list = await taskApi.queryTaskListByCaseId(caseId) as any
    const arr = list?.list ?? list?.data?.list ?? []
    if (Array.isArray(arr) && arr.length) return String(arr[0].taskId)
  } catch { /* ignore */ }
  return undefined
}

async function doPrepare() {
  if (!order.value) { ElMessage.warning('请先查询订单'); return }
  const d = order.value
  const caseId = d.caseId
  // 坐席接口不传前端 token，统一用后端缓存的坐席 token（避免 localStorage 里的过期 token 触发 -999）
  const token = undefined
  const orgId = Number(form.rescueOrgId)
  if (!orgId) { ElMessage.warning('请填写救援机构ID'); return }
  preparing.value = true
  try {
    // 1. 未派单先派给救援机构
    if ((d.caseStatus ?? 0) < 10) {
      prepHint.value = '派单给救援机构…'
      await taskApi.agentAssign(caseId, orgId, token)
    }
    // 2. 查是否已有救援任务：有则改调，无则首调（都带 executeFlag=3 派线下）
    prepHint.value = '改派为线下技师…'
    const taskId = await lookupWorkId(caseId)
    const dispatchBody: Record<string, unknown> = {
      caseId,
      estArrDur: form.estArrDur,
      carOwnerObjection: 0,
      dragFloorNum: 0,
      wheelGroupNum: null,
      dispatchJisName: form.jisName,
      dispatchJisPhone: form.jisPhone,
      dispatchVehNo: form.vehNo,
      realRescueCategory: d.rescueCategory != null ? String(d.rescueCategory) : '1',
      projectUnit: '',
      executeFlag: '3',
    }
    if (taskId) dispatchBody.taskId = taskId
    await taskApi.h5OfflineDispatch(dispatchBody, token)
    // 3. 生成 H5 链接
    prepHint.value = '生成技师 H5 链接…'
    const res = await taskApi.h5GenLink({
      rescueType: d.rescueType ?? 1,
      caseId,
      caseFromOrgId: d.caseFromOrgId,
      caseToOrgId: orgId,
    }, token)
    h5Id.value = res.id
    // 派线下后平台生成了救援任务，查回任务号（上传照片要用）
    workId.value = taskId ?? (await lookupWorkId(caseId)) ?? ''
    prepHint.value = `已就绪，H5 id=${res.id}${workId.value ? '，任务号 ' + workId.value : ''}`
    ElMessage.success('准备完成，可发送验证码并启动模拟')
  } catch (e) {
    prepHint.value = ''
    ElMessage.error((e as Error).message)
  } finally {
    preparing.value = false
  }
}

const h5Link = computed(() => h5Id.value ? `https://sos.jsecode.com/jisH5/?id=${h5Id.value}` : '')
function copyLink() {
  if (!h5Link.value) return
  navigator.clipboard?.writeText(h5Link.value)
  ElMessage.success('链接已复制')
}

// ── 路线 ───────────────────────────────────────────────────────────────
const previewing = ref(false)
const routePoints = ref<Array<{ lon: string; lat: string }>>([])
const routeInfo = ref<{ distance: number; duration: number } | null>(null)

async function previewRoute() {
  if (!originCoord.value) {
    ElMessage.warning('订单缺少救援起点坐标，无法规划路线')
    return
  }
  previewing.value = true
  try {
    // 搭电/换胎等非拖吊单在平台上没有目的地：就近随机一个终点跑轨迹（参照多订单发起，终点不回传平台）
    if (!destCoord.value) {
      const dest = await pickDestination(originCoord.value, Math.max(0.5, form.randomDestKm))
      destCoord.value = { lon: dest.point.lon, lat: dest.point.lat }
      simDestAddr.value = dest.geo.address
      destSimulated.value = true
    }
    const result = await planDrivingRoute(originCoord.value, destCoord.value)
    const stepMeters = (form.speed / 3.6) * form.interval
    routePoints.value = resampleRoute(result.points, stepMeters)
    routeInfo.value = { distance: result.distance, duration: result.duration }
    ElMessage.success(
      `路线规划成功，全程 ${(result.distance / 1000).toFixed(1)} km，共 ${routePoints.value.length} 个采样点` +
      (destSimulated.value ? '（随机终点）' : ''),
    )
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    previewing.value = false
  }
}

// ── 短信验证码 ───────────────────────────────────────────────────────────
const sno = ref('')
const verifyCode = ref('')
const sending = ref(false)
const countdown = ref(0)
let cdTimer: ReturnType<typeof setInterval> | null = null

async function sendCode() {
  if (!form.jisPhone.trim()) { ElMessage.warning('请填写技师手机号'); return }
  sending.value = true
  try {
    const res = await taskApi.h5SendCode(form.jisPhone.trim())
    sno.value = res.sno
    ElMessage.success(`验证码已发送到 ${form.jisPhone}（sno=${res.sno}）`)
    countdown.value = 60
    cdTimer = setInterval(() => {
      countdown.value--
      if (countdown.value <= 0 && cdTimer) { clearInterval(cdTimer); cdTimer = null }
    }, 1000)
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    sending.value = false
  }
}

// ── 启动模拟 ───────────────────────────────────────────────────────────
const taskId = ref('')
const starting = ref(false)
const status = ref<TaskStatus | null>(null)
const running = computed(() => !!taskId.value && status.value?.state !== 'stopped' && status.value?.state !== 'completed')

const canStart = computed(() =>
  !!h5Id.value && routePoints.value.length > 0 && !!verifyCode.value.trim() && !!sno.value,
)

async function startSim() {
  if (!canStart.value) { ElMessage.warning('请先完成准备、预览路线并填入验证码'); return }
  if (!order.value) return
  starting.value = true
  try {
    const d = order.value
    const result = await taskApi.start({
      caseId: d.caseId,
      origin: { address: d.rescueAddress, ...(originCoord.value as any) },
      destination: { address: destSimulated.value ? simDestAddr.value : (d.destAddress ?? ''), ...(destCoord.value as any) },
      speed: form.speed,
      interval: form.interval,
      routePoints: routePoints.value,
      channel: 'H5',
      h5Id: h5Id.value,
      workId: workId.value || undefined,
      uploadPhotos: form.uploadPhotos && !!workId.value,
      jisName: form.jisName,
      jisPhone: form.jisPhone.trim(),
      verifyCode: verifyCode.value.trim(),
      sno: sno.value,
      rescueType: d.rescueType,
      rescueCategoryName: d.rescueCategoryName,
      autoTechnicianFlow: true,
    })
    taskId.value = result.taskId
    status.value = { taskId: result.taskId } as any
    ElMessage.success(`H5 模拟已启动，共 ${result.totalPoints} 个采样点`)
    startPolling()
    persist()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    starting.value = false
  }
}

async function stopSim() {
  try {
    await ElMessageBox.confirm('确定停止当前 H5 模拟任务吗？', '停止', { type: 'warning' })
  } catch {
    return
  }
  try {
    await taskApi.stop(taskId.value)
    stopPolling()
    ElMessage.info('任务已停止')
    status.value = { ...(status.value as any), state: 'stopped' }
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

// ── 轮询 ───────────────────────────────────────────────────────────────
let poll: ReturnType<typeof setInterval> | null = null
function startPolling() {
  stopPolling()
  poll = setInterval(pollStatus, 5000)
  pollStatus()
}
function stopPolling() { if (poll) { clearInterval(poll); poll = null } }
async function pollStatus() {
  if (!taskId.value) return
  try {
    const s = await taskApi.getStatus(taskId.value)
    if (!poll) return // 等结果时已经点了停止，这份是旧的
    status.value = s
    if (s.state === 'completed' || s.state === 'stopped') stopPolling()
  } catch { /* ignore transient */ }
}

onBeforeUnmount(() => { stopPolling(); if (cdTimer) clearInterval(cdTimer) })

const nodes = computed(() => {
  const s = status.value
  return [
    { label: '签收', on: !!s?.signed },
    { label: '到达', on: !!s?.arrived },
    { label: '开始', on: !!s?.started },
    { label: '完成', on: !!s?.completed },
  ]
})
</script>

<template>
  <div class="p-0 md:p-4 max-w-3xl mx-auto">
    <h2 class="text-lg font-semibold mb-1">H5 模拟</h2>
    <p class="text-sm text-rc-3 mb-4">
      和单任务模拟一样跑完整个救援流程，但技师端全部走 H5 页面接口（链接 id + 设备号 + 短信验证码），不用技师 App 令牌。
      签收需要真实短信验证码，其余步骤自动完成。
    </p>

    <!-- 坐席令牌 -->
    <el-card class="mb-3" shadow="never">
      <div class="flex items-center justify-between">
        <span class="text-sm">坐席令牌：{{ esbToken ? '已就绪' : '未获取' }}
          <span class="text-rc-3">（{{ tokenHint }}）</span></span>
        <el-button size="small" :loading="tokenLoading" @click="fetchToken(true)">重新获取</el-button>
      </div>
    </el-card>

    <!-- 1. 订单 -->
    <el-card class="mb-3" shadow="never">
      <template #header><span class="font-medium">1 · 订单</span></template>
      <el-form label-width="96px" size="default">
        <el-form-item label="订单号">
          <div class="flex gap-2 w-full">
            <el-input v-model="form.caseId" placeholder="如：2611032700001" clearable @change="persist" />
            <el-button :loading="querying" @click="queryOrder">查询订单</el-button>
          </div>
        </el-form-item>
        <el-form-item v-if="order" label="订单信息">
          <div class="text-sm leading-6">
            <div>{{ order.rescueAddress }}</div>
            <div class="text-rc-3">
              {{ order.rescueCategoryName }} · 来源 {{ order.caseFromOrgId }} · 状态 {{ order.caseStatusName }}
              <span v-if="!orderHasDest" class="text-rc-warning">· 无目的地（搭电/换胎等，预览时就近随机终点）</span>
            </div>
          </div>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 2. 技师 + 准备 -->
    <el-card class="mb-3" shadow="never">
      <template #header><span class="font-medium">2 · 技师信息 & 准备</span></template>
      <el-form label-width="96px" size="default" class="rc-form-dense">
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="救援机构ID">
              <el-input v-model="form.rescueOrgId" placeholder="如：1057" @change="persist" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="技师姓名">
              <el-input v-model="form.jisName" @change="persist" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="技师手机号">
              <el-input v-model="form.jisPhone" placeholder="能收短信验证码的号码" @change="persist" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="车牌">
              <el-input v-model="form.vehNo" @change="persist" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="预计到达">
              <div class="rc-unit">
                <el-input-number v-model="form.estArrDur" :min="1" :max="120" controls-position="right" @change="persist" />
                <span>分钟</span>
              </div>
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item>
          <el-button type="primary" :loading="preparing" :disabled="!order" @click="doPrepare">
            一键准备（派单 → 派线下 → 生成链接）
          </el-button>
          <span v-if="prepHint" class="text-sm text-rc-3 ml-2">{{ prepHint }}</span>
        </el-form-item>
        <el-form-item v-if="h5Id" label="H5 链接">
          <div class="flex gap-2 w-full items-center">
            <el-input :model-value="h5Link" readonly />
            <el-button size="small" @click="copyLink">复制</el-button>
          </div>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 3. 路线 -->
    <el-card class="mb-3" shadow="never">
      <template #header><span class="font-medium">3 · 路线</span></template>
      <el-form label-width="96px" size="default" class="rc-form-dense">
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="速度">
              <div class="rc-unit">
                <el-input-number v-model="form.speed" :min="5" :max="120" controls-position="right" @change="persist" />
                <span>km/h</span>
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="上报间隔">
              <div class="rc-unit">
                <el-input-number v-model="form.interval" :min="3" :max="120" controls-position="right" @change="persist" />
                <span>秒</span>
              </div>
            </el-form-item>
          </el-col>
          <el-col v-if="order && !orderHasDest" :span="12">
            <el-form-item label="随机终点里程" title="订单没有目的地时，从救援点随机一个终点跑轨迹">
              <div class="rc-unit">
                <el-input-number v-model="form.randomDestKm" :min="0.5" :max="100" :step="1" :precision="1" controls-position="right" @change="persist" />
                <span>km</span>
              </div>
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item>
          <el-button :loading="previewing" :disabled="!originCoord" @click="previewRoute">预览路线</el-button>
          <span v-if="routeInfo" class="text-sm text-rc-3 ml-2">
            <el-tag v-if="destSimulated" size="small" type="warning" effect="plain" class="mr-1">随机终点</el-tag>
            {{ (routeInfo.distance / 1000).toFixed(1) }} km · {{ routePoints.length }} 点
          </span>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 4. 验证码 + 启动 -->
    <el-card class="mb-3" shadow="never">
      <template #header><span class="font-medium">4 · 签收验证码 & 启动</span></template>
      <el-form label-width="96px" size="default">
        <el-form-item label="短信验证码">
          <div class="flex gap-2 w-full">
            <el-input v-model="verifyCode" placeholder="收到后填入" clearable />
            <el-button :loading="sending" :disabled="countdown > 0 || !h5Id" @click="sendCode">
              {{ countdown > 0 ? `${countdown}s` : '发送验证码' }}
            </el-button>
          </div>
        </el-form-item>
        <el-form-item label="救援中传照片">
          <el-switch v-model="form.uploadPhotos" :disabled="!workId" @change="persist" />
          <span class="text-rc-3 ml-2 text-sm">
            {{ workId ? '到达 / 开始后自动按步骤补拍必传照片' : '需先准备拿到救援任务号' }}
          </span>
        </el-form-item>
        <el-form-item>
          <el-button v-if="!running" type="success" :loading="starting" :disabled="!canStart" @click="startSim">
            启动 H5 模拟
          </el-button>
          <el-button v-else type="danger" @click="stopSim">停止</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 状态 -->
    <el-card v-if="status && taskId" shadow="never">
      <template #header><span class="font-medium">运行状态</span></template>
      <div class="flex items-center gap-4 mb-3">
        <div v-for="n in nodes" :key="n.label" class="flex items-center gap-1">
          <span :class="n.on ? 'text-rc-success' : 'text-rc-3'">●</span>
          <span :class="n.on ? 'text-rc-success font-medium' : 'text-rc-3'">{{ n.label }}</span>
        </div>
      </div>
      <el-progress :percentage="status.progress ?? 0" :status="status.state === 'completed' ? 'success' : undefined" />
      <div class="text-sm text-rc-3 mt-2">
        状态：{{ status.state }} · 已上报 {{ status.reportedCount ?? 0 }}/{{ status.totalPoints ?? 0 }}
        <span v-if="status.lastReportTime"> · 最近上报 {{ status.lastReportTime }}</span>
      </div>
      <div v-if="status.uploadPhotos" class="text-sm text-rc-3 mt-1">
        照片：{{ status.photoMessage || '待到达后上传' }}
      </div>
      <div v-if="status.reportEnabled" class="text-sm text-rc-3 mt-1">
        报备：{{ status.reportDone ? '已提交' : '待触发' }}
        <span v-if="status.reportMessage">· {{ status.reportMessage }}</span>
      </div>
    </el-card>
  </div>
</template>
