/** 管理端评价治理与信用中心的返回结构 */

export type ReviewStatus = 'VISIBLE' | 'FOLDED' | 'HIDDEN' | 'PENDING'
export type AppealResult = 'UPHELD' | 'FOLD_OR_HIDE' | 'REJECTED'
export type FulfilTier = 'EXCELLENT' | 'GOOD' | 'LIMITED' | 'SEVERE' | 'BLOCKED'

/** 只有管理端才带 weight / flags，用户端视图里根本没有这两个字段 */
export interface AdminReviewRow {
  id: number
  orderId: number
  fromUserId: number
  toUserId: number
  content: string
  score: number | null
  status: ReviewStatus
  weight: number
  flags: string | null
  createdAt: string
}

export interface ReviewAppeal {
  id: number
  reviewId: number
  applicantId: number
  type: 'FALSE' | 'MALICIOUS' | 'IRRELEVANT' | 'ABUSIVE'
  reason: string
  evidence: string | null
  status: 'PENDING' | 'HANDLED'
  handlerId: number | null
  result: AppealResult | null
  comment: string | null
  createdAt: string
  handledAt: string | null
}

export interface Page<T> {
  content: T[]
  totalElements: number
  number: number
  size: number
}

export interface ReviewStats {
  pendingAppeals: number
  riskyReviews: number
  foldedReviews: number
  hiddenReviews: number
  upheldAppeals: number
  handledAppeals: number
  averageScore: number | null
  tierCounts: Record<FulfilTier, number>
}

export interface CreditEventRow {
  track: 'REPUTE' | 'FULFIL' | 'JURY'
  eventType: string
  delta: number
  scoreAfter: number
  note: string | null
  createdAt: string
}

export interface RecalcResult {
  scanned: number
  changed: number
  elapsedMs: number
}
