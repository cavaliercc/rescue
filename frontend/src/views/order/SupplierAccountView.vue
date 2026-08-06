<template>
  <div class="flex flex-col gap-4 h-full overflow-auto">
    <!-- Filter -->
    <el-card body-style="padding: 16px 20px;">
      <el-form :model="filter" inline label-width="90px" size="default" @submit.prevent="doQuery">
        <el-form-item label="ESB Token">
          <el-input v-model="filter.esbToken" placeholder="esb-token" show-password style="width:200px" />
        </el-form-item>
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
    </el-card>

    <!-- Table -->
    <el-card class="flex-1 min-h-0" body-style="padding: 0; display:flex; flex-direction:column; height:100%;">
      <template #header>
        <div class="flex items-center justify-between">
          <span class="font-semibold">账号列表</span>
          <span v-if="total > 0" class="text-sm text-gray-500">共 {{ total }} 条</span>
        </div>
      </template>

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

      <div class="flex justify-end p-3 border-t border-gray-100">
        <el-pagination
          v-model:current-page="currentPage"
          :page-size="filter.maxSize"
          :total="total"
          layout="total, prev, pager, next"
          background
          @current-change="doQuery"
        />
      </div>
    </el-card>

    <!-- Detail Dialog -->
    <el-dialog v-model="detailVisible" title="账号详情" width="700px" destroy-on-close>
      <pre class="text-xs bg-gray-50 p-3 rounded overflow-auto max-h-[60vh] whitespace-pre-wrap break-all">{{ JSON.stringify(detailRow, null, 2) }}</pre>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { taskApi } from '@/api/task'

const ESB_TOKEN_KEY = 'esbToken'

const loading = ref(false)
const rows = ref<Record<string, unknown>[]>([])
const total = ref(0)
const currentPage = ref(1)
const detailVisible = ref(false)
const detailRow = ref<unknown>(null)

const filter = reactive({
  esbToken: '',
  companyId: '',
  maxSize: 20,
})

const indexOffset = computed(() => (currentPage.value - 1) * filter.maxSize + 1)

// Columns derived from the first row's keys (exact account fields unknown until first query)
const columns = computed(() => (rows.value.length ? Object.keys(rows.value[0]) : []))

onMounted(() => {
  const saved = localStorage.getItem(ESB_TOKEN_KEY)
  if (saved) filter.esbToken = saved
})

async function doQuery() {
  if (!filter.companyId) {
    ElMessage.warning('请输入供应商ID')
    return
  }
  if (filter.esbToken) {
    localStorage.setItem(ESB_TOKEN_KEY, filter.esbToken)
  }
  loading.value = true
  try {
    const startRow = (currentPage.value - 1) * filter.maxSize
    const body = {
      startRow,
      maxSize: filter.maxSize,
      companyId: Number(filter.companyId),
    }
    const data = await taskApi.queryAcctList(body, filter.esbToken || undefined) as any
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
