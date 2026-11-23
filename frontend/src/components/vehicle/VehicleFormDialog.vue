<template>
  <el-dialog
    :model-value="modelValue"
    :title="title"
    width="1100px"
    top="5vh"
    destroy-on-close
    append-to-body
    @update:model-value="close"
  >
    <div v-if="form" class="vf">
      <!-- 左：基本信息 / 保单信息 / 年检信息 / 其他 -->
      <el-scrollbar class="vf-left">
        <el-form :model="form" label-width="92px" size="default" label-position="right">
          <div class="vf-section">供应商信息</div>
          <el-row :gutter="20">
            <el-col :span="12">
              <el-form-item label="companyId" required>
                <el-input-number
                  v-model="form.companyId"
                  :min="1"
                  :controls="false"
                  :disabled="lockBasic"
                  placeholder="请输入 companyId"
                  class="w-full vf-num"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="供应商">
                <el-input
                  :model-value="matchedCompanyName"
                  disabled
                  placeholder="按 companyId 匹配，仅作核对"
                />
              </el-form-item>
            </el-col>
          </el-row>

          <div class="vf-section vf-section--row">
            <span>车辆基本信息</span>
            <el-button
              v-if="canGenerate"
              link
              type="primary"
              size="small"
              @click="fillRandom"
            >
              <el-icon class="vf-gen-icon"><MagicStick /></el-icon>
              {{ generatedOnce ? '重新生成' : '一键生成数据' }}
            </el-button>
          </div>
          <el-row :gutter="20">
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
                <el-input v-model="form.plateNo" :disabled="lockBasic" placeholder="请输入车牌号" clearable />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车架号" required>
                <el-input v-model="form.vin" :disabled="lockBasic" placeholder="请输入车架号（VIN）" maxlength="17" clearable />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车辆类型" required>
                <el-select v-model="form.vehicleTypeCode" :disabled="lockBasic" placeholder="请选择车辆类型" class="w-full">
                  <el-option v-for="t in vehTypes" :key="t.value" :label="t.label" :value="t.value" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车牌颜色" required>
                <el-select
                  v-model="form.plateColor"
                  :disabled="lockBasic"
                  placeholder="请选择车牌颜色"
                  class="w-full"
                  filterable
                  allow-create
                >
                  <el-option v-for="c in PLATE_COLORS" :key="c" :label="c" :value="c" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车辆归属" required>
                <el-radio-group v-model="form.ownership" :disabled="lockBasic" class="vf-radio-box">
                  <el-radio v-for="o in OWNERSHIPS" :key="o" :value="o" border>{{ o }}</el-radio>
                </el-radio-group>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车辆吨位">
                <el-input v-model="form.tonnage" :disabled="lockBasic" placeholder="请输入车辆吨位">
                  <template #append>吨</template>
                </el-input>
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
            <el-row v-if="form.policies[kind.key].insured" :gutter="20">
              <el-col :span="12">
                <el-form-item label="保单号" :required="kind.required">
                  <el-input v-model="form.policies[kind.key].policyNo" placeholder="请输入保单号" clearable />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="保单开始时间" label-width="110px" :required="kind.required">
                  <el-date-picker
                    v-model="form.policies[kind.key].startAt"
                    type="datetime"
                    value-format="YYYY-MM-DD HH:mm:ss"
                    placeholder="请选择保单开始时间"
                    class="w-full"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="保单结束时间" label-width="110px" :required="kind.required">
                  <el-date-picker
                    v-model="form.policies[kind.key].endAt"
                    type="datetime"
                    value-format="YYYY-MM-DD HH:mm:ss"
                    placeholder="请选择保单结束时间"
                    class="w-full"
                  />
                </el-form-item>
              </el-col>
            </el-row>
            <div v-else class="vf-policy-none">未投保</div>
          </div>

          <div class="vf-section">年检信息</div>
          <el-row :gutter="20">
            <el-col :span="12">
              <el-form-item label="年检有效期" required>
                <el-date-picker
                  v-model="form.inspectionExpireAt"
                  type="datetime"
                  value-format="YYYY-MM-DD HH:mm:ss"
                  placeholder="请选择年检有效期"
                  class="w-full"
                />
              </el-form-item>
            </el-col>
          </el-row>

          <div class="vf-section">其他</div>
          <el-row :gutter="20">
            <el-col :span="12">
              <el-form-item label="服务项目" required>
                <el-select
                  v-model="form.serviceCategoryCodes"
                  multiple
                  collapse-tags
                  collapse-tags-tooltip
                  placeholder="请选择服务项目"
                  class="w-full"
                >
                  <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="特殊救援资质">
                <el-radio-group v-model="form.specialQualification" class="vf-radio-box">
                  <el-radio :value="true" border>有</el-radio>
                  <el-radio :value="false" border>无</el-radio>
                </el-radio-group>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车主">
                <el-input v-model="form.ownerName" :disabled="lockBasic" placeholder="行驶证正本上的所有人" clearable />
              </el-form-item>
            </el-col>
          </el-row>
        </el-form>
      </el-scrollbar>

      <!-- 右：附件资料（缩略图 + 预览），保单切「无」时对应槽位隐藏 -->
      <div class="vf-right">
        <div class="vf-section"><span class="vf-req">*</span>附件资料</div>
        <div class="vf-slots">
          <button
            v-for="slot in visibleSlots"
            :key="slot.key"
            type="button"
            class="vf-slot"
            :class="{ 'is-filled': !!fileOf(slot.key), 'is-active': previewKey === slot.key }"
            @click="previewKey = slot.key"
          >
            <img v-if="fileOf(slot.key)" :src="fileOf(slot.key)!.url" :alt="slot.label" />
            <template v-else>
              <el-icon :size="18"><MagicStick /></el-icon>
              <span class="vf-slot-tip">提交时生成</span>
            </template>
            <span class="vf-slot-name">{{ slot.label }}</span>
          </button>
        </div>

        <div class="vf-preview">
          <img v-if="previewFile" :src="previewFile.url" :alt="previewFile.label" />
          <div v-else class="vf-preview-empty">
            <span>点击上方缩略图预览附件</span>
            <span class="vf-preview-sub">尚未上传的证照，提交时由后端生成占位图</span>
          </div>
        </div>
        <div v-if="previewFile" class="vf-preview-foot">
          <span class="vf-file rc-mono">{{ previewFile.fileName || previewFile.label }}</span>
          <a :href="previewFile.url" target="_blank" rel="noopener" class="vf-open">在新窗口打开</a>
        </div>
      </div>
    </div>

    <template #footer>
      <el-button @click="close(false)">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="emitSubmit">提交</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { OWNERSHIPS, POLICY_KINDS } from '@/constants/vehicle'
import { PLATE_COLORS, makeDraft } from '@/utils/vehicleMock'
import type { AttachmentKey, PolicyKind, VehicleRecord } from '@/types/vehicle'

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
  /** 车牌前缀，跟随供应商所在地市；一键生成数据时用 */
  platePrefix?: string
  /** 供应商名录，按 companyId 反查名称便于核对 */
  companies?: Array<{ companyId: number; companyName: string }>
  submitting?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  submit: [vehicle: VehicleRecord]
}>()

/** 六个附件槽位；后三个跟随对应险种的「有 / 无」显示或隐藏（与平台表单一致） */
const SLOTS: Array<{ key: AttachmentKey; label: string; policy?: PolicyKind }> = [
  { key: 'photo', label: '车辆照片' },
  { key: 'licenseFront', label: '行驶证正本' },
  { key: 'licenseBack', label: '行驶证副本' },
  { key: 'policyCompulsory', label: '交强险保单', policy: 'compulsory' },
  { key: 'policyCommercial', label: '商业险保单', policy: 'commercial' },
  { key: 'policyCargo', label: '货物险保单', policy: 'cargo' },
]

const form = ref<VehicleRecord | null>(null)
const previewKey = ref<AttachmentKey | ''>('')
const generatedOnce = ref(false)

const title = computed(() => (props.mode === 'create' ? '车辆信息新增' : '车辆信息编辑'))

/** 只有新增（且基本信息未锁定）才给一键生成，避免误改平台上已有的车 */
const canGenerate = computed(() => props.mode === 'create' && !props.lockBasic)

watch(
  () => props.vehicle,
  (v) => {
    form.value = v ? JSON.parse(JSON.stringify(v)) : null
    previewKey.value = v?.attachments[0]?.key ?? ''
    generatedOnce.value = false
  },
  { immediate: true },
)

/**
 * 一键生成数据：把表单填满，生成完仍可逐项手改再提交。
 * 只动车辆本身的字段，供应商（companyId / supplier）与 vehId 保持不变；
 * 证照不在这里生成——提交时由后端按槽位生成占位图。
 */
function fillRandom() {
  if (!form.value) return
  const draft = makeDraft({
    vehTypes: props.vehTypes,
    categories: props.categories,
    companyId: form.value.companyId ?? 0,
    companyName: form.value.supplier.name,
    platePrefix: props.platePrefix || '苏A',
    health: 'normal',
  })
  Object.assign(form.value, {
    plateNo: draft.plateNo,
    vin: draft.vin,
    vehicleType: draft.vehicleType,
    vehicleTypeCode: draft.vehicleTypeCode,
    plateColor: draft.plateColor,
    tonnage: draft.tonnage,
    ownership: draft.ownership,
    serviceItems: draft.serviceItems,
    serviceCategoryCodes: draft.serviceCategoryCodes,
    specialQualification: draft.specialQualification,
    ownerName: draft.ownerName,
    inspectionExpireAt: draft.inspectionExpireAt,
    policies: draft.policies,
  })
  generatedOnce.value = true
  ElMessage.success('已生成一组数据，可继续手动修改后提交')
}

const visibleSlots = computed(() =>
  SLOTS.filter((s) => !s.policy || form.value?.policies[s.policy]?.insured),
)

/** 平台回来的附件按槽位对号入座；本地新建的车辆没有附件，槽位显示「提交时生成」 */
function fileOf(key: AttachmentKey) {
  return form.value?.attachments.find((a) => a.key === key) ?? null
}

const previewFile = computed(() => (previewKey.value ? fileOf(previewKey.value) : null))

/** 录入 companyId 后回显供应商名，避免填错公司 */
const matchedCompanyName = computed(() => {
  const id = form.value?.companyId
  if (!id) return ''
  return (props.companies || []).find((c) => c.companyId === id)?.companyName
    || form.value?.supplier.name
    || ''
})

/** 提交前把字典 code 回填成中文名，列表和详情展示用 */
function syncLabels(v: VehicleRecord) {
  v.vehicleType = props.vehTypes.find((t) => t.value === v.vehicleTypeCode)?.label || v.vehicleType
  v.serviceItems = (v.serviceCategoryCodes || []).map(
    (code) => props.categories.find((c) => c.value === code)?.label || code,
  )
}

function validate(): string {
  const v = form.value
  if (!v) return '数据异常'
  if (!v.companyId) return '请输入 companyId'
  if (!v.plateNo) return '请输入车牌号'
  if (!v.vin) return '请输入车架号'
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

function emitSubmit() {
  const error = validate()
  if (error) {
    ElMessage.warning(error)
    return
  }
  const payload: VehicleRecord = JSON.parse(JSON.stringify(form.value))
  syncLabels(payload)
  emit('submit', payload)
}

function close(value: boolean) {
  emit('update:modelValue', value)
}
</script>

<style scoped>
.vf {
  display: grid; grid-template-columns: 1fr 340px; grid-template-rows: minmax(0, 1fr);
  gap: 20px; height: 66vh;
}
.vf-left { min-height: 0; padding-right: 8px; }
.vf-right { display: flex; flex-direction: column; min-height: 0; overflow: hidden; }

.vf-section {
  position: relative; font-size: 13px; font-weight: 700; color: var(--rc-text);
  padding-left: 10px; margin: 6px 0 14px;
}
.vf-section::before {
  content: ''; position: absolute; left: 0; top: 2px; bottom: 2px; width: 3px;
  border-radius: 2px; background: var(--rc-primary);
}
.vf-section--row { display: flex; align-items: center; justify-content: space-between; padding-right: 4px; }
.vf-gen-icon { margin-right: 3px; }
.vf-req { color: var(--rc-danger); margin-right: 2px; }
.w-full { width: 100%; }
.vf-radio-box :deep(.el-radio) { margin-right: 8px; }
.vf-num :deep(.el-input__inner) { text-align: left; }

.vf-policy { border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); padding: 10px 12px; margin-bottom: 12px; }
.vf-policy-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; }
.vf-policy-name { font-size: 13px; font-weight: 600; color: var(--rc-text); }
.vf-policy-none { font-size: 12px; color: var(--rc-text-3); padding: 2px 0 4px; }
.vf-policy :deep(.el-form-item) { margin-bottom: 12px; }

.vf-slots { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }

@media (max-width: 768px) {
  .vf { grid-template-columns: 1fr; height: auto; }
  .vf-slots { grid-template-columns: repeat(2, 1fr); }
}
.vf-slot {
  position: relative; height: 82px; border: 1px dashed var(--rc-border-strong);
  border-radius: var(--rc-radius-sm); background: var(--rc-surface-2);
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px;
  cursor: pointer; overflow: hidden; color: var(--rc-text-3); transition: all 0.2s var(--rc-ease);
}
.vf-slot:hover { border-color: var(--rc-primary); color: var(--rc-primary); }
.vf-slot.is-filled { border-style: solid; }
.vf-slot.is-active { border-style: solid; border-color: var(--rc-primary); box-shadow: var(--rc-ring); }
.vf-slot img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; opacity: 0.85; }
.vf-slot-tip { font-size: 11px; }
.vf-slot-name {
  position: absolute; left: 0; right: 0; bottom: 0; padding: 2px 0;
  font-size: 11px; text-align: center; background: rgba(15, 23, 42, 0.62); color: #fff;
}

.vf-preview {
  flex: 1; min-height: 180px; margin-top: 12px;
  border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm);
  background: var(--rc-surface-2); display: flex; align-items: center; justify-content: center; overflow: hidden;
}
.vf-preview img { max-width: 100%; max-height: 100%; object-fit: contain; }
.vf-preview-empty { display: flex; flex-direction: column; align-items: center; gap: 6px; color: var(--rc-text-3); font-size: 13px; }
.vf-preview-sub { font-size: 11px; }
.vf-preview-foot { display: flex; align-items: center; justify-content: space-between; margin-top: 8px; }
.vf-file { font-size: 11px; color: var(--rc-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.vf-open { font-size: 11px; color: var(--rc-primary); text-decoration: none; }
</style>
