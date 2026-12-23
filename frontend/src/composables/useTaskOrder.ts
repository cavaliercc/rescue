import { computed, ref, type Ref, type UnwrapNestedRefs } from 'vue'
import { ElMessage } from 'element-plus'
import { taskApi } from '@/api/task'
import type { OrderDetail, TechnicianActionRequest } from '@/types/task'
import type { TaskForm } from './useTaskForm'
import type { TaskRun } from './useTaskRun'

/** 技师的四个步骤：发哪个接口、成功后摘要里显示的状态 */
const STEPS = {
  sign: { send: taskApi.technicianSign, statusName: '技师已签收' },
  arrive: { send: taskApi.technicianArrive, statusName: '技师已到达' },
  start: { send: taskApi.technicianStart, statusName: '技师已开始' },
  complete: { send: taskApi.technicianComplete, statusName: '已完成' },
}
type TechStep = keyof typeof STEPS

/** 平台的任务列表有几种包法；只有一条时可能直接就是那一条 */
function workIdsOf(res: unknown): string[] {
  const data = res as any
  const list = Array.isArray(data) ? data : data?.list ?? data?.records ?? data?.data ?? data
  return (Array.isArray(list) ? list : [list])
    .map((t: any) => t?.rescueTaskId ?? t?.taskId ?? t?.workId ?? t?.id)
    .filter((id: unknown) => id != null && id !== '')
    .map(String)
}

/** 单任务模拟页上对订单做的事：查询（没派的顺带派单、调度）、取任务号、手动单步 */
export function useTaskOrder(
  form: TaskForm,
  activeToken: Readonly<Ref<string>>,
  run: Pick<TaskRun, 'isIdle' | 'status' | 'stopAfterComplete'>,
  previewRoute: () => Promise<void>,
) {
  const token = () => activeToken.value || undefined
  const summary = ref<OrderDetail | null>(null)

  // ── 任务号 ──

  const fetchingTaskId = ref(false)

  /** 订单在平台上的任务号（workId）列表，第一个是当前的 */
  const lookupWorkIds = async (caseId: string) => workIdsOf(await taskApi.queryTaskListByCaseId(caseId, token()))

  /**
   * 启动前核对任务号是否属于这张订单。表单里的任务号会存进 localStorage，换了订单号却没重查时
   * 会带着上一单的任务号启动，平台对 jis* 一律回「任务状态已变更，请刷新列表」，整单卡死。
   * 对不上就换成这单自己的任务号；查询失败不拦启动，只提示。
   */
  async function ensureWorkIdMatchesCase(caseId: string) {
    let ids: string[]
    try {
      ids = await lookupWorkIds(caseId)
    } catch (e) {
      ElMessage.warning(`未能核对任务号（${(e as Error).message}），按表单里的任务号启动`)
      return
    }
    const current = form.taskId.trim()
    if (!ids.length || (current && ids.includes(current))) return
    form.taskId = ids[0]
    ElMessage.warning(current
      ? `任务号 ${current} 不属于订单 ${caseId}，已改为 ${ids[0]}`
      : `已自动填入任务号 ${ids[0]}`)
  }

  async function fetchTaskId() {
    if (!form.caseId.trim()) { ElMessage.warning('请先输入订单号'); return }
    fetchingTaskId.value = true
    try {
      const [id] = await lookupWorkIds(form.caseId.trim())
      if (!id) { ElMessage.warning('未查询到任务记录'); return }
      form.taskId = id
      ElMessage.success(`已自动填入任务号: ${id}`)
    } catch (e) {
      ElMessage.error((e as Error).message)
    } finally {
      fetchingTaskId.value = false
    }
  }

  // ── 查询 ──

  const querying = ref(false)

  function fill(detail: OrderDetail) {
    form.originAddress = detail.rescueAddress
    if (detail.rescueLon && detail.rescueLat) form.originCoord = { lon: detail.rescueLon, lat: detail.rescueLat }
    if (detail.caseFromOrgId) form.companyId = String(detail.caseFromOrgId)
    if (detail.destAddress) form.destAddress = detail.destAddress
    if (detail.destLon && detail.destLat) form.destCoord = { lon: detail.destLon, lat: detail.destLat }
  }

  async function query() {
    if (!form.caseId.trim()) { ElMessage.warning('请先输入订单号'); return }
    querying.value = true
    try {
      const detail = await taskApi.queryOrder(form.caseId.trim())
      summary.value = detail
      fill(detail)
      ElMessage.success('订单信息已填入')

      // 起终点齐全且空闲时，自动预览路线
      if (run.isIdle && form.originCoord && form.destCoord) await previewRoute()

      // 按当前状态自动派单/调度：
      //   <10 未派单 → 派给救援公司，成功后紧接着自动调度技师
      //   10 已派单 / 20 供应商已签收 → 直接调度技师
      //   其余（≥22 供应商已调度）保持不变
      const status = Number(detail.caseStatus)
      if (Number.isNaN(status)) return
      if (status < 10) {
        ElMessage.info(`当前「${detail.caseStatusName ?? '未派单'}」，自动派给救援公司…`)
        if (await assign()) {
          ElMessage.info('派单成功，继续自动调度技师…')
          if (await dispatch()) await fetchTaskId()
        }
      } else if (status < 22) {
        ElMessage.info(`当前「${detail.caseStatusName ?? '已派单'}」，自动调度技师…`)
        if (await dispatch()) await fetchTaskId()
      } else {
        ElMessage.info(`当前状态「${detail.caseStatusName ?? status}」，无需自动处理`)
      }
    } catch (e) {
      ElMessage.error((e as Error).message)
    } finally {
      querying.value = false
    }
  }

  // ── 手动干预 ──

  /** 正在执行的那个操作 */
  const acting = ref<'assign' | 'dispatch' | TechStep | null>(null)
  const canAct = computed(() => !!form.caseId.trim())

  /** 回报成没成；失败的原因 http 已经弹过了 */
  async function act(name: NonNullable<typeof acting.value>, request: () => Promise<unknown>, done: string): Promise<boolean> {
    acting.value = name
    try {
      await request()
      ElMessage.success(done)
      return true
    } catch {
      return false
    } finally {
      acting.value = null
    }
  }

  async function assign(): Promise<boolean> {
    if (!canAct.value) { ElMessage.warning('请先填写订单号'); return false }
    if (!form.rescueOrgId) { ElMessage.warning('请填写救援机构ID'); return false }
    return act('assign', () => taskApi.agentAssign(form.caseId, Number(form.rescueOrgId), token()), '派单成功')
  }

  /**
   * 调度要带的「实际救援项目」。平台按这个值覆盖订单的救援项目，写死或猜错就会把
   * 搭电、换胎的单改成拖车，所以取订单自己的；手点调度时订单还没查过就补查一次。
   */
  async function rescueCategoryOf(caseId: string): Promise<string | undefined> {
    const cached = summary.value?.caseId === caseId ? summary.value.rescueCategory : undefined
    if (cached != null) return String(cached)
    try {
      const detail = await taskApi.queryOrder(caseId)
      summary.value = detail
      return detail.rescueCategory == null ? undefined : String(detail.rescueCategory)
    } catch {
      // 查不到就不带这个字段，宁可让平台保持原样，也别把项目改错
      return undefined
    }
  }

  async function dispatch(): Promise<boolean> {
    if (!canAct.value) { ElMessage.warning('请先填写订单号'); return false }
    if (!form.jisId) { ElMessage.warning('请填写技师ID (jisId)'); return false }
    return act('dispatch', async () => taskApi.dispatch(form.caseId, {
      rescueJsId: form.jisId,
      rescueVehId: form.vehId ? Number(form.vehId) : undefined,
      realRescueCategory: await rescueCategoryOf(form.caseId),
      dataTransMethod: 0,
      projectUnit: '',
      estArrDur: form.estArrDur,
      carOwnerObjection: 0,
    }, token()), '调度技师成功')
  }

  /** 技师签收 / 到达 / 开始 / 完成。位置用模拟走到的地方，没在跑就用起点 */
  async function technicianStep(step: TechStep) {
    if (!canAct.value) { ElMessage.warning('请先填写订单号'); return }
    const at = run.status?.currentPosition ?? form.originCoord
    const body: TechnicianActionRequest = {
      ...(form.taskId && { taskId: form.taskId }),
      ...(form.jisName && { handleUserName: form.jisName }),
      ...(form.companyId && { caseFromOrgId: Number(form.companyId) }),
      ...(at && { rescueRealAddressLon: Number(at.lon), rescueRealAddressLat: Number(at.lat) }),
    }
    const { send, statusName } = STEPS[step]
    if (!await act(step, () => send(form.caseId, body, token()), '操作成功')) return
    if (summary.value) summary.value = { ...summary.value, caseStatusName: statusName }
    if (step === 'complete') await run.stopAfterComplete()
  }

  return {
    summary, querying, query,
    fetchingTaskId, fetchTaskId, ensureWorkIdMatchesCase,
    acting, canAct, assign, dispatch, technicianStep,
  }
}

export type TaskOrder = UnwrapNestedRefs<ReturnType<typeof useTaskOrder>>
