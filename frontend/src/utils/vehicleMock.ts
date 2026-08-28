import {
  ATTACHMENT_SLOTS, CURRENT_MANAGER, INSURERS, PLATE_COLORS, SUPPLIERS,
  SUPPLIER_PLATE_PREFIX, VEHICLE_TYPES,
} from '@/constants/vehicle'
import type {
  PolicyKind, SupplierRef, VehicleApprovalStatus, VehicleAttachment,
  VehicleGenOptions, VehiclePolicy, VehicleRecord,
} from '@/types/vehicle'
import { randomName, randomPlate } from '@/utils/mock'
import { endOfDay, fmtDateTime, placeholderImage, startOfDay } from '@/utils/vehicle'

const DAY = 24 * 60 * 60 * 1000

function pick<T>(list: readonly T[]): T {
  return list[Math.floor(Math.random() * list.length)]
}

function pickChar(str: string): string {
  return str[Math.floor(Math.random() * str.length)]
}

function randInt(min: number, max: number): number {
  return min + Math.floor(Math.random() * (max - min + 1))
}

function chance(p: number): boolean {
  return Math.random() < p
}

/** 车架号 VIN：17 位，不含 I / O / Q */
const VIN_CHARS = 'ABCDEFGHJKLMNPRSTUVWXYZ0123456789'
export function randomVin(): string {
  let vin = pick(['LFV', 'LSV', 'LVS', 'WVW', 'LZY', 'LGB', 'LBV', 'LSG'])
  for (let i = vin.length; i < 17; i++) vin += pickChar(VIN_CHARS)
  return vin
}

/** 保单号：险种首字母 + 年份 + 8 位数字 */
function randomPolicyNo(kind: PolicyKind, year: number): string {
  const head = { compulsory: 'J', commercial: 'P', cargo: 'H' }[kind]
  let tail = ''
  for (let i = 0; i < 8; i++) tail += randInt(0, 9)
  return `${head}${year}${tail}`
}

export type Health = 'normal' | 'soon' | 'expired'

/** 按健康度给一个到期日：正常 = 3~24 个月后，临期 = 1~29 天后，过期 = 1~120 天前 */
function expireDate(health: Health): Date {
  const now = Date.now()
  if (health === 'expired') return new Date(now - randInt(1, 120) * DAY)
  if (health === 'soon') return new Date(now + randInt(1, 29) * DAY)
  return new Date(now + randInt(90, 730) * DAY)
}

function makePolicy(kind: PolicyKind, health: Health, insured: boolean): VehiclePolicy {
  if (!insured) {
    return { insured: false, company: '', policyNo: '', startAt: '', endAt: '' }
  }
  const end = expireDate(health)
  const start = new Date(end.getTime() - 365 * DAY)
  return {
    insured: true,
    company: pick(INSURERS),
    policyNo: randomPolicyNo(kind, start.getFullYear()),
    startAt: startOfDay(start),
    endAt: endOfDay(end),
  }
}

/** 附件占位图；未更新的旧车辆只有零星附件，正好对应「请补充证照及相关附件」 */
function makeAttachments(plateNo: string, policies: Record<PolicyKind, VehiclePolicy>, sparse: boolean): VehicleAttachment[] {
  const list: VehicleAttachment[] = []
  ATTACHMENT_SLOTS.forEach((slot, i) => {
    if (slot.key === 'policyCompulsory' && !policies.compulsory.insured) return
    if (slot.key === 'policyCommercial' && !policies.commercial.insured) return
    if (slot.key === 'policyCargo' && !policies.cargo.insured) return
    if (sparse && slot.key !== 'photo' && chance(0.7)) return
    list.push({
      key: slot.key,
      label: slot.label,
      fileName: `${plateNo}_${slot.label}.${slot.key === 'photo' ? 'jpg' : 'png'}`,
      url: placeholderImage(slot.label, plateNo, (i * 47 + 205) % 360),
    })
  })
  return list
}

function plateColorFor(typeLabel: string): string {
  const type = VEHICLE_TYPES.find((t) => t.label === typeLabel)
  if (type?.plateColors) return pick(type.plateColors)
  if (typeLabel === '路修车') return '蓝牌'
  if (typeLabel === '吊车' || typeLabel === '随车吊') return '黄牌'
  return pick(PLATE_COLORS)
}

function tonnageFor(typeLabel: string): string {
  const type = VEHICLE_TYPES.find((t) => t.label === typeLabel)
  if (!type || type.tonnage === 'none') return ''
  if (type.tonnage === 'select') return pick(type.options ?? ['3', '5', '8', '10'])
  return String(randInt(2, 25))
}

function servicesFor(typeLabel: string): string[] {
  const type = VEHICLE_TYPES.find((t) => t.label === typeLabel)
  if (!type) return ['拖车']
  const items = [...type.services]
  ;(type.extraServices ?? []).forEach((s) => {
    if (chance(0.45) && !items.includes(s)) items.push(s)
  })
  return items
}

/** 车辆编号 CL + yyyyMM + 4 位流水 */
export function vehicleNoOf(seq: number, at = new Date()): string {
  return `CL${at.getFullYear()}${String(at.getMonth() + 1).padStart(2, '0')}${String(seq).padStart(4, '0')}`
}

const REJECT_REASONS = [
  '行驶证副本模糊，无法识别年检有效期，请重新上传',
  '保单已过期，请上传最新的交强险保单',
  '车辆照片未拍到完整车牌，请补拍',
  '车辆吨位与行驶证不符，请核实后重新提交',
  '缺少商业险保单附件，请补充',
]

const STATUS_POOL: VehicleApprovalStatus[] = [
  'not_updated', 'not_updated', 'not_updated',
  'pending', 'pending',
  'rejected',
  'approved', 'approved', 'approved', 'approved',
]

// 车型抽样池：拖车类多一些，更像真实车队
const VEHICLE_TYPE_POOL = [
  '平板拖车', '平板拖车', '平板拖车',
  '路修车', '路修车',
  '全落地板拖车', '吊车', '随车吊', '叉车', '地库专用拖车', '其他改装特种车辆',
]

/** 生成一辆车 */
export function makeVehicle(
  seq: number,
  supplier: SupplierRef,
  status: VehicleApprovalStatus,
  health: Health,
): VehicleRecord {
  const now = new Date()
  const typeLabel = pick(VEHICLE_TYPE_POOL)
  const prefix = SUPPLIER_PLATE_PREFIX[supplier.city] || '苏A'
  const plateNo = randomPlate(prefix)

  // 过期 / 临期落在年检还是保单上，两边都有可能（也可能同时）
  const onInspection = health === 'normal' ? false : chance(0.55)
  const onPolicy = health === 'normal' ? false : !onInspection || chance(0.3)

  const policies = {
    compulsory: makePolicy('compulsory', onPolicy ? health : 'normal', chance(0.95)),
    commercial: makePolicy('commercial', onPolicy && chance(0.5) ? health : 'normal', chance(0.85)),
    cargo: makePolicy('cargo', 'normal', chance(0.4)),
  } as Record<PolicyKind, VehiclePolicy>

  const submitted = new Date(now.getTime() - randInt(1, 45) * DAY)
  const audited = new Date(submitted.getTime() + randInt(1, 5) * DAY)

  return {
    id: `V${Date.now().toString(36)}${Math.random().toString(36).slice(2, 7)}`,
    vehicleNo: vehicleNoOf(seq, now),
    plateNo,
    vin: randomVin(),
    vehicleType: typeLabel,
    plateColor: plateColorFor(typeLabel),
    tonnage: tonnageFor(typeLabel),
    ownership: chance(0.7) ? '自有' : '外挂',
    serviceItems: servicesFor(typeLabel),
    specialQualification: chance(0.25),
    ownerName: chance(0.6) ? supplier.name : randomName(),
    inspectionExpireAt: endOfDay(expireDate(onInspection ? health : 'normal')),
    policies,
    attachments: makeAttachments(plateNo, policies, status === 'not_updated'),
    supplier,
    approvalStatus: status,
    disabled: status === 'approved' && chance(0.06),
    submittedAt: status === 'not_updated' ? '' : fmtDateTime(submitted),
    auditedAt: status === 'approved' || status === 'rejected' ? fmtDateTime(audited) : '',
    auditor: status === 'approved' || status === 'rejected' ? CURRENT_MANAGER : '',
    auditRemark: status === 'rejected' ? pick(REJECT_REASONS) : '',
    updatedAt: fmtDateTime(new Date(now.getTime() - randInt(0, 30) * DAY)),
  }
}

/** 按造数参数批量生成；startSeq 是车辆编号流水起点 */
export function generateVehicles(opts: VehicleGenOptions, startSeq: number): VehicleRecord[] {
  const list: VehicleRecord[] = []
  for (let i = 0; i < opts.count; i++) {
    const supplier = opts.supplierId
      ? SUPPLIERS.find((s) => s.id === opts.supplierId) ?? SUPPLIERS[0]
      : pick(SUPPLIERS)
    const status = opts.status === 'random' ? pick(STATUS_POOL) : opts.status
    const roll = Math.random() * 100
    const health: Health =
      roll < opts.expiredRatio ? 'expired'
      : roll < opts.expiredRatio + opts.soonRatio ? 'soon'
      : 'normal'
    list.push(makeVehicle(startSeq + i, supplier, status, health))
  }
  return list
}

/** 空白车辆（新增弹窗的初始值） */
export function blankVehicle(seq: number, supplier: SupplierRef): VehicleRecord {
  const empty = (): VehiclePolicy => ({ insured: true, company: '', policyNo: '', startAt: '', endAt: '' })
  return {
    id: `V${Date.now().toString(36)}${Math.random().toString(36).slice(2, 7)}`,
    vehicleNo: vehicleNoOf(seq),
    plateNo: '',
    vin: '',
    vehicleType: '',
    plateColor: '',
    tonnage: '',
    ownership: '自有',
    serviceItems: [],
    specialQualification: false,
    ownerName: '',
    inspectionExpireAt: '',
    policies: { compulsory: empty(), commercial: empty(), cargo: { ...empty(), insured: false } },
    attachments: [],
    supplier,
    approvalStatus: 'not_updated',
    disabled: false,
    submittedAt: '',
    auditedAt: '',
    auditor: '',
    auditRemark: '',
    updatedAt: fmtDateTime(new Date()),
  }
}
