import type { Component } from 'vue'
import type { UserRole } from '@/types/enums'
import {
  Bell,
  CreditCard,
  ChatLineSquare,
  Document,
  List,
  Odometer,
  Setting,
  Shop,
  Tickets,
  User,
  Wallet,
} from '@element-plus/icons-vue'

const STAFF: UserRole[] = ['ADMIN', 'REVIEWER']
const ADMIN_ONLY: UserRole[] = ['ADMIN']

export interface MenuItem {
  /** 侧栏跳转路径 */
  path: string
  /** 完整标题（顶栏面包屑用） */
  title: string
  /** 侧栏短标题 */
  short: string
  icon: Component
  /** 可访问角色；不写默认仅超管 */
  roles?: UserRole[]
}

/** 顺序与旧后台保持一致，减少交接时的认知成本 */
export const ADMIN_MENU: MenuItem[] = [
  { path: '/dashboard', title: '仪表盘', short: '仪表盘', icon: Odometer, roles: STAFF },
  { path: '/orders', title: '订单管理', short: '订单', icon: Tickets },
  { path: '/providers', title: '服务者审核', short: '服务者', icon: Shop },
  { path: '/cases', title: '争议案件', short: '争议', icon: Document, roles: STAFF },
  { path: '/rules', title: '判责规则库', short: '规则', icon: Setting, roles: STAFF },
  { path: '/reports', title: '举报处理', short: '举报', icon: Bell },
  { path: '/reviews', title: '评价治理', short: '评价', icon: ChatLineSquare },
  { path: '/users', title: '用户管理', short: '用户', icon: User },
  { path: '/credit', title: '信用中心', short: '信用', icon: CreditCard },
  { path: '/funds', title: '资金监管', short: '资金', icon: Wallet },
  { path: '/audit', title: '审计日志', short: '审计', icon: List },
]

/** 按当前角色过滤侧栏；未标 roles 的模块默认仅超管可见 */
export function visibleMenu(role: UserRole | null | undefined): MenuItem[] {
  if (!role) return []
  return ADMIN_MENU.filter((item) => (item.roles ?? ADMIN_ONLY).includes(role))
}

/** 按路径前缀找当前模块（详情页 /orders/12 也能命中订单管理） */
export function findMenuByPath(path: string): MenuItem | undefined {
  return ADMIN_MENU.find((item) => path === item.path || path.startsWith(`${item.path}/`))
}
