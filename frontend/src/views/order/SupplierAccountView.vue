<template>
  <div class="oq">
    <!-- 页头 -->
    <div class="oq-head">
      <div>
        <span class="rc-eyebrow">SUPPLIER · 供应商账号</span>
        <h2 class="oq-title">供应商账号</h2>
      </div>
      <span v-if="total > 0" class="rc-badge rc-badge--info"><span class="rc-dot"></span>共 {{ total }} 条</span>
    </div>

    <!-- Filter -->
    <div class="rc-card oq-filter">
      <div class="rc-panel-title" style="margin-bottom:14px">查询条件 <span class="rc-sub">按供应商 ID 检索账号</span></div>
      <el-form :model="filter" inline label-width="90px" size="default" @submit.prevent="doQuery">
        <el-form-item label="供应商ID">
          <el-input v-model="filter.companyId" placeholder="例：1030" style="width:140px" />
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

    <!-- Detail Dialog -->
    <el-dialog v-model="detailVisible" title="账号详情" width="700px" destroy-on-close>
      <pre class="oq-json rc-mono">{{ JSON.stringify(detailRow, null, 2) }}</pre>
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

const filter = reactive({
  companyId: '',
  maxSize: 20,
})

const indexOffset = computed(() => (currentPage.value - 1) * filter.maxSize + 1)

// Columns derived from the first row's keys (exact account fields unknown until first query)
const columns = computed(() => (rows.value.length ? Object.keys(rows.value[0]) : []))

async function doQuery() {
  if (!filter.companyId) {
    ElMessage.warning('请输入供应商ID')
    return
  }
  loading.value = true
  try {
    const startRow = (currentPage.value - 1) * filter.maxSize
    const body = {
      startRow,
      maxSize: filter.maxSize,
      companyId: Number(filter.companyId),
    }
    const data = await taskApi.queryAcctList(body) as any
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

function resetFilter() {
  filter.companyId = ''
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
