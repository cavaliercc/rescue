/**
 * 多任务预派单（后端 PreDispatchController 代理 `rms/searchRescuePreAssignInfo` / `rms/modifyRescuePreAssignInfo`）。
 *
 * 平台建单后自动把订单预派给若干家救援公司；各家调度在截止前接单：选一组在线的技师 + 车，报预计到达时长。
 * 接单只认那家公司自己的调度账号（.env 的 EXTERNAL_RESCUE_SUPPLIER_*），没配账号的公司只能看、不能报。
 */
import http from './http'

/** 后端配置的调度账号及其所属公司 */
export interface SupplierAccountInfo {
  loginName: string
  ok: boolean
  orgId?: number
  orgName?: string
  realName?: string
  message?: string
}

/** 订单被预派到的一家公司（平台字段原样） */
export interface PreAssignRecord {
  caseId: string
  caseToOrgId: number
  caseToOrgName: string
  acceptOrderStopTime?: string
  jisId?: string
  jisName?: string
  vehId?: number
  vehNo?: string
  maybeArriveMinutes?: number
  reportAcctName?: string
  reportTime?: string
  /** 本系统有没有这家公司的调度账号 */
  hasAccount: boolean
}

/** 某家公司可派的一组技师 + 车 */
export interface DispatchableVeh {
  vehId: number
  vehNo: string
  jisId: string
  jisName: string
}

export interface ArriveOption {
  key: string
  label: string
}

export interface PreDispatchPayload {
  caseId: string
  orgId: number
  jisId: string
  vehId: number
  maybeArriveMinutes: number
}

/** 页面上的一条预派单明细（一单 × 一家被预派的公司）及结果 */
export interface PreDispatchEntry {
  caseId: string
  orgId: number
  orgName: string
  deadline: string
  hasAccount: boolean
  vehId: number | undefined
  jisId: string
  jisName: string
  vehNo: string
  minutes: number | undefined
  /** skip = 没有这家的调度账号；ok 也包括打开时平台上已经接过单的 */
  status: 'pending' | 'sending' | 'ok' | 'fail' | 'skip'
  message: string
}

const BASE = '/api/external/pre-dispatch'

/** 拦截器返回的是整个 ApiResponse，这里取出 data */
async function get<T>(path: string, params?: Record<string, unknown>, silent = false): Promise<T> {
  const res = await http.get(`${BASE}${path}`, { params, silent })
  return (res as unknown as { data: T }).data
}

export const preDispatchApi = {
  accounts: () => get<SupplierAccountInfo[]>('/accounts'),
  info: (caseId: string) => get<PreAssignRecord[]>(`/info/${caseId}`, undefined, true),
  vehicles: (orgId: number, caseId: string) => get<DispatchableVeh[]>('/vehicles', { orgId, caseId }),
  arriveOptions: () => get<ArriveOption[]>('/arrive-options'),
  /** 返回平台核实后的说明，失败抛错（错误信息即原因） */
  submit: async (payload: PreDispatchPayload): Promise<string> => {
    const res = await http.post(`${BASE}/submit`, payload, { silent: true, timeout: 30000 })
    return (res as unknown as { data: string }).data
  },
}
