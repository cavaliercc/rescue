<template>
  <el-container class="h-full">
    <el-aside :width="isCollapsed ? '64px' : '220px'" class="sidebar transition-all duration-300">
      <div class="flex items-center justify-center h-16 bg-blue-600 text-white font-bold text-lg overflow-hidden">
        <span v-if="!isCollapsed" class="text-sm px-2 text-center leading-tight">救援辅助管理系统</span>
        <span v-else>救</span>
      </div>
      <el-menu
        :default-active="activeMenu"
        :collapse="isCollapsed"
        :collapse-transition="false"
        background-color="#1e293b"
        text-color="#94a3b8"
        active-text-color="#ffffff"
        router
      >
        <el-menu-item index="/dashboard">
          <el-icon><Odometer /></el-icon>
          <template #title>仪表盘</template>
        </el-menu-item>
        <el-menu-item index="/task">
          <el-icon><Location /></el-icon>
          <template #title>任务管理</template>
        </el-menu-item>
        <el-menu-item index="/order">
          <el-icon><DocumentAdd /></el-icon>
          <template #title>订单发起</template>
        </el-menu-item>
        <el-menu-item index="/task-create">
          <el-icon><Promotion /></el-icon>
          <template #title>任务发起</template>
        </el-menu-item>
        <el-menu-item index="/task-single">
          <el-icon><LocationInformation /></el-icon>
          <template #title>单任务模拟</template>
        </el-menu-item>
        <el-menu-item index="/order-query">
          <el-icon><Search /></el-icon>
          <template #title>订单查询</template>
        </el-menu-item>
        <el-menu-item index="/supplier-account">
          <el-icon><User /></el-icon>
          <template #title>供应商账号</template>
        </el-menu-item>
      </el-menu>
    </el-aside>

    <el-container>
      <el-header
        class="flex items-center justify-between px-4 bg-white border-b border-gray-200 dark:bg-slate-900 dark:border-slate-700"
      >
        <el-icon class="text-xl cursor-pointer dark:text-gray-300" @click="isCollapsed = !isCollapsed">
          <Fold v-if="!isCollapsed" />
          <Expand v-else />
        </el-icon>
        <div class="flex items-center gap-4">
          <el-icon
            class="text-xl cursor-pointer text-gray-500 dark:text-gray-300"
            :title="theme.isDark ? '切换为浅色' : '切换为深色'"
            @click="theme.toggle()"
          >
            <Sunny v-if="theme.isDark" />
            <Moon v-else />
          </el-icon>
          <span v-if="authStore.username" class="text-gray-600 text-sm dark:text-gray-300">{{ authStore.username }}</span>
          <el-button link type="primary" size="small" @click="handleLogout">退出登录</el-button>
        </div>
      </el-header>

      <!-- 多标签页导航 -->
      <div class="tabs-bar bg-white border-b border-gray-200 dark:bg-slate-900 dark:border-slate-700">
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

      <el-main class="bg-gray-50 dark:bg-slate-950">
        <router-view v-slot="{ Component }">
          <keep-alive>
            <component :is="Component" />
          </keep-alive>
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { TabsPaneContext, TabPaneName } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const theme = useThemeStore()
const isCollapsed = ref(false)

const activeMenu = computed(() => route.path)

// ── 多标签页 ──────────────────────────────────────────────
interface TabItem {
  path: string
  title: string
}
const tabs = ref<TabItem[]>([])

watch(
  () => route.path,
  () => {
    if (route.path === '/welcome') return
    if (!tabs.value.some((t) => t.path === route.path)) {
      const title = (route.meta.title as string) || (route.name as string) || route.path
      tabs.value.push({ path: route.path, title })
    }
  },
  { immediate: true },
)

function onTabClick(pane: TabsPaneContext) {
  const path = pane.paneName as string
  if (path && path !== route.path) router.push(path)
}

function closeTab(name: TabPaneName) {
  const path = name as string
  const idx = tabs.value.findIndex((t) => t.path === path)
  if (idx === -1) return
  tabs.value.splice(idx, 1)
  // 关闭的是当前页 → 跳到相邻标签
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
.sidebar {
  background-color: #1e293b;
  height: 100%;
  overflow: hidden;
}

.tabs-bar {
  padding: 6px 12px 0;
}
/* 收紧 el-tabs 卡片头，去掉底部多余边框 */
.app-tabs :deep(.el-tabs__header) {
  margin: 0;
}
.app-tabs :deep(.el-tabs__nav) {
  border: none;
}
.app-tabs :deep(.el-tabs__item) {
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  margin-right: 6px;
  height: 32px;
  line-height: 32px;
}
</style>
