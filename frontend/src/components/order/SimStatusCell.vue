<template>
  <span v-if="!item" class="ss-none">—</span>
  <div v-else class="ss">
    <div class="ss-row">
      <span class="rc-badge" :class="ITEM_BADGE[item.state]">{{ ITEM_LABEL[item.state] }}</span>
      <span v-if="item.state === 'running'" class="rc-mono">{{ Math.round(item.progress || 0) }}%</span>
      <span v-if="item.tech">{{ item.tech }}</span>
      <el-tag v-if="reportTag" size="small" effect="plain" :type="reportTag.type">{{ reportTag.text }}</el-tag>
    </div>
    <div v-if="item.taskId" class="ss-flow">
      <span v-for="n in FLOW" :key="n.key" class="ss-step" :class="{ 'ss-step--on': item[n.key] }">
        <span class="ss-dot"></span>{{ n.label }}
      </span>
    </div>
    <div v-if="message" class="ss-msg" :class="{ 'ss-msg--error': item.state === 'failed' }" :title="message">{{ message }}</div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { BatchItem } from '@/api/agent'
import { FLOW, ITEM_BADGE, ITEM_LABEL } from '@/constants/batch'

/** 待发列表一行的模拟进度：状态 + 四步 + 说明；完整内容在「详情」里 */
const props = defineProps<{ item?: BatchItem }>()

/** 状态徽标已经写了「失败」，说明里不再重复 */
const message = computed(() => (props.item?.state === 'done' ? '' : props.item?.message?.replace(/^失败[:：]/, '') ?? ''))

const reportTag = computed(() => {
  const it = props.item
  if (!it || (!it.reportEnabled && !it.reportMessage)) return null
  if (!it.reportEnabled) return { text: '未报备', type: 'danger' as const }
  if (!it.reportDone) return { text: '待报备', type: 'warning' as const }
  return it.reportPlatformResult && !it.reportPlatformResult.startsWith('已提交')
    ? { text: '报备：平台失败', type: 'danger' as const }
    : { text: '已报备', type: 'success' as const }
})
</script>

<style scoped>
.ss { display: flex; flex-direction: column; gap: 4px; }
.ss-none { color: var(--rc-text-3); }
.ss-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ss-flow { display: flex; gap: 10px; flex-wrap: wrap; font-size: 12px; color: var(--rc-text-3); }
.ss-step { display: inline-flex; align-items: center; gap: 4px; white-space: nowrap; }
.ss-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--rc-border); }
.ss-step--on { color: var(--rc-text); }
.ss-step--on .ss-dot { background: var(--rc-success); }
.ss-msg {
  font-size: 12px; line-height: 1.5; color: var(--rc-text-2);
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden;
}
.ss-msg--error { color: var(--rc-danger); }
</style>
