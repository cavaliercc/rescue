import { beforeEach, describe, expect, it, vi } from 'vitest'
import { backend, button, click, open, Refused, screen, toasts, type, wait } from '@/test/page'
import router from '@/router'
import AgentChatView from './AgentChatView.vue'

vi.unmock('element-plus')

const ASK = '例如：2611032700003 现在什么状态？（Enter 发送，Shift+Enter 换行）'
const action = (more = {}) => ({ id: 'A1', tool: 'cancel_order', title: '取消订单 C1', summary: '在平台上取消 C1', state: 'pending', ...more })

/** 流式对话走 fetch，不经过 axios：把事件按 SSE 的格式吐出来。`gate` 拖住最后那条回复 */
function answers(reply: object, { events = [], gate, status = 200 }: { events?: [string, object][]; gate?: Promise<unknown>; status?: number } = {}) {
  const block = ([name, data]: [string, object]) => new TextEncoder().encode(`event: ${name}\ndata: ${JSON.stringify(data)}\n\n`)
  const mock = vi.fn(async (_url: string, _init: RequestInit) => ({
    status, ok: status < 400,
    body: new ReadableStream({
      async start(c) {
        events.forEach((e) => c.enqueue(block(e)))
        await gate
        c.enqueue(block(['reply', reply]))
        c.close()
      },
    }),
  }))
  vi.stubGlobal('fetch', mock)
  return { body: () => JSON.parse(mock.mock.lastCall![1].body as string), mock }
}
const say = async (text: string) => {
  await type(ASK, text)
  await click('发送')
}
const bubbles = () => [...document.querySelectorAll('.ag-bubble')].map((b) => b.textContent!.trim())

beforeEach(() => {
  backend.on('GET /api/agent/config', { configured: true, model: 'm1', host: 'h1', tools: [{ name: 'cancel_order', description: '取消', write: true }, { name: 'q', description: '查', write: false }] })
  backend.on('GET /api/agent/templates', [])
  backend.on('POST /api/agent/conversations', { conflict: false, rev: 1 })
})

describe('AI助手', () => {
  it('发一句话：边做边显示在调什么工具，最后显示回复，并存到服务器', async () => {
    let done!: () => void
    const { body } = answers({ reply: '订单已完成', steps: [], actions: [] }, {
      events: [['status', { message: '正在理解' }], ['tool_start', { tool: 'q', label: '查订单' }]], gate: new Promise<void>((r) => { done = r }),
    })
    await open(AgentChatView)
    await say('C1 什么状态')
    expect(document.querySelector('.ag-thinking')!.textContent).toContain('● 查订单')
    expect(body()).toEqual({ messages: [{ role: 'user', content: 'C1 什么状态' }], autoConfirm: false })
    done()
    await wait(50)
    expect(bubbles()).toEqual(['C1 什么状态', '订单已完成'])
    await wait(1100)
    expect(backend.last('POST /api/agent/conversations').data.turns).toHaveLength(2)
  })

  it('要动平台的操作：点了「确认执行」才执行，连点两下也只执行一次', async () => {
    answers({ reply: '要取消吗', actions: [action()] })
    let done!: (v: unknown) => void
    backend.on('POST /api/agent/actions/A1/confirm', () => new Promise((r) => { done = r }))
    await open(AgentChatView)
    await say('取消 C1')
    expect(screen()).toContain('在平台上取消 C1')
    expect(backend.sent('POST /api/agent/actions/A1/confirm')).toHaveLength(0)
    const confirm = button('确认执行')!
    confirm.click()
    confirm.click()
    await wait(50)
    expect(backend.sent('POST /api/agent/actions/A1/confirm')).toHaveLength(1)
    expect(button('新对话')!.disabled).toBe(true) // 换了对话，结果会写到别的对话里
    done({ done: ['已取消 C1'] })
    await wait(50)
    expect(bubbles().at(-1)).toContain('【已执行】取消订单 C1')
    expect(bubbles().at(-1)).toContain('已取消 C1')
  })

  it('点「取消」：不执行，也告诉模型没执行', async () => {
    answers({ reply: '要取消吗', actions: [action()] })
    backend.on('POST /api/agent/actions/A1/cancel', null)
    await open(AgentChatView)
    await say('取消 C1')
    await click('取消')
    expect(backend.sent('POST /api/agent/actions/A1/confirm')).toHaveLength(0)
    const next = answers({ reply: '好的' })
    await say('然后呢')
    expect(next.body().messages.map((m: { content: string }) => m.content)).toContain('【已取消】取消订单 C1')
  })

  it('执行失败：写明原因，卡片标成失败', async () => {
    answers({ reply: '要取消吗', actions: [action()] })
    backend.on('POST /api/agent/actions/A1/confirm', new Refused('订单已完成，不能取消'))
    await open(AgentChatView)
    await say('取消 C1')
    await click('确认执行')
    expect(bubbles().at(-1)).toBe('【执行失败】取消订单 C1\n订单已完成，不能取消')
    expect(document.querySelector('.ag-action-head')!.textContent).toContain('执行失败')
  })

  it('没连上：显示原因，这条报错下次不会发给模型', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => { throw new Error('网断了') }))
    await open(AgentChatView)
    await say('你好')
    expect(bubbles()).toEqual(['你好', '网断了'])
    const { body } = answers({ reply: '在' })
    await say('在吗')
    expect(body().messages).toEqual([{ role: 'user', content: '你好' }, { role: 'user', content: '在吗' }])
  })

  it('上次关页面时还在执行的：标成「结果未知」，不能再点一次', async () => {
    localStorage.setItem('agentChatMeta', JSON.stringify({ id: 'X', rev: 0, title: '', owner: 'admin', dirty: true }))
    localStorage.setItem('agentChat', JSON.stringify([{ role: 'assistant', content: '要取消吗', actions: [action({ state: 'running' })] }]))
    await open(AgentChatView)
    expect(screen()).toContain('结果未知，见操作记录')
    expect(button('确认执行')).toBeUndefined()
  })

  it('开着「免确认」发出去；免确认时已经做完的，直接写结果', async () => {
    localStorage.setItem('agentAutoConfirm', '1')
    const { body } = answers({ reply: '建好了', actions: [action({ title: '建单', state: 'done', result: { done: '已建 C9' } })] })
    await open(AgentChatView)
    await say('建一单')
    expect(body().autoConfirm).toBe(true)
    expect(bubbles().at(-1)).toBe('【已执行】建单\n已建 C9')
  })

  it('常用指令：带订单号的默认只填进输入框；点它填进去、不直接发', async () => {
    const saved = [{ id: 1, text: '2611032700003 什么状态', send: false }]
    backend.on('POST /api/agent/templates', saved)
    const { mock } = answers({ reply: '' })
    await open(AgentChatView)
    await type(ASK, '2611032700003 什么状态')
    await click('存为常用')
    await wait(300)
    await click('保存')
    expect(backend.last('POST /api/agent/templates').data).toEqual({ text: '2611032700003 什么状态', send: false })
    await type(ASK, '')
    await click('✎ 2611032700003 什么状态')
    expect(document.querySelector<HTMLTextAreaElement>('.ag-input textarea')!.value).toBe('2611032700003 什么状态')
    expect(mock).not.toHaveBeenCalled()
  })

  it('大模型没配置：说清楚缺什么', async () => {
    backend.on('GET /api/agent/config', { configured: false, missing: 'LLM_API_KEY', tools: [] })
    await open(AgentChatView)
    expect(screen()).toContain('填 LLM_API_KEY 后重启后端')
  })

  it('登录过期：不在对话里报错，跳去登录页', async () => {
    const push = vi.spyOn(router, 'push').mockResolvedValue(undefined)
    answers({}, { status: 401 })
    await open(AgentChatView)
    await say('你好')
    expect(push).toHaveBeenCalledWith(expect.objectContaining({ path: '/welcome', query: expect.objectContaining({ expired: '1' }) }))
    expect(bubbles()).toEqual(['你好'])
    expect(toasts()).toEqual([])
  })
})
