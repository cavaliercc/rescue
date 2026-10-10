<template>
  <div class="p-4 md:p-8 min-h-screen bg-slate-50/50">
    <div class="max-w-7xl mx-auto space-y-6">
      
      <!-- 头部：标题与实时状态 -->
      <header class="flex flex-col md:flex-row md:justify-between md:items-end gap-4 mb-8">
        <div>
          <span class="text-xs font-bold tracking-widest text-blue-600 uppercase mb-1 block">Rescue Operations</span>
          <h1 class="text-2xl md:text-3xl font-extrabold text-slate-900 tracking-tight">救援辅助控制台</h1>
        </div>
        <div class="flex items-center space-x-3 bg-white px-5 py-2.5 rounded-full shadow-sm border border-slate-200/60">
          <span class="relative flex h-3 w-3">
            <span class="animate-ping absolute inline-flex h-full w-full rounded-full bg-emerald-400 opacity-75"></span>
            <span class="relative inline-flex rounded-full h-3 w-3 bg-emerald-500"></span>
          </span>
          <span class="text-sm font-medium text-slate-600">系统在线</span>
          <span class="text-slate-300">|</span>
          <span class="text-sm font-mono font-bold text-slate-800 tracking-wider">{{ clock }}</span>
        </div>
      </header>

      <!-- 便当盒网格 (Bento Grid) -->
      <div class="grid grid-cols-1 md:grid-cols-4 gap-6">
        
        <!-- 大画幅介绍 (2x2) -->
        <div class="md:col-span-2 md:row-span-2 bg-white rounded-[24px] p-8 shadow-sm border border-slate-100 flex flex-col justify-between relative overflow-hidden group hover:shadow-md transition-shadow">
          <!-- 装饰性光晕背景 -->
          <div class="absolute -right-20 -top-20 w-80 h-80 bg-blue-50 rounded-full blur-3xl opacity-60 group-hover:bg-blue-100 transition duration-700 pointer-events-none"></div>
          
          <div class="relative z-10">
            <div class="inline-flex items-center space-x-1.5 bg-blue-50 text-blue-600 px-3 py-1.5 rounded-full text-xs font-bold mb-6">
              <el-icon><Monitor /></el-icon>
              <span>ALL SERVICES UP</span>
            </div>
            <h2 class="text-3xl font-extrabold text-slate-900 leading-tight mb-4">
              实时接收 SOS 派单<br />
              <span class="text-transparent bg-clip-text bg-gradient-to-r from-blue-600 to-cyan-500">追踪救援全流程。</span>
            </h2>
            <p class="text-slate-500 text-sm leading-relaxed max-w-sm">
              高度集成的调度指挥中心，支持动态分配技师、实时追踪 GPS 轨迹并自动上报。
            </p>
          </div>
          
          <div class="relative z-10 flex flex-wrap gap-3 mt-8">
            <button @click="go('/task')" class="flex items-center px-6 py-3 bg-blue-600 hover:bg-blue-700 text-white text-sm font-semibold rounded-xl transition-all shadow-sm hover:shadow-blue-500/20 active:scale-95">
              <el-icon class="mr-2"><Location /></el-icon> 进入任务大盘
            </button>
            <button @click="go('/order-query')" class="flex items-center px-6 py-3 bg-white hover:bg-slate-50 text-slate-700 text-sm font-semibold rounded-xl border border-slate-200 transition-all shadow-sm active:scale-95">
              <el-icon class="mr-2"><Search /></el-icon> 订单查询
            </button>
          </div>
        </div>

        <!-- 核心指标卡片 (1x1 each) -->
        <div v-for="stat in stats" :key="stat.label" 
             class="bg-white rounded-[24px] p-6 shadow-sm border border-slate-100 flex flex-col justify-between hover:shadow-md hover:-translate-y-1 transition-all relative overflow-hidden group">
          <div class="flex justify-between items-start z-10">
            <div class="w-12 h-12 rounded-2xl flex items-center justify-center transition-transform group-hover:scale-110" 
                 :style="{ backgroundColor: stat.soft, color: stat.color }">
              <el-icon :size="24"><component :is="stat.icon" /></el-icon>
            </div>
          </div>
          <div class="mt-5 z-10">
            <div class="text-3xl font-extrabold text-slate-900 font-mono tracking-tight">{{ stat.value }}</div>
            <div class="text-sm font-semibold text-slate-600 mt-1.5">{{ stat.label }}</div>
            <div class="text-xs text-slate-400 mt-1">{{ stat.hint }}</div>
          </div>
          <!-- 底部装饰线 -->
          <div class="absolute bottom-0 left-0 h-1.5 w-full opacity-30 transition-opacity group-hover:opacity-100" 
               :style="{ backgroundColor: stat.color }"></div>
        </div>

        <!-- 雷达动画模块 (1x1) -->
        <div class="bg-slate-900 rounded-[24px] p-6 shadow-sm border border-slate-800 flex items-center justify-center relative overflow-hidden group">
          <div class="absolute inset-0 bg-gradient-to-br from-blue-900/30 to-transparent"></div>
          <div class="relative flex flex-col items-center justify-center z-10">
             <!-- Radar Animation -->
             <div class="relative w-28 h-28 rounded-full border border-cyan-500/30 bg-cyan-500/5">
               <div class="absolute inset-2.5 rounded-full border border-dashed border-cyan-500/40"></div>
               <div class="absolute inset-6 rounded-full border border-cyan-500/20"></div>
               <!-- Radar Core -->
               <div class="absolute top-1/2 left-1/2 w-2.5 h-2.5 -mt-[5px] -ml-[5px] bg-cyan-400 rounded-full shadow-[0_0_12px_#22d3ee]"></div>
               <!-- Radar Sweep -->
               <div class="absolute inset-2.5 rounded-full animate-[spin_3s_linear_infinite]" 
                    style="background: conic-gradient(from 0deg, transparent 0deg, rgba(34, 211, 238, 0.5) 50deg, transparent 70deg); mask-image: radial-gradient(circle, transparent 35%, black 40%); -webkit-mask-image: radial-gradient(circle, transparent 35%, black 40%);">
               </div>
             </div>
             <div class="mt-5 flex items-center space-x-2">
                <span class="w-1.5 h-1.5 rounded-full bg-cyan-400 animate-pulse"></span>
                <span class="text-cyan-400 text-xs font-mono font-bold tracking-widest uppercase">GPS Tracker</span>
             </div>
          </div>
        </div>

        <!-- 车辆临期提醒 (全宽) -->
        <div class="md:col-span-4 bg-white rounded-[24px] p-8 shadow-sm border border-slate-100 mt-2">
          <div class="flex items-center justify-between mb-6">
            <h3 class="text-lg font-bold text-slate-900 flex items-center">
              车辆临期提醒
              <span class="ml-3 text-xs font-medium text-slate-400">年检 / 保单 1 个月内到期，以及待办审批</span>
            </h3>
            <button @click="go('/vehicle-supplier')" class="text-sm font-semibold text-blue-600 hover:text-blue-700">
              进入车辆管理 →
            </button>
          </div>

          <div class="grid grid-cols-1 md:grid-cols-4 gap-4">
            <button v-for="r in vehicleReminders" :key="r.title" type="button" @click="go(r.path)"
                    class="group flex items-center justify-between p-5 rounded-2xl border transition-all duration-300 text-left hover:shadow-lg"
                    :class="r.value > 0 ? r.activeClass : 'bg-slate-50 border-transparent hover:border-slate-200'">
              <div class="min-w-0">
                <div class="font-bold text-sm text-slate-800 mb-1.5 truncate">{{ r.title }}</div>
                <div class="text-xs text-slate-500 leading-relaxed">{{ r.desc }}</div>
              </div>
              <div class="flex items-baseline shrink-0 ml-3">
                <span class="text-2xl font-extrabold font-mono" :class="r.value > 0 ? r.numClass : 'text-slate-400'">{{ r.value }}</span>
                <span class="text-xs text-slate-400 ml-1">辆</span>
              </div>
            </button>
          </div>
        </div>

        <!-- 快捷操作区 (全宽) -->
        <div class="md:col-span-4 bg-white rounded-[24px] p-8 shadow-sm border border-slate-100 mt-2">
          <div class="flex items-center justify-between mb-6">
            <h3 class="text-lg font-bold text-slate-900 flex items-center">
              常用操作台
            </h3>
          </div>
          
          <div class="grid grid-cols-2 md:grid-cols-5 gap-4">
            <button v-for="q in quickLinks" :key="q.path" type="button" @click="go(q.path)"
                    class="group flex flex-col items-start p-5 rounded-2xl bg-slate-50 hover:bg-white border border-transparent hover:border-blue-100 hover:shadow-lg hover:shadow-blue-500/5 transition-all duration-300 text-left">
              <div class="w-11 h-11 rounded-xl flex items-center justify-center mb-4 transition-transform group-hover:scale-110" 
                   :style="{ backgroundColor: q.soft, color: q.color }">
                <el-icon :size="22"><component :is="q.icon" /></el-icon>
              </div>
              <div class="font-bold text-sm text-slate-800 mb-1.5 group-hover:text-blue-600 transition-colors">{{ q.title }}</div>
              <div class="text-xs text-slate-500 line-clamp-2 leading-relaxed">{{ q.desc }}</div>
            </button>
          </div>
        </div>

      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { useVehicleStore } from '@/stores/vehicle'


const router = useRouter()
const go = (path: string) => router.push(path)

const vehicleStore = useVehicleStore()

// 三张供应商提醒 + 一张平台待审批，点击进入对应列表（见 SupplierVehicleView 的 soon / tab 查询参数）
const vehicleReminders = computed(() => [
  {
    title: '年检即将过期（1个月）',
    desc: '请及时更新年检有效期及附件',
    value: vehicleStore.reminders.inspectionSoon,
    path: '/vehicle-supplier?soon=inspection',
    activeClass: 'bg-amber-50 border-amber-200',
    numClass: 'text-amber-600',
  },
  {
    title: '保单即将过期（1个月）',
    desc: '请及时更新保单有效期及附件',
    value: vehicleStore.reminders.policySoon,
    path: '/vehicle-supplier?soon=policy',
    activeClass: 'bg-amber-50 border-amber-200',
    numClass: 'text-amber-600',
  },
  {
    title: '车辆信息未更新',
    desc: '请补充车辆基础信息、证照及附件',
    value: vehicleStore.reminders.notUpdated,
    path: '/vehicle-supplier?tab=not_updated',
    activeClass: 'bg-rose-50 border-rose-200',
    numClass: 'text-rose-600',
  },
  {
    title: '待审批车辆',
    desc: '供应商提交、等待平台审批',
    value: vehicleStore.reminders.pendingAll,
    path: '/vehicle-platform?tab=pending',
    activeClass: 'bg-blue-50 border-blue-200',
    numClass: 'text-blue-600',
  },
])

const stats = [
  { label: '用户总数', value: '0', hint: '注册操作员', icon: 'User', color: '#2563eb', soft: '#eff6ff' },
  { label: '今日活跃', value: '0', hint: '过去 24 小时', icon: 'TrendCharts', color: '#10b981', soft: '#ecfdf5' },
  { label: '系统状态', value: '正常', hint: '所有服务在线', icon: 'Monitor', color: '#06b6d4', soft: '#ecfeff' },
]

const quickLinks = [
  { title: '任务管理', desc: 'GPS 多任务监控大盘', path: '/task', icon: 'Location', color: '#2563eb', soft: '#eff6ff' },
  { title: '订单发起', desc: '向 SOS 平台创建救援单', path: '/order', icon: 'DocumentAdd', color: '#10b981', soft: '#ecfdf5' },
  { title: '单任务模拟', desc: '轨迹上报与技师流程', path: '/task-single', icon: 'LocationInformation', color: '#f59e0b', soft: '#fffbeb' },
  { title: '订单查询', desc: '查询工单与生命周期', path: '/order-query', icon: 'Search', color: '#06b6d4', soft: '#ecfeff' },
  { title: '客户订单查询', desc: '按客户订单号查看订单', path: '/order-customer', icon: 'Tickets', color: '#0891b2', soft: '#ecfeff' },
  { title: '供应商车辆', desc: '车辆资料与年检保单', path: '/vehicle-supplier', icon: 'Van', color: '#8b5cf6', soft: '#f5f3ff' },
  { title: '车辆审批', desc: '平台侧车辆审批与禁用', path: '/vehicle-platform', icon: 'Stamp', color: '#e11d48', soft: '#fff1f2' },
  { title: '供应商账号', desc: '登录令牌与账号管理', path: '/supplier-account', icon: 'User', color: '#0ea5e9', soft: '#f0f9ff' },
]

const clock = ref('')
let timer: number | null = null
function tick() {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  clock.value = `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}
onMounted(() => {
  tick()
  timer = window.setInterval(tick, 1000)
  // 提醒数量来自平台的 expireReminder/count 与 waitApproveCount
  vehicleStore.loadReminders()
})
onUnmounted(() => timer && window.clearInterval(timer))
</script>

<style scoped>
/* 使用 Tailwind CSS，已剥离所有旧的累赘 Custom CSS 类 */
</style>
