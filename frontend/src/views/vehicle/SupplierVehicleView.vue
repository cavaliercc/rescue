<template>
  <div class="sv">
    <!-- 页头 -->
    <div class="sv-head">
      <div>
        <span class="rc-eyebrow">SUPPLIER · 车辆管理</span>
        <h2 class="sv-title">供应商车辆</h2>
        <div class="sv-sup">{{ CURRENT_SUPPLIER.name }} · {{ CURRENT_SUPPLIER.province }}{{ CURRENT_SUPPLIER.city }}{{ CURRENT_SUPPLIER.district }}</div>
      </div>
      <div class="sv-head-ops">
        <el-button type="primary" plain @click="genVisible = true">
          <el-icon class="mr-1"><MagicStick /></el-icon>一键造数
        </el-button>
        <el-dropdown trigger="click" @command="onDataCommand">
          <el-button plain><el-icon><MoreFilled /></el-icon></el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="clear">清空本供应商车辆</el-dropdown-item>
              <el-dropdown-item command="reseed">恢复演示数据</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </div>

    <!-- 临期提醒（对应工作台的三张提醒卡） -->
    <div class="sv-reminders">
      <button
        v-for="card in reminderCards"
        :key="card.key"
        type="button"
        class="rc-card sv-remind"
        :class="`is-${card.tone}`"
        @click="jump(card)"
      >
        <div class="sv-remind-main">
          <div class="sv-remind-title">{{ card.title }}</div>
          <div class="sv-remind-desc">{{ card.desc }}</div>
        </div>
        <div class="sv-remind-num">
          <span class="rc-mono">{{ card.value }}</span>
          <span class="sv-remind-unit">辆</span>
          <el-icon class="sv-remind-arrow"><ArrowRight /></el-icon>
        </div>
      </button>
    </div>

    <!-- 子模块 -->
    <div class="rc-card sv-body">
      <el-tabs v-model="activeTab" class="sv-tabs">
        <el-tab-pane v-for="tab in TABS" :key="tab.key" :name="tab.key">
          <template #label>
            <span class="sv-tab-label">{{ tab.label }}<em class="sv-tab-count">{{ countOf(tab.key) }}</em></span>
          </template>
        </el-tab-pane>
      </el-tabs>

      <div v-if="soonMode" class="sv-soon">
        <span class="sv-soon-tag">{{ soonTitle }}</span>
        <span class="sv-soon-desc">已跨子页筛选出临期车辆，编辑并重新提交后即可更新有效期</span>
        <el-button link type="primary" size="small" @click="clearSoon">返回子页视图</el-button>
      </div>

      <!-- 查询条件 -->
      <div class="sv-filter">
        <el-form inline size="small" @submit.prevent>
          <el-form-item label="车牌号码">
            <el-input v-model="filter.plateNo" placeholder="请输入车牌号码" clearable style="width:170px" />
          </el-form-item>
          <el-form-item label="服务项目">
            <el-select v-model="filter.service" placeholder="请选择" clearable style="width:150px">
              <el-option v-for="s in SERVICE_ITEMS" :key="s" :label="s" :value="s" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="activeTab === 'expired'" label="过期类型">
            <el-select v-model="filter.expireType" style="width:130px">
              <el-option label="全部" value="all" />
              <el-option label="年检过期" value="inspection" />
              <el-option label="保单过期" value="policy" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button @click="resetFilter">重置</el-button>
          </el-form-item>
        </el-form>
        <el-button v-if="activeTab === 'not_updated' && !soonMode" type="primary" size="small" @click="openCreate">
          <el-icon class="mr-1"><Plus /></el-icon>新增
        </el-button>
      </div>

      <VehicleTable :rows="rows" :action-width="actionWidth" :empty-text="emptyText">
        <template #actions="{ row }">
          <template v-if="soonMode">
            <el-button link type="primary" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button link type="success" size="small" @click="submitRow(row)">提交审批</el-button>
          </template>
          <template v-else-if="activeTab === 'pending'">
            <el-button link type="primary" size="small" @click="openView(row)">查看</el-button>
          </template>
          <template v-else-if="activeTab === 'approved'">
            <el-button link type="primary" size="small" @click="openEdit(row)">修改</el-button>
          </template>
          <template v-else>
            <el-button link type="primary" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button link type="success" size="small" @click="submitRow(row)">提交审批</el-button>
            <el-button link type="danger" size="small" @click="removeRow(row)">删除</el-button>
          </template>
        </template>
      </VehicleTable>
    </div>

    <VehicleFormDialog
      v-model="formVisible"
      :vehicle="editing"
      :mode="formMode"
      :lock-basic="lockBasic"
      @submit="onFormSubmit"
    />
    <VehicleDetailDialog v-model="detailVisible" :vehicle="viewing" mode="view" />
    <VehicleGenDialog v-model="genVisible" :fixed-supplier-id="CURRENT_SUPPLIER.id" @generate="onGenerate" />
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import VehicleTable from '@/components/vehicle/VehicleTable.vue'
import VehicleFormDialog from '@/components/vehicle/VehicleFormDialog.vue'
import VehicleDetailDialog from '@/components/vehicle/VehicleDetailDialog.vue'
import VehicleGenDialog from '@/components/vehicle/VehicleGenDialog.vue'
import { CURRENT_SUPPLIER, SERVICE_ITEMS } from '@/constants/vehicle'
import { useVehicleStore } from '@/stores/vehicle'
import type { VehicleGenOptions, VehicleRecord } from '@/types/vehicle'
import { expiryOf, missingForSubmit } from '@/utils/vehicle'
import { blankVehicle } from '@/utils/vehicleMock'

type TabKey = 'not_updated' | 'pending' | 'rejected' | 'approved' | 'expired'

const TABS: Array<{ key: TabKey; label: string; empty: string }> = [
  { key: 'not_updated', label: '未更新', empty: '没有待补充资料的车辆，新增车辆也在这里录入' },
  { key: 'pending', label: '审批中', empty: '没有正在审批的车辆' },
  { key: 'rejected', label: '被退回', empty: '没有被退回的车辆' },
  { key: 'approved', label: '审批通过', empty: '没有审批通过且年检保单均正常的车辆' },
  { key: 'expired', label: '已过期', empty: '没有年检或保单过期的车辆' },
]

const store = useVehicleStore()
const route = useRoute()

const activeTab = ref<TabKey>('not_updated')
const filter = reactive({
  plateNo: '',
  service: '',
  expireType: 'all' as 'all' | 'inspection' | 'policy',
  /** 工作台提醒进来的「临期」筛选，跨子页生效 */
  soon: '' as '' | 'inspection' | 'policy',
})

const formVisible = ref(false)
const detailVisible = ref(false)
const genVisible = ref(false)
const formMode = ref<'create' | 'edit'>('create')
const editing = ref<VehicleRecord | null>(null)
const viewing = ref<VehicleRecord | null>(null)
const lockBasic = ref(false)

/** 工作台点提醒卡进来时带的 tab / 过期类型 */
watch(
  () => route.query,
  (q) => {
    const tab = q.tab as TabKey | undefined
    if (tab && TABS.some((t) => t.key === tab)) activeTab.value = tab
    const type = q.expireType as typeof filter.expireType | undefined
    if (type) filter.expireType = type
    const soon = q.soon as typeof filter.soon | undefined
    filter.soon = soon === 'inspection' || soon === 'policy' ? soon : ''
  },
  { immediate: true },
)

/** 临期模式：忽略子页归属，直接列出全部临期车辆（对应工作台的提醒列表） */
const soonMode = computed(() => filter.soon !== '')
const soonTitle = computed(() =>
  filter.soon === 'inspection' ? '年检即将过期（1个月）' : '保单即将过期（1个月）',
)

/**
 * 子页归属：「已过期」是算出来的，不是状态，所以过期车辆从「未更新 / 审批通过」里移出去，
 * 统一归到「已过期」；审批中、被退回的车辆留在原子页（流程还没走完）。
 */
function inTab(v: VehicleRecord, tab: TabKey): boolean {
  const expired = expiryOf(v).expired
  if (tab === 'expired') return expired
  if (tab === 'not_updated') return v.approvalStatus === 'not_updated' && !expired
  if (tab === 'approved') return v.approvalStatus === 'approved' && !expired
  return v.approvalStatus === tab
}

function countOf(tab: TabKey): number {
  return store.ownVehicles.filter((v) => inTab(v, tab)).length
}

const rows = computed(() =>
  store.ownVehicles.filter((v) => {
    if (soonMode.value) {
      const e = expiryOf(v)
      if (filter.soon === 'inspection' && !e.inspectionSoon) return false
      if (filter.soon === 'policy' && !e.policySoon) return false
    } else if (!inTab(v, activeTab.value)) {
      return false
    }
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

const emptyText = computed(() =>
  soonMode.value
    ? '没有 1 个月内到期的车辆'
    : TABS.find((t) => t.key === activeTab.value)?.empty ?? '',
)
const actionWidth = computed(() => {
  if (soonMode.value) return 130
  return activeTab.value === 'pending' || activeTab.value === 'approved' ? 80 : 190
})

const reminderCards = computed(() => [
  {
    key: 'inspection',
    title: '年检即将过期（1个月）',
    desc: '请及时更新年检有效期及附件',
    value: store.reminders.inspectionSoon,
    tone: 'warning',
    soon: 'inspection' as const,
    tab: '' as TabKey | '',
  },
  {
    key: 'policy',
    title: '保单即将过期（1个月）',
    desc: '请及时更新保单有效期及附件',
    value: store.reminders.policySoon,
    tone: 'warning',
    soon: 'policy' as const,
    tab: '' as TabKey | '',
  },
  {
    key: 'notUpdated',
    title: '车辆信息未更新',
    desc: '请补充车辆基础信息、证照及相关附件',
    value: store.reminders.notUpdated,
    tone: 'danger',
    soon: '' as const,
    tab: 'not_updated' as TabKey | '',
  },
])

function jump(card: { tab: TabKey | ''; soon: '' | 'inspection' | 'policy' }) {
  filter.plateNo = ''
  filter.service = ''
  filter.soon = card.soon
  if (card.tab) activeTab.value = card.tab
}

function clearSoon() {
  filter.soon = ''
}

function resetFilter() {
  filter.plateNo = ''
  filter.service = ''
  filter.expireType = 'all'
  filter.soon = ''
}

function openCreate() {
  editing.value = blankVehicle(store.seq, CURRENT_SUPPLIER)
  formMode.value = 'create'
  lockBasic.value = false
  formVisible.value = true
}

function openEdit(row: VehicleRecord) {
  editing.value = row
  formMode.value = 'edit'
  // 审批通过的车辆：基本信息不可改，只能更新保单 / 年检 / 附件
  lockBasic.value = row.approvalStatus === 'approved'
  formVisible.value = true
}

function openView(row: VehicleRecord) {
  viewing.value = row
  detailVisible.value = true
}

function onFormSubmit(vehicle: VehicleRecord, action: 'draft' | 'submit') {
  const isNew = formMode.value === 'create'
  if (isNew) store.addVehicle(vehicle)
  else store.updateVehicle(vehicle)

  if (action === 'submit') {
    store.submitForApproval(vehicle.id)
    ElMessage.success('已提交审批，请在「审批中」子页查看')
    activeTab.value = 'pending'
  } else {
    ElMessage.success(isNew ? '已保存到「未更新」' : '已保存')
    activeTab.value = 'not_updated'
  }
  formVisible.value = false
}

function submitRow(row: VehicleRecord) {
  const missing = missingForSubmit(row)
  if (missing.length) {
    ElMessage.warning(`资料不全，请先补充：${missing.join('、')}`)
    openEdit(row)
    return
  }
  store.submitForApproval(row.id)
  ElMessage.success('已提交审批')
  activeTab.value = 'pending'
}

async function removeRow(row: VehicleRecord) {
  try {
    await ElMessageBox.confirm(`确认删除车辆 ${row.plateNo}（${row.vehicleNo}）？`, '删除确认', { type: 'warning' })
  } catch {
    return
  }
  store.removeVehicle(row.id)
  ElMessage.success('已删除')
}

function onGenerate(opts: VehicleGenOptions) {
  const n = store.generate({ ...opts, supplierId: CURRENT_SUPPLIER.id })
  genVisible.value = false
  ElMessage.success(`已生成 ${n} 条车辆数据`)
}

async function onDataCommand(command: string) {
  if (command === 'clear') {
    try {
      await ElMessageBox.confirm('将清空本供应商名下全部车辆，确认继续？', '清空确认', { type: 'warning' })
    } catch {
      return
    }
    store.clearAll(CURRENT_SUPPLIER.id)
    ElMessage.success('已清空')
    return
  }
  if (command === 'reseed') {
    try {
      await ElMessageBox.confirm('将清空全部车辆并重新生成演示数据，确认继续？', '恢复确认', { type: 'warning' })
    } catch {
      return
    }
    store.clearAll()
    store.reseed()
    ElMessage.success('已恢复演示数据')
  }
}
</script>

<style scoped>
.sv { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.sv-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.sv-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.sv-sup { font-size: 12px; color: var(--rc-text-3); margin-top: 4px; }
.sv-head-ops { display: flex; gap: 8px; }
.mr-1 { margin-right: 4px; }

.sv-reminders { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; }
.sv-remind {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 14px 16px; cursor: pointer; text-align: left;
  border-left: 3px solid var(--rc-border-strong);
  transition: transform 0.2s var(--rc-ease), box-shadow 0.2s var(--rc-ease);
}
.sv-remind:hover { transform: translateY(-2px); box-shadow: var(--rc-shadow-lg); }
.sv-remind.is-warning { border-left-color: var(--rc-warning); }
.sv-remind.is-danger { border-left-color: var(--rc-danger); }
.sv-remind-title { font-size: 13px; font-weight: 700; color: var(--rc-text); }
.sv-remind-desc { font-size: 11.5px; color: var(--rc-text-3); margin-top: 4px; }
.sv-remind-num { display: flex; align-items: baseline; gap: 2px; color: var(--rc-text); }
.sv-remind-num .rc-mono { font-size: 22px; font-weight: 800; }
.sv-remind-unit { font-size: 12px; color: var(--rc-text-3); }
.sv-remind-arrow { margin-left: 4px; color: var(--rc-text-3); }

.sv-body { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.sv-tabs { padding: 0 16px; }
.sv-tabs :deep(.el-tabs__header) { margin-bottom: 0; }
.sv-tab-label { display: inline-flex; align-items: center; gap: 6px; }
.sv-tab-count {
  font-style: normal; font-size: 11px; font-weight: 700; line-height: 1;
  padding: 2px 6px; border-radius: 999px;
  background: var(--rc-surface-3); color: var(--rc-text-3);
}
.sv-soon {
  display: flex; align-items: center; gap: 10px;
  padding: 10px 16px; border-top: 1px solid var(--rc-border);
  background: var(--rc-warning-soft);
}
.sv-soon-tag { font-size: 13px; font-weight: 700; color: var(--rc-warning); }
.sv-soon-desc { flex: 1; font-size: 12px; color: var(--rc-text-3); }

.sv-filter {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 14px 16px 2px; border-bottom: 1px solid var(--rc-border);
}
.sv-filter :deep(.el-form-item) { margin-bottom: 12px; }
</style>
