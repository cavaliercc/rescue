/**
 * 一体化事故订单发起（后端 ClaimOrderController 转发到内网 `openApi/claim/allotOrder`）。
 * 字段名、类型与理赔侧报文保持一致：大多数是字符串，rescueType 是数字。
 */
import http from './http'

export interface ClaimCategoryExt {
  name: string
  type: number
}

export interface ClaimOrderPayload {
  accidentNo: string
  auxiliaryWheelQuantity: string
  basement: string
  caseFromFlag: string
  caseReptTime: string
  caseType: string
  estimateFee: string
  estimateNo: string
  expdestAddress: string
  expdestLat: string
  expdestLon: string
  fileList: Record<string, unknown>[]
  insuranceCode: string
  policyNo: string
  rescueAddrLat: string
  rescueAddrLon: string
  rescueAddress: string
  rescueCategory: string
  rescueCategoryExt: ClaimCategoryExt[]
  rescueType: number
  seats: string
  surveyorCode: string
  surveyorName: string
  surveyorPhone: string
  tonnage: string
  userName: string
  userPhone: string
  vehBrand: string
  vehIdentiNum: string
  vehNo: string
  vehType: string
}

export interface ClaimPing {
  baseUrl: string
  url: string
  reachable: boolean
  detail?: string
  elapsedMs: number
}

/** 网络上通了就会返回；ok 是按返回内容推断的成败 */
export interface ClaimResult {
  url: string
  httpStatus: number
  ok: boolean
  message?: string
  caseId?: string
  response: unknown
  elapsedMs: number
}

const BASE = '/api/external/claim'

export const claimApi = {
  ping: async (): Promise<ClaimPing> => {
    const res = await http.get(`${BASE}/ping`, { silent: true, timeout: 15000 })
    return (res as unknown as { data: ClaimPing }).data
  },
  allotOrder: async (payload: ClaimOrderPayload): Promise<ClaimResult> => {
    const res = await http.post(`${BASE}/allot-order`, payload, { silent: true, timeout: 45000 })
    return (res as unknown as { data: ClaimResult }).data
  },
}
