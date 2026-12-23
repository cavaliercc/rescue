import { mount } from '@vue/test-utils'
import { defineComponent, h, KeepAlive, nextTick, ref } from 'vue'

/** 在一个空组件里跑组合式函数，生命周期钩子照常触发。leave / back 模拟切到别的页签再切回来（keep-alive） */
export function withSetup<T>(use: () => T) {
  let result!: T
  const shown = ref(true)
  const Page = defineComponent({ setup() { result = use(); return () => h('div') } })
  const app = mount(defineComponent({ setup: () => () => h(KeepAlive, null, { default: () => (shown.value ? h(Page) : null) }) }))
  return {
    result,
    leave: async () => { shown.value = false; await nextTick() },
    back: async () => { shown.value = true; await nextTick() },
    unmount: () => app.unmount(),
  }
}
