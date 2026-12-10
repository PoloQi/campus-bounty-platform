import type {
  CaseStage,
  CaseStatus,
  DamageLevel,
  ImpactScope,
  Liability,
  RemedyType,
  SubReasonCode,
  VerdictAppealResult,
  VerdictAppealStatus,
  VerdictSource,
  VerdictStatus,
} from '@/types/dispute'

export const CASE_STATUS_TEXT: Record<CaseStatus, string> = {
  OPEN: '已受理',
  EVIDENCE: '举证中',
  VOTING: '陪审投票中',
  VERDICT: '待复核',
  RESOLVED: '已结案',
  WITHDRAWN: '已撤回',
  ESCALATED: '待管理员处理',
}

export const STAGE_TEXT: Record<CaseStage, string> = {
  L1: '规则自动裁决',
  L2: '校园小法庭',
  L3: '管理员复核',
  L4: '教师终审',
}

export const REASON_TEXT: Record<string, string> = {
  NOT_DELIVERED: '未按时交付',
  LATE: '迟到 / 未按约定时间',
  MISMATCH: '内容与描述不符',
  QUALITY: '质量问题',
  DAMAGE: '物品损坏或丢失',
  NO_SHOW: '爽约未到场',
  OFF_PLATFORM: '引导私下交易',
  ABUSE: '恶意申诉',
  OTHER: '其他',
}

/**
 * 原因树叶子文案。判责规则已经是「事由 × 子原因 × 影响范围 × 责任方」，
 * 管理端如果只显示原始 code，规则页与案件页都得靠人背枚举。
 */
export const SUB_REASON_TEXT: Record<SubReasonCode, string> = {
  NEVER_STARTED: '完全没开始 / 没交付',
  REFUSED: '明确拒绝或失联',
  LATE_LE_1H: '迟到 1 小时内',
  LATE_1_TO_6H: '迟到 1–6 小时',
  LATE_GT_6H: '迟到超过 6 小时',
  MINOR_DIFF: '细节 / 格式不符',
  CORE_DIFF: '核心内容不符',
  NOT_AS_AGREED: '完全不是约定内容',
  MINOR_DEFECT: '可用但有明显瑕疵',
  NEEDS_REWORK: '需要大量返工',
  UNUSABLE: '完全不可用',
  ITEM_DAMAGED: '物品损坏 / 丢失',
  SAFETY_ISSUE: '安全问题 / 人身风险',
  SELLER_NO_SHOW: '接单者未到场',
  BUYER_NO_SHOW: '买家未到场',
  PRIVATE_TRADE: '引导私下交易',
  EXTRA_CHARGE: '临时加价 / 二次收费',
  ABUSE: '恶意申诉 / 滥用售后',
  OTHER: '其他情况',
}

export const IMPACT_TEXT: Record<ImpactScope, string> = {
  WHOLE_ORDER: '整单未获服务',
  PARTIAL_TIME: '部分时段受影响',
  PARTIAL_ITEM: '部分交付物有问题',
  UNUSABLE: '交付物不可用',
  EXTRA_LOSS: '另有额外损失',
  ANY: '不区分',
}

export const REMEDY_TEXT: Record<RemedyType, string> = {
  FULL_REFUND: '全额退款',
  PARTIAL_REFUND: '部分退款',
  REDO: '补做 / 重做',
  COMPENSATE: '额外补偿',
}

/** 子原因 code → 文案；未知 code 原样返回，不吞掉异常值 */
export function subReasonText(code: string | null | undefined): string {
  if (!code) return '—'
  return SUB_REASON_TEXT[code as SubReasonCode] ?? code
}

export function impactText(code: string | null | undefined): string {
  if (!code) return '—'
  return IMPACT_TEXT[code as ImpactScope] ?? code
}

export function remedyText(code: string | null | undefined): string {
  if (!code) return '—'
  return REMEDY_TEXT[code as RemedyType] ?? code
}

/**
 * 事实摘要：新案件按「事由 · 子原因 · 影响范围 · 诉求」拼；
 * 三列全空的旧案件退回「事由 + 平台认定严重度」，不显示成空白。
 */
export function caseFactsText(source: {
  reasonCode?: string
  subReasonCode?: string | null
  impactScope?: string | null
  remedyType?: string | null
  damageLevel?: DamageLevel | null
}): string {
  const reason = REASON_TEXT[source.reasonCode ?? ''] ?? source.reasonCode ?? '—'
  if (!source.subReasonCode && !source.impactScope && !source.remedyType) {
    return source.damageLevel
      ? `${reason} · 严重度 ${DAMAGE_TEXT[source.damageLevel] ?? source.damageLevel}`
      : reason
  }
  const parts = [reason]
  if (source.subReasonCode) parts.push(subReasonText(source.subReasonCode))
  if (source.impactScope) parts.push(impactText(source.impactScope))
  if (source.remedyType) parts.push(remedyText(source.remedyType))
  return parts.join(' · ')
}

export const EVIDENCE_TEXT: Record<string, string> = {
  STATEMENT: '文字陈述',
  IMAGE: '图片',
  FILE: '文件',
  CHAT: '聊天快照',
}

export const VERDICT_STATUS_TEXT: Record<VerdictStatus, string> = {
  PENDING: '待复核',
  APPROVED: '已复核',
  REJECTED: '已驳回',
  EXECUTED: '已执行',
  /** 被复核改判替代：单子成立过，但结论已被推翻，不算驳回 */
  SUPERSEDED: '已改判',
}

export const DAMAGE_TEXT: Record<DamageLevel, string> = {
  MINOR: '轻微',
  MODERATE: '中等',
  MAJOR: '严重',
  SEVERE: '重大',
  TOTAL: '全部损失',
  ANY: '不区分',
}

export const LIABILITY_TEXT: Record<Liability, string> = {
  SELLER: '卖家担责',
  BUYER: '买家担责',
  BOTH: '双方各担',
  FORCE_MAJEURE: '不可抗力',
  UNDETERMINED: '责任未定',
}

export const APPEAL_STATUS_TEXT: Record<VerdictAppealStatus, string> = {
  PENDING: '待受理',
  REVIEWING: '复核中',
  UPHELD: '维持原判',
  OVERTURNED: '已改判',
  PARTIAL: '部分改判',
  REJECTED: '不予受理',
}

export const APPEAL_RESULT_TEXT: Record<VerdictAppealResult, string> = {
  UPHELD: '维持原判',
  OVERTURNED: '改判',
  PARTIAL: '部分改判',
  REJECTED: '不予受理',
}

export const VERDICT_SOURCE_TEXT: Record<VerdictSource, string> = {
  RULE: '规则引擎',
  JURY: '校园小法庭',
  ADMIN: '管理员',
  TEACHER: '教师终审',
}

/** 状态到标签颜色的映射，沿用举报页的红黄绿语义 */
export function caseTagType(status: CaseStatus): 'info' | 'warning' | 'success' | 'danger' {
  if (status === 'RESOLVED') return 'success'
  if (status === 'VERDICT' || status === 'ESCALATED') return 'danger'
  if (status === 'VOTING') return 'warning'
  return 'info'
}

export function verdictTagType(status: VerdictStatus): 'info' | 'warning' | 'success' | 'danger' {
  if (status === 'SUPERSEDED') return 'info'
  if (status === 'EXECUTED') return 'success'
  if (status === 'APPROVED') return 'warning'
  if (status === 'REJECTED') return 'danger'
  return 'info'
}

export function relationReasonText(reason: string): string {
  if (reason === 'TRADE_HISTORY') return '与当事人有过历史交易'
  if (reason === 'FREQUENT_CHAT') return '与当事人近 90 天私信往来频繁'
  return reason
}

export const money = (value: number | null | undefined): string =>
  `¥${Number(value ?? 0).toFixed(2)}`
