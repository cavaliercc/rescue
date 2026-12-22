<template>
  <el-drawer :model-value="modelValue" title="历史对话" size="min(440px, 92vw)" append-to-body
             @update:model-value="emit('update:modelValue', $event)" @open="reload">
    <div v-loading="loading" class="cv">
      <el-alert v-if="error" type="error" :closable="false" show-icon :title="error" />
      <div v-else-if="!loading && !rows.length" class="cv-empty">还没有存下来的对话</div>
      <div v-for="c in rows" :key="c.id" class="cv-row" :class="{ 'cv-row--on': c.id === currentId }">
        <button type="button" class="cv-open" :disabled="busy" @click="emit('open', c.id)">
          <span class="cv-title">{{ c.title }}</span>
          <span class="cv-meta">{{ formatTime(c.updatedAt) }} · {{ c.turns }} 条{{ c.id === currentId ? ' · 当前' : '' }}</span>
        </button>
        <el-popconfirm title="删掉这个对话？删了找不回来" confirm-button-text="删除" cancel-button-text="取消" width="220" @confirm="emit('remove', c.id)">
          <template #reference>
            <button type="button" class="cv-del" :disabled="busy" :aria-label="`删除对话：${c.title}`">删除</button>
          </template>
        </el-popconfirm>
      </div>
      <div v-if="rows.length" class="cv-tip">同一个登录账号的对话都在这里，最多留最近 100 个。</div>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { agentApi, AgentAuthError, type ConversationRow } from '@/api/agent'

defineProps<{ modelValue: boolean; currentId: string; busy: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; open: [string]; remove: [string]; authLost: [] }>()

const rows = ref<ConversationRow[]>([])
const loading = ref(false)
const error = ref('')

async function reload() {
  loading.value = true
  try {
    rows.value = await agentApi.conversations()
    error.value = ''
  } catch (e) {
    if (e instanceof AgentAuthError) return emit('authLost')
    error.value = `读取失败：${(e as Error).message}`
  } finally {
    loading.value = false
  }
}

function formatTime(ms: number) {
  return new Date(ms).toLocaleString('zh-CN', {
    timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
  })
}

defineExpose({ reload })
</script>

<style scoped>
.cv { display: flex; flex-direction: column; gap: 8px; min-height: 80px; }
.cv-empty, .cv-tip { font-size: 12px; color: var(--rc-text-3); }
.cv-row { display: flex; align-items: center; gap: 8px; border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); padding: 4px 10px; background: var(--rc-surface-2); }
.cv-row--on { border-color: var(--rc-primary); }
.cv-open { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; padding: 6px 0; border: none; background: none; text-align: left; cursor: pointer; }
.cv-title { font-size: 14px; color: var(--rc-text); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cv-meta { font-size: 12px; color: var(--rc-text-3); }
.cv-open:hover:not(:disabled) .cv-title { color: var(--rc-primary); }
.cv-del { border: none; background: none; font-size: 12px; color: var(--rc-text-3); cursor: pointer; padding: 6px; }
.cv-del:hover:not(:disabled) { color: var(--rc-danger); }
.cv-open:disabled, .cv-del:disabled { cursor: not-allowed; opacity: 0.6; }
</style>
