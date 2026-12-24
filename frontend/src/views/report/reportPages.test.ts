import ExcelJS from 'exceljs'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { ReportRun, RunDetail, RunSource } from '@/api/reportRun'
import { answer, backend, button, choose, click, dialogText, hold, open, Refused, row, screen, toasts, type, wait } from '@/test/page'
import { DETAIL_SHEET, SUMMARY_SHEET } from '@/utils/reportCaseSheet'
import ReportAddView from './ReportAddView.vue'
import ReportCaseBatchView from './ReportCaseBatchView.vue'
import ReportSceneView from './ReportSceneView.vue'
import ReportView from './ReportView.vue'

vi.unmock('element-plus')

const RUNS = '/api/report-runs'
const detail = (more: Partial<RunDetail> = {}): RunDetail => ({
  rowNo: 2, first: '费用', second: '拖车', scene: '超里程', inputType: '', state: 'pending', localResult: '', platformResult: '', ...more,
})
const source = (seq: number, more: Partial<RunSource> = {}): RunSource => ({
  seq, rowNo: seq + 2, orgId: 1000 + seq, orgName: `来源${seq}`, state: 'pending', caseId: '', createResult: '', cancelState: '', cancelResult: '', details: [detail()], ...more,
})
const run = (sources: RunSource[], more: Partial<ReportRun> = {}): ReportRun => ({
  id: 'R1', fileName: '用例.xlsx', createdAt: '2026-12-24 10:00:00', rescueOrgId: 1057, syncPlatform: true, rev: 1,
  total: sources.length, created: sources.filter((s) => s.caseId).length, sources, ...more,
})
const sent = detail({ state: 'ok', platformResult: '已提交' })

describe('报备用例批量', () => {
  /** 列表只回概要，来源要单独取 */
  const serve = (r: () => ReportRun) => {
    backend.on(`GET ${RUNS}`, () => [{ ...r(), sources: undefined }])
    backend.on(`GET ${RUNS}/R1`, r)
  }

  it('选一张表：按来源读出来传给后端，接着就能开始', { timeout: 20_000 }, async () => {
    backend.on(`GET ${RUNS}`, [])
    vi.useRealTimers() // 读写表格不归假时钟管
    const wb = new ExcelJS.Workbook()
    wb.addWorksheet(SUMMARY_SHEET).addRows([['来源编号', '来源简称'], [1069, '平安']])
    wb.addWorksheet(DETAIL_SHEET).addRows([['来源编号', '一级分类', '二级分类', '场景', '录入类型'], [1069, '费用', '拖车', '超里程', ''], [1069, '费用', '拖车', '等候', '']])
    const file = new File([await wb.xlsx.writeBuffer() as ArrayBuffer], '新表.xlsx')
    const saved = run([source(0, { details: [detail(), detail()] })])
    backend.on(`POST ${RUNS}/cases`, () => { serve(() => saved); return saved })
    backend.on(`POST ${RUNS}/R1/start`, { ...saved, rev: 2, job: { type: 'run', state: 'running', total: 1, done: 0 } })
    vi.useFakeTimers()
    await open(ReportCaseBatchView)

    vi.useRealTimers()
    const input = document.querySelector<HTMLInputElement>('input[type=file]')!
    Object.defineProperty(input, 'files', { value: [file] })
    input.dispatchEvent(new Event('change'))
    await vi.waitFor(() => expect(button('开始（1 个来源）')).toBeTruthy(), 15_000)
    vi.useFakeTimers()

    const { data } = backend.last(`POST ${RUNS}/cases`)
    expect(data.fileName).toBe('新表.xlsx')
    expect(data.sources[0]).toMatchObject({ orgId: 1069, orgName: '平安', details: [{ scene: '超里程' }, { scene: '等候' }] })
    await click('开始（1 个来源）')
    expect(backend.last(`POST ${RUNS}/R1/start`).data).toEqual({ rescueOrgId: 1057, syncPlatform: true, retryFailed: false })
  })

  it('打开时后台正在跑：显示进度；跑完给提示，统计也对', async () => {
    let r = run([source(0, { state: 'running', caseId: 'C1' }), source(1)], { job: { type: 'run', state: 'running', total: 2, done: 0 } })
    serve(() => r)
    await open(ReportCaseBatchView)
    expect(screen()).toContain('正在跑')
    expect(button(/^开始|^继续/)).toBeUndefined()
    r = run([source(0, { state: 'ok', caseId: 'C1', details: [sent] }), source(1, { state: 'fail', createResult: '尚未开通' })],
      { rev: 5, job: { type: 'run', state: 'finished', total: 2, done: 2 } })
    await wait(2100)
    expect(toasts()).toContain('跑完了，可以下载结果')
    expect(screen()).toContain('平台已提交 1')
    expect(screen()).toContain('建单失败 1')
    expect(button('重试建单失败的（1 个）')).toBeTruthy()
  })

  it('取消测试单：只算有单且没取消过的，先确认', async () => {
    serve(() => run([source(0, { state: 'ok', caseId: 'C1' }), source(1, { state: 'ok', caseId: 'C2', cancelState: 'ok' }), source(2, { state: 'fail' })],
      { job: { type: 'run', state: 'finished', total: 3, done: 3 } }))
    backend.on(`POST ${RUNS}/R1/cancel-orders`, new Refused('后端忙'))
    await open(ReportCaseBatchView)
    await click('取消这批测试单（1 单）')
    expect(dialogText()).toContain('这 1 张测试单取消掉，取消后不能恢复')
    await answer('先留着')
    expect(backend.sent(`POST ${RUNS}/R1/cancel-orders`)).toHaveLength(0)
    await click('取消这批测试单（1 单）')
    await answer('取消这 1 单')
    expect(backend.sent(`POST ${RUNS}/R1/cancel-orders`)).toHaveLength(1)
    expect(toasts()).toEqual(['后端忙'])
  })
})

describe('新增报备', () => {
  const CATS = 'GET /api/external/report-cfg/app/categories'
  const scenes = (...names: string[]) => ({ list: [{ categoryName: '费用', children: names.map((categoryName) => ({ categoryName })) }] })
  beforeEach(() => {
    backend.on(`GET ${RUNS}`, [])
    backend.on('GET /api/report/customers', [{ companyId: 1069, shortName: '平安' }, { companyId: 1002, shortName: '人保' }])
    backend.on(CATS, (s) => scenes(`${s.params.companyId}的场景`))
  })

  it('选来源、选场景，提交的就是选的', async () => {
    const started = run([source(0, { state: 'running' })], { job: { type: 'run', state: 'running', total: 1, done: 0 } })
    backend.on(`POST ${RUNS}/add`, () => { backend.on(`GET ${RUNS}`, [started]); return started })
    await open(ReportAddView)
    expect(button('新建订单并报备')!.disabled).toBe(true)
    await choose('订单来源', '平安（1069）')
    await choose('报备场景', /1069的场景/)
    await click('新建订单并报备')
    expect(backend.last(`POST ${RUNS}/add`).data).toEqual({
      orgId: 1069, orgName: '平安', rescueOrgId: 1057, count: 1, remark: '', picks: [{ first: '费用', scene: '1069的场景', typeDesc: '无客户分支' }],
    })
    expect(screen()).toContain('上一次还在跑')
  })

  it('连着换两个来源，先选的后回来：场景要是后选的那家的', async () => {
    const slow = hold()
    backend.on(CATS, (s) => (s.params.companyId === 1069 ? slow.promise : scenes('人保的场景')))
    await open(ReportAddView)
    await choose('订单来源', '平安（1069）')
    await choose('订单来源', '人保（1002）')
    slow.resolve(scenes('平安的场景1', '平安的场景2'))
    await wait(50)
    expect(screen()).toContain('共 1 个适用场景')
  })

  it('取消测试单：确认框写明单号', async () => {
    const done = run([source(0, { state: 'ok', caseId: 'C1', details: [sent] })], { job: { type: 'run', state: 'finished', total: 1, done: 1 } })
    backend.on(`GET ${RUNS}`, [done])
    backend.on(`POST ${RUNS}/R1/cancel-orders`, { ...done, rev: 2, job: { type: 'cancel', state: 'running', total: 1, done: 0 } })
    await open(ReportAddView)
    await click('取消测试单')
    expect(dialogText()).toContain('测试单 C1 取消掉')
    await answer('取消这一单')
    expect(screen()).toContain('取消中')
  })
})

describe('报备场景配置', () => {
  const CFG = '/api/external/report-cfg'
  const record = (id: number, more = {}) => ({ id, caseId: `C${id}`, status: 'cs_pending', scenePath: '费用', systemReply: '已记录', ...more })
  const cat = (id: string) => ({ categoryId: id, categoryName: `分类${id}`, parentCategoryId: '0', categoryLevel: 0 })
  const records = () => backend.sent('GET /api/report/records').filter((s) => s.params.limit > 1)
  const openTab = (text: string) => click([...document.querySelectorAll('.el-tabs__item')].find((t) => t.textContent!.trim() === text)!)

  beforeEach(() => {
    backend.on(`GET ${CFG}/category/tree`, { list: [cat('1'), cat('2')] })
    backend.on(`GET ${CFG}/scene/tree`, (s) => ({ list: [{ categoryId: `s${s.params.categoryId}`, categoryName: `场景${s.params.categoryId}`, categoryLevel: 1, parentCategoryId: s.params.categoryId, customerBranchList: [] }] }))
    backend.on(`POST ${CFG}/dict`, { list: [] })
    backend.on('GET /api/report/customers', [])
    backend.on('GET /api/report/config', { categories: [{ id: 1, name: '一级', parentId: null }, { id: 2, name: '二级', parentId: 1 }], scenes: [{ id: 5, categoryId: 2, name: '等不及', sourceMode: 'all', inputType: 'none', enabled: true }] })
    backend.on('GET /api/report/records', { total: 60, list: [record(1)] })
  })

  it('平台配置：打开就看第一个分类的场景；删除分类先确认', async () => {
    backend.on(`POST ${CFG}/category/delete`, null)
    await open(ReportSceneView)
    expect(screen()).toContain('场景1')
    await click('删除')
    expect(dialogText()).toContain('确定删除平台上的分类「分类1」')
    await answer('取消')
    expect(backend.all.filter((s) => s.url.includes('delete'))).toHaveLength(0)
  })

  it('换个分类但它的场景没读出来：不留着上一个分类的', async () => {
    backend.on(`GET ${CFG}/scene/tree`, (s) => (s.params.categoryId === '2' ? new Refused('平台没响应') : { list: [{ categoryId: 's1', categoryName: '场景1', categoryLevel: 1, parentCategoryId: '1', customerBranchList: [] }] }))
    await open(ReportSceneView)
    await click([...document.querySelectorAll('.el-tree-node__content')].find((n) => n.textContent!.includes('分类2'))!)
    expect(screen()).not.toContain('场景1')
  })

  it('平台读不出来：本地场景和模拟记录照样能用', async () => {
    backend.on(`GET ${CFG}/category/tree`, new Refused('平台没响应'))
    await open(ReportSceneView)
    expect(toasts()).toContain('平台没响应')
    await openTab('模拟记录')
    expect(row('C1')).toBeTruthy()
  })

  it('本地配置读不出来：模拟记录照样列出来', async () => {
    backend.on('GET /api/report/config', new Refused('读不了配置'))
    await open(ReportSceneView)
    await openTab('模拟记录')
    expect(row('C1')).toBeTruthy()
  })

  it('模拟记录翻到后面再按订单号查：从第一页开始', async () => {
    await open(ReportSceneView)
    await openTab('模拟记录')
    await click(document.querySelector('.rs-pager .btn-next')!)
    expect(records().at(-1)!.params.page).toBe(2)
    await type('订单号', 'C1')
    await click('查询')
    expect(records().at(-1)!.params).toMatchObject({ page: 1, caseId: 'C1' })
  })

  it('标记客服处理：处理的是这一条，完了刷新', async () => {
    backend.on('POST /api/report/records/:id/handle', record(1))
    await open(ReportSceneView)
    await openTab('模拟记录')
    const before = records().length
    await click('客服处理', row('C1'))
    expect(backend.sent('POST /api/report/records/1/handle')).toHaveLength(1)
    expect(records().length).toBe(before + 1)
  })
})

describe('报备话术', () => {
  it('查到订单后，两份模板里的占位换成真的；没有数据的占位留着', async () => {
    backend.on('GET /api/external/order/C1', { caseId: 'C1', workId: 'W1', vehNo: '苏A1', rescueCategoryName: '搭电' })
    localStorage.setItem('reportDraftConfig', JSON.stringify({ caseId: 'C1' }))
    await open(ReportView)
    await click('查询')
    const [picc, other] = [...document.querySelectorAll('textarea')].map((t) => t.value)
    expect(picc).toContain('工单号：W1 或 服务号：{SDAAServerNo}')
    expect(other).toContain('车牌号：苏A1\n服务项目：搭电\n报备内容：{remark}')
  })
})
