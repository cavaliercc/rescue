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
      <el-header class="flex items-center justify-between px-4 bg-white border-b border-gray-200">
        <el-icon class="text-xl cursor-pointer" @click="isCollapsed = !isCollapsed">
          <Fold v-if="!isCollapsed" />
          <Expand v-else />
        </el-icon>
        <div class="flex items-center gap-4">
          <span v-if="authStore.username" class="text-gray-600 text-sm">{{ authStore.username }}</span>
          <el-button link type="primary" size="small" @click="handleLogout">退出登录</el-button>
        </div>
      </el-header>
      <el-main class="bg-gray-50">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const isCollapsed = ref(false)

const activeMenu = computed(() => route.path)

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
</style>
