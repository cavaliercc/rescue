import http from './http'

/** 外部平台的车辆记录（`/api/oms/vehicle/manage/list` 原样字段） */
export interface PlatformVehicle {
  vehId: number
  vehNo: string
  vehVinNo: string
  vehType: number
  vehTypeDesc?: string
  vehTon?: string
  vehPlateColor?: string
  vehOwnerType?: number
  vehOwnerTypeDesc?: string
  ownerName?: string
  hasSpecialQualification?: number
  companyId?: number
  companyName?: string
  adminCompanyId?: number
  /** 0=正常 1=停用（禁用/启用接口改的就是它） */
  recStatus?: number
  /** 0=未更新 1=待审批 2=被退回 3=审批通过（见 utils/vehicleMapper.ts 的说明） */
  approveStatus?: number
  approveTime?: string
  approveAcctId?: string
  rejectReason?: string
  annualInspectExpireDate?: string
  annualInspectExpireDateStr?: string
  /** 列表是 "1,2" 逗号串，详情里字段名是 rescueCategory */
  mulitRescueCategoryStr?: string
  rescueCategory?: string
  rescueCategorysDesc?: string
  rescueCategoryDesc?: string[]
  /** 平台算好的过期标记，前端不再自己推导 */
  expireType?: string
  expireTypeDesc?: string
  policyList?: PlatformPolicy[]
  fileInfos?: PlatformFile[]
}

export interface PlatformPolicy {
  recordId?: string
  vehId?: number
  /** 1=交强险 2=商业险 3=货物险 */
  policyType: number
  policyName?: string
  policyNo?: string
  policyUrl?: string
  insuranceBeginDate?: string
  insuranceExpireDate?: string
  isExpired?: number
}

export interface PlatformFile {
  /** 1=车辆照片 2=行驶证正本 3=行驶证副本（其余为保单附件） */
  fileType: number
  fileName?: string
  fileUrl?: string
}

/** 列表类接口的统一返回；平台用 retCode=4098 表示空结果，后端已折算成 empty=true */
export interface PageResult<T> {
  list: T[]
  totalNum: number
  curRecordNum?: number
  nextStartRow?: number
  empty?: boolean
}

export interface DictItem {
  key: string
  label: string
}

export interface ExpireCount {
  annualInspectExpireCount: number
  insuranceExpireCount: number
  notUpdatedCount: number
}

export interface VehicleQuery {
  startRow?: number
  maxSize?: number
  /** 0=未更新 1=待审批 2=被退回 3=审批通过（见 utils/vehicleMapper.ts 的说明） */
  approveStatus?: number
  vehNo?: string
  rescueCategory?: string | number
  companyId?: number
  /** 已过期页的过期类型筛选：1=年检 2=保单 */
  expireType?: string | number
  [key: string]: unknown
}

/** 新增/编辑的载荷：fields 平铺进 multipart，photos 由后端生成占位 PNG */
export interface VehicleWritePayload {
  fields: Record<string, string | number>
  photos?: Array<{ part: string; label: string }>
}

async function req<T>(method: 'get' | 'post', path: string, payload?: unknown): Promise<T> {
  const res = await http.request<{ code: number; msg: string; data: T }>({
    method,
    url: path,
    // 车辆列表最多 7000+ 条，外部平台偶尔慢，给足超时
    timeout: 30000,
    ...(method === 'post' ? { data: payload ?? {} } : {}),
  })
  return (res as any).data as T
}

const BASE = '/api/external/vehicle'

export const vehicleApi = {
  /** 车辆列表（供应商视图） */
  list: (query: VehicleQuery) => req<PageResult<PlatformVehicle>>('post', `${BASE}/list`, query),
  /** 车辆列表（平台视图，可按供应商筛选） */
  listByManage: (query: VehicleQuery) =>
    req<PageResult<PlatformVehicle>>('post', `${BASE}/list-by-manage`, query),
  detail: (vehId: number | string) =>
    req<{ detail: PlatformVehicle }>('get', `${BASE}/detail/${vehId}`),

  /** approveStatus: 3=通过 1=不通过（不通过必须带 rejectReason） */
  approve: (body: { vehId: number | string; approveStatus: number; rejectReason?: string }) =>
    req<unknown>('post', `${BASE}/approve`, body),
  remove: (vehId: number | string) => req<unknown>('get', `${BASE}/delete/${vehId}`),
  disable: (vehId: number | string) => req<unknown>('get', `${BASE}/disable/${vehId}`),
  enable: (vehId: number | string) => req<unknown>('get', `${BASE}/enable/${vehId}`),

  add: (payload: VehicleWritePayload) => req<unknown>('post', `${BASE}/add`, payload),
  modify: (payload: VehicleWritePayload) => req<unknown>('post', `${BASE}/modify`, payload),

  expireCount: (companyId?: number) =>
    req<{ detail: ExpireCount }>('post', `${BASE}/expire/count`, companyId ? { companyId } : {}),
  expireAnnualInspect: (query: VehicleQuery) =>
    req<PageResult<PlatformVehicle>>('post', `${BASE}/expire/annual-inspect`, query),
  expireInsurance: (query: VehicleQuery) =>
    req<PageResult<PlatformVehicle>>('post', `${BASE}/expire/insurance`, query),
  waitApproveCount: () => req<{ count: number }>('get', `${BASE}/wait-approve-count`),

  companyList: (query: { startRow?: number; maxSize?: number; companyName?: string; [k: string]: unknown }) =>
    req<PageResult<Record<string, any>>>('post', `${BASE}/company-list`, query),
  dict: (dictType: string) => req<{ list: DictItem[] }>('post', `${BASE}/dict`, { dictType }),
}
