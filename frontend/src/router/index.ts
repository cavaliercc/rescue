import { createRouter, createWebHistory } from 'vue-router'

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
          component: () => import('@/views/dashboard/DashboardView.vue'),
        },
        {
          path: 'task',
          name: 'Task',
          component: () => import('@/views/task/MultiTaskDashboard.vue'),
        },
        {
          path: 'task-single',
          name: 'TaskSingle',
          component: () => import('@/views/task/TaskView.vue'),
        },
        {
          path: 'order',
          name: 'Order',
          component: () => import('@/views/order/OrderView.vue'),
        },
        {
          path: 'order-query',
          name: 'OrderQuery',
          component: () => import('@/views/order/OrderQueryView.vue'),
        },
        {
          path: 'task-create',
          name: 'TaskCreate',
          component: () => import('@/views/order/TaskCreateView.vue'),
        },
        {
          path: 'supplier-account',
          name: 'SupplierAccount',
          component: () => import('@/views/order/SupplierAccountView.vue'),
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/',
    },
  ],
})

// 登录守卫：未登录只能停留在封面 /welcome；已登录访问封面则直接进系统。
router.beforeEach((to) => {
  const isLoggedIn = !!localStorage.getItem('token')
  if (to.path !== '/welcome' && !isLoggedIn) {
    return '/welcome'
  }
  if (to.path === '/welcome' && isLoggedIn) {
    return '/dashboard'
  }
})

export default router
