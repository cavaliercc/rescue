import { beforeEach, describe, expect, it, vi } from 'vitest'
import router from './index'

// 只看跳到哪，不加载真页面
const empty = vi.hoisted(() => () => ({ default: { render: () => null } }))
vi.mock('@/layouts/MainLayout.vue', empty)
vi.mock('@/views/welcome/WelcomeView.vue', empty)
vi.mock('@/views/dashboard/DashboardView.vue', empty)
vi.mock('@/views/task/MultiTaskDashboard.vue', empty)
vi.mock('@/views/order/OrderQueryView.vue', empty)

const go = async (path: string) => {
  await router.push(path).catch(() => {})
  return router.currentRoute.value.fullPath
}

describe('没登录', () => {
  it('去哪个页面都先到登录页，并记下要去的地方', async () => {
    await go('/order-query?status=22')
    expect(router.currentRoute.value.path).toBe('/welcome')
    expect(router.currentRoute.value.query.redirect).toBe('/order-query?status=22')
  })
})

describe('登录后', () => {
  beforeEach(() => { localStorage.setItem('token', 'jwt') })

  it('打开登录页：送去原来要去的页面，没有就去首页', async () => {
    expect(await go('/welcome?redirect=/order-query')).toBe('/order-query')
    expect(await go('/welcome?redirect=//evil.example')).toBe('/dashboard')
  })

  it('不存在的地址去首页', async () => {
    await go('/task')
    expect(await go('/no-such-page')).toBe('/dashboard')
  })
})

describe('重新部署后旧页面还开着', () => {
  const STALE = 'Failed to fetch dynamically imported module: http://x/assets/Old-1234.js'

  beforeEach(async () => {
    localStorage.setItem('token', 'jwt')
    vi.spyOn(window.location, 'assign').mockImplementation(() => {})
    vi.spyOn(console, 'error').mockImplementation(() => {})
    vi.useFakeTimers({ toFake: ['Date'] })
    router.addRoute({ path: '/gone', component: () => Promise.reject(new TypeError(STALE)) })
    router.addRoute({ path: '/broken', component: () => Promise.reject(new Error('别的错')) })
    await go('/task')
  })

  it('页面代码拉不到：整页打开目标地址；10 秒内只重载一次', async () => {
    await go('/gone?a=1')
    expect(window.location.assign).toHaveBeenCalledWith('/gone?a=1')
    await go('/gone')
    expect(window.location.assign).toHaveBeenCalledTimes(1)
    vi.advanceTimersByTime(11_000)
    await go('/gone')
    expect(window.location.assign).toHaveBeenCalledTimes(2)
  })

  it('别的错误不重载', async () => {
    await go('/broken')
    expect(window.location.assign).not.toHaveBeenCalled()
  })

  it('已打开的页面里再拉代码失败，也重载', () => {
    const event = new Event('vite:preloadError', { cancelable: true })
    window.dispatchEvent(event)
    expect(window.location.assign).toHaveBeenCalledWith(window.location.href)
    expect(event.defaultPrevented).toBe(true)
  })
})
