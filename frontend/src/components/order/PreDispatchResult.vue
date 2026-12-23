<template>
  <span v-if="!entries?.length" class="pr-none">—</span>
  <ul v-else class="pr">
    <li v-for="e in entries" :key="e.orgId">
      <div class="pr-head">
        <span class="rc-badge" :class="PRE_BADGE[e.state]">{{ PRE_LABEL[e.state] }}</span>
        <span>{{ e.orgName || `公司 ${e.orgId}` }}</span>
      </div>
      <div v-if="e.state === 'ok'">{{ e.jisName }} · {{ e.vehNo }} · {{ e.minutes }} 分钟</div>
      <div v-else-if="e.message" :class="{ 'pr-error': e.state === 'fail' }">{{ e.message }}</div>
    </li>
  </ul>
</template>

<script setup lang="ts">
import type { PreEntry } from '@/api/multiOrder'
import { PRE_BADGE, PRE_LABEL } from '@/constants/batch'

/** 一单在各救援公司的预派单结果 */
defineProps<{ entries?: PreEntry[] }>()
</script>

<style scoped>
.pr { margin: 0; padding: 0; list-style: none; display: flex; flex-direction: column; gap: 6px; font-size: 12px; line-height: 1.6; color: var(--rc-text-2); word-break: break-word; }
.pr-head { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.pr-none { color: var(--rc-text-3); }
.pr-error { color: var(--rc-danger); }
</style>
