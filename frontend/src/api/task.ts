import axios from 'axios'
import http, { ApiError } from './http'
import type { TaskStartParams, TaskStartResult, TaskStatus, LogsResult, OrderDetail, TechnicianActionRequest, CreateOrderRequest, DispatchTechnicianRequest } from '@/types/task'

async function req<T>(method: 'get' | 'post', path: string, payload?: unknown, headers?: Record<string, string>, timeout?: number): Promise<T> {
  const res = await http.request<{ code: number; msg: string; data: T }>({
    method,
    url: path,
    headers,
    timeout,
    ...(method === 'post' ? { data: payload } : { params: payload }),
  })
  return (res as any).data as T
}

/** 建单没等到结果（后端回 504、网关超时、网断了）：平台上可能已经建成，不能直接再发一次 */
export function orderMayExist(e: unknown): boolean {
  if (e instanceof ApiError) return e.code === 504
  return axios.isAxiosError(e) && e.response?.status !== 401
}

export const taskApi = {
  /** manual=true：后端在用顶栏「令牌」里手动填写的 esb-token，没走自动登录 */
  autoLogin: () =>
    req<{ token: string; user?: unknown; manual?: boolean }>('post', '/api/external/auth/login', {}),
  refreshToken: () =>
    req<{ token: string; user?: unknown; manual?: boolean }>('post', '/api/external/auth/refresh', {}),
  appLogin: (tech: 'hu' | 'chen' = 'hu') =>
    req<{ token: string; user?: unknown }>('post', `/api/external/auth/app-login?tech=${tech}`, {}),
  queryOrder: (caseId: string) =>
    req<OrderDetail>('get', `/api/external/order/${caseId}`),
  queryCaseByCustomerKey: (key: string) =>
    req<Record<string, unknown>[]>('get', '/api/external/order/by-key', { key }),
  queryTaskListByCaseId: (caseId: string, token?: string) =>
    req<unknown>('get', `/api/external/rms/task-list/${caseId}`, undefined,
      token ? { 'X-Esb-Token': token } : undefined),
  start: (params: TaskStartParams) => req<TaskStartResult>('post', '/api/task/start', params),
  pause: (taskId: string) => req<null>('post', `/api/task/pause?taskId=${taskId}`),
  resume: (taskId: string) => req<null>('post', `/api/task/resume?taskId=${taskId}`),
  stop: (taskId: string) => req<null>('post', `/api/task/stop?taskId=${taskId}`),
  getStatus: (taskId: string) => req<TaskStatus>('get', `/api/task/status?taskId=${taskId}`),
  pingExternal: async (): Promise<{ target?: string; status: string; elapsedMs?: number; detail?: string }> => {
    const res = await http.request<{ code: number; msg: string; data: { target?: string; status: string; elapsedMs?: number; detail?: string } }>({
      method: 'get',
      url: '/api/external/ping',
      timeout: 6000,
      silent: true,
    })
    return (res as any).data
  },
  getAllStatus: () => req<TaskStatus[]>('get', '/api/task/status/all'),
  getLogs: (taskId: string, page = 1, limit = 20) =>
    req<LogsResult>('get', `/api/task/logs?taskId=${taskId}`, { page, limit }),
  agentAssign: (caseId: string, rescueOrgId: number, token?: string) =>
    req<null>('post', `/api/cases/${caseId}/agent-assign?rescueOrgId=${rescueOrgId}`, undefined,
      token ? { 'X-Esb-Token': token } : undefined),
  dispatch: (caseId: string, body: DispatchTechnicianRequest, token?: string) =>
    req<null>('post', `/api/cases/${caseId}/dispatch`, body,
      token ? { 'X-Esb-Token': token } : undefined),
  technicianSign: (caseId: string, body: TechnicianActionRequest, token?: string) =>
    req<null>('post', `/api/cases/${caseId}/technician/sign`, body,
      token ? { 'X-Esb-Token': token } : undefined),
  technicianArrive: (caseId: string, body: TechnicianActionRequest, token?: string) =>
    req<null>('post', `/api/cases/${caseId}/technician/arrive`, body,
      token ? { 'X-Esb-Token': token } : undefined),
  technicianStart: (caseId: string, body: TechnicianActionRequest, token?: string) =>
    req<null>('post', `/api/cases/${caseId}/technician/start`, body,
      token ? { 'X-Esb-Token': token } : undefined),
  technicianComplete: (caseId: string, body: TechnicianActionRequest, token?: string) =>
    req<null>('post', `/api/cases/${caseId}/technician/complete`, body,
      token ? { 'X-Esb-Token': token } : undefined),
  /** 后端最多等平台 40 秒，这里要比它长。失败不弹提示：没等到结果时该提醒去核对，由页面自己说 */
  createOrder: async (body: CreateOrderRequest, esbToken?: string): Promise<unknown> => {
    const res = await http.post('/api/external/order/create', body, {
      headers: esbToken ? { 'X-Esb-Token': esbToken } : undefined, timeout: 60_000, silent: true,
    })
    return res.data
  },
  /** 平台订单列表。totalNum 是符合条件的总数，不是这一页的条数；失败不弹提示，由页面自己写明原因 */
  queryOrderManage: async (body: Record<string, unknown>) => {
    const res = await http.post('/api/external/order/query', body, { silent: true }) as unknown as
      { data: { list?: Record<string, unknown>[]; totalNum?: number } }
    return { rows: res.data.list ?? [], total: res.data.totalNum ?? 0 }
  },
  queryAcctList: (body: Record<string, unknown>) =>
    req<unknown>('post', '/api/external/oms/acct/list', body),
  getRescueSampleImage: (companyId: string | number, rescueCategory: string | number, rescueResult?: string | number) =>
    req<unknown>('get', '/api/external/order/sample-image', {
      companyId,
      rescueCategory,
      ...(rescueResult != null && rescueResult !== '' ? { rescueResult } : {}),
    }),
  uploadImage: (formData: FormData, token?: string) =>
    req<unknown>('post', '/api/external/caseFile/uploadImage', formData,
      token ? { 'X-Esb-Token': token } : undefined),
  // 后端每张必传照片前会 sleep 3s 再上传（实测 7 张必传，单次约 30-40s），超时留足
  autoUpload: (caseId: string, taskId: string, token?: string) =>
    req<string>('post', '/api/external/caseFile/autoUpload', { caseId, taskId },
      token ? { 'X-Esb-Token': token } : undefined, 180000),

  // ── H5 模拟（技师走 H5 页面接口，身份靠链接 id + 设备号 + 短信验证码）──
  h5GenLink: (body: { rescueType: number; caseId: string; caseFromOrgId: number; caseToOrgId: number }, token?: string) =>
    req<{ id: string }>('post', '/api/external/h5/gen-link', body,
      token ? { 'X-Esb-Token': token } : undefined),
  h5OfflineDispatch: (body: Record<string, unknown>, token?: string) =>
    req<unknown>('post', '/api/external/h5/offline-dispatch', body,
      token ? { 'X-Esb-Token': token } : undefined),
  h5SendCode: (mobilePhone: string) =>
    req<{ sno: string }>('post', '/api/external/h5/send-code', { mobilePhone }),
  h5OrderInfo: (h5Id: string) =>
    req<Record<string, unknown>>('get', `/api/external/h5/order-info/${h5Id}`),
}
