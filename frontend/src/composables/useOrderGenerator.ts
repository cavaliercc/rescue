import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, type CascaderProps } from 'element-plus'
import type { OrderCond, OrderRow } from '@/api/multiOrder'
import type { CreateOrderRequest } from '@/types/task'
import { CATEGORIES_NEED_DEST } from '@/constants/rescue'
import { platePrefixOf, randomAccidentNo, randomName, randomPhone, randomPlate } from '@/utils/mock'
import { fetchDistrict, pickDestination, randomPointInCircle, regeoPoint, type DistrictNode } from '@/utils/amap'

const COND_KEY = 'multiOrderCond'

let seq = 0
export function newKey(): string {
  return `${Date.now().toString(36)}-${(seq++).toString(36)}-${Math.random().toString(36).slice(2, 6)}`
}

export function emptyRow(): OrderRow {
  return {
    key: newKey(), status: 'pending', caseId: '', message: '',
    vehNo: '', userName: '', userPhone: '',
    rescueAddress: '', rescueCountyCode: '', rescueLon: '', rescueLat: '',
    expdestAddress: '', expdestCountyCode: '', expdestLon: '', expdestLat: '',
    distanceKm: 0,
  }
}

/** 建单请求体。条件取行上记的，不看页面当前填的 */
export function bodyOf(row: OrderRow): CreateOrderRequest {
  const c = row.cond!
  return {
    caseFromOrgId: c.caseFromOrgId!,
    additionalOrderFlag: 0,
    rescueType: c.rescueType,
    rescueCategory: c.rescueCategory,
    isDragFloor: 0,
    ...(c.rescueType === 0 && { accidentNo: randomAccidentNo() }),
    userName: row.userName,
    userPhone: Number(row.userPhone),
    callInPhone: Number(row.userPhone),
    userType: '0',
    userVehInfoFromFlag: 1,
    ...(c.malfunctionDesc && { malfunctionDesc: c.malfunctionDesc }),
    ...(c.remark && { remark: c.remark }),
    rescueCountyCode: row.rescueCountyCode,
    rescueAddress: row.rescueAddress,
    rescueLon: row.rescueLon,
    rescueLat: row.rescueLat,
    ...(row.expdestAddress && {
      expdestCountyCode: row.expdestCountyCode,
      expdestAddress: row.expdestAddress,
      expdestLon: row.expdestLon,
      expdestLat: row.expdestLat,
    }),
    vehNo: row.vehNo,
    ...(c.carKindCode && { carKindCode: c.carKindCode }),
    ...(c.seatCount && { seatCount: c.seatCount }),
    ...(c.autoAssignToOrgId && { autoAssignToOrgId: c.autoAssignToOrgId }),
  }
}

function defaults() {
  return {
    cityPath: [] as string[],
    count: 5,
    spreadKm: 10,
    withDest: true,
    mileageKm: 15,
    mileageJitter: 10,
    rescueType: 1,
    rescueCategory: 1,
    malfunctionDesc: '启动不了',
    remark: '',
    randomOwner: true,
    platePrefix: '',
    vehNo: '',
    userName: '',
    userPhone: '',
    carKindCode: 'A',
    seatCount: 5,
    caseFromOrgId: undefined as number | undefined,
    autoAssignToOrgId: undefined as number | undefined,
    sendIntervalMs: 800,
  }
}
export type OrderForm = ReturnType<typeof defaults>

/** 生成条件，以及按条件造一行：地市内随机撒点 → 逆地理编码拿真实地址 → 按里程反推目的地 */
export function useOrderGenerator() {
  const form = reactive(defaults())
  /** 从本地恢复完之后才响应改动，免得恢复时把存过的车牌前缀、目的地开关冲掉 */
  const ready = ref(false)

  // ── 地市级联（高德行政区，懒加载：省 → 地市） ──

  const districts = new Map<string, DistrictNode>()
  const cityProps: CascaderProps = {
    lazy: true,
    async lazyLoad(node, resolve) {
      try {
        if (node.level === 0) {
          const china = await fetchDistrict('', 1)
          const provinces = (china?.children ?? []).filter((d) => d.adcode)
          provinces.forEach((p) => districts.set(p.adcode, p))
          resolve(provinces.map((p) => ({ value: p.adcode, label: p.name, leaf: false })))
          return
        }
        const province = districts.get(String(node.value))
        const detail = await fetchDistrict(province?.name || String(node.label), 1)
        // 直辖市下一级是市辖区，同样当作「地市」用
        const cities = (detail?.children ?? []).filter((d) => d.adcode && d.center.lon)
        cities.forEach((c) => districts.set(c.adcode, c))
        resolve(cities.map((c) => ({ value: c.adcode, label: c.name, leaf: true })))
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : '行政区加载失败')
        resolve([])
      }
    },
  }

  const city = computed(() => (form.cityPath.length === 2 ? districts.get(form.cityPath[1]) : undefined))
  const cityLabel = computed(() => form.cityPath.map((code) => districts.get(code)?.name).filter(Boolean).join(' / '))

  // 选定地市后带出车牌前缀（可手动改写）
  watch(() => form.cityPath.join('/'), () => {
    if (!ready.value) return
    const prefix = platePrefixOf(districts.get(form.cityPath[0])?.name ?? '', city.value?.name ?? '')
    if (prefix) form.platePrefix = prefix
  })
  // 换救援项目时按「是否拖吊类」自动切换目的地开关
  watch(() => form.rescueCategory, (category) => {
    if (ready.value) form.withDest = CATEGORIES_NEED_DEST.has(category)
  })

  // ── 条件 ──

  function condOf(): OrderCond {
    const { caseFromOrgId, autoAssignToOrgId, rescueType, rescueCategory, malfunctionDesc, remark, carKindCode, seatCount } = form
    return { caseFromOrgId, autoAssignToOrgId, rescueType, rescueCategory, malfunctionDesc, remark, carKindCode, seatCount }
  }

  function saveCond() {
    // 省 / 市的名字和中心点一起存：下次打开不用等高德加载完就能用
    const nodes = form.cityPath.map((code) => districts.get(code)).filter(Boolean)
      .map((d) => ({ name: d!.name, adcode: d!.adcode, center: d!.center }))
    localStorage.setItem(COND_KEY, JSON.stringify({ ...form, cityNodes: nodes }))
  }

  function loadCond() {
    try {
      const { cityNodes, cityPath, ...saved } = JSON.parse(localStorage.getItem(COND_KEY) || '{}')
      for (const k of Object.keys(saved)) if (!(k in form)) delete saved[k]
      Object.assign(form, saved)
      if (Array.isArray(cityNodes) && cityNodes.length === 2 && Array.isArray(cityPath)) {
        cityNodes.forEach((d: DistrictNode) => districts.set(d.adcode, d))
        form.cityPath = cityPath
      }
    } catch {
      // 存的内容坏了就用默认值
    }
  }

  // ── 造一行 ──

  function ownerOf(): Pick<OrderRow, 'vehNo' | 'userName' | 'userPhone'> {
    if (!form.randomOwner) return { vehNo: form.vehNo, userName: form.userName, userPhone: form.userPhone }
    return { vehNo: randomPlate(form.platePrefix), userName: randomName(), userPhone: randomPhone() }
  }

  async function pickRescuePoint(at: DistrictNode) {
    for (let attempt = 0; attempt < 4; attempt++) {
      const point = randomPointInCircle(at.center, form.spreadKm * 1000)
      const geo = await regeoPoint(point.lon, point.lat)
      if (geo?.address && geo.adcode) return { point, geo }
    }
    throw new Error('救援地址生成失败：该范围逆地理编码无结果，可调小撒点半径后重试')
  }

  /** 造不出来的也回一行（status=fail，没有地址），让人能单独重新生成 */
  async function buildRow(): Promise<OrderRow> {
    const row: OrderRow = { ...emptyRow(), ...ownerOf(), cond: condOf() }
    try {
      const rescue = await pickRescuePoint(city.value!)
      row.rescueAddress = rescue.geo.address
      row.rescueCountyCode = rescue.geo.adcode
      row.rescueLon = rescue.point.lon
      row.rescueLat = rescue.point.lat
      if (form.withDest) {
        const jitter = ((Math.random() * 2 - 1) * form.mileageJitter) / 100
        const dest = await pickDestination(rescue.point, Math.max(0.5, form.mileageKm * (1 + jitter)))
        row.expdestAddress = dest.geo.address
        row.expdestCountyCode = dest.geo.adcode
        row.expdestLon = dest.point.lon
        row.expdestLat = dest.point.lat
        row.distanceKm = dest.km
      }
    } catch (e) {
      row.status = 'fail'
      row.message = e instanceof Error ? e.message : String(e)
      // 目的地没生成出来的不留半截地址，免得被当成「不要目的地」发出去
      row.rescueAddress = ''
    }
    return row
  }

  return { form, ready, cityProps, city, cityLabel, condOf, saveCond, loadCond, buildRow }
}
