<template>
  <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent>
    <div class="oc-grid">
      <el-form-item label="地市" prop="cityPath" class="oc-wide">
        <!-- 名称要等高德返回才显示得出来，这期间用存过的名字垫着，免得以为没选 -->
        <el-cascader v-model="form.cityPath" :props="cityProps" class="w-full" :placeholder="cityLabel || '选择省 / 地市'" filterable />
      </el-form-item>
      <el-form-item label="条数" prop="count">
        <el-input-number v-model="form.count" :min="1" :max="200" controls-position="right" class="w-full" />
      </el-form-item>
      <el-form-item label="来源机构ID" prop="caseFromOrgId">
        <el-input-number v-model="form.caseFromOrgId" :min="1" controls-position="right" class="w-full" placeholder="例：1069" />
      </el-form-item>
      <el-form-item label="救援类型">
        <el-select v-model="form.rescueType" class="w-full">
          <el-option v-for="t in RESCUE_TYPES" :key="t.value" :value="t.value" :label="t.label" />
        </el-select>
      </el-form-item>
      <el-form-item label="救援项目">
        <el-select v-model="form.rescueCategory" class="w-full" filterable>
          <el-option v-for="c in RESCUE_CATEGORIES" :key="c.value" :value="c.value" :label="c.label" />
        </el-select>
      </el-form-item>
      <el-form-item label="目的地里程（km）" prop="mileageKm" class="oc-wide">
        <div class="oc-dest">
          <el-switch v-model="form.withDest" aria-label="生成目的地" />
          <el-input-number v-if="form.withDest" v-model="form.mileageKm" :min="0.5" :max="500" :step="1" :precision="1" controls-position="right" class="oc-grow" />
          <span v-else class="oc-note">不生成目的地</span>
        </div>
      </el-form-item>
    </div>

    <el-button link type="primary" class="oc-more" @click="more = !more">
      {{ more ? '收起更多条件' : '更多条件：车主信息、故障描述、撒点半径…' }}
    </el-button>

    <div v-show="more" class="oc-grid">
      <el-form-item label="车主信息">
        <div class="oc-dest">
          <el-switch v-model="form.randomOwner" aria-label="随机车主信息" />
          <span class="oc-note">{{ form.randomOwner ? '每单随机车牌 / 姓名 / 手机' : '所有订单用下面填的' }}</span>
        </div>
      </el-form-item>
      <el-form-item v-if="form.randomOwner" label="车牌前缀">
        <el-input v-model="form.platePrefix" placeholder="例：苏A（选地市后自动带出）" />
      </el-form-item>
      <template v-else>
        <el-form-item label="车牌号" prop="vehNo"><el-input v-model="form.vehNo" placeholder="例：苏AB0065" /></el-form-item>
        <el-form-item label="用户姓名" prop="userName"><el-input v-model="form.userName" placeholder="用户姓名" /></el-form-item>
        <el-form-item label="用户手机" prop="userPhone"><el-input v-model="form.userPhone" placeholder="手机号" /></el-form-item>
      </template>
      <el-form-item label="故障描述"><el-input v-model="form.malfunctionDesc" placeholder="例：启动不了" /></el-form-item>
      <el-form-item label="备注"><el-input v-model="form.remark" placeholder="选填" /></el-form-item>
      <el-form-item label="车型代码"><el-input v-model="form.carKindCode" placeholder="例：A" /></el-form-item>
      <el-form-item label="座位数">
        <el-input-number v-model="form.seatCount" :min="1" :max="99" controls-position="right" class="w-full" />
      </el-form-item>
      <el-form-item label="撒点半径（km）">
        <el-input-number v-model="form.spreadKm" :min="1" :max="80" controls-position="right" class="w-full" />
      </el-form-item>
      <el-form-item label="里程浮动（±%）">
        <el-input-number v-model="form.mileageJitter" :min="0" :max="50" :step="5" :disabled="!form.withDest" controls-position="right" class="w-full" />
      </el-form-item>
      <el-form-item label="自动分配机构ID">
        <el-input-number v-model="form.autoAssignToOrgId" :min="1" controls-position="right" class="w-full" placeholder="选填，例：1057" />
      </el-form-item>
      <el-form-item label="每单间隔（毫秒）">
        <el-input-number v-model="form.sendIntervalMs" :min="0" :max="10000" :step="200" controls-position="right" class="w-full" />
      </el-form-item>
    </div>
  </el-form>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import type { CascaderProps, FormInstance, FormRules } from 'element-plus'
import { RESCUE_CATEGORIES, RESCUE_TYPES } from '@/constants/rescue'
import type { OrderForm } from '@/composables/useOrderGenerator'

/** 多订单的生成条件；form 是父组件 useOrderGenerator() 里的响应式对象，直接改它的字段 */
const props = defineProps<{ form: OrderForm; cityProps: CascaderProps; cityLabel: string }>()

const formRef = ref<FormInstance>()
const more = ref(false)

const need = (message: string, trigger = 'blur') => [{ required: true, message, trigger }]
const rules: FormRules = {
  cityPath: need('请选择地市', 'change'),
  count: need('请填写条数'),
  mileageKm: need('请填写里程'),
  caseFromOrgId: need('请输入来源机构ID'),
  vehNo: need('请输入车牌号'),
  userName: need('请输入用户姓名'),
  userPhone: [...need('请输入用户手机'), { pattern: /^\d{11}$/, message: '手机号是 11 位数字', trigger: 'blur' }],
}

async function validate(): Promise<boolean> {
  const ok = (await formRef.value?.validate().catch(() => false)) === true
  // 没填的可能在收起来的那部分里
  if (!ok && !props.form.randomOwner) more.value = true
  return ok
}
defineExpose({ validate })
</script>

<style scoped>
.oc-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 0 16px; }
.oc-grid :deep(.el-form-item) { margin-bottom: 16px; }
.oc-dest { display: flex; align-items: center; gap: 10px; width: 100%; }
.oc-grow { flex: 1; min-width: 0; }
.oc-note { font-size: 13px; color: var(--rc-text-2); }
.oc-more { margin: 0 0 14px; }

/* 手机上短字段两个一排，少滑一半 */
@media (max-width: 768px) {
  .oc-grid { grid-template-columns: 1fr 1fr; gap: 0 12px; }
  .oc-wide { grid-column: 1 / -1; }
}
</style>
