<template>
  <el-container class="shell h-full">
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
      <div class="brand" :class="{ 'brand--mini': isCollapsed }">
        <div class="brand-mark">
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M12 2l7 4v5c0 5-3.5 8.5-7 9-3.5-.5-7-4-7-9V6l7-4z" />
            <path d="M12 8v4M10 10h4" />
          </svg>
        </div>
        <div v-if="!isCollapsed" class="brand-text">
          <span class="brand-title">救援辅助系统</span>
          <span class="brand-sub">RESCUE CONSOLE</span>
        </div>
      </div>

      <div v-if="!isCollapsed" class="nav-group-label">操作台 · OPS</div>
      <el-menu
        :default-active="activeMenu"
        :collapse="!isMobile && isCollapsed"
        :collapse-transition="false"
        class="console-menu"
        router
      >
        <el-menu-item index="/dashboard">
          <el-icon><Odometer /></el-icon>
          <template #title>仪表盘</template>
        </el-menu-item>
        <el-menu-item index="/agent">
          <el-icon><ChatLineRound /></el-icon>
          <template #title>自然语言控制</template>
        </el-menu-item>
        <el-menu-item index="/task">
          <el-icon><Location /></el-icon>
          <template #title>任务管理</template>
        </el-menu-item>
        <el-menu-item index="/order">
          <el-icon><DocumentAdd /></el-icon>
          <template #title>订单发起</template>
        </el-menu-item>
        <el-menu-item index="/order-multi">
          <el-icon><Files /></el-icon>
          <template #title>多订单发起</template>
        </el-menu-item>
        <el-menu-item index="/order-claim">
          <el-icon><Warning /></el-icon>
          <template #title>一体化事故订单</template>
        </el-menu-item>
        <el-menu-item index="/order-predispatch">
          <el-icon><Share /></el-icon>
          <template #title>多任务预派单</template>
        </el-menu-item>
        <el-menu-item index="/task-single">
          <el-icon><LocationInformation /></el-icon>
          <template #title>单任务模拟</template>
        </el-menu-item>
        <el-menu-item index="/task-h5">
          <el-icon><Cellphone /></el-icon>
          <template #title>H5模拟</template>
        </el-menu-item>
        <el-menu-item index="/order-query">
          <el-icon><Search /></el-icon>
          <template #title>订单查询</template>
        </el-menu-item>
        <el-menu-item index="/order-customer">
          <el-icon><Tickets /></el-icon>
          <template #title>客户订单查询</template>
        </el-menu-item>
        <el-menu-item index="/vehicle-supplier">
          <el-icon><Van /></el-icon>
          <template #title>供应商车辆</template>
        </el-menu-item>
        <el-menu-item index="/vehicle-platform">
          <el-icon><Stamp /></el-icon>
          <template #title>车辆审批</template>
        </el-menu-item>
        <el-menu-item index="/supplier-account">
          <el-icon><User /></el-icon>
          <template #title>供应商账号</template>
        </el-menu-item>
        <el-menu-item index="/report">
          <el-icon><Memo /></el-icon>
          <template #title>报备</template>
        </el-menu-item>
        <el-menu-item index="/report-scene">
          <el-icon><Setting /></el-icon>
          <template #title>报备场景配置</template>
        </el-menu-item>
        <el-menu-item index="/report-batch">
          <el-icon><Files /></el-icon>
          <template #title>报备用例批量</template>
        </el-menu-item>
        <el-menu-item index="/report-add">
          <el-icon><DocumentAdd /></el-icon>
          <template #title>新增报备</template>
        </el-menu-item>
      </el-menu>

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
            class="topbar-icon-btn"
            type="button"
            :title="theme.isDark ? '切换为浅色' : '切换为深色'"
            @click="theme.toggle()"
          >
            <el-icon><Sunny v-if="theme.isDark" /><Moon v-else /></el-icon>
          </button>
          <div class="topbar-user" v-if="authStore.username">
            <div class="topbar-avatar">{{ (authStore.username || '?').slice(0, 1).toUpperCase() }}</div>
            <span class="topbar-username">{{ authStore.username }}</span>
          </div>
          <el-button class="topbar-logout" link @click="handleLogout">退出登录</el-button>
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
  </el-container>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { TabsPaneContext, TabPaneName } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import { useExternalTokenStore } from '@/stores/externalToken'
import TokenSettingsDialog from '@/components/layout/TokenSettingsDialog.vue'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const theme = useThemeStore()
const tokenStore = useExternalTokenStore()
const tokenDialog = ref(false)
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
})
onUnmounted(() => {
  window.removeEventListener('resize', syncMobile)
  window.clearInterval(tokenTimer)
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
.brand--mini { justify-content: center; padding: 0; }
.brand-mark {
  flex: none;
  width: 36px;
  height: 36px;
  display: grid;
  place-items: center;
  border-radius: 11px;
  color: #fff;
  background: linear-gradient(135deg, #2563eb, #06b6d4);
  box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.12), 0 8px 22px -6px rgba(37, 99, 235, 0.85);
}
.brand-text { display: flex; flex-direction: column; line-height: 1.2; overflow: hidden; }
.brand-title { color: #f1f5f9; font-size: 15px; font-weight: 700; white-space: nowrap; }
.brand-sub {
  color: #64748b;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.2em;
  background: linear-gradient(90deg, #22d3ee, #60a5fa);
  -webkit-background-clip: text;
  background-clip: text;
  -webkit-text-fill-color: transparent;
}

.nav-group-label {
  padding: 18px 20px 8px;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.18em;
  color: #475569;
  text-transform: uppercase;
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
.console-menu :deep(.el-menu-item .el-icon) { color: #64748b; transition: color 0.2s; }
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
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.12em;
  color: #64748b;
}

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
  font-size: 11px;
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
.topbar-user { display: flex; align-items: center; gap: 9px; padding-left: 4px; }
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
  .topbar-status, .topbar-username, .topbar-token-text { display: none; }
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
