import { http } from './http'
import type {
  CaseListRow,
  CaseStatsView,
  CaseTimelineView,
  CaseView,
  DamageLevel,
  Liability,
  RelationWarning,
  RuleParty,
  RuleSuggestion,
  Verdict,
  VerdictAppeal,
  VerdictAppealResult,
  VerdictStats,
} from '@/types/dispute'

/**
 * 管理端争议接口。
 *
 * 三个和后端对齐的硬规则（都是 HTTP 200 + code 40000）：
 *   1. 复核人不能是裁决人 —— 同一个人点"复核"会被拒；
 *   2. 小法庭裁决单不能改金额，只能驳回重审；
 *   3. 执行只认 APPROVED 状态，未复核的单点"执行"直接失败。
 */

export type CaseQueue = 'pending' | 'evidence' | 'voting' | 'appeal'

/**
 * GET /api/admin/cases?queue=
 * 不传 queue 等价 pending；返回的队列行不含当事人 id（后端就不下发）。
 */
export async function fetchCaseQueue(
  queue: CaseQueue = 'pending',
  signal?: AbortSignal,
): Promise<CaseListRow[]> {
  return http.get<CaseListRow[]>('/api/admin/cases', { queue }, { signal })
}

/** 兼容旧调用方 */
export async function fetchPendingCases(signal?: AbortSignal): Promise<CaseListRow[]> {
  return fetchCaseQueue('pending', signal)
}

/** GET /api/admin/cases/stats —— 商责率 / 逾期率 / 推翻率 */
export async function fetchCaseStats(signal?: AbortSignal): Promise<CaseStatsView> {
  return http.get<CaseStatsView>('/api/admin/cases/stats', undefined, { signal })
}

/** GET /api/admin/cases/{id}/timeline —— 受理、举证、逾期、裁决、复核、处罚、结案 */
export async function fetchCaseTimeline(
  id: number,
  signal?: AbortSignal,
): Promise<CaseTimelineView> {
  return http.get<CaseTimelineView>(`/api/admin/cases/${id}/timeline`, undefined, { signal })
}

/** GET /api/admin/cases/{id} */
export async function fetchCase(id: number, signal?: AbortSignal): Promise<CaseView> {
  return http.get<CaseView>(`/api/admin/cases/${id}`, undefined, { signal })
}

/** POST /api/admin/cases/{id}/reveal-identity —— 仅超管；成功即代表审计已写入 */
export async function revealIdentity(
  caseId: number,
  reason: string,
): Promise<{ orderId: number }> {
  return http.post<{ orderId: number }>(`/api/admin/cases/${caseId}/reveal-identity`, { reason })
}

/** GET /api/admin/cases/{id}/verdicts —— 含已被驳回的历史单 */
export async function fetchVerdicts(id: number, signal?: AbortSignal): Promise<Verdict[]> {
  return http.get<Verdict[]>(`/api/admin/cases/${id}/verdicts`, undefined, { signal })
}

/** GET /api/admin/cases/{id}/relations —— 关联预警，只给任务号与原因 */
export async function fetchRelations(id: number, signal?: AbortSignal): Promise<RelationWarning> {
  return http.get<RelationWarning>(`/api/admin/cases/${id}/relations`, undefined, { signal })
}

/**
 * POST /api/admin/cases/{id}/assign-jury
 * 返回实际抽到的人数；少于 3 人时后端会把案件升级到 L3 并返回该人数。
 */
export async function assignJury(id: number): Promise<number> {
  return http.post<number>(`/api/admin/cases/${id}/assign-jury`)
}

export interface VerdictBody {
  releaseAmount: number
  refundAmount: number
  reasonCode: string
  comment: string
  /** S5：判责事实。填了就以比例为准，金额只能用来核对 */
  liability?: Liability
  damageLevel?: DamageLevel
  ruleCode?: string
  ratio?: number
}

/** 放款 + 退款必须等于订单金额，否则后端拒绝 */
export async function createVerdict(caseId: number, body: VerdictBody): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/cases/${caseId}/verdict`, body)
}

/**
 * POST /api/admin/cases/{id}/verdict-suggest —— 按规则库算建议值，只读不落库
 *
 * <p>新维度（子原因/影响范围）可省略：不给就用案件自己的事实；
 * damageLevel 仍必填，它是信用扣分的档位，不是退款比例的依据。
 */
export async function suggestVerdict(
  caseId: number,
  body: { damageLevel: DamageLevel; partyRole?: RuleParty; subReasonCode?: string; impactScope?: string },
  signal?: AbortSignal,
): Promise<RuleSuggestion> {
  return http.post<RuleSuggestion>(`/api/admin/cases/${caseId}/verdict-suggest`, body, { signal })
}

/** GET /api/admin/verdict-appeals?status= —— 缺省只列待处理 */
export async function fetchVerdictAppeals(
  status?: string,
  signal?: AbortSignal,
): Promise<VerdictAppeal[]> {
  return http.get<VerdictAppeal[]>('/api/admin/verdict-appeals', { status }, { signal })
}

export interface AppealDecisionBody {
  result: VerdictAppealResult
  newRefundAmount?: number
  newReleaseAmount?: number
  damageLevel?: DamageLevel
  liability?: Liability
  ruleCode?: string
  comment?: string
}

/** POST /api/admin/verdict-appeals/{id}/handle —— 维持/驳回不动钱，改判只搬差额 */
export async function handleVerdictAppeal(
  id: number,
  body: AppealDecisionBody,
): Promise<VerdictAppeal> {
  return http.post<VerdictAppeal>(`/api/admin/verdict-appeals/${id}/handle`, body)
}

export async function reviewVerdict(verdictId: number): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/verdicts/${verdictId}/review`)
}

export async function rejectVerdict(verdictId: number, reason: string): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/verdicts/${verdictId}/reject`, { reason })
}

export async function executeVerdict(verdictId: number): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/verdicts/${verdictId}/execute`)
}

/** GET /api/admin/verdicts/stats —— 裁决质量看板 */
export async function fetchVerdictStats(signal?: AbortSignal): Promise<VerdictStats> {
  return http.get<VerdictStats>('/api/admin/verdicts/stats', undefined, { signal })
}
