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
              <el-form-item label="车辆编号" required>
                <el-input v-model="form.vehicleNo" disabled placeholder="系统生成" />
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
                <el-select v-model="form.vehicleType" :disabled="lockBasic" placeholder="请选择" class="w-full" @change="onTypeChange">
                  <el-option v-for="t in VEHICLE_TYPES" :key="t.label" :label="t.label" :value="t.label" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车牌颜色" required>
                <el-select v-model="form.plateColor" :disabled="lockBasic" placeholder="请选择" class="w-full">
                  <el-option v-for="c in plateColorOptions" :key="c" :label="c" :value="c" />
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
              <el-form-item label="车辆吨位" :required="tonnageMode !== 'none'">
                <el-select
                  v-if="tonnageMode === 'select'"
                  v-model="form.tonnage"
                  :disabled="lockBasic"
                  placeholder="请选择"
                  class="w-full"
                >
                  <el-option v-for="t in tonnageOptions" :key="t" :label="`${t} 吨`" :value="t" />
                </el-select>
                <el-input
                  v-else
                  v-model="form.tonnage"
                  :disabled="lockBasic || tonnageMode === 'none'"
                  :placeholder="tonnageMode === 'none' ? '该车型无需填写' : '请输入吨位'"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="车主">
                <el-input v-model="form.ownerName" :disabled="lockBasic" placeholder="行驶证正本上的所有人" />
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="服务项目" required>
                <el-select v-model="form.serviceItems" multiple collapse-tags collapse-tags-tooltip placeholder="请选择服务项目" class="w-full">
                  <el-option v-for="s in SERVICE_ITEMS" :key="s" :label="s" :value="s" />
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
        <div class="vf-slots">
          <button
            v-for="slot in ATTACHMENT_SLOTS"
            :key="slot.key"
            type="button"
            class="vf-slot"
            :class="{ 'is-filled': !!attachmentOf(slot.key), 'is-active': previewKey === slot.key }"
            @click="onSlotClick(slot.key, slot.label)"
          >
            <img v-if="attachmentOf(slot.key)" :src="attachmentOf(slot.key)!.url" :alt="slot.label" />
            <template v-else>
              <el-icon :size="18"><Plus /></el-icon>
              <span class="vf-slot-tip">点击上传</span>
            </template>
            <span class="vf-slot-name" :class="{ 'is-required': slot.required }">{{ slot.label }}</span>
          </button>
        </div>

        <div class="vf-preview">
          <img v-if="previewAttachment" :src="previewAttachment.url" :alt="previewAttachment.label" />
          <div v-else class="vf-preview-empty">
            <span>点击对应的预览图</span>
            <span class="vf-preview-sub">点击空白格上传图片</span>
          </div>
        </div>
        <div v-if="previewAttachment" class="vf-preview-foot">
          <span class="vf-file rc-mono">{{ previewAttachment.fileName }}</span>
          <span>
            <el-button link type="primary" size="small" @click="replaceAttachment(previewAttachment.key, previewAttachment.label)">重新上传</el-button>
            <el-button link type="danger" size="small" @click="removeAttachment(previewAttachment.key)">删除</el-button>
          </span>
        </div>
        <div class="vf-note">演示环境：附件为占位图，点击槽位即模拟上传一张。</div>
      </div>
    </div>

    <template #footer>
      <el-button @click="close(false)">取消</el-button>
      <el-button v-if="canSaveDraft" @click="emitSubmit('draft')">保存（不提交）</el-button>
      <el-button type="primary" @click="emitSubmit('submit')">提交审批</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ATTACHMENT_SLOTS, INSURERS, OWNERSHIPS, PLATE_COLORS, POLICY_KINDS,
  SERVICE_ITEMS, VEHICLE_TYPES,
} from '@/constants/vehicle'
import type { AttachmentKey, VehicleRecord } from '@/types/vehicle'
import { placeholderImage } from '@/utils/vehicle'

const props = defineProps<{
  modelValue: boolean
  vehicle: VehicleRecord | null
  /** create=新增，edit=编辑 */
  mode: 'create' | 'edit'
  /** 审批通过的车辆：基本信息锁定 */
  lockBasic?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  submit: [vehicle: VehicleRecord, action: 'draft' | 'submit']
}>()

const form = ref<VehicleRecord | null>(null)
const previewKey = ref<AttachmentKey | ''>('')

const title = computed(() => (props.mode === 'create' ? '车辆信息新增' : '车辆信息编辑'))
/** 只有还没进审批流程的车辆才允许存草稿 */
const canSaveDraft = computed(
  () => form.value?.approvalStatus === 'not_updated' || props.mode === 'create',
)

watch(
  () => props.vehicle,
  (v) => {
    form.value = v ? JSON.parse(JSON.stringify(v)) : null
    previewKey.value = v?.attachments[0]?.key ?? ''
  },
  { immediate: true },
)

const currentType = computed(() => VEHICLE_TYPES.find((t) => t.label === form.value?.vehicleType))
const tonnageMode = computed(() => currentType.value?.tonnage ?? 'none')
const tonnageOptions = computed(() => currentType.value?.options ?? [])
const plateColorOptions = computed(() => currentType.value?.plateColors ?? PLATE_COLORS)

function onTypeChange() {
  if (!form.value) return
  const type = currentType.value
  form.value.tonnage = ''
  if (type) {
    // 换车型时带出该车型的默认服务项目，用户仍可再改
    form.value.serviceItems = [...type.services]
    if (type.plateColors && !type.plateColors.includes(form.value.plateColor)) form.value.plateColor = ''
  }
}

function attachmentOf(key: AttachmentKey) {
  return form.value?.attachments.find((a) => a.key === key) ?? null
}

const previewAttachment = computed(() => (previewKey.value ? attachmentOf(previewKey.value) : null))

function slotHue(key: AttachmentKey): number {
  const idx = ATTACHMENT_SLOTS.findIndex((s) => s.key === key)
  return (idx * 47 + 205) % 360
}

function onSlotClick(key: AttachmentKey, label: string) {
  if (attachmentOf(key)) {
    previewKey.value = key
    return
  }
  replaceAttachment(key, label)
}

function replaceAttachment(key: AttachmentKey, label: string) {
  if (!form.value) return
  const plate = form.value.plateNo || form.value.vehicleNo
  const file = {
    key,
    label,
    fileName: `${plate}_${label}.${key === 'photo' ? 'jpg' : 'png'}`,
    url: placeholderImage(label, plate, slotHue(key)),
  }
  const idx = form.value.attachments.findIndex((a) => a.key === key)
  if (idx === -1) form.value.attachments.push(file)
  else form.value.attachments[idx] = file
  previewKey.value = key
}

function removeAttachment(key: AttachmentKey) {
  if (!form.value) return
  form.value.attachments = form.value.attachments.filter((a) => a.key !== key)
  previewKey.value = form.value.attachments[0]?.key ?? ''
}

/** 提交审批要求资料齐全；存草稿只要有车牌即可 */
function validate(action: 'draft' | 'submit'): string {
  const v = form.value
  if (!v) return '数据异常'
  if (!v.plateNo) return '请填写车牌号'
  if (action === 'draft') return ''
  if (!v.vin) return '请填写车架号'
  if (!v.vehicleType) return '请选择车辆类型'
  if (!v.plateColor) return '请选择车牌颜色'
  if (tonnageMode.value !== 'none' && !v.tonnage) return '请填写车辆吨位'
  if (!v.serviceItems.length) return '请选择服务项目'
  if (!v.inspectionExpireAt) return '请选择年检有效期'
  for (const kind of POLICY_KINDS) {
    const p = v.policies[kind.key]
    if (!p.insured) continue
    if (kind.required && (!p.policyNo || !p.startAt || !p.endAt)) return `请补全${kind.label}的保单号与有效期`
    if (p.insured && p.startAt && p.endAt && p.startAt >= p.endAt) return `${kind.label}的保单结束时间必须晚于开始时间`
  }
  const missing = ATTACHMENT_SLOTS.filter((s) => s.required && !attachmentOf(s.key)).map((s) => s.label)
  if (missing.length) return `请上传：${missing.join('、')}`
  return ''
}

function emitSubmit(action: 'draft' | 'submit') {
  const error = validate(action)
  if (error) {
    ElMessage.warning(error)
    return
  }
  emit('submit', JSON.parse(JSON.stringify(form.value)), action)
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
