import { APPLY_WAY_TYPES, type PlatformBranch } from '@/api/reportCfg'
import { parseIntList, type ReportScene as LocalScene } from '@/api/report'

/**
 * 本地报备配置（`report_scene`，《报备.xlsx》那套）→ 平台客户分支的**唯一映射处**。
 * 一键生成（`PlatformCfgPanel`）和导入到平台（`LocalImportDialog`）都走这里。
 */

/** 本地 inputType → 平台 typeInCategory（字典 PROBLEM_REPORT_INPUT_TYPE） */
export const LOCAL_INPUT_TO_PLATFORM: Record<string, number> = {
  none: -1,
  customer: -1,
  book_time: 0,
  subsidy: 1,
  crane_quote: 2,
  trap_bargain: 4,
}

/** 本地适用方式 → 分支名（平台的规则是按「客户分支」分组的，名字就用适用方式） */
export const BRANCH_NAME_BY_MODE = {
  all: '全部客户',
  include: '适用客户',
  exclude: '排除客户',
} as const

/** 导入用过的全部分支名：适用方式变了（比如随机规则把「全部客户」改成「适用客户」）也认得出是同一条 */
export const IMPORT_BRANCH_NAMES: string[] = Object.values(BRANCH_NAME_BY_MODE)

export function branchNameOfLocal(local?: LocalScene): string {
  return local ? BRANCH_NAME_BY_MODE[local.sourceMode] : '全部客户'
}

export interface BranchDraftOptions {
  /** 所属场景（平台 level 1）编号 */
  sceneId: string
  branchName: string
  /** 本地场景，带上就整条规则照搬 */
  local?: LocalScene
  /** 平台录入类型字典里实际存在的码，映射结果不在其中就回落 -1 */
  dictCodes: number[]
  /** 没有本地场景时的系统回复 */
  fallbackReply?: string
  /** 已有同名分支时回传，走更新而不是新增 */
  detailId?: string
}

/**
 * 本地场景 → 平台客户分支。两处语义对不上：
 * - 本地的 **exclude（排除客户）平台没有**，按全部客户建，原文写进 `branchRemark`
 * - 录入类型按 {@link LOCAL_INPUT_TO_PLATFORM} 映射，平台字典没有的码回落 -1（文本说明）
 */
export function toPlatformBranch(opts: BranchDraftOptions): PlatformBranch {
  const { local, dictCodes } = opts
  const mapped = local ? (LOCAL_INPUT_TO_PLATFORM[local.inputType] ?? -1) : -1
  const ways = local
    ? parseIntList(local.serviceTypesJson).filter((v) => APPLY_WAY_TYPES.some((t) => t.value === v))
    : []
  const excluded = local?.sourceMode === 'exclude' ? parseIntList(local.sourceOrgIdsJson) : []
  const remark = [
    local?.note ?? '',
    excluded.length ? `本地为排除客户 ${excluded.join('、')}，平台无此语义，已按全部客户建` : '',
    local ? '' : '一键生成',
  ].filter(Boolean).join('；')

  return {
    categoryId: opts.sceneId,
    ...(opts.detailId ? { detailId: opts.detailId } : {}),
    branchName: opts.branchName,
    branchRemark: remark.slice(0, 120),
    applyCompanyIdList: local?.sourceMode === 'include' ? parseIntList(local.sourceOrgIdsJson) : [],
    applyWayTypeList: ways.length ? ways : APPLY_WAY_TYPES.map((t) => t.value),
    typeInCategory: dictCodes.includes(mapped) ? mapped : -1,
    systemReply: local?.systemReply ?? opts.fallbackReply ?? '收到，已记录',
    needReportCustomer: local?.notifyCustomer ? 1 : 0,
    reportCustomerTemplate: local?.notifyCustomer ? (local.customerTemplate ?? '') : '',
    needCustomerServiceIntervene: local?.csIntervene ? 1 : 0,
  }
}
