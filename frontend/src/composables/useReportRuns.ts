import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'
import { isActive, reportRunApi, type ReportRun, type RunKind } from '@/api/reportRun'

const POLL_MS = 2000

/**
 * 某个页面最近几次运行，和服务器保持一致：有在跑的就轮询，只取变过的来源。
 * 报备用例批量的列表不带来源，`current` 是正在看的那次，选中时才取。
 */
export function useReportRuns(kind: RunKind, onFinished: (run: ReportRun) => void) {
  const runs = ref<ReportRun[]>([])
  const currentId = ref('')
  const loaded = ref(false)
  const error = ref('')
  const current = computed(() => runs.value.find((r) => r.id === currentId.value))

  let pollTimer: number | undefined
  let active = true

  /** 沿用已有的行对象，表格不闪、展开的行不收起来 */
  function merge(next: ReportRun) {
    const mine = runs.value.find((r) => r.id === next.id)
    if (!mine) {
      runs.value.unshift(next)
      return
    }
    const wasActive = isActive(mine)
    if (!next.sources) {
      // 概要：手上来源的版本没有变，下次还要从这个版本往后取
      Object.assign(mine, next, { rev: mine.sources ? mine.rev : next.rev })
    } else if (next.rev >= mine.rev || !mine.sources) {
      const rows = mine.sources ?? []
      const bySeq = new Map(rows.map((s) => [s.seq, s]))
      for (const s of next.sources) {
        const old = bySeq.get(s.seq)
        if (old) Object.assign(old, s)
        else rows.push(s)
      }
      Object.assign(mine, next, { sources: rows })
    }
    if (wasActive && !isActive(mine)) onFinished(mine)
  }

  async function refresh(id: string) {
    const mine = runs.value.find((r) => r.id === id)
    merge(await reportRunApi.view(id, mine?.sources ? mine.rev : undefined))
  }

  async function load() {
    try {
      const list = await reportRunApi.list(kind)
      runs.value = runs.value.filter((r) => list.some((n) => n.id === r.id))
      for (const n of [...list].reverse()) merge(n)
      if (!current.value) currentId.value = (runs.value.find(isActive) ?? runs.value[0])?.id ?? ''
      if (kind === 'cases' && currentId.value) await refresh(currentId.value)
      loaded.value = true
      error.value = ''
    } catch (e) {
      error.value = (e as Error).message || '网络错误'
    }
    schedulePoll()
  }

  /** 换一次来看；没取过来源的取一次 */
  async function open(id: string) {
    currentId.value = id
    if (current.value?.sources) return
    try {
      await refresh(id)
    } catch (e) {
      error.value = (e as Error).message || '网络错误'
    }
  }

  /** 发一条命令并收下结果；失败时 http 已经弹了原因，返回 undefined */
  async function command(request: () => Promise<ReportRun>): Promise<ReportRun | undefined> {
    try {
      const v = await request()
      merge(v)
      schedulePoll()
      return runs.value.find((r) => r.id === v.id)
    } catch {
      return undefined
    }
  }

  function schedulePoll() {
    window.clearTimeout(pollTimer)
    pollTimer = undefined
    if (active && !document.hidden && runs.value.some(isActive)) pollTimer = window.setTimeout(poll, POLL_MS)
  }

  async function poll() {
    try {
      await Promise.all(runs.value.filter(isActive).map((r) => refresh(r.id)))
    } catch {
      // 网络抖动 / 后端重启：下一拍再试
    }
    schedulePoll()
  }

  function onVisibility() {
    if (active && !document.hidden) void load()
  }

  onMounted(() => {
    document.addEventListener('visibilitychange', onVisibility)
    void load()
  })
  onActivated(() => {
    active = true
    // 第一次打开由 onMounted 加载，这里只管切回来
    if (loaded.value || error.value) void load()
  })
  onDeactivated(() => {
    active = false
    window.clearTimeout(pollTimer)
  })
  onBeforeUnmount(() => {
    active = false
    window.clearTimeout(pollTimer)
    document.removeEventListener('visibilitychange', onVisibility)
  })

  return { runs, currentId, current, loaded, error, load, open, command }
}
