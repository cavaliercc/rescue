<template>
  <el-dialog
    :model-value="modelValue"
    :title="title"
    width="1080px"
    top="6vh"
    destroy-on-close
    append-to-body
    @update:model-value="close"
  >
    <div v-if="form" class="vf">
      <!-- 左：基本信息 + 保单信息 -->
      <div class="vf-left">
        <el-form :model="form" label-width="96px" size="small" label-position="right">
          <div class="vf-section">车辆基本信息</div>
          <div v-if="lockBasic" class="vf-hint">
            审批通过的车辆，基本信息不可修改；保单、年检与附件更新后提交，将重新进入待审批。
          </div>
          <el-row :gutter="16">
            <el-col :span="12">
              <el-form-item label="车辆编号">
                <el-input
                  :model-value="form.vehId ? String(form.vehId) : ''"
                  disabled
                  placeholder="新增时由平台自动生成"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车牌号" required>
                <el-input v-model="form.plateNo" :disabled="lockBasic" placeholder="请输入车牌号" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车架号" required>
                <el-input v-model="form.vin" :disabled="lockBasic" placeholder="请输入车架号（VIN）" maxlength="17" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车辆类型" required>
                <el-select v-model="form.vehicleTypeCode" :disabled="lockBasic" placeholder="请选择" class="w-full">
                  <el-option v-for="t in vehTypes" :key="t.value" :label="t.label" :value="t.value" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车牌颜色" required>
                <el-select v-model="form.plateColor" :disabled="lockBasic" placeholder="请选择" class="w-full" filterable allow-create>
                  <el-option v-for="c in PLATE_COLORS" :key="c" :label="c" :value="c" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车辆归属" required>
                <el-radio-group v-model="form.ownership" :disabled="lockBasic">
                  <el-radio v-for="o in OWNERSHIPS" :key="o" :value="o">{{ o }}</el-radio>
                </el-radio-group>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车辆吨位">
                <el-input v-model="form.tonnage" :disabled="lockBasic" placeholder="按行驶证填写，如 8" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车主">
                <el-input v-model="form.ownerName" :disabled="lockBasic" placeholder="行驶证正本上的所有人" />
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="服务项目" required>
                <el-select v-model="form.serviceCategoryCodes" multiple collapse-tags collapse-tags-tooltip placeholder="请选择服务项目" class="w-full">
                  <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="特殊救援资质">
                <el-switch v-model="form.specialQualification" active-text="有" inactive-text="无" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="年检有效期" required>
                <el-date-picker
                  v-model="form.inspectionExpireAt"
                  type="datetime"
                  value-format="YYYY-MM-DD HH:mm:ss"
                  placeholder="请选择年检到期时间"
                  class="w-full"
                />
              </el-form-item>
            </el-col>
          </el-row>

          <div class="vf-section">保单信息</div>
          <div v-for="kind in POLICY_KINDS" :key="kind.key" class="vf-policy">
            <div class="vf-policy-head">
              <span class="vf-policy-name">{{ kind.label }}</span>
              <el-radio-group v-model="form.policies[kind.key].insured" size="small">
                <el-radio-button :value="true">有</el-radio-button>
                <el-radio-button :value="false">无</el-radio-button>
              </el-radio-group>
            </div>
            <el-row v-if="form.policies[kind.key].insured" :gutter="16">
              <el-col :span="12">
                <el-form-item label="保单号" :required="kind.required">
                  <el-input v-model="form.policies[kind.key].policyNo" placeholder="请输入保单号" />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="承保公司" :required="kind.required">
                  <el-select v-model="form.policies[kind.key].company" filterable allow-create placeholder="请选择承保公司" class="w-full">
                    <el-option v-for="c in INSURERS" :key="c" :label="c" :value="c" />
                  </el-select>
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="保单开始" :required="kind.required">
                  <el-date-picker
                    v-model="form.policies[kind.key].startAt"
                    type="datetime"
                    value-format="YYYY-MM-DD HH:mm:ss"
                    placeholder="保单开始时间"
                    class="w-full"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="保单结束" :required="kind.required">
                  <el-date-picker
                    v-model="form.policies[kind.key].endAt"
                    type="datetime"
                    value-format="YYYY-MM-DD HH:mm:ss"
                    placeholder="保单结束时间"
                    class="w-full"
                  />
                </el-form-item>
              </el-col>
            </el-row>
            <div v-else class="vf-policy-none">未投保</div>
          </div>
        </el-form>
      </div>

      <!-- 右：附件资料 -->
      <div class="vf-right">
        <div class="vf-section">附件资料</div>
        <div v-if="form.attachments.length" class="vf-slots">
          <button
            v-for="(file, i) in form.attachments"
            :key="file.key + i"
            type="button"
            class="vf-slot is-filled"
            :class="{ 'is-active': previewIndex === i }"
            @click="previewIndex = i"
          >
            <img :src="file.url" :alt="file.label" />
            <span class="vf-slot-name">{{ file.label }}</span>
          </button>
        </div>
        <div v-else class="vf-empty">平台上还没有该车辆的证照附件</div>

        <div class="vf-preview">
          <img v-if="previewAttachment" :src="previewAttachment.url" :alt="previewAttachment.label" />
          <div v-else class="vf-preview-empty">
            <span>暂无可预览的证照</span>
            <span class="vf-preview-sub">提交时会自动附带占位图</span>
          </div>
        </div>
        <div class="vf-note">提交时由后端生成占位证照（车辆照片 / 行驶证正副本）一并上传到平台。</div>
      </div>
    </div>

    <template #footer>
      <el-button @click="close(false)">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="emitSubmit('submit')">提交</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { INSURERS, OWNERSHIPS, POLICY_KINDS } from '@/constants/vehicle'
import { PLATE_COLORS } from '@/utils/vehicleMock'
import type { VehicleRecord } from '@/types/vehicle'

const props = defineProps<{
  modelValue: boolean
  vehicle: VehicleRecord | null
  /** create=新增，edit=编辑 */
  mode: 'create' | 'edit'
  /** 审批通过的车辆：基本信息锁定 */
  lockBasic?: boolean
  /** 平台字典 RESCUE_VEH_TYPE */
  vehTypes: Array<{ value: string; label: string }>
  /** 平台字典 RESCUE_CATEGORY */
  categories: Array<{ value: string; label: string }>
  submitting?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  submit: [vehicle: VehicleRecord, action: 'draft' | 'submit']
}>()

const form = ref<VehicleRecord | null>(null)
const previewIndex = ref(0)

const title = computed(() => (props.mode === 'create' ? '车辆信息新增' : '车辆信息编辑'))

watch(
  () => props.vehicle,
  (v) => {
    form.value = v ? JSON.parse(JSON.stringify(v)) : null
    previewIndex.value = 0
  },
  { immediate: true },
)

const previewAttachment = computed(() => form.value?.attachments[previewIndex.value] ?? null)

/** 提交前把字典 code 回填成中文名，列表和详情展示用 */
function syncLabels(v: VehicleRecord) {
  v.vehicleType = props.vehTypes.find((t) => t.value === v.vehicleTypeCode)?.label || v.vehicleType
  v.serviceItems = (v.serviceCategoryCodes || []).map(
    (code) => props.categories.find((c) => c.value === code)?.label || code,
  )
}

function validate(action: 'draft' | 'submit'): string {
  const v = form.value
  if (!v) return '数据异常'
  if (!v.plateNo) return '请填写车牌号'
  if (action === 'draft') return ''
  if (!v.vin) return '请填写车架号'
  if (!v.vehicleTypeCode) return '请选择车辆类型'
  if (!v.plateColor) return '请选择车牌颜色'
  if (!(v.serviceCategoryCodes || []).length) return '请选择服务项目'
  if (!v.inspectionExpireAt) return '请选择年检有效期'
  for (const kind of POLICY_KINDS) {
    const p = v.policies[kind.key]
    if (!p.insured) continue
    if (kind.required && (!p.policyNo || !p.startAt || !p.endAt)) return `请补全${kind.label}的保单号与有效期`
    if (p.startAt && p.endAt && p.startAt >= p.endAt) return `${kind.label}的保单结束时间必须晚于开始时间`
  }
  return ''
}

function emitSubmit(action: 'draft' | 'submit') {
  const error = validate(action)
  if (error) {
    ElMessage.warning(error)
    return
  }
  const payload: VehicleRecord = JSON.parse(JSON.stringify(form.value))
  syncLabels(payload)
  emit('submit', payload, action)
}

function close(value: boolean) {
  emit('update:modelValue', value)
}
</script>

<style scoped>
.vf {
  display: grid; grid-template-columns: 1fr 330px; grid-template-rows: minmax(0, 1fr);
  gap: 20px; max-height: 68vh;
}
.vf-left { overflow: auto; min-height: 0; padding-right: 6px; }
.vf-right { display: flex; flex-direction: column; min-height: 0; overflow: hidden; }

.vf-section {
  position: relative; font-size: 13px; font-weight: 700; color: var(--rc-text);
  padding-left: 10px; margin: 4px 0 14px;
}
.vf-section::before {
  content: ''; position: absolute; left: 0; top: 2px; bottom: 2px; width: 3px;
  border-radius: 2px; background: var(--rc-primary);
}
.vf-hint {
  font-size: 12px; color: var(--rc-warning); background: var(--rc-warning-soft);
  border-radius: var(--rc-radius-sm); padding: 8px 10px; margin-bottom: 12px;
}
.w-full { width: 100%; }

.vf-policy { border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); padding: 10px 12px; margin-bottom: 12px; }
.vf-policy-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; }
.vf-policy-name { font-size: 13px; font-weight: 600; color: var(--rc-text); }
.vf-policy-none { font-size: 12px; color: var(--rc-text-3); padding: 2px 0 4px; }
.vf-policy :deep(.el-form-item) { margin-bottom: 12px; }

.vf-slots { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
.vf-slot {
  position: relative; height: 78px; border: 1px dashed var(--rc-border-strong);
  border-radius: var(--rc-radius-sm); background: var(--rc-surface-2);
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 2px;
  cursor: pointer; overflow: hidden; color: var(--rc-text-3); transition: all 0.2s var(--rc-ease);
}
.vf-slot:hover { border-color: var(--rc-primary); color: var(--rc-primary); }
.vf-slot.is-active { border-style: solid; border-color: var(--rc-primary); box-shadow: var(--rc-ring); }
.vf-slot.is-filled { border-style: solid; }
.vf-slot img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; opacity: 0.85; }
.vf-slot-tip { font-size: 11px; }
.vf-slot-name {
  position: absolute; left: 0; right: 0; bottom: 0; padding: 2px 0;
  font-size: 11px; text-align: center; background: rgba(15, 23, 42, 0.62); color: #fff;
}
.vf-slot-name.is-required::before { content: '*'; color: #f87171; margin-right: 2px; }

.vf-preview {
  flex: 1; min-height: 190px; margin-top: 12px;
  border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm);
  background: var(--rc-surface-2); display: flex; align-items: center; justify-content: center; overflow: hidden;
}
.vf-preview img { max-width: 100%; max-height: 100%; object-fit: contain; }
.vf-preview-empty { display: flex; flex-direction: column; align-items: center; gap: 6px; color: var(--rc-danger); font-size: 13px; }
.vf-preview-sub { color: var(--rc-text-3); font-size: 11px; }
.vf-preview-foot { display: flex; align-items: center; justify-content: space-between; margin-top: 8px; }
.vf-file { font-size: 11px; color: var(--rc-text-3); }
.vf-note { font-size: 11px; color: var(--rc-text-3); margin-top: 6px; }
</style>
