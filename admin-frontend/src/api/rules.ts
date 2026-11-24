import { http } from './http'
import type { Liability, RuleCatalog, RuleCatalogHistory } from '@/types/dispute'

/**
 * 规则库接口。
 *
 * 只能改「比例 / 责任归属 / 是否启用」三样，且必须写理由——
 * rule_code、reason_code、damage_level、party_role 是规则的身份，
 * 改身份等于换了另一条规则，历史裁决的引用会瞬间指向别处。
 */

export async function fetchRules(signal?: AbortSignal): Promise<RuleCatalog[]> {
  return http.get<RuleCatalog[]>('/api/admin/rules', undefined, { signal })
}

export async function fetchRuleHistory(
  code: string,
  signal?: AbortSignal,
): Promise<RuleCatalogHistory[]> {
  return http.get<RuleCatalogHistory[]>(`/api/admin/rules/${encodeURIComponent(code)}/history`, undefined, {
    signal,
  })
}

export interface RuleUpdateBody {
  defaultRatio: number
  defaultLiability: Liability
  enabled: boolean
  /** 至少 4 个字，后端强制校验 */
  note: string
}

export async function updateRule(code: string, body: RuleUpdateBody): Promise<RuleCatalog> {
  return http.put<RuleCatalog>(`/api/admin/rules/${encodeURIComponent(code)}`, body)
}
