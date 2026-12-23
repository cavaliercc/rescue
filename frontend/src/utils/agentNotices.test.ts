import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { ElNotification } from 'element-plus'
import type { Router } from 'vue-router'
import { agentApi, AgentAuthError, type AgentNotice } from '@/api/agent'
import { NOTICE_EVENT, startAgentNotices, stopAgentNotices } from './agentNotices'

vi.mock('@/api/agent', () => ({ agentApi: { notices: vi.fn() }, AgentAuthError: class extends Error {} }))

const notice = (id: string, title: string, status: AgentNotice['status'] = 'done') => ({ id, title, status, text: '结果', tool: 't', at: 1 }) as AgentNotice
const router = { currentRoute: { value: { path: '/dashboard' } }, push: vi.fn() } as unknown as Router
const at = (path: string) => { (router.currentRoute.value as { path: string }).path = path }
const later = (ms: number) => vi.advanceTimersByTimeAsync(ms)
const shown = () => vi.mocked(ElNotification).mock.calls.map(([o]) => o as { title: string; message: string; duration: number; onClick: () => void })
const answer = (now: number, ...items: AgentNotice[]) => vi.mocked(agentApi.notices).mockResolvedValueOnce({ now, items })

beforeEach(() => {
  vi.useFakeTimers()
  vi.mocked(agentApi.notices).mockReset().mockResolvedValue({ now: 0, items: [] })
  localStorage.setItem('token', 'jwt')
  at('/dashboard')
})
afterEach(stopAgentNotices)

it('每 30 秒从上次的位置往后拉；点一下去发起它的页面', async () => {
  answer(100)
  startAgentNotices(router)
  await later(0)
  expect(agentApi.notices).toHaveBeenLastCalledWith(undefined)
  answer(200, notice('n1', '多订单发起 3 单'))
  await later(30_000)
  expect(agentApi.notices).toHaveBeenLastCalledWith(100)
  expect(shown()).toHaveLength(1)
  shown()[0].onClick()
  expect(router.push).toHaveBeenCalledWith('/order-multi')
})

it('同一条只弹一次，另一个标签页弹过的也不再弹', async () => {
  localStorage.setItem('agentNoticeSeen', JSON.stringify(['别处弹过']))
  answer(100, notice('n1', '甲'), notice('别处弹过', '乙'))
  answer(200, notice('n1', '甲'))
  startAgentNotices(router)
  await later(30_000)
  expect(shown().map((n) => n.message)).toEqual(['甲\n结果'])
})

it('正看着那个页面就不弹', async () => {
  at('/report-batch')
  answer(100, notice('n1', '报备用例批量 5 个来源'))
  startAgentNotices(router)
  await later(0)
  expect(ElNotification).not.toHaveBeenCalled()
})

it('AI助手发起的：另外告诉对话页；失败的一直留着，等人看', async () => {
  const heard = vi.fn()
  window.addEventListener(NOTICE_EVENT, (e) => heard((e as CustomEvent<AgentNotice>).detail.id))
  answer(100, notice('n1', '批量模拟', 'failed'))
  startAgentNotices(router)
  await later(0)
  expect(heard).toHaveBeenCalledWith('n1')
  expect(shown()[0]).toMatchObject({ title: '后台失败', duration: 0 })
})

it('没登录不拉；登录过期、断网都不打扰，下一轮再试', async () => {
  localStorage.clear()
  startAgentNotices(router)
  await later(0)
  expect(agentApi.notices).not.toHaveBeenCalled()
  localStorage.setItem('token', 'jwt')
  vi.mocked(agentApi.notices).mockRejectedValueOnce(new AgentAuthError()).mockRejectedValueOnce(new Error('断网'))
  answer(100, notice('n1', '甲'))
  await later(90_000)
  expect(shown()).toHaveLength(1)
})

it('重复启动只有一个在跑；停了就不再拉', async () => {
  startAgentNotices(router)
  startAgentNotices(router)
  await later(30_000)
  expect(agentApi.notices).toHaveBeenCalledTimes(2)
  stopAgentNotices()
  await later(90_000)
  expect(agentApi.notices).toHaveBeenCalledTimes(2)
})
