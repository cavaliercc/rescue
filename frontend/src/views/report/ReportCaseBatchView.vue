<template>
  <div class="rb">
    <div class="rb-head">
      <div>
        <span class="rc-eyebrow">REPORT CASES · 报备用例</span>
        <h2 class="rb-title">报备用例批量</h2>
      </div>
      <div class="rb-head-right">
        <el-button size="small" :icon="Download" :disabled="!parsed" @click="download">下载结果</el-button>
      </div>
    </div>

    <div class="rc-card rb-card">
      <div class="rb-hint">
        上传《报备来源用例》这种表（要有「{{ SUMMARY_SHEET }}」「{{ DETAIL_SHEET }}」两个工作表）：
        每个来源建一单并派给救援公司，再按明细逐个场景模拟报备；订单号和结果写回原表的新列，点「下载结果」拿回来。
        已有订单号的来源不再重跑，所以下载的结果表可以再上传接着跑。
      </div>
      <el-form inline label-width="auto" class="rb-form">
        <el-form-item label="用例文件">
          <el-upload
            :auto-upload="false" :show-file-list="false" accept=".xlsx"
            :on-change="onFile" :disabled="running"
          >
            <el-button :icon="Upload" :disabled="running">选择 xlsx</el-button>
          </el-upload>
          <span v-if="fileName" class="rb-file">{{ fileName }}</span>
        </el-form-item>
        <el-form-item label="救援机构ID">
          <el-input-number v-model="rescueOrgId" :min="1" :controls="false" :disabled="running" style="width: 110px" />
        </el-form-item>
        <el-form-item label="同步到平台">
          <el-switch v-model="syncPlatform" :disabled="running" />
        </el-form-item>
        <el-form-item>
          <el-button v-if="!running" type="primary" :disabled="!pendingCount" @click="run">
            开始（{{ pendingCount }} 个来源）
          </el-button>
          <el-button v-else type="danger" plain @click="stopped = true">停止</el-button>
        </el-form-item>
      </el-form>

      <div v-if="parsed" class="rb-stats">
        <span>来源 {{ sources.length }}</span>
        <span>已建单 {{ stats.created }}</span>
        <span class="rb-stat--danger">建单失败 {{ stats.createFail }}</span>
        <span>报备用例 {{ stats.details }}</span>
        <span class="rb-stat--success">平台已提交 {{ stats.submitted }}</span>
        <span class="rb-stat--warning">未落库 / 平台无场景 {{ stats.soft }}</span>
        <span class="rb-stat--danger">失败 {{ stats.fail }}</span>
      </div>

      <!-- 消融实验归因汇总面板：按维度逐项剥离平台配置限制，量化真实功能通过率 -->
      <div v-if="parsed && (ablation.createFailReasons.length || ablation.detailFailReasons.length)" class="rb-ablation">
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
      <el-progress
        v-if="running || progress.done"
        :percentage="progress.total ? Math.round((progress.done / progress.total) * 100) : 0"
        :format="() => `${progress.done} / ${progress.total}`"
      />
      <el-alert v-if="!syncPlatform" type="warning" show-icon :closable="false"
        title="关着「同步到平台」只在本系统模拟，平台上不会有报备记录" />
    </div>

    <div v-if="parsed" class="rc-card rb-card">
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
                  <el-tag v-if="d.state === 'running'" size="small" type="info">提交中…</el-tag>
                  <el-tag v-else-if="d.platformResult || d.localResult" size="small"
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
            <el-tag size="small" :type="STATE_TAG[row.state as CaseSource['state']].type">
              {{ STATE_TAG[row.state as CaseSource['state']].label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="caseId" label="订单号" width="140" />
        <el-table-column label="平台已提交" width="96">
          <template #default="{ row }">
            {{ row.details.filter((d: CaseDetail) => d.platformResult.startsWith('已提交')).length }} / {{ row.details.length }}
          </template>
        </el-table-column>
        <el-table-column prop="createResult" label="建单派单" min-width="260" show-overflow-tooltip />
      </el-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, type UploadFile } from 'element-plus'
import { Download, Upload } from '@element-plus/icons-vue'
import { reportApi, type ReportCategory, type ReportScene } from '@/api/report'
import {
  DETAIL_SHEET, SUMMARY_SHEET, agentAssign, createOrderWithFallback, exportWorkbook, operatorToken,
  parseWorkbook, platformVerdict, simulateReport,
  type CaseDetail, type CaseSource, type ParsedWorkbook,
} from '@/utils/reportCaseRunner'

const STATE_TAG: Record<CaseSource['state'], { label: string; type: 'info' | 'warning' | 'success' | 'danger' | 'primary' }> = {
  pending: { label: '待执行', type: 'info' },
  running: { label: '执行中', type: 'primary' },
  ok: { label: '完成', type: 'success' },
  fail: { label: '建单失败', type: 'danger' },
  skip: { label: '已有订单', type: 'warning' },
}

const parsed = ref<ParsedWorkbook | null>(null)
const fileName = ref('')
const sources = computed<CaseSource[]>(() => parsed.value?.sources ?? [])
const rescueOrgId = ref(1057)
const syncPlatform = ref(true)
const running = ref(false)
const stopped = ref(false)
const progress = reactive({ done: 0, total: 0 })

const pendingCount = computed(() => sources.value.filter((s) => s.state === 'pending').length)

const stats = computed(() => {
  const all = sources.value
  const details = all.flatMap((s) => s.details)
  const verdicts = details.filter((d) => d.platformResult).map((d) => platformVerdict(d.platformResult).label)
  return {
    created: all.filter((s) => s.caseId).length,
    createFail: all.filter((s) => s.state === 'fail').length,
    details: details.length,
    submitted: verdicts.filter((v) => v === '已提交').length,
    soft: verdicts.filter((v) => v === '未落库' || v === '平台无此场景').length,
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

async function onFile(file: UploadFile) {
  if (!file.raw) return
  try {
    parsed.value = await parseWorkbook(await file.raw.arrayBuffer())
    fileName.value = file.name
    progress.done = 0
    progress.total = 0
    const n = sources.value.length
    if (!n) ElMessage.warning(`「${SUMMARY_SHEET}」里没有来源`)
    else ElMessage.success(`读到 ${n} 个来源、${sources.value.reduce((a, s) => a + s.details.length, 0)} 条报备用例`)
  } catch (e) {
    parsed.value = null
    fileName.value = ''
    ElMessage.error('解析失败：' + (e instanceof Error ? e.message : String(e)))
  }
}

/** 本地场景按「一级 / 二级 / 场景」名字定位——模拟报备跑的是本地场景，平台编号由后端按名字再去匹配 */
async function loadSceneIndex(): Promise<Map<string, ReportScene>> {
  const cfg = await reportApi.config()
  const cats = new Map<number, ReportCategory>(cfg.categories.map((c) => [c.id, c]))
  const index = new Map<string, ReportScene>()
  for (const s of cfg.scenes) {
    const l2 = cats.get(s.categoryId)
    const l1 = l2?.parentId != null ? cats.get(l2.parentId) : undefined
    index.set([l1?.name ?? '', l2?.name ?? '', s.name].join('\u0000'), s)
  }
  return index
}

async function runSource(src: CaseSource, token: string, scenes: Map<string, ReportScene>) {
  src.state = 'running'
  try {
    const order = await createOrderWithFallback(src.orgId, src.orgName, token, () => stopped.value)
    Object.assign(src, {
      caseId: order.caseId, vehNo: order.vehNo, rescueType: order.rescueType, categoryName: order.categoryName,
    })
    const kind = `${order.city}·${order.rescueType === 0 ? '事故' : '故障'}${order.categoryName}`
    try {
      await agentAssign(order.caseId, rescueOrgId.value, token)
      src.createResult = `已建单（${kind}），已派给 ${rescueOrgId.value}`
    } catch (e) {
      src.createResult = `已建单（${kind}），派单失败：${(e as Error).message}`
    }
  } catch (e) {
    src.state = 'fail'
    src.createResult = '建单失败：' + (e as Error).message
    return
  }

  for (const d of src.details) {
    if (stopped.value) break
    const scene = scenes.get([d.first, d.second, d.scene].join('\u0000'))
    if (!scene?.id) {
      d.state = 'skip'
      d.localResult = '跳过：本地没有这个场景'
      continue
    }
    d.state = 'running'
    try {
      const rec = await simulateReport({
        caseId: src.caseId, sceneId: scene.id, syncPlatform: syncPlatform.value, caseFromOrgId: src.orgId,
        rescueType: src.rescueType, vehNo: src.vehNo, rescueCategoryName: src.categoryName,
      })
      d.localResult = `已模拟 #${rec.id}：${rec.systemReply ?? ''}`
      d.platformResult = rec.platformResult ?? ''
      d.state = !d.platformResult || d.platformResult.startsWith('已提交') ? 'ok' : 'fail'
    } catch (e) {
      d.state = 'fail'
      d.localResult = '失败：' + (e as Error).message
    }
  }
  src.state = 'ok'
}

async function run() {
  const targets = sources.value.filter((s) => s.state === 'pending')
  if (!targets.length) return
  running.value = true
  stopped.value = false
  progress.done = 0
  progress.total = targets.length
  try {
    const [token, scenes] = await Promise.all([operatorToken(), loadSceneIndex()])
    for (const src of targets) {
      if (stopped.value) break
      await runSource(src, token, scenes)
      progress.done++
    }
    // 停在半路的那个来源：订单建了就算完成（剩下的场景留空），没建成的放回待执行
    for (const s of targets) if (s.state === 'running') s.state = s.caseId ? 'ok' : 'pending'
    ElMessage.success(stopped.value ? '已停止，记得下载结果' : '执行完成，记得下载结果')
  } catch (e) {
    ElMessage.error('启动失败：' + (e instanceof Error ? e.message : String(e)))
  } finally {
    running.value = false
  }
}

async function download() {
  if (!parsed.value) return
  const blob = await exportWorkbook(parsed.value)
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = fileName.value.replace(/\.xlsx$/i, '') + '-结果.xlsx'
  a.click()
  URL.revokeObjectURL(a.href)
}
</script>

<style scoped>
.rb { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.rb-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.rb-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.rb-head-right { display: flex; align-items: center; gap: 8px; }
.rb-card { padding: 14px 16px; display: flex; flex-direction: column; gap: 12px; }
.rb-hint { font-size: 12px; color: var(--rc-text-dim, #888); line-height: 1.7; }
.rb-form :deep(.el-form-item) { margin-bottom: 0; }
.rb-file { margin-left: 8px; font-size: 12px; color: var(--rc-text-dim, #888); }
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
.rb-bar-val { text-align: right; color: var(--rc-text-3); font-size: 11px; }
</style>
