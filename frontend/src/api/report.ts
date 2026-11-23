import http from './http'

/** 报备类型（两级）：parentId 为空是一级，否则是二级 */
export interface ReportCategory {
  id: number
  parentId: number | null
  name: string
  sortNo?: number
}

export type SourceMode = 'all' | 'include' | 'exclude'
export type InputType = 'none' | 'customer' | 'book_time' | 'subsidy' | 'crane_quote' | 'trap_bargain'

/** 报备场景（后端 report_scene 原样字段；数组字段在库里是 JSON 串） */
export interface ReportScene {
  id?: number
  categoryId: number
  name: string
  sourceMode: SourceMode
  sourceOrgIdsJson?: string
  serviceTypesJson?: string
  inputType: InputType
  systemReply?: string
  notifyCustomer: boolean
  customerTemplate?: string
  csIntervene: boolean
  platformRemarkType?: number | null
  note?: string
  sortNo?: number
  enabled: boolean
}

export interface ReportRecord {
  id: number
  taskId?: string
  caseId: string
  workId?: string
  sceneId?: number
  scenePath?: string
  /** 本地实际走的客户分支 */
  branchName?: string
  triggerStage?: string
  inputType?: InputType
  inputValue?: string
  remark?: string
  systemReply?: string
  notifyCustomer?: boolean
  customerMessage?: string
  csIntervene?: boolean
  csAbnormal?: string
  status?: 'recorded' | 'cs_pending' | 'cs_handled'
  platformSync?: boolean
  platformResult?: string
  /** 平台「报备甲方消息」里这次提交生成的反馈客户记录（只有需报备客户的分支才有） */
  customerRecordId?: string
  customerSendStatus?: string
  customerSendMsg?: string
  vehNo?: string
  jisName?: string
  rescueCategoryName?: string
  caseFromOrgId?: number
  rescueType?: number
  createdAt?: string
  handledAt?: string
}

export interface ReportCustomer {
  companyId: number
  companyName: string
  shortName?: string
  vipLevel?: string
}

export interface SimulateReportRequest {
  caseId: string
  sceneId: number
  workId?: string
  remark?: string
  inputValue?: string
  syncPlatform?: boolean
  token?: string
  vehNo?: string
  jisName?: string
  rescueCategoryName?: string
  caseFromOrgId?: number
  rescueType?: number
}

async function req<T>(method: 'get' | 'post' | 'delete', path: string, payload?: unknown): Promise<T> {
  const res = await http.request<{ code: number; msg: string; data: T }>({
    method,
    url: path,
    ...(method === 'get' ? { params: payload } : { data: payload }),
  })
  return (res as unknown as { data: T }).data
}

export const reportApi = {
  config: () => req<{ categories: ReportCategory[]; scenes: ReportScene[] }>('get', '/api/report/config'),
  saveCategory: (body: Partial<ReportCategory>) => req<ReportCategory>('post', '/api/report/categories', body),
  deleteCategory: (id: number) => req<null>('delete', `/api/report/categories/${id}`),
  saveScene: (body: ReportScene) => req<ReportScene>('post', '/api/report/scenes', body),
  deleteScene: (id: number) => req<null>('delete', `/api/report/scenes/${id}`),
  match: (params: { categoryId?: number; orgId?: number; rescueType?: number; random?: boolean }) =>
    req<ReportScene | null>('get', '/api/report/scenes/match', params),
  reset: () => req<null>('post', '/api/report/config/reset', {}),
  customers: () => req<ReportCustomer[]>('get', '/api/report/customers'),
  simulate: (body: SimulateReportRequest) => req<ReportRecord>('post', '/api/report/simulate', body),
  records: (params: { caseId?: string; status?: string; customer?: 'yes' | 'no'; page?: number; limit?: number }) =>
    req<{ total: number; list: ReportRecord[] }>('get', '/api/report/records', params),
  handle: (id: number) => req<ReportRecord>('post', `/api/report/records/${id}/handle`, {}),
  deleteRecord: (id: number) => req<null>('delete', `/api/report/records/${id}`),
}

/** 服务类型（rescueType）；0/1 与平台一致，代为驾驶按需求单列 */
export const SERVICE_TYPES: Array<{ value: number; label: string }> = [
  { value: 0, label: '事故' },
  { value: 1, label: '故障' },
  { value: 2, label: '代为驾驶' },
]

export const INPUT_TYPES: Array<{ value: InputType; label: string; hint: string }> = [
  { value: 'none', label: '无', hint: '供应商仅需要录入说明文字' },
  { value: 'customer', label: '报备客户', hint: '需提前设置报备模板，供应商仅需要录入说明文字' },
  { value: 'book_time', label: '预约时间', hint: '供应商可录入时间和说明文字' },
  { value: 'subsidy', label: '补贴', hint: '供应商可录入补贴金额和说明文字' },
  { value: 'crane_quote', label: '吊车报价', hint: '供应商可录入吊车报价和说明文字' },
  { value: 'trap_bargain', label: '困境议价', hint: '供应商可录入困境议价和说明文字' },
]

export const SOURCE_MODES: Array<{ value: SourceMode; label: string }> = [
  { value: 'all', label: '全部来源' },
  { value: 'include', label: '适用客户' },
  { value: 'exclude', label: '排除客户' },
]

export const REPORT_TRIGGERS: Array<{ value: string; label: string }> = [
  { value: 'start', label: '启动后立即' },
  { value: 'signed', label: '技师签收后' },
  { value: 'arrived', label: '技师到达后' },
  { value: 'started', label: '开始救援后' },
  { value: 'completed', label: '救援完成后' },
]

export function inputTypeLabel(t?: string) {
  return INPUT_TYPES.find((i) => i.value === t)?.label ?? t ?? ''
}

export function triggerLabel(t?: string) {
  if (t === 'manual') return '手动'
  return REPORT_TRIGGERS.find((i) => i.value === t)?.label ?? t ?? ''
}

export function parseIntList(json?: string): number[] {
  try {
    const v = JSON.parse(json || '[]')
    return Array.isArray(v) ? v.map(Number).filter((n) => !Number.isNaN(n)) : []
  } catch {
    return []
  }
}
