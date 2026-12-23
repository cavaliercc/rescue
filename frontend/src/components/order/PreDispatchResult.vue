<template>
  <span v-if="!entries?.length" class="pr-none">—</span>
  <ul v-else class="pr">
    <li v-for="e in entries" :key="e.orgId">
      <el-tag size="small" effect="plain" :type="e.status === 'ok' ? 'success' : e.status === 'fail' ? 'danger' : 'info'">{{ e.orgId }}</el-tag>
      <span v-if="e.status === 'ok'">{{ e.jisName }} · {{ e.vehNo }} · {{ e.minutes }} 分钟</span>
      <span v-else :class="{ 'pr-error': e.status === 'fail' }">{{ e.message }}</span>
    </li>
  </ul>
</template>

<script setup lang="ts">
import type { PreDispatchEntry } from '@/api/preDispatch'

/** 一单在各救援公司的预派单结果 */
defineProps<{ entries?: PreDispatchEntry[] }>()
</script>

<style scoped>
.pr { margin: 0; padding: 0; list-style: none; display: flex; flex-direction: column; gap: 3px; font-size: 12px; line-height: 1.6; color: var(--rc-text-2); }
.pr-none { color: var(--rc-text-3); }
.pr-error { color: var(--rc-danger); }
</style>
