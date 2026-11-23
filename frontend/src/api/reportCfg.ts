import http from './http'

/**
 * 平台自己的报备配置（`sos.jsecode.com` 的 `/api/oms/problem/*`，经后端 `/api/external/report-cfg` 代理）。
 *
 * 层级：**分类 → 场景 → 客户分支（明细）**（2026-11-04 起；原来是大类 → 二级分类 → 场景，平台去掉了一级），
 * 分类与场景是同一种节点（categoryLevel 0/1，靠 parentCategoryId 串起来），
 * 规则字段（适用客户 / 适用类型 / 录入类型 / 系统回复 / 报备客户 / 客服介入）全部挂在客户分支上。
 * 本系统 `report_scene` 的一条 = 平台的「场景 + 一条客户分支」；本地的一级 = 平台分类，本地二级平台上没有对应层。
 */

/** 分类节点：分类 categoryLevel=0，场景 1 */
export interface PlatformCategoryNode {
  categoryId: string
  categoryName: string
  categoryLevel: number
  parentCategoryId: string
  updateTime?: string
  children?: PlatformCategoryNode[]
  /** 只有报备提交树（listCategoryByCompanyIdForApp）里的场景节点有 detailList（客户分支） */
  detailList?: PlatformBranch[]
}

/** 一条客户分支规则（场景树的 customerBranchList 一行，也是保存接口的一项） */
export interface PlatformBranch {
  /** 明细编号：有则更新、无则新增；启停 / 删除也按它 */
  detailId?: string
  /** 所属**场景**（level 1）的编号 */
  categoryId: string
  branchName: string
  branchRemark?: string
  /** 适用客户（保司 companyId）；空 = 不限定客户 */
  applyCompanyIdList?: Array<number | string>
  applyCompanyIds?: string
  /** 适用类型（服务类型）：0 事故 1 故障 */
  applyWayTypeList?: number[]
  applyWayTypes?: string
  /** 录入类型，取字典 PROBLEM_REPORT_INPUT_TYPE */
  typeInCategory: number
  /** 录入类型文案，报备提交树（listCategoryByCompanyIdForApp）会直接回传 */
  typeInCategoryDesc?: string
  systemReply: string
  needReportCustomer: 0 | 1
  reportCustomerTemplate?: string
  needCustomerServiceIntervene: 0 | 1
  /** 启用状态，0 = 已停用 */
  recStatus?: number
  createRealName?: string
  createTime?: string
  updateTime?: string
}

/** 场景节点（level 1），客户分支直接挂在 customerBranchList 上 */
export interface PlatformScene {
  categoryId: string
  categoryName: string
  categoryLevel: number
  parentCategoryId: string
  recStatus?: number
  customerBranchList?: PlatformBranch[]
}

export interface DictItem {
  value: number
  label: string
}

async function req<T>(method: 'get' | 'post' | 'delete', path: string, payload?: unknown): Promise<T> {
  const res = await http.request<{ code: number; msg: string; data: T }>({
    method,
    url: path,
    ...(method === 'get' ? { params: payload } : { data: payload }),
  })
  return (res as unknown as { data: T }).data
}

const BASE = '/api/external/report-cfg'

/** 平台响应原样透传，取里面的 list */
type ListResp<T> = { list?: T[]; retCode?: number; retMsg?: string; empty?: boolean }

export const reportCfgApi = {
  /** 分类列表（getFirstLevelList，平铺；场景要按分类单独取） */
  categoryTree: async () =>
    (await req<ListResp<PlatformCategoryNode>>('get', `${BASE}/category/tree`)).list ?? [],

  /** 某分类下的场景 + 各场景的客户分支 */
  sceneTree: async (categoryId: string) =>
    (await req<ListResp<PlatformScene>>('get', `${BASE}/scene/tree`, { categoryId })).list ?? [],

  /** 新增分类（不传 parentCategoryId）/ 场景（传所属分类）；平台不回传新编号，保存后要重拉 */
  addCategory: (body: { parentCategoryId?: string; categoryName: string }) =>
    req<unknown>('post', `${BASE}/category/add`, body),

  renameCategory: (body: { categoryId: string; categoryName: string }) =>
    req<unknown>('post', `${BASE}/category/update`, body),

  deleteCategory: (categoryId: string) => req<unknown>('delete', `${BASE}/category/${categoryId}`),

  /** 保存客户分支（数组，全量提交；带 detailId 的更新，不带的新增） */
  saveBranches: (list: PlatformBranch[]) => req<unknown>('post', `${BASE}/detail/save`, list),

  enableBranch: (detailId: string) => req<unknown>('post', `${BASE}/detail/${detailId}/enable`, {}),
  disableBranch: (detailId: string) => req<unknown>('post', `${BASE}/detail/${detailId}/disable`, {}),
  deleteBranch: (detailId: string) => req<unknown>('delete', `${BASE}/detail/${detailId}`),

  /** 数据字典；录入类型用 PROBLEM_REPORT_INPUT_TYPE */
  dict: async (dictType: string): Promise<DictItem[]> => {
    const resp = await req<ListResp<{ key?: string | number; value?: string | number; label?: string }>>(
      'post', `${BASE}/dict`, { dictType },
    )
    return (resp.list ?? [])
      .map((i) => ({ value: Number(i.key ?? i.value), label: String(i.label ?? '') }))
      .filter((i) => !Number.isNaN(i.value) && i.label)
  },

  /** 供应商报备提交页看到的树（分类 → 场景 → detailList），用来核对某客户 / 服务类型下配置是否生效 */
  appCategories: async (companyId: number | string, rescueType: number) =>
    req<ListResp<PlatformCategoryNode> & { AllowanceSubType?: Array<{ key: number; value: string }> }>(
      'get', `${BASE}/app/categories`, { companyId, rescueType },
    ),
}

/** 录入类型字典编码 */
export const INPUT_TYPE_DICT = 'PROBLEM_REPORT_INPUT_TYPE'

/** 平台的「适用类型」只有事故 / 故障两个编码（与本系统 rescueType 的 0/1 同码，没有代为驾驶） */
export const APPLY_WAY_TYPES: DictItem[] = [
  { value: 0, label: '事故' },
  { value: 1, label: '故障' },
]

/**
 * 报备客户模板可插入片段：**占位符由平台后台替换**，和本系统模拟报备的那套 token 不是一回事，
 * 清单照搬平台前端（v3.0 `REPORT_TEMPLATE_VARS`）
 */
export const PLATFORM_TEMPLATE_VARS: Array<{ label: string; snippet: string }> = [
  { label: '甲方工单号', snippet: '工单号：{workId}' },
  { label: '人保服务号', snippet: '服务号：{SDAAServerNo}' },
  { label: '报案车牌', snippet: '车牌号：{vehNo}' },
  { label: '服务项目', snippet: '服务项目：{category}' },
  { label: '报备内容', snippet: '报备内容：{remark}' },
  { label: '拖车目的地', snippet: '拖车目的地：{destAddress}' },
  {
    label: '人保预约报备',
    snippet: '此单已与客户沟通确认预约\n预约时间点{bookTime}\n客户不愿意联系95518申请，辛苦老师操作',
  },
  { label: '客户失联', snippet: '报备内容：订单号码联系不上客户，辛苦老师查询是否有其他联系方式' },
]

export function applyWayText(list?: number[]): string {
  const codes = (list ?? []).filter((c) => APPLY_WAY_TYPES.some((t) => t.value === c))
  if (!codes.length || codes.length === APPLY_WAY_TYPES.length) return '全部'
  return codes.map((c) => APPLY_WAY_TYPES.find((t) => t.value === c)?.label ?? String(c)).join('/')
}
