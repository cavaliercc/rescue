import { createRouter, createWebHistory } from 'vue-router'
import { loginTarget } from '@/utils/loginRedirect'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/welcome',
      name: 'Welcome',
      component: () => import('@/views/welcome/WelcomeView.vue'),
    },
    {
      path: '/',
      component: () => import('@/layouts/MainLayout.vue'),
      children: [
        {
          path: '',
          redirect: '/welcome',
        },
        {
          path: 'dashboard',
          name: 'Dashboard',
          meta: { title: '仪表盘' },
          component: () => import('@/views/dashboard/DashboardView.vue'),
        },
        {
          path: 'agent',
          name: 'Agent',
          meta: { title: 'AI助手' },
          component: () => import('@/views/agent/AgentChatView.vue'),
        },
        {
          path: 'task',
          name: 'Task',
          meta: { title: '任务管理' },
          component: () => import('@/views/task/MultiTaskDashboard.vue'),
        },
        {
          path: 'task-single',
          name: 'TaskSingle',
          meta: { title: '单任务模拟' },
          component: () => import('@/views/task/TaskView.vue'),
        },
        {
          path: 'task-h5',
          name: 'TaskH5',
          meta: { title: 'H5模拟' },
          component: () => import('@/views/task/TaskH5View.vue'),
        },
        {
          path: 'order',
          name: 'Order',
          meta: { title: '订单发起' },
          component: () => import('@/views/order/OrderView.vue'),
        },
        {
          path: 'order-multi',
          name: 'MultiOrder',
          meta: { title: '多订单发起' },
          component: () => import('@/views/order/MultiOrderView.vue'),
        },
        {
          path: 'order-claim',
          name: 'ClaimOrder',
          meta: { title: '一体化事故订单' },
          component: () => import('@/views/order/ClaimOrderView.vue'),
        },
        {
          path: 'order-predispatch',
          name: 'MultiPreDispatch',
          meta: { title: '多任务预派单' },
          component: () => import('@/views/order/MultiPreDispatchView.vue'),
        },
        {
          path: 'order-query',
          name: 'OrderQuery',
          meta: { title: '订单查询' },
          component: () => import('@/views/order/OrderQueryView.vue'),
        },
        {
          path: 'order-customer',
          name: 'CustomerOrderQuery',
          meta: { title: '客户订单查询' },
          component: () => import('@/views/order/CustomerOrderQueryView.vue'),
        },
        {
          path: 'vehicle-supplier',
          name: 'SupplierVehicle',
          meta: { title: '供应商车辆' },
          component: () => import('@/views/vehicle/SupplierVehicleView.vue'),
        },
        {
          path: 'vehicle-platform',
          name: 'PlatformVehicle',
          meta: { title: '车辆审批' },
          component: () => import('@/views/vehicle/PlatformVehicleView.vue'),
        },
        {
          path: 'supplier-account',
          name: 'SupplierAccount',
          meta: { title: '供应商账号' },
          component: () => import('@/views/order/SupplierAccountView.vue'),
        },
        {
          path: 'report',
          name: 'Report',
          meta: { title: '报备' },
          component: () => import('@/views/report/ReportView.vue'),
        },
        {
          path: 'report-scene',
          name: 'ReportScene',
          meta: { title: '报备场景配置' },
          component: () => import('@/views/report/ReportSceneView.vue'),
        },
        {
          path: 'report-batch',
          name: 'ReportCaseBatch',
          meta: { title: '报备用例批量' },
          component: () => import('@/views/report/ReportCaseBatchView.vue'),
        },
        {
          path: 'report-add',
          name: 'ReportAdd',
          meta: { title: '新增报备' },
          component: () => import('@/views/report/ReportAddView.vue'),
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/',
    },
  ],
})

// 登录守卫：未登录只能停留在封面 /welcome（记下原来要去的页面，登录后送回去）；已登录访问封面则直接进系统。
router.beforeEach((to) => {
  const isLoggedIn = !!localStorage.getItem('token')
  if (to.path !== '/welcome' && !isLoggedIn) {
    return { path: '/welcome', query: { redirect: to.fullPath } }
  }
  if (to.path === '/welcome' && isLoggedIn) {
    return loginTarget(to.query.redirect)
  }
})

// 重新部署后，还开着的旧页面再切路由会去拉旧文件名的页面代码，服务器回 404，跳转静默失败——
// 曾经登录过期后跳不回 /welcome，人一直停在 AI助手页、令牌却已清空，发什么都 401。
// 发现页面代码拉不到就整页加载目标地址，拿到新版本；10 秒内只重载一次，避免文件真的缺失时死循环。
const STALE_RELOAD_KEY = 'staleChunkReloadAt'
const STALE_CHUNK = /Failed to fetch dynamically imported module|error loading dynamically imported module|Importing a module script failed|Unable to preload CSS/i

function reloadOnce(target: string): boolean {
  let last = 0
  try {
    last = Number(sessionStorage.getItem(STALE_RELOAD_KEY) || 0)
    sessionStorage.setItem(STALE_RELOAD_KEY, String(Date.now()))
  } catch {
    // 存储不可用时照样重载一次
  }
  if (Date.now() - last < 10_000) return false
  window.location.assign(target)
  return true
}

router.onError((err, to) => {
  if (STALE_CHUNK.test(String(err?.message ?? err))) reloadOnce(to.fullPath)
})

// 已加载的页面里再按需拉的依赖（预加载）失败同理
window.addEventListener('vite:preloadError', (event) => {
  if (reloadOnce(window.location.href)) event.preventDefault()
})

export default router
