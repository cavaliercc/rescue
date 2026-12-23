<template>
  <div class="rb">
    <div class="rb-head">
      <div>
        <span class="rc-eyebrow">REPORT CASES · 报备用例</span>
        <h2 class="rb-title">报备用例批量</h2>
      </div>
      <div class="rb-head-right">
        <el-select
          v-if="runs.length > 1" :model-value="currentId" size="small" aria-label="看哪一次的结果"
          class="rb-history" @change="open"
        >
          <el-option v-for="r in runs" :key="r.id" :label="runLabel(r)" :value="r.id" />
        </el-select>
        <el-button size="small" :icon="Download" :disabled="!run?.sources" :loading="downloading" @click="download">下载结果</el-button>
      </div>
    </div>

    <div class="rc-card rb-card">
      <div class="rb-hint">
        上传《报备来源用例》这种表（要有「{{ SUMMARY_SHEET }}」「{{ DETAIL_SHEET }}」两个工作表）：
        每个来源建一单并派给救援公司，再按明细逐个场景模拟报备。都在服务器上跑，关掉页面、换台电脑都不影响，
        跑完右上角会提醒；停下以后能从停的那条接着跑。点「下载结果」拿到写好订单号和结果的原表，最近 10 次的结果都留着。
        表里已有订单号的来源不再重跑。
      </div>
      <div v-if="error" class="rb-error">
        <span>{{ loaded ? '没取到最新进度' : '没读出来' }}：{{ error }}</span>
        <el-button size="small" @click="load">重试</el-button>
      </div>
      <el-form inline label-width="auto" class="rb-form">
        <el-form-item label="用例文件">
          <el-upload
            :auto-upload="false" :show-file-list="false" accept=".xlsx"
            :on-change="onFile" :disabled="busy || uploading"
          >
            <el-button :icon="Upload" :disabled="busy" :loading="uploading">选择 xlsx</el-button>
          </el-upload>
          <span v-if="run" class="rb-file">{{ run.fileName }}</span>
        </el-form-item>
        <el-form-item label="救援机构ID">
          <el-input-number v-model="rescueOrgId" :min="1" :controls="false" :disabled="busy" style="width: 110px" />
        </el-form-item>
        <el-form-item label="同步到平台">
          <el-switch v-model="syncPlatform" :disabled="busy" />
        </el-form-item>
        <el-form-item>
          <div class="rb-actions">
            <el-button v-if="busy" type="danger" plain :disabled="run?.job?.state === 'stopping'" @click="stop">
              {{ run?.job?.state === 'stopping' ? '正在停…' : '停止' }}
            </el-button>
            <template v-else>
              <el-button v-if="todo || !run?.job" type="primary" :disabled="!todo || !rescueOrgId" @click="start(false)">
                {{ run?.job ? '继续' : '开始' }}（{{ todo }} 个来源）
              </el-button>
              <el-button v-else-if="createFailed" type="primary" :disabled="!rescueOrgId" @click="start(true)">重试建单失败的（{{ createFailed }} 个）</el-button>
              <el-button v-if="cancellable" type="danger" plain @click="cancelOrders">取消这批测试单（{{ cancellable }} 单）</el-button>
            </template>
          </div>
        </el-form-item>
      </el-form>

      <div v-if="run?.sources" class="rb-stats">
        <span>来源 {{ sources.length }}</span>
        <span>已建单 {{ stats.created }}</span>
        <span class="rb-stat--danger">建单失败 {{ stats.createFail }}</span>
        <span>报备用例 {{ stats.details }}</span>
        <span class="rb-stat--success">平台已提交 {{ stats.submitted }}</span>
        <span class="rb-stat--warning">未落库 / 平台无场景 {{ stats.soft }}</span>
        <span v-if="stats.unclear" class="rb-stat--warning">结果不明，要到平台核对 {{ stats.unclear }}</span>
        <span class="rb-stat--danger">失败 {{ stats.fail }}</span>
        <span v-if="stats.cancelled">已取消 {{ stats.cancelled }}</span>
      </div>

      <!-- 消融实验归因汇总面板：按维度逐项剥离平台配置限制，量化真实功能通过率 -->
      <div v-if="run?.sources && (ablation.createFailReasons.length || ablation.detailFailReasons.length)" class="rb-ablation">
        <div class="rb-ablation-head">
          <div class="rc-panel-title">
            失败归因消融分析
            <span class="rc-sub">剥离平台开通配置限制后的有效通过率对照</span>
          </div>
          <div class="rb-ablation-kpi">
            <span class="rc-badge rc-badge--info">
              全量建单率 {{ ablation.rawCreateRate }}%
            </span>
            <span class="rc-badge rc-badge--running" v-if="ablation.ablatedCreateRate !== ablation.rawCreateRate">
              剔除城市/项目未开通后 → {{ ablation.ablatedCreateRate }}%
            </span>
            <span class="rc-badge rc-badge--running" v-if="ablation.executedDetails > 0">
              有效用例提交率 {{ ablation.detailSubmitRate }}%
            </span>
          </div>
        </div>
        <div class="rb-ablation-cols">
          <div v-if="ablation.createFailReasons.length" class="rb-ablation-col">
            <div class="rb-ablation-lbl">建单阻断因子拆解（{{ stats.createFail }} 个来源）</div>
            <div v-for="item in ablation.createFailReasons" :key="item.bucket" class="rb-bar-row">
              <span class="rb-bar-name">{{ item.bucket }}</span>
              <div class="rb-bar-track"><div class="rb-bar-fill is-danger" :style="{ width: item.pct + '%' }"></div></div>
              <span class="rb-bar-val rc-mono">{{ item.count }} ({{ item.pct }}%)</span>
            </div>
          </div>
          <div v-if="ablation.detailFailReasons.length" class="rb-ablation-col">
            <div class="rb-ablation-lbl">报备用例异常因子拆解</div>
            <div v-for="item in ablation.detailFailReasons" :key="item.bucket" class="rb-bar-row">
              <span class="rb-bar-name">{{ item.bucket }}</span>
              <div class="rb-bar-track"><div class="rb-bar-fill is-warn" :style="{ width: item.pct + '%' }"></div></div>
              <span class="rb-bar-val rc-mono">{{ item.count }} ({{ item.pct }}%)</span>
            </div>
          </div>
        </div>
      </div>
      <div v-if="busy && run?.job">
        <div class="rb-job">{{ jobText }}</div>
        <el-progress
          :percentage="run.job.total ? Math.round((run.job.done / run.job.total) * 100) : 0"
          :format="() => `${run?.job?.done} / ${run?.job?.total}`"
        />
      </div>
      <el-alert v-if="run?.job?.message" type="warning" show-icon :closable="false" :title="run.job.message" />
      <el-alert v-if="!syncPlatform" type="warning" show-icon :closable="false"
        title="关着「同步到平台」只在本系统模拟，平台上不会有报备记录" />
    </div>

    <div v-if="run?.sources" class="rc-card rb-card">
      <el-table :data="sources" row-key="rowNo" size="small" max-height="calc(100vh - 360px)">
        <el-table-column type="expand">
          <template #default="{ row }">
            <el-table :data="row.details" size="small" class="rb-detail">
              <el-table-column label="场景路径" min-width="320">
                <template #default="{ row: d }">{{ d.first }} / {{ d.second }} / {{ d.scene }}</template>
              </el-table-column>
              <el-table-column prop="inputType" label="录入类型" width="90" />
              <el-table-column label="平台" width="110">
                <template #default="{ row: d }">
                  <el-tag v-if="d.state === 'running'" size="small" type="info" disable-transitions>提交中…</el-tag>
                  <el-tag v-else-if="d.platformResult || d.localResult" size="small" disable-transitions
                    :type="d.platformResult ? platformVerdict(d.platformResult).type : d.state === 'fail' ? 'danger' : 'info'">
                    {{ d.platformResult ? platformVerdict(d.platformResult).label : d.state === 'fail' ? '失败' : '仅本地' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="结果" min-width="360" show-overflow-tooltip>
                <template #default="{ row: d }">{{ d.platformResult || d.localResult }}</template>
              </el-table-column>
            </el-table>
          </template>
        </el-table-column>
        <el-table-column prop="orgId" label="来源编号" width="90" />
        <el-table-column prop="orgName" label="来源简称" min-width="140" show-overflow-tooltip />
        <el-table-column label="场景数" width="70">
          <template #default="{ row }">{{ row.details.length }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="stateTag(row).type" disable-transitions>{{ stateTag(row).label }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="caseId" label="订单号" width="140" />
        <el-table-column label="平台已提交" width="96">
          <template #default="{ row }">
            {{ row.details.filter((d: RunDetail) => d.platformResult.startsWith('已提交')).length }} / {{ row.details.length }}
          </template>
        </el-table-column>
        <el-table-column label="建单派单" min-width="260" show-overflow-tooltip>
          <template #default="{ row }">{{ createText(row) }}</template>
        </el-table-column>
      </el-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type UploadFile } from 'element-plus'
import { Download, Upload } from '@element-plus/icons-vue'
import {
  createText, isActive, isCancellable, isRunnable, platformVerdict, reportRunApi,
  type ReportRun, type RunDetail, type RunSource,
} from '@/api/reportRun'
import { useReportRuns } from '@/composables/useReportRuns'
import { DETAIL_SHEET, SUMMARY_SHEET, exportWorkbook, parseWorkbook } from '@/utils/reportCaseSheet'

type Tag = { label: string; type: 'info' | 'warning' | 'success' | 'danger' | 'primary' }
const STATE_TAG: Record<RunSource['state'], Tag> = {
  pending: { label: '待执行', type: 'info' },
  running: { label: '执行中', type: 'primary' },
  part: { label: '没跑完', type: 'warning' },
  ok: { label: '完成', type: 'success' },
  fail: { label: '建单失败', type: 'danger' },
  skip: { label: '已有订单', type: 'warning' },
}
function stateTag(s: RunSource): Tag {
  return s.cancelState === 'ok' ? { label: '已取消', type: 'info' } : STATE_TAG[s.state]
}

const { runs, currentId, current: run, loaded, error, load, open, command } = useReportRuns('cases', onFinished)
const sources = computed<RunSource[]>(() => run.value?.sources ?? [])
const rescueOrgId = ref<number | undefined>(1057)
const syncPlatform = ref(true)
const uploading = ref(false)
const downloading = ref(false)

/** 正在看的这次在跑（或在取消测试单） */
const busy = computed(() => isActive(run.value))
const todo = computed(() => sources.value.filter(isRunnable).length)
const createFailed = computed(() => sources.value.filter((s) => s.state === 'fail').length)
const cancellable = computed(() => sources.value.filter(isCancellable).length)

const jobText = computed(() => {
  const job = run.value?.job
  if (job?.state === 'stopping') return '正在停：手上这一步做完就停'
  return job?.type === 'cancel' ? '正在取消测试单' : '正在跑'
})

function runLabel(r: ReportRun) {
  const state = isActive(r) ? '正在跑，' : r.job ? '' : '还没开始，'
  return `${r.createdAt.slice(5, 16)} ${r.fileName}（${state}已建 ${r.created} / ${r.total} 单）`
}

// 换一次来看：带出那次用的救援公司；还没跑过的沿用表单上填的
watch(currentId, () => {
  if (!run.value?.rescueOrgId) return
  rescueOrgId.value = run.value.rescueOrgId
  syncPlatform.value = run.value.syncPlatform
})

const stats = computed(() => {
  const all = sources.value
  const details = all.flatMap((s) => s.details)
  const verdicts = details.filter((d) => d.platformResult).map((d) => platformVerdict(d.platformResult).label)
  return {
    created: all.filter((s) => s.caseId).length,
    cancelled: all.filter((s) => s.cancelState === 'ok').length,
    createFail: all.filter((s) => s.state === 'fail').length,
    details: details.length,
    submitted: verdicts.filter((v) => v === '已提交').length,
    soft: verdicts.filter((v) => v === '未落库' || v === '平台无此场景').length,
    unclear: verdicts.filter((v) => v === '结果不明').length,
    // 平台给了结果的按平台归类；没走到平台（本地模拟就报错）的单独算失败，别和上面重复计
    fail: verdicts.filter((v) => v === '平台失败').length
      + details.filter((d) => d.state === 'fail' && !d.platformResult).length,
  }
})

/** 消融归因：按建单阻断原因和报备异常原因逐项拆解，剥离平台配置未开通项计算真实通过率 */
const ablation = computed(() => {
  const all = sources.value
  const createBuckets = new Map<string, number>()
  let configBlockedSources = 0
  for (const s of all) {
    if (s.state !== 'fail') continue
    const msg = s.createResult || ''
    let bucket = '其他建单错误'
    if (msg.includes('尚未开通') || msg.includes('未开通') || msg.includes('全不通')) {
      bucket = '城市/项目未开通（平台配置）'
      configBlockedSources++
    } else if (msg.includes('权益') || msg.includes('上限') || msg.includes('次数')) {
      bucket = '免费次数/权益受限'
      configBlockedSources++
    } else if (msg.includes('起保') || msg.includes('保单')) {
      bucket = '缺少保单/起保信息'
    } else if (msg.includes('超时') || msg.includes('连接') || msg.includes('token') || msg.includes('令牌')) {
      bucket = '网络/令牌异常'
    }
    createBuckets.set(bucket, (createBuckets.get(bucket) ?? 0) + 1)
  }

  const failSourcesTotal = Math.max(1, stats.value.createFail)
  const createFailReasons = [...createBuckets.entries()]
    .map(([bucket, count]) => ({ bucket, count, pct: Math.round((count / failSourcesTotal) * 100) }))
    .sort((a, b) => b.count - a.count)

  const detailBuckets = new Map<string, number>()
  const allDetails = all.flatMap((s) => s.details)
  const executedDetails = allDetails.filter((d) => d.platformResult || d.localResult).length
  let detailIssueTotal = 0
  for (const d of allDetails) {
    if (d.platformResult) {
      const v = platformVerdict(d.platformResult).label
      if (v === '已提交') continue
      detailIssueTotal++
      detailBuckets.set(v, (detailBuckets.get(v) ?? 0) + 1)
    } else if (d.state === 'skip' || d.state === 'fail') {
      detailIssueTotal++
      const bucket = d.localResult.includes('没有这个场景') ? '本地缺同名场景' : '本地模拟/请求失败'
      detailBuckets.set(bucket, (detailBuckets.get(bucket) ?? 0) + 1)
    }
  }
  const detailFailReasons = [...detailBuckets.entries()]
    .map(([bucket, count]) => ({
      bucket,
      count,
      pct: detailIssueTotal > 0 ? Math.round((count / detailIssueTotal) * 100) : 0,
    }))
    .sort((a, b) => b.count - a.count)

  const triedSources = all.filter((s) => s.state !== 'pending').length
  const rawCreateRate = triedSources > 0 ? Math.round((stats.value.created / triedSources) * 100) : 0
  const ablatedDenom = Math.max(0, triedSources - configBlockedSources)
  const ablatedCreateRate = ablatedDenom > 0 ? Math.round((stats.value.created / ablatedDenom) * 100) : rawCreateRate
  const detailSubmitRate = executedDetails > 0 ? Math.round((stats.value.submitted / executedDetails) * 100) : 0

  return {
    createFailReasons,
    detailFailReasons,
    rawCreateRate,
    ablatedCreateRate,
    executedDetails,
    detailSubmitRate,
  }
})

function toBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result).split(',')[1] ?? '')
    reader.onerror = () => reject(reader.error ?? new Error('读不了这个文件'))
    reader.readAsDataURL(file)
  })
}

async function onFile(file: UploadFile) {
  if (!file.raw) return
  uploading.value = true
  try {
    const parsed = await parseWorkbook(await file.raw.arrayBuffer())
    if (!parsed.length) {
      ElMessage.warning(`「${SUMMARY_SHEET}」里没有来源`)
      return
    }
    const body = { fileName: file.name, file: await toBase64(file.raw), sources: parsed }
    const saved = await command(() => reportRunApi.upload(body))
    if (!saved) return
    currentId.value = saved.id
    ElMessage.success(`读到 ${parsed.length} 个来源、${parsed.reduce((a, s) => a + s.details.length, 0)} 条报备用例`)
    void load() // 上一张没跑过的表服务器不留了
  } catch (e) {
    ElMessage.error('解析失败：' + (e instanceof Error ? e.message : String(e)))
  } finally {
    uploading.value = false
  }
}

async function start(retryFailed: boolean) {
  if (!run.value || !rescueOrgId.value) return
  const id = run.value.id
  const body = { rescueOrgId: rescueOrgId.value, syncPlatform: syncPlatform.value, retryFailed }
  await command(() => reportRunApi.start(id, body))
}

async function stop() {
  const id = currentId.value
  await command(() => reportRunApi.stop(id))
}

async function cancelOrders() {
  const id = currentId.value
  const n = cancellable.value
  try {
    await ElMessageBox.confirm(
      `在平台上把这 ${n} 张测试单取消掉，取消后不能恢复。已完成或空驶的、备注看不出是测试单的、本系统正在模拟的会跳过。`,
      '取消测试单', { type: 'warning', confirmButtonText: `取消这 ${n} 单`, cancelButtonText: '先留着' },
    )
  } catch {
    return
  }
  await command(() => reportRunApi.cancelOrders(id))
}

function onFinished(r: ReportRun) {
  const job = r.job!
  if (job.message) ElMessage.warning(job.message)
  else if (job.done < job.total) ElMessage.success('已停止，剩下的可以接着做')
  else ElMessage.success(job.type === 'cancel' ? '这批测试单都处理完了' : '跑完了，可以下载结果')
}

async function download() {
  const r = run.value
  if (!r?.sources) return
  downloading.value = true
  try {
    const original = Uint8Array.from(atob(await reportRunApi.file(r.id)), (c) => c.charCodeAt(0))
    const blob = await exportWorkbook(original.buffer, r.sources)
    const a = document.createElement('a')
    a.href = URL.createObjectURL(blob)
    a.download = (r.fileName ?? '').replace(/\.xlsx$/i, '') + '-结果.xlsx'
    a.click()
    URL.revokeObjectURL(a.href)
  } catch (e) {
    ElMessage.error('下载失败：' + (e instanceof Error ? e.message : String(e)))
  } finally {
    downloading.value = false
  }
}
</script>

<style scoped>
.rb { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.rb-head { display: flex; flex-wrap: wrap; align-items: flex-end; justify-content: space-between; gap: 12px; }
.rb-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.rb-head-right { display: flex; align-items: center; gap: 8px; min-width: 0; }
.rb-card { padding: 14px 16px; display: flex; flex-direction: column; gap: 12px; }
.rb-hint { font-size: 12px; color: var(--rc-text-3); line-height: 1.7; }
.rb-form :deep(.el-form-item) { margin-bottom: 0; }
@media (max-width: 768px) { .rb-form :deep(.el-form-item:not(:last-child)) { margin-bottom: 12px; } }
.rb-file { margin-left: 8px; font-size: 12px; color: var(--rc-text-3); }
.rb-history { width: 380px; min-width: 0; }
.rb-actions { display: flex; flex-wrap: wrap; gap: 8px 12px; }
.rb-actions :deep(.el-button + .el-button) { margin-left: 0; }
.rb-error {
  display: flex; align-items: center; gap: 12px; padding: 8px 12px; font-size: 13px;
  border-radius: var(--rc-radius-sm); color: var(--rc-danger); background: var(--rc-danger-soft);
}
.rb-job { margin-bottom: 4px; font-size: 12px; color: var(--rc-text-2); }
.rb-stats { display: flex; flex-wrap: wrap; gap: 16px; font-size: 13px; }
.rb-stat--success { color: var(--el-color-success); }
.rb-stat--warning { color: var(--el-color-warning); }
.rb-stat--danger { color: var(--el-color-danger); }
.rb-detail { margin: 0 12px 0 48px; width: auto; }
.rb-ablation {
  padding: 12px 14px;
  border-radius: var(--rc-radius-sm);
  background: var(--rc-surface-2);
  border: 1px solid var(--rc-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rb-ablation-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.rb-ablation-kpi { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rb-ablation-cols { display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: 14px; }
.rb-ablation-col { display: flex; flex-direction: column; gap: 6px; }
.rb-ablation-lbl { font-size: 12px; font-weight: 700; color: var(--rc-text-2); }
.rb-bar-row { display: grid; grid-template-columns: 165px 1fr 78px; align-items: center; gap: 8px; font-size: 12px; }
.rb-bar-name { color: var(--rc-text-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rb-bar-track { height: 7px; border-radius: 999px; background: var(--rc-surface-3); overflow: hidden; }
.rb-bar-fill { height: 100%; border-radius: 999px; }
.rb-bar-fill.is-danger { background: var(--rc-danger); }
.rb-bar-fill.is-warn { background: var(--rc-warning); }
.rb-bar-val { text-align: right; color: var(--rc-text-3); font-size: 12px; }
</style>
