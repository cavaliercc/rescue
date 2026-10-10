import { INPUT_TYPES, type InputType, type ReportScene } from '@/api/report'

/**
 * 本地报备场景的「随机规则」规划（LocalRandomizeDialog 用），纯函数，不碰接口。
 * 保证：录入类型每种至少一个、报备客户「是 / 否」都有（场景数够的话）；
 * 客户按「一副牌」发，尽量让名录里每家都被用到。
 */

export type RandomField = 'customers' | 'inputType' | 'notify' | 'cs'

export interface RandomPlanOptions {
  fields: RandomField[]
  minCount: number
  maxCount: number
  /** 每个场景都带上的客户 */
  mustInclude: number[]
}

export interface RandomChange {
  scene: ReportScene
  orgIds?: number[]
  inputType?: InputType
  notify?: boolean
  cs?: boolean
}

export function shuffle<T>(list: T[]): T[] {
  for (let i = list.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1))
    ;[list[i], list[j]] = [list[j], list[i]]
  }
  return list
}

/** n 个取值：每个候选至少出现一次（n 够的话），其余随机，再整体打乱 */
export function covering<T>(values: T[], n: number): T[] {
  const out = shuffle([...values]).slice(0, n)
  while (out.length < n) out.push(values[Math.floor(Math.random() * values.length)])
  return shuffle(out)
}

function randInt(min: number, max: number) {
  return min + Math.floor(Math.random() * (max - min + 1))
}

export function planRandomRules(scenes: ReportScene[], customerIds: number[], opts: RandomPlanOptions): RandomChange[] {
  const n = scenes.length
  const fields = new Set(opts.fields)
  const must = [...new Set(opts.mustInclude)]
  const pool = [...new Set(customerIds)].filter((id) => !must.includes(id))

  // 客户按「一副牌」发：抽完一轮再洗，避免扎堆在几家上
  let deck: number[] = []
  const draw = (taken: Set<number>): number | undefined => {
    for (let round = 0; round < 2; round++) {
      if (!deck.length) deck = shuffle([...pool])
      const i = deck.findIndex((id) => !taken.has(id))
      if (i >= 0) return deck.splice(i, 1)[0]
      deck = []
    }
    return undefined
  }

  const inputs = fields.has('inputType') ? covering(INPUT_TYPES.map((t) => t.value), n) : []
  const finalInput = (i: number) => (fields.has('inputType') ? inputs[i] : scenes[i].inputType)
  // 录入类型是「报备客户」的场景必须报备客户；「是 / 否」的覆盖放在其余场景上保证
  const freeIdx = scenes.map((_, i) => i).filter((i) => finalInput(i) !== 'customer')
  const freeNotify = covering([true, false], freeIdx.length)
  const notifyOf = new Map(freeIdx.map((i, k) => [i, freeNotify[k]]))
  const cs = fields.has('cs') ? covering([true, false], n) : []

  return scenes.map((scene, i) => {
    const change: RandomChange = { scene }
    if (fields.has('customers')) {
      const want = Math.max(randInt(opts.minCount, opts.maxCount), must.length)
      const ids = [...must]
      const taken = new Set(ids)
      while (ids.length < want) {
        const id = draw(taken)
        if (id === undefined) break
        ids.push(id)
        taken.add(id)
      }
      change.orgIds = ids
    }
    if (fields.has('inputType')) change.inputType = inputs[i]
    if (fields.has('notify')) change.notify = finalInput(i) === 'customer' ? true : (notifyOf.get(i) ?? false)
    if (fields.has('cs')) change.cs = cs[i]
    return change
  })
}

/** 把一条规划落成要提交的场景 */
export function applyChange(c: RandomChange): ReportScene {
  const body: ReportScene = { ...c.scene }
  if (c.orgIds) {
    body.sourceMode = 'include'
    body.sourceOrgIdsJson = JSON.stringify(c.orgIds)
  }
  if (c.inputType) body.inputType = c.inputType
  if (c.notify !== undefined) body.notifyCustomer = c.notify
  if (c.cs !== undefined) body.csIntervene = c.cs
  return body
}
