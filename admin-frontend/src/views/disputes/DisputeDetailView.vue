<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import DetailSection from '@/components/DetailSection.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorState from '@/components/ErrorState.vue'
import { useAuthStore } from '@/stores/auth'
import { useConfirm } from '@/composables/useConfirm'
import {
  assignJury,
  createVerdict,
  executeVerdict,
  fetchCase,
  fetchCaseTimeline,
  fetchRelations,
  fetchVerdictAppeals,
  fetchVerdicts,
  handleVerdictAppeal,
  rejectVerdict,
  revealIdentity,
  reviewVerdict,
  suggestVerdict,
} from '@/api/dispute'
import { verifyDelivery } from '@/api/admin'
import type { DeliveryVerifyView } from '@/types/domain'
import type {
  CaseTimelineEvent,
  CaseView,
  DamageLevel,
  Liability,
  RelationWarning,
  Verdict,
  VerdictAppeal,
  VerdictAppealResult,
} from '@/types/dispute'
import {
  APPEAL_RESULT_TEXT,
  APPEAL_STATUS_TEXT,
  CASE_STATUS_TEXT,
  DAMAGE_TEXT,
  EVIDENCE_TEXT,
  LIABILITY_TEXT,
  REASON_TEXT,
  STAGE_TEXT,
  VERDICT_SOURCE_TEXT,
  VERDICT_STATUS_TEXT,
  caseFactsText,
  caseTagType,
  money,
  relationReasonText,
  verdictTagType,
} from '@/constants/dispute'
import { formatDateTime } from '@/utils/datetime'
import { errorMessage, toAppError, type AppError } from '@/utils/errors'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const { confirm } = useConfirm()

const caseId = computed(() => Number(route.params.id))
const data = ref<CaseView | null>(null)
const verdicts = ref<Verdict[]>([])
const relations = ref<RelationWarning | null>(null)
const timeline = ref<CaseTimelineEvent[]>([])
const appeals = ref<VerdictAppeal[]>([])
const loading = ref(true)
const busy = ref(false)
const error = ref<AppError | null>(null)

/** 凭证校验：按案件所属订单 id 调同一个只读入口，不新增接口 */
const verifying = ref(false)
const verifyResult = ref<DeliveryVerifyView | null>(null)
const VERIFY_TEXT: Record<DeliveryVerifyView['status'], string> = {
  CONSISTENT: '交付凭证摘要一致，未被改动',
  MISMATCH: '交付凭证摘要不一致，字段被改动过',
  NO_DIGEST: '这条凭证生成时没有摘要，无法比对',
}

async function checkDelivery(): Promise<void> {
  if (!data.value) return
  verifying.value = true
  try {
    verifyResult.value = await verifyDelivery(data.value.orderId)
    ElMessage.success(VERIFY_TEXT[verifyResult.value.status])
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  } finally {
    verifying.value = false
  }
}

const revealBusy = ref(false)

async function revealIdentityAndOpen(): Promise<void> {
  let reason = ''
  try {
    const answer = await ElMessageBox.prompt(
      '揭示真实身份会写入审计日志。请填写用途，至少 4 个字。',
      '揭示真实身份',
      {
        confirmButtonText: '揭示并查看订单',
        cancelButtonText: '取消',
        inputPlaceholder: '例如：核实双方是否为同一人',
        inputValidator: (value: string) =>
          value && value.trim().length >= 4 ? true : '至少写 4 个字',
      },
    )
    reason = answer.value.trim()
  } catch {
    return
  }

  revealBusy.value = true
  try {
    const result = await revealIdentity(caseId.value, reason)
    ElMessage.success('已记录审计，正在打开订单详情')
    await router.push({ name: 'order-detail', params: { id: result.orderId } })
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  } finally {
    revealBusy.value = false
  }
}

const form = ref({
  releaseAmount: 0,
  refundAmount: 0,
  comment: '',
  damageLevel: '' as DamageLevel | '',
  liability: '' as Liability | '',
  ruleCode: '',
  ratio: null as number | null,
})

const DAMAGE_OPTIONS = (Object.keys(DAMAGE_TEXT) as DamageLevel[])
  .filter((item) => item !== 'ANY')
  .map((item) => ({ value: item, label: DAMAGE_TEXT[item] }))
const LIABILITY_OPTIONS = (Object.keys(LIABILITY_TEXT) as Liability[]).map((item) => ({
  value: item,
  label: LIABILITY_TEXT[item],
}))

/** 填了责任与损害程度才算「按规则判责」；只填金额是手工裁决，两者口径不同 */
const hasFacts = computed(() => !!form.value.damageLevel && !!form.value.liability)

/** 证据图片直接铺开展示：只信任 /uploads/ 前缀，其余外链仍走附件链接 */
function evidenceImage(url: string | null): string {
  return typeof url === 'string' && /^\/uploads\/[a-z0-9._-]+$/i.test(url) ? url : ''
}

const canAssignJury = computed(() =>
  !!data.value && data.value.stage === 'L2' && data.value.status === 'EVIDENCE',
)
const activeVerdict = computed(() =>
  verdicts.value.find((item) => item.status === 'PENDING' || item.status === 'APPROVED') ?? null,
)
const canCreateVerdict = computed(() =>
  !!data.value && !activeVerdict.value && ['EVIDENCE', 'ESCALATED', 'OPEN', 'VOTING'].includes(data.value.status),
)
/** 卖家申诉只裁「已退给买家的那笔」，其余类型裁整张订单 */
const isReclaim = computed(() => data.value?.caseType === 'RECLAIM')
const verdictPot = computed(() =>
  Number(isReclaim.value ? (data.value?.refundedAmount ?? 0) : (data.value?.amount ?? 0)),
)
const potLabel = computed(() => (isReclaim.value ? '已退款金额' : '订单金额'))
const releaseLabel = computed(() => (isReclaim.value ? '追回给卖家' : '放款给卖家'))
const refundLabel = computed(() => (isReclaim.value ? '维持退款' : '退款给买家'))
/** 放款/追回 + 退款必须精确等于可裁决金额，前端先算一遍，避免白白提交一次 */
const sumMatches = computed(() => {
  if (!data.value) return false
  const total = Number(form.value.releaseAmount || 0) + Number(form.value.refundAmount || 0)
  return Math.abs(total - verdictPot.value) < 0.005
})

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [caseView, verdictList, warning, timelineView, appealList] = await Promise.all([
      fetchCase(caseId.value),
      fetchVerdicts(caseId.value),
      fetchRelations(caseId.value).catch(() => null),
      fetchCaseTimeline(caseId.value).catch(() => ({ events: [] as CaseTimelineEvent[] })),
      fetchVerdictAppeals(undefined).catch(() => [] as VerdictAppeal[]),
    ])
    data.value = caseView
    verdicts.value = verdictList
    relations.value = warning
    timeline.value = timelineView.events
    appeals.value = appealList.filter((item) => item.caseId === caseId.value)
    form.value.releaseAmount = Number(caseView.amount)
    form.value.refundAmount = 0
    form.value.comment = ''
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    loading.value = false
  }
}

async function run(action: () => Promise<unknown>, successText: string): Promise<void> {
  busy.value = true
  try {
    await action()
    ElMessage.success(successText)
    await load()
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  } finally {
    busy.value = false
  }
}

/** 比例是锚：改比例就重算金额，避免出现「比例 30%、金额填了 50%」的自相矛盾 */
function applyRatio(): void {
  if (!data.value || form.value.ratio === null) return
  const refund = Math.round(Number(data.value.amount) * Number(form.value.ratio) * 100) / 100
  form.value.refundAmount = refund
  form.value.releaseAmount = Math.round((Number(data.value.amount) - refund) * 100) / 100
}

async function takeSuggestion(): Promise<void> {
  if (!form.value.damageLevel) {
    ElMessage.warning('先选择损害程度，规则库按「事由 × 损害程度」匹配')
    return
  }
  busy.value = true
  try {
    const suggestion = await suggestVerdict(caseId.value, { damageLevel: form.value.damageLevel })
    form.value.ruleCode = suggestion.ruleCode
    form.value.liability = suggestion.liability
    form.value.ratio = Number(suggestion.ratio)
    form.value.refundAmount = Number(suggestion.refundAmount)
    form.value.releaseAmount = Number(suggestion.releaseAmount)
    ElMessage.success(`已套用规则 ${suggestion.ruleCode} v${suggestion.ruleVersion}`)
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  } finally {
    busy.value = false
  }
}

async function handleAppeal(appeal: VerdictAppeal, result: 'UPHELD' | 'REJECTED' | 'OVERTURNED'): Promise<void> {
  if (!data.value) return
  let body: Parameters<typeof handleVerdictAppeal>[1] = { result }
  if (result === 'OVERTURNED') {
    let refundText = ''
    try {
      const answer = await ElMessageBox.prompt(
        `订单金额 ${money(data.value.amount)}。改判只搬差额，不会重新结算整单。`,
        '改判：新退款金额',
        {
          confirmButtonText: '确认改判',
          cancelButtonText: '取消',
          inputPlaceholder: '例如 5.00',
          inputValidator: (value: string) => {
            const parsed = Number(value)
            if (Number.isNaN(parsed) || parsed < 0) return '请填不小于 0 的数字'
            if (parsed > Number(data.value!.amount)) return '不能超过订单金额'
            return true
          },
        },
      )
      refundText = answer.value.trim()
    } catch {
      return
    }
    const refund = Math.round(Number(refundText) * 100) / 100
    body = {
      result,
      newRefundAmount: refund,
      newReleaseAmount: Math.round((Number(data.value.amount) - refund) * 100) / 100,
      damageLevel: (form.value.damageLevel || undefined) as DamageLevel | undefined,
      liability: (form.value.liability || undefined) as Liability | undefined,
      comment: '复核改判',
    }
  }
  const accepted = await confirm({
    title: result === 'UPHELD' ? '维持原判？' : result === 'REJECTED' ? '不予受理？' : '确认改判？',
    rows: [
      { label: '申请单', value: `#${appeal.id}` },
      { label: '申请理由', value: appeal.reason },
    ],
    impact:
      result === 'OVERTURNED'
        ? '改判会立即搬动差额资金，原裁决单标记为已改判，不可撤销。'
        : '这一步不动钱，只写结论与审计。',
    confirmText: APPEAL_RESULT_TEXT[result],
  })
  if (!accepted) return
  await run(() => handleVerdictAppeal(appeal.id, body), `复核结论：${APPEAL_RESULT_TEXT[result]}`)
}

async function doAssign(): Promise<void> {
  const accepted = await confirm({
    title: '现在开小法庭？',
    rows: [
      { label: '案件', value: `#${caseId.value}` },
      { label: '陪审人数', value: '最多 5 人，不足 3 人时自动升级管理员' },
    ],
    impact: '开审后双方不能再补充证据，当事人也不能再行使更换裁判者的权利。',
    confirmText: '开审',
  })
  if (!accepted) return
  await run(async () => {
    const drawn = await assignJury(caseId.value)
    if (drawn < 3) {
      ElMessage.warning(`仅抽到 ${drawn} 名陪审员，案件已升级至管理员处理`)
    }
  }, '小法庭已开审')
}

async function submitVerdict(): Promise<void> {
  if (!data.value) return
  if (!form.value.comment.trim()) {
    ElMessage.warning('裁决理由必须填写')
    return
  }
  if (hasFacts.value && (form.value.damageLevel === '' || form.value.liability === '')) {
    ElMessage.warning('判责要同时写明责任归属与损害程度')
    return
  }
  if (!sumMatches.value) {
    ElMessage.warning(`${releaseLabel.value}与${refundLabel.value}之和必须等于${potLabel.value} ${money(verdictPot.value)}`)
    return
  }
  const accepted = await confirm({
    title: '签发裁决单？',
    rows: [
      { label: refundLabel.value, value: money(form.value.refundAmount) },
      { label: releaseLabel.value, value: money(form.value.releaseAmount) },
    ],
    impact: '裁决单不会立刻动钱：还需要另一位管理员复核，才能执行。',
    confirmText: '签发',
  })
  if (!accepted) return
  await run(
    () =>
      createVerdict(caseId.value, {
        releaseAmount: Number(form.value.releaseAmount),
        refundAmount: Number(form.value.refundAmount),
        reasonCode: data.value!.reasonCode,
        comment: form.value.comment.trim(),
        ...(hasFacts.value
          ? {
              damageLevel: form.value.damageLevel as DamageLevel,
              liability: form.value.liability as Liability,
              ruleCode: form.value.ruleCode || undefined,
              ratio: form.value.ratio ?? undefined,
            }
          : {}),
      }),
    '裁决单已签发，等待复核',
  )
}

async function doReview(verdict: Verdict): Promise<void> {
  const accepted = await confirm({
    title: '复核通过？',
    rows: [
      { label: '裁决单', value: `#${verdict.id}` },
      {
        label: `${refundLabel.value} / ${releaseLabel.value}`,
        value: `${money(verdict.refundAmount)} / ${money(verdict.releaseAmount)}`,
      },
    ],
    impact: '复核通过后即可执行。你自己签发的裁决单不能由你复核。',
    confirmText: '复核通过',
  })
  if (!accepted) return
  await run(() => reviewVerdict(verdict.id), '已复核通过')
}

async function doReject(verdict: Verdict): Promise<void> {
  let reason = ''
  try {
    const result = await ElMessageBox.prompt('驳回后案件回到管理员队列，需重新出单。请写明理由。', '驳回裁决单', {
      confirmButtonText: '驳回',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：证据不足，需补充交付记录',
      inputValidator: (value: string) => (value && value.trim().length >= 4 ? true : '至少写 4 个字'),
    })
    reason = result.value.trim()
  } catch {
    return
  }
  await run(() => rejectVerdict(verdict.id, reason), '已驳回，案件回到管理员队列')
}

async function doExecute(verdict: Verdict): Promise<void> {
  const accepted = await confirm({
    title: '执行裁决单？',
    rows: [
      { label: refundLabel.value, value: money(verdict.refundAmount) },
      { label: releaseLabel.value, value: money(verdict.releaseAmount) },
    ],
    impact: '执行即划账，不可撤销。请确认已复核且金额无误。',
    confirmText: '执行划账',
  })
  if (!accepted) return
  await run(() => executeVerdict(verdict.id), '裁决已执行，资金已划转')
}

function back(): void {
  void router.push({ name: 'cases' })
}

onMounted(load)
</script>

<template>
  <div class="case-detail">
    <el-button link class="case-detail__back" @click="back">← 返回争议列表</el-button>

    <ErrorState v-if="error" :error="error" @retry="load" />

    <template v-else-if="data">
      <PageHeader
        :title="`案件 #${data.id}`"
        :description="`${STAGE_TEXT[data.stage]} · ${REASON_TEXT[data.reasonCode] ?? data.reasonCode} · 订单 #${data.orderId}`"
      >
        <template #actions>
          <el-tag :type="caseTagType(data.status)" size="large" effect="light">
            {{ CASE_STATUS_TEXT[data.status] }}
          </el-tag>
          <el-button v-if="canAssignJury" type="primary" :loading="busy" @click="doAssign">开小法庭</el-button>
          <el-button
            v-if="auth.isAdmin"
            type="warning"
            :loading="revealBusy"
            @click="revealIdentityAndOpen"
          >
            揭示真实身份
          </el-button>
          <el-button :loading="loading" @click="load">刷新</el-button>
        </template>
      </PageHeader>

      <el-alert
        v-if="relations && relations.flags.length"
        class="case-detail__alert"
        type="warning"
        show-icon
        :closable="false"
        :title="relations.summary"
      >
        <template #default>
          <p>存在关联的陪审任务：</p>
          <ul class="case-detail__flags">
            <li v-for="flag in relations.flags" :key="flag.taskId">
              任务 #{{ flag.taskId }} · {{ relationReasonText(flag.reason) }}
            </li>
          </ul>
          <p class="case-detail__hint">建议驳回本单并重新开审，让新一批陪审员重新投票。</p>
        </template>
      </el-alert>

      <DetailSection title="案件信息" hint="默认脱敏；超级管理员可按审计留痕的「揭示真实身份」查看订单双方信息">
        <el-descriptions :column="2" border>
          <el-descriptions-item :label="potLabel">{{ money(verdictPot) }}</el-descriptions-item>
          <el-descriptions-item label="申请人">{{ data.appellantParty === 'BUYER' ? data.buyerLabel : data.sellerLabel }}</el-descriptions-item>
          <el-descriptions-item label="买方">{{ data.buyerLabel }}</el-descriptions-item>
          <el-descriptions-item label="卖方">{{ data.sellerLabel }}</el-descriptions-item>
          <el-descriptions-item label="受理时间">{{ formatDateTime(data.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="举证截止">{{ data.respondDeadline ? formatDateTime(data.respondDeadline) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="投票截止">{{ data.voteDeadline ? formatDateTime(data.voteDeadline) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="结案时间">{{ data.closedAt ? formatDateTime(data.closedAt) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="申请说明" :span="2">{{ data.reason }}</el-descriptions-item>
          <el-descriptions-item label="问题与诉求" :span="2">{{ caseFactsText(data) }}</el-descriptions-item>
          <el-descriptions-item v-if="data.voteSummary" label="投票分布" :span="2">{{ data.voteSummary }}</el-descriptions-item>
          <el-descriptions-item v-if="data.verdictSummary" label="执行结果" :span="2">{{ data.verdictSummary }}</el-descriptions-item>
        </el-descriptions>
      </DetailSection>

      <DetailSection title="证据与陈述" :hint="`共 ${data.evidences.length} 条，只增不删，每条带提交人与时间`">        <EmptyState v-if="!data.evidences.length" text="双方都还没有提交证据" hint="举证期内双方各有一次以上的补充机会" />
        <ul v-else class="case-evidence">
          <li v-for="(item, index) in data.evidences" :key="index" class="case-evidence__item">
            <div class="case-evidence__head">
              <strong>{{ item.party === 'BUYER' ? data.buyerLabel : data.sellerLabel }}</strong>
              <span>{{ EVIDENCE_TEXT[item.type] }} · {{ formatDateTime(item.createdAt) }}</span>
            </div>
            <p v-if="item.content" class="case-evidence__text">{{ item.content }}</p>
            <div v-if="evidenceImage(item.url)" class="case-evidence__figure">
              <el-image
                :src="evidenceImage(item.url)"
                :preview-src-list="[evidenceImage(item.url)]"
                :initial-index="0"
                preview-teleported
                fit="scale-down"
                :alt="`${EVIDENCE_TEXT[item.type]}图片`"
                class="case-evidence__img"
              />
              <a :href="evidenceImage(item.url)" target="_blank" rel="noopener">查看原图</a>
            </div>
            <a v-else-if="item.url" :href="item.url" target="_blank" rel="noopener">查看附件</a>
          </li>
        </ul>
      </DetailSection>

      <DetailSection title="交付凭证" hint="按本案订单重算摘要，只读比对，不改任何数据">
        <div class="toolbar">
          <el-button type="primary" :loading="verifying" @click="checkDelivery">校验本单凭证</el-button>
          <span v-if="verifyResult" class="mono">
            重算 {{ verifyResult.digestShort ?? '—' }} / 存储 {{ verifyResult.storedDigestShort ?? '—' }}
          </span>
        </div>
        <el-alert
          v-if="verifyResult"
          class="case-detail__alert"
          :type="verifyResult.status === 'CONSISTENT' ? 'success' : verifyResult.status === 'MISMATCH' ? 'error' : 'warning'"
          :title="VERIFY_TEXT[verifyResult.status]"
          :closable="false"
          show-icon
        />
      </DetailSection>

      <DetailSection title="案件时间线" hint="受理、举证、逾期、裁决、复核、处罚、结案，全部来自既有记录">
        <EmptyState v-if="!timeline.length" text="还没有可展示的事件" hint="案件生成后即开始记录" />
        <ul v-else class="case-timeline">
          <li v-for="(event, index) in timeline" :key="index" class="case-timeline__item">
            <span class="case-timeline__at">{{ formatDateTime(event.at) }}</span>
            <div class="case-timeline__body">
              <strong>{{ event.title }}</strong>
              <p v-if="event.detail">{{ event.detail }}</p>
            </div>
          </li>
        </ul>
      </DetailSection>

      <DetailSection title="裁决单" hint="裁决 → 复核 → 执行；复核人不能是裁决人">
        <el-table :data="verdicts" border>
          <el-table-column prop="id" label="单号" width="80" />
          <el-table-column label="来源" width="120">
            <template #default="{ row }">{{ VERDICT_SOURCE_TEXT[row.source as keyof typeof VERDICT_SOURCE_TEXT] }}</template>
          </el-table-column>
          <el-table-column :label="refundLabel" width="120">
            <template #default="{ row }">{{ money(row.refundAmount) }}</template>
          </el-table-column>
          <el-table-column :label="releaseLabel" width="120">
            <template #default="{ row }">{{ money(row.releaseAmount) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="verdictTagType(row.status)" effect="light">
                {{ VERDICT_STATUS_TEXT[row.status as keyof typeof VERDICT_STATUS_TEXT] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="理由" min-width="200">
            <template #default="{ row }">
              <p class="case-detail__comment">{{ row.comment }}</p>
              <p v-if="row.rejectReason" class="case-detail__reject">驳回理由：{{ row.rejectReason }}</p>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="180" fixed="right">
            <template #default="{ row }">
              <template v-if="row.status === 'PENDING'">
                <el-button type="primary" link :disabled="busy" @click="doReview(row as Verdict)">复核</el-button>
                <el-button type="danger" link :disabled="busy" @click="doReject(row as Verdict)">驳回</el-button>
              </template>
              <el-button v-else-if="row.status === 'APPROVED'" type="primary" link :disabled="busy" @click="doExecute(row as Verdict)">
                执行划账
              </el-button>
              <span v-else class="case-detail__done">—</span>
            </template>
          </el-table-column>
          <template #empty>
            <EmptyState text="还没有裁决单" hint="举证结束后可由小法庭自动生成，或由管理员直接签发" />
          </template>
        </el-table>

        <el-form v-if="canCreateVerdict" class="case-verdict-form" label-width="120px">
          <el-form-item :label="potLabel">{{ money(verdictPot) }}</el-form-item>
          <el-form-item label="平台认定严重度">
            <el-select v-model="form.damageLevel" placeholder="按事实选择" clearable style="width: 180px">
              <el-option v-for="item in DAMAGE_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
            <el-button
              v-if="!isReclaim"
              class="case-verdict-form__suggest"
              :loading="busy"
              @click="takeSuggestion"
            >
              取规则建议值
            </el-button>
          </el-form-item>
          <el-form-item label="责任归属">
            <el-select v-model="form.liability" placeholder="谁担责" clearable style="width: 180px">
              <el-option v-for="item in LIABILITY_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
            <span class="case-verdict-form__hint">
              {{ isReclaim
                ? '申诉只记责任用于信用扣分，金额按下方直接填写'
                : hasFacts ? '按规则判责：金额由比例推导，手填只能用来核对' : '只填金额即为手工裁决，不会写进规则统计' }}
            </span>
          </el-form-item>
          <el-form-item v-if="!isReclaim" label="规则 / 比例">
            <el-input v-model="form.ruleCode" placeholder="留空表示手工裁决" style="width: 200px" />
            <el-input-number
              v-model="form.ratio"
              :min="0"
              :max="1"
              :step="0.05"
              :precision="2"
              class="case-verdict-form__ratio"
              @change="applyRatio"
            />
          </el-form-item>
          <el-form-item :label="releaseLabel">
            <el-input-number v-model="form.releaseAmount" :min="0" :max="verdictPot" :precision="2" :step="1" />
          </el-form-item>
          <el-form-item :label="refundLabel">
            <el-input-number v-model="form.refundAmount" :min="0" :max="verdictPot" :precision="2" :step="1" />
            <span class="case-verdict-form__hint" :class="{ 'is-bad': !sumMatches }">
              合计 {{ money(form.releaseAmount + form.refundAmount) }}／应等于 {{ money(verdictPot) }}
              <template v-if="isReclaim">（申诉按金额裁决，不套用退款比例表）</template>
            </span>
          </el-form-item>
          <el-form-item label="裁决理由">
            <el-input v-model="form.comment" type="textarea" :rows="3" maxlength="500" show-word-limit
              placeholder="写清认定的事实与依据，这段话会随裁决单长期留存" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="busy" :disabled="!sumMatches" @click="submitVerdict">签发裁决单</el-button>
          </el-form-item>
        </el-form>
      </DetailSection>

      <DetailSection
        v-if="appeals.length"
        title="复核申请"
        hint="裁决执行后 7 天内、每方每案一次；受理人不能是原裁决人、原复核人或申请人"
      >
        <el-table :data="appeals" border>
          <el-table-column prop="id" label="申请号" width="90" />
          <el-table-column prop="verdictId" label="裁决单" width="90" />
          <el-table-column label="状态" width="120">
            <template #default="{ row }">
              <el-tag effect="light">{{ APPEAL_STATUS_TEXT[row.status as keyof typeof APPEAL_STATUS_TEXT] }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="理由" min-width="220">
            <template #default="{ row }">
              <p class="case-detail__comment">{{ row.reason }}</p>
              <p v-if="row.evidence" class="case-detail__reject">补充说明：{{ row.evidence }}</p>
            </template>
          </el-table-column>
          <el-table-column label="结论" min-width="160">
            <template #default="{ row }">
              <span v-if="row.result">{{ APPEAL_RESULT_TEXT[row.result as VerdictAppealResult] }}</span>
              <span v-else class="case-detail__done">—</span>
              <p v-if="row.comment" class="case-detail__comment">{{ row.comment }}</p>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="220" fixed="right">
            <template #default="{ row }">
              <template v-if="row.status === 'PENDING' || row.status === 'REVIEWING'">
                <el-button type="primary" link :disabled="busy" @click="handleAppeal(row as VerdictAppeal, 'UPHELD')">维持</el-button>
                <el-button type="info" link :disabled="busy" @click="handleAppeal(row as VerdictAppeal, 'REJECTED')">不予受理</el-button>
                <!-- 追偿类案件按次结算：钱已经划过一次，改判要反向再划，方向一错就是凭空造钱 -->
                <el-button
                  v-if="row.status !== 'REVIEWING' && !isReclaim"
                  type="danger"
                  link
                  :disabled="busy"
                  @click="handleAppeal(row as VerdictAppeal, 'OVERTURNED')"
                >
                  改判
                </el-button>
              </template>
              <span v-else class="case-detail__done">—</span>
            </template>
          </el-table-column>
          <template #empty>
            <EmptyState text="没有复核申请" hint="裁决执行后 7 天内，双方各有一次申请机会" />
          </template>
        </el-table>
      </DetailSection>
    </template>
  </div>
</template>

<style scoped>
.case-detail__back {
  margin-bottom: 8px;
}
.case-detail__alert {
  margin-bottom: 16px;
}
.case-detail__flags {
  margin: 6px 0;
  padding-left: 18px;
}
.case-detail__hint {
  margin: 0;
  font-size: 13px;
}
.case-detail__comment {
  margin: 0;
  line-height: 1.6;
}
.case-detail__reject {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--el-color-danger);
}
.case-detail__done {
  color: var(--el-text-color-placeholder);
}
.case-evidence {
  display: grid;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.case-evidence__item {
  padding: 12px 14px;
  background: var(--el-fill-color-lighter);
  border-radius: 8px;
}
.case-evidence__head {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.case-evidence__text {
  margin: 0 0 6px;
  line-height: 1.6;
}
.case-evidence__figure {
  display: inline-flex;
  flex-direction: column;
  gap: 4px;
}
.case-evidence__img {
  width: 240px;
  max-width: 100%;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  background: #fff;
}
.case-evidence__figure a {
  font-size: 12px;
}
.case-verdict-form {
  max-width: 640px;
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px dashed var(--el-border-color);
}
.case-verdict-form__hint {
  margin-left: 12px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.case-verdict-form__hint.is-bad {
  color: var(--el-color-danger);
}
.case-verdict-form__suggest {
  margin-left: 12px;
}
.case-verdict-form__ratio {
  margin-left: 12px;
}
.case-timeline {
  display: grid;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.case-timeline__item {
  display: grid;
  grid-template-columns: 170px 1fr;
  gap: 12px;
  padding: 10px 14px;
  background: var(--el-fill-color-lighter);
  border-radius: 8px;
}
.case-timeline__at {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.case-timeline__body p {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--el-text-color-regular);
}
</style>
