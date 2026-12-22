import router from '@/router'
import { useAuthStore } from '@/stores/auth'

export function authToken(): string {
  return localStorage.getItem('token') || ''
}

/**
 * 后端回 401：清掉登录状态，跳到登录页并记下当前页面。
 * usedToken 是那次请求带的令牌，和现在的不一样就不处理：同时发出的几个请求只跳一次，
 * 也不会让重新登录前发出的旧请求把刚登录的人又踢出去。
 */
export function sessionExpired(usedToken: string) {
  if (usedToken !== authToken()) return
  const current = router.currentRoute.value
  if (current.path === '/welcome') return
  useAuthStore().logout()
  void router.push({ path: '/welcome', query: { expired: '1', redirect: current.fullPath } })
}
