<!-- 身份与令牌：平时只有一条摘要，点开才看得到坐席、两位技师各自的令牌 -->
<template>
  <el-card shadow="never" body-style="padding: 12px 18px;">
    <div class="tv-token-bar">
      <div class="tv-token-summary">
        <span class="rc-panel-title" style="margin:0">身份与令牌</span>
        <el-tag v-if="tokens.esbToken" type="success" size="small" class="shrink-0">
          {{ tokens.esbManual ? 'ESB 手动令牌' : 'ESB 已获取' }}
        </el-tag>
        <el-tag v-else-if="tokens.tokenLoading" type="info" size="small" class="shrink-0">获取中…</el-tag>
        <el-tag v-else type="danger" size="small" class="shrink-0">未获取</el-tag>
        <el-radio-group v-model="tokens.tokenSource" size="small" @change="tokens.onTokenSourceChange">
          <el-radio-button value="auto">自动 ESB</el-radio-button>
          <el-radio-button v-for="tech in TECHS" :key="tech.key" :value="tech.key">{{ tech.label }}技师</el-radio-button>
        </el-radio-group>
      </div>
      <div class="tv-token-ops">
        <el-button size="small" :loading="tokens.tokenLoading" @click="tokens.fetchToken(true)">刷新 ESB</el-button>
        <el-button size="small" link type="primary" @click="expanded = !expanded">
          {{ expanded ? '收起令牌明细 ▲' : '展开令牌明细 ▼' }}
        </el-button>
      </div>
    </div>

    <div v-if="expanded" class="flex flex-col gap-3 mt-3 pt-3 border-t border-gray-200/30">
      <div class="flex items-center gap-3">
        <span class="text-sm text-rc-2 font-medium whitespace-nowrap w-24">ESB Token：</span>
        <div class="flex items-center gap-2 flex-1">
          <span class="text-xs text-rc-3 truncate flex-1">{{ tokens.tokenHint }}</span>
          <el-button size="small" :disabled="!tokens.esbToken" @click="tokens.copyAutoToken">复制</el-button>
          <el-button size="small" :loading="tokens.tokenLoading" @click="tokens.fetchToken(true)">重新获取</el-button>
        </div>
      </div>
      <div class="flex items-start gap-3">
        <span class="text-sm text-rc-2 font-medium whitespace-nowrap w-24 pt-1">技师 Token：</span>
        <div class="flex flex-col gap-2 flex-1">
          <div v-for="tech in TECHS" :key="tech.key" class="flex items-center gap-2 w-full">
            <el-tag v-if="tokens.techState[tech.key].token" type="success" class="shrink-0">
              <el-icon class="align-middle"><CircleCheck /></el-icon>
              已获取
            </el-tag>
            <el-tag v-else-if="tokens.techState[tech.key].loading" type="info" class="shrink-0">获取中…</el-tag>
            <el-tag v-else type="info" class="shrink-0">未获取</el-tag>
            <span class="text-xs text-rc-3 truncate flex-1">{{ tokens.techState[tech.key].hint }}</span>
            <el-button size="small" :disabled="!tokens.techState[tech.key].token" @click="tokens.copyTech(tech.key)">复制</el-button>
            <el-button size="small" :loading="tokens.techState[tech.key].loading" @click="tokens.fetchTech(tech.key)">{{ tech.button }}</el-button>
          </div>
        </div>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { CircleCheck } from '@element-plus/icons-vue'
import { TECHS, type TaskTokens } from '@/composables/useTaskTokens'

defineProps<{ tokens: TaskTokens }>()

const expanded = ref(false)
</script>

<style scoped>
.tv-token-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.tv-token-summary { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.tv-token-ops { display: flex; align-items: center; gap: 8px; }
</style>
