import { beforeEach, describe, expect, it, vi } from 'vitest'
import { answer, backend, click, dialogText, hold, open, Refused, row, screen, toasts, type, wait } from '@/test/page'
import PlatformVehicleView from './PlatformVehicleView.vue'
import SupplierVehicleView from './SupplierVehicleView.vue'

vi.unmock('element-plus')

const V = '/api/external/vehicle'
const car = (id: number, more = {}) => ({ vehId: id, vehNo: `苏A${id}`, companyId: 7, companyName: '甲公司', approveStatus: 1, ...more })
const list = (...cars: object[]) => ({ list: cars, totalNum: cars.length })
const tab = (text: string) => [...document.querySelectorAll<HTMLElement>('.el-tabs__item')].find((t) => t.textContent!.trim() === text)!

beforeEach(() => {
  backend.on(`POST ${V}/dict`, { list: [] })
  backend.on(`POST ${V}/company-list`, { list: [{ companyId: 7, companyName: '甲公司' }, { companyId: 8, companyName: '乙公司' }] })
  backend.on(`POST ${V}/expire/count`, { detail: { annualInspectExpireCount: 3, insuranceExpireCount: 4, notUpdatedCount: 5 } })
  backend.on(`GET ${V}/wait-approve-count`, { count: 6 })
  backend.on(`GET ${V}/detail/:id`, (_, m) => ({ detail: car(Number(m[1]), { ownerName: '车主甲' }) }))
})

describe('车辆审批', () => {
  const LIST = `POST ${V}/list-by-manage`
  beforeEach(() => { backend.on(LIST, list(car(1))) })

  it('通过：发的是平台的「通过」状态，完了刷新列表', async () => {
    backend.on(`POST ${V}/approve`, null)
    await open(PlatformVehicleView)
    expect(backend.last(LIST).data).toMatchObject({ approveStatus: 1, startRow: 0 })
    await click('审批', row('苏A1'))
    expect(screen()).toContain('车主甲')
    const before = backend.sent(LIST).length
    await click('通过')
    expect(backend.last(`POST ${V}/approve`).data).toEqual({ vehId: '1', approveStatus: 3, rejectReason: '' })
    expect(toasts()).toContain('审批通过')
    expect(backend.sent(LIST).length).toBe(before + 1)
  })

  it('不通过：必须写原因', async () => {
    backend.on(`POST ${V}/approve`, null)
    await open(PlatformVehicleView)
    await click('审批', row('苏A1'))
    await click('不通过')
    expect(backend.sent(`POST ${V}/approve`)).toHaveLength(0)
    await type('不通过时请填写备注（退回原因）', '照片不清楚')
    await click('不通过')
    expect(backend.last(`POST ${V}/approve`).data).toEqual({ vehId: '1', approveStatus: 2, rejectReason: '照片不清楚' })
  })

  it('平台没受理：弹窗不关，写的原因还在', async () => {
    backend.on(`POST ${V}/approve`, new Refused('没有权限'))
    await open(PlatformVehicleView)
    await click('审批', row('苏A1'))
    await type('不通过时请填写备注（退回原因）', '照片不清楚')
    await click('不通过')
    expect(toasts()).toEqual(['没有权限'])
    expect(document.querySelector<HTMLTextAreaElement>('.vd-approve textarea')!.value).toBe('照片不清楚')
  })

  it('连着切两个子页，先点的后回来：表格要和选中的子页一致（操作按钮是按子页给的）', async () => {
    const slow = hold()
    backend.on(LIST, (s) => (s.data.approveStatus === 1 ? slow.promise : list(car(3, { approveStatus: 3 }))))
    await open(PlatformVehicleView)
    await click(tab('审批通过'))
    slow.resolve(list(car(1)))
    await wait(50)
    expect(row('苏A3')).toBeTruthy()
    expect(screen()).not.toContain('苏A1')
  })

  it('删除：先确认，写明是哪辆、会写入平台；点取消不删', async () => {
    backend.on(`GET ${V}/delete/:id`, null)
    await open(PlatformVehicleView, { at: '/vehicle-platform?tab=approved' })
    await click('删除', row('苏A1'))
    expect(dialogText()).toContain('确认删除 甲公司 的车辆 苏A1？该操作会写入 SOS 平台')
    await answer('取消')
    expect(backend.sent(`GET ${V}/delete/1`)).toHaveLength(0)
    await click('删除', row('苏A1'))
    await answer('确定')
    expect(backend.sent(`GET ${V}/delete/1`)).toHaveLength(1)
  })

  it('禁用 / 启用：按钮和发出去的一致；直接关掉弹窗什么都不做', async () => {
    backend.on(`GET ${V}/disable/:id`, null)
    backend.on(`GET ${V}/enable/:id`, null)
    await open(PlatformVehicleView, { at: '/vehicle-platform?tab=approved' })
    const ask = () => click('禁用/启用', row('苏A1'))
    await ask()
    await click(document.querySelector('.el-message-box__headerbtn')!)
    await wait(500)
    expect(backend.all.filter((s) => /able/.test(s.url))).toHaveLength(0)
    await ask()
    await answer('禁用')
    expect(backend.sent(`GET ${V}/disable/1`)).toHaveLength(1)
    await ask()
    await answer('启用')
    expect(backend.sent(`GET ${V}/enable/1`)).toHaveLength(1)
  })
})

describe('供应商车辆', () => {
  const LIST = `POST ${V}/list`
  beforeEach(() => { backend.on(LIST, list(car(1))) })

  it('没选过供应商就用第一家，列表和提醒数都按这一家查', async () => {
    await open(SupplierVehicleView)
    expect(backend.last(LIST).data).toMatchObject({ companyId: 7, approveStatus: 0 })
    expect(backend.last(`POST ${V}/expire/count`).data).toEqual({ companyId: 7 })
    expect(localStorage.getItem('vehicle_company_id')).toBe('7')
  })

  it('从工作台的提醒进来：走临期接口', async () => {
    backend.on(`POST ${V}/expire/insurance`, list(car(9)))
    await open(SupplierVehicleView, { at: '/vehicle-supplier?soon=policy' })
    expect(row('苏A9')).toBeTruthy()
    expect(backend.sent(LIST)).toHaveLength(0)
  })

  it('连着切两个子页，先点的后回来：显示后点的', async () => {
    const slow = hold()
    backend.on(LIST, (s) => (s.data.approveStatus === 0 ? slow.promise : list(car(2, { approveStatus: 2 }))))
    await open(SupplierVehicleView)
    await click(tab('被退回'))
    slow.resolve(list(car(1)))
    await wait(50)
    expect(row('苏A2')).toBeTruthy()
    expect(screen()).not.toContain('苏A1')
  })

  it('一键造数：逐辆提交，失败的报出车牌', async () => {
    let n = 0
    backend.on(`POST ${V}/add`, () => (++n === 2 ? new Refused('车牌重复') : null))
    localStorage.setItem('vehicle_gen_opts', JSON.stringify({ count: 3, companyId: 7, withPhotos: false }))
    await open(SupplierVehicleView)
    await click('一键造数')
    await wait(300)
    await click('提交 3 辆到平台')
    await wait(200)
    const added = backend.sent(`POST ${V}/add`)
    expect(added).toHaveLength(3)
    expect(added.every((s) => s.data.fields.companyId === 7)).toBe(true)
    expect(toasts().join()).toContain(`成功 2 辆，失败 1 辆：${added[1].data.fields.vehNo}`)
  })
})
