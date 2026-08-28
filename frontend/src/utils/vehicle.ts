import { ATTACHMENT_SLOTS, EXPIRING_DAYS, POLICY_KINDS } from '@/constants/vehicle'
import type { PolicyKind, VehicleRecord } from '@/types/vehicle'

const DAY = 24 * 60 * 60 * 1000

export function pad(n: number): string {
  return String(n).padStart(2, '0')
}

/** yyyy-MM-dd HH:mm:ss */
export function fmtDateTime(d: Date): string {
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(
    d.getMinutes(),
  )}:${pad(d.getSeconds())}`
}

/** 到期时间统一落在当天 23:59:59，和平台一致 */
export function endOfDay(d: Date): string {
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} 23:59:59`
}

export function startOfDay(d: Date): string {
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} 00:00:00`
}

export function parseDate(s: string): Date | null {
  if (!s) return null
  const d = new Date(s.replace(/-/g, '/'))
  return Number.isNaN(d.getTime()) ? null : d
}

/** 距到期天数；已过期返回负数，无日期返回 null */
export function daysUntil(s: string, now = Date.now()): number | null {
  const d = parseDate(s)
  if (!d) return null
  return Math.ceil((d.getTime() - now) / DAY)
}

/** 已投保的险种 */
export function insuredPolicies(v: VehicleRecord): Array<{ kind: PolicyKind; label: string }> {
  return POLICY_KINDS.filter((k) => v.policies[k.key]?.insured).map((k) => ({
    kind: k.key,
    label: k.label,
  }))
}

export interface ExpiryInfo {
  /** 年检剩余天数 */
  inspectionDays: number | null
  /** 已投保险种里最早的到期剩余天数 */
  policyDays: number | null
  inspectionExpired: boolean
  policyExpired: boolean
  expired: boolean
  inspectionSoon: boolean
  policySoon: boolean
  soon: boolean
  label: string
  /** 用于状态标签配色 */
  tone: 'success' | 'warning' | 'danger' | 'info'
}

/**
 * 年检 / 保单的到期判定。「已过期」子页与工作台临期提醒都基于它，
 * 所以过期是算出来的，不需要把车辆状态改成「已过期」。
 */
export function expiryOf(v: VehicleRecord, now = Date.now()): ExpiryInfo {
  const inspectionDays = daysUntil(v.inspectionExpireAt, now)
  const policyDayList = POLICY_KINDS
    .filter((k) => v.policies[k.key]?.insured)
    .map((k) => daysUntil(v.policies[k.key].endAt, now))
    .filter((d): d is number => d !== null)
  const policyDays = policyDayList.length ? Math.min(...policyDayList) : null

  const inspectionExpired = inspectionDays !== null && inspectionDays < 0
  const policyExpired = policyDays !== null && policyDays < 0
  const inspectionSoon = inspectionDays !== null && inspectionDays >= 0 && inspectionDays <= EXPIRING_DAYS
  const policySoon = policyDays !== null && policyDays >= 0 && policyDays <= EXPIRING_DAYS

  const expired = inspectionExpired || policyExpired
  const soon = inspectionSoon || policySoon

  let label = '正常'
  let tone: ExpiryInfo['tone'] = 'success'
  if (v.disabled) {
    label = '已停用'
    tone = 'info'
  } else if (inspectionExpired && policyExpired) {
    label = '年检/保单过期'
    tone = 'danger'
  } else if (inspectionExpired) {
    label = '年检过期'
    tone = 'danger'
  } else if (policyExpired) {
    label = '保单过期'
    tone = 'danger'
  } else if (soon) {
    label = '临期'
    tone = 'warning'
  }

  return {
    inspectionDays, policyDays,
    inspectionExpired, policyExpired, expired,
    inspectionSoon, policySoon, soon,
    label, tone,
  }
}

/** 保险信息列的展示行：交强险: 2026-12-31 23:59:59 / 未投保 */
export function policyLines(v: VehicleRecord): Array<{ label: string; text: string; expired: boolean; soon: boolean }> {
  const now = Date.now()
  return POLICY_KINDS.map((k) => {
    const p = v.policies[k.key]
    if (!p?.insured) return { label: k.label, text: '未投保', expired: false, soon: false }
    const days = daysUntil(p.endAt, now)
    return {
      label: k.label,
      text: p.endAt || '—',
      expired: days !== null && days < 0,
      soon: days !== null && days >= 0 && days <= EXPIRING_DAYS,
    }
  })
}

/**
 * 附件占位图：内联 SVG，不依赖任何静态资源，也不做真实上传。
 * 颜色按槽位固定，图上写明槽位名与车牌，便于在预览区分辨是哪一张。
 */
export function placeholderImage(label: string, caption: string, hue: number): string {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="640" height="440" viewBox="0 0 640 440">
  <defs>
    <linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="hsl(${hue},62%,58%)"/>
      <stop offset="100%" stop-color="hsl(${(hue + 38) % 360},58%,42%)"/>
    </linearGradient>
  </defs>
  <rect width="640" height="440" fill="url(#g)"/>
  <g fill="none" stroke="rgba(255,255,255,.22)" stroke-width="2">
    <rect x="24" y="24" width="592" height="392" rx="14"/>
    <path d="M24 330h592M150 24v392M470 24v392"/>
  </g>
  <g fill="rgba(255,255,255,.95)" font-family="'PingFang SC','Microsoft YaHei',sans-serif" text-anchor="middle">
    <text x="320" y="196" font-size="46" font-weight="700">${label}</text>
    <text x="320" y="252" font-size="26" opacity=".88">${caption}</text>
    <text x="320" y="382" font-size="18" opacity=".7">示例占位图 · PLACEHOLDER</text>
  </g>
</svg>`
  return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`
}

/**
 * 提交审批前的资料完整性检查（列表页直接点「提交审批」时用）。
 * 返回缺失项的中文名，空数组表示资料齐全。
 */
export function missingForSubmit(v: VehicleRecord): string[] {
  const missing: string[] = []
  if (!v.plateNo) missing.push('车牌号')
  if (!v.vin) missing.push('车架号')
  if (!v.vehicleType) missing.push('车辆类型')
  if (!v.plateColor) missing.push('车牌颜色')
  if (!v.serviceItems.length) missing.push('服务项目')
  if (!v.inspectionExpireAt) missing.push('年检有效期')
  const compulsory = v.policies.compulsory
  if (compulsory.insured && (!compulsory.policyNo || !compulsory.endAt)) missing.push('交强险保单信息')
  ATTACHMENT_SLOTS.filter((s) => s.required).forEach((s) => {
    if (!v.attachments.some((a) => a.key === s.key)) missing.push(s.label)
  })
  return missing
}
