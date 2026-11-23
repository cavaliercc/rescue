<template>
  <el-dialog :model-value="modelValue" title="一键造数" width="540px" destroy-on-close append-to-body @update:model-value="close">
    <el-form :model="opts" label-width="110px" size="default">
      <el-form-item label="生成条数">
        <el-input-number v-model="opts.count" :min="1" :max="50" :step="5" />
        <span class="vg-tip">逐条提交，一次最多 50 辆</span>
      </el-form-item>
      <el-form-item label="companyId" required>
        <el-input-number
          v-model="opts.companyId"
          :min="1"
          :controls="false"
          placeholder="请输入 companyId"
          class="vg-num"
        />
        <el-button link type="primary" class="vg-pick" @click="useCurrent">用当前供应商</el-button>
      </el-form-item>
      <el-form-item label="供应商名称">
        <el-input :model-value="matchedName" disabled class="vg-w" placeholder="按 companyId 匹配，仅作核对" />
      </el-form-item>
      <el-form-item label="临期比例">
        <el-slider v-model="opts.soonRatio" :max="100" :step="5" show-input size="small" class="vg-slider" />
      </el-form-item>
      <el-form-item label="过期比例">
        <el-slider v-model="opts.expiredRatio" :max="100" :step="5" show-input size="small" class="vg-slider" />
      </el-form-item>
      <el-form-item label="附带证照">
        <el-switch v-model="opts.withPhotos" active-text="生成占位图" inactive-text="不带附件" />
      </el-form-item>
      <div class="vg-fields">
        <div class="vg-fields-title">按「车辆信息新增」的字段造数</div>
        <div class="vg-fields-body">
          车牌号 · 车架号(VIN) · 车辆类型 · 车牌颜色 · 车辆归属 · 车辆吨位 ·
          三种保单（保单号 + 起止时间，按比例随机「有 / 无」）· 年检有效期 ·
          六张附件（车辆照片 / 行驶证正副本 / 三张保单）由后端生成占位图。
          车辆编号由平台自动生成，不提交。
        </div>
      </div>

      <div class="vg-warn">
        <el-icon><WarningFilled /></el-icon>
        <span>
          这些车辆会真实写入 SOS 平台（逐条调用 vehicle/manage/add）。造完可在列表里删除。
        </span>
      </div>
    </el-form>

    <template #footer>
      <el-button @click="close(false)">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">
        提交 {{ opts.count }} 辆到平台
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { ElMessage } from 'element-plus'

export interface GenOptions {
  count: number
  /** 造数写到哪个供应商名下，手工录入 */
  companyId?: number
  soonRatio: number
  expiredRatio: number
  withPhotos: boolean
}

const props = defineProps<{
  modelValue: boolean
  /** 页面上当前选中的供应商，点「用当前供应商」时填进来 */
  companyId?: number
  companyName: string
  /** 供应商名录，用 companyId 反查名称便于核对 */
  companies: Array<{ companyId: number; companyName: string }>
  submitting?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  generate: [opts: GenOptions]
}>()

const STORE_KEY = 'vehicle_gen_opts'

const opts = reactive<GenOptions>({
  count: 5,
  companyId: undefined,
  soonRatio: 20,
  expiredRatio: 10,
  withPhotos: true,
})

try {
  Object.assign(opts, JSON.parse(localStorage.getItem(STORE_KEY) || '{}'))
} catch {
  // 忽略坏数据
}

// 弹窗打开时，若还没填过 companyId 就带上页面当前选中的供应商
watch(
  () => props.modelValue,
  (open) => {
    if (open && !opts.companyId) opts.companyId = props.companyId
  },
  { immediate: true },
)

const matchedName = computed(
  () => props.companies.find((c) => c.companyId === opts.companyId)?.companyName || '',
)

function useCurrent() {
  opts.companyId = props.companyId
}

function submit() {
  if (!opts.companyId) {
    ElMessage.warning('请填写 companyId')
    return
  }
  if (opts.soonRatio + opts.expiredRatio > 100) {
    ElMessage.warning('临期比例 + 过期比例不能超过 100%')
    return
  }
  localStorage.setItem(STORE_KEY, JSON.stringify(opts))
  emit('generate', { ...opts })
}

function close(value: boolean) {
  emit('update:modelValue', value)
}
</script>

<style scoped>
.vg-w { width: 320px; }
.vg-num { width: 180px; }
.vg-num :deep(.el-input__inner) { text-align: left; }
.vg-pick { margin-left: 10px; }
.vg-fields {
  font-size: 12px; line-height: 1.7; color: var(--rc-text-2);
  background: var(--rc-surface-2); border-radius: var(--rc-radius-sm); padding: 10px 12px; margin-bottom: 10px;
}
.vg-fields-title { font-weight: 700; color: var(--rc-text); margin-bottom: 4px; }
.vg-fields-body { color: var(--rc-text-3); }
.vg-slider { width: 300px; }
.vg-tip { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }
.vg-warn {
  display: flex; gap: 8px; align-items: flex-start;
  font-size: 12px; line-height: 1.7; color: var(--rc-warning);
  background: var(--rc-warning-soft); border-radius: var(--rc-radius-sm); padding: 10px 12px;
}
</style>
