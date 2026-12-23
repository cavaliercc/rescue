<!-- 默认收起的两组：低频参数（技师 / 车辆 / 派单），以及调试用的手动派单和四个步骤 -->
<template>
  <el-collapse v-model="opened" class="tv-collapse">
    <el-collapse-item name="params">
      <template #title>
        <div class="tv-collapse-head">
          <span>高级参数（技师 / 车辆 / 派单）</span>
          <span class="tv-collapse-sub">{{ form.jisName || '未填技师' }} · 机构 {{ form.rescueOrgId || '-' }}</span>
        </div>
      </template>
      <el-form-item label="任务号 (taskId)">
        <el-input v-model="form.taskId" placeholder="如：12345" clearable>
          <template #append>
            <el-button :loading="order.fetchingTaskId" @click="order.fetchTaskId">自动获取</el-button>
          </template>
        </el-input>
      </el-form-item>
      <el-form-item label="救援机构ID">
        <el-input v-model="form.rescueOrgId" placeholder="如：1057" clearable />
      </el-form-item>
      <el-form-item label="预计到达时间(分)">
        <el-input-number v-model="form.estArrDur" :min="1" :max="120" controls-position="right" style="width: 120px" />
      </el-form-item>
      <el-form-item label="技师ID (jisId)">
        <el-input v-model="form.jisId" placeholder="如：18092009172999000001" clearable />
      </el-form-item>
      <el-form-item label="技师姓名 (jisName)">
        <el-input v-model="form.jisName" placeholder="如：赵万锋" clearable />
      </el-form-item>
      <el-form-item label="车辆ID (vehId)">
        <el-input v-model="form.vehId" placeholder="如：3717" clearable />
      </el-form-item>
      <el-form-item label="车牌号 (vehNo)">
        <el-input v-model="form.vehNo" placeholder="如：京AB1234" clearable />
      </el-form-item>
      <el-form-item label="公司名称 (companyName)">
        <el-input v-model="form.companyName" placeholder="如：南京三盟事故救援中心" clearable />
      </el-form-item>
      <el-form-item label="公司ID (companyId)">
        <el-input v-model="form.companyId" placeholder="如：1030" clearable />
      </el-form-item>
    </el-collapse-item>

    <el-collapse-item name="manual">
      <template #title>
        <div class="tv-collapse-head">
          <span>手动干预（派单与 4 节点单步）</span>
          <span class="tv-collapse-sub">调试用</span>
        </div>
      </template>
      <div class="grid grid-cols-2 gap-2 mb-2">
        <el-button class="w-full" size="small" :loading="order.acting === 'assign'" :disabled="!order.canAct" @click="order.assign">派单给救援公司</el-button>
        <el-button class="w-full" size="small" :loading="order.acting === 'dispatch'" :disabled="!order.canAct" @click="order.dispatch">调度技师</el-button>
      </div>
      <div class="grid grid-cols-2 gap-2">
        <el-button class="w-full" size="small" :loading="order.acting === 'sign'" :disabled="!order.canAct" @click="order.technicianStep('sign')">技师签收</el-button>
        <el-button class="w-full" size="small" :loading="order.acting === 'arrive'" :disabled="!order.canAct" @click="order.technicianStep('arrive')">技师到达</el-button>
        <el-button class="w-full" size="small" :loading="order.acting === 'start'" :disabled="!order.canAct" @click="order.technicianStep('start')">技师开始</el-button>
        <el-button class="w-full" size="small" type="success" :loading="order.acting === 'complete'" :disabled="!order.canAct" @click="order.technicianStep('complete')">完成</el-button>
      </div>
    </el-collapse-item>
  </el-collapse>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import type { TaskForm } from '@/composables/useTaskForm'
import type { TaskOrder } from '@/composables/useTaskOrder'

defineProps<{ form: TaskForm; order: TaskOrder }>()

const opened = ref<string[]>([])
</script>

<style scoped>
.tv-collapse { border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); overflow: hidden; margin-top: 6px; }
.tv-collapse :deep(.el-collapse-item__header) {
  padding: 0 12px; height: 38px; line-height: 38px; font-size: 12px; font-weight: 600;
  background: var(--rc-surface-2); color: var(--rc-text);
}
.tv-collapse :deep(.el-collapse-item__wrap) { background: transparent; }
.tv-collapse :deep(.el-collapse-item__content) { padding: 12px; }
.tv-collapse-head { display: flex; align-items: center; justify-content: space-between; width: 100%; padding-right: 8px; gap: 8px; }
.tv-collapse-sub { font-size: 12px; font-weight: 400; color: var(--rc-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
