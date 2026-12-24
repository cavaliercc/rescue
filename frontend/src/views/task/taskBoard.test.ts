import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { TaskStatus } from '@/types/task'
import { backend, button, click, HttpFailure, open, Refused, screen, toasts, type, wait } from '@/test/page'
import DashboardView from '@/views/dashboard/DashboardView.vue'
import MultiTaskDashboard from './MultiTaskDashboard.vue'

vi.unmock('element-plus')

const ALL = 'GET /api/task/status/all'
const task = (n: number, more: Partial<TaskStatus> = {}) => ({
  taskId: `T${n}`, caseId: `C${n}`, state: 'running', reportedCount: 3, totalPoints: 9, progress: 30, remainingTime: 60,
  currentPosition: { lon: '1', lat: '2' }, lastReportTime: '', lastReportSuccess: true, ...more,
}) as TaskStatus
const cards = () => [...document.querySelectorAll('.board-grid > *')].map((c) => c.textContent!.match(/C\d/)?.[0])
const card = (id: string) => [...document.querySelectorAll('.board-grid > *')].find((c) => c.textContent!.includes(id))!
const pill = (text: string) => [...document.querySelectorAll('.board-pill')].find((p) => p.textContent!.includes(text))!

describe('任务监控大盘', () => {
  beforeEach(() => {
    backend.on(ALL, [
      task(1, { state: 'completed', progress: 100 }), task(2), task(3, { lastReportSuccess: false }), task(4, { state: 'paused' }),
    ])
  })

  it('出问题的排最前；按状态、按单号都能筛', async () => {
    await open(MultiTaskDashboard)
    expect(cards()).toEqual(['C3', 'C2', 'C4', 'C1'])
    await click(pill('已暂停'))
    expect(cards()).toEqual(['C4'])
    await click(pill('全部'))
    await type('筛选订单号 / 任务号', 'c2')
    expect(cards()).toEqual(['C2'])
  })

  it('每 5 秒自己刷新；离开页面就停', async () => {
    const page = await open(MultiTaskDashboard)
    await wait(5000)
    expect(backend.sent(ALL)).toHaveLength(2)
    page.unmount()
    await wait(20_000)
    expect(backend.sent(ALL)).toHaveLength(2)
  })

  it('暂停 / 停止的是点的那一个，完了马上刷新', async () => {
    backend.on('POST /api/task/pause', null)
    backend.on('POST /api/task/stop', null)
    await open(MultiTaskDashboard)
    await click('暂停', card('C2'))
    expect(backend.last('POST /api/task/pause').params).toEqual({ taskId: 'T2' })
    await click('停止', card('C4'))
    expect(backend.last('POST /api/task/stop').params).toEqual({ taskId: 'T4' })
    expect(backend.sent(ALL)).toHaveLength(3)
  })

  it('后端断了：上次的列表还在，提示只有一条，不会每 5 秒摞一条', async () => {
    await open(MultiTaskDashboard)
    backend.on(ALL, new HttpFailure(502))
    for (let i = 0; i < 4; i++) {
      await wait(5000)
      expect(toasts()).toHaveLength(1)
    }
    expect(cards()).toHaveLength(4)
  })

  it('暂停没成功：原因只弹一次', async () => {
    backend.on('POST /api/task/pause', new Refused('任务已经结束'))
    await open(MultiTaskDashboard)
    await click('暂停', card('C2'))
    expect(toasts()).toEqual(['任务已经结束'])
  })
})

describe('仪表盘', () => {
  beforeEach(() => {
    backend.on(ALL, [task(1), task(2, { state: 'stopped' })])
    backend.on('GET /api/report/records', { total: 2, list: [] })
    backend.on('POST /api/external/vehicle/expire/count', { detail: { annualInspectExpireCount: 1, insuranceExpireCount: 2, notUpdatedCount: 3 } })
    backend.on('GET /api/external/vehicle/wait-approve-count', { count: 4 })
    backend.on('GET /api/external/auth/manual-token', { operator: { set: false } })
    backend.on('GET /api/external/ping', { status: 'reachable', elapsedMs: 88 })
  })

  it('把要处理的事总结出来', async () => {
    await open(DashboardView)
    expect(screen()).toContain('检测到 2 项待关注状态')
    expect(screen()).toContain('1 个模拟任务存在异常/卡滞；2 条报备待客服介入。')
    expect(screen()).toContain('连通 88ms')
  })

  it('平台连不上、有的数字读不出来：照样打开，别的数字都在', async () => {
    backend.on('GET /api/external/ping', new Refused('超时'))
    backend.on('POST /api/external/vehicle/expire/count', new Refused('平台没响应'))
    await open(DashboardView)
    expect(screen()).toContain('外部 SOS 平台网络不可达')
    expect(screen()).toContain('2 条报备待客服介入')
    expect(button('刷新全景')!.disabled).toBe(false)
  })
})
