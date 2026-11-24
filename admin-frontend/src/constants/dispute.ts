import type {
  CaseStage,
  CaseStatus,
  DamageLevel,
  Liability,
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
  MISMATCH: '内容与描述不符',
  QUALITY: '质量问题',
  OFF_PLATFORM: '引导私下交易',
  OTHER: '其他',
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

/** 状态到标签颜色的映射，和申诉页保持一致的红黄绿语义 */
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
