/**
 * 封面「救援调度网络」的纯逻辑：生成路网、规划路线、推进车辆。不碰 DOM / WebGL。
 * 坐标是一张俯视地图平面，透视投影见 project()，与 RescueNetCanvas 的顶点着色器同一公式。
 */
export interface Pt { x: number; y: number }
interface Edge { to: number; cost: number }

/** 地图平面的纵向范围（近 → 远） */
export const Y_NEAR = -0.95
export const Y_FAR = 1.75
/** 透视强度：越大远处收得越窄 */
export const TILT = 0.38

const CELL = 0.2
const TRAIL = 0.5
/** 车辆行驶速度（平面单位 / 秒），封面轨迹的快慢就看这个 */
const SPEED = 0.18
const WAIT_S = 1.1
const REST_S = 1.6

/** 平面坐标 → 裁剪坐标（-1..1） */
export function project(p: Pt, aspect: number): Pt {
  const w = 1 + TILT * p.y
  return { x: p.x / (aspect * w), y: p.y / w }
}

/** 低频扭曲，让方格路网带上自然的弯道 */
function warp(x: number, y: number): Pt {
  return {
    x: x + 0.07 * Math.sin(y * 2.3 + 0.8) + 0.035 * Math.sin(x * 3.1 + y * 1.7),
    y: y + 0.06 * Math.sin(x * 1.9 + 2.1) + 0.03 * Math.cos(x * 3.7 - y * 2.2),
  }
}

export class RoadNet {
  readonly nodes: Pt[] = []
  readonly links: Edge[][] = []
  /** 路面粒子：x, y, 亮度, 随机相位 */
  readonly dust: Float32Array

  constructor(aspect: number, spacing: number) {
    const half = aspect * (1 + TILT * Y_FAR) + CELL
    const cols = Math.ceil((half * 2) / CELL) + 1
    const rows = Math.ceil((Y_FAR - Y_NEAR) / CELL) + 1
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const jitter = () => (Math.random() - 0.5) * CELL * 0.42
        this.nodes.push({ x: -half + c * CELL + jitter(), y: Y_NEAR + r * CELL + jitter() })
        this.links.push([])
      }
    }
    const dust: number[] = []
    const join = (a: number, b: number, main: boolean) => {
      // 主干道全部保留以保证大体连通；支路随机断开一部分，避免规整的棋盘格
      if (!main && Math.random() < 0.3) return
      const p = this.nodes[a]
      const q = this.nodes[b]
      const len = Math.hypot(q.x - p.x, q.y - p.y)
      const cost = len * (main ? 0.6 : 1)
      this.links[a].push({ to: b, cost })
      this.links[b].push({ to: a, cost })
      const n = Math.round(len / (main ? spacing * 0.55 : spacing))
      for (let i = 0; i < n; i++) {
        const t = (i + Math.random() * 0.5) / n
        const spread = main ? 0.007 : 0.003
        const pt = warp(p.x + (q.x - p.x) * t, p.y + (q.y - p.y) * t)
        dust.push(
          pt.x + (Math.random() - 0.5) * spread,
          pt.y + (Math.random() - 0.5) * spread,
          (main ? 1 : 0.5) * (0.65 + Math.random() * 0.4),
          Math.random(),
        )
      }
    }
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const i = r * cols + c
        if (c + 1 < cols) join(i, i + 1, r % 3 === 1)
        if (r + 1 < rows) join(i, i + cols, c % 4 === 1)
      }
    }
    this.dust = new Float32Array(dust)
  }

  /** 最短路（节点只有几百个，线性扫描足够），返回等距采样后的折线；不连通返回 null */
  route(from: number, to: number, step = 0.012): Pt[] | null {
    const n = this.nodes.length
    const dist = new Float64Array(n).fill(Infinity)
    const prev = new Int32Array(n).fill(-1)
    const done = new Uint8Array(n)
    dist[from] = 0
    for (;;) {
      let u = -1
      for (let i = 0; i < n; i++) if (!done[i] && dist[i] < Infinity && (u < 0 || dist[i] < dist[u])) u = i
      if (u < 0) return null
      if (u === to) break
      done[u] = 1
      for (const e of this.links[u]) {
        const d = dist[u] + e.cost
        if (d < dist[e.to]) {
          dist[e.to] = d
          prev[e.to] = u
        }
      }
    }
    const ids: number[] = []
    for (let u = to; u >= 0; u = prev[u]) ids.unshift(u)
    const out: Pt[] = []
    for (let k = 1; k < ids.length; k++) {
      const p = this.nodes[ids[k - 1]]
      const q = this.nodes[ids[k]]
      const m = Math.max(1, Math.round(Math.hypot(q.x - p.x, q.y - p.y) / step))
      for (let i = 0; i < m; i++) out.push(warp(p.x + ((q.x - p.x) * i) / m, p.y + ((q.y - p.y) * i) / m))
    }
    const end = this.nodes[to]
    out.push(warp(end.x, end.y))
    return out
  }

  at(i: number): Pt {
    return warp(this.nodes[i].x, this.nodes[i].y)
  }
}

export interface Vehicle {
  node: number
  path: Pt[]
  /** 已走过的采样点数（小数） */
  head: number
  phase: 'wait' | 'drive' | 'rest'
  clock: number
}

const STEP = 0.012
export const TRAIL_POINTS = Math.round(TRAIL / STEP)

/** 一组车辆：等待派单 → 驶向救援点 → 到达后停留 → 从原地接下一单 */
export class Fleet {
  readonly vehicles: Vehicle[] = []

  constructor(
    private net: RoadNet,
    count: number,
    /** 该平面坐标是否适合当救援点（在画面内、没被文字和登录卡片挡住） */
    private isOpen: (p: Pt) => boolean,
    private onArrive: (p: Pt) => void,
  ) {
    const open = this.openNodes()
    for (let i = 0; i < count; i++) {
      const v: Vehicle = { node: open[Math.floor(Math.random() * open.length)], path: [], head: 0, phase: 'wait', clock: 0 }
      if (!this.dispatch(v)) continue
      // 开场就有车在半路上，不用等第一单
      v.phase = 'drive'
      v.head = Math.random() * 0.6 * v.path.length
      this.vehicles.push(v)
    }
  }

  private openNodes(): number[] {
    const ids = this.net.nodes.map((_, i) => i)
    const open = ids.filter((i) => this.net.links[i].length > 0 && this.isOpen(this.net.at(i)))
    return open.length > 1 ? open : ids
  }

  private dispatch(v: Vehicle): boolean {
    const here = this.net.at(v.node)
    const others = this.openNodes().filter((i) => i !== v.node)
    const far = others.filter((i) => {
      const p = this.net.at(i)
      const d = Math.hypot(p.x - here.x, p.y - here.y)
      return d > 0.6 && d < 2.2
    })
    const pool = far.length ? far : others
    for (let tries = 0; tries < 8; tries++) {
      const to = pool[Math.floor(Math.random() * pool.length)]
      const path = this.net.route(v.node, to, STEP)
      if (!path || path.length < 2) continue
      Object.assign(v, { path, node: to, head: 0, phase: 'wait', clock: 0 })
      return true
    }
    return false
  }

  step(dt: number) {
    for (const v of this.vehicles) {
      v.clock += dt
      if (v.phase === 'wait') {
        if (v.clock > WAIT_S) v.phase = 'drive'
      } else if (v.phase === 'drive') {
        // 起步和到达前减速
        const left = v.path.length - 1 - v.head
        const ease = Math.min(1, 0.25 + v.head / 25, 0.2 + left / 25)
        v.head += (SPEED / STEP) * ease * dt
        if (v.head >= v.path.length - 1) {
          v.head = v.path.length - 1
          v.phase = 'rest'
          v.clock = 0
          this.onArrive(v.path[v.path.length - 1])
        }
      } else if (v.clock > REST_S && !this.dispatch(v)) {
        v.clock = 0
      }
    }
  }
}
