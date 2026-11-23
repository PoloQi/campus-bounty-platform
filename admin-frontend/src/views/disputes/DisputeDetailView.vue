<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import DetailSection from '@/components/DetailSection.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorState from '@/components/ErrorState.vue'
import { useConfirm } from '@/composables/useConfirm'
import {
  assignJury,
  createVerdict,
  executeVerdict,
  fetchCase,
  fetchRelations,
  fetchVerdicts,
  rejectVerdict,
  reviewVerdict,
} from '@/api/dispute'
import type { CaseView, RelationWarning, Verdict } from '@/types/dispute'
import {
  CASE_STATUS_TEXT,
  EVIDENCE_TEXT,
  REASON_TEXT,
  STAGE_TEXT,
  VERDICT_SOURCE_TEXT,
  VERDICT_STATUS_TEXT,
  caseTagType,
  money,
  relationReasonText,
  verdictTagType,
} from '@/constants/dispute'
import { formatDateTime } from '@/utils/datetime'
import { errorMessage, toAppError, type AppError } from '@/utils/errors'

const route = useRoute()
const router = useRouter()
const confirm = useConfirm()

const caseId = computed(() => Number(route.params.id))
const data = ref<CaseView | null>(null)
const verdicts = ref<Verdict[]>([])
const relations = ref<RelationWarning | null>(null)
const loading = ref(true)
const busy = ref(false)
const error = ref<AppError | null>(null)

const form = ref({ releaseAmount: 0, refundAmount: 0, comment: '' })

const canAssignJury = computed(() =>
  !!data.value && data.value.stage === 'L2' && data.value.status === 'EVIDENCE',
)
const activeVerdict = computed(() =>
  verdicts.value.find((item) => item.status === 'PENDING' || item.status === 'APPROVED') ?? null,
)
const canCreateVerdict = computed(() =>
  !!data.value && !activeVerdict.value && ['EVIDENCE', 'ESCALATED', 'OPEN', 'VOTING'].includes(data.value.status),
)
/** 放款 + 退款必须精确等于订单金额，前端先算一遍，避免白白提交一次 */
const sumMatches = computed(() => {
  if (!data.value) return false
  const total = Number(form.value.releaseAmount || 0) + Number(form.value.refundAmount || 0)
  return Math.abs(total - Number(data.value.amount)) < 0.005
})

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [caseView, verdictList, warning] = await Promise.all([
      fetchCase(caseId.value),
      fetchVerdicts(caseId.value),
      fetchRelations(caseId.value).catch(() => null),
    ])
    data.value = caseView
    verdicts.value = verdictList
    relations.value = warning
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
  if (!sumMatches.value) {
    ElMessage.warning(`放款与退款之和必须等于订单金额 ${money(data.value.amount)}`)
    return
  }
  const accepted = await confirm({
    title: '签发裁决单？',
    rows: [
      { label: '退款给买家', value: money(form.value.refundAmount) },
      { label: '放款给卖家', value: money(form.value.releaseAmount) },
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
      }),
    '裁决单已签发，等待复核',
  )
}

async function doReview(verdict: Verdict): Promise<void> {
  const accepted = await confirm({
    title: '复核通过？',
    rows: [
      { label: '裁决单', value: `#${verdict.id}` },
      { label: '退款 / 放款', value: `${money(verdict.refundAmount)} / ${money(verdict.releaseAmount)}` },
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
      { label: '退款给买家', value: money(verdict.refundAmount) },
      { label: '放款给卖家', value: money(verdict.releaseAmount) },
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

      <DetailSection title="案件信息" hint="双方身份已脱敏，系统不向审理者下发昵称与联系方式">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="争议金额">{{ money(data.amount) }}</el-descriptions-item>
          <el-descriptions-item label="申请人">{{ data.appellantParty === 'BUYER' ? data.buyerLabel : data.sellerLabel }}</el-descriptions-item>
          <el-descriptions-item label="买方">{{ data.buyerLabel }}</el-descriptions-item>
          <el-descriptions-item label="卖方">{{ data.sellerLabel }}</el-descriptions-item>
          <el-descriptions-item label="受理时间">{{ formatDateTime(data.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="举证截止">{{ data.respondDeadline ? formatDateTime(data.respondDeadline) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="投票截止">{{ data.voteDeadline ? formatDateTime(data.voteDeadline) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="结案时间">{{ data.closedAt ? formatDateTime(data.closedAt) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="申请说明" :span="2">{{ data.reason }}</el-descriptions-item>
          <el-descriptions-item v-if="data.voteSummary" label="投票分布" :span="2">{{ data.voteSummary }}</el-descriptions-item>
          <el-descriptions-item v-if="data.verdictSummary" label="执行结果" :span="2">{{ data.verdictSummary }}</el-descriptions-item>
        </el-descriptions>
      </DetailSection>

      <DetailSection title="证据与陈述" :hint="`共 ${data.evidences.length} 条，只增不删，每条带提交人与时间`">
        <EmptyState v-if="!data.evidences.length" text="双方都还没有提交证据" hint="举证期内双方各有一次以上的补充机会" />
        <ul v-else class="case-evidence">
          <li v-for="(item, index) in data.evidences" :key="index" class="case-evidence__item">
            <div class="case-evidence__head">
              <strong>{{ item.party === 'BUYER' ? data.buyerLabel : data.sellerLabel }}</strong>
              <span>{{ EVIDENCE_TEXT[item.type] }} · {{ formatDateTime(item.createdAt) }}</span>
            </div>
            <p v-if="item.content" class="case-evidence__text">{{ item.content }}</p>
            <a v-if="item.url" :href="item.url" target="_blank" rel="noopener">查看附件</a>
          </li>
        </ul>
      </DetailSection>

      <DetailSection title="裁决单" hint="裁决 → 复核 → 执行；复核人不能是裁决人">
        <el-table :data="verdicts" border>
          <el-table-column prop="id" label="单号" width="80" />
          <el-table-column label="来源" width="120">
            <template #default="{ row }">{{ VERDICT_SOURCE_TEXT[row.source as keyof typeof VERDICT_SOURCE_TEXT] }}</template>
          </el-table-column>
          <el-table-column label="退款" width="110">
            <template #default="{ row }">{{ money(row.refundAmount) }}</template>
          </el-table-column>
          <el-table-column label="放款" width="110">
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
                <el-button type="primary" link :disabled="busy" @click="doReview(row)">复核</el-button>
                <el-button type="danger" link :disabled="busy" @click="doReject(row)">驳回</el-button>
              </template>
              <el-button v-else-if="row.status === 'APPROVED'" type="primary" link :disabled="busy" @click="doExecute(row)">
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
          <el-form-item label="订单金额">{{ money(data.amount) }}</el-form-item>
          <el-form-item label="放款给卖家">
            <el-input-number v-model="form.releaseAmount" :min="0" :max="data.amount" :precision="2" :step="1" />
          </el-form-item>
          <el-form-item label="退款给买家">
            <el-input-number v-model="form.refundAmount" :min="0" :max="data.amount" :precision="2" :step="1" />
            <span class="case-verdict-form__hint" :class="{ 'is-bad': !sumMatches }">
              合计 {{ money(form.releaseAmount + form.refundAmount) }}／应等于 {{ money(data.amount) }}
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
</style>
