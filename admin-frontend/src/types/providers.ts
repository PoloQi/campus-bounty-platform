import type { ServiceProviderStatus } from './enums'

/**
 * 服务者审核队列的一行。
 *
 * <p>快照（snapshot*）与当前值（creditScore / fulfilPoints / ordersCompleted / reviewCount）同时存在：
 * 审核员判断的是「他申请那天是什么水平」，执行时又需要知道「他现在有没有出问题」。
 * 只给一份，另一件事就只能猜。
 */
export interface ProviderAdminRow {
  id: number
  userId: number
  username: string | null
  nickname: string | null
  avatar: string | null
  status: ServiceProviderStatus
  shopName: string
  shopIntro: string | null
  applyReason: string | null
  snapshotCreditScore: number
  snapshotFulfilPoints: number
  snapshotOrdersCompleted: number
  snapshotReviewCount: number
  creditScore: number
  fulfilPoints: number
  ordersCompleted: number
  reviewCount: number
  openServiceCount: number
  appliedAt: string
  reviewedAt: string | null
  reviewerId: number | null
  reviewComment: string | null
}

/** 后端队列比通用分页多一个「待审总数」，侧栏红点与页头提示都读它 */
export interface ProviderPageRaw {
  items: ProviderAdminRow[]
  page: number
  hasNext: boolean
  pendingCount: number
}
