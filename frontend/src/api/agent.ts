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

/** 对话里生成、等用户确认的写操作 */
export interface AgentAction {
  id: string
  tool: string
  title: string
  summary: string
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

export class AgentAuthError extends Error {
  constructor() {
    super('未登录或登录已过期，请重新登录')
  }
}

export const agentApi = {
  config: () => call<AgentConfig>('get', '/api/agent/config'),
  /** 一轮里可能串好几次工具 + 平台调用，给足 3 分钟 */
  chat: (messages: AgentMessage[]) => call<AgentReply>('post', '/api/agent/chat', { messages }, 180000),
  /** 模拟一单：随机终点 + 路线规划 + 派单调度 + 启动，十几到几十秒 */
  confirm: (id: string) => call<unknown>('post', `/api/agent/actions/${id}/confirm`, undefined, 180000),
  cancel: (id: string) => call<null>('post', `/api/agent/actions/${id}/cancel`),
}
