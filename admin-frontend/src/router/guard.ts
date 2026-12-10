import type { Router } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import type { UserRole } from '@/types/enums'

const APP_TITLE = '校园悬赏平台 · 管理台'
const ADMIN_ONLY: UserRole[] = ['ADMIN']

/**
 * 守卫解决「能不能进后台」和「这个模块开不开放」，不做按钮级权限。
 * 后端有 STUDENT / ADMIN / REVIEWER 三种角色，真正的权限边界在接口层。
 */
export function setupRouterGuard(router: Router): void {
  router.beforeEach((to) => {
    const auth = useAuthStore()

    if (to.meta.public) {
      // 已登录还去登录页 → 回工作台
      if (to.name === 'login' && auth.isLoggedIn && auth.isStaff) {
        return { path: '/dashboard' }
      }
      return true
    }

    if (!auth.isLoggedIn) {
      return { name: 'login', query: { redirect: to.fullPath } }
    }

    // 不是管理端账号：清会话，回 403
    if (!auth.isStaff) {
      auth.clear()
      return { name: 'forbidden' }
    }

    // 是管理端账号但该模块不开放：只跳 403，不要把人登出
    const roles = (to.meta.roles as UserRole[] | undefined) ?? ADMIN_ONLY
    const role = auth.user?.role
    if (!role || !roles.includes(role)) {
      return { name: 'forbidden' }
    }

    return true
  })

  router.afterEach((to) => {
    const title = typeof to.meta.title === 'string' ? to.meta.title : ''
    document.title = title ? `${title} · ${APP_TITLE}` : APP_TITLE
  })
}
