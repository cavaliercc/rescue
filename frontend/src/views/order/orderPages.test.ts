import { beforeEach, describe, expect, it, vi } from 'vitest'
import { backend, button, click, field, hold, HttpFailure, onPhone, open, Refused, row, screen, toasts, type, wait } from '@/test/page'
import { geocodeAddress } from '@/utils/amap'
import ClaimOrderView from './ClaimOrderView.vue'
import CustomerOrderQueryView from './CustomerOrderQueryView.vue'
import OrderQueryView from './OrderQueryView.vue'
import OrderView from './OrderView.vue'
import SupplierAccountView from './SupplierAccountView.vue'

vi.unmock('element-plus')
vi.mock('@/utils/amap', async (original) => ({ ...(await original<typeof import('@/utils/amap')>()), geocodeAddress: vi.fn() }))

const chip = (text: string) => [...document.querySelectorAll<HTMLElement>('.oq-chip')].find((c) => c.textContent!.trim().startsWith(text))!

describe('订单查询', () => {
  const QUERY = 'POST /api/external/order/query'
  const order = (n: number, more = {}) => ({
    caseId: `C${n}`, caseStatus: 22, caseStatusName: '供应商已调度', vehNo: `苏A${n}`, rescueProvinceName: '江苏省', caseFromOrgId: 1069, rescueCategory: 3, ...more,
  })
  /** 查列表的（不是数各状态有几单的） */
  const lists = () => backend.sent(QUERY).filter((s) => s.data.maxSize > 1)

  beforeEach(() => {
    vi.setSystemTime('2026-12-24T18:00:00Z') // 北京时间已经是 25 号
    backend.on(QUERY, { list: [order(1)], totalNum: 45 })
  })

  it('默认查北京时间的今天；结果、总数、各状态的单数都显示出来', async () => {
    await open(OrderQueryView)
    expect(lists()).toHaveLength(0)
    await click('查询')
    expect(lists()[0].data).toEqual({
      beginDate: '2026-12-25', endDate: '2026-12-25', startRow: 0, maxSize: 20, rescueProvinceCode: '', rescueCityCode: '', rescueCountyCode: '',
    })
    expect(row('C1').textContent).toContain('供应商已调度')
    expect(screen()).toContain('共 45 条')
    expect(chip('已完成').textContent).toContain('45')
  })

  it('点状态：只查这一段；翻页接着用同一个状态', async () => {
    await open(OrderQueryView)
    await click('查询')
    await click(chip('未结束'))
    expect(lists().at(-1)!.data).toMatchObject({ beginCaseStatus: 0, endCaseStatus: 25, startRow: 0 })
    await click(document.querySelector('.btn-next')!)
    expect(lists().at(-1)!.data).toMatchObject({ beginCaseStatus: 0, endCaseStatus: 25, startRow: 20 })
  })

  it('连着点两个状态，先点的后回来：显示后点的', async () => {
    await open(OrderQueryView)
    await click('查询')
    const slow = hold()
    backend.on(QUERY, (s) => (s.data.beginCaseStatus === 36 && s.data.maxSize > 1 ? slow.promise : { list: [order(40)], totalNum: 1 }))
    await click(chip('已完成'))
    await click(chip('已取消'))
    slow.resolve({ list: [order(36)], totalNum: 1 })
    await wait(50)
    expect(row('C40')).toBeTruthy()
    expect(screen()).not.toContain('C36')
  })

  it('没查成：清掉上一次的结果，写明原因', async () => {
    await open(OrderQueryView)
    await click('查询')
    backend.on(QUERY, new Refused('平台维护中'))
    await click('查询')
    expect(screen()).toContain('没查成：平台维护中')
    expect(screen()).not.toContain('苏A1')
    expect(toasts()).toEqual([])
  })

  it('附件上传：按订单的来源机构和救援项目查照片模板；缺了就说明，不去查', async () => {
    backend.on('GET /api/external/order/sample-image', [{ pictureLabel: '到场照片', requiredFlag: 1 }])
    backend.on(QUERY, { list: [order(1), order(2, { caseFromOrgId: null })], totalNum: 2 })
    await open(OrderQueryView)
    await click('查询')
    await click('附件上传', row('C1'))
    expect(backend.last('GET /api/external/order/sample-image').params).toMatchObject({ companyId: 1069, rescueCategory: 3 })
    expect(screen()).toContain('到场照片')
    await click('附件上传', row('C2'))
    expect(toasts().join()).toContain('没有来源机构或救援项目')
    expect(backend.sent('GET /api/external/order/sample-image')).toHaveLength(1)
  })

  it('手机上：结果是卡片，查完收起条件，点「修改条件」再展开', async () => {
    onPhone()
    await open(OrderQueryView)
    await click('查询')
    expect(document.querySelector('.oq-item')!.textContent).toContain('苏A1')
    expect(button('查询')).toBeUndefined()
    expect(screen()).toContain('2026-12-25 修改条件')
    await click('修改条件')
    expect(button('查询')).toBeTruthy()
  })
})

describe('订单发起', () => {
  const CREATE = 'POST /api/external/order/create'
  const HISTORY = {
    vehNo: '苏A12345', userName: '张三', userPhone: '13800000000', rescueCountyCode: '320102', rescueAddress: '甲地', rescueLon: '118.78', rescueLat: '32.04', caseFromOrgId: 1069,
  }
  const ADDRESS = '输入地址或经纬度（118.79,32.04）后点搜索'

  beforeEach(() => {
    vi.mocked(geocodeAddress).mockReset()
    localStorage.setItem('orderHistory', JSON.stringify([{ time: '2026-12-01T00:00:00Z', data: HISTORY }]))
    backend.on('POST /api/external/auth/login', { token: 'op' })
    backend.on(CREATE, { caseId: 'C9' })
  })
  async function filled() {
    await open(OrderView)
    await click(document.querySelector('.order-side .cursor-pointer')!)
  }

  it('没填完不提交', async () => {
    await open(OrderView)
    await click('发起订单')
    await wait(200)
    expect(screen()).toContain('请输入车牌号')
    expect(backend.sent(CREATE)).toHaveLength(0)
  })

  it('点历史带入，提交的内容和表单一致，手机号按数字发，没填的不发', async () => {
    await filled()
    await click('发起订单')
    const { data, headers } = backend.last(CREATE)
    expect(headers['X-Esb-Token']).toBe('op')
    expect(data).toMatchObject({ ...HISTORY, userPhone: 13800000000, callInPhone: 13800000000, rescueType: 1, rescueCategory: 1 })
    for (const k of ['expdestAddress', 'remark', 'vehIdentiNum', 'autoAssignToOrgId']) expect(data).not.toHaveProperty(k)
    expect(toasts().join()).toContain('订单号 C9 已带入单任务模拟')
  })

  it('平台拒绝：原因弹一次，也留在右边', async () => {
    backend.on(CREATE, new Refused('该城市尚未开通'))
    await filled()
    await wait(4000) // 等「已带入历史数据」消失
    await click('发起订单')
    expect(document.querySelector('.order-side')!.textContent).toContain('该城市尚未开通')
    expect(toasts()).toEqual(['该城市尚未开通'])
    backend.on(CREATE, new Refused(''))
    await wait(4000)
    await click('发起订单')
    expect(toasts()).toEqual(['订单发起失败'])
  })

  it('令牌没取到：原因弹一次，也写在按钮旁边', async () => {
    backend.on('POST /api/external/auth/login', new Refused('自动登录失败'))
    await open(OrderView)
    expect(toasts()).toEqual(['自动登录失败'])
    await wait(4000)
    expect(screen()).toContain('自动登录失败')
    backend.on('POST /api/external/auth/refresh', new Refused('还是不行'))
    await click('重新获取')
    expect(toasts()).toEqual(['还是不行'])
  })

  it('平台回得慢也等得到：后端最多等 40 秒', async () => {
    const slow = hold()
    backend.on(CREATE, () => slow.promise)
    await filled()
    await click('发起订单')
    expect(backend.last(CREATE).timeout).toBeGreaterThan(40_000)
    slow.resolve({ caseId: 'C9' })
    await wait()
  })

  it.each([
    ['平台没给结果', new Refused('外部接口无响应', 504)],
    ['网关超时', new HttpFailure(504)],
  ])('%s：提醒单可能已经建成，先去查，不说「发起失败」', async (_, reply) => {
    backend.on(CREATE, reply)
    await filled()
    await wait(4000)
    await click('发起订单')
    const side = document.querySelector('.order-side')!.textContent!
    expect(side).toContain('可能已经建成')
    expect(side).toContain('订单查询')
    expect(toasts()).toEqual(['没等到平台的结果，先去订单查询核对，别直接重发'])
  })

  it('改了地址但新地址查不到：旧坐标要清掉，不能拿着发单', async () => {
    await filled()
    vi.mocked(geocodeAddress).mockResolvedValue(null)
    await type(ADDRESS, '不存在的地方')
    await wait(50)
    expect(toasts().join()).toContain('救援地址未找到')
    await click('发起订单')
    await wait(200)
    expect(backend.sent(CREATE)).toHaveLength(0)
  })

  it('连着改两次地址，先查的后回来：坐标跟着最后写的地址', async () => {
    await filled()
    const slow = hold<{ lon: string; lat: string }>()
    vi.mocked(geocodeAddress).mockImplementation((a) => (a === '旧地址' ? slow.promise : Promise.resolve({ lon: '2', lat: '2' })) as never)
    await type(ADDRESS, '旧地址')
    await type(ADDRESS, '新地址')
    slow.resolve({ lon: '1', lat: '1' })
    await wait(50)
    await click('发起订单')
    expect(backend.last(CREATE).data).toMatchObject({ rescueAddress: '新地址', rescueLon: '2', rescueLat: '2' })
  })

  it('地址框里直接写经纬度：不查地图，原样用', async () => {
    await filled()
    await type(ADDRESS, '118.5, 32.5')
    await click('发起订单')
    expect(backend.last(CREATE).data).toMatchObject({ rescueLon: '118.5', rescueLat: '32.5' })
    expect(geocodeAddress).not.toHaveBeenCalled()
  })
})

describe('一体化事故订单', () => {
  const PAYLOAD = {
    accidentNo: 'A1', caseReptTime: '2026-12-01 10:00:00', policyNo: 'P1', userName: '张三', userPhone: '13800000000', vehNo: '苏A12345', rescueType: 0,
    rescueCategory: '4', rescueCategoryExt: [{ name: '拖车', type: 1 }, { name: 'x', type: 4 }], rescueAddress: '甲地', rescueAddrLon: '118.78', rescueAddrLat: '32.04',
  }
  const SEND = 'POST /api/external/claim/allot-order'

  beforeEach(() => { backend.on('GET /api/external/claim/ping', { reachable: true, baseUrl: 'http://x', url: 'http://x/y', elapsedMs: 3 }) })
  async function imported() {
    await open(ClaimOrderView)
    await click('导入报文')
    await wait(300)
    const box = document.querySelector<HTMLTextAreaElement>('.el-dialog textarea')!
    box.value = JSON.stringify(PAYLOAD)
    box.dispatchEvent(new Event('input'))
    await click('带入表单')
    await wait(300)
  }

  it('导入报文再发：内容一致，主项目排在明细第一个', async () => {
    backend.on(SEND, { ok: true, caseId: 'C5', httpStatus: 200, elapsedMs: 9, response: {} })
    await imported()
    await click('发起事故订单')
    const { data } = backend.last(SEND)
    expect(data).toMatchObject({ ...PAYLOAD, rescueCategoryExt: [{ type: 4 }, { type: 1, name: '拖车' }] })
    expect(screen()).toContain('订单号： C5')
  })

  it('理赔侧拒绝：显示原因，不说成功', async () => {
    backend.on(SEND, { ok: false, message: '保单不存在', httpStatus: 200, elapsedMs: 9, response: {} })
    await imported()
    await click('发起事故订单')
    expect(toasts()).toContain('保单不存在')
    expect(toasts().join()).not.toContain('成功')
  })
})

describe('客户订单查询', () => {
  const KEY = 'GET /api/external/order/by-key'
  beforeEach(() => { backend.on('GET /api/external/order/:id', (_, m) => ({ caseId: m[1], vehNo: `车${m[1]}`, workId: 'W1' })) })
  const ask = async (key: string) => {
    await type('例如 DRTC_RO_20260921_GO0019', key)
    field('例如 DRTC_RO_20260921_GO0019').dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', bubbles: true }))
    await wait(50)
  }

  it('匹配到几笔都列出来；其中一笔详情没读出来，不影响别的', async () => {
    backend.on(KEY, [{ caseId: 'C1' }, { caseId: 'C2', vehNo: '摘要车牌' }])
    backend.on('GET /api/external/order/C2', new Refused('查不到'))
    await open(CustomerOrderQueryView)
    await ask('K1')
    expect(screen()).toContain('2 笔订单')
    expect(screen()).toContain('车C1')
    expect(screen()).toContain('订单详情加载失败，下面是匹配到的摘要')
    expect(screen()).toContain('摘要车牌')
  })

  it('没有匹配的：说清楚查的是哪个号', async () => {
    backend.on(KEY, [])
    await open(CustomerOrderQueryView)
    await ask('K0')
    expect(screen()).toContain('未查询到客户订单号「K0」')
  })

  it('没等结果又查另一个号：显示后查的', async () => {
    const slow = hold()
    backend.on(KEY, (s) => (s.params.key === 'OLD' ? slow.promise : [{ caseId: 'NEW1' }]))
    await open(CustomerOrderQueryView)
    await ask('OLD')
    await ask('NEW')
    slow.resolve([{ caseId: 'OLD1' }])
    await wait(50)
    expect(screen()).toContain('车NEW1')
    expect(screen()).not.toContain('车OLD1')
  })
})

describe('供应商账号', () => {
  const COMPANIES = 'POST /api/external/vehicle/company-list'
  const ACCTS = 'POST /api/external/oms/acct/list'
  beforeEach(() => {
    backend.on(COMPANIES, { list: [{ companyId: 1, companyName: '甲公司' }, { companyId: 2, companyName: '乙公司' }], totalNum: 60 })
    backend.on(ACCTS, (s) => ({ list: [{ loginName: `acct${s.data.companyId}` }], total: 1 }))
  })

  it('点供应商看它的账号', async () => {
    await open(SupplierAccountView)
    await click('查看账号', row('乙公司'))
    expect(backend.last(ACCTS).data).toEqual({ startRow: 0, maxSize: 20, companyId: 2 })
    expect(row('acct2')).toBeTruthy()
  })

  it('返回后点了另一家，前一家的账号后回来：不能显示在后一家名下', async () => {
    const slow = hold()
    backend.on(ACCTS, (s) => (s.data.companyId === 1 ? slow.promise : { list: [{ loginName: 'acct2' }], total: 1 }))
    await open(SupplierAccountView)
    await click('查看账号', row('甲公司'))
    await click('返回供应商列表')
    await click('查看账号', row('乙公司'))
    slow.resolve({ list: [{ loginName: 'acct1' }], total: 1 })
    await wait(50)
    expect(screen()).toContain('acct2')
    expect(screen()).not.toContain('acct1')
  })

  it('翻到后面的页再改条件查询：从第一页开始', async () => {
    await open(SupplierAccountView)
    await click(document.querySelector('.btn-next')!)
    expect(backend.last(COMPANIES).data.startRow).toBe(20)
    await type('支持模糊搜索', '甲')
    await click('查询')
    expect(backend.last(COMPANIES).data).toMatchObject({ startRow: 0, companyName: '甲' })
  })
})
