import ExcelJS from 'exceljs'
import http from '@/api/http'
import type { CreateOrderRequest } from '@/types/task'
import type { ReportRecord } from '@/api/report'
import { randomName, randomPhone, randomPlate } from '@/utils/mock'

/**
 * 报备用例批量：读《报备来源用例.xlsx》这种表——「按来源汇总」一行一个来源，「按来源明细」一行一个
 * 来源 × 场景——逐来源建单 → 派给救援公司 → 逐场景模拟报备，结果回写到原表的新列里。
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
export const OUT = {
  caseId: '订单号',
  createResult: '建单派单结果',
  localResult: '本地报备',
  platformResult: '平台提交结果',
}

export interface CaseDetail {
  /** 明细表里的行号（1 起），回写用 */
  rowNo: number
  first: string
  second: string
  scene: string
  inputType: string
  localResult: string
  platformResult: string
  state: 'pending' | 'running' | 'ok' | 'fail' | 'skip'
}

export interface CaseSource {
  rowNo: number
  orgId: number
  orgName: string
  caseId: string
  createResult: string
  /** 本次建单用的组合，模拟报备要带同样的服务类型 */
  rescueType?: number
  categoryName?: string
  vehNo?: string
  state: 'pending' | 'running' | 'ok' | 'fail' | 'skip'
  details: CaseDetail[]
}

export interface ParsedWorkbook {
  workbook: ExcelJS.Workbook
  sources: CaseSource[]
}

function cellText(v: ExcelJS.CellValue): string {
  if (v == null) return ''
  if (typeof v === 'object') {
    if ('richText' in v) return v.richText.map((r) => r.text).join('')
    if ('result' in v) return v.result == null ? '' : String(v.result)
    if ('text' in v) return String(v.text)
  }
  return String(v).trim()
}

/** 表头名 → 列号；回写列不存在就追加在最后 */
function headerMap(ws: ExcelJS.Worksheet, ensure: string[] = []): Record<string, number> {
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

export async function parseWorkbook(buf: ArrayBuffer): Promise<ParsedWorkbook> {
  const workbook = new ExcelJS.Workbook()
  await workbook.xlsx.load(buf)
  const summary = workbook.getWorksheet(SUMMARY_SHEET)
  const detail = workbook.getWorksheet(DETAIL_SHEET)
  if (!summary) throw new Error(`找不到工作表「${SUMMARY_SHEET}」`)
  if (!detail) throw new Error(`找不到工作表「${DETAIL_SHEET}」`)

  const sh = headerMap(summary)
  const dh = headerMap(detail)
  for (const [ws, h, cols] of [
    [SUMMARY_SHEET, sh, [COL.orgId]],
    [DETAIL_SHEET, dh, [COL.orgId, COL.first, COL.second, COL.scene]],
  ] as const) {
    const miss = cols.filter((c) => !h[c])
    if (miss.length) throw new Error(`「${ws}」缺少列：${miss.join('、')}`)
  }

  const byOrg = new Map<number, CaseDetail[]>()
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
      state: 'pending',
    })
    byOrg.set(org, list)
  })

  const sources: CaseSource[] = []
  summary.eachRow((row, rowNo) => {
    if (rowNo === 1) return
    const orgId = Number(cellText(row.getCell(sh[COL.orgId]).value))
    if (!orgId) return
    const caseId = sh[OUT.caseId] ? cellText(row.getCell(sh[OUT.caseId]).value) : ''
    sources.push({
      rowNo,
      orgId,
      orgName: sh[COL.orgName] ? cellText(row.getCell(sh[COL.orgName]).value) : '',
      caseId,
      createResult: sh[OUT.createResult] ? cellText(row.getCell(sh[OUT.createResult]).value) : '',
      // 上次已经建过单的来源不再重跑
      state: caseId ? 'skip' : 'pending',
      details: byOrg.get(orgId) ?? [],
    })
  })
  return { workbook, sources }
}

/** 把当前结果写回工作簿并导出 */
export async function exportWorkbook(parsed: ParsedWorkbook): Promise<Blob> {
  const summary = parsed.workbook.getWorksheet(SUMMARY_SHEET)!
  const detail = parsed.workbook.getWorksheet(DETAIL_SHEET)!
  const sh = headerMap(summary, [OUT.caseId, OUT.createResult])
  const dh = headerMap(detail, [OUT.caseId, OUT.localResult, OUT.platformResult])
  for (const src of parsed.sources) {
    const row = summary.getRow(src.rowNo)
    row.getCell(sh[OUT.caseId]).value = src.caseId || null
    row.getCell(sh[OUT.createResult]).value = src.createResult || null
    for (const d of src.details) {
      const drow = detail.getRow(d.rowNo)
      drow.getCell(dh[OUT.caseId]).value = src.caseId || null
      drow.getCell(dh[OUT.localResult]).value = d.localResult || null
      drow.getCell(dh[OUT.platformResult]).value = d.platformResult || null
    }
  }
  const buf = await parsed.workbook.xlsx.writeBuffer()
  return new Blob([buf], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })
}

// ── 接口调用（静默：失败原因逐行记，不弹窗） ─────────────────────

function errText(e: unknown): string {
  const ax = e as { response?: { data?: { msg?: string } }; message?: string }
  return ax?.response?.data?.msg || ax?.message || String(e)
}

async function call<T>(method: 'get' | 'post', url: string, data?: unknown, token?: string, timeout = 60000): Promise<T> {
  try {
    const res = await http.request({
      method, url, data, timeout, silent: true,
      headers: token ? { 'X-Esb-Token': token } : undefined,
    })
    return (res as unknown as { data: T }).data
  } catch (e) {
    throw new Error(errText(e))
  }
}

export async function operatorToken(): Promise<string> {
  const res = await call<{ token: string }>('post', '/api/external/auth/login', {})
  return res.token
}

function extractCaseId(data: unknown): string {
  if (data == null) return ''
  if (typeof data === 'string' || typeof data === 'number') return String(data)
  if (typeof data === 'object') {
    const o = data as Record<string, unknown>
    const v = o.caseId ?? o.caseNo ?? o.orderNo ?? o.orderId ?? o.id
    return v == null ? '' : String(v)
  }
  return ''
}

/**
 * 建单的城市候选。来源名里带哪个关键字就先试哪个，再依次试其余——
 * 平台按来源配了开通城市，同一地址对不少来源会回「此城市尚未开通救援」。
 */
const CITIES: Array<{ key: string; county: string; address: string; lon: number; lat: number; plate: string }> = [
  { key: '南京', county: '320106', address: '江苏省南京市鼓楼区宁海路街道古林公园', lon: 118.752733, lat: 32.067176, plate: '苏A' },
  { key: '苏州', county: '320508', address: '江苏省苏州市姑苏区人民路', lon: 120.62, lat: 31.3, plate: '苏E' },
  { key: '无锡', county: '320214', address: '江苏省无锡市新吴区长江路', lon: 120.35, lat: 31.49, plate: '苏B' },
  { key: '盐城', county: '320902', address: '江苏省盐城市亭湖区解放南路', lon: 120.16, lat: 33.35, plate: '苏J' },
  { key: '杭州', county: '330106', address: '浙江省杭州市西湖区文三路', lon: 120.13, lat: 30.27, plate: '浙A' },
  { key: '宁波', county: '330212', address: '浙江省宁波市鄞州区宁穿路', lon: 121.55, lat: 29.87, plate: '浙B' },
  { key: '铜陵', county: '340705', address: '安徽省铜陵市铜官区长江西路', lon: 117.81, lat: 30.94, plate: '皖G' },
  { key: '安徽', county: '340104', address: '安徽省合肥市蜀山区长江西路', lon: 117.23, lat: 31.82, plate: '皖A' },
  { key: '上海', county: '310104', address: '上海市徐汇区漕溪北路', lon: 121.44, lat: 31.19, plate: '沪A' },
  { key: '北京', county: '110105', address: '北京市朝阳区建国路', lon: 116.46, lat: 39.92, plate: '京A' },
  { key: '天津', county: '120101', address: '天津市和平区南京路', lon: 117.2, lat: 39.12, plate: '津A' },
  { key: '大连', county: '210202', address: '辽宁省大连市中山区人民路', lon: 121.64, lat: 38.92, plate: '辽B' },
  { key: '辽宁', county: '210102', address: '辽宁省沈阳市和平区南京北街', lon: 123.43, lat: 41.8, plate: '辽A' },
  { key: '吉林', county: '220102', address: '吉林省长春市南关区人民大街', lon: 125.32, lat: 43.88, plate: '吉A' },
  { key: '河北', county: '130102', address: '河北省石家庄市长安区中山东路', lon: 114.52, lat: 38.05, plate: '冀A' },
  { key: '青岛', county: '370202', address: '山东省青岛市市南区香港中路', lon: 120.38, lat: 36.07, plate: '鲁B' },
  { key: '山东', county: '370102', address: '山东省济南市历下区泉城路', lon: 117.02, lat: 36.65, plate: '鲁A' },
  { key: '福建', county: '350102', address: '福建省福州市鼓楼区五四路', lon: 119.3, lat: 26.08, plate: '闽A' },
  { key: '湖北', county: '420106', address: '湖北省武汉市武昌区中北路', lon: 114.31, lat: 30.55, plate: '鄂A' },
  { key: '湖南', county: '430102', address: '湖南省长沙市芙蓉区五一大道', lon: 112.98, lat: 28.2, plate: '湘A' },
  { key: '四川', county: '510107', address: '四川省成都市武侯区人民南路', lon: 104.06, lat: 30.64, plate: '川A' },
  { key: '陕西', county: '610113', address: '陕西省西安市雁塔区长安南路', lon: 108.94, lat: 34.23, plate: '陕A' },
  { key: '宁夏', county: '640104', address: '宁夏回族自治区银川市兴庆区解放东街', lon: 106.23, lat: 38.49, plate: '宁A' },
  { key: '新疆', county: '650102', address: '新疆维吾尔自治区乌鲁木齐市天山区解放北路', lon: 87.62, lat: 43.79, plate: '新A' },
  { key: '海南', county: '460106', address: '海南省海口市龙华区滨海大道', lon: 110.33, lat: 20.03, plate: '琼A' },
  { key: '广西', county: '450103', address: '广西壮族自治区南宁市青秀区民族大道', lon: 108.37, lat: 22.82, plate: '桂A' },
  { key: '广东', county: '440106', address: '广东省广州市天河区天河路', lon: 113.36, lat: 23.12, plate: '粤A' },
  { key: '河南', county: '410105', address: '河南省郑州市金水区花园路', lon: 113.68, lat: 34.76, plate: '豫A' },
  { key: '重庆', county: '500103', address: '重庆市渝中区解放碑', lon: 106.55, lat: 29.55, plate: '渝A' },
  { key: '江西', county: '360102', address: '江西省南昌市东湖区八一大道', lon: 115.89, lat: 28.68, plate: '赣A' },
  { key: '云南', county: '530102', address: '云南省昆明市五华区东风西路', lon: 102.71, lat: 25.04, plate: '云A' },
  { key: '贵州', county: '520102', address: '贵州省贵阳市南明区中华南路', lon: 106.71, lat: 26.57, plate: '贵A' },
  { key: '山西', county: '140105', address: '山西省太原市小店区长风街', lon: 112.55, lat: 37.87, plate: '晋A' },
  { key: '黑龙江', county: '230102', address: '黑龙江省哈尔滨市道里区中央大街', lon: 126.63, lat: 45.75, plate: '黑A' },
  { key: '内蒙古', county: '150102', address: '内蒙古自治区呼和浩特市新城区新华大街', lon: 111.67, lat: 40.81, plate: '蒙A' },
  { key: '甘肃', county: '620102', address: '甘肃省兰州市城关区东岗西路', lon: 103.83, lat: 36.06, plate: '甘A' },
]

/** 服务类型 × 救援项目：先故障搭电（不要目的地），再换胎 / 拖车，最后事故拖车 */
const KINDS: Array<{ rescueType: number; category: number; name: string }> = [
  { rescueType: 1, category: 3, name: '搭电' },
  { rescueType: 1, category: 2, name: '换胎' },
  { rescueType: 1, category: 1, name: '拖车' },
  { rescueType: 0, category: 1, name: '拖车' },
]

export interface CreatedOrder {
  caseId: string
  vehNo: string
  rescueType: number
  categoryName: string
  city: string
}

const jitter = (v: number) => (v + (Math.random() - 0.5) * 0.02).toFixed(6)

/**
 * 逐个「城市 × 项目」试建单：「此城市尚未开通救援」换城市，「未开通的救援项目」把这个项目
 * 从候选里去掉（对这个来源哪个城市都不会通），其它错误（次数上限、缺字段…）直接抛出、记原因。
 */
export async function createOrderWithFallback(
  orgId: number, orgName: string, token: string, stopped: () => boolean,
  remark = '报备用例批量自动建单',
): Promise<CreatedOrder> {
  const hit = CITIES.filter((c) => orgName.includes(c.key))
  const cities = [...hit, ...CITIES.filter((c) => !hit.includes(c))]
  const kinds = [...KINDS]
  const userName = randomName()
  const userPhone = randomPhone()
  let last: Error | null = null
  for (const city of cities) {
    if (stopped() || !kinds.length) break
    const vehNo = randomPlate(city.plate)
    for (const kind of [...kinds]) {
      const lon = jitter(city.lon)
      const lat = jitter(city.lat)
      const body: CreateOrderRequest = {
        caseFromOrgId: orgId,
        additionalOrderFlag: 0,
        rescueType: kind.rescueType,
        rescueCategory: kind.category,
        isDragFloor: 0,
        userName,
        userPhone: Number(userPhone),
        callInPhone: Number(userPhone),
        userType: '0',
        userVehInfoFromFlag: 1,
        remark,
        rescueCountyCode: city.county,
        rescueAddress: city.address,
        rescueLon: lon,
        rescueLat: lat,
        vehNo,
        seatCount: 5,
        // 拖车要目的地：同区县挪几公里
        ...(kind.category === 1 && {
          expdestCountyCode: city.county,
          expdestAddress: city.address + '附近维修厂',
          expdestLon: (Number(lon) + 0.03).toFixed(6),
          expdestLat: (Number(lat) + 0.02).toFixed(6),
        }),
      }
      try {
        const caseId = extractCaseId(await call('post', '/api/external/order/create', body, token))
        if (!caseId) throw new Error('建单返回里没有订单号')
        return { caseId, vehNo, rescueType: kind.rescueType, categoryName: kind.name, city: city.key }
      } catch (e) {
        last = e as Error
        const msg = last.message
        if (msg.includes('城市尚未开通')) break
        if (msg.includes('未开通的救援项目')) {
          kinds.splice(kinds.indexOf(kind), 1)
          continue
        }
        throw last
      }
    }
  }
  throw last ?? new Error('没有可用的城市 / 救援项目组合')
}

export async function agentAssign(caseId: string, rescueOrgId: number, token: string): Promise<void> {
  await call('post', `/api/cases/${caseId}/agent-assign?rescueOrgId=${rescueOrgId}`, undefined, token)
}

/** 同步平台时后端要查两次记录 + 提交一次，平台慢的时候单次能到半分钟以上 */
export async function simulateReport(body: {
  caseId: string; sceneId: number; syncPlatform: boolean; caseFromOrgId: number
  rescueType?: number; vehNo?: string; rescueCategoryName?: string
}): Promise<ReportRecord> {
  return call<ReportRecord>('post', '/api/report/simulate', { ...body, triggerStage: 'manual' }, undefined, 180000)
}

/** 平台报备提交树上的一个场景（已按客户 + 服务类型算好），带第一条客户分支的录入类型 */
export interface PlatformSceneItem {
  first: string
  second: string
  scene: string
  typeInCategory: number
  typeDesc: string
}

/** 拉 listCategoryByCompanyIdForApp 并摊平成场景列表 */
export async function platformScenes(companyId: number, rescueType: number): Promise<PlatformSceneItem[]> {
  type Node = { categoryName: string; children?: Node[]; detailList?: Array<{ typeInCategory: number; typeInCategoryDesc?: string }> }
  const res = await call<{ list?: Node[] }>(
    'get', `/api/external/report-cfg/app/categories?companyId=${companyId}&rescueType=${rescueType}`,
  )
  const out: PlatformSceneItem[] = []
  for (const l1 of res?.list ?? []) {
    for (const l2 of l1.children ?? []) {
      for (const sc of l2.children ?? []) {
        const b = sc.detailList?.[0]
        out.push({
          first: l1.categoryName, second: l2.categoryName, scene: sc.categoryName,
          typeInCategory: b?.typeInCategory ?? -1,
          typeDesc: b?.typeInCategoryDesc ?? (b ? String(b.typeInCategory) : '无客户分支'),
        })
      }
    }
  }
  return out
}

/** 不经本地场景直接往平台提交一条问题报备，返回平台结果说明 */
export async function platformSubmit(body: {
  caseId: string; companyId: number; rescueType: number
  firstName: string; secondName: string; sceneName: string; remark?: string
}): Promise<string> {
  return call<string>('post', '/api/report/platform-submit', body, undefined, 180000)
}

/** 平台结果归类，给页面上的标签和统计用 */
export function platformVerdict(text: string): { label: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  if (!text) return { label: '仅本地', type: 'info' }
  if (text.startsWith('已提交')) return { label: '已提交', type: 'success' }
  if (text.includes('没查到新记录')) return { label: '未落库', type: 'warning' }
  if (text.includes('平台上没有')) return { label: '平台无此场景', type: 'warning' }
  return { label: '平台失败', type: 'danger' }
}
