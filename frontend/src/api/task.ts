import http from './http'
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

export const taskApi = {
  autoLogin: () =>
    req<{ token: string; user?: unknown }>('post', '/api/external/auth/login', {}),
  refreshToken: () =>
    req<{ token: string; user?: unknown }>('post', '/api/external/auth/refresh', {}),
  appLogin: (tech: 'hu' | 'chen' = 'hu') =>
    req<{ token: string; user?: unknown }>('post', `/api/external/auth/app-login?tech=${tech}`, {}),
  queryOrder: (caseId: string) =>
    req<OrderDetail>('get', `/api/external/order/${caseId}`),
  queryTaskListByCaseId: (caseId: string, token?: string) =>
    req<unknown>('get', `/api/external/rms/task-list/${caseId}`, undefined,
      token ? { 'X-Esb-Token': token } : undefined),
  start: (params: TaskStartParams) => req<TaskStartResult>('post', '/api/task/start', params),
  pause: (taskId: string) => req<null>('post', `/api/task/pause?taskId=${taskId}`),
  resume: (taskId: string) => req<null>('post', `/api/task/resume?taskId=${taskId}`),
  stop: (taskId: string) => req<null>('post', `/api/task/stop?taskId=${taskId}`),
  getStatus: (taskId: string) => req<TaskStatus>('get', `/api/task/status?taskId=${taskId}`),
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
  createOrder: (body: CreateOrderRequest, esbToken?: string) =>
    req<unknown>('post', '/api/external/order/create', body,
      esbToken ? { 'X-Esb-Token': esbToken } : undefined),
  queryOrderManage: (body: Record<string, unknown>) =>
    req<unknown>('post', '/api/external/order/query', body),
  queryAcctList: (body: Record<string, unknown>, token?: string) =>
    req<unknown>('post', '/api/external/oms/acct/list', body,
      token ? { 'X-Esb-Token': token } : undefined),
  getRescueSampleImage: (companyId: string | number, rescueCategory: string | number, rescueResult: string | number) =>
    req<unknown>('get', '/api/external/order/sample-image', {
      companyId: companyId ?? '',
      rescueCategory: rescueCategory ?? '',
      rescueResult: rescueResult ?? '',
    }),
  uploadImage: (formData: FormData, token?: string) =>
    req<unknown>('post', '/api/external/caseFile/uploadImage', formData,
      token ? { 'X-Esb-Token': token } : undefined),
  autoUpload: (caseId: string, taskId: string, token?: string) =>
    req<unknown>('post', '/api/external/caseFile/autoUpload', { caseId, taskId },
      token ? { 'X-Esb-Token': token } : undefined, 60000),
}
