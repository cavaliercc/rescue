<template>
  <el-container class="shell h-full" :inert="coverOpen || undefined">
    <!-- 环境光球（仅深色） -->
    <div class="ambient" aria-hidden="true">
      <span class="blob blob-a"></span>
      <span class="blob blob-b"></span>
      <span class="blob blob-c"></span>
    </div>

    <button
      v-if="isMobile && navOpen"
      class="sidebar-mask"
      type="button"
      aria-label="关闭菜单"
      @click="navOpen = false"
    />
    <el-aside
      :width="asideWidth"
      class="sidebar"
      :class="{ 'sidebar--mobile': isMobile, 'is-open': navOpen }"
    >
      <button
        class="brand"
        :class="{ 'brand--mini': isCollapsed }"
        type="button"
        title="查看登录动画页（不会退出登录）"
        @click="openCover"
      >
        <div class="brand-mark">
          <img src="/favicon.svg" width="22" height="22" alt="" />
        </div>
        <div v-if="!isCollapsed" class="brand-text">
          <span class="brand-title">辅助管理系统</span>
          <span class="brand-sub">RESCUE CONSOLE</span>
        </div>
      </button>

      <el-menu
        :default-active="activeMenu"
        :collapse="!isMobile && isCollapsed"
        :collapse-transition="false"
        class="console-menu"
        router
      >
        <template v-for="(group, gIdx) in MENU_GROUPS" :key="group.key">
          <div v-if="!isCollapsed" class="nav-group-label" :class="{ 'nav-group-label--first': gIdx === 0 }">
            {{ group.label }}
          </div>
          <div v-else-if="gIdx > 0" class="nav-group-divider" aria-hidden="true"></div>
          <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <template #title>{{ item.title }}</template>
          </el-menu-item>
        </template>
      </el-menu>

      <!-- 从桌面图标打开时没有浏览器的刷新按钮，这里补一个 -->
      <button v-if="installed" class="sidebar-action" type="button" title="刷新页面" @click="reloadPage">
        <el-icon><Refresh /></el-icon><span v-if="!isCollapsed">刷新页面</span>
      </button>
      <button v-else-if="isMobile" class="sidebar-action" type="button" @click="addToHome">
        <el-icon><Plus /></el-icon><span>添加到手机桌面</span>
      </button>
      <div v-if="!isCollapsed" class="sidebar-foot">
        <span class="rc-pulse"></span>
        <span>SYSTEM ONLINE</span>
      </div>
    </el-aside>

    <el-container class="main-col">
      <el-header class="topbar">
        <div class="topbar-left">
          <button class="topbar-toggle" type="button" :title="menuTitle" :aria-expanded="isMobile ? navOpen : !isCollapsed" @click="toggleMenu">
            <el-icon><Fold v-if="menuOpen" /><Expand v-else /></el-icon>
          </button>
          <div class="topbar-crumb">
            <span class="rc-eyebrow">当前工作台</span>
            <span class="topbar-page">{{ currentTitle }}</span>
          </div>
        </div>
        <div class="topbar-right">
          <div class="topbar-status">
            <span class="rc-pulse"></span>
            <span class="rc-mono">LIVE</span>
          </div>
          <button
            class="topbar-token"
            :class="`is-${tokenStore.indicator}`"
            type="button"
            :title="TOKEN_TITLES[tokenStore.indicator]"
            @click="tokenDialog = true"
          >
            <el-icon><Key /></el-icon>
            <span class="topbar-token-text">{{ TOKEN_LABELS[tokenStore.indicator] }}</span>
            <span class="topbar-token-dot"></span>
          </button>
          <button
            class="topbar-icon-btn topbar-cover"
            type="button"
            title="查看登录动画页（不会退出登录）"
            aria-label="查看登录动画页"
            @click="openCover"
          >
            <el-icon><VideoPlay /></el-icon>
          </button>
          <button
            class="topbar-icon-btn"
            type="button"
            :title="theme.isDark ? '切换为浅色' : '切换为深色'"
            @click="theme.toggle()"
          >
            <el-icon><Sunny v-if="theme.isDark" /><Moon v-else /></el-icon>
          </button>
          <button
            v-if="authStore.username" class="topbar-user" type="button"
            title="修改登录密码" :aria-label="`${authStore.username}，修改登录密码`" @click="passwordDialog = true"
          >
            <span class="topbar-avatar">{{ (authStore.username || '?').slice(0, 1).toUpperCase() }}</span>
            <span class="topbar-username">{{ authStore.username }}</span>
          </button>
          <el-button class="topbar-logout" link title="退出登录" aria-label="退出登录" @click="handleLogout">
            <el-icon class="topbar-logout-icon"><SwitchButton /></el-icon><span class="topbar-logout-text">退出登录</span>
          </el-button>
        </div>
      </el-header>

      <div class="tabs-bar">
        <el-tabs
          :model-value="route.path"
          type="card"
          class="app-tabs"
          @tab-click="onTabClick"
          @tab-remove="closeTab"
        >
          <el-tab-pane
            v-for="tab in tabs"
            :key="tab.path"
            :name="tab.path"
            :label="tab.title"
            :closable="tab.path !== '/dashboard'"
          />
        </el-tabs>
      </div>

      <el-main class="content-main">
        <router-view v-slot="{ Component }">
          <keep-alive>
            <component :is="Component" />
          </keep-alive>
        </router-view>
      </el-main>
    </el-container>

    <TokenSettingsDialog v-model="tokenDialog" />
    <PasswordDialog v-model="passwordDialog" />
    <InstallDialog v-model="installDialog" />

    <!-- 盖在上层而不是跳到 /welcome：跳走会卸载整个主界面，标签页、没填完的表单、页面上跑着的批量都会丢 -->
    <Teleport to="body">
      <div v-if="coverOpen" class="cover-layer" role="dialog" aria-modal="true" aria-label="登录动画页">
        <WelcomeView viewing @back="closeCover" />
      </div>
    </Teleport>
  </el-container>
</template>

<script setup lang="ts">
import { ref, computed, watch, nextTick, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { TabsPaneContext, TabPaneName } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import { useExternalTokenStore } from '@/stores/externalToken'
import InstallDialog from '@/components/layout/InstallDialog.vue'
import PasswordDialog from '@/components/layout/PasswordDialog.vue'
import TokenSettingsDialog from '@/components/layout/TokenSettingsDialog.vue'
import WelcomeView from '@/views/welcome/WelcomeView.vue'
import { loginTransition } from '@/utils/loginTransition'
import { installed, promptInstall } from '@/utils/install'
import { startAgentNotices, stopAgentNotices } from '@/utils/agentNotices'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const theme = useThemeStore()
const tokenStore = useExternalTokenStore()

/** 金字塔 MECE 五大业务域 + 剪影原则：17 个图标完全不重复，折叠态也可一眼区分 */
const MENU_GROUPS = [
  {
    key: 'overview',
    label: '总览与监控 · OPS',
    items: [
      { path: '/dashboard', title: '工作台仪表盘', icon: 'Odometer' },
      { path: '/task', title: '任务监控大盘', icon: 'DataBoard' },
      { path: '/agent', title: 'AI助手', icon: 'ChatLineRound' },
    ],
  },
  {
    key: 'order',
    label: '订单与派单 · ORDER',
    items: [
      { path: '/order', title: '订单发起', icon: 'DocumentAdd' },
      { path: '/order-multi', title: '多订单发起', icon: 'CopyDocument' },
      { path: '/order-claim', title: '一体化事故订单', icon: 'Warning' },
      { path: '/order-predispatch', title: '多任务预派单', icon: 'Share' },
      { path: '/order-query', title: '订单查询', icon: 'Search' },
      { path: '/order-customer', title: '客户订单查询', icon: 'Tickets' },
    ],
  },
  {
    key: 'sim',
    label: '履约模拟 · SIM',
    items: [
      { path: '/task-single', title: '单任务模拟', icon: 'LocationInformation' },
      { path: '/task-h5', title: 'H5模拟', icon: 'Cellphone' },
    ],
  },
  {
    key: 'report',
    label: '报备与规则 · REPORT',
    items: [
      { path: '/report', title: '报备话术', icon: 'ChatDotSquare' },
      { path: '/report-scene', title: '报备场景配置', icon: 'Setting' },
      { path: '/report-batch', title: '报备用例批量', icon: 'UploadFilled' },
      { path: '/report-add', title: '新增报备', icon: 'CirclePlus' },
    ],
  },
  {
    key: 'fleet',
    label: '运力与账号 · FLEET',
    items: [
      { path: '/vehicle-supplier', title: '供应商车辆', icon: 'Van' },
      { path: '/vehicle-platform', title: '车辆审批', icon: 'Stamp' },
      { path: '/supplier-account', title: '供应商账号', icon: 'User' },
    ],
  },
] as const
const tokenDialog = ref(false)
const passwordDialog = ref(false)
const installDialog = ref(false)
const TOKEN_LABELS = { auto: '令牌', manual: '手动令牌', ok: '手动令牌', bad: '令牌失效' } as const
const TOKEN_TITLES = {
  auto: '外部平台令牌：自动登录（点此手动填写 esb-token）',
  manual: '外部平台令牌：手动填写，尚未校验',
  ok: '外部平台令牌：手动填写，已校验通过',
  bad: '外部平台令牌：手动填写的令牌被平台拒绝，请重新填写',
} as const
// 平台拒绝手动令牌是在后端某次调用里发现的，隔一会儿拉一次状态让顶栏能变红
let tokenTimer: number | undefined
const isCollapsed = ref(false)
const isMobile = ref(window.matchMedia('(max-width: 768px)').matches)
const navOpen = ref(false)
const coverOpen = ref(false)

const asideWidth = computed(() => {
  if (isMobile.value) return 'min(300px, 86vw)'
  return isCollapsed.value ? '72px' : '240px'
})
const menuOpen = computed(() => (isMobile.value ? navOpen.value : !isCollapsed.value))
const menuTitle = computed(() => {
  if (isMobile.value) return navOpen.value ? '关闭菜单' : '打开菜单'
  return isCollapsed.value ? '展开侧栏' : '收起侧栏'
})

function syncMobile() {
  const next = window.matchMedia('(max-width: 768px)').matches
  isMobile.value = next
  if (!next) navOpen.value = false
}

function toggleMenu() {
  if (isMobile.value) navOpen.value = !navOpen.value
  else isCollapsed.value = !isCollapsed.value
}

onMounted(() => {
  syncMobile()
  window.addEventListener('resize', syncMobile)
  tokenStore.load()
  tokenTimer = window.setInterval(() => tokenStore.load(), 60_000)
  startAgentNotices(router)
  window.addEventListener('keydown', onCoverKey)
})
onUnmounted(() => {
  window.removeEventListener('resize', syncMobile)
  window.clearInterval(tokenTimer)
  stopAgentNotices()
  window.removeEventListener('keydown', onCoverKey)
  document.body.style.overflow = ''
})

const activeMenu = computed(() => route.path)
const currentTitle = computed(
  () => (route.meta.title as string) || (route.name as string) || '救援控制台',
)

interface TabItem {
  path: string
  title: string
}
const tabs = ref<TabItem[]>([])

watch(
  () => route.path,
  () => {
    navOpen.value = false
    // 浏览器后退、点通知跳转时，别让封面挡着新页面
    coverOpen.value = false
    if (route.path === '/welcome') return
    if (!tabs.value.some((t) => t.path === route.path)) {
      const title = (route.meta.title as string) || (route.name as string) || route.path
      tabs.value.push({ path: route.path, title })
    }
  },
  { immediate: true },
)

watch(navOpen, (open) => {
  document.body.style.overflow = open ? 'hidden' : ''
})

function onTabClick(pane: TabsPaneContext) {
  const path = pane.paneName as string
  if (path && path !== route.path) router.push(path)
}

function closeTab(name: TabPaneName) {
  const path = name as string
  const idx = tabs.value.findIndex((t) => t.path === path)
  if (idx === -1) return
  tabs.value.splice(idx, 1)
  if (route.path === path) {
    const next = tabs.value[idx] || tabs.value[idx - 1]
    router.push(next ? next.path : '/dashboard')
  }
}

let coverMoving = false
let coverOpener: HTMLElement | null = null

/** 用登录时的转场切换封面；动画没放完时再点不重复触发 */
async function switchCover(open: boolean, from: HTMLElement | null) {
  if (coverMoving || coverOpen.value === open) return
  coverMoving = true
  try {
    await loginTransition(from, async () => {
      coverOpen.value = open
      if (open) navOpen.value = false
      await nextTick()
      if (!open) coverOpener?.focus({ preventScroll: true })
    })
  } finally {
    coverMoving = false
  }
}

function openCover(e: MouseEvent) {
  coverOpener = e.currentTarget as HTMLElement
  void switchCover(true, coverOpener)
}

function closeCover(from: HTMLElement | null) {
  void switchCover(false, from)
}

function onCoverKey(e: KeyboardEvent) {
  if (e.key === 'Escape' && coverOpen.value) closeCover(document.querySelector<HTMLElement>('.cover-layer .enter-btn'))
}

/** 浏览器支持就直接弹系统的安装框，不支持就显示手动步骤 */
async function addToHome() {
  if (await promptInstall()) return
  navOpen.value = false
  installDialog.value = true
}

function reloadPage() {
  window.location.reload()
}

function handleLogout() {
  authStore.logout()
  router.push('/welcome')
}
</script>

<style scoped>
.shell {
  position: relative;
  overflow: hidden;
  background: transparent;
}

/* ── 环境光 ─────────────────────────────────────────── */
.ambient {
  display: none;
  pointer-events: none;
  position: fixed;
  inset: 0;
  z-index: 0;
  overflow: hidden;
}
html.dark .ambient { display: block; }

.blob {
  position: absolute;
  border-radius: 50%;
  filter: blur(64px);
  opacity: 0.35;
  animation: blob-drift 18s ease-in-out infinite alternate;
}
.blob-a {
  width: 420px; height: 420px;
  top: -8%; left: 18%;
  background: rgba(37, 99, 235, 0.45);
}
.blob-b {
  width: 360px; height: 360px;
  top: 12%; right: -4%;
  background: rgba(34, 211, 238, 0.28);
  animation-delay: -6s;
  animation-duration: 22s;
}
.blob-c {
  width: 300px; height: 300px;
  bottom: -6%; left: 48%;
  background: rgba(220, 38, 38, 0.18);
  animation-delay: -11s;
  animation-duration: 26s;
}
@keyframes blob-drift {
  from { transform: translate(0, 0) scale(1); }
  to { transform: translate(40px, 28px) scale(1.12); }
}

.main-col {
  position: relative;
  z-index: 1;
  min-width: 0;
}

/* ── 侧栏 ───────────────────────────────────────────── */
.sidebar {
  position: relative;
  z-index: 2;
  height: 100%;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  transition: width 0.24s ease;
  background:
    linear-gradient(180deg, rgba(10, 16, 30, 0.96) 0%, rgba(6, 10, 18, 0.98) 100%);
  border-right: 1px solid rgba(255, 255, 255, 0.07);
  box-shadow: 8px 0 32px -16px rgba(0, 0, 0, 0.55);
}
.sidebar::after {
  content: '';
  position: absolute;
  top: 0; right: 0; bottom: 0;
  width: 1px;
  background: linear-gradient(180deg, transparent, rgba(34, 211, 238, 0.35), transparent);
  opacity: 0.7;
  pointer-events: none;
}
html:not(.dark) .sidebar {
  background: linear-gradient(180deg, #0f1a30 0%, #0a1222 100%);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  height: 68px;
  padding: 0 18px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.06);
}
/* 层级低于 Element Plus 的弹层（2000 起）：看动画时后台通知照样能看到 */
.cover-layer { position: fixed; inset: 0; z-index: 1500; overflow: auto; }

button.brand {
  flex: none;
  width: 100%;
  border-width: 0 0 1px;
  background: none;
  text-align: left;
  font: inherit;
  transition: background 0.2s;
}
button.brand:hover { background: rgba(34, 211, 238, 0.06); }
button.brand:focus-visible { outline-offset: -3px; }
.brand--mini { justify-content: center; padding: 0; }
.brand-mark {
  flex: none;
  width: 36px;
  height: 36px;
  display: grid;
  place-items: center;
  border-radius: 11px;
  background: rgba(217, 119, 87, 0.14);
  box-shadow: 0 0 0 1px rgba(217, 119, 87, 0.35), 0 8px 22px -6px rgba(217, 119, 87, 0.6);
}
.brand-text { display: flex; flex-direction: column; line-height: 1.2; overflow: hidden; }
.brand-title { color: #f1f5f9; font-size: 15px; font-weight: 700; white-space: nowrap; }
.brand-sub {
  color: #64748b;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.2em;
  background: linear-gradient(90deg, #22d3ee, #60a5fa);
  -webkit-background-clip: text;
  background-clip: text;
  -webkit-text-fill-color: transparent;
}

.nav-group-label {
  padding: 14px 10px 6px;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.16em;
  color: #8494ad;
  text-transform: uppercase;
  user-select: none;
}
.nav-group-label--first {
  padding-top: 8px;
}
.nav-group-divider {
  height: 1px;
  margin: 8px 6px;
  background: rgba(255, 255, 255, 0.08);
}

.console-menu {
  border-right: none;
  background: transparent;
  padding: 0 12px;
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  -webkit-overflow-scrolling: touch;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: #94a3b8;
  --el-menu-hover-bg-color: rgba(255, 255, 255, 0.04);
  --el-menu-active-color: #ffffff;
}
.console-menu :deep(.el-menu-item) {
  height: 44px;
  line-height: 44px;
  margin: 3px 0;
  border-radius: 11px;
  color: #94a3b8;
  font-weight: 500;
  transition: all 0.2s cubic-bezier(0.16, 1, 0.3, 1);
}
.console-menu :deep(.el-menu-item .el-icon) { color: #8494ad; transition: color 0.2s; }
.console-menu :deep(.el-menu-item:hover) {
  background: rgba(255, 255, 255, 0.05);
  color: #e2e8f0;
}
.console-menu :deep(.el-menu-item:hover .el-icon) { color: #cbd5e1; }
.console-menu :deep(.el-menu-item.is-active) {
  color: #fff;
  background: linear-gradient(90deg, rgba(37, 99, 235, 0.95), rgba(6, 182, 212, 0.45));
  box-shadow: 0 8px 22px -10px rgba(37, 99, 235, 0.95), inset 0 1px 0 rgba(255, 255, 255, 0.15);
}
.console-menu :deep(.el-menu-item.is-active .el-icon) { color: #fff; }

.sidebar-foot {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 14px 20px;
  border-top: 1px solid rgba(255, 255, 255, 0.06);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.12em;
  color: #8494ad;
}

.sidebar-action {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 44px;
  margin: 8px 12px 10px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  border-radius: 11px;
  background: rgba(255, 255, 255, 0.04);
  color: #cbd5e1;
  font-size: 14px;
  font-weight: 500;
}
.sidebar-action:hover { background: rgba(255, 255, 255, 0.08); color: #fff; }

/* ── 顶栏 · 玻璃 ────────────────────────────────────── */
.topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 20px;
  height: 60px;
  background: var(--rc-surface-glass, var(--rc-surface));
  border-bottom: 1px solid var(--rc-border);
  backdrop-filter: blur(16px) saturate(1.2);
  -webkit-backdrop-filter: blur(16px) saturate(1.2);
}
html.dark .topbar {
  background: rgba(8, 12, 22, 0.55);
  box-shadow: inset 0 -1px 0 rgba(34, 211, 238, 0.08);
}
.topbar-left { display: flex; align-items: center; gap: 14px; }
.topbar-toggle {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border: 1px solid var(--rc-border);
  border-radius: 10px;
  background: var(--rc-surface-2);
  color: var(--rc-text-3);
  font-size: 18px;
  cursor: pointer;
  transition: all 0.2s;
}
.topbar-toggle:hover {
  color: var(--rc-primary);
  border-color: color-mix(in srgb, var(--rc-primary) 50%, var(--rc-border));
  box-shadow: var(--rc-glow-primary);
}
.topbar-crumb { display: flex; flex-direction: column; line-height: 1.25; }
.topbar-page { font-size: 15px; font-weight: 700; color: var(--rc-text); }

.topbar-right { display: flex; align-items: center; gap: 12px; }
.topbar-status {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 10px;
  border-radius: 999px;
  border: 1px solid color-mix(in srgb, var(--rc-success) 35%, transparent);
  background: var(--rc-success-soft);
  color: var(--rc-success);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.12em;
}
.topbar-icon-btn {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: 10px;
  border: 1px solid var(--rc-border);
  background: var(--rc-surface-2);
  color: var(--rc-text-2);
  cursor: pointer;
  font-size: 17px;
  transition: all 0.2s;
}
.topbar-icon-btn:hover {
  color: var(--rc-cyan, var(--rc-primary));
  border-color: color-mix(in srgb, var(--rc-cyan, var(--rc-primary)) 50%, var(--rc-border));
  box-shadow: var(--rc-glow-cyan);
}
.topbar-token {
  --tk-color: var(--rc-text-3);
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 12px;
  border-radius: 10px;
  border: 1px solid var(--rc-border);
  background: var(--rc-surface-2);
  color: var(--rc-text-2);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s;
}
.topbar-token:hover {
  color: var(--rc-primary);
  border-color: color-mix(in srgb, var(--rc-primary) 50%, var(--rc-border));
}
.topbar-token.is-manual { --tk-color: var(--rc-primary); }
.topbar-token.is-ok { --tk-color: var(--rc-success); }
.topbar-token.is-bad {
  --tk-color: var(--rc-danger);
  color: var(--rc-danger);
  border-color: color-mix(in srgb, var(--rc-danger) 45%, var(--rc-border));
  background: var(--rc-danger-soft);
}
.topbar-token-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--tk-color);
}
.topbar-token.is-auto .topbar-token-dot { opacity: 0.5; }
.topbar-user { display: flex; align-items: center; gap: 9px; padding: 4px; border: 0; border-radius: 10px; background: none; }
.topbar-user:hover { background: var(--rc-surface-2); }
.topbar-avatar {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-size: 13px;
  font-weight: 700;
  color: #fff;
  background: linear-gradient(135deg, #2563eb, #7c3aed 55%, #06b6d4);
  box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.12), 0 6px 16px -6px rgba(37, 99, 235, 0.7);
}
.topbar-username { font-size: 13px; font-weight: 600; color: var(--rc-text); }
.topbar-logout { font-weight: 600; }
.topbar-logout-icon { display: none; font-size: 18px; }

/* ── 标签栏 ─────────────────────────────────────────── */
.tabs-bar {
  padding: 8px 16px 0;
  background: var(--rc-surface-glass, var(--rc-surface));
  border-bottom: 1px solid var(--rc-border);
  backdrop-filter: blur(12px);
  -webkit-backdrop-filter: blur(12px);
}
html.dark .tabs-bar {
  background: rgba(8, 12, 22, 0.4);
}
.app-tabs :deep(.el-tabs__header) { margin: 0; }
.app-tabs :deep(.el-tabs__nav) { border: none; }
.app-tabs :deep(.el-tabs__item) {
  border: 1px solid var(--rc-border);
  border-radius: 10px 10px 0 0;
  margin-right: 6px;
  height: 34px;
  line-height: 34px;
  font-size: 13px;
  font-weight: 500;
  color: var(--rc-text-2);
  background: var(--rc-surface-2);
  border-bottom: none;
  transition: color 0.2s, background 0.2s, box-shadow 0.2s;
}
.app-tabs :deep(.el-tabs__item:hover) { color: var(--rc-primary); }
.app-tabs :deep(.el-tabs__item.is-active) {
  color: var(--rc-primary);
  background: var(--rc-surface);
  border-color: var(--rc-border);
  border-top: 2px solid var(--rc-cyan, var(--rc-primary));
  box-shadow: 0 -4px 16px -8px rgba(34, 211, 238, 0.45);
}

.content-main {
  position: relative;
  z-index: 1;
}

.sidebar-mask {
  position: fixed;
  inset: 0;
  z-index: 40;
  border: 0;
  padding: 0;
  background: rgba(2, 6, 16, 0.55);
}

@media (max-width: 768px) {
  .shell { height: 100dvh; }
  .sidebar--mobile {
    position: fixed;
    top: 0;
    bottom: 0;
    left: 0;
    z-index: 50;
    height: 100dvh;
    max-width: 86vw;
    transform: translateX(-105%);
    transition: transform 0.24s ease;
    pointer-events: none;
    visibility: hidden;
    padding-bottom: env(safe-area-inset-bottom);
  }
  .sidebar--mobile.is-open {
    transform: translateX(0);
    pointer-events: auto;
    visibility: visible;
  }
  .topbar {
    height: auto !important;
    overflow: visible;
    min-height: 56px;
    padding: 8px 12px;
    padding-top: calc(8px + env(safe-area-inset-top));
    gap: 8px;
  }
  .topbar-left { min-width: 0; gap: 8px; flex: 1; }
  .topbar-crumb { min-width: 0; }
  .topbar-page {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .topbar-right { gap: 8px; flex: none; }
  .topbar-status, .topbar-username, .topbar-token-text, .topbar-cover, .topbar-logout-text { display: none; }
  .topbar-logout { width: 40px; height: 44px; }
  .topbar-logout-icon { display: inline-flex; }
  .topbar-toggle, .topbar-icon-btn { width: 44px; height: 44px; }
  .topbar-token { height: 44px; padding: 0 12px; }
  .tabs-bar {
    position: relative;
    z-index: 3;
    padding: 8px 10px 0;
    overflow: visible;
  }
  .app-tabs { max-width: 100%; }
  .app-tabs :deep(.el-tabs__nav-wrap.is-scrollable) { padding: 0 !important; }
  .app-tabs :deep(.el-tabs__nav-prev),
  .app-tabs :deep(.el-tabs__nav-next) { display: none !important; }
  .app-tabs :deep(.el-tabs__nav-scroll) {
    overflow-x: auto !important;
    overflow-y: hidden;
    -webkit-overflow-scrolling: touch;
  }
  .app-tabs :deep(.el-tabs__nav) { transform: none !important; }
  .app-tabs :deep(.el-tabs__item) {
    flex-shrink: 0;
    padding: 0 14px !important;
  }
  .content-main {
    padding: 12px;
    padding-bottom: calc(12px + env(safe-area-inset-bottom));
  }
}

@media (prefers-reduced-motion: reduce) {
  .blob { animation: none; }
}
</style>
