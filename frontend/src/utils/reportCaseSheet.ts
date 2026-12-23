import type { CellValue, Worksheet } from 'exceljs'
import { createText, type ParsedDetail, type ParsedSource, type RunSource } from '@/api/reportRun'

/**
 * 报备用例批量的表格：读《报备来源用例.xlsx》这种表——「按来源汇总」一行一个来源，「按来源明细」一行一个
 * 来源 × 场景；跑完把结果回写到原表的新列里。
 * 列一律按表头名找（不认位置），回写列已存在就复用，所以跑过一次的结果表可以再上传接着跑。
 */

export const SUMMARY_SHEET = '按来源汇总'
export const DETAIL_SHEET = '按来源明细'

const COL = {
  orgId: '来源编号',
  orgName: '来源简称',
  first: '一级分类',
  second: '二级分类',
  scene: '场景',
  inputType: '录入类型',
}
/** 回写列 */
const OUT = {
  caseId: '订单号',
  createResult: '建单派单结果',
  localResult: '本地报备',
  platformResult: '平台提交结果',
}

function cellText(v: CellValue): string {
  if (v == null) return ''
  if (typeof v === 'object') {
    if ('richText' in v) return v.richText.map((r) => r.text).join('')
    if ('result' in v) return v.result == null ? '' : String(v.result)
    if ('text' in v) return String(v.text)
  }
  return String(v).trim()
}

/** 表头名 → 列号；回写列不存在就追加在最后 */
function headerMap(ws: Worksheet, ensure: string[] = []): Record<string, number> {
  const map: Record<string, number> = {}
  const header = ws.getRow(1)
  header.eachCell((cell, col) => {
    const name = cellText(cell.value)
    if (name) map[name] = col
  })
  let last = header.cellCount
  for (const name of ensure) {
    if (!map[name]) {
      last += 1
      header.getCell(last).value = name
      map[name] = last
    }
  }
  return map
}

async function open(buf: ArrayBuffer) {
  const { default: ExcelJS } = await import('exceljs') // 将近 1 MB，选表 / 下载时才加载
  const workbook = new ExcelJS.Workbook()
  await workbook.xlsx.load(buf)
  const summary = workbook.getWorksheet(SUMMARY_SHEET)
  const detail = workbook.getWorksheet(DETAIL_SHEET)
  if (!summary) throw new Error(`找不到工作表「${SUMMARY_SHEET}」`)
  if (!detail) throw new Error(`找不到工作表「${DETAIL_SHEET}」`)
  return { workbook, summary, detail }
}

export async function parseWorkbook(buf: ArrayBuffer): Promise<ParsedSource[]> {
  const { summary, detail } = await open(buf)
  const sh = headerMap(summary)
  const dh = headerMap(detail)
  for (const [ws, h, cols] of [
    [SUMMARY_SHEET, sh, [COL.orgId]],
    [DETAIL_SHEET, dh, [COL.orgId, COL.first, COL.second, COL.scene]],
  ] as const) {
    const miss = cols.filter((c) => !h[c])
    if (miss.length) throw new Error(`「${ws}」缺少列：${miss.join('、')}`)
  }

  const byOrg = new Map<number, ParsedDetail[]>()
  detail.eachRow((row, rowNo) => {
    if (rowNo === 1) return
    const org = Number(cellText(row.getCell(dh[COL.orgId]).value))
    if (!org) return
    const list = byOrg.get(org) ?? []
    list.push({
      rowNo,
      first: cellText(row.getCell(dh[COL.first]).value),
      second: cellText(row.getCell(dh[COL.second]).value),
      scene: cellText(row.getCell(dh[COL.scene]).value),
      inputType: dh[COL.inputType] ? cellText(row.getCell(dh[COL.inputType]).value) : '',
      localResult: dh[OUT.localResult] ? cellText(row.getCell(dh[OUT.localResult]).value) : '',
      platformResult: dh[OUT.platformResult] ? cellText(row.getCell(dh[OUT.platformResult]).value) : '',
    })
    byOrg.set(org, list)
  })

  const sources: ParsedSource[] = []
  summary.eachRow((row, rowNo) => {
    if (rowNo === 1) return
    const orgId = Number(cellText(row.getCell(sh[COL.orgId]).value))
    if (!orgId) return
    sources.push({
      rowNo,
      orgId,
      orgName: sh[COL.orgName] ? cellText(row.getCell(sh[COL.orgName]).value) : '',
      caseId: sh[OUT.caseId] ? cellText(row.getCell(sh[OUT.caseId]).value) : '',
      createResult: sh[OUT.createResult] ? cellText(row.getCell(sh[OUT.createResult]).value) : '',
      details: byOrg.get(orgId) ?? [],
    })
  })
  return sources
}

/** 把结果写回上传的那份原表 */
export async function exportWorkbook(original: ArrayBuffer, sources: RunSource[]): Promise<Blob> {
  const { workbook, summary, detail } = await open(original)
  const sh = headerMap(summary, [OUT.caseId, OUT.createResult])
  const dh = headerMap(detail, [OUT.caseId, OUT.localResult, OUT.platformResult])
  for (const src of sources) {
    const row = summary.getRow(src.rowNo)
    row.getCell(sh[OUT.caseId]).value = src.caseId || null
    row.getCell(sh[OUT.createResult]).value = createText(src) || null
    for (const d of src.details) {
      const drow = detail.getRow(d.rowNo)
      drow.getCell(dh[OUT.caseId]).value = src.caseId || null
      drow.getCell(dh[OUT.localResult]).value = d.localResult || null
      drow.getCell(dh[OUT.platformResult]).value = d.platformResult || null
    }
  }
  const buf = await workbook.xlsx.writeBuffer()
  return new Blob([buf], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })
}
