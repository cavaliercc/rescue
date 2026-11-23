import http from './http'

/** 手动令牌的两个槽位：坐席（全部坐席接口）/ 救援公司报备账号（只用于问题报备提交） */
export type ManualTokenRole = 'operator' | 'supplier'

export interface ManualTokenSlot {
  set: boolean
  /** 首尾几位，后端不回完整令牌 */
  preview?: string
  length?: number
  updatedAt?: number
  /** 最近一次被平台拒绝（401 / 校验失败） */
  rejectedAt?: number
  /** 最近一次校验通过 */
  verifiedAt?: number
  /** 对应的平台账号名（报备账号没配时为空） */
  account?: string
}

export interface ManualTokenStatus {
  operator: ManualTokenSlot
  supplier: ManualTokenSlot
  /** false = 数据库不可用，令牌只在内存里，后端重启会丢 */
  persistent: boolean
}

export interface VerifyResult {
  ok: boolean
  message: string
  status: ManualTokenSlot
}

const BASE = '/api/external/auth/manual-token'

async function req<T>(method: 'get' | 'post' | 'delete', url: string, opts: { data?: unknown; params?: unknown; silent?: boolean; timeout?: number } = {}): Promise<T> {
  const res = await http.request({ method, url, ...opts })
  return (res as unknown as { data: T }).data
}

export const externalTokenApi = {
  status: () => req<ManualTokenStatus>('get', BASE, { silent: true }),
  save: (role: ManualTokenRole, token: string) => req<ManualTokenStatus>('post', BASE, { data: { role, token } }),
  clear: (role: ManualTokenRole) => req<ManualTokenStatus>('delete', BASE, { params: { role } }),
  /** 拿令牌调一次平台字典接口；平台连不上时要等到超时 */
  verify: (role: ManualTokenRole) => req<VerifyResult>('post', `${BASE}/verify`, { params: { role }, timeout: 45000 }),
}
