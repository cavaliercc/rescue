import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { agentApi, type BatchItem } from '@/api/agent'
import {
  multiOrderApi,
  type OrderListView, type OrderPage, type OrderRow, type OtherBatch, type PreEntry, type SendJob, type SimBatch, type SimulateRequest,
} from '@/api/multiOrder'
import type { CreateOrderRequest } from '@/types/task'

const SAVE_DELAY_MS = 800
const RETRY_MS = 5000
/** 发单 / 接单 */
const POLL_BUSY_MS = 2000
const POLL_SIM_MS = 5000
const POLL_OTHER_MS = 15_000

/**
 * 待发列表和服务器保持一致：本地改动攒一下再存，后台在发单 / 接单 / 模拟时轮询进度。
 * 存的时候带着手上的版本，对不上（别的页面改过）就换成服务器上的，不覆盖。
 */
export function useMultiOrderList(page: OrderPage, on: {
  sent: (job: SendJob) => void
  accepted: (job: SendJob) => void
  simulated: (batch: SimBatch) => void
}) {
  const rows = ref<OrderRow[]>([])
  const job = ref<SendJob | null>(null)
  const sim = ref<Record<string, BatchItem>>({})
  const simBatch = ref<SimBatch | null>(null)
  const otherBatch = ref<OtherBatch | null>(null)
  const acceptJob = ref<SendJob | null>(null)
  const pre = ref<Record<string, PreEntry[]>>({})
  const loaded = ref(false)
  const error = ref('')

  const sending = computed(() => !!job.value && job.value.state !== 'finished')
  const accepting = computed(() => !!acceptJob.value && acceptJob.value.state !== 'finished')
  const simulating = computed(() => simBatch.value?.state === 'running' || simBatch.value?.state === 'stopping')

  let rev = 0
  let dirty = false
  let saving: Promise<void> | null = null
  let saveTimer: number | undefined
  let pollTimer: number | undefined
  let active = true
  /** 发单 / 接单 / 停止 / 模拟的请求开始和结束各加一：轮询途中变过，那次轮询的结果就是旧的 */
  let commands = 0

  /** 沿用已有的行对象和数组，表格不闪、滚动位置不丢 */
  function mergeRows(next: OrderRow[]) {
    const mine = new Map(rows.value.map((r) => [r.key, r]))
    rows.value.splice(0, rows.value.length, ...next.map((n) => Object.assign(mine.get(n.key) ?? {}, n) as OrderRow))
  }

  function apply(v: OrderListView) {
    const wasSending = sending.value
    const wasAccepting = accepting.value
    const wasSimulating = simulating.value
    // 有没存上去的改动时先不换，存的时候再比版本
    if (v.rows && !dirty) {
      mergeRows(v.rows)
      rev = v.rev
    }
    job.value = v.job ?? null
    sim.value = v.sim
    simBatch.value = v.simBatch ?? null
    otherBatch.value = v.otherBatch ?? null
    acceptJob.value = v.accept ?? null
    pre.value = v.pre ?? {}
    if (wasSending && !sending.value && job.value) on.sent(job.value)
    if (wasAccepting && !accepting.value && acceptJob.value) on.accepted(acceptJob.value)
    if (wasSimulating && !simulating.value && simBatch.value) on.simulated(simBatch.value)
    schedulePoll()
  }

  function replaceWith(v: OrderListView, message: string) {
    dirty = false
    window.clearTimeout(saveTimer)
    saveTimer = undefined
    apply(v)
    ElMessage.warning(message)
  }

  async function load() {
    try {
      apply(await multiOrderApi.view(page))
      loaded.value = true
      error.value = ''
    } catch (e) {
      error.value = (e as Error).message || '网络错误'
    }
  }

  // ── 存 ──

  /** 改了行就调一次；{@code delay} 内的多次改动合成一次存 */
  function touch(delay = SAVE_DELAY_MS) {
    dirty = true
    if (saveTimer === undefined) saveTimer = window.setTimeout(flush, delay)
  }

  async function flush(): Promise<void> {
    window.clearTimeout(saveTimer)
    saveTimer = undefined
    if (saving) await saving
    if (!dirty || !loaded.value) return
    dirty = false
    saving = (async () => {
      try {
        const v = await multiOrderApi.save(page, rev, rows.value)
        if (v.conflict) replaceWith(v, '这份列表在别的页面改过，已换成最新的')
        else rev = v.rev
        error.value = ''
      } catch (e) {
        dirty = true
        error.value = `列表没存上：${(e as Error).message || '网络错误'}`
        if (active && saveTimer === undefined) saveTimer = window.setTimeout(flush, RETRY_MS)
      } finally {
        saving = null
      }
    })()
    await saving
  }

  // ── 后台任务 ──

  async function command(request: () => Promise<OrderListView>): Promise<OrderListView> {
    commands++
    try {
      return await request()
    } finally {
      commands++
    }
  }

  /** 返回 false = 列表在别处改过，没有开始 */
  async function send(bodies: Record<string, CreateOrderRequest>, intervalMs: number): Promise<boolean> {
    await flush()
    const v = await command(() => multiOrderApi.send(page, { rev, rows: rows.value, bodies, intervalMs }))
    if (v.conflict) {
      replaceWith(v, '这份列表在别的页面改过，已换成最新的，核对后再提交')
      return false
    }
    dirty = false
    apply(v)
    return true
  }

  async function stopSending() {
    apply(await command(() => multiOrderApi.stop(page)))
  }

  async function accept(entries: PreEntry[], intervalMs: number) {
    await flush() // 后端只接列表里有的单
    apply(await command(() => multiOrderApi.accept(entries, intervalMs)))
  }

  async function stopAccepting() {
    apply(await command(() => multiOrderApi.stopAccepting()))
  }

  async function simulate(body: SimulateRequest) {
    await flush()
    apply(await command(() => multiOrderApi.simulate(page, body)))
  }

  async function stopSimulating() {
    if (!simBatch.value) return
    await agentApi.stopBatch(simBatch.value.batchId)
    await poll()
  }

  // ── 轮询 ──

  function schedulePoll() {
    window.clearTimeout(pollTimer)
    pollTimer = undefined
    if (!active || document.hidden) return
    const every = sending.value || accepting.value ? POLL_BUSY_MS : simulating.value ? POLL_SIM_MS : otherBatch.value ? POLL_OTHER_MS : 0
    if (every) pollTimer = window.setTimeout(poll, every)
  }

  async function poll() {
    window.clearTimeout(pollTimer)
    pollTimer = undefined
    if (!loaded.value) return load()
    const at = commands
    try {
      const v = await multiOrderApi.view(page, rev)
      if (at === commands) apply(v)
      else schedulePoll()
    } catch {
      schedulePoll() // 网络抖动 / 后端重启：下一拍再试
    }
  }

  function onVisibility() {
    if (document.hidden) void flush()
    else if (active) void poll()
  }

  onMounted(() => {
    document.addEventListener('visibilitychange', onVisibility)
    void load()
  })
  onActivated(() => {
    active = true
    // 第一次打开由 onMounted 加载，这里只管切回来；上次没加载成功的重来
    if (loaded.value || error.value) void poll()
  })
  onDeactivated(() => {
    active = false
    window.clearTimeout(pollTimer)
    void flush()
  })
  onBeforeUnmount(() => {
    active = false
    window.clearTimeout(pollTimer)
    document.removeEventListener('visibilitychange', onVisibility)
    void flush()
  })

  return {
    rows, job, sim, simBatch, otherBatch, acceptJob, pre, loaded, error, sending, accepting, simulating,
    load, touch, flush, poll, send, stopSending, accept, stopAccepting, simulate, stopSimulating,
  }
}
