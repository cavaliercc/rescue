import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { expect, it } from 'vitest'
import { CATEGORIES_NEED_DEST, ORDER_STATUSES, RESCUE_CATEGORIES } from '@/constants/rescue'

/**
 * 前后端各存了一份、要一起改的表。这里直接读后端源码来比，只改了一边就会失败。
 */
const java = (path: string) => readFileSync(resolve(__dirname, '../../../backend/src/main/java/com/rescue', path), 'utf8')
const ts = (path: string) => readFileSync(resolve(__dirname, '..', path), 'utf8')
/** 从 start 到 end 之间的文字 */
function between(text: string, start: string, end: string): string {
  const from = text.indexOf(start)
  if (from < 0) throw new Error(`源码里找不到「${start}」，这个对照要跟着改`)
  return text.slice(from + start.length, text.indexOf(end, from))
}
const pairs = (text: string, re: RegExp) => Object.fromEntries([...text.matchAll(re)].map((m) => [m[1], m[2]]))

const orderMock = java('agent/OrderMock.java')
const mockTs = ts('utils/mock.ts')

it('救援项目', () => {
  const backend = pairs(orderMock, /CATEGORIES\.put\((\d+), "(.+?)"\)/g)
  expect(Object.keys(backend).length).toBeGreaterThan(30)
  expect(Object.fromEntries(RESCUE_CATEGORIES.map((c) => [String(c.value), c.label]))).toEqual(
    Object.fromEntries(Object.entries(backend).map(([code, name]) => [code, `${code} - ${name}`])))
})

it('需要目的地的救援项目', () => {
  const backend = between(orderMock, 'CATEGORIES_NEED_DEST = Set.of(', ')').split(',').map(Number)
  expect([...CATEGORIES_NEED_DEST].sort()).toEqual(backend.sort())
})

it('订单状态', () => {
  const backend = pairs(between(java('agent/OrderList.java'), 'STATUSES = new TreeMap<>(Map.of(', '))'), /(\d+), "(.+?)"/g)
  expect(Object.fromEntries(ORDER_STATUSES.map((s) => [String(s.value), s.label]))).toEqual(backend)
})

it.each([['PROVINCE_ABBR', 30], ['CITY_PLATE', 150]])('车牌前缀 %s', (name, atLeast) => {
  const backend = pairs(between(orderMock, `${name} = pairs(`, ');'), /"(.+?)",\s*"(.+?)"/g)
  const frontend = pairs(between(mockTs, `const ${name}: Record<string, string> = {`, '\n}'), /([^\s:,]+): '(.+?)'/g)
  expect(Object.keys(backend).length).toBeGreaterThan(atLeast)
  expect(frontend).toEqual(backend)
})

it('随机目的地的算法参数、高德的限速和重试次数', () => {
  const service = java('service/AmapService.java')
  const amap = ts('utils/amap.ts')
  const number = (text: string, name: string) => {
    const found = text.match(new RegExp(`\\b${name} = ([\\d.]+)`))
    if (!found) throw new Error(`源码里找不到 ${name}，这个对照要跟着改`)
    return Number(found[1])
  }
  for (const [front, back] of [['ROAD_FACTOR', 'ROAD_FACTOR'], ['MILEAGE_TOLERANCE', 'MILEAGE_TOLERANCE'], ['DEST_ROUNDS', 'DEST_ROUNDS'], ['REST_GAP_MS', 'GAP_MS'], ['REST_TRIES', 'TRIES']]) {
    expect(number(amap, front), front).toBe(number(service, back))
  }
})

it('后台提醒按标题认页面：后端发的标题前端都认得', () => {
  const titles = ['multiorder/MultiOrderService.java', 'reportrun/ReportRunService.java']
    .flatMap((f) => [...between(java(f), 'LABELS = Map.of(', ')').matchAll(/"([^"]*[\u4e00-\u9fa5][^"]*)"/g)].map((m) => m[1]))
  expect(titles).toHaveLength(4)
  const known = between(ts('utils/agentNotices.ts'), 'const PAGES', '\n]')
  for (const t of titles) expect(known).toContain(`'${t}'`)
})
