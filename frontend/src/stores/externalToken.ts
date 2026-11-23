import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { externalTokenApi, type ManualTokenRole, type ManualTokenStatus, type VerifyResult } from '@/api/externalToken'
import { taskApi } from '@/api/task'

/**
 * 坐席令牌换了（手动填写 / 清除）时在 window 上发的事件，detail 是新令牌（清除时为空串）。
 * 单任务模拟、订单发起等页面各自缓存了一份 esb_token 并会放进 X-Esb-Token 头——
 * 头里带的令牌比后端的手动令牌优先，所以这些页面要跟着换，不然一直拿旧令牌去撞平台。
 */
export const ESB_TOKEN_EVENT = 'esb-token-changed'

export function onEsbTokenChanged(handler: (token: string) => void): () => void {
  const listener = (e: Event) => handler((e as CustomEvent<string>).detail ?? '')
  window.addEventListener(ESB_TOKEN_EVENT, listener)
  return () => window.removeEventListener(ESB_TOKEN_EVENT, listener)
}

function broadcast(token: string) {
  try {
    if (token) localStorage.setItem('esb_token', token)
    else localStorage.removeItem('esb_token')
  } catch { /* 隐私模式等 */ }
  window.dispatchEvent(new CustomEvent(ESB_TOKEN_EVENT, { detail: token }))
}

/** 顶栏「令牌」按钮和设置弹窗共用的手动令牌状态 */
export const useExternalTokenStore = defineStore('externalToken', () => {
  const status = ref<ManualTokenStatus | null>(null)

  /** 顶栏指示：auto 自动登录 / manual 手动未校验 / ok 校验通过 / bad 被平台拒绝 */
  const indicator = computed<'auto' | 'manual' | 'ok' | 'bad'>(() => {
    const op = status.value?.operator
    if (!op?.set) return 'auto'
    if (op.rejectedAt && (!op.verifiedAt || op.rejectedAt > op.verifiedAt)) return 'bad'
    return op.verifiedAt ? 'ok' : 'manual'
  })

  async function load() {
    try {
      status.value = await externalTokenApi.status()
    } catch { /* 静默：后端没起来时顶栏保持原样 */ }
  }

  async function save(role: ManualTokenRole, token: string) {
    status.value = await externalTokenApi.save(role, token)
    if (role === 'operator') {
      // 后端会清洗粘贴进来的值（去引号 / esb-token: 前缀），以 /login 回的为准
      const res = await taskApi.autoLogin()
      broadcast(res.token)
    }
  }

  async function clear(role: ManualTokenRole) {
    status.value = await externalTokenApi.clear(role)
    if (role === 'operator') broadcast('')
  }

  async function verify(role: ManualTokenRole): Promise<VerifyResult> {
    const res = await externalTokenApi.verify(role)
    // 整个替换（通过后 rejectedAt 会被后端清掉，合并会把旧的留下来），只保留账号名
    if (status.value) status.value = { ...status.value, [role]: { ...res.status, account: status.value[role].account } }
    return res
  }

  return { status, indicator, load, save, clear, verify }
})
