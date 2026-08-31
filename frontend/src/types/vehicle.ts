/**
 * 供应商车辆管理的数据模型。
 *
 * 「已过期」不是一个存储状态：它由年检到期时间和保单到期时间推导（见 utils/vehicle.ts 的 expiryOf），
 * 所以一辆审批通过的车过期后会自动从「审批通过」子页移到「已过期」子页，不需要人工改状态。
 */

/** 审批状态（存储值） */
export type VehicleApprovalStatus = 'not_updated' | 'pending' | 'rejected' | 'approved'

/** 险种 */
export type PolicyKind = 'compulsory' | 'commercial' | 'cargo'

/** 附件槽位 */
export type AttachmentKey =
  | 'photo'
  | 'licenseFront'
  | 'licenseBack'
  | 'policyCompulsory'
  | 'policyCommercial'
  | 'policyCargo'

/** 单张保单；insured=false 即页面上的「无」（列表显示未投保） */
export interface VehiclePolicy {
  insured: boolean
  company: string
  policyNo: string
  startAt: string
  endAt: string
}

/** 附件占位图（前端演示不做真实上传，url 是内联 SVG 占位图） */
export interface VehicleAttachment {
  key: AttachmentKey
  label: string
  fileName: string
  url: string
}

/** 车辆所属供应商，平台侧按省市区 + 名称筛选 */
export interface SupplierRef {
  id: string
  name: string
  province: string
  city: string
  district: string
}

export interface VehicleRecord {
  id: string
  /** 平台主键，读回来的车辆才有；本地新建的为 undefined */
  vehId?: number
  /** 车辆编号；平台没有这个字段，读回来的用 vehId 顶替 */
  vehicleNo: string
  plateNo: string
  /** 车架号 VIN，17 位 */
  vin: string
  vehicleType: string
  /** 平台字典 RESCUE_VEH_TYPE 的 key，提交时用它而不是中文名 */
  vehicleTypeCode?: string
  plateColor: string
  /** 车辆吨位(T)；路修车/叉车等车型为空 */
  tonnage: string
  ownership: '自有' | '外挂'
  serviceItems: string[]
  /** 服务项目对应的 RESCUE_CATEGORY 字典 key，提交时是逗号串 */
  serviceCategoryCodes?: string[]
  /** 特殊救援资质 */
  specialQualification: boolean
  /** 车主（行驶证正本获取） */
  ownerName: string
  /** 年检有效期（行驶证副本获取） */
  inspectionExpireAt: string
  policies: Record<PolicyKind, VehiclePolicy>
  attachments: VehicleAttachment[]
  supplier: SupplierRef
  /** 平台的 companyId，筛选与提交都用它 */
  companyId?: number
  approvalStatus: VehicleApprovalStatus
  /** 平台的 recStatus 原值；0/1 的确切含义未实测确认，界面上不据此显示停用 */
  recStatus?: number
  /** 平台侧可禁用；禁用后仍在列表里，但标记为停用 */
  disabled: boolean
  /** 平台算好的过期标记：1=年检过期 2=保单过期，逗号分隔 */
  expireType?: string
  /** 平台给的过期描述，如「保单过期」，页面直接显示，不再本地推导 */
  expireTypeDesc?: string
  /** 提交审批时间 */
  submittedAt: string
  /** 审批时间 */
  auditedAt: string
  auditor: string
  /** 审批备注 / 退回原因 */
  auditRemark: string
  updatedAt: string
}

/** 造数参数 */
export interface VehicleGenOptions {
  count: number
  /** 指定供应商 id；空字符串表示随机 */
  supplierId: string
  /** 指定审批状态；'random' 表示按分布随机 */
  status: VehicleApprovalStatus | 'random'
  /** 生成结果里「临期」（30 天内到期）的比例 0-100 */
  soonRatio: number
  /** 生成结果里「已过期」的比例 0-100 */
  expiredRatio: number
}
