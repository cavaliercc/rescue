import { beforeEach, describe, expect, it, vi } from 'vitest'
import { sessionExpired } from '@/utils/session'
import http from './http'
import { agentApi, AgentAuthError, type AgentProgressEvent } from './agent'

vi.mock('@/utils/session', () => ({ authToken: () => 'jwt-1', sessionExpired: vi.fn() }))
vi.mock('./http', () => ({ default: { request: vi.fn() } }))

/** 把流式回答切成给定的几块（中文可能正好从字节中间断开） */
function stream(text: string, cuts: number[] = []) {
  const bytes = new TextEncoder().encode(text)
  const edges = [0, ...cuts, bytes.length]
  const body = new ReadableStream({ start(c) { edges.slice(1).forEach((end, i) => c.enqueue(bytes.slice(edges[i], end))); c.close() } })
  vi.mocked(fetch).mockResolvedValue(new Response(body, { status: 200 }))
}
const event = (name: string, data: unknown) => `event:${name}\ndata:${JSON.stringify(data)}\n\n`
const REPLY = { reply: '查到 3 张单', steps: [] }

beforeEach(() => { vi.mocked(http.request).mockReset() })

describe('流式对话', () => {
  it('边收边报进度，最后回完整回复；请求带登录令牌', async () => {
    stream(event('status', { stage: 'think', round: 1, message: '思考中' }) + event('tool_start', { tool: 'q', label: '查订单' })
      + event('tool_done', { tool: 'q', label: '查订单', ok: true, tookMs: '120' }) + event('reply', REPLY))
    const seen: AgentProgressEvent[] = []
    expect(await agentApi.chatStream([{ role: 'user', content: '查单' }], true, (e) => seen.push(e))).toEqual(REPLY)
    expect(seen.map((e) => e.type)).toEqual(['status', 'tool_start', 'tool_done'])
    expect(seen[2]).toMatchObject({ ok: true, tookMs: 120 })
    const [, init] = vi.mocked(fetch).mock.lastCall!
    expect(init!.headers).toMatchObject({ Authorization: 'Bearer jwt-1' })
    expect(JSON.parse(String(init!.body))).toMatchObject({ autoConfirm: true })
  })

  it('一条消息被切成几段、汉字从中间断开，也拼得回来', async () => {
    const text = event('reply', REPLY)
    const middle = new TextEncoder().encode(text.slice(0, text.indexOf('张'))).length + 1
    stream(text, [5, middle, middle + 3])
    expect(await agentApi.chatStream([])).toEqual(REPLY)
  })

  it('后端说出错、中途断开、HTTP 出错：都给出原因', async () => {
    stream(event('error', { message: '大模型没回应' }))
    await expect(agentApi.chatStream([])).rejects.toThrow('大模型没回应')
    stream(event('status', { stage: 'think', round: 1, message: '思考中' }))
    await expect(agentApi.chatStream([])).rejects.toThrow('未收到完整回复')
    vi.mocked(fetch).mockResolvedValue(new Response(JSON.stringify({ msg: '一次只能问一个问题' }), { status: 429 }))
    await expect(agentApi.chatStream([])).rejects.toThrow('一次只能问一个问题')
    vi.mocked(fetch).mockResolvedValue(new Response('<html>', { status: 502 }))
    await expect(agentApi.chatStream([])).rejects.toThrow('HTTP 502')
  })

  it('登录过期：走统一的过期处理', async () => {
    vi.mocked(fetch).mockResolvedValue(new Response('', { status: 401 }))
    await expect(agentApi.chatStream([])).rejects.toBeInstanceOf(AgentAuthError)
    expect(sessionExpired).toHaveBeenCalledWith('jwt-1')
  })

  it('后端还没有流式接口时改用普通接口', async () => {
    vi.mocked(fetch).mockResolvedValue(new Response('', { status: 404 }))
    vi.mocked(http.request).mockResolvedValue({ data: REPLY })
    expect(await agentApi.chatStream([])).toEqual(REPLY)
  })

  it('等太久就放弃', async () => {
    vi.useFakeTimers()
    vi.mocked(fetch).mockImplementation((_, init) => new Promise((_ok, no) => {
      init!.signal!.addEventListener('abort', () => no(Object.assign(new Error('aborted'), { name: 'AbortError' })))
    }))
    const asked = expect(agentApi.chatStream([])).rejects.toThrow('等待超时')
    await vi.advanceTimersByTimeAsync(240_000)
    await asked
  })
})

describe('普通接口的报错', () => {
  it.each([
    [{ response: { status: 401 } }, '登录已过期'],
    [{ code: 'ECONNABORTED' }, '等待超时'],
    [{ response: { status: 500, data: { msg: '数据库连不上' } } }, '数据库连不上'],
    [{}, '请求失败'],
  ])('%j → %s', async (error, message) => {
    vi.mocked(http.request).mockRejectedValue(error)
    await expect(agentApi.config()).rejects.toThrow(message)
  })

  it('操作记录只带填了的筛选条件', async () => {
    vi.mocked(http.request).mockResolvedValue({ data: {} })
    await agentApi.actionLog({ tool: '', status: 'done', keyword: undefined, mine: false, page: 1, size: 20 })
    expect(vi.mocked(http.request).mock.lastCall![0].url).toBe('/api/agent/actions?status=done&page=1&size=20')
  })
})
