import ExcelJS from 'exceljs'
import { describe, expect, it } from 'vitest'
import type { RunSource } from '@/api/reportRun'
import { DETAIL_SHEET, exportWorkbook, parseWorkbook, SUMMARY_SHEET } from './reportCaseSheet'

type Cell = string | number | object | null

async function sheet(summary: Cell[][], detail: Cell[][], names = [SUMMARY_SHEET, DETAIL_SHEET]): Promise<ArrayBuffer> {
  const wb = new ExcelJS.Workbook()
  wb.addWorksheet(names[0]).addRows(summary)
  wb.addWorksheet(names[1]).addRows(detail)
  return wb.xlsx.writeBuffer() as Promise<ArrayBuffer>
}
async function rows(file: ArrayBuffer | Blob, name: string): Promise<unknown[][]> {
  const wb = new ExcelJS.Workbook()
  await wb.xlsx.load(file instanceof Blob ? await file.arrayBuffer() : file)
  const out: unknown[][] = []
  wb.getWorksheet(name)!.eachRow((r) => out.push((r.values as unknown[]).slice(1)))
  return out
}

// 列的顺序故意打乱，还夹着用不到的列
const SUMMARY: Cell[][] = [['备注', '来源简称', '来源编号'], ['x', '平安', 1069], ['', '人保', '1002'], ['合计', '', '']]
const DETAIL: Cell[][] = [
  ['二级分类', '来源编号', '一级分类', '场景', '录入类型'],
  ['拖车', 1069, '费用', '超里程', '补贴'],
  ['换胎', 1002, '时效', '晚到', ''],
  ['搭电', 1069, '费用', '等候', ''],
]

const results = (sources: Awaited<ReturnType<typeof parseWorkbook>>) => sources.map((s, i) => ({
  ...s, seq: i, state: 'ok', caseId: '26' + s.orgId, createResult: '已派单', cancelState: '', cancelResult: '',
  details: s.details.map((d) => ({ ...d, state: 'ok', localResult: '收到', platformResult: '已提交' })),
})) as RunSource[]

describe('读表', () => {
  it('按表头名找列，明细归到各自的来源，记住在第几行', async () => {
    const got = await parseWorkbook(await sheet(SUMMARY, DETAIL))
    expect(got.map((s) => [s.rowNo, s.orgId, s.orgName])).toEqual([[2, 1069, '平安'], [3, 1002, '人保']])
    expect(got[0].details).toEqual([
      { rowNo: 2, first: '费用', second: '拖车', scene: '超里程', inputType: '补贴', localResult: '', platformResult: '' },
      { rowNo: 4, first: '费用', second: '搭电', scene: '等候', inputType: '', localResult: '', platformResult: '' },
    ])
  })

  it('公式、富文本单元格取显示出来的值', async () => {
    const detail: Cell[][] = [DETAIL[0], [{ richText: [{ text: '拖' }, { text: '车' }] }, { formula: '1000+69', result: 1069 }, '费用', '超里程', '']]
    const [first] = await parseWorkbook(await sheet(SUMMARY, detail))
    expect(first.details[0].second).toBe('拖车')
  })

  it('缺工作表、缺列：说清楚缺什么', async () => {
    await expect(parseWorkbook(await sheet(SUMMARY, DETAIL, ['Sheet1', DETAIL_SHEET]))).rejects.toThrow(`找不到工作表「${SUMMARY_SHEET}」`)
    await expect(parseWorkbook(await sheet(SUMMARY, [['来源编号', '一级分类']]))).rejects.toThrow('缺少列：二级分类、场景')
  })
})

describe('回写结果', () => {
  it('写在原表后面的新列里，原来的内容不动', async () => {
    const original = await sheet(SUMMARY, DETAIL)
    const out = await exportWorkbook(original, results(await parseWorkbook(original)))
    const summary = await rows(out, SUMMARY_SHEET)
    expect(summary[0]).toEqual(['备注', '来源简称', '来源编号', '订单号', '建单派单结果'])
    expect(summary[1]).toEqual(['x', '平安', 1069, '261069', '已派单'])
    expect(summary[3].slice(0, 1)).toEqual(['合计'])
    const detail = await rows(out, DETAIL_SHEET)
    expect(detail[0].slice(5)).toEqual(['订单号', '本地报备', '平台提交结果'])
    expect(detail[2].slice(5)).toEqual(['261002', '收到', '已提交'])
  })

  it('跑过一次的结果表再上传：认得出已有的订单号，再写不会多出重复的列', async () => {
    const original = await sheet(SUMMARY, DETAIL)
    const once = await (await exportWorkbook(original, results(await parseWorkbook(original)))).arrayBuffer()
    const again = await parseWorkbook(once)
    expect(again[0]).toMatchObject({ caseId: '261069', createResult: '已派单' })
    expect(again[0].details[0]).toMatchObject({ localResult: '收到', platformResult: '已提交' })
    const twice = await exportWorkbook(once, results(again))
    expect((await rows(twice, SUMMARY_SHEET))[0]).toHaveLength(5)
    expect((await rows(twice, DETAIL_SHEET))[0]).toHaveLength(8)
  })

  it('取消过的单把取消结果一起写上', async () => {
    const original = await sheet(SUMMARY, DETAIL)
    const [first, second] = results(await parseWorkbook(original))
    Object.assign(first, { cancelState: 'ok', cancelResult: '已取消' })
    Object.assign(second, { cancelState: 'fail', cancelResult: '救援中不能取消' })
    const summary = await rows(await exportWorkbook(original, [first, second]), SUMMARY_SHEET)
    expect(summary[1][4]).toBe('已派单；已取消')
    expect(summary[2][4]).toBe('已派单；没有取消：救援中不能取消')
  })
})
