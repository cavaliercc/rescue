<template>
  <el-drawer :model-value="!!row" title="订单明细" size="min(440px, 100vw)" append-to-body @close="emit('close')">
    <dl v-if="row" class="od">
      <div v-for="[label, value] in lines" :key="label"><dt>{{ label }}</dt><dd>{{ value }}</dd></div>
    </dl>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { BatchItem } from '@/api/agent'
import type { OrderRow } from '@/api/multiOrder'
import { ITEM_LABEL } from '@/constants/batch'

/** 待发列表里一单的全部信息：订单、模拟、照片、报备 */
const props = defineProps<{ row: OrderRow | null; sim?: BatchItem }>()
const emit = defineEmits<{ close: [] }>()

const lines = computed<Array<[string, string]>>(() => {
  const r = props.row
  if (!r) return []
  const out: Array<[string, string | undefined]> = [
    ['订单号', r.caseId || '还没提交'],
    ['说明', r.message],
    ['提交时间', r.sentAt],
    ['车牌 / 车主', [r.vehNo, r.userName, r.userPhone].filter(Boolean).join(' · ')],
    ['救援地址', r.rescueAddress],
    ['救援坐标', r.rescueLon && `${r.rescueLon}, ${r.rescueLat}`],
    ['目的地', r.expdestAddress && `${r.expdestAddress}${r.distanceKm ? `（${r.distanceKm.toFixed(1)} km）` : ''}`],
    ['故障描述', r.cond?.malfunctionDesc],
    ['备注', r.cond?.remark],
  ]
  const s = props.sim
  if (s) {
    out.push(
      ['模拟', `${ITEM_LABEL[s.state]}${s.state === 'running' ? ` ${Math.round(s.progress || 0)}%` : ''}`],
      ['技师', s.tech],
      ['模拟说明', s.message],
      ['任务号', s.taskId],
      ['照片', s.photoMessage],
      ['技师流程报错', s.flowError],
    )
    if (s.reportEnabled || s.reportMessage) {
      out.push(['报备', `${s.reportEnabled ? (s.reportDone ? '已报备' : '还没到报备的时候') : '没有报备'}${s.reportMessage ? `：${s.reportMessage}` : ''}`])
    }
    if (s.reportDone) {
      const marks = [s.reportCustomerNotified && '已报备客户', s.reportCsIntervene && '客服介入'].filter(Boolean).join('、')
      out.push(['系统回复', [s.reportReply, marks && `（${marks}）`].filter(Boolean).join('')], ['平台同步', s.reportPlatformResult || '只在本系统内模拟'])
    }
  }
  return out.filter((l): l is [string, string] => !!l[1])
})
</script>

<style scoped>
.od { margin: 0; }
.od > div { display: grid; grid-template-columns: 92px 1fr; gap: 12px; padding: 9px 0; border-bottom: 1px solid var(--rc-border); }
.od dt { font-size: 13px; color: var(--rc-text-2); }
.od dd { margin: 0; font-size: 14px; line-height: 1.6; color: var(--rc-text); word-break: break-word; }
</style>
