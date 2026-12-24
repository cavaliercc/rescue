import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { geocodeAddress, planDrivingRoute, resampleRoute } from '@/utils/amap'
import type { LonLat, TaskForm } from './useTaskForm'

const LAT_LON_RE = /^(-?\d+\.?\d*),\s*(-?\d+\.?\d*)$/
type Side = 'origin' | 'dest'

/** 单任务模拟的路线：把起终点地址变成坐标，再规划驾车路线、按车速和上报间隔取点 */
export function useTaskRoute(form: TaskForm) {
  const geocoding = reactive({ origin: false, dest: false })

  function setCoord(side: Side, coord: LonLat | null) {
    if (side === 'origin') form.originCoord = coord
    else form.destCoord = coord
  }

  /** 地址框失焦或点搜索：填的就是经纬度直接用，否则按地名查 */
  async function handleGeocode(side: Side) {
    const address = side === 'origin' ? form.originAddress : form.destAddress
    if (!address.trim()) return

    const match = address.match(LAT_LON_RE)
    if (match) {
      setCoord(side, { lon: match[1], lat: match[2] })
      return
    }

    geocoding[side] = true
    try {
      const result = await geocodeAddress(address)
      if (!result) {
        ElMessage.warning('地址未找到，请修改后重试')
        return
      }
      setCoord(side, result)
    } catch (e) {
      // 高德不走 http，只有这里会弹
      ElMessage.error((e as Error).message)
    } finally {
      geocoding[side] = false
    }
  }

  const clearCoord = (side: Side) => setCoord(side, null)

  const previewing = ref(false)
  const routeInfo = ref<{ distance: number; duration: number } | null>(null)
  const routePoints = ref<LonLat[]>([])

  async function previewRoute() {
    if (!form.originCoord || !form.destCoord) {
      ElMessage.warning('请先完成起终点地理编码')
      return
    }
    if (form.originCoord.lon === form.destCoord.lon && form.originCoord.lat === form.destCoord.lat) {
      ElMessage.warning('起终点不能相同')
      return
    }

    previewing.value = true
    try {
      const result = await planDrivingRoute(form.originCoord, form.destCoord)
      const stepMeters = (form.speed / 3.6) * form.interval
      routePoints.value = resampleRoute(result.points, stepMeters)
      routeInfo.value = { distance: result.distance, duration: result.duration }
      ElMessage.success(`路线规划成功，全程 ${(result.distance / 1000).toFixed(1)} km`)
    } catch (e) {
      // 高德不走 http，只有这里会弹
      ElMessage.error((e as Error).message)
    } finally {
      previewing.value = false
    }
  }

  return { geocoding, handleGeocode, clearCoord, previewing, routeInfo, routePoints, previewRoute }
}
