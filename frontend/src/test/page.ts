import { afterEach, beforeEach, expect, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { AxiosError, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { createPinia } from 'pinia'
import type { Component } from 'vue'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import http from '@/api/http'
import { registerIcons } from '@/icons'

/**
 * 整页测试的公共部分：挂真页面和真的 Element Plus，只把后端换成假的。
 * 假后端拦在 axios 最底层，地址、参数、内容都按真的发出去的样子核对；没打桩的请求会让测试失败。
 * 用它的测试文件自己写一行 vi.unmock('element-plus')（要被提升到最前面，放不进这里）。
 */

export interface Sent {
  method: string
  url: string
  params: Record<string, any>
  data: any
  headers: Record<string, string>
  timeout?: number
}
type Reply = object | null | ((req: Sent, match: RegExpMatchArray) => unknown)

/** 假后端回 HTTP 错误（登录过期、网关挂了）；data 是后端自己写的错误内容 */
export class HttpFailure {
  constructor(public status: number, public msg = '') {}
}
/** 后端正常回了，但 code 不是 200 */
export class Refused {
  constructor(public msg: string, public code = 500) {}
}

// 表单没填对时，校验库自己会往控制台打一份，不算页面出错
Object.assign(globalThis, { ASYNC_VALIDATOR_NO_WARNING: 1 })

let routes: Array<{ method: string; url: RegExp; reply: Reply }> = []
let missed: string[] = []

const sent: Sent[] = []

export const backend = {
  /** `on('GET /api/x/:id', 回的 data)`；后写的盖过先写的。回函数就每次现算，可以返回 Promise 拖住不回 */
  on(route: string, reply: Reply) {
    const [method, path] = route.split(' ')
    const url = new RegExp(`^${path.replace(/[.*+?^${}()|[\]\\]/g, '\\$&').replace(/:\w+/g, '([^/]+)').replace(/\\\*/g, '.*')}$`)
    routes.unshift({ method, url, reply })
  },
  /** 发出去过的请求，按先后 */
  sent(route: string): Sent[] {
    const [method, path] = route.split(' ')
    return sent.filter((s) => s.method === method && s.url === path)
  },
  last(route: string): Sent {
    const all = backend.sent(route)
    expect(all.length, `没有发过 ${route}，发过的：${sent.map((s) => `${s.method} ${s.url}`).join('，')}`).toBeGreaterThan(0)
    return all.at(-1)!
  },
  all: sent,
}

function parse(data: unknown) {
  if (typeof data !== 'string') return data
  try {
    return JSON.parse(data)
  } catch {
    return data
  }
}

async function adapter(config: InternalAxiosRequestConfig): Promise<AxiosResponse> {
  const [url, query = ''] = (config.url ?? '').split('?')
  const req: Sent = {
    method: (config.method ?? 'get').toUpperCase(),
    url,
    params: { ...Object.fromEntries(new URLSearchParams(query)), ...config.params },
    data: parse(config.data),
    timeout: config.timeout,
    headers: Object.fromEntries(Object.entries(config.headers.toJSON()).map(([k, v]) => [k, String(v)])),
  }
  sent.push(req)
  const hit = routes.find((r) => r.method === req.method && r.url.test(url))
  if (!hit) {
    missed.push(`${req.method} ${url}`)
    throw new AxiosError(`没有打桩：${req.method} ${url}`, 'ERR_NETWORK', config)
  }
  const reply = await (typeof hit.reply === 'function' ? hit.reply(req, url.match(hit.url)!) : hit.reply)
  const status = reply instanceof HttpFailure ? reply.status : 200
  const data = reply instanceof HttpFailure ? { code: status, msg: reply.msg }
    : reply instanceof Refused ? { code: reply.code, msg: reply.msg }
      // 复制一份：页面改了收到的数据，不能连假后端手里的一起改掉
      : { code: 200, msg: 'ok', data: reply === undefined ? null : structuredClone(reply) }
  const res = { data, status, statusText: '', headers: {}, config } as AxiosResponse
  if (status >= 400) throw new AxiosError(`HTTP ${status}`, 'ERR_BAD_RESPONSE', config, null, res)
  return res
}

/** 拖着不回的请求：先 `const slow = hold()`，回 `slow.promise`，想放行时 `slow.resolve(x)` */
export function hold<T = unknown>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => { resolve = r })
  return { promise, resolve }
}

// ── 页面 ──

let page: VueWrapper | undefined
export let router: Router

/** 画布和地图在测试环境里画不出来，内容也不归页面管 */
const STUBS = { MapPicker: true, CanvasProgress: true, RescueNetCanvas: true }

export async function open(view: Component, { at = '/', props = {} }: { at?: string; props?: Record<string, unknown> } = {}) {
  router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:rest(.*)*', component: { render: () => null } }] })
  await router.push(at)
  page = mount(view, { props, attachTo: document.body, global: { plugins: [[ElementPlus, { locale: zhCn }], registerIcons, createPinia(), router], stubs: STUBS } })
  await wait(50)
  return page
}

export async function wait(ms = 0) {
  await vi.advanceTimersByTimeAsync(ms)
  await flushPromises()
}

const visible = (el: Element) => {
  for (let e: Element | null = el; e; e = e.parentElement) if ((e as HTMLElement).style?.display === 'none') return false
  return true
}
const textOf = (el: Element) => (el.textContent ?? '').replace(/\s+/g, ' ').trim()
const all = (selector: string, within: ParentNode = document) => [...within.querySelectorAll<HTMLElement>(selector)].filter(visible)

/** 整个页面（含弹窗、提示）上看得见的字 */
export const screen = (within: Element = document.body): string => {
  const out: string[] = []
  const walk = (n: Node) => {
    if (n.nodeType === Node.TEXT_NODE) out.push(n.textContent ?? '')
    else if (n instanceof HTMLElement ? n.style.display !== 'none' : n.nodeType === Node.ELEMENT_NODE) n.childNodes.forEach(walk)
  }
  walk(within)
  return out.join(' ').replace(/\s+/g, ' ').trim()
}

/** 按字找按钮；写正则可以只认一部分 */
export function button(text: string | RegExp, within: ParentNode = document): HTMLButtonElement | undefined {
  return all('button', within).find((b) => (typeof text === 'string' ? textOf(b) === text : text.test(textOf(b)))) as HTMLButtonElement
}

export async function click(target: string | RegExp | Element, within: ParentNode = document) {
  const el = target instanceof Element ? target : button(target, within)
  if (!el) throw new Error(`没有「${target}」按钮，有的：${all('button', within).map(textOf).filter(Boolean).join(' | ')}`)
  if ((el as HTMLButtonElement).disabled) throw new Error(`「${target}」现在点不了`)
  ;(el as HTMLElement).click()
  await wait(50)
}

/** 按提示字或标签找输入框，填进去 */
export async function type(label: string, value: string, within: ParentNode = document) {
  const el = field(label, within)
  el.value = value
  el.dispatchEvent(new Event('input', { bubbles: true }))
  el.dispatchEvent(new Event('change', { bubbles: true }))
  await wait(10)
}

export function field(label: string, within: ParentNode = document): HTMLInputElement {
  const inputs = all('input, textarea', within) as HTMLInputElement[]
  const byItem = all('.el-form-item', within).find((i) => textOf(i.querySelector('.el-form-item__label') ?? i) === label)
  const el = inputs.find((i) => i.placeholder === label || i.getAttribute('aria-label') === label)
    ?? byItem?.querySelector<HTMLInputElement>('input, textarea')
  if (!el) throw new Error(`没有「${label}」输入框，有的：${inputs.map((i) => i.placeholder || i.getAttribute('aria-label')).filter(Boolean).join(' | ')}`)
  return el
}

/** 下拉框：点开「label」那一项，选「option」 */
export async function choose(label: string, option: string | RegExp, within: ParentNode = document) {
  const input = field(label, within)
  await click(input.closest('.el-select__wrapper') ?? input)
  await wait(300)
  const options = all('.el-select-dropdown__item')
  const hit = options.find((o) => (typeof option === 'string' ? textOf(o) === option : option.test(textOf(o))))
  if (!hit) throw new Error(`「${label}」里没有「${option}」，有的：${options.map(textOf).join(' | ')}`)
  await click(hit)
  await wait(300)
}

/** 表格里含有这些字的那一行 */
export function row(text: string): HTMLElement {
  const hit = all('.el-table__body tr').find((r) => textOf(r).includes(text))
  if (!hit) throw new Error(`表格里没有「${text}」这一行，有的：${all('.el-table__body tr').map(textOf).join(' | ')}`)
  return hit
}

/** 当成手机：窄屏布局。要在打开页面之前调 */
export function onPhone() {
  vi.stubGlobal('matchMedia', (query: string) => Object.assign(new EventTarget(), { matches: query.includes('max-width'), media: query }))
}

/** 弹出来的确认框上写的字；没有弹就是空 */
export const dialogText = () => all('.el-message-box').map(textOf).at(-1) ?? ''

/** 点确认框上的按钮 */
export async function answer(text: string) {
  const box = all('.el-message-box').at(-1)
  if (!box) throw new Error(`没有弹确认框，「${text}」没处点`)
  await click(text, box)
  await wait(500)
}

/** 弹出来还没消失的提示（3 秒后自己消失） */
export const toasts = () => [...document.querySelectorAll('.el-message')].map(textOf)

// ── 每个测试前后 ──

let warnings: string[] = []
/** Vue 会把组件实例也传给 console，转不成字 */
const asText = (v: unknown) => (typeof v === 'string' ? v : v instanceof Error ? v.message : '')

beforeEach(() => {
  vi.useFakeTimers()
  http.defaults.adapter = adapter
  routes = []
  missed = []
  sent.length = 0
  warnings = []
  localStorage.setItem('token', 'jwt')
  localStorage.setItem('username', 'admin')
  for (const level of ['warn', 'error'] as const) {
    vi.spyOn(console, level).mockImplementation((...args) => { warnings.push(args.map(asText).join(' ').slice(0, 300)) })
  }
})

afterEach(async () => {
  ElMessage.closeAll()
  ElMessageBox.close()
  page?.unmount()
  page = undefined
  await wait(5000) // 让提示和弹窗的收起动画走完，不留到下一个测试
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
  document.body.removeAttribute('style')
  document.body.className = ''
  expect(missed, '发了没打桩的请求').toEqual([])
  // 测试环境不排版，量不出标签宽度
  expect(warnings.filter((w) => !w.includes('[ElForm] unexpected width')), '控制台有警告或报错').toEqual([])
})
