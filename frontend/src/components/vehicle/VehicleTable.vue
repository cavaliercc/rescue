<template>
  <div class="vt">
    <el-table :data="pagedRows" v-loading="loading" border stripe size="small" class="vt-table" max-height="560">
      <el-table-column prop="vehicleNo" label="车辆编号" width="130" fixed />
      <el-table-column v-if="showSupplier" label="供应商" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="vt-sup">{{ row.supplier.name }}</div>
          <div class="vt-sub">{{ row.supplier.province }} {{ row.supplier.city }} {{ row.supplier.district }}</div>
        </template>
      </el-table-column>
      <el-table-column prop="plateNo" label="车牌号" width="106">
        <template #default="{ row }">
          <span class="rc-mono vt-plate">{{ row.plateNo }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="vin" label="车架号" width="152" show-overflow-tooltip>
        <template #default="{ row }"><span class="rc-mono">{{ row.vin }}</span></template>
      </el-table-column>
      <el-table-column prop="vehicleType" label="车辆类型" width="120" />
      <el-table-column prop="plateColor" label="车牌颜色" width="84" />
      <el-table-column prop="ownership" label="车辆归属" width="84" />
      <el-table-column label="车辆吨位(T)" width="98" align="center">
        <template #default="{ row }">{{ row.tonnage || '——' }}</template>
      </el-table-column>
      <el-table-column label="服务项目" min-width="150">
        <template #default="{ row }">
          <span class="vt-svc">{{ row.serviceItems.join('、') || '—' }}</span>
          <el-tag v-if="row.specialQualification" size="small" type="warning" effect="plain" class="vt-tag">特殊资质</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="保险信息" min-width="212">
        <template #default="{ row }">
          <div
            v-for="line in policyLines(row)"
            :key="line.label"
            class="vt-policy"
            :class="{ 'is-expired': line.expired, 'is-soon': line.soon }"
          >
            <span class="vt-policy-k">{{ line.label }}：</span>{{ line.text }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="年检到期时间" width="158">
        <template #default="{ row }">
          <span :class="inspectionClass(row)">{{ row.inspectionExpireAt || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="112" align="center">
        <template #default="{ row }">
          <el-tag :type="toneType(expiryOf(row).tone)" size="small" effect="dark" round>
            {{ expiryOf(row).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" :width="actionWidth" fixed="right" align="center">
        <template #default="{ row }">
          <slot name="actions" :row="row" />
        </template>
      </el-table-column>

      <template #empty>
        <div class="vt-empty">
          <el-icon :size="26"><Van /></el-icon>
          <span>{{ emptyText }}</span>
        </div>
      </template>
    </el-table>

    <div class="vt-pager">
      <span class="vt-total rc-mono">共 {{ rows.length }} 辆</span>
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :page-sizes="[10, 20, 50]"
        :total="rows.length"
        layout="sizes, prev, pager, next, jumper"
        background
        small
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { VehicleRecord } from '@/types/vehicle'
import { expiryOf, policyLines } from '@/utils/vehicle'

const props = withDefaults(
  defineProps<{
    rows: VehicleRecord[]
    showSupplier?: boolean
    loading?: boolean
    actionWidth?: number
    emptyText?: string
  }>(),
  { showSupplier: false, loading: false, actionWidth: 130, emptyText: '暂无车辆数据，点击「一键造数」生成' },
)

const page = ref(1)
const pageSize = ref(10)

const pagedRows = computed(() =>
  props.rows.slice((page.value - 1) * pageSize.value, page.value * pageSize.value),
)

// 筛选条件变化导致行数变少时，停留在空白页会看不到数据
watch(
  () => props.rows.length,
  () => {
    const maxPage = Math.max(1, Math.ceil(props.rows.length / pageSize.value))
    if (page.value > maxPage) page.value = maxPage
  },
)

function toneType(tone: string) {
  return tone === 'success' ? 'success' : tone === 'warning' ? 'warning' : tone === 'danger' ? 'danger' : 'info'
}

function inspectionClass(row: VehicleRecord) {
  const e = expiryOf(row)
  return { 'is-expired': e.inspectionExpired, 'is-soon': e.inspectionSoon }
}
</script>

<style scoped>
.vt {
  display: flex; flex-direction: column; min-height: 0;
  /* 全局把 el-table 行背景设成了透明，固定列会透出下层文字，这里补回不透明底色 */
  --vt-cell-bg: #ffffff;
  --vt-cell-bg-striped: #f7f9fd;
}
html.dark .vt { --vt-cell-bg: #0d1524; --vt-cell-bg-striped: #121b2e; }
.vt-table :deep(td.el-table-fixed-column--left),
.vt-table :deep(td.el-table-fixed-column--right),
.vt-table :deep(th.el-table-fixed-column--left),
.vt-table :deep(th.el-table-fixed-column--right) { background: var(--vt-cell-bg); }
.vt-table :deep(.el-table__row--striped td.el-table-fixed-column--left),
.vt-table :deep(.el-table__row--striped td.el-table-fixed-column--right) { background: var(--vt-cell-bg-striped); }
.vt-table :deep(.el-table__body tr:hover > td.el-table-fixed-column--left),
.vt-table :deep(.el-table__body tr:hover > td.el-table-fixed-column--right) { background: var(--rc-primary-soft); }
.vt-table :deep(th.el-table-fixed-column--left),
.vt-table :deep(th.el-table-fixed-column--right) { background: var(--rc-surface-3) !important; }
.vt-table { flex: 1; }
.vt-plate { font-weight: 700; color: var(--rc-text); }
.vt-sup { font-size: 12px; color: var(--rc-text); line-height: 1.4; }
.vt-sub { font-size: 11px; color: var(--rc-text-3); }
.vt-svc { font-size: 12px; }
.vt-tag { margin-left: 6px; }
.vt-policy { font-size: 11.5px; line-height: 1.7; color: var(--rc-text-2); }
.vt-policy-k { color: var(--rc-text-3); }
.vt-policy.is-expired, .is-expired { color: var(--rc-danger); font-weight: 600; }
.vt-policy.is-soon, .is-soon { color: var(--rc-warning); font-weight: 600; }
.vt-empty { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 28px 0; color: var(--rc-text-3); font-size: 13px; }
.vt-pager {
  display: flex; align-items: center; justify-content: space-between;
  padding: 12px 16px; border-top: 1px solid var(--rc-border);
}
.vt-total { font-size: 12px; color: var(--rc-text-3); }
</style>
