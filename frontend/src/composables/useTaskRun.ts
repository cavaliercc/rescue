import { computed, onUnmounted, ref, type UnwrapNestedRefs } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { taskApi } from '@/api/task'
import { formatDuration } from '@/utils/format'
import { uploadTaskPhotos } from '@/utils/taskPhotos'
import type { ReportLog, TaskStartParams, TaskState, TaskStatus } from '@/types/task'

const POLL_MS = 5000
const LOG_ROWS = 5
/** 连着这么多次查不到进度，页面上提示后端连不上 */
const MAX_MISSES = 3
/** 跑完后停一下再清空页面，让人看得到「已完成」 */
const RESET_DELAY_MS = 1500

/** 单任务模拟的运行：启动、暂停、继续、停止、补传照片，每 5 秒查一次进度和上报日志 */
export function useTaskRun(on: { completed: () => void; reset: () => void }) {
  const state = ref<TaskState>('idle')
  const status = ref<TaskStatus | null>(null)
  /** 没有任务在跑，可以改配置、开始新任务。在别处被停掉的任务留着显示「已停止」，也算 */
  const isIdle = computed(() => state.value === 'idle' || state.value === 'stopped')
  const taskId = () => status.value?.taskId || ''

  /** 页面上每操作一次任务就变：查进度的途中变过，那次查到的就是旧的，不能拿来盖掉新状态 */
  let changes = 0

  function clear() {
    changes++
    misses.value = 0
    state.value = 'idle'
    status.value = null
  }

  // ── 进度和日志 ──

  const logs = ref<ReportLog[]>([])
  const logTotal = ref(0)
  const misses = ref(0)
  const backendError = computed(() => misses.value >= MAX_MISSES)
  let timer: ReturnType<typeof setInterval> | null = null

  function startPolling() {
    stopPolling()
    timer = setInterval(poll, POLL_MS)
  }

  function stopPolling() {
    if (timer) clearInterval(timer)
    timer = null
  }
  onUnmounted(stopPolling)

  async function fetchLogs() {
    try {
      const result = await taskApi.getLogs(taskId(), 1, LOG_ROWS)
      logs.value = result.logs
      logTotal.value = result.total
    } catch {
      // 日志只是给人看的，取不到就等下一次
    }
  }

  async function poll() {
    const at = changes
    try {
      const next = await taskApi.getStatus(taskId())
      if (at !== changes) return
      status.value = next
      state.value = next.state
      misses.value = 0
      fetchLogs()

      if (next.state === 'completed') {
        changes++
        stopPolling()
        on.completed()
        ElMessage.success('任务已完成，页面已重置')
        setTimeout(reset, RESET_DELAY_MS)
      }
      if (next.state === 'stopped') stopPolling()
    } catch {
      if (at === changes) misses.value++
    }
  }

  function reset() {
    clear()
    logs.value = []
    logTotal.value = 0
    on.reset()
  }

  /** 刷新页面后接着显示还在跑的任务 */
  async function restore(workId: string) {
    // 首次进入无任务号时跳过恢复查询，避免后端返回“任务不存在”被全局拦截器弹出
    if (!workId) return
    try {
      const running = await taskApi.getStatus(workId)
      if (running.state !== 'running' && running.state !== 'paused') return
      status.value = running
      state.value = running.state
      startPolling()
      fetchLogs()
    } catch {
      // 没有在跑的任务
    }
  }

  // ── 控制 ──

  const starting = ref(false)
  const controlling = ref(false)
  const uploading = ref(false)

  async function start(params: TaskStartParams) {
    starting.value = true
    try {
      const result = await taskApi.start(params)
      changes++
      // 第一次查到进度前（5 秒）先显示已知的：还没上报、停在起点
      status.value = {
        taskId: result.taskId,
        caseId: params.caseId,
        state: 'running',
        reportedCount: 0,
        totalPoints: result.totalPoints,
        progress: 0,
        remainingTime: result.estimatedDuration,
        currentPosition: { lon: params.origin.lon, lat: params.origin.lat },
        lastReportTime: '',
        lastReportSuccess: false,
        autoTechnicianFlow: params.autoTechnicianFlow,
        uploadPhotos: params.uploadPhotos,
      }
      state.value = 'running'
      ElMessage.success(`任务已启动，共 ${result.totalPoints} 个采样点，预计 ${formatDuration(result.estimatedDuration)}`)
      startPolling()
      fetchLogs()
    } catch (e) {
      ElMessage.error((e as Error).message)
    } finally {
      starting.value = false
    }
  }

  async function control(action: () => Promise<void>) {
    controlling.value = true
    try {
      await action()
    } catch (e) {
      ElMessage.error((e as Error).message)
    } finally {
      changes++
      controlling.value = false
    }
  }

  const pause = () => control(async () => {
    await taskApi.pause(taskId())
    state.value = 'paused'
    ElMessage.info('任务已暂停')
  })

  const resume = () => control(async () => {
    await taskApi.resume(taskId())
    state.value = 'running'
    ElMessage.success('任务已继续')
  })

  async function stop() {
    try {
      await ElMessageBox.confirm('确定要停止当前任务吗？进度将清零。', '停止任务', {
        type: 'warning',
        confirmButtonText: '停止',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      })
    } catch {
      return
    }
    await control(async () => {
      await taskApi.stop(taskId())
      stopPolling()
      clear()
      ElMessage.info('任务已停止')
    })
  }

  /** 订单已经手动点了完成：模拟还在跑就一起停掉，停不掉不影响订单 */
  async function stopAfterComplete() {
    if (isIdle.value) return
    try {
      await taskApi.stop(taskId())
      stopPolling()
      clear()
      ElMessage.info('任务已自动停止')
    } catch {
      // 同上
    }
  }

  async function uploadPhotos(caseId: string) {
    if (!caseId || !taskId()) {
      ElMessage.warning('请先加载任务信息')
      return
    }
    uploading.value = true
    try {
      await uploadTaskPhotos(caseId, taskId())
      ElMessage.success('照片上传触发成功')
    } catch (e) {
      ElMessage.error((e as Error).message || '照片上传失败')
    } finally {
      uploading.value = false
    }
  }

  return {
    state, status, isIdle, logs, logTotal, backendError,
    starting, controlling, uploading,
    start, pause, resume, stop, stopAfterComplete, uploadPhotos, restore,
  }
}

export type TaskRun = UnwrapNestedRefs<ReturnType<typeof useTaskRun>>
