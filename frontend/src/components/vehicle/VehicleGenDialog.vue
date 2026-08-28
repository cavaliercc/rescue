<template>
  <el-dialog :model-value="modelValue" title="一键造数" width="520px" destroy-on-close append-to-body @update:model-value="close">
    <el-form :model="opts" label-width="110px" size="default">
      <el-form-item label="生成条数">
        <el-input-number v-model="opts.count" :min="1" :max="200" :step="5" />
        <span class="vg-tip">一次最多 200 条</span>
      </el-form-item>
      <el-form-item label="所属供应商">
        <el-select v-if="!fixedSupplierId" v-model="opts.supplierId" class="vg-w">
          <el-option label="随机（全部供应商）" value="" />
          <el-option v-for="s in SUPPLIERS" :key="s.id" :label="`${s.city} · ${s.name}`" :value="s.id" />
        </el-select>
        <el-input v-else :model-value="fixedSupplierName" disabled class="vg-w" />
      </el-form-item>
      <el-form-item label="审批状态">
        <el-select v-model="opts.status" class="vg-w">
          <el-option label="随机分布（各子页都有数据）" value="random" />
          <el-option v-for="(label, key) in APPROVAL_LABELS" :key="key" :label="`全部 ${label}`" :value="key" />
        </el-select>
      </el-form-item>
      <el-form-item label="临期比例">
        <el-slider v-model="opts.soonRatio" :max="100" :step="5" show-input size="small" class="vg-slider" />
      </el-form-item>
      <el-form-item label="过期比例">
        <el-slider v-model="opts.expiredRatio" :max="100" :step="5" show-input size="small" class="vg-slider" />
      </el-form-item>
      <div class="vg-note">
        临期 = 30 天内到期，过期 = 已经到期；比例随机落在年检或保单上，其余按正常有效期生成。
        车牌前缀跟随供应商所在地市，吨位与服务项目按车型规则匹配，附件为占位图。
      </div>
    </el-form>

    <template #footer>
      <el-button @click="close(false)">取消</el-button>
      <el-button type="primary" @click="submit">生成 {{ opts.count }} 条</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { APPROVAL_LABELS, SUPPLIERS } from '@/constants/vehicle'
import type { VehicleGenOptions } from '@/types/vehicle'

const props = defineProps<{
  modelValue: boolean
  /** 供应商侧固定为当前供应商 */
  fixedSupplierId?: string
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  generate: [opts: VehicleGenOptions]
}>()

const STORE_KEY = 'vehicle_gen_opts'

const opts = reactive<VehicleGenOptions>({
  count: 12,
  supplierId: props.fixedSupplierId ?? '',
  status: 'random',
  soonRatio: 20,
  expiredRatio: 10,
})

// 上次的造数条件（条数 / 比例 / 状态）留在本地，供应商由页面决定
try {
  const saved = JSON.parse(localStorage.getItem(STORE_KEY) || '{}')
  Object.assign(opts, saved, { supplierId: props.fixedSupplierId ?? saved.supplierId ?? '' })
} catch {
  // 忽略坏数据
}

const fixedSupplierName = computed(
  () => SUPPLIERS.find((s) => s.id === props.fixedSupplierId)?.name ?? '',
)

watch(
  () => props.fixedSupplierId,
  (id) => {
    if (id) opts.supplierId = id
  },
)

function submit() {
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
.vg-slider { width: 300px; }
.vg-tip { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }
.vg-note {
  font-size: 12px; line-height: 1.7; color: var(--rc-text-3);
  background: var(--rc-surface-2); border-radius: var(--rc-radius-sm); padding: 10px 12px;
}
</style>
