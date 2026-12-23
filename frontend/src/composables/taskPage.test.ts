import { beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, reactive, ref } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { routesApi } from '@/api/routes'
import { taskApi } from '@/api/task'
import { useHandoffStore } from '@/stores/handoff'
import { ESB_TOKEN_EVENT } from '@/stores/externalToken'
import { withSetup } from '@/test/withSetup'
import type { OrderDetail, TaskStartParams, TaskStatus } from '@/types/task'
import { geocodeAddress, planDrivingRoute } from '@/utils/amap'
import { formatDuration } from '@/utils/format'
import { uploadTaskPhotos } from '@/utils/taskPhotos'
import { useSavedRoutes } from './useSavedRoutes'
import { useTaskForm } from './useTaskForm'
import { useTaskOrder } from './useTaskOrder'
import { useTaskRoute } from './useTaskRoute'
import { useTaskRun } from './useTaskRun'
import { useTaskTokens } from './useTaskTokens'

vi.mock('@/api/task', () => ({ taskApi: Object.fromEntries([
  'autoLogin', 'refreshToken', 'appLogin', 'queryOrder', 'queryTaskListByCaseId', 'start', 'pause', 'resume', 'stop', 'getStatus', 'getLogs',
  'agentAssign', 'dispatch', 'technicianSign', 'technicianArrive', 'technicianStart', 'technicianComplete', 'autoUpload',
].map((name) => [name, vi.fn()])) }))
vi.mock('@/api/routes', () => ({ routesApi: { list: vi.fn(), save: vi.fn(), delete: vi.fn() } }))
vi.mock('@/utils/amap', async (original) => ({ ...(await original<typeof import('@/utils/amap')>()), geocodeAddress: vi.fn(), planDrivingRoute: vi.fn() }))

const api = vi.mocked(taskApi)
const confirm = vi.mocked(ElMessageBox.confirm)
const later = (ms: number) => vi.advanceTimersByTimeAsync(ms)
const status = (state: TaskStatus['state'], more: Partial<TaskStatus> = {}) => ({ taskId: 'T1', state, progress: 10, ...more }) as TaskStatus
const A = { lon: '118.78', lat: '32.04' }
const B = { lon: '118.79', lat: '32.05' }

beforeEach(() => {
  vi.useFakeTimers()
  vi.resetAllMocks()
  setActivePinia(createPinia())
  api.getLogs.mockResolvedValue({ total: 1, logs: [] })
  api.start.mockResolvedValue({ taskId: 'T1', caseId: 'C1', totalPoints: 20, estimatedDuration: 200, routeDistance: 1700 })
})

const PARAMS: TaskStartParams = { caseId: 'C1', origin: { address: '甲', ...A }, destination: { address: '乙', ...B }, speed: 60, interval: 10, autoTechnicianFlow: true }

describe('运行', () => {
  const page = () => {
    const on = { completed: vi.fn(), reset: vi.fn() }
    const app = withSetup(() => reactive(useTaskRun(on)))
    return { ...app, run: app.result, on }
  }

  it('启动后每 5 秒查一次；跑完提示存路线，1.5 秒后清空', async () => {
    const { run, on } = page()
    await run.start(PARAMS)
    expect(ElMessage.success).toHaveBeenCalledWith('任务已启动，共 20 个采样点，预计 3分20秒')
    api.getStatus.mockResolvedValueOnce(status('running', { progress: 40 })).mockResolvedValue(status('completed'))
    await later(5000)
    expect(run.status?.progress).toBe(40)
    expect(on.completed).not.toHaveBeenCalled()
    await later(5000)
    expect(run.state).toBe('completed')
    expect(on.completed).toHaveBeenCalledTimes(1)
    await later(1500)
    expect(run.isIdle).toBe(true)
    expect(run.status).toBeNull()
    expect(on.reset).toHaveBeenCalledTimes(1)
    await later(60_000)
    expect(api.getStatus).toHaveBeenCalledTimes(2)
  })

  it('刚启动、还没查到进度时，先显示已知的数字', async () => {
    const { run } = page()
    await run.start(PARAMS)
    expect(run.status).toMatchObject({ taskId: 'T1', reportedCount: 0, totalPoints: 20, progress: 0, remainingTime: 200, currentPosition: A, autoTechnicianFlow: true })
  })

  it('启动失败：弹出原因，仍是待机', async () => {
    const { run } = page()
    api.start.mockRejectedValueOnce(new Error('当前案件已存在运行中的任务'))
    await run.start(PARAMS)
    expect(ElMessage.error).toHaveBeenCalledWith('当前案件已存在运行中的任务')
    expect(run.isIdle).toBe(true)
    expect(run.starting).toBe(false)
  })

  it('点「停止」后又点「取消」：任务照跑', async () => {
    const { run } = page()
    await run.start(PARAMS)
    confirm.mockRejectedValueOnce('cancel')
    await run.stop()
    expect(api.stop).not.toHaveBeenCalled()
    expect(run.state).toBe('running')
    confirm.mockResolvedValueOnce('confirm' as never)
    await run.stop()
    expect(api.stop).toHaveBeenCalledWith('T1')
    expect(run.isIdle).toBe(true)
  })

  it('停不掉时说明原因，任务还显示在跑', async () => {
    const { run } = page()
    await run.start(PARAMS)
    confirm.mockResolvedValueOnce('confirm' as never)
    api.stop.mockRejectedValueOnce(new Error('网络错误'))
    await run.stop()
    expect(ElMessage.error).toHaveBeenCalledWith('网络错误')
    expect(run.state).toBe('running')
    api.getStatus.mockResolvedValue(status('running', { progress: 70 }))
    await later(5000)
    expect(run.status?.progress).toBe(70)
  })

  it.each([
    ['停止', async (run: ReturnType<typeof page>['run']) => { confirm.mockResolvedValueOnce('confirm' as never); await run.stop() }, 'idle'],
    ['暂停', (run: ReturnType<typeof page>['run']) => run.pause(), 'paused'],
  ])('%s时正好有一次查询在路上：那次的旧结果作废', async (_, act, expected) => {
    const { run } = page()
    await run.start(PARAMS)
    let answer!: (s: TaskStatus) => void
    api.getStatus.mockReturnValueOnce(new Promise((ok) => { answer = ok }))
    await later(5000)
    await act(run)
    answer(status('running'))
    await later(0)
    expect(run.state).toBe(expected)
  })

  it('任务在别处被停掉：显示「已停止」，可以再开始', async () => {
    const { run } = page()
    await run.start(PARAMS)
    api.getStatus.mockResolvedValue(status('stopped'))
    await later(5000)
    expect(run.state).toBe('stopped')
    expect(run.isIdle).toBe(true)
    await later(20_000)
    expect(api.getStatus).toHaveBeenCalledTimes(1)
    await run.start(PARAMS)
    expect(run.state).toBe('running')
  })

  it.each(['running', 'paused'] as const)('刷新页面时任务是 %s：接着显示，进度照常更新', async (state) => {
    const { run } = page()
    api.getStatus.mockResolvedValue(status(state))
    await run.restore('W1')
    expect(run.state).toBe(state)
    api.resume.mockResolvedValue(null)
    if (state === 'paused') await run.resume()
    api.getStatus.mockResolvedValue(status('running', { progress: 88 }))
    await later(5000)
    expect(run.status?.progress).toBe(88)
  })

  it('刷新页面时没有在跑的：不显示，也不报错', async () => {
    const { run } = page()
    await run.restore('')
    expect(api.getStatus).not.toHaveBeenCalled()
    api.getStatus.mockResolvedValueOnce(status('completed'))
    await run.restore('W1')
    expect(run.isIdle).toBe(true)
    api.getStatus.mockRejectedValueOnce(new Error('任务不存在'))
    await run.restore('W1')
    expect(ElMessage.error).not.toHaveBeenCalled()
  })

  it('连着 3 次查不到就提示连不上，恢复后提示消失', async () => {
    const { run } = page()
    await run.start(PARAMS)
    api.getStatus.mockRejectedValue(new Error('断网'))
    await later(10_000)
    expect(run.backendError).toBe(false)
    await later(5000)
    expect(run.backendError).toBe(true)
    expect(run.state).toBe('running')
    api.getStatus.mockResolvedValue(status('running'))
    await later(5000)
    expect(run.backendError).toBe(false)
  })
})

describe('订单', () => {
  const detail = (caseStatus: number, more: Partial<OrderDetail> = {}) => ({
    caseId: 'C1', caseStatus, caseStatusName: '状态' + caseStatus, rescueCategory: 3, rescueAddress: '甲地', rescueLon: A.lon, rescueLat: A.lat, caseFromOrgId: 1069, ...more,
  }) as OrderDetail

  function page(formMore: object = {}) {
    const run = reactive({ isIdle: true, status: null as TaskStatus | null, stopAfterComplete: vi.fn() })
    const preview = vi.fn()
    const { result } = withSetup(() => {
      const { form } = useTaskForm()
      Object.assign(form, { caseId: 'C1', rescueOrgId: '1057', jisId: '101', jisName: '胡伟', vehId: '9', ...formMore })
      return { form, order: reactive(useTaskOrder(form, ref('tk'), run, preview)) }
    })
    return { ...result, run, preview }
  }
  beforeEach(() => { api.queryTaskListByCaseId.mockResolvedValue({ list: [{ taskId: 501 }] }) })

  it.each([
    [0, true, true], [10, false, true], [20, false, true], [22, false, false], [36, false, false],
  ])('状态 %i：派单 %s，调度 %s', async (caseStatus, assigns, dispatches) => {
    api.queryOrder.mockResolvedValue(detail(caseStatus))
    const { form, order } = page()
    await order.query()
    expect(api.agentAssign).toHaveBeenCalledTimes(assigns ? 1 : 0)
    expect(api.dispatch).toHaveBeenCalledTimes(dispatches ? 1 : 0)
    expect(form.taskId).toBe(dispatches ? '501' : '')
    expect(form).toMatchObject({ originAddress: '甲地', originCoord: A, companyId: '1069' })
  })

  it('派单被拒绝就不再调度', async () => {
    api.queryOrder.mockResolvedValue(detail(0))
    api.agentAssign.mockRejectedValueOnce(new Error('未开通'))
    await page().order.query()
    expect(api.dispatch).not.toHaveBeenCalled()
  })

  it('起终点齐了自动预览；任务在跑时不预览', async () => {
    api.queryOrder.mockResolvedValue(detail(22, { destAddress: '乙地', destLon: B.lon, destLat: B.lat }))
    const idle = page()
    await idle.order.query()
    expect(idle.preview).toHaveBeenCalledTimes(1)
    const busy = page()
    busy.run.isIdle = false
    await busy.order.query()
    expect(busy.preview).not.toHaveBeenCalled()
  })

  it('调度带订单自己的救援项目：没查过就补查，查不到就不带，免得把项目改错', async () => {
    api.queryOrder.mockResolvedValueOnce(detail(10, { rescueCategory: 2 }))
    const { order, form } = page()
    await order.dispatch()
    expect(api.dispatch.mock.lastCall).toEqual(['C1', expect.objectContaining({ rescueJsId: '101', rescueVehId: 9, realRescueCategory: '2' }), 'tk'])
    // 换了一张单：不能沿用上一张的项目
    form.caseId = 'C2'
    api.queryOrder.mockRejectedValueOnce(new Error('断网'))
    await order.dispatch()
    expect(api.dispatch.mock.lastCall![1].realRescueCategory).toBeUndefined()
  })

  it('启动前核对任务号：不是这张单的就换成它自己的', async () => {
    const { form, order } = page({ taskId: '400' })
    await order.ensureWorkIdMatchesCase('C1')
    expect(form.taskId).toBe('501')
    expect(ElMessage.warning).toHaveBeenLastCalledWith('任务号 400 不属于订单 C1，已改为 501')
    vi.mocked(ElMessage.warning).mockClear()
    await order.ensureWorkIdMatchesCase('C1')
    expect(ElMessage.warning).not.toHaveBeenCalled()
  })

  it('核对不了、或平台上还没有任务：任务号不动', async () => {
    const { form, order } = page({ taskId: '400' })
    api.queryTaskListByCaseId.mockResolvedValueOnce({ list: [] })
    await order.ensureWorkIdMatchesCase('C1')
    api.queryTaskListByCaseId.mockRejectedValueOnce(new Error('断网'))
    await order.ensureWorkIdMatchesCase('C1')
    expect(form.taskId).toBe('400')
    expect(ElMessage.warning).toHaveBeenLastCalledWith(expect.stringContaining('未能核对任务号（断网）'))
  })

  it.each([
    [[{ rescueTaskId: 7 }, { taskId: 8 }], '7'], [{ records: [{ workId: 9 }] }, '9'], [{ data: [{ id: 6 }] }, '6'], [{ taskId: 5 }, '5'],
  ])('平台任务列表的几种包法都认得：%j', async (answer, id) => {
    api.queryTaskListByCaseId.mockResolvedValueOnce(answer)
    const { form, order } = page()
    await order.fetchTaskId()
    expect(form.taskId).toBe(id)
  })

  it('还没有任务时说「未查询到任务记录」', async () => {
    api.queryTaskListByCaseId.mockResolvedValueOnce({ list: [] })
    await page().order.fetchTaskId()
    expect(ElMessage.warning).toHaveBeenCalledWith('未查询到任务记录')
  })

  it('手动单步：位置用模拟走到的地方，没在跑就用起点；完成后把模拟停掉', async () => {
    const { form, order, run } = page({ taskId: '501', companyId: '1069', originCoord: A })
    order.summary = detail(22)
    await order.technicianStep('sign')
    expect(api.technicianSign).toHaveBeenCalledWith('C1', { taskId: '501', handleUserName: '胡伟', caseFromOrgId: 1069, rescueRealAddressLon: 118.78, rescueRealAddressLat: 32.04 }, 'tk')
    expect(order.summary.caseStatusName).toBe('技师已签收')
    expect(run.stopAfterComplete).not.toHaveBeenCalled()
    run.status = status('running', { currentPosition: B })
    await order.technicianStep('complete')
    expect(api.technicianComplete.mock.lastCall![1]).toMatchObject({ rescueRealAddressLon: 118.79 })
    expect(run.stopAfterComplete).toHaveBeenCalledTimes(1)
    expect(form.caseId).toBe('C1')
  })

  it('单步被平台拒绝：状态不改，模拟不停', async () => {
    const { order, run } = page()
    order.summary = detail(25)
    api.technicianComplete.mockRejectedValueOnce(new Error('照片没传齐'))
    await order.technicianStep('complete')
    expect(order.summary.caseStatusName).toBe('状态25')
    expect(run.stopAfterComplete).not.toHaveBeenCalled()
    expect(order.acting).toBeNull()
  })
})

describe('令牌', () => {
  const page = (saved: Record<string, string> = {}) => {
    Object.entries(saved).forEach(([k, v]) => localStorage.setItem(k, v))
    const form = reactive({ jisId: '', jisName: '' })
    const { result: tokens, unmount } = withSetup(() => reactive(useTaskTokens(form)))
    return { form, tokens, unmount }
  }
  beforeEach(() => {
    api.autoLogin.mockResolvedValue({ token: 'op' })
    api.appLogin.mockImplementation(async (tech) => ({ token: 'app-' + tech, user: { acctId: tech === 'hu' ? 101 : 102, realName: tech } }))
  })

  it('没存过就自动登录；存过就直接用', async () => {
    const first = page()
    await flushPromises()
    expect(first.tokens.activeToken).toBe('op')
    expect(localStorage.getItem('esb_token')).toBe('op')
    page({ esb_token: 'old' })
    await flushPromises()
    expect(api.autoLogin).toHaveBeenCalledTimes(1)
  })

  it('选技师：登录后填上他的编号和姓名，请求改用他的令牌；刷新后还是他', async () => {
    const { tokens, form } = page({ esb_token: 'op' })
    tokens.tokenSource = 'chen'
    tokens.onTokenSourceChange()
    await flushPromises()
    expect(tokens.activeToken).toBe('app-chen')
    expect(form).toEqual({ jisId: '102', jisName: 'chen' })
    const again = page()
    await flushPromises()
    expect(again.tokens.activeToken).toBe('app-chen')
  })

  it('等登录时又换了一位：晚到的那位不会盖掉编号', async () => {
    const { tokens, form } = page({ esb_token: 'op' })
    const answers: Record<string, (v: { token: string; user: object }) => void> = {}
    api.appLogin.mockImplementation((tech) => new Promise((ok) => { answers[tech!] = ok as never }))
    for (const tech of ['hu', 'chen'] as const) { tokens.tokenSource = tech; tokens.onTokenSourceChange() }
    answers.chen({ token: 'app-chen', user: { acctId: 102, realName: '陈' } })
    answers.hu({ token: 'app-hu', user: { acctId: 101, realName: '胡' } })
    await flushPromises()
    expect(form.jisId).toBe('102')
    expect(tokens.activeToken).toBe('app-chen')
  })

  it('顶栏换了坐席令牌：跟着换；离开页面后不再听', async () => {
    const { tokens, unmount } = page({ esb_token: 'op' })
    window.dispatchEvent(new CustomEvent(ESB_TOKEN_EVENT, { detail: 'manual' }))
    expect(tokens.activeToken).toBe('manual')
    expect(tokens.esbManual).toBe(true)
    unmount()
    window.dispatchEvent(new CustomEvent(ESB_TOKEN_EVENT, { detail: 'later' }))
    expect(tokens.activeToken).toBe('manual')
  })
})

describe('路线', () => {
  const page = () => withSetup(() => { const { form } = useTaskForm(); return { form, route: useTaskRoute(form), saved: useSavedRoutes(form) } }).result

  it('填经纬度直接用，填地名去查；查不到时说一声', async () => {
    const { form, route } = page()
    form.originAddress = '118.78, 32.04'
    await route.handleGeocode('origin')
    expect(form.originCoord).toEqual({ lon: '118.78', lat: '32.04' })
    expect(geocodeAddress).not.toHaveBeenCalled()
    form.destAddress = '查无此地'
    vi.mocked(geocodeAddress).mockResolvedValueOnce(null)
    await route.handleGeocode('dest')
    expect(form.destCoord).toBeNull()
    expect(ElMessage.warning).toHaveBeenCalledWith('地址未找到，请修改后重试')
  })

  it('按车速和上报间隔取点：60 km/h、10 秒 ≈ 每 167 米一个', async () => {
    const { form, route } = page()
    Object.assign(form, { originCoord: A, destCoord: B })
    vi.mocked(planDrivingRoute).mockResolvedValue({ points: [A, B], distance: 1461, duration: 90 })
    await route.previewRoute()
    expect(route.routePoints.value).toHaveLength(Math.floor(1457 / 166.67) + 1)
    form.speed = 120
    await route.previewRoute()
    expect(route.routePoints.value).toHaveLength(Math.floor(1457 / 333.33) + 1)
  })

  it('起终点一样不规划', async () => {
    const { form, route } = page()
    Object.assign(form, { originCoord: A, destCoord: { ...A } })
    await route.previewRoute()
    expect(ElMessage.warning).toHaveBeenCalledWith('起终点不能相同')
    expect(planDrivingRoute).not.toHaveBeenCalled()
  })

  it('历史路线：选中填表、删除要确认、保存要有名字', async () => {
    const { form, saved } = page()
    vi.mocked(routesApi.list).mockResolvedValue([{ routeId: 'R1', name: '甲-乙', origin: { address: '甲', ...A }, destination: { address: '乙', ...B }, usedCount: 1, lastUsedAt: '' }])
    await saved.load()
    saved.apply('R1')
    expect(form).toMatchObject({ originAddress: '甲', destAddress: '乙', originCoord: A, destCoord: B })
    confirm.mockRejectedValueOnce('cancel')
    await saved.remove('R1')
    expect(routesApi.delete).not.toHaveBeenCalled()
    confirm.mockResolvedValueOnce('confirm' as never)
    await saved.remove('R1')
    expect(routesApi.delete).toHaveBeenCalledWith('R1')
    saved.saveName.value = '  '
    await saved.save()
    expect(routesApi.save).not.toHaveBeenCalled()
    saved.saveName.value = ' 新路线 '
    await saved.save()
    expect(routesApi.save).toHaveBeenCalledWith({ name: '新路线', origin: { address: '甲', ...A }, destination: { address: '乙', ...B } })
    expect(saved.saveName.value).toBe('')
  })
})

describe('表单', () => {
  const form = () => withSetup(() => useTaskForm()).result.form

  it('订单号、技师这些记在本机；起终点不记', async () => {
    const f = form()
    Object.assign(f, { caseId: 'C9', jisName: '胡伟', originAddress: '甲地' })
    await nextTick()
    expect(form()).toMatchObject({ caseId: 'C9', jisName: '胡伟', originAddress: '' })
  })

  it('存的内容坏了用默认值', () => {
    localStorage.setItem('task_form_config', '{坏的')
    expect(form()).toMatchObject({ caseId: '', estArrDur: 20, uploadPhotos: true })
    localStorage.setItem('task_form_config', 'null')
    expect(form().caseId).toBe('')
  })

  it('订单发起成功后带入新订单号，页面开着时也跟着换', async () => {
    useHandoffStore().setOrderCaseId('C1')
    const f = form()
    expect(f.caseId).toBe('C1')
    useHandoffStore().setOrderCaseId('C2')
    await nextTick()
    expect(f.caseId).toBe('C2')
  })
})

describe('补传照片用坐席令牌', () => {
  beforeEach(() => { api.autoLogin.mockResolvedValue({ token: 'fresh' }) })

  it.each([
    [{ esb_token: 'op' }, 'op', 0],
    [{ esb_token: 'op', token_source: 'chen' }, 'fresh', 1], // 技师的令牌传不了，现登录坐席
    [{}, 'fresh', 1],
  ])('%j → %s', async (saved, token, logins) => {
    Object.entries(saved).forEach(([k, v]) => localStorage.setItem(k, v))
    await uploadTaskPhotos('C1', 'T1')
    expect(api.autoUpload).toHaveBeenCalledWith('C1', 'T1', token)
    expect(api.autoLogin).toHaveBeenCalledTimes(logins)
  })

  it('坐席登录不上也照样传，由后端用缓存的令牌', async () => {
    api.autoLogin.mockRejectedValue(new Error('平台连不上'))
    await uploadTaskPhotos('C1', 'T1')
    expect(api.autoUpload).toHaveBeenCalledWith('C1', 'T1', undefined)
  })
})

it.each([[0, '-'], [45, '45秒'], [200, '3分20秒'], [3900, '1小时5分']])('%i 秒写成 %s', (seconds, text) => {
  expect(formatDuration(seconds)).toBe(text)
})
