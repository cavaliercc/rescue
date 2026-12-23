import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ElMessage } from 'element-plus'
import { flushPromises } from '@vue/test-utils'
import { agentApi } from '@/api/agent'
import { multiOrderApi, type OrderListView, type OrderRow, type SendJob, type SimBatch } from '@/api/multiOrder'
import { withSetup } from '@/test/withSetup'
import { useMultiOrderList } from './useMultiOrderList'

vi.mock('@/api/multiOrder', () => ({ multiOrderApi: { view: vi.fn(), save: vi.fn(), send: vi.fn(), stop: vi.fn(), simulate: vi.fn() } }))
vi.mock('@/api/agent', () => ({ agentApi: { stopBatch: vi.fn() } }))

const api = vi.mocked(multiOrderApi)
const row = (key: string, more: Partial<OrderRow> = {}) => ({ key, status: 'pending', caseId: '', message: '', vehNo: '苏A' + key, ...more }) as OrderRow
const view = (rev: number, more: Partial<OrderListView> = {}): OrderListView => ({ rev, job: null, sim: {}, ...more })
const job = (state: SendJob['state']) => ({ state, total: 2, done: 1, ok: 1, fail: 0 }) as SendJob
const batch = (state: string) => ({ batchId: 'B1', state }) as SimBatch
/** 收到指令才回答的请求 */
function held<T>() {
  let answer!: (v: T) => void
  let fail!: (e: Error) => void
  const promise = new Promise<T>((ok, no) => { answer = ok; fail = no })
  return { promise, answer, fail }
}
const later = async (ms: number) => { await vi.advanceTimersByTimeAsync(ms) }
const callbacks = () => ({ sent: vi.fn(), accepted: vi.fn(), simulated: vi.fn() })

async function openPage(first: OrderListView = view(1, { rows: [row('a'), row('b')] })) {
  const on = callbacks()
  api.view.mockResolvedValueOnce(first)
  const page = withSetup(() => useMultiOrderList('order', on))
  await flushPromises()
  return { ...page, list: page.result, on }
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.resetAllMocks()
})

describe('存', () => {
  it('连着改几次，停 0.8 秒后合成一次存，带着手上的版本', async () => {
    const { list } = await openPage()
    api.save.mockResolvedValue(view(2))
    list.rows.value[0].vehNo = '苏A1'
    list.touch()
    await later(500)
    list.rows.value[0].vehNo = '苏A12'
    list.touch()
    expect(api.save).not.toHaveBeenCalled()
    await later(300)
    expect(api.save).toHaveBeenCalledTimes(1)
    expect(api.save).toHaveBeenCalledWith('order', 1, [expect.objectContaining({ vehNo: '苏A12' }), expect.anything()])
    // 下一次用存完后的新版本
    list.touch()
    await later(800)
    expect(api.save.mock.lastCall?.[1]).toBe(2)
  })

  it('别的页面改过：换成服务器上的，并说一声', async () => {
    const { list } = await openPage()
    api.save.mockResolvedValue(view(7, { conflict: true, rows: [row('c')] }))
    list.touch()
    await later(800)
    expect(list.rows.value.map((r) => r.key)).toEqual(['c'])
    expect(ElMessage.warning).toHaveBeenCalledWith('这份列表在别的页面改过，已换成最新的')
    // 版本也跟着换了，下次存得上
    api.save.mockResolvedValue(view(8))
    list.touch()
    await later(800)
    expect(api.save.mock.lastCall?.[1]).toBe(7)
  })

  it('没存上：写明原因，5 秒后自己再存', async () => {
    const { list } = await openPage()
    api.save.mockRejectedValueOnce(new Error('后端重启中')).mockResolvedValueOnce(view(2))
    list.touch()
    await later(800)
    expect(list.error.value).toBe('列表没存上：后端重启中')
    await later(5000)
    expect(api.save).toHaveBeenCalledTimes(2)
    expect(list.error.value).toBe('')
  })

  it('正在存的时候又改了：存完接着存新的', async () => {
    const { list } = await openPage()
    const first = held<OrderListView>()
    api.save.mockReturnValueOnce(first.promise).mockResolvedValueOnce(view(3))
    list.touch()
    await later(800)
    list.rows.value[1].vehNo = '苏A改'
    list.touch()
    await later(800)
    expect(api.save).toHaveBeenCalledTimes(1) // 前一次还没回来
    first.answer(view(2))
    await later(0)
    expect(api.save).toHaveBeenCalledTimes(2)
    expect(api.save.mock.lastCall?.[1]).toBe(2)
    expect(api.save.mock.lastCall?.[2][1].vehNo).toBe('苏A改')
  })

  it('离开页面前把没存的存掉', async () => {
    const { list, leave } = await openPage()
    api.save.mockResolvedValue(view(2))
    list.touch()
    await leave()
    expect(api.save).toHaveBeenCalledTimes(1)
  })

  it('还没加载成功时不存，免得拿空列表盖掉服务器上的', async () => {
    api.view.mockRejectedValue(new Error('连不上'))
    const { result: list } = withSetup(() => useMultiOrderList('order', callbacks()))
    await flushPromises()
    list.touch()
    await later(10_000)
    expect(api.save).not.toHaveBeenCalled()
    expect(list.error.value).toBe('连不上')
  })
})

describe('发单', () => {
  it('先存好再发，发的是最新版本', async () => {
    const { list } = await openPage()
    api.save.mockResolvedValue(view(2))
    api.send.mockResolvedValue(view(3, { job: job('running') }))
    list.touch()
    expect(await list.send({ a: {} as never }, 800)).toBe(true)
    expect(api.save).toHaveBeenCalledTimes(1)
    expect(api.send).toHaveBeenCalledWith('order', expect.objectContaining({ rev: 2, intervalMs: 800 }))
    expect(list.sending.value).toBe(true)
  })

  it('列表在别处改过：不发，换成最新的让人核对', async () => {
    const { list } = await openPage()
    api.send.mockResolvedValue(view(9, { conflict: true, rows: [row('z')] }))
    expect(await list.send({}, 800)).toBe(false)
    expect(list.sending.value).toBe(false)
    expect(list.rows.value.map((r) => r.key)).toEqual(['z'])
    expect(ElMessage.warning).toHaveBeenCalledWith(expect.stringContaining('核对后再提交'))
  })

  it('发单时每 2 秒查一次，发完通知一次并停止查', async () => {
    const { list, on } = await openPage(view(1, { rows: [row('a')], job: job('running') }))
    api.view.mockResolvedValueOnce(view(2, { rows: [row('a', { status: 'ok', caseId: '26' })], job: job('running') }))
      .mockResolvedValue(view(3, { job: job('finished') }))
    await later(2000)
    expect(list.rows.value[0]).toMatchObject({ status: 'ok', caseId: '26' })
    expect(on.sent).not.toHaveBeenCalled()
    await later(2000)
    expect(on.sent).toHaveBeenCalledTimes(1)
    const asked = api.view.mock.calls.length
    await later(60_000)
    expect(api.view).toHaveBeenCalledTimes(asked)
  })

  it('查进度的途中点了停止：查到的旧结果作废', async () => {
    const { list, on } = await openPage(view(1, { rows: [row('a')], job: job('running') }))
    const slow = held<OrderListView>()
    api.view.mockReturnValueOnce(slow.promise)
    await later(2000)
    api.stop.mockResolvedValue(view(2, { job: job('finished') }))
    await list.stopSending()
    slow.answer(view(1, { job: job('running') }))
    await later(0)
    expect(list.sending.value).toBe(false)
    expect(on.sent).toHaveBeenCalledTimes(1)
  })

  it('查进度时有没存的改动：进度照收，行不换', async () => {
    const { list } = await openPage(view(1, { rows: [row('a')], job: job('running') }))
    api.save.mockReturnValue(new Promise(() => {})) // 一直没存上
    await later(1500)
    list.rows.value[0].vehNo = '刚改的'
    list.touch(10_000)
    api.view.mockResolvedValueOnce(view(5, { rows: [row('a', { vehNo: '服务器上的' })], job: { ...job('running'), done: 2 } }))
    await later(600)
    expect(list.job.value?.done).toBe(2)
    expect(list.rows.value[0].vehNo).toBe('刚改的')
  })

  it('沿用原来的行对象，表格不会整个重画', async () => {
    const { list } = await openPage(view(1, { rows: [row('a'), row('b')], job: job('running') }))
    const [a, b] = list.rows.value
    api.view.mockResolvedValueOnce(view(2, { rows: [row('b', { status: 'ok' }), row('a')], job: job('running') }))
    await later(2000)
    expect(list.rows.value[0]).toBe(b)
    expect(list.rows.value[1]).toBe(a)
    expect(b.status).toBe('ok')
  })
})

describe('模拟和轮询', () => {
  it('批量模拟每 5 秒查一次，跑完通知；停止走批次接口', async () => {
    const { list, on } = await openPage(view(1, { simBatch: batch('running') }))
    expect(list.simulating.value).toBe(true)
    api.view.mockResolvedValue(view(1, { simBatch: batch('finished') }))
    await later(4000)
    expect(on.simulated).not.toHaveBeenCalled()
    await list.stopSimulating()
    expect(agentApi.stopBatch).toHaveBeenCalledWith('B1')
    expect(on.simulated).toHaveBeenCalledTimes(1)
  })

  it('没有在跑的就不查；切走后不查，切回来马上查一次', async () => {
    const { leave, back } = await openPage(view(1, { job: job('running') }))
    api.view.mockResolvedValue(view(1, { job: job('running') }))
    await leave()
    const asked = api.view.mock.calls.length
    await later(20_000)
    expect(api.view).toHaveBeenCalledTimes(asked)
    await back()
    expect(api.view).toHaveBeenCalledTimes(asked + 1)
  })

  it('网络抖一下，下一拍接着查', async () => {
    const { list } = await openPage(view(1, { job: job('running') }))
    api.view.mockRejectedValueOnce(new Error('断网')).mockResolvedValueOnce(view(2, { job: { ...job('running'), done: 2 } }))
    await later(2000)
    expect(list.sending.value).toBe(true)
    await later(2000)
    expect(list.job.value?.done).toBe(2)
  })
})
