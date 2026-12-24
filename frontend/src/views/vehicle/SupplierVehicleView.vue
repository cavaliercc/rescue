<template>
  <div class="sv">
    <div class="sv-head">
      <div>
        <span class="rc-eyebrow">SUPPLIER · 车辆管理</span>
        <h2 class="sv-title">供应商车辆</h2>
        <div class="sv-sup">
          <span>当前供应商</span>
          <el-select
            v-model="companyId"
            filterable
            placeholder="请选择供应商"
            size="small"
            style="width:260px"
            @change="onCompanyChange"
          >
            <el-option v-for="c in store.companies" :key="c.companyId" :label="c.companyName" :value="c.companyId" />
          </el-select>
          <span class="sv-hint">登录的是运营坐席，需指定以哪个供应商的身份查看</span>
        </div>
      </div>
      <div class="sv-head-ops">
        <el-button type="primary" plain @click="genVisible = true">
          <el-icon class="mr-1"><MagicStick /></el-icon>一键造数
        </el-button>
        <el-button :loading="loading" @click="reload">
          <el-icon class="mr-1"><Refresh /></el-icon>刷新
        </el-button>
      </div>
    </div>

    <!-- 临期提醒：数量来自 expireReminder/count，点开走各自的专用列表接口 -->
    <div class="sv-reminders">
      <button
        v-for="card in reminderCards"
        :key="card.key"
        type="button"
        class="rc-card sv-remind"
        :class="[`is-${card.tone}`, { 'is-active': soonMode === card.soon && card.soon }]"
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

    <div class="rc-card sv-body">
      <el-tabs :model-value="activeTab" class="sv-tabs" @update:model-value="switchTab($event as TabKey)">
        <el-tab-pane v-for="tab in TABS" :key="tab.key" :name="tab.key" :label="tab.label" />
      </el-tabs>

      <div v-if="soonMode" class="sv-soon">
        <span class="sv-soon-tag">{{ soonTitle }}</span>
        <span class="sv-soon-desc">数据来自平台的临期提醒接口，编辑并重新提交后即可更新有效期</span>
        <el-button link type="primary" size="small" @click="clearSoon">返回子页视图</el-button>
      </div>

      <div class="sv-filter">
        <el-form inline size="small" @submit.prevent="query">
          <el-form-item label="车牌号码">
            <el-input v-model="filter.vehNo" placeholder="请输入车牌号码" clearable style="width:170px" />
          </el-form-item>
          <el-form-item label="服务项目">
            <el-select v-model="filter.rescueCategory" placeholder="请选择" clearable filterable style="width:150px">
              <el-option v-for="c in store.categories" :key="c.value" :label="c.label" :value="c.value" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="activeTab === 'expired' && !soonMode" label="过期类型">
            <el-select v-model="filter.expireType" style="width:130px">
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
        <el-button v-if="activeTab === 'not_updated' && !soonMode" type="primary" size="small" :disabled="!companyId" @click="openCreate">
          <el-icon class="mr-1"><Plus /></el-icon>新增
        </el-button>
      </div>

      <VehicleTable
        v-model:page="page"
        v-model:page-size="pageSize"
        :rows="rows"
        :total="total"
        :loading="loading"
        :action-width="actionWidth"
        :empty-text="emptyText"
      >
        <template #actions="{ row }">
          <template v-if="activeTab === 'pending' && !soonMode">
            <el-button link type="primary" size="small" @click="openView(row)">查看</el-button>
          </template>
          <template v-else>
            <el-button link type="primary" size="small" @click="openEdit(row)">编辑</el-button>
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
      :veh-types="store.vehTypes"
      :categories="store.categories"
      :plate-prefix="currentPlatePrefix"
      :companies="store.companies"
      :submitting="submitting"
      @submit="onFormSubmit"
    />
    <VehicleDetailDialog v-model="detailVisible" :vehicle="viewing" mode="view" />
    <VehicleGenDialog
      v-model="genVisible"
      :company-id="companyId"
      :company-name="currentCompanyName"
      :companies="store.companies"
      :submitting="generating"
      @generate="onGenerate"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import VehicleTable from '@/components/vehicle/VehicleTable.vue'
import VehicleFormDialog from '@/components/vehicle/VehicleFormDialog.vue'
import VehicleDetailDialog from '@/components/vehicle/VehicleDetailDialog.vue'
import VehicleGenDialog, { type GenOptions } from '@/components/vehicle/VehicleGenDialog.vue'
import { vehicleApi } from '@/api/vehicle'
import { useVehicleStore } from '@/stores/vehicle'
import type { VehicleRecord } from '@/types/vehicle'
import {
  EXPIRE_ALL, EXPIRE_INSPECTION, EXPIRE_POLICY, LOCAL_TO_APPROVE_STATUS, toRecord, toWritePayload,
} from '@/utils/vehicleMapper'
import { platePrefixOf } from '@/utils/mock'
import { blankVehicle, makeDraft, type Health } from '@/utils/vehicleMock'

type TabKey = 'not_updated' | 'pending' | 'rejected' | 'approved' | 'expired'

const TABS: Array<{ key: TabKey; label: string; empty: string }> = [
  { key: 'not_updated', label: '未更新', empty: '没有待补充资料的车辆，新增车辆也在这里录入' },
  { key: 'pending', label: '审批中', empty: '没有正在审批的车辆' },
  { key: 'rejected', label: '被退回', empty: '没有被退回的车辆' },
  { key: 'approved', label: '审批通过', empty: '没有审批通过的车辆' },
  { key: 'expired', label: '已过期', empty: '没有年检或保单过期的车辆' },
]

const COMPANY_KEY = 'vehicle_company_id'

const store = useVehicleStore()
const route = useRoute()

const companyId = ref<number | undefined>(Number(localStorage.getItem(COMPANY_KEY)) || undefined)
const activeTab = ref<TabKey>('not_updated')
const rows = ref<VehicleRecord[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const loading = ref(false)
const submitting = ref(false)
const generating = ref(false)

const filter = reactive({ vehNo: '', rescueCategory: '', expireType: '' })
/** 工作台提醒进来的临期视图，走平台的 expireReminder 专用接口 */
const soonMode = ref<'' | 'inspection' | 'policy'>('')

const formVisible = ref(false)
const detailVisible = ref(false)
const genVisible = ref(false)
const formMode = ref<'create' | 'edit'>('create')
const editing = ref<VehicleRecord | null>(null)
const viewing = ref<VehicleRecord | null>(null)
const lockBasic = ref(false)

const currentCompanyName = computed(
  () => store.companies.find((c) => c.companyId === companyId.value)?.companyName || '未选择供应商',
)

/** 弹窗里一键生成数据时的车牌前缀，跟随当前供应商所在地市 */
const currentPlatePrefix = computed(() => {
  const c = store.companies.find((x) => x.companyId === companyId.value)
  return platePrefixOf(c?.provinceName || '', c?.cityName || '')
})

const soonTitle = computed(() =>
  soonMode.value === 'inspection' ? '年检即将过期（1个月）' : '保单即将过期（1个月）',
)

const emptyText = computed(() =>
  soonMode.value ? '没有临期车辆' : TABS.find((t) => t.key === activeTab.value)?.empty ?? '',
)
const actionWidth = computed(() => (activeTab.value === 'pending' && !soonMode.value ? 74 : 130))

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

function buildQuery(expireType?: string) {
  const q: Record<string, unknown> = {
    startRow: (page.value - 1) * pageSize.value,
    maxSize: pageSize.value,
  }
  if (companyId.value) q.companyId = companyId.value
  if (filter.vehNo) q.vehNo = filter.vehNo
  if (filter.rescueCategory) q.rescueCategory = filter.rescueCategory
  if (activeTab.value === 'expired') {
    // 平台原生支持 expireType=3（全部过期），不必自己合并年检 + 保单两次查询
    q.expireType = Number(expireType || EXPIRE_ALL)
  } else {
    q.approveStatus = LOCAL_TO_APPROVE_STATUS[activeTab.value]
  }
  return q
}

/** 连着切子页、翻页、换供应商时，先发的可能后回：只认最后一次 */
let seq = 0

async function fetchList() {
  const mine = ++seq
  loading.value = true
  try {
    // 临期走平台的专用列表接口（年检 / 保单各一个）
    const q = { startRow: (page.value - 1) * pageSize.value, maxSize: pageSize.value, companyId: companyId.value }
    const res = soonMode.value === 'inspection' ? await vehicleApi.expireAnnualInspect(q)
      : soonMode.value === 'policy' ? await vehicleApi.expireInsurance(q)
        : await vehicleApi.list(buildQuery(filter.expireType))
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
  soonMode.value = ''
  page.value = 1
  fetchList()
}

function jump(card: { tab: TabKey | ''; soon: '' | 'inspection' | 'policy' }) {
  filter.vehNo = ''
  filter.rescueCategory = ''
  soonMode.value = card.soon
  if (card.tab) activeTab.value = card.tab
  page.value = 1
  fetchList()
}

function clearSoon() {
  soonMode.value = ''
  query()
}

function resetFilter() {
  filter.vehNo = ''
  filter.rescueCategory = ''
  filter.expireType = ''
  query()
}

function onCompanyChange(id: number) {
  localStorage.setItem(COMPANY_KEY, String(id))
  store.loadReminders(id)
  query()
}

watch([page, pageSize], fetchList)
watch(() => filter.expireType, query)

async function reload() {
  await Promise.all([store.loadReminders(companyId.value), fetchList()])
}

onMounted(async () => {
  const tab = route.query.tab as TabKey | undefined
  if (tab && TABS.some((t) => t.key === tab)) activeTab.value = tab
  const soon = route.query.soon as 'inspection' | 'policy' | undefined
  if (soon === 'inspection' || soon === 'policy') soonMode.value = soon

  await Promise.all([store.loadDicts(), store.loadCompanies()])
  if (!companyId.value && store.companies.length) {
    companyId.value = store.companies[0].companyId
    localStorage.setItem(COMPANY_KEY, String(companyId.value))
  }
  await Promise.all([store.loadReminders(companyId.value), fetchList()])
})

function openCreate() {
  editing.value = blankVehicle(companyId.value!, currentCompanyName.value)
  formMode.value = 'create'
  lockBasic.value = false
  formVisible.value = true
}

async function openEdit(row: VehicleRecord) {
  formMode.value = 'edit'
  lockBasic.value = row.approvalStatus === 'approved'
  editing.value = row
  formVisible.value = true
  try {
    const res = await vehicleApi.detail(row.vehId ?? row.id)
    if (res?.detail) editing.value = toRecord(res.detail)
  } catch {
    // 详情拉不到就用列表数据
  }
}

async function openView(row: VehicleRecord) {
  viewing.value = row
  detailVisible.value = true
  try {
    const res = await vehicleApi.detail(row.vehId ?? row.id)
    if (res?.detail) viewing.value = toRecord(res.detail)
  } catch {
    // 同上
  }
}

async function onFormSubmit(vehicle: VehicleRecord) {
  submitting.value = true
  try {
    // 平台的 add/modify 就是提交，提交后由平台把车辆置为待审批，前端不发 approveStatus
    const area = store.companies.find((c) => c.companyId === (vehicle.companyId ?? companyId.value))
    const payload = toWritePayload(vehicle, { withPhotos: !vehicle.attachments.length, area })
    if (!payload.fields.companyId && companyId.value) payload.fields.companyId = companyId.value

    if (formMode.value === 'create') await vehicleApi.add(payload)
    else await vehicleApi.modify(payload)

    ElMessage.success(formMode.value === 'create' ? '新增成功' : '保存成功')
    formVisible.value = false
    // 实测新增后车辆落在「未更新」（approveStatus=0），不是待审批；编辑则留在当前子页
    if (formMode.value === 'create') activeTab.value = 'not_updated'
    await reload()
  } catch {
    // 报错由 axios 拦截器提示
  } finally {
    submitting.value = false
  }
}

async function removeRow(row: VehicleRecord) {
  try {
    await ElMessageBox.confirm(
      `确认删除车辆 ${row.plateNo}？该操作会写入 SOS 平台。`,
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

/** 一键造数：逐条 POST /add，失败的记下来一起报 */
async function onGenerate(opts: GenOptions) {
  // 造数写到哪个供应商由弹窗里录入的 companyId 决定，可以和页面上正在看的供应商不同
  const targetId = opts.companyId ?? companyId.value
  if (!targetId) {
    ElMessage.warning('请填写 companyId')
    return
  }
  const company = store.companies.find((c) => c.companyId === targetId)
  const prefix = platePrefixOf(company?.provinceName || '', company?.cityName || '')

  generating.value = true
  let ok = 0
  const failed: string[] = []
  try {
    for (let i = 0; i < opts.count; i++) {
      const roll = Math.random() * 100
      const health: Health =
        roll < opts.expiredRatio ? 'expired'
        : roll < opts.expiredRatio + opts.soonRatio ? 'soon'
        : 'normal'
      const draft = makeDraft({
        vehTypes: store.vehTypes,
        categories: store.categories,
        companyId: targetId,
        companyName: company?.companyName || currentCompanyName.value,
        platePrefix: prefix,
        health,
      })
      try {
        await vehicleApi.add(toWritePayload(draft, { withPhotos: opts.withPhotos, area: company }))
        ok += 1
      } catch {
        failed.push(draft.plateNo)
      }
    }
  } finally {
    generating.value = false
    genVisible.value = false
  }
  if (failed.length) ElMessage.warning(`成功 ${ok} 辆，失败 ${failed.length} 辆：${failed.join('、')}`)
  else ElMessage.success(`已向 companyId=${targetId} 提交 ${ok} 辆车`)
  // 造到别的供应商名下时，当前列表不会有变化，切过去才看得到
  if (targetId !== companyId.value) {
    ElMessage.info(`数据写在 companyId=${targetId} 名下，切换「当前供应商」后可见`)
  }
  await reload()
}
</script>

<style scoped>
.sv { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.sv-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.sv-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.sv-sup { display: flex; align-items: center; gap: 8px; font-size: 12px; color: var(--rc-text-3); margin-top: 8px; }
.sv-hint { color: var(--rc-text-3); }
.sv-head-ops { display: flex; gap: 8px; }
.mr-1 { margin-right: 4px; }

.sv-reminders { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; }
@media (max-width: 768px) {
  .sv-reminders { grid-template-columns: 1fr; }
}
.sv-remind {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 14px 16px; cursor: pointer; text-align: left;
  border-left: 3px solid var(--rc-border-strong);
  transition: transform 0.2s var(--rc-ease), box-shadow 0.2s var(--rc-ease);
}
.sv-remind:hover { transform: translateY(-2px); box-shadow: var(--rc-shadow-lg); }
.sv-remind.is-warning { border-left-color: var(--rc-warning); }
.sv-remind.is-danger { border-left-color: var(--rc-danger); }
.sv-remind.is-active { box-shadow: var(--rc-ring); }
.sv-remind-title { font-size: 13px; font-weight: 700; color: var(--rc-text); }
.sv-remind-desc { font-size: 12px; color: var(--rc-text-3); margin-top: 4px; }
.sv-remind-num { display: flex; align-items: baseline; gap: 2px; color: var(--rc-text); }
.sv-remind-num .rc-mono { font-size: 22px; font-weight: 800; }
.sv-remind-unit { font-size: 12px; color: var(--rc-text-3); }
.sv-remind-arrow { margin-left: 4px; color: var(--rc-text-3); }

.sv-body { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.sv-tabs { padding: 0 16px; }
.sv-tabs :deep(.el-tabs__header) { margin-bottom: 0; }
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
