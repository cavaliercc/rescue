import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import router from '@/router'
import { useAuthStore } from '@/stores/auth'
import { sessionExpired, whileChangingToken } from '@/utils/session'
import http from './http'

vi.mock('@/router', () => ({ default: { currentRoute: { value: { path: '/task', fullPath: '/task?tab=1' } }, push: vi.fn() } }))

/** 后端的回答；status 不是 2xx 时按 axios 的规矩抛错 */
function backend(status: number, data: unknown) {
  const sent: InternalAxiosRequestConfig[] = []
  http.defaults.adapter = async (config) => {
    sent.push(config)
    const response = { status, statusText: '', data, headers: {}, config }
    if (status >= 200 && status < 300) return response
    throw new AxiosError('failed', undefined, config, {}, response)
  }
  return sent
}
const at = (path: string) => { router.currentRoute.value = { path, fullPath: path + '?tab=1' } as typeof router.currentRoute.value }

beforeEach(() => {
  setActivePinia(createPinia())
  useAuthStore().setAuth('jwt-1', 'admin')
  at('/task')
})

describe('请求', () => {
  it('带上登录令牌，成功时回整个 ApiResponse', async () => {
    const sent = backend(200, { code: 200, msg: 'ok', data: [1, 2] })
    expect(await http.get('/api/x')).toEqual({ code: 200, msg: 'ok', data: [1, 2] })
    expect(sent[0].headers.get('Authorization')).toBe('Bearer jwt-1')
  })

  it('没登录就不带', async () => {
    localStorage.clear()
    const sent = backend(200, { code: 200 })
    await http.get('/api/health')
    expect(sent[0].headers.has('Authorization')).toBe(false)
  })

  it('code 不是 200：弹出原因并抛出', async () => {
    backend(200, { code: 500, msg: '订单不存在' })
    await expect(http.get('/api/x')).rejects.toThrow('订单不存在')
    expect(ElMessage).toHaveBeenCalledWith(expect.objectContaining({ type: 'error', message: '订单不存在' }))
  })

  it('HTTP 出错：有原因弹原因，没有就说网络错误', async () => {
    backend(503, { msg: '数据库连不上' })
    await expect(http.get('/api/x')).rejects.toThrow()
    expect(ElMessage).toHaveBeenLastCalledWith(expect.objectContaining({ message: '数据库连不上' }))
    http.defaults.adapter = async () => { throw new AxiosError('Network Error') }
    await expect(http.get('/api/x')).rejects.toThrow()
    expect(ElMessage).toHaveBeenLastCalledWith(expect.objectContaining({ message: '网络错误' }))
  })

  it('silent：只抛出，不弹', async () => {
    backend(200, { code: 500, msg: '订单不存在' })
    await expect(http.get('/api/x', { silent: true })).rejects.toThrow('订单不存在')
    backend(500, {})
    await expect(http.get('/api/x', { silent: true })).rejects.toThrow()
    expect(ElMessage).not.toHaveBeenCalled()
  })
})

describe('登录过期', () => {
  it('退出登录，去登录页，并记下原来的页面', async () => {
    backend(401, {})
    await expect(http.get('/api/x')).rejects.toThrow()
    expect(localStorage.getItem('token')).toBeNull()
    expect(router.push).toHaveBeenCalledWith({ path: '/welcome', query: { expired: '1', redirect: '/task?tab=1' } })
    expect(ElMessage).not.toHaveBeenCalled()
  })

  it('几个请求一起过期，只跳一次', async () => {
    backend(401, {})
    await Promise.allSettled([http.get('/api/a'), http.get('/api/b'), http.get('/api/c')])
    expect(router.push).toHaveBeenCalledTimes(1)
  })

  it('重新登录前发出的旧请求回 401，不会把刚登录的人踢出去', async () => {
    http.defaults.adapter = async (config) => {
      useAuthStore().setAuth('jwt-2', 'admin') // 等结果的时候又登录了
      throw new AxiosError('failed', undefined, config, {}, { status: 401, statusText: '', data: {}, headers: {}, config })
    }
    await expect(http.get('/api/x')).rejects.toThrow()
    expect(localStorage.getItem('token')).toBe('jwt-2')
    expect(router.push).not.toHaveBeenCalled()
  })

  it('改密码的途中收到 401 不算过期', async () => {
    await whileChangingToken(async () => sessionExpired('jwt-1'))
    expect(router.push).not.toHaveBeenCalled()
    sessionExpired('jwt-1') // 改完之后照常
    expect(router.push).toHaveBeenCalledTimes(1)
  })

  it('改密码失败后，过期照样处理', async () => {
    await expect(whileChangingToken(async () => { throw new Error('原密码不对') })).rejects.toThrow('原密码不对')
    sessionExpired('jwt-1')
    expect(router.push).toHaveBeenCalledTimes(1)
  })

  it('已经在登录页就不再跳', () => {
    at('/welcome')
    sessionExpired('jwt-1')
    expect(router.push).not.toHaveBeenCalled()
  })
})
