import http from './http'

/**
 * 「报备用例批量」（cases）和「新增报备」（add）的一次运行（后端 `com.rescue.reportrun`）：建单、派单、报备都在后台跑，
 * 进度和结果存在服务器上，刷新、关页面、换设备都不影响。每个页面留最近 10 次。
 */
export type RunKind = 'cases' | 'add'

/** 一条报备 */
export interface RunDetail {
  /** 明细表里的行号（1 起），回写用；新增报备没有表 */
  rowNo: number
  first: string
  second: string
  scene: string
  inputType: string
  state: 'pending' | 'running' | 'ok' | 'fail' | 'skip'
  localResult: string
  platformResult: string
}

export interface RunSource {
  seq: number
  rowNo: number
  orgId: number
  orgName: string
  /** part = 单建好了，报备还没报完；skip = 表里本来就有订单号 */
  state: 'pending' | 'running' | 'part' | 'ok' | 'fail' | 'skip'
  caseId: string
  createResult: string
  /** 空 = 没取消过；todo = 等着取消；ok = 平台上已经取消了 */
  cancelState: '' | 'todo' | 'ok' | 'skip' | 'fail'
  cancelResult: string
  details: RunDetail[]
}

export interface RunJob {
  type: 'run' | 'cancel'
  state: 'running' | 'stopping' | 'finished'
  total: number
  done: number
  /** 没做完就停的原因 */
  message?: string
}

export interface ReportRun {
  id: string
  /** 新增报备没有表 */
  fileName?: string
  createdAt: string
  rescueOrgId: number
  syncPlatform: boolean
  rev: number
  /** 还没开始过的没有 */
  job?: RunJob
  /** 来源数 / 有订单号的来源数 */
  total: number
  created: number
  /** 列表接口对报备用例批量只回概要，不带来源 */
  sources?: RunSource[]
}

/** 上传时只要表里读出来的这几项，状态由后端定 */
export type ParsedDetail = Omit<RunDetail, 'state'>
export type ParsedSource = Pick<RunSource, 'rowNo' | 'orgId' | 'orgName' | 'caseId' | 'createResult'> & { details: ParsedDetail[] }

export interface AddRequest {
  orgId: number
  orgName: string
  rescueOrgId: number
  count: number
  remark: string
  /** 空 = 从平台适用的场景里随机 */
  picks: Array<Pick<PlatformScene, 'first' | 'scene' | 'typeDesc'>>
}

/** 平台上某来源能报的一个场景（平台只有 分类 → 场景 两级），带第一条客户分支的录入类型 */
export interface PlatformScene {
  first: string
  scene: string
  typeDesc: string
}

const BASE = '/api/report-runs'

async function data<T>(p: Promise<unknown>): Promise<T> {
  return ((await p) as { data: T }).data
}

export const reportRunApi = {
  list: (kind: RunKind) => data<ReportRun[]>(http.get(BASE, { params: { kind }, silent: true })),
  /** {@code since}：手上的版本，只回之后变过的来源 */
  view: (id: string, since?: number) => data<ReportRun>(http.get(`${BASE}/${id}`, { params: { since }, silent: true })),
  /** {@code file} 是原表的 base64 */
  upload: (body: { fileName: string; file: string; sources: ParsedSource[] }) =>
    data<ReportRun>(http.post(`${BASE}/cases`, body, { timeout: 60_000 })),
  add: (body: AddRequest) => data<ReportRun>(http.post(`${BASE}/add`, body)),
  start: (id: string, body: { rescueOrgId: number; syncPlatform: boolean; retryFailed: boolean }) =>
    data<ReportRun>(http.post(`${BASE}/${id}/start`, body)),
  stop: (id: string) => data<ReportRun>(http.post(`${BASE}/${id}/stop`)),
  cancelOrders: (id: string) => data<ReportRun>(http.post(`${BASE}/${id}/cancel-orders`)),
  /** 上传的原表（base64） */
  file: (id: string) => data<string>(http.get(`${BASE}/${id}/file`, { timeout: 60_000 })),
}

/** 拉 listCategoryByCompanyIdForApp 并摊平成场景列表 */
export async function platformScenes(companyId: number, rescueType: number): Promise<PlatformScene[]> {
  type Node = { categoryName: string; children?: Node[]; detailList?: Array<{ typeInCategory: number; typeInCategoryDesc?: string }> }
  const res = await data<{ list?: Node[] } | null>(
    http.get('/api/external/report-cfg/app/categories', { params: { companyId, rescueType }, silent: true, timeout: 60_000 }),
  )
  return (res?.list ?? []).flatMap((cat) => (cat.children ?? []).map((scene) => {
    const branch = scene.detailList?.[0]
    return {
      first: cat.categoryName,
      scene: scene.categoryName,
      typeDesc: branch ? branch.typeInCategoryDesc ?? String(branch.typeInCategory) : '无客户分支',
    }
  }))
}

/** 平台结果归类，给页面上的标签和统计用 */
export function platformVerdict(text: string): { label: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  if (!text) return { label: '仅本地', type: 'info' }
  if (text.startsWith('已提交')) return { label: '已提交', type: 'success' }
  if (text.startsWith('结果不明')) return { label: '结果不明', type: 'warning' }
  if (text.includes('没查到新记录')) return { label: '未落库', type: 'warning' }
  if (text.includes('平台上没有')) return { label: '平台无此场景', type: 'warning' }
  return { label: '平台失败', type: 'danger' }
}

export const isActive = (r: ReportRun | undefined) => !!r?.job && r.job.state !== 'finished'

/** 还能接着跑的来源；单已经取消的不用再报 */
export const isRunnable = (s: RunSource) => (s.state === 'pending' || s.state === 'part') && s.cancelState !== 'ok'

/** 可以拿去取消的来源 */
export const isCancellable = (s: RunSource) => !!s.caseId && s.cancelState !== 'ok'

/** 建单、派单、取消合成一句，页面和导出的表都用它 */
export function createText(s: RunSource): string {
  const cancel = s.cancelState === 'todo' ? '正在取消' : !s.cancelResult ? '' : s.cancelState === 'ok' ? s.cancelResult : `没有取消：${s.cancelResult}`
  return [s.createResult, cancel].filter(Boolean).join('；')
}
