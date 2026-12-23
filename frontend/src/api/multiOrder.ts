import http from './http'
import type { BatchItem, BatchStatus } from './agent'
import type { PreDispatchEntry } from './preDispatch'
import type { CreateOrderRequest } from '@/types/task'

/**
 * 多订单发起 / 多任务预派单的待发列表（后端 `com.rescue.multiorder`）：存在服务器上，发单和模拟都在后台跑，
 * 刷新、关页面、换设备都不影响。
 */
export type OrderPage = 'order' | 'predispatch'

/** 跟着单走的建单条件 */
export interface OrderCond {
  caseFromOrgId?: number
  autoAssignToOrgId?: number
  rescueType: number
  rescueCategory: number
  malfunctionDesc?: string
  remark?: string
  carKindCode?: string
  seatCount?: number
}

/** 列表里的一行。后端只认 key / status / caseId / message，其余原样存取 */
export interface OrderRow {
  key: string
  /** 由订单号加进来的已有订单，不参与发单 */
  imported?: boolean
  status: 'pending' | 'sending' | 'ok' | 'fail'
  caseId: string
  message: string
  /** 提交时间（后端记的，同一次提交的都一样） */
  sentAt?: string
  cond?: OrderCond
  vehNo: string
  userName: string
  userPhone: string
  rescueAddress: string
  rescueCountyCode: string
  rescueLon: string
  rescueLat: string
  expdestAddress: string
  expdestCountyCode: string
  expdestLon: string
  expdestLat: string
  distanceKm: number
  /** 多任务预派单：各公司最近一次的结果 */
  pre?: PreDispatchEntry[]
}

/** 一次后台发单 */
export interface SendJob {
  state: 'running' | 'stopping' | 'finished'
  total: number
  done: number
  ok: number
  fail: number
  /** 没发完就停的原因 */
  message: string | null
  startedAt: string
  finishedAt: string | null
}

export type SimBatch = Omit<BatchStatus, 'items'> & {
  /** 还在检查订单、分技师 */
  preparing?: boolean
  notes?: string[]
}

/** 不是从这个列表发起、但正在跑的批次（同一时间只能跑一批） */
export interface OtherBatch {
  batchId: string
  owner: string | null
  /** 发起的页面；AI助手发起的是 null */
  source: string | null
  total: number
}

export interface OrderListView {
  rev: number
  /** 行没变（和 since 一样）时不带 */
  rows?: OrderRow[]
  job: SendJob | null
  /** 订单号 → 最近一次模拟 */
  sim: Record<string, BatchItem>
  simBatch?: SimBatch
  otherBatch?: OtherBatch
  /** 列表在别处改过，这次没有写进去 */
  conflict?: boolean
}

export interface TechOption {
  key: string
  name: string
  /** 有 App 账号；没有的由客服代点，平台上看不到轨迹 */
  app: boolean
  orgId: number
  /** 默认救援公司的人 */
  own: boolean
  busyWith: string[]
  banned: boolean
}

export interface SimulateRequest {
  caseIds: string[]
  techs: string[]
  rescueOrgId?: number
  speedKmh: number
  intervalSeconds: number
  randomDestKm: number
  autoTechnicianFlow: boolean
  uploadPhotos: boolean
  options: {
    dispatchCategory?: number
    vehId?: string
    companyName?: string
    estArrDur?: number
    takeBack: boolean
    report?: Record<string, unknown>
  }
}

const BASE = '/api/multi-order'

async function data<T>(p: Promise<unknown>): Promise<T> {
  return ((await p) as { data: T }).data
}

export const multiOrderApi = {
  view: (page: OrderPage, since?: number) =>
    data<OrderListView>(http.get(`${BASE}/${page}`, { params: { since }, silent: true })),
  save: (page: OrderPage, rev: number, rows: OrderRow[]) =>
    data<OrderListView>(http.put(`${BASE}/${page}`, { rev, rows }, { silent: true, timeout: 20_000 })),
  send: (page: OrderPage, body: { rev: number; rows: OrderRow[]; bodies: Record<string, CreateOrderRequest>; intervalMs: number }) =>
    data<OrderListView>(http.post(`${BASE}/${page}/send`, body, { timeout: 20_000 })),
  stop: (page: OrderPage) => data<OrderListView>(http.post(`${BASE}/${page}/stop`)),
  simulate: (page: OrderPage, body: SimulateRequest) =>
    data<OrderListView>(http.post(`${BASE}/${page}/simulate`, body)),
  /** 第一次要登录几个技师账号，可能要几秒 */
  techs: () => data<TechOption[]>(http.get(`${BASE}/techs`, { silent: true, timeout: 60_000 })),
}
