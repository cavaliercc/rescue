<!-- 任务跑完后问要不要把这条路线存成历史路线 -->
<template>
  <el-dialog v-model="routes.saveVisible" title="保存路线" width="400px" :close-on-click-modal="false" append-to-body>
    <el-form @submit.prevent>
      <el-form-item label="路线名称">
        <el-input
          v-model="routes.saveName"
          placeholder="如：南京南站-常州北站"
          maxlength="50"
          show-word-limit
          autofocus
        />
      </el-form-item>
      <div class="text-sm text-rc-3">
        <div>起点：{{ form.originAddress }}</div>
        <div>终点：{{ form.destAddress }}</div>
      </div>
    </el-form>
    <template #footer>
      <el-button @click="routes.saveVisible = false">跳过</el-button>
      <el-button type="primary" :loading="routes.saving" @click="routes.save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import type { SavedRoutes } from '@/composables/useSavedRoutes'
import type { TaskForm } from '@/composables/useTaskForm'

defineProps<{ routes: SavedRoutes; form: TaskForm }>()
</script>
