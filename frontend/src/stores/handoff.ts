import { defineStore } from 'pinia'
import { ref } from 'vue'

/**
 * 页面间的数据交接。
 * 目前用于：订单发起成功后，把生成的订单号带入「单任务模拟」的订单号输入。
 */
export const useHandoffStore = defineStore('handoff', () => {
  const orderCaseId = ref('')

  function setOrderCaseId(id: string) {
    orderCaseId.value = id
  }

  return { orderCaseId, setOrderCaseId }
})
