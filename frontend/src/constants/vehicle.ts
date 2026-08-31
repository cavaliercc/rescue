import type { PolicyKind } from '@/types/vehicle'

/**
 * 车辆管理里**不来自平台字典**的少量常量。
 *
 * 车型（RESCUE_VEH_TYPE）与服务项目（RESCUE_CATEGORY）都改从平台字典拉取，见 stores/vehicle.ts；
 * 车牌颜色平台是自由文本，候选值放在 utils/vehicleMock.ts 的 PLATE_COLORS。
 */

export const OWNERSHIPS = ['自有', '外挂'] as const

/** 险种：policyType 1=交强险 2=商业险 3=货物险，均可选择「无」 */
export const POLICY_KINDS: Array<{ key: PolicyKind; label: string; required: boolean }> = [
  { key: 'compulsory', label: '交强险', required: true },
  { key: 'commercial', label: '商业险', required: false },
  { key: 'cargo', label: '货物险', required: false },
]

/** 承保公司候选（平台保单接口没有这个字段，仅本地填写时给个提示） */
export const INSURERS = [
  '中国人民财产保险', '中国平安财产保险', '中国太平洋财产保险', '中华联合财产保险',
  '大地财产保险', '阳光财产保险', '国寿财产保险', '永安财产保险',
]

/** 临期阈值：文档的「1 个月」；平台的临期列表也是这个口径 */
export const EXPIRING_DAYS = 30
