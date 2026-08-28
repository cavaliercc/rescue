import { defineStore } from 'pinia'
import { computed, ref, watch } from 'vue'
import { CURRENT_MANAGER, CURRENT_SUPPLIER, SUPPLIERS } from '@/constants/vehicle'
import type { VehicleApprovalStatus, VehicleGenOptions, VehicleRecord } from '@/types/vehicle'
import type { Health } from '@/utils/vehicleMock'
import { generateVehicles, makeVehicle } from '@/utils/vehicleMock'
import { expiryOf, fmtDateTime } from '@/utils/vehicle'

const STORE_KEY = 'vehicle_records'

/** 供应商侧演示身份自带的一批车，覆盖五个子页各自的情形 */
const OWN_PLAN: Array<[VehicleApprovalStatus, Health]> = [
  ['not_updated', 'normal'], ['not_updated', 'normal'], ['not_updated', 'soon'], ['not_updated', 'expired'],
  ['pending', 'normal'], ['pending', 'soon'],
  ['rejected', 'normal'], ['rejected', 'soon'],
  ['approved', 'normal'], ['approved', 'normal'], ['approved', 'normal'],
  ['approved', 'soon'], ['approved', 'soon'], ['approved', 'expired'], ['approved', 'expired'],
]

/**
 * 车辆数据全部存在 localStorage（键 vehicle_records），纯前端演示，不经过后端。
 * 供应商侧和平台侧读写同一份数据，所以「提交审批 → 平台待审批 → 通过/退回」在前端能真实跑通。
 */
export const useVehicleStore = defineStore('vehicle', () => {
  const vehicles = ref<VehicleRecord[]>([])
  /** 车辆编号流水 */
  const seq = ref(1)
  let loaded = false

  function persist() {
    if (!loaded) return
    localStorage.setItem(STORE_KEY, JSON.stringify({ seq: seq.value, vehicles: vehicles.value }))
  }

  function load() {
    try {
      const raw = localStorage.getItem(STORE_KEY)
      if (raw) {
        const saved = JSON.parse(raw)
        if (Array.isArray(saved?.vehicles)) {
          vehicles.value = saved.vehicles
          seq.value = Number(saved.seq) || saved.vehicles.length + 1
          loaded = true
          return
        }
      }
    } catch {
      // 坏数据直接重新播种
    }
    loaded = true
    seed()
  }

  /** 首次进入时播一批种子数据，免得五个子页全是空的 */
  function seed() {
    const rows: VehicleRecord[] = []
    OWN_PLAN.forEach(([status, health]) => {
      rows.push(makeVehicle(seq.value++, CURRENT_SUPPLIER, status, health))
    })
    SUPPLIERS.slice(1).forEach((supplier) => {
      const plan: Array<[VehicleApprovalStatus, Health]> = [
        ['pending', Math.random() < 0.3 ? 'soon' : 'normal'],
        [Math.random() < 0.5 ? 'approved' : 'not_updated', Math.random() < 0.3 ? 'expired' : 'normal'],
      ]
      plan.forEach(([status, health]) => {
        rows.push(makeVehicle(seq.value++, supplier, status, health))
      })
    })
    vehicles.value = rows
    persist()
  }

  watch(vehicles, persist, { deep: true })

  function find(id: string) {
    return vehicles.value.find((v) => v.id === id)
  }

  function touch(v: VehicleRecord) {
    v.updatedAt = fmtDateTime(new Date())
  }

  /** 新增（新车录入到「未更新」，与文档一致） */
  function addVehicle(v: VehicleRecord) {
    touch(v)
    vehicles.value.unshift(v)
    if (v.vehicleNo.endsWith(String(seq.value).padStart(4, '0'))) seq.value++
  }

  function updateVehicle(v: VehicleRecord) {
    const idx = vehicles.value.findIndex((x) => x.id === v.id)
    if (idx === -1) return
    touch(v)
    vehicles.value[idx] = v
  }

  function removeVehicle(id: string) {
    vehicles.value = vehicles.value.filter((v) => v.id !== id)
  }

  /** 供应商提交审批：未更新 / 被退回 → 审批中 */
  function submitForApproval(id: string) {
    const v = find(id)
    if (!v) return
    v.approvalStatus = 'pending'
    v.submittedAt = fmtDateTime(new Date())
    v.auditedAt = ''
    v.auditRemark = ''
    v.auditor = ''
    touch(v)
  }

  /** 平台审批通过 */
  function approve(id: string, remark = '') {
    const v = find(id)
    if (!v) return
    v.approvalStatus = 'approved'
    v.auditedAt = fmtDateTime(new Date())
    v.auditor = CURRENT_MANAGER
    v.auditRemark = remark
    touch(v)
  }

  /** 平台审批不通过，必须带退回原因 */
  function reject(id: string, reason: string) {
    const v = find(id)
    if (!v) return
    v.approvalStatus = 'rejected'
    v.auditedAt = fmtDateTime(new Date())
    v.auditor = CURRENT_MANAGER
    v.auditRemark = reason
    touch(v)
  }

  function setDisabled(id: string, disabled: boolean) {
    const v = find(id)
    if (!v) return
    v.disabled = disabled
    touch(v)
  }

  /** 一键造数 */
  function generate(opts: VehicleGenOptions): number {
    const rows = generateVehicles(opts, seq.value)
    seq.value += rows.length
    vehicles.value = [...rows, ...vehicles.value]
    return rows.length
  }

  /** 清空（按供应商可选） */
  function clearAll(supplierId?: string) {
    vehicles.value = supplierId
      ? vehicles.value.filter((v) => v.supplier.id !== supplierId)
      : []
    persist()
  }

  /** 重新播种（清空后恢复演示数据） */
  function reseed() {
    seq.value = 1
    seed()
  }

  const ownVehicles = computed(() => vehicles.value.filter((v) => v.supplier.id === CURRENT_SUPPLIER.id))

  /** 工作台临期提醒用的计数 */
  const reminders = computed(() => {
    const own = ownVehicles.value
    const info = (list: VehicleRecord[]) => list.map((v) => ({ v, e: expiryOf(v) }))
    return {
      inspectionSoon: info(own).filter((x) => x.e.inspectionSoon).length,
      policySoon: info(own).filter((x) => x.e.policySoon).length,
      notUpdated: own.filter((v) => v.approvalStatus === 'not_updated').length,
      pendingAll: vehicles.value.filter((v) => v.approvalStatus === 'pending').length,
      expiredOwn: info(own).filter((x) => x.e.expired).length,
    }
  })

  load()

  return {
    vehicles, seq, ownVehicles, reminders,
    addVehicle, updateVehicle, removeVehicle,
    submitForApproval, approve, reject, setDisabled,
    generate, clearAll, reseed,
  }
})
