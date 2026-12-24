<template>
  <div class="oq">
    <!-- 页头 -->
    <div class="oq-head">
      <div>
        <span class="rc-eyebrow">SUPPLIER · 供应商账号</span>
        <h2 class="oq-title" v-if="mode === 'supplier'">供应商列表</h2>
        <h2 class="oq-title oq-title--crumb" v-else>
          <el-button link class="oq-back" @click="backToSuppliers">
            <el-icon><ArrowLeft /></el-icon>
            供应商列表
          </el-button>
          <span class="oq-sep">/</span>
          <span>{{ selectedSupplier?.companyName || selectedSupplier?.companyId }}</span>
        </h2>
      </div>
      <span v-if="mode === 'supplier' && supplierTotal > 0" class="rc-badge rc-badge--info"><span class="rc-dot"></span>共 {{ supplierTotal }} 家</span>
      <span v-else-if="mode === 'account' && total > 0" class="rc-badge rc-badge--info"><span class="rc-dot"></span>共 {{ total }} 条</span>
    </div>

    <!-- 供应商列表 -->
    <template v-if="mode === 'supplier'">
      <div class="rc-card oq-filter">
        <div class="rc-panel-title" style="margin-bottom:14px">查询条件 <span class="rc-sub">按供应商ID / 名称检索，留空则查询全部供应商</span></div>
        <el-form :model="supplierFilter" inline label-width="90px" size="default" @submit.prevent="doQuerySuppliers()">
          <el-form-item label="供应商ID">
            <el-input v-model="supplierFilter.companyId" placeholder="例：1030" style="width:140px" clearable />
          </el-form-item>
          <el-form-item label="供应商名称">
            <el-input v-model="supplierFilter.companyName" placeholder="支持模糊搜索" style="width:220px" clearable />
          </el-form-item>
          <el-form-item label="每页条数">
            <el-select v-model="supplierFilter.maxSize" style="width:90px">
              <el-option :value="10" label="10" />
              <el-option :value="20" label="20" />
              <el-option :value="50" label="50" />
              <el-option :value="100" label="100" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="supplierLoading" @click="doQuerySuppliers()">查询</el-button>
            <el-button @click="resetSupplierFilter">重置</el-button>
          </el-form-item>
        </el-form>
      </div>

      <div class="rc-card oq-table-card">
        <div class="oq-table-head">
          <div class="rc-panel-title">供应商列表 <span class="rc-sub">点击供应商ID查看其账号</span></div>
          <span v-if="supplierTotal > 0" class="oq-count rc-mono">{{ supplierTotal }} 家</span>
        </div>

        <el-table
          :data="supplierRows"
          v-loading="supplierLoading"
          border
          stripe
          size="small"
          style="flex:1"
          max-height="520"
          @row-click="selectSupplier"
        >
          <el-table-column type="index" width="50" :index="supplierIndexOffset" />
          <el-table-column prop="companyId" label="供应商ID" width="100">
            <template #default="{ row }">
              <el-button link type="primary" @click.stop="selectSupplier(row)">{{ row.companyId }}</el-button>
            </template>
          </el-table-column>
          <el-table-column prop="companyName" label="供应商名称" min-width="180" show-overflow-tooltip />
          <el-table-column prop="provinceName" label="省" width="100" show-overflow-tooltip />
          <el-table-column prop="cityName" label="市" width="100" show-overflow-tooltip />
          <el-table-column prop="countyName" label="区/县" width="100" show-overflow-tooltip />
          <el-table-column label="操作" width="140" fixed="right">
            <template #default="{ row }">
              <el-button link size="small" type="primary" @click.stop="selectSupplier(row)">查看账号</el-button>
              <el-button link size="small" @click.stop="showDetail(row)">详情</el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="oq-pager">
          <el-pagination
            v-model:current-page="supplierPage"
            :page-size="supplierFilter.maxSize"
            :total="supplierTotal"
            layout="total, prev, pager, next"
            background
            @current-change="doQuerySuppliers"
          />
        </div>
      </div>
    </template>

    <!-- 账号列表 -->
    <template v-else>
      <div class="rc-card oq-filter">
        <div class="rc-panel-title" style="margin-bottom:14px">
          供应商 <span class="rc-sub">{{ selectedSupplier?.companyName }}（ID {{ selectedSupplier?.companyId }}）</span>
        </div>
        <el-form inline label-width="90px" size="default" @submit.prevent="doQuery()">
          <el-form-item label="每页条数">
            <el-select v-model="filter.maxSize" style="width:90px">
              <el-option :value="10" label="10" />
              <el-option :value="20" label="20" />
              <el-option :value="50" label="50" />
              <el-option :value="100" label="100" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="loading" @click="doQuery()">查询</el-button>
            <el-button @click="backToSuppliers">返回供应商列表</el-button>
          </el-form-item>
        </el-form>
      </div>

      <div class="rc-card oq-table-card">
        <div class="oq-table-head">
          <div class="rc-panel-title">账号列表</div>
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
          <el-table-column v-for="col in columns" :key="col" :prop="col" :label="col" min-width="140" show-overflow-tooltip />
          <el-table-column label="操作" width="70" fixed="right">
            <template #default="{ row }">
              <el-button link size="small" @click.stop="showDetail(row)">详情</el-button>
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
    </template>

    <!-- Detail Dialog -->
    <el-dialog v-model="detailVisible" title="详情" width="700px" destroy-on-close append-to-body>
      <pre class="oq-json rc-mono">{{ JSON.stringify(detailRow, null, 2) }}</pre>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { ArrowLeft } from '@element-plus/icons-vue'
import { taskApi } from '@/api/task'
import { vehicleApi } from '@/api/vehicle'

const mode = ref<'supplier' | 'account'>('supplier')
const selectedSupplier = ref<{ companyId: number; companyName: string } | null>(null)

const detailVisible = ref(false)
const detailRow = ref<unknown>(null)

// ---- 供应商列表 ----
const supplierLoading = ref(false)
const supplierRows = ref<Record<string, any>[]>([])
const supplierTotal = ref(0)
const supplierPage = ref(1)

const supplierFilter = reactive({
  companyId: '',
  companyName: '',
  maxSize: 20,
})

const supplierIndexOffset = computed(() => (supplierPage.value - 1) * supplierFilter.maxSize + 1)

/** 连着查的时候，先发的可能后回：只认最后一次 */
let supplierSeq = 0

/** 翻页传页码；点「查询」从第一页开始 */
async function doQuerySuppliers(to = 1) {
  const mine = ++supplierSeq
  supplierPage.value = to
  supplierLoading.value = true
  try {
    const startRow = (supplierPage.value - 1) * supplierFilter.maxSize
    const res = await vehicleApi.companyList({
      startRow,
      maxSize: supplierFilter.maxSize,
      companyType: 2,
      ...(supplierFilter.companyId ? { companyId: Number(supplierFilter.companyId) } : {}),
      ...(supplierFilter.companyName ? { companyName: supplierFilter.companyName } : {}),
    })
    if (mine !== supplierSeq) return
    supplierRows.value = res?.list ?? []
    supplierTotal.value = res?.totalNum ?? supplierRows.value.length
  } catch {
    // error shown by axios interceptor
  } finally {
    if (mine === supplierSeq) supplierLoading.value = false
  }
}

function resetSupplierFilter() {
  supplierFilter.companyId = ''
  supplierFilter.companyName = ''
  supplierFilter.maxSize = 20
  doQuerySuppliers()
}

function selectSupplier(row: Record<string, any>) {
  if (row?.companyId == null) return
  selectedSupplier.value = { companyId: Number(row.companyId), companyName: String(row.companyName ?? '') }
  mode.value = 'account'
  filter.companyId = String(row.companyId)
  rows.value = []
  total.value = 0
  doQuery()
}

function backToSuppliers() {
  seq++
  mode.value = 'supplier'
  selectedSupplier.value = null
  rows.value = []
  total.value = 0
}

// ---- 账号列表 ----
const loading = ref(false)
const rows = ref<Record<string, unknown>[]>([])
const total = ref(0)
const currentPage = ref(1)

const filter = reactive({
  companyId: '',
  maxSize: 20,
})

const indexOffset = computed(() => (currentPage.value - 1) * filter.maxSize + 1)

// Columns derived from the first row's keys (exact account fields unknown until first query)
const columns = computed(() => (rows.value.length ? Object.keys(rows.value[0]) : []))

/** 换了供应商、返回列表之后，前一家的结果才回来就不要了 */
let seq = 0

async function doQuery(to = 1) {
  if (!filter.companyId) {
    ElMessage.warning('请先选择供应商')
    return
  }
  const mine = ++seq
  currentPage.value = to
  loading.value = true
  try {
    const startRow = (currentPage.value - 1) * filter.maxSize
    const body = {
      startRow,
      maxSize: filter.maxSize,
      companyId: Number(filter.companyId),
    }
    const data = await taskApi.queryAcctList(body) as any
    if (mine !== seq) return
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
    if (mine === seq) loading.value = false
  }
}

function onRowClick(row: Record<string, unknown>) {
  showDetail(row)
}

function showDetail(row: unknown) {
  detailRow.value = row
  detailVisible.value = true
}

doQuerySuppliers()
</script>

<style scoped>
.oq { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.oq-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.oq-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.oq-title--crumb { display: flex; align-items: center; gap: 8px; }
.oq-back { font-size: 20px; font-weight: 800; padding: 0; }
.oq-back :deep(.el-icon) { margin-right: 2px; }
.oq-sep { color: var(--rc-text-3); font-weight: 400; }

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
