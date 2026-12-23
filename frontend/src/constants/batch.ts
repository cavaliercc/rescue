import type { BatchItem } from '@/api/agent'

/** 批量模拟里一单的状态，AI助手的进度卡和多订单发起页共用 */
export const ITEM_LABEL: Record<BatchItem['state'], string> = {
  waiting: '排队中', starting: '启动中', running: '模拟中', done: '已跑完', failed: '失败', skipped: '已跳过',
}
export const ITEM_BADGE: Record<BatchItem['state'], string> = {
  waiting: 'rc-badge--idle', starting: 'rc-badge--paused', running: 'rc-badge--running',
  done: 'rc-badge--running', failed: 'rc-badge--danger', skipped: 'rc-badge--idle',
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
