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
export type VerdictStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXECUTED' | 'SUPERSEDED'

export type DamageLevel = 'MINOR' | 'MODERATE' | 'MAJOR' | 'SEVERE' | 'TOTAL' | 'ANY'
export type Liability = 'SELLER' | 'BUYER' | 'BOTH' | 'FORCE_MAJEURE' | 'UNDETERMINED'
export type RuleParty = 'ANY' | 'BUYER' | 'SELLER'

export type VerdictAppealStatus =
  | 'PENDING'
  | 'REVIEWING'
  | 'UPHELD'
  | 'OVERTURNED'
  | 'PARTIAL'
  | 'REJECTED'

export type VerdictAppealResult = 'UPHELD' | 'OVERTURNED' | 'PARTIAL' | 'REJECTED'

export interface DisputeCase {
  id: number
  orderId: number
  caseType: 'APPEAL' | 'AFTER_SALE' | 'RECLAIM'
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
  /** 已退给买家的金额：申诉案件只裁这笔钱 */
  refundedAmount: number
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

  // ---- S5 判责与时限 ----
  liability: Liability | null
  damageLevel: DamageLevel | null
  ruleCode: string | null
  ruleVersion: number | null
  liabilityNote: string | null
  lateRespond: boolean
  /** 复核申请截止；配合 serverNow 做倒计时，避免管理员机器时钟不准 */
  appealDeadline: string | null
  serverNow: string | null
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
  liability: Liability | null
  damageLevel: DamageLevel | null
  ratio: number | null
  ruleCode: string | null
  ruleVersion: number | null
}

/** 案件队列行：后端刻意不下发当事人 id，前端也无字段可用 */
export interface CaseListRow {
  id: number
  orderId: number
  caseType: 'APPEAL' | 'AFTER_SALE'
  stage: CaseStage
  status: CaseStatus
  reasonCode: string
  amount: number
  appellantParty: PartyRole
  respondDeadline: string | null
  voteDeadline: string | null
  damageLevel: DamageLevel | null
  liability: Liability | null
  lateRespond: boolean
  hasAppeal: boolean
  createdAt: string
}

export interface CaseTimelineEvent {
  at: string
  type: string
  title: string
  detail: string | null
}

export interface CaseStatsView {
  totalCases: number
  /** 百分比 0-100 */
  sellerLiableRate: number
  /** 百分比 0-100 */
  lateRespondRate: number
  /** 百分比 0-100 */
  overturnRate: number
  byReason: Record<string, number>
  /** 三个分母单独下发，tooltip 才能说清"按什么算的" */
  executedVerdicts: number
  closedCases: number
  overturnedAppeals: number
}

export interface CaseTimelineView {
  events: CaseTimelineEvent[]
}

export interface VerdictAppeal {
  id: number
  verdictId: number
  caseId: number
  applicantId: number
  stage: string
  reason: string
  evidence: string | null
  status: VerdictAppealStatus
  reviewerId: number | null
  newVerdictId: number | null
  result: VerdictAppealResult | null
  comment: string | null
  expireAt: string | null
  createdAt: string
  handledAt: string | null
}

export interface RuleCatalog {
  id: number
  ruleCode: string
  /** 保留伪值 FORCE_MAJEURE / NO_EVIDENCE 也会出现在这里，所以不是 ReasonCode 联合类型 */
  reasonCode: string
  damageLevel: DamageLevel
  partyRole: RuleParty
  defaultLiability: Liability
  defaultRatio: number
  factors: string
  version: number
  enabled: boolean
  updatedAt: string
}

export interface RuleCatalogHistory {
  id: number
  ruleCode: string
  version: number
  oldRatio: number | null
  newRatio: number | null
  oldLiability: Liability | null
  newLiability: Liability | null
  oldEnabled: boolean | null
  newEnabled: boolean | null
  note: string | null
  changedBy: number | null
  createdAt: string
}

export interface RuleSuggestion {
  caseId: number
  reasonCode: string
  damageLevel: DamageLevel
  partyRole: RuleParty
  ruleCode: string
  ruleVersion: number
  liability: Liability
  ratio: number
  refundAmount: number
  releaseAmount: number
  factors: string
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
