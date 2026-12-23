import { reactive, watch } from 'vue'
import type { FormRules } from 'element-plus'
import { useHandoffStore } from '@/stores/handoff'

const STORAGE_KEY = 'task_form_config'

export interface LonLat {
  lon: string
  lat: string
}

function loadSaved(): Record<string, any> {
  try {
    return JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}') ?? {}
  } catch {
    return {}
  }
}

/** 单任务模拟的表单：订单号、技师、车辆等记在本机，刷新后还在；订单发起成功后自动带入新订单号 */
export function useTaskForm() {
  const saved = loadSaved()

  const form = reactive({
    originAddress: '',
    destAddress: '',
    originCoord: null as LonLat | null,
    destCoord: null as LonLat | null,
    speedPreset: '60',
    speed: 60,
    interval: 10,
    caseId: saved.caseId ?? '',
    taskId: saved.taskId ?? '',
    jisId: saved.jisId ?? '',
    jisName: saved.jisName ?? '',
    vehId: saved.vehId ?? '',
    vehNo: saved.vehNo ?? '',
    companyName: saved.companyName ?? '',
    companyId: saved.companyId ?? '',
    rescueOrgId: saved.rescueOrgId ?? '',
    estArrDur: saved.estArrDur ?? 20,
    autoTechnicianFlow: true,
    uploadPhotos: saved.uploadPhotos ?? true,
  })

  watch(
    () => ({
      caseId: form.caseId,
      taskId: form.taskId,
      jisId: form.jisId,
      jisName: form.jisName,
      vehId: form.vehId,
      vehNo: form.vehNo,
      companyName: form.companyName,
      companyId: form.companyId,
      rescueOrgId: form.rescueOrgId,
      estArrDur: form.estArrDur,
      uploadPhotos: form.uploadPhotos,
    }),
    (val) => localStorage.setItem(STORAGE_KEY, JSON.stringify(val)),
    { deep: true },
  )

  // 订单发起成功后带入订单号：首次进入读取，之后（本页 keep-alive 常驻）实时跟随
  const handoff = useHandoffStore()
  if (handoff.orderCaseId) form.caseId = handoff.orderCaseId
  watch(
    () => handoff.orderCaseId,
    (id) => {
      if (id) form.caseId = id
    },
  )

  const rules: FormRules = {
    originAddress: [{ required: true, message: '请输入起点地址', trigger: 'blur' }],
    destAddress: [{ required: true, message: '请输入终点地址', trigger: 'blur' }],
    caseId: [
      { required: true, message: '请输入订单号', trigger: 'blur' },
      { max: 50, message: '长度不能超过 50 个字符', trigger: 'blur' },
    ],
  }

  return { form, rules }
}

export type TaskForm = ReturnType<typeof useTaskForm>['form']
