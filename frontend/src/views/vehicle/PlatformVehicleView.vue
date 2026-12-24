<template>
  <div class="pv">
    <div class="pv-head">
      <div>
        <span class="rc-eyebrow">PLATFORM · 车辆审批</span>
        <h2 class="pv-title">平台车辆管理</h2>
        <div class="pv-sub">数据来自 SOS 平台 · {{ operatorName }}</div>
      </div>
      <div class="pv-head-ops">
        <el-button :loading="loading" @click="reload">
          <el-icon class="mr-1"><Refresh /></el-icon>刷新
        </el-button>
      </div>
    </div>

    <div class="pv-stats">
      <button
        v-for="s in stats"
        :key="s.key"
        type="button"
        class="rc-card pv-stat"
        :class="{ 'is-active': activeTab === s.tab }"
        @click="switchTab(s.tab)"
      >
        <span class="pv-stat-label">{{ s.label }}</span>
        <span class="pv-stat-value rc-mono" :class="`is-${s.tone}`">{{ s.value }}</span>
      </button>
    </div>

    <div class="rc-card pv-body">
      <el-tabs :model-value="activeTab" class="pv-tabs" @update:model-value="switchTab($event as TabKey)">
        <el-tab-pane v-for="tab in TABS" :key="tab.key" :name="tab.key" :label="tab.label" />
      </el-tabs>

      <div class="pv-filter">
        <el-form inline size="small" @submit.prevent="query">
          <el-form-item label="供应商">
            <el-cascader
              v-model="filter.region"
              :options="regionOptions"
              :props="{ checkStrictly: true }"
              placeholder="请选择省市区"
              clearable
              style="width:210px"
            />
          </el-form-item>
          <el-form-item>
            <el-select v-model="filter.companyId" placeholder="请选择供应商" clearable filterable style="width:230px">
              <el-option
                v-for="c in supplierOptions"
                :key="c.companyId"
                :label="c.companyName"
                :value="c.companyId"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="车牌号码">
            <el-input v-model="filter.vehNo" placeholder="请输入车牌号码" clearable style="width:150px" />
          </el-form-item>
          <el-form-item label="服务项目">
            <el-select v-model="filter.rescueCategory" placeholder="请选择" clearable filterable style="width:140px">
              <el-option v-for="c in store.categories" :key="c.value" :label="c.label" :value="c.value" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="activeTab === 'expired'" label="过期类型">
            <el-select v-model="filter.expireType" style="width:120px">
              <el-option label="全部" value="" />
              <el-option label="年检过期" :value="EXPIRE_INSPECTION" />
              <el-option label="保单过期" :value="EXPIRE_POLICY" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="loading" @click="query">搜索</el-button>
            <el-button @click="resetFilter">重置</el-button>
          </el-form-item>
        </el-form>
      </div>

      <VehicleTable
        v-model:page="page"
        v-model:page-size="pageSize"
        :rows="rows"
        :total="total"
        :loading="loading"
        show-supplier
        :action-width="actionWidth"
        :empty-text="emptyText"
      >
        <template #actions="{ row }">
          <el-button v-if="activeTab === 'pending'" link type="primary" size="small" @click="openApprove(row)">审批</el-button>
          <template v-else>
            <el-button link type="primary" size="small" @click="openView(row)">查看</el-button>
            <template v-if="activeTab !== 'rejected'">
              <el-button link type="warning" size="small" @click="toggleDisable(row)">禁用/启用</el-button>
              <el-button link type="danger" size="small" @click="removeRow(row)">删除</el-button>
            </template>
          </template>
        </template>
      </VehicleTable>
    </div>

    <VehicleDetailDialog
      v-model="detailVisible"
      :vehicle="current"
      :mode="detailMode"
      @approve="onApprove"
      @reject="onReject"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import VehicleTable from '@/components/vehicle/VehicleTable.vue'
import VehicleDetailDialog from '@/components/vehicle/VehicleDetailDialog.vue'
import { vehicleApi } from '@/api/vehicle'
import { useVehicleStore } from '@/stores/vehicle'
import type { VehicleRecord } from '@/types/vehicle'
import {
  APPROVE_PASS, APPROVE_REJECT, EXPIRE_ALL, EXPIRE_INSPECTION, EXPIRE_POLICY,
  LOCAL_TO_APPROVE_STATUS, toRecord,
} from '@/utils/vehicleMapper'

type TabKey = 'pending' | 'rejected' | 'approved' | 'not_updated' | 'expired'

const TABS: Array<{ key: TabKey; label: string; empty: string }> = [
  { key: 'pending', label: '待审批', empty: '没有待审批的车辆申请' },
  { key: 'rejected', label: '被退回', empty: '没有被退回的车辆申请' },
  { key: 'approved', label: '审批通过', empty: '没有审批通过的车辆' },
  { key: 'not_updated', label: '未更新', empty: '没有资料未更新的车辆' },
  { key: 'expired', label: '已过期', empty: '没有年检或保单过期的车辆' },
]

const store = useVehicleStore()
const route = useRoute()

const activeTab = ref<TabKey>('pending')
const rows = ref<VehicleRecord[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const loading = ref(false)

const filter = reactive({
  region: [] as string[],
  companyId: undefined as number | undefined,
  vehNo: '',
  rescueCategory: '' as string,
  expireType: '' as string,
})

const detailVisible = ref(false)
const detailMode = ref<'approve' | 'view'>('approve')
const current = ref<VehicleRecord | null>(null)

const operatorName = computed(() =>
  store.companies.length ? `可见 ${store.companies.length} 家救援公司` : '按所辖区域查看全部供应商车辆',
)

const emptyText = computed(() => TABS.find((t) => t.key === activeTab.value)?.empty ?? '')
const actionWidth = computed(() =>
  activeTab.value === 'pending' || activeTab.value === 'rejected' ? 74 : 190,
)

/** 省 → 市 → 区，数据来自 rescueCompanyList */
const regionOptions = computed(() => {
  const provinces = new Map<string, Map<string, Set<string>>>()
  store.companies.forEach((c) => {
    if (!c.provinceName) return
    if (!provinces.has(c.provinceName)) provinces.set(c.provinceName, new Map())
    const cities = provinces.get(c.provinceName)!
    if (!c.cityName) return
    if (!cities.has(c.cityName)) cities.set(c.cityName, new Set())
    if (c.countyName) cities.get(c.cityName)!.add(c.countyName)
  })
  return [...provinces].map(([province, cities]) => ({
    value: province,
    label: province,
    children: [...cities].map(([city, districts]) => ({
      value: city,
      label: city,
      children: [...districts].map((d) => ({ value: d, label: d })),
    })),
  }))
})

const supplierOptions = computed(() => {
  const [p, c, d] = filter.region
  return store.companies.filter(
    (s) => (!p || s.provinceName === p) && (!c || s.cityName === c) && (!d || s.countyName === d),
  )
})

watch(
  () => filter.region.join('/'),
  () => {
    if (filter.companyId && !supplierOptions.value.some((s) => s.companyId === filter.companyId)) {
      filter.companyId = undefined
    }
  },
)

const stats = computed(() => [
  { key: 'pending', label: '待审批车辆', value: store.reminders.pendingAll, tone: 'primary', tab: 'pending' as TabKey },
  { key: 'inspection', label: '年检临期', value: store.reminders.inspectionSoon, tone: 'warning', tab: 'expired' as TabKey },
  { key: 'policy', label: '保单临期', value: store.reminders.policySoon, tone: 'warning', tab: 'expired' as TabKey },
  { key: 'not_updated', label: '资料未更新', value: store.reminders.notUpdated, tone: 'danger', tab: 'not_updated' as TabKey },
])

/**
 * 子页 → 查询条件。「已过期」不是 approveStatus，而是平台的 expireType 标记，
 * 所以那一页不带 approveStatus，只按 expireType 过滤（不选类型时年检、保单各取一次再合并）。
 */
function buildQuery(expireType?: string) {
  const q: Record<string, unknown> = {
    startRow: (page.value - 1) * pageSize.value,
    maxSize: pageSize.value,
  }
  if (activeTab.value === 'expired') {
    // 平台原生支持 expireType=3（全部过期）
    q.expireType = Number(expireType || EXPIRE_ALL)
  } else {
    q.approveStatus = LOCAL_TO_APPROVE_STATUS[activeTab.value]
  }
  if (filter.companyId) q.companyId = filter.companyId
  if (filter.vehNo) q.vehNo = filter.vehNo
  if (filter.rescueCategory) q.rescueCategory = filter.rescueCategory
  return q
}

/** 连着切子页、翻页时，先发的可能后回：只认最后一次。操作按钮是按子页给的，数据不能串 */
let seq = 0

async function fetchList() {
  const mine = ++seq
  loading.value = true
  try {
    const res = await vehicleApi.listByManage(buildQuery(filter.expireType))
    if (mine !== seq) return
    rows.value = (res.list || []).map(toRecord)
    total.value = res.totalNum || 0
  } catch {
    if (mine !== seq) return
    rows.value = []
    total.value = 0
  } finally {
    if (mine === seq) loading.value = false
  }
}

function query() {
  page.value = 1
  fetchList()
}

function switchTab(tab: TabKey) {
  activeTab.value = tab
  page.value = 1
  fetchList()
}

function resetFilter() {
  filter.region = []
  filter.companyId = undefined
  filter.vehNo = ''
  filter.rescueCategory = ''
  filter.expireType = ''
  query()
}

watch([page, pageSize], fetchList)
watch(() => filter.expireType, query)

async function reload() {
  await Promise.all([store.loadReminders(), fetchList()])
}

onMounted(async () => {
  const tab = route.query.tab as TabKey | undefined
  if (tab && TABS.some((t) => t.key === tab)) activeTab.value = tab
  await Promise.all([store.loadDicts(), store.loadCompanies(), store.loadReminders()])
  await fetchList()
})

/** 列表返回的记录没有 policyList 之外的附件，审批弹窗要看证照，得再取一次详情 */
async function openWithDetail(row: VehicleRecord, mode: 'approve' | 'view') {
  current.value = row
  detailMode.value = mode
  detailVisible.value = true
  try {
    const res = await vehicleApi.detail(row.vehId ?? row.id)
    if (res?.detail) current.value = toRecord(res.detail)
  } catch {
    // 详情失败就用列表里的数据先顶着
  }
}

const openApprove = (row: VehicleRecord) => openWithDetail(row, 'approve')
const openView = (row: VehicleRecord) => openWithDetail(row, 'view')

async function onApprove(id: string, remark: string) {
  try {
    await vehicleApi.approve({ vehId: id, approveStatus: APPROVE_PASS, rejectReason: remark })
    ElMessage.success('审批通过')
    detailVisible.value = false
    await reload()
  } catch {
    // 报错由 axios 拦截器提示
  }
}

async function onReject(id: string, reason: string) {
  try {
    await vehicleApi.approve({ vehId: id, approveStatus: APPROVE_REJECT, rejectReason: reason })
    ElMessage.success('已退回供应商')
    detailVisible.value = false
    await reload()
  } catch {
    // 同上
  }
}

async function toggleDisable(row: VehicleRecord) {
  let action: '禁用' | '启用'
  try {
    const res = await ElMessageBox.confirm(
      `车辆 ${row.plateNo}（${row.vehicleNo}）要禁用还是启用？`,
      '状态变更',
      { confirmButtonText: '禁用', cancelButtonText: '启用', distinguishCancelAndClose: true, type: 'warning' },
    )
    action = res === 'confirm' ? '禁用' : '启用'
  } catch (e) {
    if (e === 'cancel') action = '启用'
    else return
  }
  try {
    const id = row.vehId ?? row.id
    await (action === '禁用' ? vehicleApi.disable(id) : vehicleApi.enable(id))
    ElMessage.success(`已${action}`)
    await fetchList()
  } catch {
    // 同上
  }
}

async function removeRow(row: VehicleRecord) {
  try {
    await ElMessageBox.confirm(
      `确认删除 ${row.supplier.name} 的车辆 ${row.plateNo}？该操作会写入 SOS 平台。`,
      '删除确认',
      { type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await vehicleApi.remove(row.vehId ?? row.id)
    ElMessage.success('已删除')
    await reload()
  } catch {
    // 同上
  }
}
</script>

<style scoped>
.pv { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.pv-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.pv-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.pv-sub { font-size: 12px; color: var(--rc-text-3); margin-top: 4px; }
.mr-1 { margin-right: 4px; }

.pv-stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; }
@media (max-width: 768px) {
  .pv-stats { grid-template-columns: 1fr 1fr; }
}
.pv-stat {
  display: flex; align-items: center; justify-content: space-between;
  padding: 14px 18px; cursor: pointer; text-align: left;
  transition: transform 0.2s var(--rc-ease), box-shadow 0.2s var(--rc-ease);
}
.pv-stat:hover { transform: translateY(-2px); box-shadow: var(--rc-shadow-lg); }
.pv-stat.is-active { box-shadow: var(--rc-ring); }
.pv-stat-label { font-size: 13px; color: var(--rc-text-2); font-weight: 600; }
.pv-stat-value { font-size: 24px; font-weight: 800; }
.pv-stat-value.is-primary { color: var(--rc-primary); }
.pv-stat-value.is-danger { color: var(--rc-danger); }
.pv-stat-value.is-warning { color: var(--rc-warning); }
.pv-stat-value.is-success { color: var(--rc-success); }

.pv-body { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.pv-tabs { padding: 0 16px; }
.pv-tabs :deep(.el-tabs__header) { margin-bottom: 0; }
.pv-filter { padding: 14px 16px 2px; border-bottom: 1px solid var(--rc-border); }
.pv-filter :deep(.el-form-item) { margin-bottom: 12px; }
</style>
