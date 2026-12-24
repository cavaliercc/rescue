import { ref } from 'vue'

/** 安卓 / 桌面 Chromium 浏览器给的安装事件：调 prompt() 弹系统的安装框。标准库类型里没有它 */
interface InstallPromptEvent extends Event {
  prompt: () => Promise<{ outcome: 'accepted' | 'dismissed' }>
}

/** 怎么把网页放到桌面：各家浏览器的步骤不一样 */
export type InstallGuide = 'wechat' | 'ios' | 'android' | 'desktop'

const promptEvent = ref<InstallPromptEvent | null>(null)
/** 已经是从桌面图标打开的（全屏，没有浏览器的地址栏和刷新按钮） */
export const installed = ref(false)

/** 要在应用挂载前调用：浏览器可能很早就发安装事件，晚了就收不到 */
export function watchInstall() {
  installed.value = window.matchMedia('(display-mode: standalone)').matches
    || (navigator as { standalone?: boolean }).standalone === true
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault()
    promptEvent.value = e as InstallPromptEvent
  })
  window.addEventListener('appinstalled', () => { promptEvent.value = null })
}

export function installGuide(ua = navigator.userAgent, touchPoints = navigator.maxTouchPoints): InstallGuide {
  if (/MicroMessenger/i.test(ua)) return 'wechat'
  // iPad 默认自称 Mac，靠触摸点数区分
  if (/iPhone|iPad|iPod/.test(ua) || (/Macintosh/.test(ua) && touchPoints > 1)) return 'ios'
  return /Android|HarmonyOS|OpenHarmony/i.test(ua) ? 'android' : 'desktop'
}

/** 弹系统安装框；浏览器不支持、或已经弹过一次（事件只能用一次）时返回 false，由调用方改为显示手动步骤 */
export async function promptInstall(): Promise<boolean> {
  const event = promptEvent.value
  if (!event) return false
  promptEvent.value = null
  try {
    await event.prompt()
    return true
  } catch {
    return false
  }
}
