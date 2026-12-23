import { afterEach, beforeEach, vi } from 'vitest'

// 提示和确认框换成记录调用的假函数：测试看「提示了什么」，不真的弹。要用真组件的测试文件自己 vi.unmock('element-plus')
vi.mock('element-plus', () => ({
  ElMessage: Object.assign(vi.fn(), { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() }),
  ElMessageBox: { confirm: vi.fn() },
  ElNotification: vi.fn(),
}))

beforeEach(() => {
  localStorage.clear()
  sessionStorage.clear()
  // 漏了打桩的请求直接失败，不会连到外面
  vi.stubGlobal('fetch', vi.fn(async (url: unknown) => { throw new Error(`测试里不能发真实请求：${url}`) }))
})

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.clearAllMocks()
})
