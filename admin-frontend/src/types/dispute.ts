/** 争议案件类型，字段与后端 dispute 包一一对应 */

export type CaseStage = 'L1' | 'L2' | 'L3' | 'L4'

export type CaseStatus =
  | 'OPEN'
  | 'EVIDENCE'
  | 'VOTING'
  | 'VERDICT'
  | 'RESOLVED'
  | 'WITHDRAWN'
  | 'ESCALATED'

export type PartyRole = 'BUYER' | 'SELLER'
export type EvidenceType = 'STATEMENT' | 'IMAGE' | 'FILE' | 'CHAT'
export type VerdictSource = 'RULE' | 'JURY' | 'ADMIN' | 'TEACHER'
export type VerdictStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXECUTED'

export interface DisputeCase {
  id: number
  orderId: number
  caseType: 'APPEAL' | 'AFTER_SALE'
  stage: CaseStage
  status: CaseStatus
  fromStatus: string
  appellantId: number
  respondentId: number | null
  appellantRole: PartyRole
  reasonCode: string
  reason: string
  assigneeId: number | null
  buyerChallengeUsed: boolean
  sellerChallengeUsed: boolean
  verdictId: number | null
  respondDeadline: string | null
  voteDeadline: string | null
  closedAt: string | null
  createdAt: string
}

export interface EvidenceView {
  party: PartyRole
  type: EvidenceType
  content: string | null
  url: string | null
  createdAt: string
}

/**
 * 案件视图。后端刻意不下发任何用户 id / 昵称，
 * 所以这里也没有字段可用——脱敏是接口层面的，不是前端藏的。
 */
export interface CaseView {
  id: number
  orderId: number
  caseType: string
  stage: CaseStage
  status: CaseStatus
  reasonCode: string
  reason: string
  amount: number
  myRole: PartyRole | null
  participant: boolean
  canSubmitEvidence: boolean
  buyerLabel: string
  sellerLabel: string
  appellantParty: PartyRole
  respondDeadline: string | null
  voteDeadline: string | null
  createdAt: string
  closedAt: string | null
  evidences: EvidenceView[]
  verdictSummary: string | null
  voteSummary: string | null
}

export interface Verdict {
  id: number
  caseId: number
  orderId: number
  source: VerdictSource
  releaseAmount: number
  refundAmount: number
  reasonCode: string
  comment: string
  status: VerdictStatus
  createdBy: number | null
  reviewedBy: number | null
  rejectReason: string | null
  executedAt: string | null
  createdAt: string
}

export interface RelationFlag {
  taskId: number
  reason: 'TRADE_HISTORY' | 'FREQUENT_CHAT'
}

export interface RelationWarning {
  flags: RelationFlag[]
  summary: string
}

export interface ActorStat {
  userId: number
  handled: number
  rejected: number
  rejectRatePercent: number
}

export interface VerdictStats {
  total: number
  executed: number
  rejected: number
  pending: number
  bySource: Record<string, number>
  creators: ActorStat[]
  reviewers: ActorStat[]
}
