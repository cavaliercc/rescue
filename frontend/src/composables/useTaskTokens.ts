import { computed, onMounted, onUnmounted, reactive, ref, type UnwrapNestedRefs } from 'vue'
import { ElMessage } from 'element-plus'
import { taskApi } from '@/api/task'
import { onEsbTokenChanged } from '@/stores/externalToken'
import type { TaskForm } from './useTaskForm'

export const TECHS = [
  { key: 'hu' as const, label: '胡伟', button: '获取胡伟技师token', hint: '点击获取技师 token' },
  { key: 'chen' as const, label: '陈123456', button: '获取陈123456技师token', hint: '点击获取陈123456技师 token' },
]
type TechKey = (typeof TECHS)[number]['key']
/** 调用身份：坐席自动登录，或某位技师 */
type TokenSource = 'auto' | TechKey

/**
 * 单任务模拟用的平台令牌：坐席自动登录、两位技师各自登录，以及请求实际用哪一个。
 * 技师登录成功会把他的 ID、姓名填进表单——签收人必须和派单技师一致。
 */
export function useTaskTokens(form: Pick<TaskForm, 'jisId' | 'jisName'>) {
  const esbToken = ref(localStorage.getItem('esb_token') || '')
  const esbManual = ref(false)
  const tokenLoading = ref(false)
  const tokenHint = ref('页面加载时自动获取')

  // 顶栏「令牌」里换了坐席令牌：跟着换，不然下面的请求一直带着旧令牌
  onUnmounted(onEsbTokenChanged((token) => {
    esbToken.value = token
    esbManual.value = !!token
    tokenHint.value = token ? '已换成顶栏「令牌」里手动填写的令牌' : '手动令牌已清除，点「重新获取」走自动登录'
  }))

  async function fetchToken(force = false) {
    tokenLoading.value = true
    try {
      const res = force ? await taskApi.refreshToken() : await taskApi.autoLogin()
      esbToken.value = res.token
      esbManual.value = !!res.manual
      localStorage.setItem('esb_token', res.token)
      tokenHint.value = res.manual ? '使用顶栏「令牌」里手动填写的令牌' : force ? '已重新获取 token' : '自动登录成功'
    } catch (e: unknown) {
      tokenHint.value = e instanceof Error ? e.message : '自动获取失败'
      ElMessage.error('ESB Token 自动获取失败')
    } finally {
      tokenLoading.value = false
    }
  }

  async function copy(text: string, done: string) {
    if (!text) return
    try {
      await navigator.clipboard.writeText(text)
      ElMessage.success(done)
    } catch {
      ElMessage.error('复制失败，请手动选择复制')
    }
  }
  const copyAutoToken = () => copy(esbToken.value, '已复制 ESB Token')

  const techState = reactive<Record<TechKey, { token: string; loading: boolean; hint: string }>>({
    hu: { token: '', loading: false, hint: TECHS[0].hint },
    chen: { token: '', loading: false, hint: TECHS[1].hint },
  })
  const labelOf = (key: TechKey) => TECHS.find((t) => t.key === key)!.label

  async function fetchTech(key: TechKey) {
    const state = techState[key]
    state.loading = true
    try {
      const res = await taskApi.appLogin(key)
      state.token = res.token
      state.hint = `${labelOf(key)}技师登录成功`
      const user = res.user as { acctId?: string | number; realName?: string } | undefined
      // 登录期间若已切到另一位技师，别用这位的ID/姓名覆盖
      if (tokenSource.value === key || tokenSource.value === 'auto') {
        if (user?.acctId) form.jisId = String(user.acctId)
        if (user?.realName) form.jisName = String(user.realName)
        if (user?.acctId || user?.realName) ElMessage.success('已自动填入技师ID与姓名')
      }
    } catch (e: unknown) {
      state.token = ''
      state.hint = e instanceof Error ? e.message : '获取失败'
      ElMessage.error(`${labelOf(key)}技师 Token 获取失败`)
    } finally {
      state.loading = false
    }
  }
  const copyTech = (key: TechKey) => copy(techState[key].token, `已复制${labelOf(key)}技师 Token`)

  const tokenSource = ref<TokenSource>((localStorage.getItem('token_source') as TokenSource) || 'auto')
  /** 切到某位技师就立即登录取 token，并同步技师ID/姓名 */
  function onTokenSourceChange() {
    localStorage.setItem('token_source', tokenSource.value)
    const key = tokenSource.value
    if ((key === 'hu' || key === 'chen') && !techState[key].loading) fetchTech(key)
  }

  /** 请求实际带的令牌 */
  const activeToken = computed(() => {
    const key = tokenSource.value
    return key === 'hu' || key === 'chen' ? techState[key].token : esbToken.value
  })

  onMounted(() => {
    if (!esbToken.value) fetchToken()
    else tokenHint.value = '已从本地缓存恢复'
    // 上次选的是技师：刷新页面后技师 token 不在内存里，自动重新获取
    const key = tokenSource.value
    if (key === 'hu' || key === 'chen') fetchTech(key)
  })

  return {
    esbToken, esbManual, tokenLoading, tokenHint, fetchToken, copyAutoToken,
    techState, fetchTech, copyTech,
    tokenSource, onTokenSourceChange, activeToken,
  }
}

export type TaskTokens = UnwrapNestedRefs<ReturnType<typeof useTaskTokens>>
