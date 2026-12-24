import { beforeEach, describe, expect, it, vi } from 'vitest'
import { planDrivingRoute } from '@/utils/amap'
import { answer, backend, button, click, HttpFailure, open, Refused, toasts, type, wait } from '@/test/page'
import TaskH5View from './TaskH5View.vue'
import TaskView from './TaskView.vue'

// 请求失败时 http 已经弹了原因，页面不能再弹一条；高德不走 http，只有页面自己会弹
vi.unmock('element-plus')
vi.mock('@/utils/amap', async (original) => ({ ...(await original<typeof import('@/utils/amap')>()), planDrivingRoute: vi.fn() }))

const NO = new Refused('平台说不行')
const ORDER = {
  caseId: 'C1', caseStatus: 22, caseStatusName: '供应商已调度', vehNo: '苏A12345', rescueAddress: '甲地', rescueLon: '118.78', rescueLat: '32.04',
  destAddress: '乙地', destLon: '118.79', destLat: '32.05', caseFromOrgId: 1069, rescueType: 1, rescueCategory: 3,
}
/** 等前面的提示都消失，再做这一步，看它弹了什么 */
async function toastsAfter(act: () => Promise<unknown>) {
  await wait(4000)
  expect(toasts()).toEqual([])
  await act()
  return toasts()
}

beforeEach(() => {
  localStorage.setItem('esb_token', 'op')
  backend.on('GET /api/external/order/C1', ORDER)
  backend.on('GET /api/external/rms/task-list/C1', { list: [{ taskId: 'W1' }] })
  backend.on('POST /api/task/start', { taskId: 'T1', caseId: 'C1', totalPoints: 9, estimatedDuration: 90 })
  backend.on('GET /api/task/status', { taskId: 'T1', state: 'running', progress: 10, reportedCount: 1, totalPoints: 9 })
  backend.on('GET /api/task/logs', { total: 0, logs: [] })
  vi.mocked(planDrivingRoute).mockResolvedValue({ points: [{ lon: '118.78', lat: '32.04' }, { lon: '118.79', lat: '32.05' }], distance: 1461, duration: 90 })
})

describe('单任务模拟：失败原因只弹一次', () => {
  const ROUTE = { routeId: 'R1', name: '老路线', origin: { address: '甲', lon: '1', lat: '2' }, destination: { address: '乙', lon: '3', lat: '4' } }
  async function ready() {
    localStorage.setItem('task_form_config', JSON.stringify({ caseId: 'C1', jisId: '101', jisName: '胡伟' }))
    backend.on('GET /api/routes/list', [ROUTE])
    await open(TaskView)
    await click('查询')
  }

  it('查订单', async () => {
    await ready()
    backend.on('GET /api/external/order/C1', NO)
    expect(await toastsAfter(() => click('查询'))).toEqual(['平台说不行'])
  })

  it('网断了：只有中文的「网络错误」，没有英文那条', async () => {
    await ready()
    backend.on('GET /api/external/order/C1', new HttpFailure(502))
    expect(await toastsAfter(() => click('查询'))).toEqual(['网络错误'])
  })

  it('启动；核对任务号没成功时只多说一句按什么启动', async () => {
    await ready()
    backend.on('POST /api/task/start', NO)
    expect(await toastsAfter(() => click('开始任务'))).toEqual(['已自动填入任务号 W1', '平台说不行'])
    expect(button('开始任务')!.disabled).toBe(false)
    backend.on('GET /api/external/rms/task-list/C1', new Refused('查不了'))
    expect(await toastsAfter(() => click('开始任务'))).toEqual(['查不了', '未能核对任务号，按表单里的任务号启动', '平台说不行'])
  })

  it('暂停、停止、补传照片：任务还显示在跑', async () => {
    for (const path of ['/api/task/pause', '/api/task/stop', '/api/external/caseFile/autoUpload']) backend.on(`POST ${path}`, NO)
    await ready()
    await click('开始任务')
    expect(await toastsAfter(() => click('暂停'))).toEqual(['平台说不行'])
    expect(await toastsAfter(async () => { await click('停止'); await answer('停止') })).toEqual(['平台说不行'])
    expect(await toastsAfter(() => click('自动上传照片'))).toEqual(['平台说不行'])
    expect(button('暂停')).toBeDefined()
  })

  it('换坐席、技师的令牌：原因也写在按钮旁边', async () => {
    backend.on('POST /api/external/auth/refresh', NO)
    backend.on('POST /api/external/auth/app-login', new Refused('技师登录失败'))
    await ready()
    await click('展开令牌明细 ▼')
    expect(await toastsAfter(() => click('重新获取'))).toEqual(['平台说不行'])
    expect(await toastsAfter(() => click('获取胡伟技师token'))).toEqual(['技师登录失败'])
    expect(document.body.textContent).toContain('平台说不行')
    expect(document.body.textContent).toContain('技师登录失败')
  })

  it('删历史路线：没删掉就还在', async () => {
    backend.on('DELETE /api/routes/R1', NO)
    await ready()
    await click(document.querySelector('.el-select__wrapper')!)
    await wait(300)
    await click([...document.querySelectorAll('.el-select-dropdown__item')].find((o) => o.textContent!.includes('老路线'))!)
    expect(await toastsAfter(async () => { await click('删除'); await answer('确定') })).toEqual(['平台说不行'])
    expect(button('删除')).toBeDefined()
  })

  it('存路线：没存上就不关窗口', async () => {
    backend.on('POST /api/routes/save', NO)
    await ready()
    await click('开始任务')
    backend.on('GET /api/task/status', { taskId: 'T1', state: 'completed', progress: 100, reportedCount: 9, totalPoints: 9 })
    await wait(5100)
    const save = [...document.querySelectorAll('.el-dialog')].at(-1)!
    const name = save.querySelector('input')!
    name.value = '新路线'
    name.dispatchEvent(new Event('input'))
    expect(await toastsAfter(() => click(/保存/, save))).toEqual(['平台说不行'])
    expect(name.value).toBe('新路线')
  })

  it('路线规划不出来：高德的原因照样要弹', async () => {
    await ready()
    vi.mocked(planDrivingRoute).mockRejectedValue(new Error('无法获取路线数据'))
    expect(await toastsAfter(() => click('预览路线'))).toEqual(['无法获取路线数据'])
  })
})

describe('H5 模拟：失败原因只弹一次', () => {
  const PREPARE = '一键准备（派单 → 派线下 → 生成链接）'
  beforeEach(() => {
    localStorage.setItem('task_h5_config', JSON.stringify({ caseId: 'C1' }))
    backend.on('POST /api/external/h5/offline-dispatch', null)
    backend.on('POST /api/external/h5/gen-link', { id: 'H1' })
    backend.on('POST /api/external/h5/send-code', { sno: 'S1' })
  })

  it('查订单、一键准备、发验证码', async () => {
    await open(TaskH5View)
    backend.on('GET /api/external/order/C1', NO)
    expect(await toastsAfter(() => click('查询订单'))).toEqual(['平台说不行'])
    backend.on('GET /api/external/order/C1', ORDER)
    await click('查询订单')
    backend.on('POST /api/external/h5/gen-link', NO)
    expect(await toastsAfter(() => click(PREPARE))).toEqual(['平台说不行'])
    backend.on('POST /api/external/h5/gen-link', { id: 'H1' })
    await click(PREPARE)
    backend.on('POST /api/external/h5/send-code', NO)
    expect(await toastsAfter(() => click('发送验证码'))).toEqual(['平台说不行'])
  })

  it('路线规划不出来：高德的原因照样要弹', async () => {
    await open(TaskH5View)
    await click('查询订单')
    vi.mocked(planDrivingRoute).mockRejectedValue(new Error('无法获取路线数据'))
    expect(await toastsAfter(() => click('预览路线'))).toEqual(['无法获取路线数据'])
  })

  it('启动、停止', async () => {
    await open(TaskH5View)
    for (const step of ['查询订单', PREPARE, '预览路线', '发送验证码']) await click(step)
    await type('收到后填入', '1234')
    backend.on('POST /api/task/start', NO)
    expect(await toastsAfter(() => click('启动 H5 模拟'))).toEqual(['平台说不行'])
    backend.on('POST /api/task/start', { taskId: 'T1', totalPoints: 9 })
    await click('启动 H5 模拟')
    backend.on('POST /api/task/stop', NO)
    expect(await toastsAfter(async () => { await click('停止'); await answer('确定') })).toEqual(['平台说不行'])
    expect(button('停止')).toBeDefined()
  })
})
