import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const IPHONE = 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1'
const MAC = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Safari/605.1.15'
const ANDROID = 'Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36'

async function load(standalone = false) {
  vi.resetModules()
  vi.stubGlobal('matchMedia', vi.fn(() => ({ matches: standalone })))
  const install = await import('./install')
  install.watchInstall()
  return install
}

function offerInstall(prompt: () => Promise<unknown>) {
  const event = Object.assign(new Event('beforeinstallprompt', { cancelable: true }), { prompt })
  window.dispatchEvent(event)
  return event
}

describe('添加到手机桌面', () => {
  beforeEach(() => { vi.unstubAllGlobals() })

  it('按浏览器给对应的步骤：微信优先，iPad 自称 Mac 也认得出', async () => {
    const { installGuide } = await load()
    expect(installGuide(IPHONE, 5)).toBe('ios')
    expect(installGuide(MAC, 5)).toBe('ios')
    expect(installGuide(MAC, 0)).toBe('desktop')
    expect(installGuide(ANDROID, 5)).toBe('android')
    expect(installGuide(`${IPHONE} MicroMessenger/8.0.60`, 5)).toBe('wechat')
    expect(installGuide(`${ANDROID} MicroMessenger/8.0.60`, 5)).toBe('wechat')
  })

  it('浏览器给了安装事件就弹系统的安装框，同一个事件只用一次', async () => {
    const { promptInstall } = await load()
    expect(await promptInstall()).toBe(false)
    const prompt = vi.fn(async () => ({ outcome: 'dismissed' }))
    expect(offerInstall(prompt).defaultPrevented).toBe(true)
    expect(await promptInstall()).toBe(true)
    expect(await promptInstall()).toBe(false)
    expect(prompt).toHaveBeenCalledTimes(1)
  })

  it('弹安装框失败时返回 false，页面改为显示手动步骤', async () => {
    const { promptInstall } = await load()
    offerInstall(async () => { throw new Error('NotAllowedError') })
    expect(await promptInstall()).toBe(false)
  })

  it('认得出是从桌面图标打开的', async () => {
    expect((await load(false)).installed.value).toBe(false)
    expect((await load(true)).installed.value).toBe(true)
  })
})

describe('应用清单', () => {
  const pub = resolve(__dirname, '../../public')
  const manifest = JSON.parse(readFileSync(`${pub}/manifest.webmanifest`, 'utf8'))

  it('写的图标都在，尺寸和文件一致', () => {
    for (const icon of manifest.icons) {
      const png = readFileSync(pub + icon.src)
      expect(`${png.readUInt32BE(16)}x${png.readUInt32BE(20)}`, icon.src).toBe(icon.sizes)
    }
    expect(manifest.icons.some((i: { purpose: string }) => i.purpose === 'maskable')).toBe(true)
  })

  it('页面引用了清单和苹果图标，全屏打开', () => {
    const html = readFileSync(resolve(pub, '../index.html'), 'utf8')
    expect(html).toContain('href="/manifest.webmanifest"')
    expect(html).toContain('href="/icons/apple-touch-icon.png"')
    expect(readFileSync(`${pub}/icons/apple-touch-icon.png`).readUInt32BE(16)).toBe(180)
    expect(manifest.display).toBe('standalone')
  })
})
