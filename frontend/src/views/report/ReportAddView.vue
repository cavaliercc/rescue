<template>
  <div class="ra">
    <div class="ra-head">
      <div>
        <span class="rc-eyebrow">NEW REPORT · 新增报备</span>
        <h2 class="ra-title">新增报备</h2>
      </div>
    </div>

    <div class="rc-card ra-card">
      <div class="ra-hint">
        选一个订单来源：自动建一单（城市 / 救援项目按平台开通情况逐个试）→ 派给救援公司 →
        从平台对该来源适用的报备场景里生成「生成条数」条问题报备直接提交到平台。不指定场景就从全部适用场景里随机挑，场景不够时轮流重复（同一单上重复的场景平台可能不落库）。
        都在服务器上跑，关掉页面也不影响，跑完右上角会提醒；最近 10 次的结果留在下面。
      </div>
      <div v-if="error" class="ra-error">
        {{ loaded ? '没取到最新进度' : '之前的结果没读出来' }}：{{ error }}
        <el-button link type="primary" @click="load">重试</el-button>
      </div>
      <el-form label-width="96px" class="ra-form">
        <el-form-item label="订单来源">
          <el-select
            v-model="orgId" filterable allow-create default-first-option clearable
            placeholder="输入来源编号或名称" :loading="customersLoading"
            style="width: 320px" @change="onOrgChange"
          >
            <el-option
              v-for="c in customers" :key="c.companyId"
              :label="`${c.shortName || c.companyName}（${c.companyId}）`" :value="c.companyId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="救援机构ID">
          <el-input-number v-model="rescueOrgId" :min="1" :controls="false" style="width: 120px" />
        </el-form-item>
        <el-form-item label="报备场景">
          <el-select
            v-model="pickedScenes" multiple filterable collapse-tags collapse-tags-tooltip clearable
            :placeholder="scenes.length ? `不选 = 随机挑（共 ${scenes.length} 个适用场景）` : '先选订单来源'"
            :loading="scenesLoading" :disabled="!scenes.length" style="width: 520px"
          >
            <el-option v-for="s in scenes" :key="keyOf(s)" :label="labelOf(s)" :value="keyOf(s)" />
          </el-select>
          <el-button link type="primary" :disabled="!validOrg" style="margin-left: 8px" @click="loadScenes">
            刷新
          </el-button>
          <div v-if="scenesError" class="ra-error">{{ scenesError }}</div>
        </el-form-item>
        <el-form-item label="生成条数">
          <el-input-number v-model="count" :min="1" :max="200" :step="1" step-strictly :controls="false" placeholder="条数" style="width: 100px" />
          <span class="ra-sub">
            <template v-if="pickedScenes.length">选中的 {{ pickedScenes.length }} 个场景每个至少报一次，共报 {{ Math.max(count || 1, pickedScenes.length) }} 条</template>
            <template v-else>从全部适用场景里随机出 {{ count || 1 }} 条；场景不够时轮流重复</template>
          </span>
        </el-form-item>
        <el-form-item label="报备说明">
          <el-input v-model="remark" maxlength="200" show-word-limit clearable
            placeholder="留空 =「【模拟报备】场景名」；预约时间 / 补贴金额等由后端随机生成" style="width: 520px" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :disabled="!validOrg || !rescueOrgId || running" :loading="starting" @click="add">新建订单并报备</el-button>
          <span v-if="running" class="ra-sub">上一次还在跑，跑完或停掉才能再开始</span>
        </el-form-item>
      </el-form>
    </div>

    <div v-for="{ r, s } in cards" :key="r.id" class="rc-card ra-card">
      <div class="ra-run-head">
        <span class="ra-run-title">{{ s.orgName || '来源' }}（{{ s.orgId }}）</span>
        <el-tag size="small" :type="tagOf(r, s).type" disable-transitions>{{ tagOf(r, s).label }}</el-tag>
        <span v-if="s.caseId" class="ra-case">订单号 {{ s.caseId }}</span>
        <el-button v-if="s.caseId" link size="small" :icon="CopyDocument" aria-label="复制订单号" @click="copy(s.caseId)" />
        <span class="ra-sub">{{ r.createdAt }}</span>
        <span class="ra-run-actions">
          <el-button v-if="isActive(r)" size="small" type="danger" plain :disabled="r.job?.state === 'stopping'" @click="stop(r)">停止</el-button>
          <template v-else>
            <el-button v-if="isRunnable(s)" size="small" type="primary" plain :disabled="running" @click="resume(r)">继续</el-button>
            <el-button v-if="s.state === 'fail' && !s.caseId" size="small" :disabled="running" @click="resume(r)">重试</el-button>
            <el-button v-if="isCancellable(s)" size="small" type="danger" plain @click="cancelOrder(r, s)">取消测试单</el-button>
          </template>
        </span>
      </div>
      <div class="ra-create">{{ createText(s) }}</div>
      <div v-if="r.job?.message" class="ra-error">{{ r.job.message }}</div>
      <el-table v-if="s.details.length" :data="s.details" size="small">
        <el-table-column type="index" width="44" />
        <el-table-column label="场景路径" min-width="320">
          <template #default="{ row }">{{ row.first }} / {{ row.scene }}</template>
        </el-table-column>
        <el-table-column prop="inputType" label="录入类型" width="100" />
        <el-table-column label="平台" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.state === 'running'" size="small" type="info" disable-transitions>提交中…</el-tag>
            <el-tag v-else-if="row.state === 'pending'" size="small" type="info" disable-transitions>待提交</el-tag>
            <el-tag v-else size="small" :type="platformVerdict(row.platformResult).type" disable-transitions>{{ platformVerdict(row.platformResult).label }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="结果" min-width="360" show-overflow-tooltip>
          <template #default="{ row }">{{ row.platformResult || row.localResult }}</template>
        </el-table-column>
      </el-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CopyDocument } from '@element-plus/icons-vue'
import { reportApi, type ReportCustomer } from '@/api/report'
import {
  createText, isActive, isCancellable, isRunnable, platformScenes, platformVerdict, reportRunApi,
  type PlatformScene, type ReportRun, type RunSource,
} from '@/api/reportRun'
import { useReportRuns } from '@/composables/useReportRuns'

const { runs, loaded, error, load, command } = useReportRuns('add', onFinished)
/** 一次只有一单 */
const cards = computed(() => runs.value.flatMap((r) => (r.sources?.[0] ? [{ r, s: r.sources[0] }] : [])))
const running = computed(() => runs.value.some((r) => isActive(r) && r.job?.type === 'run'))

function tagOf(r: ReportRun, s: RunSource): { label: string; type: 'primary' | 'success' | 'danger' | 'warning' | 'info' } {
  if (isActive(r)) {
    if (r.job?.state === 'stopping') return { label: '正在停', type: 'warning' }
    return { label: r.job?.type === 'cancel' ? '取消中' : '执行中', type: 'primary' }
  }
  if (s.cancelState === 'ok') return { label: '已取消', type: 'info' }
  if (s.state === 'ok') return { label: '完成', type: 'success' }
  return s.state === 'fail' ? { label: '失败', type: 'danger' } : { label: '没跑完', type: 'warning' }
}

const customers = ref<ReportCustomer[]>([])
const customersLoading = ref(false)
const orgId = ref<number | string | undefined>()
const rescueOrgId = ref<number | undefined>(1057)
const count = ref<number | undefined>(1)
const remark = ref('')
const scenes = ref<PlatformScene[]>([])
const scenesLoading = ref(false)
const scenesError = ref('')
const pickedScenes = ref<string[]>([])
const starting = ref(false)

const orgNum = computed(() => Number(orgId.value))
const validOrg = computed(() => Number.isInteger(orgNum.value) && orgNum.value > 0)

const keyOf = (s: PlatformScene) => [s.first, s.scene].join('\u0000')
const labelOf = (s: PlatformScene) => `${s.first} / ${s.scene}（${s.typeDesc}）`

onMounted(async () => {
  customersLoading.value = true
  try {
    customers.value = await reportApi.customers()
  } catch {
    // 名录拉不到也能手输编号
  } finally {
    customersLoading.value = false
  }
})

function orgNameOf(id: number) {
  const c = customers.value.find((x) => Number(x.companyId) === id)
  return c ? c.shortName || c.companyName : ''
}

/** 预览按故障（rescueType=1）拉——建单先试的就是故障；真建成事故单时后端按事故的场景来 */
let scenesSeq = 0

async function loadScenes() {
  const mine = ++scenesSeq // 连着换来源时，先选的那家可能后回来
  scenes.value = []
  pickedScenes.value = []
  scenesError.value = ''
  scenesLoading.value = validOrg.value
  if (!validOrg.value) return
  try {
    const list = await platformScenes(orgNum.value, 1)
    if (mine !== scenesSeq) return
    scenes.value = list
    if (!scenes.value.length) scenesError.value = '平台上没有适用于该来源（故障）的报备场景'
  } catch (e) {
    if (mine === scenesSeq) scenesError.value = '平台报备场景拉取失败：' + (e as Error).message
  } finally {
    if (mine === scenesSeq) scenesLoading.value = false
  }
}

function onOrgChange() {
  if (orgId.value !== undefined && orgId.value !== '' && !validOrg.value) {
    ElMessage.warning('来源编号要是正整数')
  }
  loadScenes()
}

async function add() {
  if (!validOrg.value || !rescueOrgId.value) return
  const body = {
    orgId: orgNum.value,
    orgName: orgNameOf(orgNum.value),
    rescueOrgId: rescueOrgId.value,
    count: count.value || 1,
    remark: remark.value,
    picks: scenes.value.filter((s) => pickedScenes.value.includes(keyOf(s))),
  }
  starting.value = true
  const started = await command(() => reportRunApi.add(body))
  starting.value = false
  if (started) void load() // 超过 10 次的服务器不留了
}

/** 接着报剩下的；建单失败的再试一次 */
async function resume(r: ReportRun) {
  await command(() => reportRunApi.start(r.id, { rescueOrgId: r.rescueOrgId, syncPlatform: true, retryFailed: true }))
}

async function stop(r: ReportRun) {
  await command(() => reportRunApi.stop(r.id))
}

async function cancelOrder(r: ReportRun, s: RunSource) {
  try {
    await ElMessageBox.confirm(
      `在平台上把测试单 ${s.caseId} 取消掉，取消后不能恢复。已完成或空驶的、本系统正在模拟的会跳过。`,
      '取消测试单', { type: 'warning', confirmButtonText: '取消这一单', cancelButtonText: '先留着' },
    )
  } catch {
    return
  }
  await command(() => reportRunApi.cancelOrders(r.id))
}

function onFinished(r: ReportRun) {
  const s = r.sources![0]
  const job = r.job!
  if (job.message) ElMessage.warning(job.message)
  else if (job.type === 'cancel') ElMessage.info(`订单 ${s.caseId}：${s.cancelState === 'ok' ? s.cancelResult : '没有取消，' + s.cancelResult}`)
  else if (!s.caseId) ElMessage.warning(s.createResult || '已停止')
  else {
    const ok = s.details.filter((d) => d.platformResult.startsWith('已提交')).length
    ElMessage.success(`订单 ${s.caseId}：${ok} / ${s.details.length} 条报备已提交到平台`)
  }
}

async function copy(text: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制')
  } catch {
    ElMessage.warning('复制失败')
  }
}
</script>

<style scoped>
.ra { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.ra-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.ra-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.ra-card { padding: 14px 16px; display: flex; flex-direction: column; gap: 10px; }
.ra-hint { font-size: 12px; color: var(--rc-text-3); line-height: 1.7; }
.ra-form :deep(.el-form-item) { margin-bottom: 14px; }
.ra-sub { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }
.ra-error { width: 100%; font-size: 12px; color: var(--el-color-danger); }
.ra-run-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.ra-run-title { font-weight: 700; color: var(--rc-text); }
.ra-run-actions { margin-left: auto; display: flex; gap: 8px; }
.ra-run-actions :deep(.el-button + .el-button) { margin-left: 0; }
.ra-case { font-family: monospace; font-size: 13px; }
.ra-create { font-size: 13px; color: var(--rc-text-3); }
</style>
