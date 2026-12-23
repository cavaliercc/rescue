import { parseIntList, type ReportCategory, type ReportScene } from '@/api/report'

/** 报备规则引擎 1000 轮随机抽样的覆盖率与冲突体检（纯函数，毫秒级运行于浏览器端） */

export interface ShadowedRuleInfo {
  scenePath: string
  branchSummary: string
  shadowedBy: string
}

export interface ReportRuleAuditResult {
  trials: number
  totalScenes: number
  enabledScenes: number
  uniqueGroups: number
  customerPoolSize: number
  /** 随机抽样 (客户 × 服务类型 × 场景组) 命中有效分支的比例（0~100） */
  hitRatePct: number
  /** 命中记录中触发「报备客户」的比例（0~100） */
  notifyCustomerPct: number
  /** 命中记录中触发「客服介入」的比例（0~100） */
  csIntervenePct: number
  /** 客户名录中至少能命中 1 条场景的客户占比（0~100） */
  coveredCustomerPct: number
  /** 录入类型命中分布 */
  inputTypeDist: Array<{ inputType: string; count: number; pct: number }>
  /** 被同组更高优先级分支遮蔽、实际几乎无法命中的规则 */
  shadowedRules: ShadowedRuleInfo[]
  /** 命中率最低的客户（最多列前 6 个） */
  coldOrgs: Array<{ orgId: number; hitRatePct: number }>
}

function branchPriority(mode: ReportScene['sourceMode']): number {
  if (mode === 'include') return 0
  if (mode === 'exclude') return 1
  return 2
}

function matchesBranch(scene: ReportScene, orgId: number, rescueType: number): boolean {
  if (!scene.enabled) return false
  const st = parseIntList(scene.serviceTypesJson)
  if (st.length > 0 && !st.includes(rescueType)) return false
  const orgs = parseIntList(scene.sourceOrgIdsJson)
  if (scene.sourceMode === 'include') return orgs.includes(orgId)
  if (scene.sourceMode === 'exclude') return !orgs.includes(orgId)
  return true
}

/** 复刻后端 ReportSceneService.resolveBranch 的分支裁决逻辑 */
function resolveBranchLocal(group: ReportScene[], orgId: number, rescueType: number): ReportScene | null {
  const candidates = group
    .filter((s) => matchesBranch(s, orgId, rescueType))
    .sort((a, b) => {
      const p = branchPriority(a.sourceMode) - branchPriority(b.sourceMode)
      if (p !== 0) return p
      return (a.sortNo ?? 0) - (b.sortNo ?? 0)
    })
  return candidates[0] ?? null
}

export function auditReportRulesMonteCarlo(
  scenes: ReportScene[],
  categories: ReportCategory[],
  customerIds: number[],
  trials = 1000,
): ReportRuleAuditResult {
  const catMap = new Map(categories.map((c) => [c.id, c]))
  const pathOf = (s: ReportScene) => {
    const l2 = catMap.get(s.categoryId)
    const l1 = l2?.parentId != null ? catMap.get(l2.parentId) : undefined
    return [l1?.name, l2?.name, s.name].filter(Boolean).join(' / ')
  }

  const enabledScenes = scenes.filter((s) => s.enabled)
  // 按 (categoryId, name) 聚合场景组
  const groups = new Map<string, ReportScene[]>()
  for (const s of enabledScenes) {
    const key = `${s.categoryId}\u0000${s.name}`
    const arr = groups.get(key) ?? []
    arr.push(s)
    groups.set(key, arr)
  }
  const groupList = [...groups.values()]
  const pool = customerIds.length ? [...new Set(customerIds)] : [1069, 134, 1016, 500]
  const serviceTypes = [0, 1] // 平台建单主要是 0 事故 / 1 故障

  let hits = 0
  let notifyHits = 0
  let csHits = 0
  const inputCounter = new Map<string, number>()
  const branchWinCount = new Map<number, number>()
  const orgTrialCount = new Map<number, number>()
  const orgHitCount = new Map<number, number>()

  if (groupList.length > 0) {
    for (let i = 0; i < trials; i++) {
      const orgId = pool[Math.floor(Math.random() * pool.length)]
      const rescueType = serviceTypes[Math.floor(Math.random() * serviceTypes.length)]
      const group = groupList[Math.floor(Math.random() * groupList.length)]
      orgTrialCount.set(orgId, (orgTrialCount.get(orgId) ?? 0) + 1)

      const winner = resolveBranchLocal(group, orgId, rescueType)
      if (winner) {
        hits++
        orgHitCount.set(orgId, (orgHitCount.get(orgId) ?? 0) + 1)
        if (winner.notifyCustomer) notifyHits++
        if (winner.csIntervene) csHits++
        inputCounter.set(winner.inputType, (inputCounter.get(winner.inputType) ?? 0) + 1)
        if (winner.id != null) branchWinCount.set(winner.id, (branchWinCount.get(winner.id) ?? 0) + 1)
      }
    }
  }

  // 检测静态/统计遮蔽（同组多条分支中，某条优先级更低且在全量客户抽样下从未胜出）
  const shadowedRules: ShadowedRuleInfo[] = []
  for (const group of groupList) {
    if (group.length < 2) continue
    const sorted = [...group].sort((a, b) => {
      const p = branchPriority(a.sourceMode) - branchPriority(b.sourceMode)
      return p !== 0 ? p : (a.sortNo ?? 0) - (b.sortNo ?? 0)
    })
    for (let idx = 1; idx < sorted.length; idx++) {
      const cur = sorted[idx]
      const prev = sorted[idx - 1]
      // 如果前一条覆盖全部客户且不限服务类型，后面的分支永远被遮蔽
      const prevAllSt = parseIntList(prev.serviceTypesJson).length === 0
      const sameScopeAll = prev.sourceMode === 'all' && prevAllSt
      const curNeverWon = cur.id != null && (branchWinCount.get(cur.id) ?? 0) === 0
      if (sameScopeAll || (prev.sourceMode === cur.sourceMode && curNeverWon && prevAllSt)) {
        shadowedRules.push({
          scenePath: pathOf(cur),
          branchSummary: `${cur.sourceMode} (sort=${cur.sortNo ?? 0})`,
          shadowedBy: `${prev.sourceMode} (sort=${prev.sortNo ?? 0})`,
        })
      }
    }
  }

  // 统计至少命中过 1 个场景的客户占比
  let coveredCustomers = 0
  for (const orgId of pool) {
    const hasAny = groupList.some((g) => resolveBranchLocal(g, orgId, 1) || resolveBranchLocal(g, orgId, 0))
    if (hasAny) coveredCustomers++
  }

  const coldOrgs = [...orgTrialCount.entries()]
    .filter(([, cnt]) => cnt >= 3)
    .map(([orgId, cnt]) => ({
      orgId,
      hitRatePct: Math.round(((orgHitCount.get(orgId) ?? 0) / cnt) * 100),
    }))
    .sort((a, b) => a.hitRatePct - b.hitRatePct)
    .slice(0, 6)

  const inputTypeDist = [...inputCounter.entries()]
    .map(([inputType, count]) => ({
      inputType,
      count,
      pct: hits > 0 ? Math.round((count / hits) * 100) : 0,
    }))
    .sort((a, b) => b.count - a.count)

  return {
    trials,
    totalScenes: scenes.length,
    enabledScenes: enabledScenes.length,
    uniqueGroups: groupList.length,
    customerPoolSize: pool.length,
    hitRatePct: trials > 0 ? Math.round((hits / trials) * 100) : 0,
    notifyCustomerPct: hits > 0 ? Math.round((notifyHits / hits) * 100) : 0,
    csIntervenePct: hits > 0 ? Math.round((csHits / hits) * 100) : 0,
    coveredCustomerPct: pool.length > 0 ? Math.round((coveredCustomers / pool.length) * 100) : 0,
    inputTypeDist,
    shadowedRules: shadowedRules.slice(0, 12),
    coldOrgs,
  }
}
