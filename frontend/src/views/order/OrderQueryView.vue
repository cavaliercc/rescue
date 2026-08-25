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

    <!-- Filter -->
    <div class="rc-card oq-filter">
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

      <el-table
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
    <el-dialog v-model="detailVisible" title="案例详情" width="700px" destroy-on-close>
      <pre class="oq-json rc-mono">{{ JSON.stringify(detailRow, null, 2) }}</pre>
    </el-dialog>

    <!-- Upload Dialog -->
    <el-dialog v-model="uploadVisible" title="附件上传 - 照片模板" width="820px" destroy-on-close>
      <div v-if="uploadRow" class="mb-3 text-xs text-gray-500 dark:text-gray-400">
        案例: {{ uploadRow.caseId }} | companyId: {{ uploadRow.companyId ?? '-' }} |
        rescueCategory: {{ uploadRow.rescueCategory ?? '-' }} |
        rescueResult: {{ uploadRow.rescueResult ?? '-' }}
      </div>
      <el-table :data="sampleImages" v-loading="sampleLoading" border size="small" max-height="500">
        <el-table-column type="index" width="50" />
        <el-table-column prop="imageName" label="模板名称" min-width="160" show-overflow-tooltip />
        <el-table-column label="示例图" width="120">
          <template #default="{ row }">
            <el-image
              v-if="row.sampleImageUrl || row.imageUrl || row.url"
              :src="row.sampleImageUrl || row.imageUrl || row.url"
              :preview-src-list="[row.sampleImageUrl || row.imageUrl || row.url]"
              fit="cover"
              style="width:80px;height:60px;border-radius:4px"
            />
            <span v-else class="text-gray-400 dark:text-gray-500 dark:text-gray-400 text-xs">无</span>
          </template>
        </el-table-column>
        <el-table-column label="URL" min-width="280" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="text-xs text-gray-500 dark:text-gray-400">{{ row.sampleImageUrl || row.imageUrl || row.url || '-' }}</span>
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
import { ref, reactive, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { taskApi } from '@/api/task'

const loading = ref(false)
const rows = ref<Record<string, unknown>[]>([])
const total = ref(0)
const currentPage = ref(1)
const detailVisible = ref(false)
const detailRow = ref<unknown>(null)

const uploadVisible = ref(false)
const sampleLoading = ref(false)
const sampleImages = ref<any[]>([])
const uploadRow = ref<any>(null)

const today = new Date().toISOString().slice(0, 10)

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

async function showUpload(row: any) {
  uploadRow.value = row
  uploadVisible.value = true
  sampleImages.value = []
  sampleLoading.value = true
  try {
    const data = await taskApi.getRescueSampleImage(
      row?.companyId ?? '',
      row?.rescueCategory ?? '',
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
}
</script>

<style scoped>
.oq { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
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

.oq-json {
  font-size: 12px; line-height: 1.6;
  background: var(--rc-surface-2);
  border: 1px solid var(--rc-border);
  padding: 14px; border-radius: var(--rc-radius-sm);
  overflow: auto; max-height: 60vh;
  white-space: pre-wrap; word-break: break-all;
  color: var(--rc-text-2);
}
</style>
