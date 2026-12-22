import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import './assets/fonts.css'
import './assets/main.css'
import './assets/console.css'
import App from './App.vue'
import router from './router'

// 默认深色指挥台；仅 light 时不挂 dark（避免刷新闪白）
if (localStorage.getItem('theme') !== 'light') {
  document.documentElement.classList.add('dark')
}

const app = createApp(App)

for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

app.use(createPinia())
app.use(router)
app.use(ElementPlus)
app.mount('#app')
