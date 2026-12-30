<template>
  <el-drawer :model-value="modelValue" title="操作记录" size="min(760px, 100vw)" append-to-body
             @update:model-value="emit('update:modelValue', $event)" @open="reload">
    <div class="ah">
      <div class="ah-filters">
        <el-input v-model="q.keyword" size="small" clearable placeholder="订单号 / 关键词" class="ah-kw" @keyup.enter="search" @clear="search" />
        <el-select v-model="q.tool" size="small" clearable placeholder="全部操作" class="ah-sel" @change="search">
          <el-option v-for="(label, k) in TOOL_LABEL" :key="k" :label="label" :value="k" />
        </el-select>
        <el-select v-model="q.status" size="small" clearable placeholder="全部状态" class="ah-sel" @change="search">
          <el-option v-for="(label, k) in STATUS_LABEL" :key="k" :label="label" :value="k" />
        </el-select>
        <el-checkbox v-model="q.mine" size="small" @change="search">只看我的</el-checkbox>
        <el-button size="small" :loading="loading" @click="reload">刷新</el-button>
      </div>
      <el-alert v-if="page && !page.persistent" type="warning" :closable="false" show-icon
                title="操作记录表不可用（数据库没连上），记录只写在后端日志里" />
      <el-alert v-if="error" type="error" :closable="false" show-icon :title="error" />

      <el-table :data="page?.rows || []" size="small" row-key="id" v-loading="loading" class="ah-table">
        <el-table-column type="expand">
          <template #default="{ row }">
            <div class="ah-detail">
              <div class="ah-detail-label">确认说明</div>
              <pre class="ah-pre">{{ row.summary || '—' }}</pre>
              <template v-if="row.result">
                <div class="ah-detail-label">执行结果</div>
                <pre class="ah-pre">{{ row.result }}</pre>
              </template>
              <template v-if="row.error">
                <div class="ah-detail-label">失败原因</div>
                <pre class="ah-pre ah-pre--error">{{ row.error }}</pre>
              </template>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="150">
          <template #default="{ row }"><span class="rc-mono">{{ row.createdAt }}</span></template>
        </el-table-column>
        <el-table-column label="操作人" prop="owner" width="90" show-overflow-tooltip />
        <el-table-column label="操作" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="ah-tool">{{ TOOL_LABEL[row.tool] || row.tool }}</span>{{ row.title }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="86">
          <template #default="{ row }">
            <span class="rc-badge" :class="STATUS_BADGE[row.status]">{{ STATUS_LABEL[row.status] || row.status }}</span>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="70" align="right">
          <template #default="{ row }">{{ row.durationMs != null && row.status !== 'cancelled' ? formatMs(row.durationMs) : '' }}</template>
        </el-table-column>
      </el-table>

      <el-pagination v-if="(page?.total || 0) > q.size" class="ah-pager" size="small" layout="prev, pager, next, total"
                     :total="page?.total || 0" :page-size="q.size" v-model:current-page="q.page" @current-change="reload" />
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { agentApi, AgentAuthError, type ActionLogPage } from '@/api/agent'

/** AI助手写操作的留痕（agent_action_log）：谁、什么时候、确认了什么、结果如何 */
defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; authLost: [] }>()

const TOOL_LABEL: Record<string, string> = {
  create_orders: '建单', multi_order_send: '多订单发起', pre_accept: '预派单接单', simulate_order: '模拟', simulate_orders: '批量模拟', resume_order: '续跑', h5_prepare: 'H5 准备', h5_start: 'H5 模拟', cancel_task: '撤回技师', dispatch_order: '派单调度', empty_run: '空驶', retract_order: '收回订单', supplier_return: '供应商退回', cancel_order: '取消订单', cancel_orders: '批量取消', submit_report: '报备', report_run: '批量报备', report_cancel: '取消测试单', task_control: '任务控制',
  audit_order: '核算审核', settle_order: '核算全流程', settle_orders: '批量核算', cancel_settle: '撤销结算', return_cost: '核算退回', skip_cost: '核算不结算', add_duty_record: '值班记录', respond_order: '响应异常', update_rescue_category: '改服务项目', arrive_order: '提前到达', update_book_time: '改预约时间', add_rescue_case: '追加救援', update_address: '改地址', reorder_case: '重新下单',
}
const STATUS_LABEL: Record<string, string> = {
  done: '已执行', partial: '有未通过', failed: '执行失败', cancelled: '已取消', expired: '已过期', pending: '待确认',
}
const STATUS_BADGE: Record<string, string> = {
  done: 'rc-badge--running', partial: 'rc-badge--paused', failed: 'rc-badge--danger', cancelled: 'rc-badge--idle', expired: 'rc-badge--idle', pending: 'rc-badge--paused',
}

const q = reactive({ keyword: '', tool: '', status: '', mine: false, page: 1, size: 20 })
const page = ref<ActionLogPage | null>(null)
const loading = ref(false)
const error = ref('')

async function reload() {
  loading.value = true
  try {
    page.value = await agentApi.actionLog({ ...q, keyword: q.keyword.trim() })
    error.value = page.value.error ? `查询失败：${page.value.error}` : ''
  } catch (e) {
    if (e instanceof AgentAuthError) return emit('authLost')
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}

function search() {
  q.page = 1
  reload()
}

function formatMs(ms: number) {
  return ms < 1000 ? `${ms}ms` : `${(ms / 1000).toFixed(ms < 10000 ? 1 : 0)}s`
}
</script>

<style scoped>
.ah { display: flex; flex-direction: column; gap: 10px; }
.ah-filters { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
.ah-kw { width: 180px; }
.ah-sel { width: 120px; }
.ah-tool { display: inline-block; margin-right: 6px; padding: 0 6px; border-radius: 4px; font-size: 12px; background: var(--rc-surface-3); color: var(--rc-text-2); }
.ah-detail { padding: 4px 16px 8px 48px; display: flex; flex-direction: column; gap: 4px; }
.ah-detail-label { font-size: 12px; color: var(--rc-text-3); }
.ah-pre { margin: 0; white-space: pre-wrap; word-break: break-all; font-size: 12px; line-height: 1.6; color: var(--rc-text); background: var(--rc-surface-2); border-radius: 6px; padding: 8px 10px; }
.ah-pre--error { color: var(--rc-danger); }
.ah-pager { justify-content: flex-end; }
</style>
