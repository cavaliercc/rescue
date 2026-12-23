<template>
  <div class="oq">
    <div>
      <span class="rc-eyebrow">SOS ORDER · 工单查询</span>
      <h2 class="oq-title">订单查询</h2>
    </div>

    <div v-if="narrow && !filterOpen" class="rc-card oq-filter-bar">
      <span>{{ appliedText }}</span>
      <el-button link type="primary" @click="filterOpen = true">修改条件</el-button>
    </div>

    <div v-show="!narrow || filterOpen" class="rc-card oq-filter">
      <div class="rc-panel-title" style="margin-bottom:14px">查询条件 <span class="rc-sub">按报案日期和救援地区查</span></div>
      <el-form :model="form" inline @submit.prevent="search()">
        <el-form-item label="报案日期">
          <div class="oq-dates">
            <el-date-picker v-model="form.beginDate" type="date" value-format="YYYY-MM-DD" :clearable="false" aria-label="开始日期" />
            <span>至</span>
            <el-date-picker v-model="form.endDate" type="date" value-format="YYYY-MM-DD" :clearable="false" aria-label="结束日期" />
          </div>
        </el-form-item>
        <el-form-item label="救援地区">
          <el-cascader
            v-model="form.region" :options="regions" :props="REGION_PROPS" filterable clearable
            placeholder="全国，可输入城市名搜索" class="oq-region" popper-class="oq-region-pop"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" native-type="submit" :loading="loading">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
    </div>

    <div class="rc-card oq-table-card">
      <div class="oq-chips" role="group" aria-label="按订单状态筛选">
        <button
          v-for="c in CHIPS" :key="c.key" type="button" class="oq-chip"
          :class="{ 'is-on': chip === c.key, 'is-none': counts[c.key] === 0 }" :aria-pressed="chip === c.key"
          @click="pick(c.key)"
        >
          {{ c.label }}<span v-if="counts[c.key] != null" class="rc-mono">{{ counts[c.key] }}</span>
        </button>
      </div>

      <div v-if="narrow" v-loading="loading" class="oq-list">
        <p v-if="!rows.length" class="oq-empty">{{ emptyText }}</p>
        <article v-for="(row, i) in rows" :key="String(row.caseId ?? i)" class="oq-item" @click="showDetail(row)">
          <header class="oq-item-head">
            <span class="rc-mono oq-item-id">{{ text(row.caseId) }}</span>
            <el-tag size="small" :type="statusType(row.caseStatus)">{{ text(row.caseStatusName) }}</el-tag>
          </header>
          <dl class="oq-item-grid">
            <div><dt>救援来源</dt><dd>{{ text(row.caseFromOrgName) }}</dd></div>
            <div><dt>车牌</dt><dd>{{ text(row.vehNo) }}</dd></div>
            <div><dt>用户</dt><dd>{{ text(row.userName) }} {{ row.userPhone ? text(row.userPhone) : '' }}</dd></div>
            <div><dt>地区</dt><dd>{{ regionOf(row) }}</dd></div>
            <div class="oq-item-wide"><dt>救援地址</dt><dd>{{ text(row.rescueAddress) }}</dd></div>
            <div><dt>救援项目</dt><dd>{{ text(row.rescueCategoryName) }}</dd></div>
            <div><dt>报案时间</dt><dd>{{ text(row.caseReptTime) }}</dd></div>
          </dl>
          <footer class="oq-item-ops">
            <el-button size="small" @click.stop="showDetail(row)">详情</el-button>
            <el-button size="small" type="primary" @click.stop="showUpload(row)">附件上传</el-button>
          </footer>
        </article>
      </div>

      <el-table
        v-else
        :data="rows"
        v-loading="loading"
        :empty-text="emptyText"
        border
        stripe
        size="small"
        style="flex:1"
        max-height="520"
        @row-click="showDetail"
      >
        <el-table-column type="index" width="60" :index="indexOffset" />
        <el-table-column prop="caseId" label="案例编号" width="130" show-overflow-tooltip />
        <el-table-column prop="caseStatusName" label="状态" width="130">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType(row.caseStatus)">{{ row.caseStatusName || '-' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="caseReptTime" label="报案时间" width="160" show-overflow-tooltip />
        <el-table-column prop="caseFromOrgName" label="救援来源" width="130" show-overflow-tooltip />
        <el-table-column prop="vehNo" label="车牌号" width="100" />
        <el-table-column prop="userName" label="用户" width="90" show-overflow-tooltip />
        <el-table-column prop="userPhone" label="手机" width="120" />
        <el-table-column label="地区" width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ regionOf(row) }}</template>
        </el-table-column>
        <el-table-column prop="rescueAddress" label="救援地址" min-width="180" show-overflow-tooltip />
        <el-table-column prop="rescueCategoryName" label="救援项目" width="110" show-overflow-tooltip />
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button link size="small" @click.stop="showDetail(row)">详情</el-button>
            <el-button link size="small" type="primary" @click.stop="showUpload(row)">附件上传</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="total > 0" class="oq-pager">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :page-sizes="[20, 50, 100]"
          :total="total"
          :pager-count="narrow ? 5 : 7"
          :layout="narrow ? 'prev, pager, next' : 'total, sizes, prev, pager, next'"
          background
          @current-change="load"
          @size-change="load(1)"
        />
      </div>
    </div>

    <!-- Detail Dialog -->
    <el-dialog v-model="detailVisible" title="案例详情" width="700px" destroy-on-close append-to-body>
      <pre class="oq-json rc-mono">{{ JSON.stringify(detailRow, null, 2) }}</pre>
    </el-dialog>

    <!-- Upload Dialog -->
    <el-dialog v-model="uploadVisible" title="附件上传 - 照片模板" width="820px" destroy-on-close append-to-body>
      <div v-if="uploadRow" class="mb-3 text-xs text-gray-500 dark:text-gray-400">
        案例: {{ uploadRow.caseId }} | companyId: {{ uploadRow.companyId ?? '-' }} |
        rescueCategory: {{ uploadRow.rescueCategory ?? '-' }} |
        rescueResult: {{ uploadRow.rescueResult ?? '-' }}
      </div>
      <el-table :data="sampleImages" v-loading="sampleLoading" border size="small" max-height="500">
        <el-table-column type="index" width="50" />
        <el-table-column label="模板名称" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ pictureLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="必传" width="70">
          <template #default="{ row }">{{ Number(row.requiredFlag) === 1 ? '是' : '否' }}</template>
        </el-table-column>
        <el-table-column label="示例图" width="120">
          <template #default="{ row }">
            <el-image
              v-if="pictureUrl(row)"
              :src="pictureUrl(row)"
              :preview-src-list="[pictureUrl(row)]"
              fit="cover"
              style="width:80px;height:60px;border-radius:4px"
            />
            <span v-else class="text-gray-400 text-xs">无</span>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="!sampleLoading && sampleImages.length === 0" class="text-center text-gray-400 dark:text-gray-500 dark:text-gray-400 text-sm py-6">
        暂无模板
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, shallowRef } from 'vue'
import { ElMessage, type CascaderOption } from 'element-plus'
import { taskApi } from '@/api/task'
import { ORDER_STATUSES } from '@/constants/rescue'

type Row = Record<string, unknown>

const narrow = ref(window.matchMedia('(max-width: 768px)').matches)
const filterOpen = ref(true)

function syncNarrow() {
  narrow.value = window.matchMedia('(max-width: 768px)').matches
}

onMounted(() => window.addEventListener('resize', syncNarrow))
onUnmounted(() => window.removeEventListener('resize', syncNarrow))

function text(value: unknown) {
  if (value == null || value === '') return '—'
  return String(value)
}

// ── 条件 ──

/** 平台按北京时间记报案日期；sv-SE 的日期格式就是 YYYY-MM-DD */
const today = () => new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' })
const defaults = () => ({ beginDate: today(), endDate: today(), region: [] as string[] })
const form = reactive(defaults())

/** 平台自己的省市区编码表；单独成包，进这个页面才下载 */
const regions = shallowRef<CascaderOption[]>([])
onMounted(async () => {
  regions.value = (await import('@/assets/regions.json')).default
})
/** 省、市、区都能选，点名字就选中 */
const REGION_PROPS = { checkStrictly: true, checkOnClickNode: true, showPrefix: false }

function regionText(codes: string[]) {
  let level: CascaderOption[] | undefined = regions.value
  return codes.map((code) => {
    const hit: CascaderOption | undefined = level?.find((r) => r.value === code)
    level = hit?.children as CascaderOption[] | undefined
    return hit?.label ?? code
  }).join(' / ')
}

/** 平台按状态码区间查，一个按钮就是一段 */
const CHIPS: { key: string; label: string; range?: [number, number] }[] = [
  { key: 'all', label: '全部' },
  { key: 'open', label: '未结束', range: [0, 25] },
  ...ORDER_STATUSES.map((s) => ({ key: String(s.value), label: s.label, range: [s.value, s.value] as [number, number] })),
]
const chip = ref('all')

// ── 查询 ──

/** 上一次查询用的条件：翻页按它，不受表单里改了一半的内容影响 */
const applied = ref<ReturnType<typeof defaults>>()
const rows = ref<Row[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const loading = ref(false)
const failed = ref('')
const counts = ref<Record<string, number>>({})

const indexOffset = computed(() => (page.value - 1) * pageSize.value + 1)
const appliedText = computed(() => {
  const c = applied.value ?? form
  return [c.beginDate === c.endDate ? c.beginDate : `${c.beginDate} 至 ${c.endDate}`, regionText(c.region ?? [])].filter(Boolean).join(' · ')
})
const emptyText = computed(() => {
  if (loading.value) return ' '
  if (failed.value) return failed.value
  if (!applied.value) return '点查询后，订单会列在这里'
  return applied.value.region.length > 1 ? '没有符合条件的订单。有些单平台只登记到省，可以只选省再查' : '没有符合条件的订单'
})

function fetchOrders(key: string, startRow: number, maxSize: number) {
  const { beginDate, endDate, region } = applied.value!
  const range = CHIPS.find((c) => c.key === key)?.range
  return taskApi.queryOrderManage({
    beginDate, endDate, startRow, maxSize,
    rescueProvinceCode: region[0] ?? '', rescueCityCode: region[1] ?? '', rescueCountyCode: region[2] ?? '',
    ...(range && { beginCaseStatus: range[0], endCaseStatus: range[1] }),
  })
}

// 连着点的时候，先发的可能后回：只认最后一次
let listSeq = 0
let countSeq = 0

async function load(to = page.value) {
  const mine = ++listSeq
  page.value = to
  loading.value = true
  failed.value = ''
  try {
    const r = await fetchOrders(chip.value, (to - 1) * pageSize.value, pageSize.value)
    if (mine !== listSeq) return
    rows.value = r.rows
    total.value = r.total
    counts.value[chip.value] = r.total
  } catch (e: any) {
    if (mine !== listSeq) return
    // 留着上一次的结果会被当成这次的
    rows.value = []
    total.value = 0
    failed.value = `没查成：${e?.response?.data?.msg || (e?.isAxiosError ? '网络断开或超时，请重试' : e?.message)}`
  } finally {
    if (mine === listSeq) loading.value = false
  }
}

/** 各状态有几单：每个状态查一次总数。只是辅助信息，查不到就不显示数字 */
async function loadCounts() {
  const mine = ++countSeq
  await Promise.all(CHIPS.filter((c) => c.key !== chip.value).map(async (c) => {
    try {
      const { total: n } = await fetchOrders(c.key, 0, 1)
      if (mine === countSeq) counts.value[c.key] = n
    } catch {
      // 不显示数字
    }
  }))
}

async function search(key = chip.value) {
  if (!form.beginDate || !form.endDate) return ElMessage.warning('请选择开始和结束日期')
  if (form.beginDate > form.endDate) return ElMessage.warning('开始日期不能晚于结束日期')
  form.region ??= []  // 清空后组件给的是 null
  chip.value = key
  applied.value = { ...form, region: [...form.region] }
  counts.value = {}
  countSeq++
  await load(1)
  if (failed.value) return
  loadCounts()
  if (narrow.value) await showResults()
}

function pick(key: string) {
  // 还没查过、上次没查成，或者表单改了还没点「查询」：按表单上写的整个重查
  if (failed.value || JSON.stringify(applied.value) !== JSON.stringify(form)) return search(key)
  chip.value = key
  return load(1)
}

function reset() {
  Object.assign(form, defaults())
  listSeq++
  countSeq++
  applied.value = undefined
  chip.value = 'all'
  page.value = 1
  rows.value = []
  total.value = 0
  counts.value = {}
  failed.value = ''
  loading.value = false
  filterOpen.value = true
}

/** 手机上查完收起条件，滚到结果 */
async function showResults() {
  filterOpen.value = false
  await nextTick()
  const target = document.querySelector('.oq-table-card')
  const scroller = document.querySelector('.content-main')
  if (target && scroller) {
    const top = target.getBoundingClientRect().top - scroller.getBoundingClientRect().top + scroller.scrollTop
    scroller.scrollTo({ top: Math.max(0, top - 8) })
  } else {
    target?.scrollIntoView({ block: 'start' })
  }
}

// ── 列表 ──

function statusType(status: unknown) {
  return ORDER_STATUSES.find((s) => s.value === Number(status))?.type ?? 'info'
}

/** 有些单平台只登记到省 */
function regionOf(row: Row) {
  return [row.rescueCityName || row.rescueProvinceName, row.rescueCountyName].filter(Boolean).join(' ') || '—'
}

const detailVisible = ref(false)
const detailRow = ref<unknown>(null)

function showDetail(row: unknown) {
  detailRow.value = row
  detailVisible.value = true
}

// ── 附件上传 ──

const uploadVisible = ref(false)
const sampleLoading = ref(false)
const sampleImages = ref<any[]>([])
const uploadRow = ref<any>(null)

function pictureLabel(row: Record<string, unknown>) {
  return text(row.pictureLabel ?? row.imageName)
}

function pictureUrl(row: Record<string, unknown>) {
  const url = row.pictureThumbnailUrl || row.pictureUrl || row.sampleImageUrl || row.imageUrl || row.url
  return url ? String(url) : ''
}

function asId(value: unknown): string | number | undefined {
  if (value == null || value === '') return undefined
  return typeof value === 'number' ? value : String(value)
}

function sampleCompanyId(row: Record<string, unknown>) {
  if (Number(row.rescueType) === 2) {
    return asId(row.caseToOrgId) ?? asId(row.companyId) ?? asId(row.caseFromOrgId)
  }
  return asId(row.companyId) ?? asId(row.caseFromOrgId)
}

async function showUpload(row: any) {
  uploadRow.value = row
  uploadVisible.value = true
  sampleImages.value = []
  const companyId = sampleCompanyId(row)
  const rescueCategory = asId(row?.rescueCategory)
  if (companyId == null || rescueCategory == null) {
    sampleLoading.value = false
    ElMessage.warning('这条订单没有来源机构或救援项目，无法查询照片模板')
    return
  }
  sampleLoading.value = true
  try {
    const data = await taskApi.getRescueSampleImage(
      companyId,
      rescueCategory,
      row?.rescueResult ?? '',
    ) as any
    if (Array.isArray(data)) {
      sampleImages.value = data
    } else if (data && typeof data === 'object') {
      const list = data.list ?? data.records ?? data.rows ?? data.data ?? data.detail ?? []
      sampleImages.value = Array.isArray(list) ? list : []
    } else {
      sampleImages.value = []
    }
  } catch {
    // error shown by axios interceptor
  } finally {
    sampleLoading.value = false
  }
}
</script>

<style scoped>
.oq { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.oq-filter-bar {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 12px 16px; font-size: 13px; color: var(--rc-text-2);
}
.oq-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }

.oq-filter { padding: 18px 20px; }
.oq-filter :deep(.el-form-item) { margin-bottom: 0; margin-right: 18px; }
.oq-filter :deep(.el-form) { display: flex; flex-wrap: wrap; row-gap: 12px; }
.oq-dates { display: flex; align-items: center; gap: 8px; color: var(--rc-text-2); }
.oq-dates :deep(.el-date-editor) { width: 140px; }
.oq-filter :deep(.oq-region) { width: 280px; }

.oq-table-card { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.oq-chips { display: flex; flex-wrap: wrap; gap: 8px; padding: 12px 16px; border-bottom: 1px solid var(--rc-border); }
.oq-chip {
  display: inline-flex; align-items: center; gap: 6px; flex: none; height: 32px; padding: 0 12px;
  border: 1px solid var(--rc-border-strong); border-radius: 999px; background: transparent;
  color: var(--rc-text-2); font: inherit; font-size: 13px; cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background-color 0.15s;
}
.oq-chip:hover { border-color: var(--rc-primary); color: var(--rc-primary); }
.oq-chip:focus-visible { outline: none; box-shadow: var(--rc-ring); }
.oq-chip.is-none { color: var(--rc-text-3); border-color: var(--rc-border); }
.oq-chip.is-on { background: var(--rc-primary); border-color: var(--rc-primary); color: var(--rc-on-accent); font-weight: 600; }
.oq-table-card :deep(.el-table) { flex: 1; }
.oq-pager { display: flex; justify-content: flex-end; padding: 12px 16px; border-top: 1px solid var(--rc-border); }

.oq-list { display: flex; flex-direction: column; gap: 10px; padding: 12px; }
.oq-empty { margin: 8px 4px 12px; text-align: center; color: var(--rc-text-3); font-size: 14px; }
.oq-item {
  border: 1px solid var(--rc-border);
  border-radius: var(--rc-radius-sm);
  padding: 12px;
  background: var(--rc-surface-2);
}
.oq-item-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.oq-item-id { font-weight: 700; color: var(--rc-text); word-break: break-all; }
.oq-item-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px 12px;
  margin: 12px 0 0;
}
.oq-item-wide { grid-column: 1 / -1; }
.oq-item-grid dt { font-size: 12px; color: var(--rc-text-3); margin-bottom: 2px; }
.oq-item-grid dd { margin: 0; font-size: 14px; color: var(--rc-text); word-break: break-word; }
.oq-item-ops { display: flex; justify-content: flex-end; gap: 8px; margin-top: 12px; }

.oq-json {
  font-size: 12px; line-height: 1.6;
  background: var(--rc-surface-2);
  border: 1px solid var(--rc-border);
  padding: 14px; border-radius: var(--rc-radius-sm);
  overflow: auto; max-height: 60vh;
  white-space: pre-wrap; word-break: break-all;
  color: var(--rc-text-2);
}

@media (max-width: 768px) {
  .oq { height: auto; min-height: 0; overflow: visible; }
  .oq-table-card { flex: none; min-height: 0; overflow: visible; }
  .oq-filter :deep(.el-form-item) { width: 100%; margin-right: 0; }
  .oq-dates { width: 100%; }
  .oq-dates :deep(.el-date-editor) { flex: 1; width: 0; }
  .oq-filter :deep(.oq-region) { width: 100%; }
  /* 一排放不下就左右滑，不占好几行 */
  .oq-chips { flex-wrap: nowrap; overflow-x: auto; scrollbar-width: none; }
  .oq-chip { height: 36px; }
  .oq-pager { justify-content: center; }
}
</style>

<style>
/* 下拉层挂在 body 上：手机上三列挤进一屏 */
@media (max-width: 768px) {
  .oq-region-pop .el-cascader-menu { min-width: 0; width: 31vw; }
  .oq-region-pop .el-cascader-node { padding: 0 18px 0 10px; }
  .oq-region-pop .el-cascader-node__label { padding: 0; }
}
</style>
