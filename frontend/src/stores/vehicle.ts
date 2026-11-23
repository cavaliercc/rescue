import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { vehicleApi } from '@/api/vehicle'
import type { ExpireCount } from '@/api/vehicle'
import { dictOptions } from '@/utils/vehicleMapper'

/**
 * 车辆管理的共享数据：数据字典、供应商名录、工作台提醒计数。
 *
 * 车辆列表本身不放这里——列表是服务端分页的（平台上有 7000+ 辆），
 * 每个子页按自己的筛选条件去拉，放进 store 反而要维护一堆缓存失效。
 */

/** 平台字典类别 */
export const DICT_VEH_TYPE = 'RESCUE_VEH_TYPE'
export const DICT_RESCUE_CATEGORY = 'RESCUE_CATEGORY'

export interface CompanyOption {
  companyId: number
  companyName: string
  provinceName: string
  cityName: string
  countyName: string
  /** 代理商视图下新增/编辑要一并提交的省市区编码 */
  provinceCode: string
  cityCode: string
  countyCode: string
}

export const useVehicleStore = defineStore('vehicle', () => {
  const vehTypes = ref<Array<{ value: string; label: string }>>([])
  const categories = ref<Array<{ value: string; label: string }>>([])
  const companies = ref<CompanyOption[]>([])

  const expireCount = ref<ExpireCount>({
    annualInspectExpireCount: 0,
    insuranceExpireCount: 0,
    notUpdatedCount: 0,
  })
  const waitApproveCount = ref(0)

  let dictLoaded = false
  let companiesLoaded = false

  /** 车型与服务项目都以平台字典为准，界面下拉直接用它 */
  async function loadDicts(force = false) {
    if (dictLoaded && !force) return
    const [types, cats] = await Promise.all([
      vehicleApi.dict(DICT_VEH_TYPE).catch(() => ({ list: [] })),
      vehicleApi.dict(DICT_RESCUE_CATEGORY).catch(() => ({ list: [] })),
    ])
    vehTypes.value = dictOptions(types.list)
    categories.value = dictOptions(cats.list)
    dictLoaded = true
  }

  /** 供应商名录（平台侧省市区 + 名称筛选、供应商侧切换身份都用它） */
  async function loadCompanies(force = false) {
    if (companiesLoaded && !force) return
    const res = await vehicleApi
      .companyList({ startRow: 0, maxSize: 1000, companyType: 2 })
      .catch(() => ({ list: [], totalNum: 0 }))
    companies.value = (res.list || []).map((c) => ({
      companyId: Number(c.companyId),
      companyName: String(c.companyName ?? ''),
      provinceName: String(c.provinceName ?? ''),
      cityName: String(c.cityName ?? ''),
      countyName: String(c.countyName ?? ''),
      provinceCode: String(c.provinceCode ?? ''),
      cityCode: String(c.cityCode ?? ''),
      countyCode: String(c.countyCode ?? ''),
    }))
    companiesLoaded = true
  }

  /**
   * 工作台/页头的提醒计数。
   * 传 companyId 可收窄到某个供应商（实测 notUpdatedCount 会从全平台 7421 变成该供应商的条数）。
   */
  async function loadReminders(companyId?: number) {
    const [count, wait] = await Promise.all([
      vehicleApi.expireCount(companyId).catch(() => null),
      vehicleApi.waitApproveCount().catch(() => null),
    ])
    if (count?.detail) expireCount.value = count.detail
    if (wait) waitApproveCount.value = Number(wait.count) || 0
  }

  const reminders = computed(() => ({
    inspectionSoon: expireCount.value.annualInspectExpireCount,
    policySoon: expireCount.value.insuranceExpireCount,
    notUpdated: expireCount.value.notUpdatedCount,
    pendingAll: waitApproveCount.value,
  }))

  function categoryLabel(code: string): string {
    return categories.value.find((c) => c.value === String(code))?.label || String(code)
  }

  function vehTypeLabel(code: string): string {
    return vehTypes.value.find((t) => t.value === String(code))?.label || String(code)
  }

  return {
    vehTypes, categories, companies,
    expireCount, waitApproveCount, reminders,
    loadDicts, loadCompanies, loadReminders,
    categoryLabel, vehTypeLabel,
  }
})
