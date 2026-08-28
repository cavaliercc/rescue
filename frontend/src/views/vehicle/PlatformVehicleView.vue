<template>
  <div class="pv">
    <!-- 页头 -->
    <div class="pv-head">
      <div>
        <span class="rc-eyebrow">PLATFORM · 车辆审批</span>
        <h2 class="pv-title">平台车辆管理</h2>
        <div class="pv-sub">供应商经理：{{ CURRENT_MANAGER }} · 按所辖区域查看全部供应商车辆</div>
      </div>
      <div class="pv-head-ops">
        <el-button type="primary" plain @click="genVisible = true">
          <el-icon class="mr-1"><MagicStick /></el-icon>一键造数
        </el-button>
      </div>
    </div>

    <!-- 概览（对应供应商经理工作台的「待审批车辆」模块） -->
    <div class="pv-stats">
      <button
        v-for="s in stats"
        :key="s.key"
        type="button"
        class="rc-card pv-stat"
        :class="{ 'is-active': activeTab === s.tab }"
        @click="activeTab = s.tab"
      >
        <span class="pv-stat-label">{{ s.label }}</span>
        <span class="pv-stat-value rc-mono" :class="`is-${s.tone}`">{{ s.value }}</span>
      </button>
    </div>

    <div class="rc-card pv-body">
      <el-tabs v-model="activeTab" class="pv-tabs">
        <el-tab-pane v-for="tab in TABS" :key="tab.key" :name="tab.key">
          <template #label>
            <span class="pv-tab-label">{{ tab.label }}<em class="pv-tab-count">{{ countOf(tab.key) }}</em></span>
          </template>
        </el-tab-pane>
      </el-tabs>

      <!-- 查询条件：供应商（省市区 + 名称）、车牌号码、服务项目 -->
      <div class="pv-filter">
        <el-form inline size="small" @submit.prevent>
          <el-form-item label="供应商">
            <el-cascader
              v-model="filter.region"
              :options="regionOptions"
              :props="{ checkStrictly: true }"
              placeholder="请选择省市区"
              clearable
              style="width:220px"
            />
          </el-form-item>
          <el-form-item>
            <el-select v-model="filter.supplierId" placeholder="请选择供应商" clearable filterable style="width:230px">
              <el-option v-for="s in supplierOptions" :key="s.id" :label="s.name" :value="s.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="车牌号码">
            <el-input v-model="filter.plateNo" placeholder="请输入车牌号码" clearable style="width:150px" />
          </el-form-item>
          <el-form-item label="服务项目">
            <el-select v-model="filter.service" placeholder="请选择" clearable style="width:130px">
              <el-option v-for="s in SERVICE_ITEMS" :key="s" :label="s" :value="s" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="activeTab === 'expired'" label="过期类型">
            <el-select v-model="filter.expireType" style="width:120px">
              <el-option label="全部" value="all" />
              <el-option label="年检过期" value="inspection" />
              <el-option label="保单过期" value="policy" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button @click="resetFilter">重置</el-button>
          </el-form-item>
        </el-form>
      </div>

      <VehicleTable :rows="rows" show-supplier :action-width="actionWidth" :empty-text="emptyText">
        <template #actions="{ row }">
          <el-button v-if="activeTab === 'pending'" link type="primary" size="small" @click="openApprove(row)">审批</el-button>
          <template v-else>
            <el-button link type="primary" size="small" @click="openView(row)">查看</el-button>
            <template v-if="activeTab !== 'rejected'">
              <el-button link :type="row.disabled ? 'success' : 'warning'" size="small" @click="toggleDisable(row)">
                {{ row.disabled ? '启用' : '禁用' }}
              </el-button>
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
    <VehicleGenDialog v-model="genVisible" @generate="onGenerate" />
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import VehicleTable from '@/components/vehicle/VehicleTable.vue'
import VehicleDetailDialog from '@/components/vehicle/VehicleDetailDialog.vue'
import VehicleGenDialog from '@/components/vehicle/VehicleGenDialog.vue'
import { CURRENT_MANAGER, SERVICE_ITEMS, SUPPLIERS } from '@/constants/vehicle'
import { useVehicleStore } from '@/stores/vehicle'
import type { VehicleGenOptions, VehicleRecord } from '@/types/vehicle'
import { expiryOf } from '@/utils/vehicle'

type TabKey = 'pending' | 'rejected' | 'approved' | 'not_updated' | 'expired'

const TABS: Array<{ key: TabKey; label: string; empty: string }> = [
  { key: 'pending', label: '待审批', empty: '没有待审批的车辆申请' },
  { key: 'rejected', label: '被退回', empty: '没有被退回的车辆申请' },
  { key: 'approved', label: '审批通过', empty: '没有审批通过且年检保单均正常的车辆' },
  { key: 'not_updated', label: '未更新', empty: '没有资料未更新的车辆' },
  { key: 'expired', label: '已过期', empty: '没有年检或保单过期的车辆' },
]

const store = useVehicleStore()
const route = useRoute()

const activeTab = ref<TabKey>('pending')
const filter = reactive({
  region: [] as string[],
  supplierId: '',
  plateNo: '',
  service: '',
  expireType: 'all' as 'all' | 'inspection' | 'policy',
})

const detailVisible = ref(false)
const genVisible = ref(false)
const detailMode = ref<'approve' | 'view'>('approve')
const current = ref<VehicleRecord | null>(null)

watch(
  () => route.query,
  (q) => {
    const tab = q.tab as TabKey | undefined
    if (tab && TABS.some((t) => t.key === tab)) activeTab.value = tab
    const type = q.expireType as typeof filter.expireType | undefined
    if (type) filter.expireType = type
  },
  { immediate: true },
)

/** 省 → 市 → 区 级联，数据来自静态供应商名录 */
const regionOptions = computed(() => {
  const provinces = new Map<string, Map<string, Set<string>>>()
  SUPPLIERS.forEach((s) => {
    if (!provinces.has(s.province)) provinces.set(s.province, new Map())
    const cities = provinces.get(s.province)!
    if (!cities.has(s.city)) cities.set(s.city, new Set())
    cities.get(s.city)!.add(s.district)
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

/** 供应商下拉跟随省市区收窄 */
const supplierOptions = computed(() =>
  SUPPLIERS.filter((s) => matchRegion(s.province, s.city, s.district)),
)

function matchRegion(province: string, city: string, district: string): boolean {
  const [p, c, d] = filter.region
  if (p && p !== province) return false
  if (c && c !== city) return false
  if (d && d !== district) return false
  return true
}

// 省市区改了以后，已选供应商可能不在范围内了
watch(
  () => filter.region.join('/'),
  () => {
    if (filter.supplierId && !supplierOptions.value.some((s) => s.id === filter.supplierId)) {
      filter.supplierId = ''
    }
  },
)

/** 与供应商侧同一套归属规则：已过期从「未更新 / 审批通过」移出，统一进「已过期」 */
function inTab(v: VehicleRecord, tab: TabKey): boolean {
  const expired = expiryOf(v).expired
  if (tab === 'expired') return expired
  if (tab === 'not_updated') return v.approvalStatus === 'not_updated' && !expired
  if (tab === 'approved') return v.approvalStatus === 'approved' && !expired
  return v.approvalStatus === tab
}

function countOf(tab: TabKey): number {
  return store.vehicles.filter((v) => inTab(v, tab)).length
}

const rows = computed(() =>
  store.vehicles.filter((v) => {
    if (!inTab(v, activeTab.value)) return false
    if (!matchRegion(v.supplier.province, v.supplier.city, v.supplier.district)) return false
    if (filter.supplierId && v.supplier.id !== filter.supplierId) return false
    if (filter.plateNo && !v.plateNo.toUpperCase().includes(filter.plateNo.toUpperCase())) return false
    if (filter.service && !v.serviceItems.includes(filter.service)) return false
    if (activeTab.value === 'expired' && filter.expireType !== 'all') {
      const e = expiryOf(v)
      if (filter.expireType === 'inspection' && !e.inspectionExpired) return false
      if (filter.expireType === 'policy' && !e.policyExpired) return false
    }
    return true
  }),
)

const emptyText = computed(() => TABS.find((t) => t.key === activeTab.value)?.empty ?? '')
const actionWidth = computed(() =>
  activeTab.value === 'pending' ? 74 : activeTab.value === 'rejected' ? 74 : 158,
)

const stats = computed(() => [
  { key: 'pending', label: '待审批车辆', value: countOf('pending'), tone: 'primary', tab: 'pending' as TabKey },
  { key: 'expired', label: '已过期车辆', value: countOf('expired'), tone: 'danger', tab: 'expired' as TabKey },
  { key: 'not_updated', label: '资料未更新', value: countOf('not_updated'), tone: 'warning', tab: 'not_updated' as TabKey },
  { key: 'approved', label: '正常在册', value: countOf('approved'), tone: 'success', tab: 'approved' as TabKey },
])

function resetFilter() {
  filter.region = []
  filter.supplierId = ''
  filter.plateNo = ''
  filter.service = ''
  filter.expireType = 'all'
}

function openApprove(row: VehicleRecord) {
  current.value = row
  detailMode.value = 'approve'
  detailVisible.value = true
}

function openView(row: VehicleRecord) {
  current.value = row
  detailMode.value = 'view'
  detailVisible.value = true
}

function onApprove(id: string, remark: string) {
  store.approve(id, remark)
  detailVisible.value = false
  ElMessage.success('审批通过')
}

function onReject(id: string, reason: string) {
  store.reject(id, reason)
  detailVisible.value = false
  ElMessage.success('已退回供应商')
}

function toggleDisable(row: VehicleRecord) {
  store.setDisabled(row.id, !row.disabled)
  ElMessage.success(row.disabled ? '已启用' : '已禁用')
}

async function removeRow(row: VehicleRecord) {
  try {
    await ElMessageBox.confirm(
      `确认删除 ${row.supplier.name} 的车辆 ${row.plateNo}（${row.vehicleNo}）？`,
      '删除确认',
      { type: 'warning' },
    )
  } catch {
    return
  }
  store.removeVehicle(row.id)
  ElMessage.success('已删除')
}

function onGenerate(opts: VehicleGenOptions) {
  const n = store.generate(opts)
  genVisible.value = false
  ElMessage.success(`已生成 ${n} 条车辆数据`)
}
</script>

<style scoped>
.pv { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.pv-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.pv-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.pv-sub { font-size: 12px; color: var(--rc-text-3); margin-top: 4px; }
.mr-1 { margin-right: 4px; }

.pv-stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; }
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
.pv-tab-label { display: inline-flex; align-items: center; gap: 6px; }
.pv-tab-count {
  font-style: normal; font-size: 11px; font-weight: 700; line-height: 1;
  padding: 2px 6px; border-radius: 999px;
  background: var(--rc-surface-3); color: var(--rc-text-3);
}
.pv-filter { padding: 14px 16px 2px; border-bottom: 1px solid var(--rc-border); }
.pv-filter :deep(.el-form-item) { margin-bottom: 12px; }
</style>
