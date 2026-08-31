import type { DictItem, PlatformPolicy, PlatformVehicle, VehicleWritePayload } from '@/api/vehicle'
import type { PolicyKind, VehicleApprovalStatus, VehicleRecord } from '@/types/vehicle'

/**
 * 外部平台字段 ↔ 页面模型的唯一映射处。
 * 平台字段名（vehNo / vehVinNo / approveStatus …）与页面模型完全不同，全部换算集中在这里，
 * 组件只认页面模型，接口变了只改这一个文件。
 */

/**
 * approveStatus：**0=未更新 1=待审批 2=被退回 3=审批通过**。
 * 取自平台自己的前端（v3.0 `vehManage/components/CommonModule.vue` 的 getStatusParams），
 * 不要照数据猜——线上有「被退回后重新提交」的车，rejectReason 会留着，只看字段会把 1 和 2 认反。
 */
export const APPROVE_STATUS_TO_LOCAL: Record<number, VehicleApprovalStatus> = {
  0: 'not_updated',
  1: 'pending',
  2: 'rejected',
  3: 'approved',
}

export const LOCAL_TO_APPROVE_STATUS: Record<VehicleApprovalStatus, number> = {
  not_updated: 0,
  pending: 1,
  rejected: 2,
  approved: 3,
}

/** 审批动作：2=不通过 3=通过 */
export const APPROVE_PASS = 3
export const APPROVE_REJECT = 2

/** expireType：1=年检 2=保险 **3=全部**（平台原生支持「全部过期」，不用自己合并两次查询） */
export const EXPIRE_INSPECTION = '1'
export const EXPIRE_POLICY = '2'
export const EXPIRE_ALL = '3'

/** policyType → 页面上的三种保单 */
const POLICY_TYPE_TO_KIND: Record<number, PolicyKind> = { 1: 'compulsory', 2: 'commercial', 3: 'cargo' }
export const POLICY_KIND_TO_TYPE: Record<PolicyKind, number> = { compulsory: 1, commercial: 2, cargo: 3 }

/** fileInfos.fileType → 附件槽位 */
const FILE_TYPE_TO_SLOT: Record<number, string> = { 1: 'photo', 2: 'licenseFront', 3: 'licenseBack' }

function splitCodes(value?: string): string[] {
  return (value || '').split(',').map((s) => s.trim()).filter(Boolean)
}

function emptyPolicy() {
  return { insured: false, company: '', policyNo: '', startAt: '', endAt: '' }
}

function toPolicies(list?: PlatformPolicy[]): VehicleRecord['policies'] {
  const policies = {
    compulsory: emptyPolicy(),
    commercial: emptyPolicy(),
    cargo: emptyPolicy(),
  } as VehicleRecord['policies']
  ;(list || []).forEach((p) => {
    const kind = POLICY_TYPE_TO_KIND[p.policyType]
    if (!kind) return
    policies[kind] = {
      insured: true,
      // 平台的保单没有承保公司字段，只有保单号与起止时间
      company: '',
      policyNo: p.policyNo || '',
      startAt: p.insuranceBeginDate || '',
      endAt: p.insuranceExpireDate || '',
    }
  })
  return policies
}

/** 平台记录 → 页面模型 */
export function toRecord(p: PlatformVehicle): VehicleRecord {
  const categoryCodes = splitCodes(p.rescueCategory || p.mulitRescueCategoryStr)
  const serviceItems = p.rescueCategoryDesc?.length
    ? p.rescueCategoryDesc
    : splitCodes(p.rescueCategorysDesc)

  return {
    id: String(p.vehId),
    vehId: p.vehId,
    vehicleNo: String(p.vehId),
    plateNo: p.vehNo || '',
    vin: p.vehVinNo || '',
    vehicleType: p.vehTypeDesc || '',
    vehicleTypeCode: p.vehType != null ? String(p.vehType) : '',
    plateColor: p.vehPlateColor || '',
    tonnage: p.vehTon || '',
    ownership: p.vehOwnerType === 1 ? '外挂' : '自有',
    serviceItems,
    serviceCategoryCodes: categoryCodes,
    specialQualification: p.hasSpecialQualification === 1,
    ownerName: p.ownerName || '',
    inspectionExpireAt: p.annualInspectExpireDateStr || p.annualInspectExpireDate || '',
    policies: toPolicies(p.policyList),
    attachments: (p.fileInfos || []).map((f, i) => ({
      key: (FILE_TYPE_TO_SLOT[f.fileType] || `file${f.fileType}`) as VehicleRecord['attachments'][number]['key'],
      label: f.fileName || FILE_TYPE_TO_SLOT[f.fileType] || `附件${i + 1}`,
      fileName: f.fileName || '',
      url: f.fileUrl || '',
    })),
    supplier: {
      id: p.companyId != null ? String(p.companyId) : '',
      name: p.companyName || '',
      // 省市区在车辆接口里没有，平台侧筛选用的是 rescueCompanyList 的数据
      province: '',
      city: '',
      district: '',
    },
    companyId: p.companyId,
    approvalStatus: APPROVE_STATUS_TO_LOCAL[p.approveStatus ?? 0] ?? 'not_updated',
    // recStatus 的 0/1 含义未经确认（禁用/启用接口没实测过），所以不拿它当停用标记
    recStatus: p.recStatus,
    disabled: false,
    expireType: p.expireType || '',
    expireTypeDesc: p.expireTypeDesc || '',
    submittedAt: '',
    auditedAt: p.approveTime || '',
    auditor: p.approveAcctId || '',
    auditRemark: p.rejectReason || '',
    updatedAt: '',
  }
}

/**
 * 页面模型 → 新增/编辑载荷。
 *
 * 字段名与拼法**照平台自己的前端**（v3.0 `VehicleFormModal.vue` 的 submit）：
 * 基础字段平铺、保单走 `policyListJson`（JSON 字符串，不是 policyList[i].xxx 索引形式）、
 * 附件用扁平化的固定 part 名。车辆编号就是 vehId，新增时由平台自动生成，不要提交。
 */
export function toWritePayload(
  v: VehicleRecord,
  opts: { withPhotos?: boolean; area?: { provinceCode?: string; cityCode?: string; countyCode?: string } } = {},
): VehicleWritePayload {
  const fields: Record<string, string | number> = {
    vehNo: v.plateNo,
    vehVinNo: v.vin,
    vehType: v.vehicleTypeCode || '',
    vehPlateColor: v.plateColor || '',
    vehOwnerType: v.ownership === '外挂' ? 1 : 0,
    ownerName: v.ownerName || '',
    vehTon: v.tonnage || '',
    annualInspectExpireDate: v.inspectionExpireAt || '',
    hasSpecialQualification: v.specialQualification ? 1 : 0,
    rescueCategory: (v.serviceCategoryCodes || []).join(','),
  }
  if (v.companyId) fields.companyId = v.companyId
  // 编辑才带 vehId；新增时车辆编号由平台生成
  if (v.vehId) fields.vehId = v.vehId
  // 代理商视图（我们这个坐席就是）还要带供应商的省市区编码，与 v3.0 一致
  if (opts.area?.provinceCode) fields.provinceCode = opts.area.provinceCode
  if (opts.area?.cityCode) fields.cityCode = opts.area.cityCode
  if (opts.area?.countyCode) fields.countyCode = opts.area.countyCode

  const policyList = (Object.keys(POLICY_KIND_TO_TYPE) as PolicyKind[])
    .filter((kind) => v.policies[kind]?.insured)
    .map((kind) => ({
      policyType: POLICY_KIND_TO_TYPE[kind],
      policyNo: v.policies[kind].policyNo || '',
      insuranceBeginDate: v.policies[kind].startAt || '',
      insuranceExpireDate: v.policies[kind].endAt || '',
    }))
  fields.policyListJson = JSON.stringify(policyList)

  /** 附件 part 名（v3.0 的 attachFieldMap），保单附件只在投保时才传 */
  const photos: Array<{ part: string; label: string }> = []
  if (opts.withPhotos) {
    photos.push(
      { part: 'vehFile', label: '车辆照片' },
      { part: 'mainFile', label: '行驶证正本' },
      { part: 'copyFile', label: '行驶证副本' },
    )
    if (v.policies.compulsory?.insured) photos.push({ part: 'jqFile', label: '交强险保单' })
    if (v.policies.commercial?.insured) photos.push({ part: 'syFile', label: '商业险保单' })
    if (v.policies.cargo?.insured) photos.push({ part: 'hwFile', label: '货物险保单' })
  }

  return { fields, photos }
}

/** 字典 → Element Plus 下拉选项 */
export function dictOptions(list: DictItem[]): Array<{ value: string; label: string }> {
  return (list || []).map((d) => ({ value: String(d.key), label: d.label }))
}
