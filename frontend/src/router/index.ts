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

export default router
