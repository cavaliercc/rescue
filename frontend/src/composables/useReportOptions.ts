import { computed, reactive, ref } from 'vue'
import { reportApi, type ReportCategory, type ReportScene } from '@/api/report'
import { reportCfgApi, type PlatformCategoryNode } from '@/api/reportCfg'

export interface ReportSceneOption {
  id: number
  label: string
  disabled: boolean
  /** 平台分支的录入类型 typeInCategory：-1 文本说明 / 0 预约时间 / >0 补贴类 */
  inputType: number
}

/**
 * 模拟报备的参数和候选项。报备类型 / 场景的候选**以平台为准**：拉 listCategoryByCompanyIdForApp（平台按客户 + 服务类型
 * 算好哪些配置对这批单生效），再按名字映射回本地场景——本地那条才是模拟报备真正跑的规则，
 * 所以平台上有、本地没有同名的只列出来置灰，不给选。
 */
export function useReportOptions(orgId: () => number | undefined, rescueType: () => number) {
  const report = reactive({
    enabled: false,
    /** [一级] 或空（= 全部） */
    categoryPath: [] as number[],
    /** '' = 按订单来源 / 服务类型自动匹配 */
    sceneId: '' as number | '',
    random: false,
    trigger: 'signed',
    remark: '',
    /** 预约时间类：yyyy-MM-dd HH:mm:ss，空 = 随机 */
    bookTime: '',
    /** 补贴类：预估里程 / 补贴子类型 / 金额，空 = 随机 */
    mile: undefined as number | undefined,
    subType: '' as number | '',
    amount: undefined as number | undefined,
    /** 真往平台写记录的开关：每次默认开，不沿用上次的选择——上次关掉后很容易以为在报备、其实平台上什么都没有 */
    syncPlatform: true,
  })

  const localCategories = ref<ReportCategory[]>([])
  const localScenes = ref<ReportScene[]>([])
  const tree = ref<PlatformCategoryNode[]>([])
  /** 补贴子类型候选，随分类树一起回传（AllowanceSubType） */
  const subTypes = ref<Array<{ key: number; value: string }>>([])
  const loading = ref(false)
  const error = ref('')
  let treeKey = ''

  async function load(force = false) {
    const company = orgId()
    if (!company) {
      tree.value = []
      treeKey = ''
      error.value = '先填「来源机构ID」，平台按它算哪些报备配置适用'
      return
    }
    const key = `${company}:${rescueType()}`
    if (!force && treeKey === key) return
    loading.value = true
    error.value = ''
    try {
      if (!localCategories.value.length) {
        const cfg = await reportApi.config()
        localCategories.value = cfg.categories
        localScenes.value = cfg.scenes
      }
      const res = await reportCfgApi.appCategories(company, rescueType())
      tree.value = res.list ?? []
      subTypes.value = res.AllowanceSubType ?? []
      treeKey = key
      if (!tree.value.length) error.value = '平台上没有适用于该客户 / 服务类型的报备配置'
    } catch {
      tree.value = []
      treeKey = ''
      error.value = '报备配置拉取失败'
    } finally {
      loading.value = false
    }
  }

  /** 平台分类 = 本地一级（平台没有二级这层） */
  const localL1 = (name: string) => localCategories.value.find((c) => !c.parentId && c.name === name)

  /** 平台场景 → 本地场景：先在同名一级下面（跨它的各个二级）找，再退回只按场景名对 */
  function localSceneOf(catName: string, sceneName: string) {
    const l1 = localL1(catName)
    const l2 = new Set(localCategories.value.filter((c) => l1 && c.parentId === l1.id).map((c) => c.id))
    return localScenes.value.find((s) => s.name === sceneName && l2.has(s.categoryId))
      ?? localScenes.value.find((s) => s.name === sceneName)
  }

  const categoryOptions = computed(() => tree.value.map((cat) => {
    const mine = localL1(cat.categoryName)
    return { value: mine?.id ?? -1, label: cat.categoryName + (mine ? '' : '（本地无同名类型）'), disabled: !mine }
  }))

  const sceneOptions = computed<ReportSceneOption[]>(() => {
    const out: ReportSceneOption[] = []
    for (const cat of tree.value) {
      if (report.categoryPath.length && localL1(cat.categoryName)?.id !== report.categoryPath[0]) continue
      for (const scene of cat.children ?? []) {
        const mine = localSceneOf(cat.categoryName, scene.categoryName)
        const branch = (scene.detailList ?? [])[0]
        const kind = branch?.typeInCategoryDesc ? `（${branch.typeInCategoryDesc}）` : ''
        out.push({
          id: mine?.id ?? -1,
          label: scene.categoryName + kind + (mine?.enabled ? '' : mine ? '（本地已停用）' : '（本地无同名场景）'),
          disabled: !mine?.enabled,
          inputType: Number(branch?.typeInCategory ?? -1),
        })
      }
    }
    return out
  })

  /** 选中场景的录入类型（提交平台时也按它组装入参）；自动匹配时每单命中的场景不同，返回 null，只给一个说明文字框 */
  const inputKind = computed<'text' | 'book' | 'subsidy' | null>(() => {
    const opt = report.sceneId === '' ? undefined : sceneOptions.value.find((o) => o.id === report.sceneId)
    if (!opt) return null
    return opt.inputType === 0 ? 'book' : opt.inputType > 0 ? 'subsidy' : 'text'
  })

  /** 填的预约时间已经过去了 */
  const bookTimePassed = () =>
    report.enabled && inputKind.value === 'book' && !!report.bookTime
    && new Date(report.bookTime.replace(' ', 'T')).getTime() < Date.now()

  /** 传给后端的报备参数（键名同 TaskStartRequest）；没开回 undefined */
  function params(autoFlow: boolean): Record<string, unknown> | undefined {
    if (!report.enabled) return undefined
    const scene = report.sceneId === '' ? undefined : report.sceneId
    const path = report.categoryPath
    return {
      reportEnabled: true,
      reportSceneId: scene,
      reportCategoryId: scene === undefined && path.length ? path[path.length - 1] : undefined,
      reportRandom: report.random,
      reportTrigger: autoFlow ? report.trigger : 'start',
      reportRemark: report.remark || undefined,
      reportSyncPlatform: report.syncPlatform,
      ...(inputKind.value === 'book' && { reportInputValue: report.bookTime || undefined }),
      ...(inputKind.value === 'subsidy' && {
        reportInputValue: report.amount ? String(report.amount) : undefined,
        reportSubType: report.subType === '' ? undefined : report.subType,
        reportMile: report.mile || undefined,
      }),
    }
  }

  /** 恢复上次填的；同步开关不沿用，过去的预约时间也不沿用 */
  function restore(saved: unknown) {
    if (!saved || typeof saved !== 'object') return
    const { syncPlatform: _drop, ...rest } = saved as Partial<typeof report>
    if (rest.bookTime && new Date(rest.bookTime.replace(' ', 'T')).getTime() < Date.now()) delete rest.bookTime
    Object.assign(report, rest)
  }

  return { report, categoryOptions, sceneOptions, subTypes, inputKind, loading, error, load, bookTimePassed, params, restore }
}
