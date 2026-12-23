import { ref, type UnwrapNestedRefs } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { routesApi } from '@/api/routes'
import type { SavedRoute } from '@/types/task'
import type { TaskForm } from './useTaskForm'

/** 历史路线：选一条填进起终点、删除，以及任务跑完后把这条路线存下来 */
export function useSavedRoutes(form: TaskForm) {
  const savedRoutes = ref<SavedRoute[]>([])
  const selectedRouteId = ref('')

  async function load() {
    try {
      savedRoutes.value = await routesApi.list()
    } catch {
      // 拿不到历史路线不影响启动任务
    }
  }

  function apply(routeId: string) {
    const route = savedRoutes.value.find((r) => r.routeId === routeId)
    if (!route) return
    form.originAddress = route.origin.address
    form.destAddress = route.destination.address
    form.originCoord = { lon: route.origin.lon, lat: route.origin.lat }
    form.destCoord = { lon: route.destination.lon, lat: route.destination.lat }
    ElMessage.success(`已加载路线：${route.name}`)
  }

  async function remove(routeId: string) {
    try {
      await ElMessageBox.confirm('确定删除该历史路线？', '删除', { type: 'warning' })
    } catch {
      return
    }
    try {
      await routesApi.delete(routeId)
      selectedRouteId.value = ''
      await load()
      ElMessage.success('已删除')
    } catch (e) {
      ElMessage.error((e as Error).message)
    }
  }

  const saveVisible = ref(false)
  const saveName = ref('')
  const saving = ref(false)

  async function save() {
    if (!saveName.value.trim()) {
      ElMessage.warning('请输入路线名称')
      return
    }
    if (!form.originCoord || !form.destCoord) return

    saving.value = true
    try {
      await routesApi.save({
        name: saveName.value.trim(),
        origin: { address: form.originAddress, ...form.originCoord },
        destination: { address: form.destAddress, ...form.destCoord },
      })
      ElMessage.success('路线已保存')
      saveVisible.value = false
      saveName.value = ''
      await load()
    } catch (e) {
      ElMessage.error((e as Error).message)
    } finally {
      saving.value = false
    }
  }

  return { savedRoutes, selectedRouteId, load, apply, remove, saveVisible, saveName, saving, save }
}

export type SavedRoutes = UnwrapNestedRefs<ReturnType<typeof useSavedRoutes>>
