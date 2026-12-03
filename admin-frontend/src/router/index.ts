import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AdminLayout from '@/layouts/AdminLayout.vue'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/login/LoginView.vue'),
    meta: { public: true, title: '登录' },
  },
  {
    path: '/',
    component: AdminLayout,
    redirect: '/dashboard',
    children: [
      {
        path: 'dashboard',
        name: 'dashboard',
        component: () => import('@/views/dashboard/DashboardView.vue'),
        meta: { title: '仪表盘' },
      },
      {
        path: 'orders',
        name: 'orders',
        component: () => import('@/views/orders/OrderListView.vue'),
        meta: { title: '订单管理' },
      },
      {
        // 详情独立成页而不是抽屉：订单详情有 7 块内容、还要能横向对比两张表，
        // 塞进抽屉会变成一个内部滚动条套外部滚动条的烂摊子
        path: 'orders/:id',
        name: 'order-detail',
        component: () => import('@/views/orders/OrderDetailView.vue'),
        meta: { title: '订单详情' },
      },
      {
        // 审核队列与订单管理并列：它是「供给侧准入」的唯一入口，
        // 塞进用户管理的子页会让管理员找不到「谁在等开店」
        path: 'providers',
        name: 'providers',
        component: () => import('@/views/providers/ProviderListView.vue'),
        meta: { title: '服务者审核' },
      },
      {
        path: 'appeals',
        name: 'appeals',
        component: () => import('@/views/appeals/AppealListView.vue'),
        meta: { title: '申诉仲裁' },
      },
      {
        // 裁决要同时看申诉理由、托管金额与资金流水，塞进弹窗看不全
        path: 'appeals/:id',
        name: 'appeal-detail',
        component: () => import('@/views/appeals/AppealDetailView.vue'),
        meta: { title: '申诉详情' },
      },
      {
        // 争议案件与申诉仲裁并存一个迭代：申诉是旧流程（单点裁决、直接动钱），
        // 争议案件走五层漏斗与裁决单，两者数据不互通，所以留两个入口
        path: 'cases',
        name: 'cases',
        component: () => import('@/views/disputes/DisputeListView.vue'),
        meta: { title: '争议案件' },
      },
      {
        // 案件详情要同时看证据时间线、关联预警与裁决单，独立成页
        path: 'cases/:id',
        name: 'case-detail',
        component: () => import('@/views/disputes/DisputeDetailView.vue'),
        meta: { title: '案件详情' },
      },
      {
        // 规则库是判责口径的唯一出口，管理员调比例必须能自己查到版本，
        // 所以给它独立入口，不塞进争议详情页
        path: 'rules',
        name: 'rules',
        component: () => import('@/views/rules/RuleListView.vue'),
        meta: { title: '判责规则库' },
      },
      {
        // 评价治理台：待审评价与待处理申诉是两类对象，放同一页两个区块
        path: 'reviews',
        name: 'reviews',
        component: () => import('@/views/reviews/ReviewGovernanceView.vue'),
        meta: { title: '评价治理' },
      },
      {
        path: 'reviews/stats',
        name: 'review-stats',
        component: () => import('@/views/reviews/ReviewStatsView.vue'),
        meta: { title: '评价治理统计' },
      },
      {
        path: 'credit',
        name: 'credit',
        component: () => import('@/views/credit/CreditView.vue'),
        meta: { title: '信用中心' },
      },
      {
        path: 'reports',
        name: 'reports',
        component: () => import('@/views/reports/ReportListView.vue'),
        meta: { title: '举报处理' },
      },
      {
        // 处置表单要和治理对象摘要并排看，独立成页
        path: 'reports/:id',
        name: 'report-detail',
        component: () => import('@/views/reports/ReportDetailView.vue'),
        meta: { title: '举报详情' },
      },
      {
        path: 'users',
        name: 'users',
        component: () => import('@/views/users/UserListView.vue'),
        meta: { title: '用户管理' },
      },
      {
        path: 'funds',
        name: 'funds',
        component: () => import('@/views/funds/FundsView.vue'),
        meta: { title: '资金监管' },
      },
      {
        path: 'audit',
        name: 'audit',
        component: () => import('@/views/audit/AuditLogView.vue'),
        meta: { title: '审计日志' },
      },
      {
        // 兜底放进布局里：输错地址时侧栏仍然可用，能直接换模块，不用先回首页。
        // 未登录访问未知路径会被守卫带去登录页（不是 404），避免暴露后台结构。
        path: ':pathMatch(.*)*',
        name: 'not-found',
        component: () => import('@/views/error/NotFoundView.vue'),
        meta: { title: '页面不存在' },
      },
    ],
  },
  {
    path: '/403',
    name: 'forbidden',
    component: () => import('@/views/error/ForbiddenView.vue'),
    meta: { public: true, title: '无权限' },
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 }),
})

export default router
