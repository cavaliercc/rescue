import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import { ElMessage, ElMessageBox } from 'element-plus'
import { agentApi, AgentAuthError } from '@/api/agent'
import { withSetup } from '@/test/withSetup'
import { useAgentConversation } from './agentConversation'

vi.mock('@/api/agent', () => ({
  agentApi: { saveConversation: vi.fn(), conversation: vi.fn(), deleteConversation: vi.fn() },
  AgentAuthError: class extends Error {},
}))
const api = vi.mocked(agentApi)

interface Turn { role: 'user' | 'assistant'; content: string; steps?: { preview?: string }[] }
const turn = (content: string, role: Turn['role'] = 'user'): Turn => ({ role, content })
const later = (ms: number) => vi.advanceTimersByTimeAsync(ms)
const texts = (turns: Turn[]) => turns.map((t) => t.content)
const stored = () => texts(JSON.parse(localStorage.getItem('agentChat')!))

function open(owner = 'admin') {
  const onAuthLost = vi.fn()
  const page = withSetup(() => useAgentConversation<Turn>(owner, (raw) => raw, onAuthLost))
  return { ...page, chat: page.result, onAuthLost }
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.resetAllMocks()
  api.saveConversation.mockImplementation(async (c) => ({ conflict: false, rev: c.rev + 1 }))
})

describe('存', () => {
  it('浏览器里马上存一份，停手 1 秒后存到服务器；标题取第一句话', async () => {
    const { chat } = open()
    chat.turns.value.push(turn('查一下今天的单'))
    await flushPromises()
    expect(stored()).toEqual(['查一下今天的单'])
    expect(api.saveConversation).not.toHaveBeenCalled()
    chat.turns.value.push(turn('好的', 'assistant'))
    await later(1000)
    expect(api.saveConversation).toHaveBeenCalledTimes(1)
    expect(api.saveConversation.mock.lastCall![0]).toMatchObject({ rev: 0, title: '查一下今天的单' })
    chat.turns.value.push(turn('再来'))
    await later(1000)
    expect(api.saveConversation.mock.lastCall![0].rev).toBe(1)
  })

  it('没存上：标出来，30 秒后自己再存', async () => {
    api.saveConversation.mockRejectedValueOnce(new Error('断网'))
    const { chat } = open()
    chat.turns.value.push(turn('你好'))
    await later(1000)
    expect(chat.saveFailed.value).toBe(true)
    await later(30_000)
    expect(api.saveConversation).toHaveBeenCalledTimes(2)
    expect(chat.saveFailed.value).toBe(false)
  })

  it('同一个对话在别处先改了：本地这份另存成新对话，两边都不丢', async () => {
    api.saveConversation.mockResolvedValueOnce({ conflict: true, rev: 9 })
    const { chat } = open()
    chat.turns.value.push(turn('你好'))
    await later(1000)
    const [first, second] = api.saveConversation.mock.calls.map(([c]) => c)
    expect(second.id).not.toBe(first.id)
    expect(second.rev).toBe(0)
    expect(second.turns).toEqual(first.turns)
    expect(chat.currentId()).toBe(second.id)
    expect(ElMessage.info).toHaveBeenCalledWith(expect.stringContaining('另存成了新对话'))
  })

  it('登录过期：交给页面处理，不反复重试', async () => {
    api.saveConversation.mockRejectedValue(new AgentAuthError())
    const { chat, onAuthLost } = open()
    chat.turns.value.push(turn('你好'))
    await later(60_000)
    expect(onAuthLost).toHaveBeenCalledTimes(1)
    expect(api.saveConversation).toHaveBeenCalledTimes(1)
    expect(stored()).toEqual(['你好'])
  })

  it('太长时先丢工具返回的预览，再丢最早的；最多留 60 条', async () => {
    const { chat } = open()
    chat.turns.value = Array.from({ length: 70 }, (_, i) => turn('第' + i))
    await later(1000)
    expect(api.saveConversation.mock.lastCall![0].turns).toHaveLength(60)
    chat.turns.value = [turn('最早'), { ...turn('x'.repeat(500_000), 'assistant'), steps: [{ preview: 'y'.repeat(600_000) }] }, turn('最近')]
    await later(1000)
    let sent = api.saveConversation.mock.lastCall![0].turns as Turn[]
    expect(sent).toHaveLength(3)
    expect(sent[1].steps![0].preview).toBeUndefined()
    chat.turns.value = [turn('x'.repeat(500_000)), turn('y'.repeat(500_000)), turn('最近')]
    await later(1000)
    sent = api.saveConversation.mock.lastCall![0].turns as Turn[]
    expect(sent).toHaveLength(2)
    expect(sent.at(-1)!.content).toBe('最近')
  })
})

describe('打开和切换', () => {
  it('刷新页面后还是原来的对话', async () => {
    const first = open()
    first.chat.turns.value.push(turn('你好'))
    await later(1000)
    first.unmount()
    const again = open()
    expect(texts(again.chat.turns.value)).toEqual(['你好'])
    expect(again.chat.currentId()).toBe(first.chat.currentId())
  })

  it('换了账号登录：看不到上一个人的对话', async () => {
    const first = open('admin')
    first.chat.turns.value.push(turn('机密'))
    await later(1000)
    first.unmount()
    const other = open('ops')
    expect(other.chat.turns.value).toEqual([])
    expect(other.chat.currentId()).not.toBe(first.chat.currentId())
  })

  it('别处接着聊过：打开时换成新的；对话已被删：保留内容，换个编号另存', async () => {
    const { chat } = open()
    chat.turns.value.push(turn('你好'))
    await later(1000)
    const id = chat.currentId()
    api.conversation.mockResolvedValueOnce({ id, title: '你好', rev: 5, turns: [turn('你好'), turn('在手机上接着问')] })
    await chat.sync()
    expect(texts(chat.turns.value)).toEqual(['你好', '在手机上接着问'])
    api.conversation.mockResolvedValueOnce(null)
    await chat.sync()
    expect(chat.currentId()).not.toBe(id)
    expect(chat.turns.value).toHaveLength(2)
  })

  it('没存上时要离开：先问一声，选留下就不动', async () => {
    api.saveConversation.mockRejectedValue(new Error('断网'))
    const { chat } = open()
    chat.turns.value.push(turn('还没存'))
    await flushPromises()
    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel')
    await chat.startNew()
    expect(texts(chat.turns.value)).toEqual(['还没存'])
    vi.mocked(ElMessageBox.confirm).mockResolvedValueOnce('confirm' as never)
    await chat.startNew()
    expect(chat.turns.value).toEqual([])
  })

  it('打开历史对话；已经不在了就报错，当前的不动', async () => {
    const { chat } = open()
    api.conversation.mockResolvedValueOnce({ id: 'old', title: '以前的', rev: 3, turns: [turn('以前的')] })
    await chat.open('old')
    expect(chat.currentId()).toBe('old')
    await later(5000)
    expect(api.saveConversation).not.toHaveBeenCalled() // 只是打开，不算改动
    api.conversation.mockResolvedValueOnce(null)
    await expect(chat.open('gone')).rejects.toThrow('已经不在了')
    expect(chat.currentId()).toBe('old')
  })

  it('删掉当前对话后从空的开始', async () => {
    const { chat } = open()
    chat.turns.value.push(turn('你好'))
    await later(1000)
    const id = chat.currentId()
    await chat.remove(id)
    expect(api.deleteConversation).toHaveBeenCalledWith(id)
    expect(chat.turns.value).toEqual([])
    expect(chat.currentId()).not.toBe(id)
  })
})
