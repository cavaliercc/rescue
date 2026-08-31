import type { PolicyKind, VehiclePolicy, VehicleRecord } from '@/types/vehicle'
import { randomName, randomPlate } from '@/utils/mock'
import { endOfDay, fmtDateTime, startOfDay } from '@/utils/vehicle'

/**
 * 造数：生成能直接喂给 `vehicle/manage/add` 的车辆草稿。
 *
 * 车型与服务项目**必须用平台字典的 key**（RESCUE_VEH_TYPE / RESCUE_CATEGORY），
 * 所以生成时由调用方把字典传进来，这里不再维护本地枚举。
 */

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

function randomPolicyNo(kind: PolicyKind, year: number): string {
  const head = { compulsory: 'J', commercial: 'P', cargo: 'H' }[kind]
  let tail = ''
  for (let i = 0; i < 8; i++) tail += randInt(0, 9)
  return `${head}${year}${tail}`
}

export type Health = 'normal' | 'soon' | 'expired'

/** 正常 = 3~24 个月后到期，临期 = 1~29 天后，过期 = 1~120 天前 */
function expireDate(health: Health): Date {
  const now = Date.now()
  if (health === 'expired') return new Date(now - randInt(1, 120) * DAY)
  if (health === 'soon') return new Date(now + randInt(1, 29) * DAY)
  return new Date(now + randInt(90, 730) * DAY)
}

function makePolicy(kind: PolicyKind, health: Health, insured: boolean): VehiclePolicy {
  if (!insured) return { insured: false, company: '', policyNo: '', startAt: '', endAt: '' }
  const end = expireDate(health)
  const start = new Date(end.getTime() - 365 * DAY)
  return {
    insured: true,
    company: '',
    policyNo: randomPolicyNo(kind, start.getFullYear()),
    startAt: startOfDay(start),
    endAt: endOfDay(end),
  }
}

export const PLATE_COLORS = ['蓝牌', '黄牌', '绿牌', '白牌']

export interface DraftOptions {
  /** 平台字典 RESCUE_VEH_TYPE */
  vehTypes: Array<{ value: string; label: string }>
  /** 平台字典 RESCUE_CATEGORY */
  categories: Array<{ value: string; label: string }>
  companyId: number
  companyName: string
  /** 车牌前缀，跟随供应商所在地市 */
  platePrefix: string
  health: Health
}

/** 生成一辆待提交的车辆 */
export function makeDraft(opts: DraftOptions): VehicleRecord {
  const type = opts.vehTypes.length ? pick(opts.vehTypes) : { value: '', label: '' }
  const catCount = randInt(1, Math.min(3, Math.max(1, opts.categories.length)))
  const cats: Array<{ value: string; label: string }> = []
  while (cats.length < catCount && opts.categories.length) {
    const c = pick(opts.categories)
    if (!cats.some((x) => x.value === c.value)) cats.push(c)
  }

  // 过期/临期落在年检还是保单上，两边都有可能
  const onInspection = opts.health === 'normal' ? false : chance(0.55)
  const onPolicy = opts.health === 'normal' ? false : !onInspection || chance(0.3)

  return {
    id: `draft-${Date.now().toString(36)}${Math.random().toString(36).slice(2, 7)}`,
    vehicleNo: '',
    plateNo: randomPlate(opts.platePrefix || '苏A'),
    vin: randomVin(),
    vehicleType: type.label,
    vehicleTypeCode: type.value,
    plateColor: pick(PLATE_COLORS),
    tonnage: String(randInt(2, 25)),
    ownership: chance(0.7) ? '自有' : '外挂',
    serviceItems: cats.map((c) => c.label),
    serviceCategoryCodes: cats.map((c) => c.value),
    specialQualification: chance(0.25),
    ownerName: randomName(),
    inspectionExpireAt: endOfDay(expireDate(onInspection ? opts.health : 'normal')),
    policies: {
      compulsory: makePolicy('compulsory', onPolicy ? opts.health : 'normal', chance(0.95)),
      commercial: makePolicy('commercial', onPolicy && chance(0.5) ? opts.health : 'normal', chance(0.85)),
      cargo: makePolicy('cargo', 'normal', chance(0.4)),
    } as Record<PolicyKind, VehiclePolicy>,
    attachments: [],
    supplier: { id: String(opts.companyId), name: opts.companyName, province: '', city: '', district: '' },
    companyId: opts.companyId,
    approvalStatus: 'not_updated',
    disabled: false,
    submittedAt: '',
    auditedAt: '',
    auditor: '',
    auditRemark: '',
    updatedAt: fmtDateTime(new Date()),
  }
}

/** 新增弹窗的空白车辆 */
export function blankVehicle(companyId: number, companyName: string): VehicleRecord {
  const empty = (): VehiclePolicy => ({ insured: true, company: '', policyNo: '', startAt: '', endAt: '' })
  return {
    id: `draft-${Date.now().toString(36)}`,
    vehicleNo: '',
    plateNo: '',
    vin: '',
    vehicleType: '',
    vehicleTypeCode: '',
    plateColor: '',
    tonnage: '',
    ownership: '自有',
    serviceItems: [],
    serviceCategoryCodes: [],
    specialQualification: false,
    ownerName: '',
    inspectionExpireAt: '',
    policies: { compulsory: empty(), commercial: empty(), cargo: { ...empty(), insured: false } },
    attachments: [],
    supplier: { id: String(companyId), name: companyName, province: '', city: '', district: '' },
    companyId,
    approvalStatus: 'not_updated',
    disabled: false,
    submittedAt: '',
    auditedAt: '',
    auditor: '',
    auditRemark: '',
    updatedAt: fmtDateTime(new Date()),
  }
}
