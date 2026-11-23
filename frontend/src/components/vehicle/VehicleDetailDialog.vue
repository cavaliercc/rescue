<template>
  <el-dialog
    :model-value="modelValue"
    :title="mode === 'approve' ? '车辆审批' : '车辆详情'"
    width="1040px"
    top="6vh"
    destroy-on-close
    append-to-body
    @update:model-value="close"
  >
    <div v-if="vehicle" class="vd">
      <!-- 左：基础信息 + 保单 -->
      <div class="vd-left">
        <div class="vd-section">车辆基础信息</div>
        <table class="vd-table">
          <tbody>
            <tr>
              <th>车辆编号</th><td>{{ vehicle.vehicleNo }}</td>
              <th>车牌号</th><td>{{ vehicle.plateNo }}</td>
              <th>车牌颜色</th><td>{{ vehicle.plateColor }}</td>
            </tr>
            <tr>
              <th>车辆归属</th><td>{{ vehicle.ownership }}</td>
              <th>车架号</th><td>{{ vehicle.vin }}</td>
              <th>年检有效期</th>
              <td :class="{ 'is-expired': expiry.inspectionExpired, 'is-soon': expiry.inspectionSoon }">
                {{ vehicle.inspectionExpireAt || '—' }}
              </td>
            </tr>
            <tr>
              <th>车辆类型</th><td>{{ vehicle.vehicleType }}</td>
              <th>车辆吨位</th><td>{{ vehicle.tonnage ? `${vehicle.tonnage}T` : '——' }}</td>
              <th>服务项目</th><td>{{ vehicle.serviceItems.join('、') || '—' }}</td>
            </tr>
            <tr>
              <th>特殊救援资质</th><td>{{ vehicle.specialQualification ? '是' : '否' }}</td>
              <th>车主</th><td>{{ vehicle.ownerName || '—' }}</td>
              <th>供应商</th><td>{{ vehicle.supplier.name }}</td>
            </tr>
          </tbody>
        </table>

        <div class="vd-section">保单信息</div>
        <el-table :data="policyRows" border size="small">
          <el-table-column prop="label" label="保单类型" width="78" />
          <el-table-column prop="policyNo" label="保单号" min-width="120" show-overflow-tooltip />
          <el-table-column prop="company" label="承保公司" min-width="110" show-overflow-tooltip />
          <el-table-column prop="startAt" label="生效时间" width="148" />
          <el-table-column label="到期时间" width="148">
            <template #default="{ row }">
              <span :class="{ 'is-expired': row.expired, 'is-soon': row.soon }">{{ row.endAt }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="state" label="状态" width="70" align="center" />
        </el-table>

        <div v-if="vehicle.auditRemark" class="vd-remark">
          <span class="vd-remark-k">{{ vehicle.approvalStatus === 'rejected' ? '退回原因' : '审批备注' }}：</span>
          {{ vehicle.auditRemark }}
          <span v-if="vehicle.auditedAt" class="vd-remark-meta">{{ vehicle.auditor }} · {{ vehicle.auditedAt }}</span>
        </div>

        <div v-if="mode === 'approve'" class="vd-approve">
          <span class="vd-approve-k">审批备注</span>
          <el-input
            v-model="remark"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="不通过时请填写备注（退回原因）"
          />
        </div>
      </div>

      <!-- 右：附件 -->
      <div class="vd-right">
        <div class="vd-section">附件</div>
        <div class="vd-preview">
          <img v-if="current" :src="current.url" :alt="current.label" />
          <div v-else class="vd-preview-empty">该车辆暂无附件</div>
        </div>
        <div class="vd-files">
          <button
            v-for="(a, i) in vehicle.attachments"
            :key="a.key + i"
            type="button"
            class="vd-file"
            :class="{ 'is-active': i === currentIndex }"
            @click="currentIndex = i"
          >
            <el-icon :size="13"><Document /></el-icon>
            <span class="vd-file-name">{{ a.fileName }}</span>
          </button>
          <span v-if="!vehicle.attachments.length" class="vd-files-empty">供应商尚未上传证照附件</span>
        </div>
      </div>
    </div>

    <template #footer>
      <el-button @click="close(false)">{{ mode === 'approve' ? '取消' : '关闭' }}</el-button>
      <template v-if="mode === 'approve'">
        <el-button type="danger" plain @click="onReject">不通过</el-button>
        <el-button type="primary" @click="onApprove">通过</el-button>
      </template>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { POLICY_KINDS } from '@/constants/vehicle'
import type { VehicleRecord } from '@/types/vehicle'
import { EXPIRE_INSPECTION, EXPIRE_POLICY } from '@/utils/vehicleMapper'

const props = defineProps<{
  modelValue: boolean
  vehicle: VehicleRecord | null
  mode: 'approve' | 'view'
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  approve: [id: string, remark: string]
  reject: [id: string, reason: string]
}>()

const remark = ref('')
const currentIndex = ref(0)

watch(
  () => props.vehicle,
  () => {
    remark.value = ''
    currentIndex.value = 0
  },
  { immediate: true },
)

const current = computed(() => props.vehicle?.attachments[currentIndex.value] ?? null)

/** 过期与否用平台算好的 expireType，不再本地比日期 */
const expireCodes = computed(() =>
  (props.vehicle?.expireType || '').split(',').map((c) => c.trim()).filter(Boolean),
)
const expiry = computed(() => ({
  inspectionExpired: expireCodes.value.includes(EXPIRE_INSPECTION),
  inspectionSoon: false,
  policyExpired: expireCodes.value.includes(EXPIRE_POLICY),
}))

const policyRows = computed(() => {
  const v = props.vehicle
  if (!v) return []
  return POLICY_KINDS.map((k) => {
    const p = v.policies[k.key]
    if (!p.insured) {
      return { label: k.label, policyNo: '—', company: '—', startAt: '—', endAt: '未投保', expired: false, soon: false, state: '未投保' }
    }
    const expired = expiry.value.policyExpired
    const soon = false
    return {
      label: k.label,
      policyNo: p.policyNo || '—',
      company: p.company || '—',
      startAt: p.startAt || '—',
      endAt: p.endAt || '—',
      expired,
      soon,
      state: expired ? '已过期' : soon ? '临期' : v.approvalStatus === 'pending' ? '待审核' : '正常',
    }
  })
})

function onApprove() {
  if (!props.vehicle) return
  emit('approve', props.vehicle.id, remark.value.trim())
}

function onReject() {
  if (!props.vehicle) return
  const reason = remark.value.trim()
  if (!reason) {
    ElMessage.warning('不通过时必须填写退回原因')
    return
  }
  emit('reject', props.vehicle.id, reason)
}

function close(value: boolean) {
  emit('update:modelValue', value)
}
</script>

<style scoped>
.vd {
  display: grid; grid-template-columns: 1fr 300px; grid-template-rows: minmax(0, 1fr);
  gap: 20px; max-height: 68vh;
}
@media (max-width: 768px) {
  .vd { grid-template-columns: 1fr; max-height: none; }
}
.vd-left { overflow: auto; min-height: 0; padding-right: 4px; }
.vd-right { display: flex; flex-direction: column; min-height: 0; overflow: hidden; }

.vd-section {
  position: relative; font-size: 13px; font-weight: 700; color: var(--rc-text);
  padding-left: 10px; margin: 4px 0 12px;
}
.vd-section::before {
  content: ''; position: absolute; left: 0; top: 2px; bottom: 2px; width: 3px;
  border-radius: 2px; background: var(--rc-primary);
}

.vd-table { width: 100%; border-collapse: collapse; margin-bottom: 18px; font-size: 12.5px; }
.vd-table th, .vd-table td { border: 1px solid var(--rc-border); padding: 8px 10px; text-align: left; }
.vd-table th { width: 92px; white-space: nowrap; background: var(--rc-surface-2); color: var(--rc-text-3); font-weight: 500; }
.vd-table td { color: var(--rc-text); }
.is-expired { color: var(--rc-danger); font-weight: 600; }
.is-soon { color: var(--rc-warning); font-weight: 600; }

.vd-remark {
  margin-top: 14px; font-size: 12px; line-height: 1.7; color: var(--rc-text-2);
  background: var(--rc-surface-2); border: 1px solid var(--rc-border);
  border-radius: var(--rc-radius-sm); padding: 10px 12px;
}
.vd-remark-k { color: var(--rc-danger); font-weight: 600; }
.vd-remark-meta { display: block; color: var(--rc-text-3); font-size: 11px; margin-top: 4px; }

.vd-approve { margin-top: 16px; }
.vd-approve-k { display: block; font-size: 12px; color: var(--rc-text-3); margin-bottom: 6px; }

.vd-preview {
  flex: 1; min-height: 260px;
  border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm);
  background: var(--rc-surface-2); display: flex; align-items: center; justify-content: center; overflow: hidden;
}
.vd-preview img { max-width: 100%; max-height: 100%; object-fit: contain; }
.vd-preview-empty { font-size: 12px; color: var(--rc-text-3); }

.vd-files { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
.vd-file {
  display: inline-flex; align-items: center; gap: 4px; width: calc(50% - 4px); max-width: 100%;
  padding: 4px 8px; font-size: 11px; cursor: pointer;
  border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm);
  background: var(--rc-surface); color: var(--rc-text-2); transition: all 0.2s var(--rc-ease);
}
.vd-file:hover { border-color: var(--rc-primary); color: var(--rc-primary); }
.vd-file.is-active { border-color: var(--rc-primary); color: var(--rc-primary); background: var(--rc-primary-soft); }
.vd-file-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.vd-files-empty { font-size: 11px; color: var(--rc-text-3); }
</style>
