import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import './assets/fonts.css'
import './assets/main.css'
import './assets/console.css'
import App from './App.vue'
import router from './router'
import { registerIcons } from './icons'
import { watchInstall } from './utils/install'

// 默认深色指挥台；仅 light 时不挂 dark（避免刷新闪白）
if (localStorage.getItem('theme') !== 'light') {
  document.documentElement.classList.add('dark')
}

watchInstall()

const app = createApp(App)

registerIcons(app)

app.use(createPinia())
app.use(router)
app.use(ElementPlus, { locale: zhCn })
app.mount('#app')
