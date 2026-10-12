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
      </div>
      <el-form label-width="96px" class="ra-form">
        <el-form-item label="订单来源">
          <el-select
            v-model="orgId" filterable allow-create default-first-option clearable
            placeholder="输入来源编号或名称" :loading="customersLoading" :disabled="running"
            style="width: 320px" @change="onOrgChange"
          >
            <el-option
              v-for="c in customers" :key="c.companyId"
              :label="`${c.shortName || c.companyName}（${c.companyId}）`" :value="c.companyId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="救援机构ID">
          <el-input-number v-model="rescueOrgId" :min="1" :controls="false" :disabled="running" style="width: 120px" />
        </el-form-item>
        <el-form-item label="报备场景">
          <el-select
            v-model="pickedScenes" multiple filterable collapse-tags collapse-tags-tooltip clearable
            :placeholder="scenes.length ? `不选 = 随机挑（共 ${scenes.length} 个适用场景）` : '先选订单来源'"
            :loading="scenesLoading" :disabled="running || !scenes.length" style="width: 520px"
          >
            <el-option v-for="s in scenes" :key="keyOf(s)" :label="labelOf(s)" :value="keyOf(s)" />
          </el-select>
          <el-button link type="primary" :disabled="!validOrg || running" style="margin-left: 8px" @click="loadScenes">
            刷新
          </el-button>
          <div v-if="scenesError" class="ra-error">{{ scenesError }}</div>
        </el-form-item>
        <el-form-item label="生成条数">
          <el-input-number v-model="count" :min="1" :max="200" :step="1" step-strictly :controls="false" placeholder="条数" :disabled="running" style="width: 100px" />
          <span class="ra-sub">
            <template v-if="pickedScenes.length">选中的 {{ pickedScenes.length }} 个场景每个至少报一次，共报 {{ Math.max(count || 1, pickedScenes.length) }} 条</template>
            <template v-else>从全部适用场景里随机出 {{ count || 1 }} 条；场景不够时轮流重复</template>
          </span>
        </el-form-item>
        <el-form-item label="报备说明">
          <el-input v-model="remark" maxlength="200" show-word-limit clearable :disabled="running"
            placeholder="留空 =「【模拟报备】场景名」；预约时间 / 补贴金额等由后端随机生成" style="width: 520px" />
        </el-form-item>
        <el-form-item>
          <el-button v-if="!running" type="primary" :disabled="!validOrg" @click="run">新建订单并报备</el-button>
          <el-button v-else type="danger" plain @click="stopped = true">停止</el-button>
        </el-form-item>
      </el-form>
    </div>

    <div v-for="r in runs" :key="r.id" class="rc-card ra-card">
      <div class="ra-run-head">
        <span class="ra-run-title">{{ r.orgName || '来源' }}（{{ r.orgId }}）</span>
        <el-tag size="small" :type="RUN_TAG[r.state].type">{{ RUN_TAG[r.state].label }}</el-tag>
        <span v-if="r.caseId" class="ra-case">订单号 {{ r.caseId }}</span>
        <el-button v-if="r.caseId" link size="small" :icon="CopyDocument" @click="copy(r.caseId)" />
        <span class="ra-sub">{{ r.time }}</span>
      </div>
      <div class="ra-create">{{ r.createResult }}</div>
      <el-table v-if="r.items.length" :data="r.items" size="small">
        <el-table-column type="index" width="44" />
        <el-table-column label="场景路径" min-width="320">
          <template #default="{ row }">{{ row.first }} / {{ row.second }} / {{ row.scene }}</template>
        </el-table-column>
        <el-table-column prop="typeDesc" label="录入类型" width="100" />
        <el-table-column label="平台" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.state === 'running'" size="small" type="info">提交中…</el-tag>
            <el-tag v-else-if="row.state === 'pending'" size="small" type="info">待提交</el-tag>
            <el-tag v-else size="small" :type="platformVerdict(row.result).type">{{ platformVerdict(row.result).label }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="result" label="结果" min-width="360" show-overflow-tooltip />
      </el-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { CopyDocument } from '@element-plus/icons-vue'
import { reportApi, type ReportCustomer } from '@/api/report'
import {
  agentAssign, createOrderWithFallback, operatorToken, platformScenes, platformSubmit, platformVerdict,
  type PlatformSceneItem,
} from '@/utils/reportCaseRunner'

interface RunItem extends PlatformSceneItem {
  state: 'pending' | 'running' | 'done'
  result: string
}
interface Run {
  id: number
  time: string
  orgId: number
  orgName: string
  caseId: string
  createResult: string
  state: 'running' | 'ok' | 'fail' | 'stopped'
  items: RunItem[]
}

const RUN_TAG: Record<Run['state'], { label: string; type: 'primary' | 'success' | 'danger' | 'warning' }> = {
  running: { label: '执行中', type: 'primary' },
  ok: { label: '完成', type: 'success' },
  fail: { label: '失败', type: 'danger' },
  stopped: { label: '已停止', type: 'warning' },
}

const customers = ref<ReportCustomer[]>([])
const customersLoading = ref(false)
const orgId = ref<number | string | undefined>()
const rescueOrgId = ref(1057)
const count = ref<number | undefined>(1)
const remark = ref('')
const scenes = ref<PlatformSceneItem[]>([])
const scenesLoading = ref(false)
const scenesError = ref('')
const pickedScenes = ref<string[]>([])
const running = ref(false)
const stopped = ref(false)
const runs = ref<Run[]>([])

const orgNum = computed(() => Number(orgId.value))
const validOrg = computed(() => Number.isInteger(orgNum.value) && orgNum.value > 0)

const keyOf = (s: PlatformSceneItem) => [s.first, s.second, s.scene].join('\u0000')
const labelOf = (s: PlatformSceneItem) => `${s.first} / ${s.second} / ${s.scene}（${s.typeDesc}）`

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

/** 预览按故障（rescueType=1）拉——建单先试的就是故障；真建成事故单时会按事故重拉一次 */
async function loadScenes() {
  scenes.value = []
  pickedScenes.value = []
  scenesError.value = ''
  if (!validOrg.value) return
  scenesLoading.value = true
  try {
    scenes.value = await platformScenes(orgNum.value, 1)
    if (!scenes.value.length) scenesError.value = '平台上没有适用于该来源（故障）的报备场景'
  } catch (e) {
    scenesError.value = '平台报备场景拉取失败：' + (e as Error).message
  } finally {
    scenesLoading.value = false
  }
}

function onOrgChange() {
  if (orgId.value !== undefined && orgId.value !== '' && !validOrg.value) {
    ElMessage.warning('来源编号要是正整数')
  }
  loadScenes()
}

function shuffle<T>(list: T[]): T[] {
  const a = [...list]
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1))
    ;[a[i], a[j]] = [a[j], a[i]]
  }
  return a
}

/** 凑满 n 条：每轮把场景洗一遍依次取，一轮用完再洗下一轮——场景比 n 少时会重复（平台大多只给 1~2 个场景） */
function fill<T>(list: T[], n: number): T[] {
  const out: T[] = []
  while (list.length && out.length < n) out.push(...shuffle(list).slice(0, n - out.length))
  return out
}

async function run() {
  if (!validOrg.value) return
  running.value = true
  stopped.value = false
  const id = orgNum.value
  const r: Run = {
    id: Date.now(), time: new Date().toLocaleString(), orgId: id, orgName: orgNameOf(id),
    caseId: '', createResult: '建单中…', state: 'running', items: [],
  }
  runs.value.unshift(r)
  const current = runs.value[0]
  try {
    const token = await operatorToken()
    const order = await createOrderWithFallback(id, current.orgName, token, () => stopped.value, '新增报备自动建单')
    current.caseId = order.caseId
    const kind = `${order.city}·${order.rescueType === 0 ? '事故' : '故障'}${order.categoryName}`
    try {
      await agentAssign(order.caseId, rescueOrgId.value, token)
      current.createResult = `已建单（${kind}），已派给 ${rescueOrgId.value}`
    } catch (e) {
      current.createResult = `已建单（${kind}），派单失败：${(e as Error).message}`
    }

    // 场景按订单实际的服务类型算：预览是故障，建成事故单就重拉
    const pool = order.rescueType === 1 && scenes.value.length ? scenes.value : await platformScenes(id, order.rescueType)
    const candidates = pickedScenes.value.length
      ? scenes.value.filter((s) => pickedScenes.value.includes(keyOf(s)))
      : pool
    // 手选了场景：每个选中的场景至少报一次，条数比选中的多才轮流补；没选就按条数随机
    const n = pickedScenes.value.length ? Math.max(count.value || 1, candidates.length) : count.value || 1
    const picked = fill(candidates, n)
    if (!picked.length) {
      current.createResult += '；平台上没有适用于该订单的报备场景，没报'
      current.state = 'fail'
      return
    }
    current.items = picked.map((s) => ({ ...s, state: 'pending', result: '' }))
    for (const item of current.items) {
      if (stopped.value) break
      item.state = 'running'
      try {
        item.result = await platformSubmit({
          caseId: order.caseId, companyId: id, rescueType: order.rescueType,
          firstName: item.first, secondName: item.second, sceneName: item.scene,
          remark: remark.value || undefined,
        })
      } catch (e) {
        item.result = '失败：' + (e as Error).message
      }
      item.state = 'done'
    }
    current.state = stopped.value ? 'stopped' : 'ok'
    const ok = current.items.filter((i) => i.result.startsWith('已提交')).length
    ElMessage.success(`订单 ${order.caseId}：${ok} / ${current.items.length} 条报备已在平台落库`)
  } catch (e) {
    current.state = current.caseId ? 'stopped' : 'fail'
    current.createResult = (current.caseId ? current.createResult + '；' : '建单失败：') + (e as Error).message
  } finally {
    running.value = false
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
.ra-hint { font-size: 12px; color: var(--rc-text-dim, #888); line-height: 1.7; }
.ra-form :deep(.el-form-item) { margin-bottom: 14px; }
.ra-sub { margin-left: 10px; font-size: 12px; color: var(--rc-text-dim, #888); }
.ra-error { width: 100%; font-size: 12px; color: var(--el-color-danger); }
.ra-run-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.ra-run-title { font-weight: 700; color: var(--rc-text); }
.ra-case { font-family: monospace; font-size: 13px; }
.ra-create { font-size: 13px; color: var(--rc-text-dim, #888); }
</style>
