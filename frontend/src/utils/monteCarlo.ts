import { parseIntList, type ReportCategory, type ReportScene } from '@/api/report'

/**
 * 蒙特卡洛模拟工具（纯函数，毫秒级运行于浏览器端）：
 * 1. estimateBatchWavesMonteCarlo — 批量任务波次耗时 P50/P90/P95 预演
 * 2. auditReportRulesMonteCarlo  — 报备规则引擎 1000 轮随机抽样覆盖率与冲突体检
 */

// ── 1. 批量任务波次耗时蒙特卡洛预演 ────────────────────────────────────────

export interface WaveEstimateInput {
  /** 每单里程（km）；无目的地时传随机终点里程 */
  distancesKm: number[]
  /** 并发技师人数（至少 1） */
  techCount: number
  /** 行驶速度（km/h） */
  speedKmh: number
  /** GPS 上报间隔（秒） */
  intervalSec: number
  /** 批量启动间隔（ms） */
  gapMs: number
  /** 是否开启自动技师流程 */
  autoTechnicianFlow: boolean
  /** 是否开启分步上传照片 */
  uploadPhotos: boolean
  /** 蒙特卡洛抽样轮数 */
  trials?: number
}

export interface WaveEstimateResult {
  trials: number
  orderCount: number
  techCount: number
  waves: number
  p50Sec: number
  p90Sec: number
  p95Sec: number
  maxSec: number
  /** 任一波次超过 1 小时（前端放弃阈值）的概率（0~1） */
  exceedHourProb: number
  /** 再增加 1 名技师预计可缩短的 P50 耗时比例（0~100%） */
  extraTechGainPct: number
}

/** Box-Muller 标准正态采样 */
function randNormal(): number {
  let u = 0
  let v = 0
  while (u === 0) u = Math.random()
  while (v === 0) v = Math.random()
  return Math.sqrt(-2.0 * Math.log(u)) * Math.cos(2.0 * Math.PI * v)
}

function clamp(val: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, val))
}

function simulateOnce(input: WaveEstimateInput, techCount: number): { totalSec: number; anyWaveOverHour: boolean } {
  const { distancesKm, speedKmh, intervalSec, gapMs, autoTechnicianFlow, uploadPhotos } = input
  const stepMeters = Math.max(10, (Math.max(5, speedKmh) / 3.6) * Math.max(5, intervalSec))
  const waveSize = Math.max(1, techCount)
  let totalSec = 0
  let anyWaveOverHour = false

  for (let start = 0; start < distancesKm.length; start += waveSize) {
    const slice = distancesKm.slice(start, start + waveSize)
    // 启动阶段串行查单 + 派单 + 规划路线 + gapMs
    const prepSec = slice.length * (Math.max(0, gapMs) / 1000 + 1.4 + Math.random() * 1.2)
    let waveRunMax = 0

    for (const km of slice) {
      const distMeters = Math.max(500, km * 1000)
      const ticks = Math.max(2, Math.ceil(distMeters / stepMeters))
      // 轨迹执行时间：受调度器轻微抖动、外部接口延迟影响（均值 1.03x，标准差 0.06）
      const jitter = clamp(1.03 + randNormal() * 0.06, 0.94, 1.25)
      let taskSec = ticks * intervalSec * jitter

      // 分步拍照门控：到场(3张) + 施救(4张)，每张 sleep 3s + 上传 0.6~1.5s，实测约 28~42s
      if (autoTechnicianFlow && uploadPhotos) {
        const photoCount = 6 + Math.floor(Math.random() * 3) // 6~8 张
        const perPhoto = clamp(3.8 + randNormal() * 0.55, 3.1, 6.0)
        const photoTotal = photoCount * perPhoto
        // 路线极短时，路线跑完后还要挂起等待照片传完；路线较长时，尾部施救照可能略微拖尾
        taskSec = Math.max(taskSec + (Math.random() < 0.35 ? photoTotal * 0.3 : 0), photoTotal + intervalSec)
      }

      // 8% 概率触发外部平台瞬时超时重试（+6~18s）
      if (Math.random() < 0.08) {
        taskSec += 6 + Math.random() * 12
      }

      if (taskSec > waveRunMax) waveRunMax = taskSec
    }

    // 5 秒轮询发现波次结束的平均等待（0~5s 均匀分布）
    const pollLag = Math.random() * 5
    const waveSec = prepSec + waveRunMax + pollLag
    if (waveSec > 3600) anyWaveOverHour = true
    totalSec += waveSec
  }

  return { totalSec, anyWaveOverHour }
}

function percentile(sorted: number[], p: number): number {
  if (!sorted.length) return 0
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.floor((sorted.length - 1) * p)))
  return Math.round(sorted[idx])
}

export function estimateBatchWavesMonteCarlo(input: WaveEstimateInput): WaveEstimateResult {
  const trials = Math.max(100, input.trials ?? 1000)
  const techCount = Math.max(1, input.techCount)
  const orderCount = input.distancesKm.length
  const waves = orderCount > 0 ? Math.ceil(orderCount / techCount) : 0

  if (orderCount === 0) {
    return {
      trials, orderCount: 0, techCount, waves: 0,
      p50Sec: 0, p90Sec: 0, p95Sec: 0, maxSec: 0, exceedHourProb: 0, extraTechGainPct: 0,
    }
  }

  const samples: number[] = []
  let overHour = 0
  for (let i = 0; i < trials; i++) {
    const r = simulateOnce(input, techCount)
    samples.push(r.totalSec)
    if (r.anyWaveOverHour) overHour++
  }
  samples.sort((a, b) => a - b)

  const p50Sec = percentile(samples, 0.5)
  const p90Sec = percentile(samples, 0.9)
  const p95Sec = percentile(samples, 0.95)
  const maxSec = Math.round(samples[samples.length - 1] ?? 0)

  // 对照实验：若再增加 1 名技师能快多少（仅在多波次时计算）
  let extraTechGainPct = 0
  if (waves > 1) {
    const plusSamples: number[] = []
    for (let i = 0; i < 200; i++) {
      plusSamples.push(simulateOnce(input, techCount + 1).totalSec)
    }
    plusSamples.sort((a, b) => a - b)
    const plusP50 = percentile(plusSamples, 0.5)
    if (p50Sec > 0 && plusP50 < p50Sec) {
      extraTechGainPct = Math.round(((p50Sec - plusP50) / p50Sec) * 100)
    }
  }

  return {
    trials,
    orderCount,
    techCount,
    waves,
    p50Sec,
    p90Sec,
    p95Sec,
    maxSec,
    exceedHourProb: overHour / trials,
    extraTechGainPct,
  }
}

// ── 2. 报备规则引擎蒙特卡洛覆盖率与冲突体检 ────────────────────────────────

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
