import { defineStore } from 'pinia'
import { ref } from 'vue'

export const useThemeStore = defineStore('theme', () => {
  // 默认深色指挥台（电影感）；仅当用户显式选过 light 时保持浅色
  const saved = localStorage.getItem('theme')
  const isDark = ref(saved !== 'light')
  apply()

  function apply() {
    document.documentElement.classList.toggle('dark', isDark.value)
    // 手机状态栏的底色跟着主题走，否则浅色主题顶上是一条黑的
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', isDark.value ? '#05080f' : '#ffffff')
  }

  function toggle() {
    isDark.value = !isDark.value
    localStorage.setItem('theme', isDark.value ? 'dark' : 'light')
    apply()
  }

  return { isDark, toggle }
})
