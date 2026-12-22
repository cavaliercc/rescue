import { nextTick, onUnmounted, ref, watch, type Ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { agentApi, AgentAuthError } from '@/api/agent'

/**
 * AI助手对话的存取：localStorage 是本浏览器的底稿（立刻写），服务器是存档（停手 1 秒后写），换浏览器从「历史对话」打开。
 * 同一个对话在两处打开、别处先存了：本地这份另存成新对话，两边都不丢。
 */
const TURNS_KEY = 'agentChat'
const META_KEY = 'agentChatMeta'
const KEEP_TURNS = 60
/** nginx 请求体上限 1 MB，留点余量 */
const MAX_BYTES = 800_000
const SAVE_DELAY = 1000
const RETRY_DELAY = 30_000

interface Meta {
  id: string
  /** 服务器上的版本；0 = 还没存过 */
  rev: number
  title: string
  owner: string
  /** 有改动还没存到服务器 */
  dirty: boolean
}

interface TurnLike {
  role: 'user' | 'assistant'
  content: string
  steps?: { preview?: string }[]
}

/** 站点走 http，crypto.randomUUID 只有 https / localhost 才有 */
function newId() {
  const b = crypto.getRandomValues(new Uint8Array(16))
  return Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('')
}

function readJson(key: string): any {
  try {
    return JSON.parse(localStorage.getItem(key) || 'null')
  } catch {
    return null
  }
}

function writeJson(key: string, v: unknown) {
  try {
    localStorage.setItem(key, JSON.stringify(v))
  } catch {
    // 存不下就只靠服务器那份
  }
}

/** 太大就先丢工具返回的预览，再丢最早的几条 */
function fit<T extends TurnLike>(turns: T[]): T[] {
  const size = (v: unknown) => new Blob([JSON.stringify(v)]).size
  let out = turns.slice(-KEEP_TURNS)
  if (size(out) <= MAX_BYTES) return out
  out = out.map((t) => (t.steps ? { ...t, steps: t.steps.map((s) => ({ ...s, preview: undefined })) } : t))
  while (out.length > 1 && size(out) > MAX_BYTES) out = out.slice(1)
  return out
}

/** `normalize`：把存下来的内容整理成能显示的（比如当时在执行的操作） */
export function useAgentConversation<T extends TurnLike>(owner: string, normalize: (raw: T[]) => T[], onAuthLost: () => void) {
  const fresh = (): Meta => ({ id: newId(), rev: 0, title: '', owner, dirty: false })

  const savedMeta = readJson(META_KEY) as Meta | null
  // 换了账号登录：上一个人的对话不带过来（他的那份在服务器上）
  const mine = !savedMeta || savedMeta.owner === owner
  const rawTurns = mine ? readJson(TURNS_KEY) : null
  const turns = ref(normalize(Array.isArray(rawTurns) ? rawTurns : [])) as Ref<T[]>
  let meta: Meta = mine && savedMeta?.id ? savedMeta : fresh()
  // 以前只存在浏览器里的对话，第一次打开时补存一份
  if (!meta.rev && turns.value.length) meta.dirty = true

  const saveFailed = ref(false)
  let applying = false
  let timer = 0
  let saving: Promise<void> | null = null

  function writeLocal() {
    writeJson(TURNS_KEY, turns.value.slice(-KEEP_TURNS))
    writeJson(META_KEY, meta)
  }

  function schedule(ms: number) {
    window.clearTimeout(timer)
    timer = window.setTimeout(flush, ms)
  }

  watch(turns, () => {
    if (!applying) {
      meta.dirty = true
      schedule(SAVE_DELAY)
    }
    writeLocal()
  }, { deep: true })

  /** 换成另一段内容，不算用户改动 */
  async function apply(next: T[], m: Meta) {
    window.clearTimeout(timer)
    applying = true
    meta = m
    turns.value = next
    writeLocal()
    await nextTick()
    applying = false
  }

  /** 把没存的存上；同一时间只有一个在存 */
  async function flush(): Promise<void> {
    window.clearTimeout(timer)
    while (saving) await saving
    if (!meta.dirty || !turns.value.length) return
    saving = doSave()
    try {
      await saving
    } finally {
      saving = null
    }
  }

  async function doSave() {
    // 最多两次：版本对不上时换个编号另存
    for (let i = 0; i < 2 && meta.dirty; i++) {
      const m = meta
      m.title ||= (turns.value.find((t) => t.role === 'user')?.content || '后台提醒').trim().slice(0, 60)
      m.dirty = false
      try {
        const res = await agentApi.saveConversation({ id: m.id, rev: m.rev, title: m.title, turns: fit(turns.value) })
        saveFailed.value = false
        if (res.conflict) {
          m.id = newId()
          m.rev = 0
          m.dirty = true
          ElMessage.info('这个对话在别处改过或已删除，当前内容另存成了新对话')
        } else {
          m.rev = res.rev
          if (m.dirty) schedule(SAVE_DELAY) // 存的时候又有新内容
          i = 2
        }
      } catch (e) {
        m.dirty = true
        if (e instanceof AgentAuthError) onAuthLost()
        else {
          saveFailed.value = true
          schedule(RETRY_DELAY)
        }
        i = 2
      }
      writeLocal()
    }
  }

  /** 离开当前对话前先存好；存不上就问一声。返回能不能离开 */
  async function leave(): Promise<boolean> {
    await flush()
    if (!meta.dirty || !turns.value.length) return true
    return ElMessageBox.confirm('当前对话还没存到服务器，继续的话会丢掉没存的部分。', '对话没存上', {
      type: 'warning', confirmButtonText: '继续', cancelButtonText: '留在这里',
    }).then(() => true, () => false)
  }

  async function startNew() {
    if (await leave()) await apply([], fresh())
  }

  async function open(id: string) {
    if (id === meta.id || !(await leave())) return
    const got = await agentApi.conversation(id)
    if (!got) throw new Error('这个对话已经不在了')
    await apply(normalize(got.turns as T[]), { id: got.id, rev: got.rev, title: got.title, owner, dirty: false })
  }

  async function remove(id: string) {
    while (saving) await saving
    await agentApi.deleteConversation(id)
    if (id === meta.id) await apply([], fresh())
  }

  /** 打开页面时和服务器对一次：别处接着聊过就换成新的 */
  async function sync() {
    if (meta.rev > 0) {
      const m = meta
      try {
        const got = await agentApi.conversation(m.id)
        if (meta !== m) return
        if (!m.dirty) {
          if (!got) Object.assign(m, { id: newId(), rev: 0 })
          else if (got.rev > m.rev) await apply(normalize(got.turns as T[]), { ...m, rev: got.rev, title: got.title })
        }
      } catch (e) {
        if (e instanceof AgentAuthError) return onAuthLost()
        // 连不上就先用本地的，下次改动时再存
      }
    }
    await flush()
  }

  onUnmounted(() => {
    flush()
  })

  return { turns, saveFailed, sync, startNew, open, remove, currentId: () => meta.id }
}
