import { EXPIRING_DAYS, POLICY_KINDS } from '@/constants/vehicle'
import type { VehicleRecord } from '@/types/vehicle'

/**
 * 车辆相关的日期工具。
 *
 * 注意：**过期与否不在这里算**——平台的列表接口直接给 `expireType` / `expireTypeDesc`，
 * 页面一律用平台的判定（见 utils/vehicleMapper.ts），这里只负责格式化和保险信息的展示行。
 */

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

/** 到期时间统一落在当天 23:59:59，与平台数据一致 */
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

/** 保险信息列的展示行：交强险: 2026-12-31 23:59:59 / 未投保 */
export function policyLines(
  v: VehicleRecord,
): Array<{ label: string; text: string; expired: boolean; soon: boolean }> {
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
