<!-- 起点 / 终点：填地名或经纬度，查到坐标后显示在下面 -->
<template>
  <div class="mb-1 font-medium text-sm text-rc-2">{{ label }}</div>
  <el-form-item :prop="prop">
    <el-input v-model="address" :placeholder="placeholder" clearable :disabled="disabled" @blur="emit('locate')">
      <template #append>
        <el-button :loading="loading" :icon="Search" :disabled="disabled" @click="emit('locate')" />
      </template>
    </el-input>
  </el-form-item>
  <div v-if="coord" class="flex items-center gap-1 -mt-3 mb-3">
    <el-icon class="text-rc-success"><CircleCheck /></el-icon>
    <span class="text-xs text-rc-3">
      {{ coord.lon }}, {{ coord.lat }}
    </span>
    <el-button link size="small" @click="emit('clear')">清除</el-button>
  </div>
</template>

<script setup lang="ts">
import { CircleCheck, Search } from '@element-plus/icons-vue'

defineProps<{
  label: string
  /** 表单校验用的字段名 */
  prop: string
  placeholder: string
  coord: { lon: string; lat: string } | null
  loading: boolean
  disabled: boolean
}>()
const address = defineModel<string>({ required: true })
const emit = defineEmits<{ locate: []; clear: [] }>()
</script>
