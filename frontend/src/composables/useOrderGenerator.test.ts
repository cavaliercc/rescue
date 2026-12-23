import { beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { pickDestination, regeoPoint, type DistrictNode } from '@/utils/amap'
import type { OrderRow } from '@/api/multiOrder'
import { withSetup } from '@/test/withSetup'
import { bodyOf, emptyRow, newKey, useOrderGenerator } from './useOrderGenerator'

vi.mock('@/utils/amap', async (original) => ({
  ...(await original<typeof import('@/utils/amap')>()),
  regeoPoint: vi.fn(), pickDestination: vi.fn(), fetchDistrict: vi.fn(),
}))

const node = (name: string, adcode: string): DistrictNode => ({ name, adcode, level: '', center: { lon: '118.78', lat: '32.04' }, children: [] })
const NANJING = [node('江苏省', '320000'), node('南京市', '320100')]
/** 上次打开时存过的条件 */
const remember = (more: object = {}) =>
  localStorage.setItem('multiOrderCond', JSON.stringify({ cityPath: ['320000', '320100'], cityNodes: NANJING, caseFromOrgId: 1069, ...more }))
const generator = () => withSetup(() => useOrderGenerator()).result

const row = (more: Partial<OrderRow> = {}): OrderRow => ({
  ...emptyRow(), vehNo: '苏A12345', userName: '张三', userPhone: '13800000000', rescueAddress: '测试路 1 号', rescueCountyCode: '320102', rescueLon: '118.7', rescueLat: '32.0',
  cond: { caseFromOrgId: 1069, rescueType: 1, rescueCategory: 3, seatCount: 5, carKindCode: 'A' }, ...more,
})

describe('建单请求体', () => {
  it('没有目的地就不带那几个字段，电话发数字', () => {
    const body = bodyOf(row())
    expect(body).toMatchObject({ caseFromOrgId: 1069, rescueCategory: 3, userPhone: 13800000000, callInPhone: 13800000000, vehNo: '苏A12345' })
    expect(Object.keys(body).filter((k) => k.startsWith('expdest'))).toEqual([])
    expect(body).not.toHaveProperty('accidentNo')
    expect(body).not.toHaveProperty('autoAssignToOrgId')
  })

  it('事故单带案件号（平台必填）；有目的地就带上', () => {
    const body = bodyOf(row({ cond: { caseFromOrgId: 1069, rescueType: 0, rescueCategory: 1, autoAssignToOrgId: 1057 }, expdestAddress: '修理厂', expdestCountyCode: '320104', expdestLon: '118.8', expdestLat: '32.1' }))
    expect(body.accidentNo).toMatch(/^C0211\d{14}$/)
    expect(body).toMatchObject({ autoAssignToOrgId: 1057, expdestAddress: '修理厂', expdestCountyCode: '320104' })
  })
})

it('每行的编号不重复', () => {
  expect(new Set(Array.from({ length: 1000 }, newKey)).size).toBe(1000)
})

describe('按条件造一行', () => {
  beforeEach(() => { vi.mocked(regeoPoint).mockReset(); vi.mocked(pickDestination).mockReset() })

  it('条件记在行上，之后改页面不影响已经造好的', async () => {
    remember({ withDest: false, remark: '第一批' })
    vi.mocked(regeoPoint).mockResolvedValue({ address: '某路 1 号', adcode: '320102', province: '江苏省', city: '南京市', district: '玄武区' })
    const g = generator()
    g.loadCond()
    const made = await g.buildRow()
    g.form.remark = '第二批'
    expect(made).toMatchObject({ status: 'pending', rescueAddress: '某路 1 号', rescueCountyCode: '320102', expdestAddress: '', cond: { caseFromOrgId: 1069, remark: '第一批' } })
    expect(pickDestination).not.toHaveBeenCalled()
  })

  it('要目的地：按里程上下浮动去找', async () => {
    remember({ withDest: true, mileageKm: 20, mileageJitter: 10 })
    vi.mocked(regeoPoint).mockResolvedValue({ address: '某路 1 号', adcode: '320102', province: '', city: '', district: '' })
    vi.mocked(pickDestination).mockResolvedValue({ point: { lon: '118.9', lat: '32.2' }, km: 19.6, geo: { address: '修理厂', adcode: '320104', province: '', city: '', district: '' } })
    const g = generator()
    g.loadCond()
    expect(await g.buildRow()).toMatchObject({ expdestAddress: '修理厂', expdestLon: '118.9', distanceKm: 19.6 })
    const km = vi.mocked(pickDestination).mock.lastCall![1]
    expect(km).toBeGreaterThanOrEqual(18)
    expect(km).toBeLessThanOrEqual(22)
  })

  it('造不出来的也留一行：标成失败、写明原因，不留半截地址', async () => {
    remember({ withDest: true })
    vi.mocked(regeoPoint).mockResolvedValue({ address: '某路 1 号', adcode: '320102', province: '', city: '', district: '' })
    vi.mocked(pickDestination).mockRejectedValue(new Error('规划不出驾车路线'))
    const g = generator()
    g.loadCond()
    expect(await g.buildRow()).toMatchObject({ status: 'fail', message: '规划不出驾车路线', rescueAddress: '' })
    vi.mocked(regeoPoint).mockResolvedValue(null)
    const made = await g.buildRow()
    expect(made.message).toContain('可调小撒点半径')
    expect(regeoPoint).toHaveBeenCalledTimes(1 + 4)
  })
})

describe('记住条件', () => {
  it('存了再读回来一样；选过的城市不用等高德也能用', () => {
    remember({ mileageKm: 33 })
    const g = generator()
    g.loadCond()
    expect(g.form.mileageKm).toBe(33)
    expect(g.cityLabel.value).toBe('江苏省 / 南京市')
    g.form.count = 9
    g.saveCond()
    const again = generator()
    again.loadCond()
    expect(again.form.count).toBe(9)
    expect(again.city.value?.adcode).toBe('320100')
  })

  it('存的内容坏了、或有已经不用的字段：用默认值，不报错', () => {
    localStorage.setItem('multiOrderCond', '{坏的')
    const g = generator()
    g.loadCond()
    expect(g.form.count).toBe(5)
    localStorage.setItem('multiOrderCond', JSON.stringify({ oldField: 1, count: 8 }))
    g.loadCond()
    expect(g.form.count).toBe(8)
    expect(g.form).not.toHaveProperty('oldField')
  })

  it('换救援项目自动切「要不要目的地」；恢复上次的条件时不动', async () => {
    remember({ rescueCategory: 3, withDest: true })
    const g = generator()
    g.loadCond()
    await nextTick()
    expect(g.form.withDest).toBe(true)
    g.ready.value = true
    g.form.rescueCategory = 2
    await nextTick()
    expect(g.form.withDest).toBe(false)
    g.form.rescueCategory = 1
    await nextTick()
    expect(g.form.withDest).toBe(true)
  })
})
