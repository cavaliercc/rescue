<template>
  <div class="co">
    <div class="co-head">
      <div>
        <span class="rc-eyebrow">SOS ORDER · 客户订单号</span>
        <h2 class="co-title">客户订单查询</h2>
      </div>
      <span v-if="outcome === 'hit'" class="rc-badge rc-badge--info">
        <span class="rc-dot"></span>{{ rows.length }} 笔订单
      </span>
    </div>

    <div class="rc-card co-filter">
      <div class="rc-panel-title" style="margin-bottom:14px">
        查询条件 <span class="rc-sub">输入客户订单号，回车或点查询</span>
      </div>
      <el-form inline @submit.prevent="doQuery">
        <el-form-item label="客户订单号">
          <el-input
            v-model="keyword"
            clearable
            placeholder="例如 DRTC_RO_20260921_GO0019"
            style="width:320px"
            @keyup.enter="doQuery"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="loading" @click="doQuery">查询</el-button>
        </el-form-item>
      </el-form>
    </div>

    <div v-if="outcome === 'empty'" class="rc-card co-empty">
      未查询到客户订单号「{{ searched }}」
    </div>

    <article v-for="row in rows" :key="row.caseId" class="rc-card co-order">
      <header class="co-order-head">
        <div>
          <div class="rc-eyebrow">客户订单号</div>
          <div class="co-work rc-mono">{{ row.workId || searched }}</div>
        </div>
        <el-tag size="small" :type="statusType(row.caseStatus)">{{ row.caseStatusName || '未知状态' }}</el-tag>
      </header>

      <p v-if="row.detailError" class="co-warn">{{ row.detailError }}，下面是匹配到的摘要。</p>

      <section class="co-block">
        <div class="rc-panel-title">订单</div>
        <dl class="co-grid">
          <div><dt>案例编号</dt><dd class="rc-mono">{{ text(row.caseId) }}</dd></div>
          <div><dt>报案时间</dt><dd>{{ text(row.caseReptTime) }}</dd></div>
          <div><dt>救援来源</dt><dd>{{ text(row.caseFromOrgName) }}</dd></div>
          <div><dt>救援类型</dt><dd>{{ text(row.rescueTypeName) }}</dd></div>
          <div><dt>救援项目</dt><dd>{{ text(row.rescueCategoryName) }}</dd></div>
        </dl>
      </section>

      <section class="co-block">
        <div class="rc-panel-title">车辆与车主</div>
        <dl class="co-grid">
          <div><dt>车牌</dt><dd>{{ text(row.vehNo) }}</dd></div>
          <div><dt>车主</dt><dd>{{ text(row.userName) }}</dd></div>
          <div><dt>电话</dt><dd class="rc-mono">{{ text(row.userPhone) }}</dd></div>
          <div><dt>车架号</dt><dd class="rc-mono">{{ text(row.vehIdentiNo) }}</dd></div>
          <div v-if="row.rescueJsName"><dt>技师</dt><dd>{{ text(row.rescueJsName) }}</dd></div>
        </dl>
      </section>

      <section class="co-block">
        <div class="rc-panel-title">地点</div>
        <dl class="co-grid co-grid--stack">
          <div>
            <dt>救援地址</dt>
            <dd>{{ joinPlace(row.rescueCityName, row.rescueCountyName, row.rescueAddress) }}</dd>
          </div>
          <div>
            <dt>目的地</dt>
            <dd>{{ text(row.destAddress) }}</dd>
          </div>
        </dl>
      </section>

      <section v-if="row.remark" class="co-block">
        <div class="rc-panel-title">说明</div>
        <pre class="co-remark">{{ row.remark }}</pre>
      </section>
    </article>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { taskApi } from '@/api/task'
import type { OrderDetail } from '@/types/task'

interface OrderCard extends OrderDetail {
  vehIdentiNo?: string
  remark?: string
  caseReptTime?: string
  caseFromOrgName?: string
  rescueTypeName?: string
  detailError?: string
}

const keyword = ref('')
const searched = ref('')
const loading = ref(false)
const outcome = ref<'idle' | 'empty' | 'hit' | 'error'>('idle')
const rows = ref<OrderCard[]>([])

function text(value: unknown) {
  if (value == null || value === '') return '—'
  return String(value)
}

function joinPlace(...parts: Array<string | undefined>) {
  const joined = parts.filter((part) => part && String(part).trim()).join(' ')
  return joined || '—'
}

function statusType(status: number | undefined) {
  if (status === 36) return 'success'
  if (status === 40) return 'info'
  if (status === 0) return 'warning'
  return 'primary'
}

function asCard(hit: Record<string, unknown>, detail: Partial<OrderDetail> | null, detailError: string): OrderCard {
  const merged = { ...(hit || {}), ...(detail || {}) } as OrderCard
  merged.caseId = String(merged.caseId || hit.caseId || '')
  merged.workId = String(detail?.workId || '')
  if (detailError) merged.detailError = detailError
  return merged
}

/** 没等结果又查另一个号时，只认最后一次 */
let seq = 0

async function doQuery() {
  const key = keyword.value.trim()
  if (!key) {
    ElMessage.warning('请输入客户订单号')
    return
  }
  const mine = ++seq
  loading.value = true
  searched.value = key
  outcome.value = 'idle'
  rows.value = []
  try {
    const data = await taskApi.queryCaseByCustomerKey(key)
    const hits = Array.isArray(data) ? data : []
    const cards = await Promise.all(hits.map(async (hit) => {
      const caseId = String(hit.caseId ?? '').trim()
      if (!caseId) return asCard(hit, null, '匹配结果没有案例编号')
      try {
        const detail = await taskApi.queryOrder(caseId)
        return asCard(hit, detail, '')
      } catch {
        return asCard(hit, null, '订单详情加载失败')
      }
    }))
    if (mine !== seq) return
    rows.value = cards
    outcome.value = cards.length ? 'hit' : 'empty'
  } catch {
    if (mine !== seq) return
    rows.value = []
    outcome.value = 'error'
  } finally {
    if (mine === seq) loading.value = false
  }
}
</script>

<style scoped>
.co { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.co-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.co-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.co-filter { padding: 18px 20px; }
.co-filter :deep(.el-form-item) { margin-bottom: 0; margin-right: 18px; }
@media (max-width: 768px) { .co-filter :deep(.el-form-item:not(:last-child)) { margin: 0 0 12px; } }
@media (max-width: 768px) {
  .co-filter :deep(.el-input) { width: 100% !important; }
}
.co-empty { padding: 28px 20px; color: var(--rc-text-3); text-align: center; }

.co-order { padding: 18px 20px 8px; }
.co-order-head {
  display: flex; align-items: flex-start; justify-content: space-between; gap: 12px;
  margin-bottom: 8px;
}
.co-work { margin-top: 4px; font-size: 18px; font-weight: 700; color: var(--rc-text); word-break: break-all; }
.co-warn { margin: 0 0 8px; font-size: 13px; color: var(--el-color-warning); }
.co-block { padding: 12px 0 14px; border-top: 1px solid var(--rc-border); }
.co-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 12px 18px;
  margin: 12px 0 0;
}
.co-grid--stack { grid-template-columns: 1fr; }
.co-grid dt { font-size: 12px; color: var(--rc-text-3); margin-bottom: 2px; }
.co-grid dd { margin: 0; font-size: 14px; color: var(--rc-text); word-break: break-word; }
.co-remark {
  margin: 12px 0 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.6;
  color: var(--rc-text-2);
}
</style>
