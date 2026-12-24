import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { OrderListView, OrderRow, PreEntry, SendJob } from '@/api/multiOrder'
import { answer, backend, button, click, dialogText, onPhone, open, Refused, row, screen, toasts, type, wait } from '@/test/page'
import { fetchDistrict, pickDestination, regeoPoint } from '@/utils/amap'
import MultiOrderView from './MultiOrderView.vue'
import MultiPreDispatchView from './MultiPreDispatchView.vue'

vi.unmock('element-plus')
vi.mock('@/utils/amap', async (original) => ({
  ...(await original<typeof import('@/utils/amap')>()), fetchDistrict: vi.fn(), regeoPoint: vi.fn(), pickDestination: vi.fn(),
}))

const LIST = '/api/multi-order/order'
const PRE = '/api/multi-order/predispatch'
const COND = { caseFromOrgId: 1069, rescueType: 1, rescueCategory: 3 }
const line = (n: number, more: Partial<OrderRow> = {}): OrderRow => ({
  key: `k${n}`, status: 'pending', caseId: '', message: '', cond: COND, vehNo: `苏A0000${n}`, userName: '张三', userPhone: '13800000000',
  rescueAddress: `甲地${n}`, rescueCountyCode: '320102', rescueLon: '118.78', rescueLat: '32.04',
  expdestAddress: '', expdestCountyCode: '', expdestLon: '', expdestLat: '', distanceKm: 0, ...more,
})
const built = (n: number, more = {}) => line(n, { status: 'ok', caseId: `C${n}`, ...more })
const view = (rows: OrderRow[] | undefined, more: Partial<OrderListView> = {}): OrderListView => ({ rev: 1, rows, job: null, sim: {}, ...more })
const job = (more: Partial<SendJob>): SendJob => ({ state: 'running', total: 2, done: 0, ok: 0, fail: 0, startedAt: '', ...more })
const check = (text: string) => click(row(text).querySelector('.el-checkbox__original')!)

describe('多订单发起', () => {
  beforeEach(() => {
    localStorage.setItem('multiOrderCond', JSON.stringify({
      cityPath: ['32', '3201'], cityNodes: [{ name: '江苏省', adcode: '32', center: { lon: '1', lat: '1' } }, { name: '南京市', adcode: '3201', center: { lon: '118.8', lat: '32' } }],
      count: 2, caseFromOrgId: 1069, rescueType: 1, rescueCategory: 3, withDest: false, platePrefix: '苏A',
    }))
    vi.mocked(fetchDistrict).mockResolvedValue({ name: '', adcode: '', children: [] } as never)
    vi.mocked(regeoPoint).mockResolvedValue({ address: '新地址', adcode: '320102' } as never)
    vi.mocked(pickDestination).mockReset()
    backend.on(`PUT ${LIST}`, { rev: 2, job: null, sim: {} })
    backend.on('GET /api/multi-order/techs', [
      { key: 'hu', name: '胡伟', app: true, orgId: 1057, own: true, busyWith: [], banned: false },
      { key: 'chen', name: '陈123456', app: true, orgId: 1057, own: true, busyWith: [], banned: true },
    ])
  })

  it('生成 → 自动存到服务器 → 确认后提交，提交的就是列表上的', async () => {
    backend.on(`GET ${LIST}`, view([]))
    backend.on(`POST ${LIST}/send`, view(undefined, { job: job({}) }))
    await open(MultiOrderView)
    await click('生成 2 单')
    await wait(500)
    expect(toasts().join()).toContain('已生成 2 单')
    expect(backend.last(`PUT ${LIST}`).data.rows).toHaveLength(2)

    await click('提交 2 单')
    expect(dialogText()).toContain('平台上的订单删不掉')
    expect(backend.sent(`POST ${LIST}/send`)).toHaveLength(0)
    await answer('提交 2 单')
    const { data } = backend.last(`POST ${LIST}/send`)
    expect(Object.keys(data.bodies)).toEqual(data.rows.map((r: OrderRow) => r.key))
    expect(Object.values(data.bodies)[0]).toMatchObject({ caseFromOrgId: 1069, rescueCategory: 3, rescueAddress: '新地址', userVehInfoFromFlag: 1 })
    expect(screen()).toContain('正在后台提交')
  })

  it('确认框点「再看看」：不提交', async () => {
    backend.on(`GET ${LIST}`, view([line(1)]))
    await open(MultiOrderView)
    await click('提交 1 单')
    await answer('再看看')
    expect(backend.sent(`POST ${LIST}/send`)).toHaveLength(0)
  })

  it('打开页面时后台正在提交：接着显示进度，做完给结果；期间不能改列表', async () => {
    let done = false
    backend.on(`GET ${LIST}`, () => (done
      ? view([built(1), line(2, { status: 'fail', message: '该城市尚未开通' })], { rev: 3, job: job({ state: 'finished', done: 2, ok: 1, fail: 1 }) })
      : view([line(1, { status: 'sending' }), line(2)], { job: job({ done: 0 }) })))
    await open(MultiOrderView)
    expect(screen()).toContain('正在后台提交 0 / 2')
    expect(button('停止提交')).toBeTruthy()
    expect(button('删除', row('苏A00002'))!.disabled).toBe(true)
    done = true
    await wait(2100)
    expect(toasts()).toContain('提交完成：建成 1 单，失败 1 单')
    expect(row('C1').textContent).toContain('已建成')
    expect(row('苏A00002').textContent).toContain('该城市尚未开通')
    expect(button('提交 1 单')!.disabled).toBe(false)
  })

  it('批量模拟：没勾就是全部能跑的，勾了只跑勾的；被禁的技师不派', async () => {
    backend.on(`GET ${LIST}`, view([built(1), built(2), built(3, { rescueLon: '' }), built(4)], { sim: { C4: { caseId: 'C4', tech: '胡伟', bound: false, state: 'done' } } }))
    backend.on(`POST ${LIST}/simulate`, view(undefined, {
      simBatch: { batchId: 'B1', state: 'running', createdAt: '', counts: { waiting: 1 } },
    }))
    await open(MultiOrderView)
    expect(button('模拟全部 2 单')).toBeTruthy() // 没坐标的、跑完的不算
    await check('C2')
    await click('模拟选中 1 单')
    await wait(300)
    await click('开始模拟 1 单')
    expect(backend.last(`POST ${LIST}/simulate`).data).toMatchObject({ caseIds: ['C2'], techs: ['hu'], autoTechnicianFlow: true, uploadPhotos: true })
    expect(screen()).toContain('正在后台模拟')
    expect(button(/^模拟/)!.disabled).toBe(true)
  })

  it('移走已建成的要先确认，并说明平台上的单还在；没提交的直接删', async () => {
    backend.on(`GET ${LIST}`, view([built(1), line(2)]))
    await open(MultiOrderView)
    await click('删除', row('苏A00002'))
    expect(dialogText()).toBe('')
    await click('移走', row('C1'))
    expect(dialogText()).toContain('平台上的订单和正在跑的模拟不受影响')
    await answer('取消')
    await wait(900)
    expect(backend.last(`PUT ${LIST}`).data.rows.map((r: OrderRow) => r.key)).toEqual(['k1'])
  })

  it('加已有订单：重复的跳过，没查到的留在输入框里', async () => {
    backend.on(`GET ${LIST}`, view([built(1)]))
    backend.on('GET /api/external/order/C5', { caseId: 'C5', vehNo: '苏B55555', caseStatusName: '已派单', rescueLon: '1', rescueLat: '2', rescueType: 1, rescueCategory: 3 })
    backend.on('GET /api/external/order/C6', new Refused('查不到'))
    await open(MultiOrderView)
    await type('加已有订单：填订单号，多个用逗号分隔', 'C1，C5 C6')
    await click('添加')
    expect(row('苏B55555').textContent).toContain('已有订单')
    expect(toasts()).toContain('添加了 1 单，1 单已经在列表里，1 单没查到：C6')
    expect(document.querySelector<HTMLInputElement>('.mo-import input')!.value).toBe('C6')
  })

  it('列表没读出来：说明原因，不能生成（免得盖掉服务器上的），重试后恢复', async () => {
    backend.on(`GET ${LIST}`, new Refused('数据库没起来'))
    await open(MultiOrderView)
    expect(screen()).toContain('数据库没起来')
    expect(button('生成 2 单')!.disabled).toBe(true)
    backend.on(`GET ${LIST}`, view([built(1)]))
    await click('重试')
    expect(row('C1')).toBeTruthy()
  })

  it('手机上：每单一张卡片，也能勾选', async () => {
    onPhone()
    backend.on(`GET ${LIST}`, view([built(1), built(2)]))
    await open(MultiOrderView)
    const cards = [...document.querySelectorAll<HTMLElement>('.mo-item')]
    expect(cards).toHaveLength(2)
    await click(cards[1].querySelector('.el-checkbox__original')!)
    expect(button('模拟选中 1 单')).toBeTruthy()
  })
})

describe('多任务预派单', () => {
  const entry = (caseId: string, orgId: number, more: Partial<PreEntry> = {}): PreEntry => ({
    caseId, orgId, orgName: `公司${orgId}`, deadline: '', hasAccount: true, jisId: '', jisName: '', vehNo: '', state: 'todo', message: '', ...more,
  })
  beforeEach(() => {
    backend.on(`GET ${PRE}`, view([built(1), built(2)]))
    backend.on(`POST ${PRE}/accept/plan`, {
      accounts: [{ loginName: 'a', ok: true }, { loginName: 'bad', ok: false }],
      arriveOptions: [{ key: '30', label: '30 分钟' }],
      entries: [entry('C1', 7), entry('C2', 7), entry('C1', 8), entry('C2', 9, { hasAccount: false })],
      vehicles: { 7: [{ vehId: 71, vehNo: '车71', jisId: 'j1', jisName: '甲' }, { vehId: 72, vehNo: '车72', jisId: 'j2', jisName: '乙' }] },
      notes: [],
    })
  })

  it('打开就按公司轮流分好；没有在线技师的、没账号的不会报出去', async () => {
    backend.on(`POST ${PRE}/accept`, view(undefined, { accept: job({ total: 2 }) }))
    await open(MultiPreDispatchView)
    await click('预派单全部 2 单')
    await wait(300)
    expect(backend.last(`POST ${PRE}/accept/plan`).data).toEqual({ caseIds: ['C1', 'C2'] })
    expect(screen()).toContain('调度账号 bad 登录失败')
    expect(screen()).toContain('还有 1 条没选技师或预计到达')
    await click('接单 2 条')
    const { entries } = backend.last(`POST ${PRE}/accept`).data
    expect(entries.map((e: PreEntry) => [e.caseId, e.orgId, e.vehId, e.jisId, e.minutes])).toEqual([['C1', 7, 71, 'j1', 30], ['C2', 7, 72, 'j2', 30]])
    expect(screen()).toContain('正在后台接单')
  })

  it('名单没读出来：写明原因，不能接单', async () => {
    backend.on(`POST ${PRE}/accept/plan`, new Refused('平台没响应'))
    await open(MultiPreDispatchView)
    await click('预派单全部 2 单')
    await wait(300)
    expect(screen()).toContain('没读出来：平台没响应')
    expect(button('接单 0 条')!.disabled).toBe(true)
  })
})
