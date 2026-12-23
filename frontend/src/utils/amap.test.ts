import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  fetchDistrict, geocodeAddress, haversineMeters, offsetPoint, pickDestination, planDrivingRoute, randomPointInCircle, regeoPoint, resampleRoute,
} from './amap'

const NANJING = { lon: '118.797000', lat: '32.041800' }
const meters = (a: { lon: string; lat: string }, b: { lon: string; lat: string }) => haversineMeters(+a.lon, +a.lat, +b.lon, +b.lat)

/** 按顺序给出高德的回答；用完后一直回最后一个。Error 表示连不上 */
function amapAnswers(...answers: unknown[]) {
  const urls: URL[] = []
  vi.mocked(fetch).mockImplementation(async (url) => {
    urls.push(new URL(String(url)))
    const a = answers.length > 1 ? answers.shift() : answers[0]
    const body = typeof a === 'function' ? a(urls.at(-1)) : a
    if (body instanceof Error) throw body
    return { json: async () => body } as Response
  })
  return urls
}
const route = (km: number, polylines = ['118.79,32.04;118.80,32.05']) =>
  ({ status: '1', route: { paths: [{ distance: String(km * 1000), duration: '600', steps: polylines.map((polyline) => ({ polyline })) }] } })
const TOO_MANY = { status: '0', info: 'CUQPS_HAS_EXCEEDED_THE_LIMIT' }

/** 排队和重试的等待用假时钟走完 */
async function finish<T>(p: Promise<T>): Promise<T> {
  p.catch(() => {})
  await vi.runAllTimersAsync()
  return p
}

beforeEach(() => { vi.useFakeTimers() })

describe('按上报间隔取点', () => {
  it('从起点开始，相邻两点的距离都是一步', () => {
    const end = offsetPoint(NANJING.lon, NANJING.lat, 5000, 90)
    const points = resampleRoute([NANJING, end], 167)
    expect(points[0]).toEqual(NANJING)
    expect(points).toHaveLength(Math.floor(meters(NANJING, end) / 167) + 1)
    for (let i = 1; i < points.length; i++) expect(meters(points[i - 1], points[i])).toBeCloseTo(167, 0)
  })

  it('拐弯处接着上一段剩下的距离走，不会每段重新起步', () => {
    const corner = offsetPoint(NANJING.lon, NANJING.lat, 250, 0)
    const end = offsetPoint(corner.lon, corner.lat, 680, 90)
    // 全长 930 米、每步 200 米：200、400、600、800，加起点一共 5 个
    const points = resampleRoute([NANJING, corner, end], 200)
    expect(points).toHaveLength(5)
    expect(meters(corner, points[2])).toBeCloseTo(150, 0)
    expect(meters(points[3], points[4])).toBeCloseTo(200, 0)
  })

  it('一步比整条路还长时只有起点；点太少或步长不对就原样返回', () => {
    const end = offsetPoint(NANJING.lon, NANJING.lat, 100, 0)
    expect(resampleRoute([NANJING, end], 500)).toEqual([NANJING])
    expect(resampleRoute([NANJING], 100)).toEqual([NANJING])
    expect(resampleRoute([NANJING, end], 0)).toEqual([NANJING, end])
  })
})

describe('坐标推算', () => {
  it.each([0, 90, 200])('往方位角 %i° 走 3 公里，实际就差 3 公里', (bearing) => {
    expect(meters(NANJING, offsetPoint(NANJING.lon, NANJING.lat, 3000, bearing)) / 3000).toBeCloseTo(1, 1)
  })

  it('随机撒点都落在半径以内', () => {
    for (let i = 0; i < 200; i++) expect(meters(NANJING, randomPointInCircle(NANJING, 2000))).toBeLessThan(2050)
  })
})

describe('请求排队和重试', () => {
  it('同时查好几个，两次之间至少隔 200 毫秒', async () => {
    const at: number[] = []
    vi.mocked(fetch).mockImplementation(async () => { at.push(Date.now()); return { json: async () => ({ status: '1', count: '0' }) } as Response })
    await finish(Promise.all([geocodeAddress('甲'), geocodeAddress('乙'), geocodeAddress('丙')]))
    expect(at[1] - at[0]).toBeGreaterThanOrEqual(200)
    expect(at[2] - at[1]).toBeGreaterThanOrEqual(200)
  })

  it('撞上并发上限、网络抖一下都会再试', async () => {
    const urls = amapAnswers(TOO_MANY, new Error('断网'), { status: '1', count: '1', geocodes: [{ location: '118.797,31.968' }] })
    expect(await finish(geocodeAddress('南京南站'))).toEqual({ lon: '118.797', lat: '31.968' })
    expect(urls).toHaveLength(3)
    expect(urls[0].searchParams.get('key')).toBe('test-key')
  })

  it('试 4 次还不行就说明原因', async () => {
    const urls = amapAnswers(TOO_MANY)
    await expect(finish(geocodeAddress('南京南站'))).rejects.toThrow('高德地图请求太多')
    expect(urls).toHaveLength(4)
    amapAnswers(new Error('断网'))
    await expect(finish(geocodeAddress('南京南站'))).rejects.toThrow('连不上高德地图')
  })

  it('别的失败不重试', async () => {
    const urls = amapAnswers({ status: '0', info: 'INVALID_USER_KEY' })
    await expect(finish(planDrivingRoute(NANJING, NANJING))).rejects.toThrow('INVALID_USER_KEY')
    expect(urls).toHaveLength(1)
  })
})

describe('读高德的回答', () => {
  it('地名查不到回 null', async () => {
    amapAnswers({ status: '1', count: '0', geocodes: [] })
    expect(await finish(geocodeAddress('查无此地'))).toBeNull()
  })

  it('路线把各段的点接起来', async () => {
    amapAnswers(route(1.7, ['118.1,32.1;118.2,32.2', '118.2,32.2;118.3,32.3']))
    const got = await finish(planDrivingRoute(NANJING, NANJING))
    expect(got).toMatchObject({ distance: 1700, duration: 600 })
    expect(got.points.map((p) => p.lon)).toEqual(['118.1', '118.2', '118.2', '118.3'])
  })

  it('没有路线时报错', async () => {
    amapAnswers({ status: '1', route: { paths: [] } })
    await expect(finish(planDrivingRoute(NANJING, NANJING))).rejects.toThrow('无法获取路线数据')
  })

  it('空字段（高德回 []）当空串；直辖市没有城市名就用省名', async () => {
    amapAnswers({ status: '1', regeocode: { formatted_address: '北京市东城区某路', addressComponent: { adcode: '110101', province: '北京市', city: [], district: '东城区' } } })
    expect(await finish(regeoPoint('116.4', '39.9'))).toEqual({ address: '北京市东城区某路', adcode: '110101', province: '北京市', city: '北京市', district: '东城区' })
    amapAnswers({ status: '1', regeocode: { formatted_address: [], addressComponent: {} } })
    expect(await finish(regeoPoint('0', '0'))).toBeNull()
  })

  it('行政区带下级', async () => {
    amapAnswers({ status: '1', districts: [{ name: '江苏省', adcode: '320000', level: 'province', center: '118.7,32.0', districts: [{ name: '南京市', adcode: '320100', level: 'city', center: '118.8,32.06', districts: [] }] }] })
    const got = await finish(fetchDistrict('江苏省'))
    expect(got?.children[0]).toMatchObject({ name: '南京市', adcode: '320100', center: { lon: '118.8', lat: '32.06' } })
  })
})

describe('按里程反推目的地', () => {
  const regeo = { status: '1', regeocode: { formatted_address: '某路 1 号', addressComponent: { adcode: '320102', province: '江苏省', city: '南京市' } } }
  const toOf = (u: URL) => { const [lon, lat] = u.searchParams.get('destination')!.split(','); return { lon, lat } }
  const answer = (drive: (u: URL) => unknown) => (u: URL) => (u.pathname.endsWith('/regeo') ? regeo : drive(u))

  it('按实际里程缩放，直到误差在 15% 以内', async () => {
    // 这一带的路很绕：开车是直线的 2 倍
    const urls = amapAnswers(answer((u) => route((meters(NANJING, toOf(u)) * 2) / 1000)))
    const got = await finish(pickDestination(NANJING, 10))
    expect(Math.abs(got.km - 10) / 10).toBeLessThanOrEqual(0.15)
    expect(got.geo.address).toBe('某路 1 号')
    expect(urls.filter((u) => u.pathname.endsWith('/driving')).length).toBeLessThanOrEqual(4)
  })

  it('这个方向没有路就换个方向', async () => {
    let n = 0
    amapAnswers(answer(() => (++n < 3 ? { status: '1', route: { paths: [] } } : route(10))))
    expect((await finish(pickDestination(NANJING, 10))).km).toBe(10)
  })

  it('起终点贴到同一个路口（0 公里）不算数', async () => {
    amapAnswers(answer(() => route(0)))
    await expect(finish(pickDestination(NANJING, 10))).rejects.toThrow('几个方向都规划不出驾车路线')
  })

  it('高德连不上时马上停，不再换方向', async () => {
    const urls = amapAnswers(new Error('断网'))
    await expect(finish(pickDestination(NANJING, 10))).rejects.toThrow('连不上高德地图')
    expect(urls).toHaveLength(4)
  })
})
