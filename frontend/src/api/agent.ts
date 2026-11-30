import http from './http'

export interface AgentMessage {
  role: 'user' | 'assistant'
  content: string
}

export interface AgentStep {
  tool: string
  arguments: string
  ok: boolean
  error?: string
  preview?: string
  tookMs: number
}

/** 对话里的写操作：pending 等用户确认；done / failed 是「免确认」模式下后端已经直接执行了 */
export interface AgentAction {
  id: string
  tool: string
  title: string
  summary: string
  state?: 'pending' | 'done' | 'failed'
  result?: unknown
  error?: string | null
}

export interface AgentReply {
  reply: string
  steps: AgentStep[]
  actions?: AgentAction[]
}

export interface AgentConfig {
  configured: boolean
  missing?: string
  model: string
  host: string
  amapConfigured?: boolean
  tools: { name: string; description: string; write: boolean }[]
}

/** 本系统登录拿到的 JWT；/api/agent/** 是唯一要求登录的路由组（http.ts 默认不带它） */
function authHeaders() {
  const token = localStorage.getItem('token')
  return token ? { Authorization: `Bearer ${token}` } : {}
}

async function call<T>(method: 'get' | 'post', url: string, data?: unknown, timeout = 10000): Promise<T> {
  try {
    const res = await http.request<never, { data: T }>({
      method, url, data, timeout, silent: true, headers: authHeaders(),
    })
    return res.data
  } catch (e: any) {
    if (e?.response?.status === 401) throw new AgentAuthError()
    if (e?.code === 'ECONNABORTED') throw new Error('等待超时：大模型或平台响应太慢')
    throw new Error(e?.response?.data?.msg || e?.message || '请求失败')
  }
}

/** 批量模拟进度（GET /api/agent/batches/{id}） */
export interface BatchItem {
  caseId: string
  tech: string
  bound: boolean
  state: 'waiting' | 'starting' | 'running' | 'done' | 'failed' | 'skipped'
  message?: string
  taskId?: string
  taskState?: string
  progress?: number
  signed?: boolean
  arrived?: boolean
  started?: boolean
  completed?: boolean
  photoMessage?: string
  stopAfter?: string | null
}

export interface BatchStatus {
  batchId: string
  state: 'running' | 'stopping' | 'stopped' | 'finished'
  createdAt: string
  finishedAt?: string
  counts: Record<string, number>
  items: BatchItem[]
}

/** 写操作记录（GET /api/agent/actions） */
export interface ActionLogRow {
  id: string
  owner: string
  tool: string
  title: string
  summary?: string
  status: 'pending' | 'done' | 'failed' | 'cancelled' | 'expired'
  result?: string
  error?: string
  createdAt: string
  decidedAt?: string
  durationMs?: number | null
}

export interface ActionLogPage {
  total: number
  rows: ActionLogRow[]
  persistent: boolean
  error?: string
}

export class AgentAuthError extends Error {
  constructor() {
    super('未登录或登录已过期，请重新登录')
  }
}

export const agentApi = {
  config: () => call<AgentConfig>('get', '/api/agent/config'),
  /** 一轮里可能串好几次工具 + 平台调用，给足 3 分钟 */
  chat: (messages: AgentMessage[], autoConfirm = false) =>
    call<AgentReply>('post', '/api/agent/chat', { messages, autoConfirm }, 180000),
  /** 模拟一单：随机终点 + 路线规划 + 派单调度 + 启动，十几到几十秒 */
  confirm: (id: string) => call<unknown>('post', `/api/agent/actions/${id}/confirm`, undefined, 180000),
  cancel: (id: string) => call<null>('post', `/api/agent/actions/${id}/cancel`),
  actionLog: (q: { tool?: string; status?: string; keyword?: string; mine?: boolean; page: number; size: number }) =>
    call<ActionLogPage>('get', `/api/agent/actions?${new URLSearchParams(
      Object.entries(q).filter(([, v]) => v !== undefined && v !== '' && v !== false).map(([k, v]) => [k, String(v)]),
    )}`),
  batch: (id: string) => call<BatchStatus>('get', `/api/agent/batches/${id}`),
  stopBatch: (id: string) => call<BatchStatus>('post', `/api/agent/batches/${id}/stop`),
}
