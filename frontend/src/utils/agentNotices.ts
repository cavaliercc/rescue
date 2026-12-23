import { ElNotification } from 'element-plus'
import type { Router } from 'vue-router'
import { agentApi, AgentAuthError, type AgentNotice } from '@/api/agent'

/**
 * 后台做完的事（后台结算、批量模拟跑完、多订单发完、报备跑完）主动提醒：MainLayout 挂上后每 30 s 拉一次 /api/agent/notices，
 * 有新的就在右上角弹一条（点一下去发起它的页面），AI助手发起的同时发 `agent-notice` 事件，AI助手页开着时把它记进对话。
 * 上次拉到的位置和看过的 id 存 localStorage：多开几个标签页也只弹一次，刷新后不会把旧的再弹一遍。
 */
const AFTER_KEY = 'agentNoticeAfter'
const SEEN_KEY = 'agentNoticeSeen'
const EVERY_MS = 30_000
export const NOTICE_EVENT = 'agent-notice'

let timer = 0
let stopped = true

function readSeen(): string[] {
  try {
    return JSON.parse(localStorage.getItem(SEEN_KEY) || '[]')
  } catch {
    return []
  }
}

/** 记下这条看过了；别的标签页已经弹过就返回 false */
function claim(id: string): boolean {
  const seen = readSeen()
  if (seen.includes(id)) return false
  localStorage.setItem(SEEN_KEY, JSON.stringify([...seen, id].slice(-100)))
  return true
}

/** 不是 AI助手发起的，标题以页面名开头（后端 MultiOrderService.LABELS、ReportRunService.LABELS） */
const PAGES: Array<[title: string, path: string]> = [
  ['多订单发起', '/order-multi'],
  ['多任务预派单', '/order-predispatch'],
  ['报备用例批量', '/report-batch'],
  ['新增报备', '/report-add'],
]

function show(n: AgentNotice, router: Router) {
  const page = PAGES.find(([title]) => n.title.startsWith(title))?.[1]
  // 正看着那个页面：进度和结果都在眼前，不用再弹
  if (page && router.currentRoute.value.path === page && !document.hidden) return
  const target = page ?? '/agent'
  ElNotification({
    title: n.status === 'done' ? '后台完成' : n.status === 'partial' ? '跑完，有未通过' : n.status === 'failed' ? '后台失败' : '后台已撤销',
    message: `${n.title}\n${n.text}`,
    type: n.status === 'done' ? 'success' : n.status === 'partial' ? 'warning' : n.status === 'failed' ? 'error' : 'info',
    duration: n.status === 'failed' || n.status === 'partial' ? 0 : 15_000,
    customClass: 'agent-notice',
    onClick: () => {
      if (router.currentRoute.value.path !== target) router.push(target)
    },
  })
  if (!page) window.dispatchEvent(new CustomEvent<AgentNotice>(NOTICE_EVENT, { detail: n }))
}

async function poll(router: Router) {
  if (stopped || !localStorage.getItem('token')) return
  const saved = Number(localStorage.getItem(AFTER_KEY)) || undefined
  try {
    const res = await agentApi.notices(saved)
    for (const n of res.items) if (claim(n.id)) show(n, router)
    // 别的标签页可能已经往前推了，只往前不往后
    const latest = Number(localStorage.getItem(AFTER_KEY)) || 0
    if (res.now > latest) localStorage.setItem(AFTER_KEY, String(res.now))
  } catch (e) {
    if (e instanceof AgentAuthError) return // 登录过期：等重新登录后的下一轮
    // 网络抖动 / 后端重启：下一轮再试，不打扰用户
  }
}

export function startAgentNotices(router: Router) {
  if (!stopped) return
  stopped = false
  poll(router)
  timer = window.setInterval(() => poll(router), EVERY_MS)
}

export function stopAgentNotices() {
  stopped = true
  window.clearInterval(timer)
}
