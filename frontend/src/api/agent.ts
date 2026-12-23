import http from './http'
import { authToken, sessionExpired } from '@/utils/session'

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
  /** 群通知发到哪（飞书 / 钉钉 / 企业微信），没配置就没有 */
  notify?: string
  tools: { name: string; description: string; write: boolean }[]
}

async function call<T>(method: 'get' | 'post' | 'delete', url: string, data?: unknown, timeout = 10000): Promise<T> {
  try {
    const res = await http.request<never, { data: T }>({
      method, url, data, timeout, silent: true,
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
  /** 技师流程某一步被平台拒绝的原因 */
  flowError?: string
  /** 模拟报备（多订单发起页的批量才有） */
  reportEnabled?: boolean
  reportMessage?: string
  reportDone?: boolean
  reportReply?: string
  reportPlatformResult?: string
  reportCustomerNotified?: boolean
  reportCsIntervene?: boolean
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
  /** partial：跑完了，但有用例没通过 */
  status: 'pending' | 'done' | 'partial' | 'failed' | 'cancelled' | 'expired'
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

export type AgentProgressEvent =
  | { type: 'status'; stage: string; round: number; message: string }
  | { type: 'tool_start'; tool: string; label: string }
  | { type: 'tool_done'; tool: string; label: string; ok: boolean; tookMs: number }

async function chatStream(
  messages: AgentMessage[],
  autoConfirm = false,
  onProgress?: (ev: AgentProgressEvent) => void,
): Promise<AgentReply> {
  const base = (import.meta.env.VITE_API_BASE_URL || '').replace(/\/$/, '')
  const token = authToken()
  const controller = new AbortController()
  const timer = window.setTimeout(() => controller.abort(), 240000)
  try {
    const res = await fetch(`${base}/api/agent/chat/stream`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        // 流式接口用 fetch，不经过 http.ts，令牌和 401 自己处理
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({ messages, autoConfirm }),
      signal: controller.signal,
    })
    if (res.status === 401) {
      sessionExpired(token)
      throw new AgentAuthError()
    }
    if (res.status === 404) {
      return await call<AgentReply>('post', '/api/agent/chat', { messages, autoConfirm }, 180000)
    }
    if (!res.ok || !res.body) {
      let msg = `请求失败（HTTP ${res.status}）`
      try {
        const j = await res.json()
        if (j?.msg) msg = j.msg
      } catch {
        // ignore
      }
      throw new Error(msg)
    }

    const reader = res.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''
    let finalReply: AgentReply | null = null
    let streamError: string | null = null

    const processBlock = (raw: string) => {
      const lines = raw.split(/\r?\n/)
      let eventName = 'message'
      const dataLines: string[] = []
      for (const line of lines) {
        if (line.startsWith('event:')) eventName = line.slice(6).trim()
        else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim())
      }
      if (!dataLines.length) return
      const payload = JSON.parse(dataLines.join('\n'))
      if (eventName === 'status') {
        onProgress?.({ type: 'status', stage: payload.stage, round: payload.round, message: payload.message })
      } else if (eventName === 'tool_start') {
        onProgress?.({ type: 'tool_start', tool: payload.tool, label: payload.label })
      } else if (eventName === 'tool_done') {
        onProgress?.({ type: 'tool_done', tool: payload.tool, label: payload.label, ok: !!payload.ok, tookMs: Number(payload.tookMs || 0) })
      } else if (eventName === 'reply') {
        finalReply = payload as AgentReply
      } else if (eventName === 'error') {
        streamError = payload?.message || '对话失败'
      }
    }

    while (true) {
      const { value, done } = await reader.read()
      if (value) {
        buffer += decoder.decode(value, { stream: !done })
        let idx = buffer.indexOf('\n\n')
        while (idx !== -1) {
          const block = buffer.slice(0, idx)
          buffer = buffer.slice(idx + 2)
          if (block.trim()) processBlock(block)
          idx = buffer.indexOf('\n\n')
        }
      }
      if (done) break
    }
    if (buffer.trim()) processBlock(buffer)
    if (streamError) throw new Error(streamError)
    if (!finalReply) throw new Error('连接已断开，未收到完整回复')
    return finalReply
  } catch (e: any) {
    if (e instanceof AgentAuthError) throw e
    if (e?.name === 'AbortError') throw new Error('等待超时：大模型或平台响应太慢')
    throw new Error(e?.message || '请求失败')
  } finally {
    window.clearTimeout(timer)
  }
}

/** 后台做完的事（后台结算、批量模拟跑完）；status 是 done / partial（跑完但有用例没通过）/ failed / cancelled */
export interface AgentNotice {
  id: string
  tool: string
  title: string
  status: 'done' | 'partial' | 'failed' | 'cancelled'
  text: string
  at: number
}

/** 常用指令；send=false 的只填进输入框 */
export interface AgentTemplate {
  id: number
  text: string
  send: boolean
}

export interface ConversationRow {
  id: string
  title: string
  turns: number
  updatedAt: number
}

export const agentApi = {
  testNotify: () => call<null>('post', '/api/agent/notify/test', undefined, 25000),
  conversations: () => call<ConversationRow[]>('get', '/api/agent/conversations'),
  /** 已经不在了回 null */
  conversation: (id: string) =>
    call<{ id: string; title: string; rev: number; turns: unknown[] } | null>('get', `/api/agent/conversations/${id}`),
  /** conflict=true：别处改过，这次没存 */
  saveConversation: (c: { id: string; rev: number; title: string; turns: unknown[] }) =>
    call<{ conflict: boolean; rev: number }>('post', '/api/agent/conversations', c),
  deleteConversation: (id: string) => call<null>('delete', `/api/agent/conversations/${id}`),
  /** 写操作都回整份列表 */
  templates: () => call<AgentTemplate[]>('get', '/api/agent/templates'),
  saveTemplate: (text: string, send: boolean) => call<AgentTemplate[]>('post', '/api/agent/templates', { text, send }),
  deleteTemplate: (id: number) => call<AgentTemplate[]>('delete', `/api/agent/templates/${id}`),
  config: () => call<AgentConfig>('get', '/api/agent/config'),
  /** 一轮里可能串好几次工具 + 平台调用，给足 3 分钟 */
  chat: (messages: AgentMessage[], autoConfirm = false) =>
    call<AgentReply>('post', '/api/agent/chat', { messages, autoConfirm }, 180000),
  /** SSE 进度版：实时反馈思考阶段和工具执行耗时 */
  chatStream,
  /** 模拟一单：随机终点 + 路线规划 + 派单调度 + 启动，十几到几十秒 */
  confirm: (id: string) => call<unknown>('post', `/api/agent/actions/${id}/confirm`, undefined, 180000),
  cancel: (id: string) => call<null>('post', `/api/agent/actions/${id}/cancel`),
  actionLog: (q: { tool?: string; status?: string; keyword?: string; mine?: boolean; page: number; size: number }) =>
    call<ActionLogPage>('get', `/api/agent/actions?${new URLSearchParams(
      Object.entries(q).filter(([, v]) => v !== undefined && v !== '' && v !== false).map(([k, v]) => [k, String(v)]),
    )}`),
  batch: (id: string) => call<BatchStatus>('get', `/api/agent/batches/${id}`),
  stopBatch: (id: string) => call<BatchStatus>('post', `/api/agent/batches/${id}/stop`),
  /** after 不传 = 第一次，只拿服务器时间 */
  notices: (after?: number) =>
    call<{ now: number; items: AgentNotice[] }>('get', `/api/agent/notices${after ? `?after=${after}` : ''}`),
}
