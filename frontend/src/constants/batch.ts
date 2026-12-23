import type { BatchItem } from '@/api/agent'
import type { PreEntry } from '@/api/multiOrder'

/** 批量模拟里一单的状态，AI助手的进度卡和多订单发起页共用 */
export const ITEM_LABEL: Record<BatchItem['state'], string> = {
  waiting: '排队中', starting: '启动中', running: '模拟中', done: '已跑完', failed: '失败', skipped: '已跳过',
}
export const ITEM_BADGE: Record<BatchItem['state'], string> = {
  waiting: 'rc-badge--idle', starting: 'rc-badge--paused', running: 'rc-badge--running',
  done: 'rc-badge--running', failed: 'rc-badge--danger', skipped: 'rc-badge--idle',
}
/** 预派单里一条（一单 × 一家公司）的状态 */
export const PRE_LABEL: Record<PreEntry['state'], string> = {
  todo: '待接单', queued: '排队中', sending: '接单中', ok: '已接单', fail: '没接上', left: '没提交',
}
export const PRE_BADGE: Record<PreEntry['state'], string> = {
  todo: 'rc-badge--idle', queued: 'rc-badge--idle', sending: 'rc-badge--paused', ok: 'rc-badge--running', fail: 'rc-badge--danger', left: 'rc-badge--idle',
}
/** 技师流程四步 */
export const FLOW = [
  { key: 'signed', label: '签收' },
  { key: 'arrived', label: '到达' },
  { key: 'started', label: '开始' },
  { key: 'completed', label: '完成' },
] as const

export function countText(c: Record<string, number>): string {
  return [
    c.done ? `跑完 ${c.done}` : '', c.running ? `模拟中 ${c.running}` : '', c.starting ? `启动中 ${c.starting}` : '',
    c.waiting ? `排队 ${c.waiting}` : '', c.failed ? `失败 ${c.failed}` : '', c.skipped ? `跳过 ${c.skipped}` : '',
  ].filter(Boolean).join('，')
}
