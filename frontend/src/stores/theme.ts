import { defineStore } from 'pinia'
import { ref } from 'vue'

export const useThemeStore = defineStore('theme', () => {
  // 默认深色指挥台（电影感）；仅当用户显式选过 light 时保持浅色
  const saved = localStorage.getItem('theme')
  const isDark = ref(saved !== 'light')
  apply()

  function apply() {
    document.documentElement.classList.toggle('dark', isDark.value)
  }

  function toggle() {
    isDark.value = !isDark.value
    localStorage.setItem('theme', isDark.value ? 'dark' : 'light')
    apply()
  }

  return { isDark, toggle }
})
