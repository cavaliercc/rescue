import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import type { Component } from 'vue'
import ElementPlus from 'element-plus'
import { createPinia } from 'pinia'
import { routesApi } from '@/api/routes'
import { taskApi } from '@/api/task'
import { planDrivingRoute } from '@/utils/amap'
import type { TaskStatus } from '@/types/task'
import TaskH5View from './TaskH5View.vue'
import TaskView from './TaskView.vue'

// 这里要真的组件：点按钮、弹确认框、看提示
vi.unmock('element-plus')
vi.mock('@/api/task', () => ({ taskApi: Object.fromEntries([
  'autoLogin', 'refreshToken', 'appLogin', 'queryOrder', 'queryTaskListByCaseId', 'start', 'pause', 'resume', 'stop', 'getStatus', 'getLogs',
  'agentAssign', 'dispatch', 'autoUpload', 'h5GenLink', 'h5OfflineDispatch', 'h5SendCode',
].map((name) => [name, vi.fn()])) }))
vi.mock('@/api/routes', () => ({ routesApi: { list: vi.fn(), save: vi.fn(), delete: vi.fn() } }))
vi.mock('@/utils/amap', async (original) => ({ ...(await original<typeof import('@/utils/amap')>()), planDrivingRoute: vi.fn() }))

const api = vi.mocked(taskApi)
const FROM = { lon: '118.780000', lat: '32.040000' }
const TO = { lon: '118.790000', lat: '32.050000' }
const ORDER = {
  caseId: 'C1', caseStatus: 22, caseStatusName: '供应商已调度', vehNo: '苏A12345', rescueAddress: '甲地', rescueLon: FROM.lon, rescueLat: FROM.lat,
  destAddress: '乙地', destLon: TO.lon, destLat: TO.lat, caseFromOrgId: 1069, rescueType: 1, rescueCategory: 3, rescueCategoryName: '搭电',
}
const status = (state: TaskStatus['state']) => ({ taskId: 'T1', state, progress: 10, reportedCount: 1, totalPoints: 9 }) as TaskStatus

let page: VueWrapper
const later = async (ms = 0) => { await vi.advanceTimersByTimeAsync(ms); await flushPromises() }
const button = (text: string) => page.findAll('button').find((b) => b.text() === text)
/** 最近弹出的确认框（挂在 body 上，关掉的那个还留着节点）：取消 / 确定 */
const answerDialog = async (yes: boolean) => {
  const box = [...document.querySelectorAll('.el-message-box__btns')].at(-1)!
  box.querySelectorAll('button')[yes ? 1 : 0].click()
  await later(500)
}
const click = async (text: string) => { await button(text)!.trigger('click'); await later(50) }

async function open(view: Component) {
  page = mount(view, { attachTo: document.body, global: { plugins: [ElementPlus, createPinia()], stubs: { MapPicker: true, CanvasProgress: true } } })
  await later(50)
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.resetAllMocks()
  document.body.innerHTML = ''
  localStorage.setItem('esb_token', 'op')
  vi.mocked(routesApi.list).mockResolvedValue([])
  api.queryOrder.mockResolvedValue(ORDER as never)
  api.queryTaskListByCaseId.mockResolvedValue({ list: [{ taskId: 'W1' }] })
  api.getLogs.mockResolvedValue({ total: 0, logs: [] })
  api.getStatus.mockResolvedValue(status('running'))
  api.start.mockResolvedValue({ taskId: 'T1', caseId: 'C1', totalPoints: 9, estimatedDuration: 90, routeDistance: 1461 })
  vi.mocked(planDrivingRoute).mockResolvedValue({ points: [FROM, TO], distance: 1461, duration: 90 })
})

describe('单任务模拟', () => {
  async function ready(saved: object = {}) {
    localStorage.setItem('task_form_config', JSON.stringify({ caseId: 'C1', jisId: '101', jisName: '胡伟', ...saved }))
    await open(TaskView)
    await click('查询')
  }

  it('查完订单直接能开始，启动参数都来自这张单', async () => {
    await ready()
    await click('开始任务')
    expect(api.start).toHaveBeenCalledTimes(1)
    expect(api.start.mock.lastCall![0]).toMatchObject({
      caseId: 'C1', workId: 'W1', jisId: '101', jisName: '胡伟', companyId: 1069, speed: 60, interval: 10, esbToken: 'op',
      origin: { address: '甲地', ...FROM }, destination: { address: '乙地', ...TO }, autoTechnicianFlow: true, uploadPhotos: true,
    })
    expect(api.start.mock.lastCall![0].routePoints!.length).toBeGreaterThan(5)
    expect(button('开始任务')).toBeUndefined()
    expect(button('暂停')).toBeDefined()
  })

  it('平台上还没有任务：自动流程起不来，说明原因，不启动', async () => {
    api.queryTaskListByCaseId.mockResolvedValue({ list: [] })
    await ready()
    await click('开始任务')
    expect(api.start).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('自动技师流程需要任务号')
  })

  it('没有订单号、没有路线时不能开始', async () => {
    await ready({ caseId: '' })
    expect(document.body.textContent).toContain('请先输入订单号')
    expect(button('开始任务')!.attributes('disabled')).toBeDefined()
  })

  it('点「停止」后又点「取消」：任务照跑；确认了才停', async () => {
    await ready()
    await click('开始任务')
    await click('停止')
    await answerDialog(false)
    expect(api.stop).not.toHaveBeenCalled()
    expect(button('暂停')).toBeDefined()
    await click('停止')
    await answerDialog(true)
    expect(api.stop).toHaveBeenCalledWith('T1')
    expect(button('开始任务')).toBeDefined()
  })

  it('任务在别处被停掉：显示「已停止」，可以再开始', async () => {
    await ready()
    await click('开始任务')
    api.getStatus.mockResolvedValue(status('stopped'))
    await later(5000)
    expect(page.find('.tv-head .rc-badge').text()).toBe('已停止')
    expect(button('开始任务')!.attributes('disabled')).toBeUndefined()
  })
})

describe('H5 模拟', () => {
  it('点「停止」后又点「取消」：任务照跑；停的时候有一次查询在路上，也停得下来', async () => {
    api.h5GenLink.mockResolvedValue({ id: 'H1' })
    api.h5SendCode.mockResolvedValue({ sno: 'S1' })
    localStorage.setItem('task_h5_config', JSON.stringify({ caseId: 'C1' }))
    await open(TaskH5View)
    for (const step of ['查询订单', '一键准备（派单 → 派线下 → 生成链接）', '预览路线', '发送验证码']) await click(step)
    await page.find('input[placeholder="收到后填入"]').setValue('1234')
    await click('启动 H5 模拟')
    expect(api.start.mock.lastCall![0]).toMatchObject({ channel: 'H5', h5Id: 'H1', sno: 'S1', verifyCode: '1234', workId: 'W1' })

    await click('停止')
    await answerDialog(false)
    expect(api.stop).not.toHaveBeenCalled()
    expect(button('停止')).toBeDefined()

    let answer!: (s: TaskStatus) => void
    api.getStatus.mockReturnValueOnce(new Promise((resolve) => { answer = resolve }))
    await later(5000)
    await click('停止')
    await answerDialog(true)
    expect(api.stop).toHaveBeenCalledWith('T1')
    answer(status('running'))
    await later()
    expect(button('启动 H5 模拟')).toBeDefined()
  })
})
