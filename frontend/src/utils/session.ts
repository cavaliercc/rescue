import router from '@/router'
import { useAuthStore } from '@/stores/auth'

export function authToken(): string {
  return localStorage.getItem('token') || ''
}

let changingToken = false

/** 改密码期间旧令牌已作废、新令牌还没拿到，这一小段里轮询收到的 401 不算登录过期 */
export async function whileChangingToken<T>(change: () => Promise<T>): Promise<T> {
  changingToken = true
  try {
    return await change()
  } finally {
    changingToken = false
  }
}

/**
 * 后端回 401：清掉登录状态，跳到登录页并记下当前页面。
 * usedToken 是那次请求带的令牌，和现在的不一样就不处理：同时发出的几个请求只跳一次，
 * 也不会让重新登录前发出的旧请求把刚登录的人又踢出去。
 */
export function sessionExpired(usedToken: string) {
  if (changingToken || usedToken !== authToken()) return
  const current = router.currentRoute.value
  if (current.path === '/welcome') return
  useAuthStore().logout()
  void router.push({ path: '/welcome', query: { expired: '1', redirect: current.fullPath } })
}
