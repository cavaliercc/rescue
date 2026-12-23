import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import { reportRunApi, type ReportRun, type RunSource } from '@/api/reportRun'
import { withSetup } from '@/test/withSetup'
import { useReportRuns } from './useReportRuns'

vi.mock('@/api/reportRun', async (original) => ({
  ...(await original<typeof import('@/api/reportRun')>()),
  reportRunApi: { list: vi.fn(), view: vi.fn() },
}))
const api = vi.mocked(reportRunApi)

const source = (seq: number, state: RunSource['state'] = 'pending') => ({ seq, state, details: [] }) as unknown as RunSource
const run = (id: string, rev: number, more: Partial<ReportRun> = {}) => ({ id, rev, total: 2, created: 0, ...more }) as ReportRun
const running = { type: 'run', state: 'running', total: 2, done: 0 } as const
const finished = { type: 'run', state: 'finished', total: 2, done: 2 } as const
const later = (ms: number) => vi.advanceTimersByTimeAsync(ms)

async function openPage(kind: 'cases' | 'add', list: ReportRun[]) {
  api.list.mockResolvedValueOnce(list)
  const onFinished = vi.fn()
  const page = withSetup(() => useReportRuns(kind, onFinished))
  await flushPromises()
  return { ...page, page: page.result, onFinished }
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.resetAllMocks()
})

it('打开时看正在跑的那次；报备用例批量再取它的来源', async () => {
  api.view.mockResolvedValue(run('r1', 5, { job: running, sources: [source(1), source(2)] }))
  const { page } = await openPage('cases', [run('r2', 9, { job: finished }), run('r1', 5, { job: running })])
  expect(page.runs.value.map((r) => r.id)).toEqual(['r2', 'r1']) // 最新的在前
  expect(page.currentId.value).toBe('r1')
  expect(api.view).toHaveBeenCalledWith('r1', undefined)
  expect(page.current.value?.sources).toHaveLength(2)
})

it('在跑时每 2 秒查一次，只更新变过的来源，行对象不换；跑完通知一次就不再查', async () => {
  const { page, onFinished } = await openPage('add', [run('r1', 1, { job: running, sources: [source(1), source(2)] })])
  const [one, two] = page.current.value!.sources!
  api.view.mockResolvedValueOnce(run('r1', 2, { job: running, sources: [source(2, 'ok')] }))
  await later(2000)
  expect(api.view).toHaveBeenLastCalledWith('r1', 1)
  expect(page.current.value!.sources).toHaveLength(2)
  expect(page.current.value!.sources![0]).toBe(one)
  expect(two.state).toBe('ok')

  api.view.mockResolvedValueOnce(run('r1', 3, { job: finished, sources: [source(1, 'ok')] }))
  await later(2000)
  expect(api.view).toHaveBeenLastCalledWith('r1', 2)
  expect(onFinished).toHaveBeenCalledTimes(1)
  await later(60_000)
  expect(api.view).toHaveBeenCalledTimes(2)
})

it('晚到的旧结果不会把新的盖掉', async () => {
  const { page } = await openPage('add', [run('r1', 5, { job: running, sources: [source(1, 'ok')] })])
  api.view.mockResolvedValueOnce(run('r1', 3, { job: running, sources: [source(1, 'pending')] }))
  await later(2000)
  expect(page.current.value!.sources![0].state).toBe('ok')
  expect(page.current.value!.rev).toBe(5)
})

it('列表只给概要：手上来源的版本不变，下次仍从那个版本往后取', async () => {
  api.view.mockResolvedValue(run('r1', 4, { job: running, sources: [source(1)] }))
  const { page } = await openPage('cases', [run('r1', 4, { job: running })])
  api.list.mockResolvedValueOnce([run('r1', 8, { job: running })])
  await page.load()
  expect(api.view).toHaveBeenLastCalledWith('r1', 4)
})

it('服务器上删掉的（只留最近 10 次）本地也去掉', async () => {
  const { page } = await openPage('add', [run('r2', 1), run('r1', 1)])
  api.list.mockResolvedValueOnce([run('r3', 1), run('r2', 1)])
  await page.load()
  expect(page.runs.value.map((r) => r.id)).toEqual(['r3', 'r2'])
})

it('看以前的一次：没来源就取，取过的不再取', async () => {
  api.view.mockResolvedValue(run('r1', 1, { sources: [source(1)] }))
  const { page, onFinished } = await openPage('cases', [run('r2', 2), run('r1', 1, { job: finished })])
  await page.open('r1')
  await page.open('r2')
  const asked = api.view.mock.calls.length
  await page.open('r1')
  expect(page.current.value?.id).toBe('r1')
  expect(api.view).toHaveBeenCalledTimes(asked)
  expect(onFinished).not.toHaveBeenCalled() // 早就跑完的，不再提示一遍
})

it('命令失败回 undefined（原因已经弹过）；成功后开始轮询', async () => {
  const { page } = await openPage('add', [])
  expect(await page.command(() => Promise.reject(new Error('没有权限')))).toBeUndefined()
  const started = await page.command(async () => run('r1', 1, { job: running, sources: [source(1)] }))
  expect(started?.id).toBe('r1')
  api.view.mockResolvedValue(run('r1', 1, { job: running, sources: [] }))
  await later(2000)
  expect(api.view).toHaveBeenCalledTimes(1)
})

it('切走就不查，切回来重新加载；断网后下一拍再试', async () => {
  const { leave, back } = await openPage('add', [run('r1', 1, { job: running, sources: [source(1)] })])
  api.view.mockRejectedValueOnce(new Error('断网')).mockResolvedValue(run('r1', 1, { job: running, sources: [] }))
  await later(4000)
  expect(api.view).toHaveBeenCalledTimes(2)
  await leave()
  await later(20_000)
  expect(api.view).toHaveBeenCalledTimes(2)
  api.list.mockResolvedValue([run('r1', 1, { job: running })])
  await back()
  expect(api.list).toHaveBeenCalledTimes(2)
})

describe('加载失败', () => {
  it('写明原因，下次切回来再试', async () => {
    api.list.mockRejectedValueOnce(new Error('后端重启中'))
    const { result: page, leave, back } = withSetup(() => useReportRuns('add', vi.fn()))
    await flushPromises()
    expect(page.error.value).toBe('后端重启中')
    expect(page.loaded.value).toBe(false)
    api.list.mockResolvedValueOnce([run('r1', 1)])
    await leave()
    await back()
    await flushPromises()
    expect(page.loaded.value).toBe(true)
    expect(page.error.value).toBe('')
  })
})
