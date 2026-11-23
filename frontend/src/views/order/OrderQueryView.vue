<template>
  <div class="oq">
    <!-- 页头 -->
    <div class="oq-head">
      <div>
        <span class="rc-eyebrow">SOS ORDER · 工单查询</span>
        <h2 class="oq-title">订单查询</h2>
      </div>
      <span v-if="total > 0" class="rc-badge rc-badge--info"><span class="rc-dot"></span>共 {{ total }} 条结果</span>
    </div>

    <div v-if="narrow && !filterOpen" class="rc-card oq-filter-bar">
      <span>{{ filter.beginDate }} 至 {{ filter.endDate }}</span>
      <el-button link type="primary" @click="filterOpen = true">修改条件</el-button>
    </div>

    <!-- Filter -->
    <div v-show="!narrow || filterOpen" class="rc-card oq-filter">
      <div class="rc-panel-title" style="margin-bottom:14px">查询条件 <span class="rc-sub">按日期与行政区筛选</span></div>
      <el-form :model="filter" inline label-width="90px" size="default" @submit.prevent="doQuery">
        <el-form-item label="开始日期">
          <el-date-picker v-model="filter.beginDate" type="date" value-format="YYYY-MM-DD"
            placeholder="选择日期" style="width:140px" />
        </el-form-item>
        <el-form-item label="结束日期">
          <el-date-picker v-model="filter.endDate" type="date" value-format="YYYY-MM-DD"
            placeholder="选择日期" style="width:140px" />
        </el-form-item>
        <el-form-item label="省份代码">
          <el-input v-model="filter.rescueProvinceCode" placeholder="例：320000" style="width:120px" />
        </el-form-item>
        <el-form-item label="城市代码">
          <el-input v-model="filter.rescueCityCode" placeholder="例：320100" style="width:120px" />
        </el-form-item>
        <el-form-item label="县区代码">
          <el-input v-model="filter.rescueCountyCode" placeholder="例：320102" style="width:120px" />
        </el-form-item>
        <el-form-item label="每页条数">
          <el-select v-model="filter.maxSize" style="width:90px">
            <el-option :value="10" label="10" />
            <el-option :value="20" label="20" />
            <el-option :value="50" label="50" />
            <el-option :value="100" label="100" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="loading" @click="doQuery">查询</el-button>
          <el-button @click="resetFilter">重置</el-button>
        </el-form-item>
      </el-form>
    </div>

    <!-- Table -->
    <div class="rc-card oq-table-card">
      <div class="oq-table-head">
        <div class="rc-panel-title">查询结果</div>
        <span v-if="total > 0" class="oq-count rc-mono">{{ total }} 条</span>
      </div>

      <div v-if="narrow" v-loading="loading" class="oq-list">
        <p v-if="queried && !loading && rows.length === 0" class="oq-empty">这个日期范围内没有订单</p>
        <p v-else-if="!queried && !loading" class="oq-empty">点查询后，订单会列在这里</p>
        <article v-for="(row, i) in rows" :key="String(row.caseId ?? i)" class="oq-item" @click="showDetail(row)">
          <header class="oq-item-head">
            <span class="rc-mono oq-item-id">{{ text(row.caseId) }}</span>
            <el-tag size="small" :type="statusType(Number(row.caseStatus))">{{ text(row.caseStatusName) }}</el-tag>
          </header>
          <dl class="oq-item-grid">
            <div><dt>救援来源</dt><dd>{{ text(row.caseFromOrgName) }}</dd></div>
            <div><dt>车牌</dt><dd>{{ text(row.vehNo) }}</dd></div>
            <div><dt>用户</dt><dd>{{ text(row.userName) }} {{ row.userPhone ? text(row.userPhone) : '' }}</dd></div>
            <div><dt>城市</dt><dd>{{ text(row.rescueCityName) }}</dd></div>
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
        border
        stripe
        size="small"
        style="flex:1"
        max-height="520"
        @row-click="onRowClick"
      >
        <el-table-column type="index" width="50" :index="indexOffset" />
        <el-table-column prop="caseId" label="案例编号" min-width="160" show-overflow-tooltip />
        <el-table-column prop="caseFromOrgName" label="救援来源" width="130" show-overflow-tooltip />
        <el-table-column prop="vehNo" label="车牌号" width="100" />
        <el-table-column prop="userName" label="用户" width="90" show-overflow-tooltip />
        <el-table-column prop="userPhone" label="手机" width="120" />
        <el-table-column prop="rescueAddress" label="救援地址" min-width="180" show-overflow-tooltip />
        <el-table-column prop="rescueCityName" label="城市" width="90" />
        <el-table-column prop="rescueCategoryName" label="救援项目" width="110" show-overflow-tooltip />
        <el-table-column prop="caseStatusName" label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType(row.caseStatus)">{{ row.caseStatusName || '-' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="caseReptTime" label="报案时间" width="160" show-overflow-tooltip />
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button link size="small" @click.stop="showDetail(row)">详情</el-button>
            <el-button link size="small" type="primary" @click.stop="showUpload(row)">附件上传</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="oq-pager">
        <el-pagination
          v-model:current-page="currentPage"
          :page-size="filter.maxSize"
          :total="total"
          layout="total, prev, pager, next"
          background
          @current-change="doQuery"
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
import { ref, reactive, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import { taskApi } from '@/api/task'

const loading = ref(false)
const rows = ref<Record<string, unknown>[]>([])
const total = ref(0)
const currentPage = ref(1)
const narrow = ref(window.matchMedia('(max-width: 768px)').matches)
const filterOpen = ref(true)
const queried = ref(false)

function syncNarrow() {
  narrow.value = window.matchMedia('(max-width: 768px)').matches
}

onMounted(() => window.addEventListener('resize', syncNarrow))
onUnmounted(() => window.removeEventListener('resize', syncNarrow))

function text(value: unknown) {
  if (value == null || value === '') return '—'
  return String(value)
}
const detailVisible = ref(false)
const detailRow = ref<unknown>(null)

const uploadVisible = ref(false)
const sampleLoading = ref(false)
const sampleImages = ref<any[]>([])
const uploadRow = ref<any>(null)

function localToday() {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

const today = localToday()

const filter = reactive({
  beginDate: today,
  endDate: today,
  rescueProvinceCode: '',
  rescueCityCode: '',
  rescueCountyCode: '',
  maxSize: 20,
})

const indexOffset = computed(() => (currentPage.value - 1) * filter.maxSize + 1)

// 实测状态码：0 未派单 / 10 已派单，等待救援 / 36 已完成 / 40 已取消（中间态码值未确认）
function statusType(status: number) {
  if (status === 36) return 'success'
  if (status === 40) return 'info'
  if (status === 0) return 'warning'
  return 'primary'
}

async function doQuery() {
  if (!filter.beginDate || !filter.endDate) {
    ElMessage.warning('请选择开始和结束日期')
    return
  }
  loading.value = true
  try {
    const startRow = (currentPage.value - 1) * filter.maxSize
    const body = {
      beginDate: filter.beginDate,
      endDate: filter.endDate,
      startRow,
      maxSize: filter.maxSize,
      rescueProvinceCode: filter.rescueProvinceCode,
      rescueCityCode: filter.rescueCityCode,
      rescueCountyCode: filter.rescueCountyCode,
    }
    const data = await taskApi.queryOrderManage(body) as any
    if (Array.isArray(data)) {
      rows.value = data
      total.value = data.length < filter.maxSize
        ? (currentPage.value - 1) * filter.maxSize + data.length
        : currentPage.value * filter.maxSize + 1
    } else if (data && typeof data === 'object') {
      const list = data.list ?? data.records ?? data.rows ?? data.data ?? []
      rows.value = Array.isArray(list) ? list : [data]
      total.value = data.total ?? data.totalCount ?? rows.value.length
    } else {
      rows.value = []
      total.value = 0
    }
    queried.value = true
    await nextTick()
    if (narrow.value) {
      filterOpen.value = false
      const target = document.querySelector('.oq-table-card')
      const scroller = document.querySelector('.content-main')
      if (target && scroller) {
        const top = target.getBoundingClientRect().top - scroller.getBoundingClientRect().top + scroller.scrollTop
        scroller.scrollTo({ top: Math.max(0, top - 8) })
      } else {
        target?.scrollIntoView({ block: 'start' })
      }
    }
  } catch {
    // error shown by axios interceptor
  } finally {
    loading.value = false
  }
}

function onRowClick(row: Record<string, unknown>) {
  showDetail(row)
}

function showDetail(row: unknown) {
  detailRow.value = row
  detailVisible.value = true
}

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

function resetFilter() {
  filter.beginDate = today
  filter.endDate = today
  filter.rescueProvinceCode = ''
  filter.rescueCityCode = ''
  filter.rescueCountyCode = ''
  filter.maxSize = 20
  currentPage.value = 1
  rows.value = []
  total.value = 0
  queried.value = false
  filterOpen.value = true
}
</script>

<style scoped>
.oq { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.oq-filter-bar {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 12px 16px; font-size: 13px; color: var(--rc-text-2);
}
.oq-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.oq-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }

.oq-filter { padding: 18px 20px; }
.oq-filter :deep(.el-form-item) { margin-bottom: 12px; margin-right: 18px; }

.oq-table-card { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.oq-table-head {
  display: flex; align-items: center; justify-content: space-between;
  padding: 14px 18px; border-bottom: 1px solid var(--rc-border);
}
.oq-count { font-size: 13px; font-weight: 600; color: var(--rc-text-3); }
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
}
</style>
