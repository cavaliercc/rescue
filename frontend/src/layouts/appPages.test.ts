import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { Component } from 'vue'
import { backend, button, click, HttpFailure, onPhone, open, Refused, router, screen, toasts, wait } from '@/test/page'
import appRouter from '@/router'
import MainLayout from '@/layouts/MainLayout.vue'
import WelcomeView from '@/views/welcome/WelcomeView.vue'

vi.unmock('element-plus')

/** 主界面里的每个页面 */
const PAGES = appRouter.getRoutes().filter((r) => r.meta.title)

describe('每个页面', () => {
  it.each(PAGES.map((p) => [p.meta.title as string, p] as const))('%s：后端没开也能打开，控制台不报错', async (_, page) => {
    backend.on('GET *', new Refused('后端没开'))
    backend.on('POST *', new Refused('后端没开'))
    const load = page.components!.default as unknown as () => Promise<{ default: Component }>
    await open((await load()).default, { at: page.path })
    await wait(6000)
    expect(screen().length).toBeGreaterThan(30)
  })
})

describe('主界面', () => {
  beforeEach(() => {
    backend.on('GET /api/external/auth/manual-token', { operator: { set: false } })
    backend.on('GET /api/agent/notices', { now: 1, items: [] })
  })
  const items = () => [...document.querySelectorAll<HTMLElement>('.el-menu-item')]

  it('菜单和页面一一对应，每一项都有图标', async () => {
    await open(MainLayout, { at: '/dashboard' })
    const paths: string[] = []
    for (const item of items()) {
      expect(item.querySelector('svg'), `「${item.textContent}」没有图标，要在 icons.ts 里登记`).toBeTruthy()
      await click(item)
      paths.push(router.currentRoute.value.path)
    }
    expect(paths.sort()).toEqual(PAGES.map((p) => p.path).sort())
  })

  it('手动令牌被平台拒绝：顶栏变成「令牌失效」', async () => {
    await open(MainLayout, { at: '/dashboard' })
    expect(document.querySelector('.topbar-token')!.textContent).toContain('令牌')
    backend.on('GET /api/external/auth/manual-token', { operator: { set: true, rejectedAt: '2026-12-24 10:00:00' } })
    await wait(60_000)
    expect(document.querySelector('.topbar-token')!.textContent).toContain('令牌失效')
  })

  it('手机上：选了菜单就收起来', async () => {
    onPhone()
    await open(MainLayout, { at: '/dashboard' })
    await click(document.querySelector('.topbar-toggle')!)
    expect(document.querySelector('.sidebar')!.classList).toContain('is-open')
    await click(items().find((i) => i.textContent!.includes('订单查询'))!)
    expect(document.querySelector('.sidebar')!.classList).not.toContain('is-open')
  })

  it('关掉正在看的标签：换到旁边那个', async () => {
    await open(MainLayout, { at: '/dashboard' })
    await router.push('/task')
    await router.push('/order')
    await wait(50)
    await click([...document.querySelectorAll('.app-tabs .is-icon-close')].at(-1)!)
    expect(router.currentRoute.value.path).toBe('/task')
  })

  it('退出登录：清掉登录信息', async () => {
    await open(MainLayout, { at: '/dashboard' })
    await click('退出登录')
    expect(localStorage.getItem('token')).toBeNull()
    expect(router.currentRoute.value.path).toBe('/welcome')
  })
})

describe('登录页', () => {
  const LOGIN = 'POST /api/auth/login'
  const fill = async (id: string, value: string) => {
    const el = document.querySelector<HTMLInputElement>(id)!
    el.value = value
    el.dispatchEvent(new Event('input'))
    await wait()
  }
  const login = async (name = ' admin ', password = 'pw') => {
    await fill('#login-username', name)
    await fill('#login-password', password)
    document.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }))
    await wait(100)
  }
  const error = () => document.querySelector('#login-error')!.textContent
  beforeEach(() => localStorage.clear())

  it('登录成功：记住用户名，回到原来要去的页面', async () => {
    backend.on(LOGIN, { token: 'new', username: 'admin' })
    await open(WelcomeView, { at: '/welcome?expired=1&redirect=/order-query' })
    expect(screen()).toContain('登录已过期')
    await login()
    expect(backend.last(LOGIN).data).toEqual({ username: 'admin', password: 'pw' })
    expect(localStorage.getItem('token')).toBe('new')
    expect(localStorage.getItem('lastUsername')).toBe('admin')
    expect(router.currentRoute.value.path).toBe('/order-query')
  })

  it('不跳到站外地址', async () => {
    backend.on(LOGIN, { token: 'new', username: 'admin' })
    await open(WelcomeView, { at: '/welcome?redirect=//evil.example' })
    await login()
    expect(router.currentRoute.value.path).toBe('/dashboard')
  })

  it('没填密码不发请求', async () => {
    await open(WelcomeView, { at: '/welcome' })
    await login('admin', '')
    expect(error()).toBe('请输入密码')
    expect(backend.all).toHaveLength(0)
  })

  it.each([
    ['密码错', new Refused('用户名或密码错误，还能试 4 次'), '用户名或密码错误，还能试 4 次'],
    ['后端在重启', new HttpFailure(502), '服务暂时不可用，请稍后再试'],
  ])('%s：原因写在按钮上方，不另外弹提示，还能再试', async (_, reply, text) => {
    backend.on(LOGIN, reply)
    await open(WelcomeView, { at: '/welcome' })
    await login()
    expect(error()).toBe(text)
    expect(toasts()).toEqual([])
    expect(button(/进入系统/)!.disabled).toBe(false)
    expect(localStorage.getItem('token')).toBeNull()
  })
})
