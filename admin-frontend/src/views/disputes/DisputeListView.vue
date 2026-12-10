<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorState from '@/components/ErrorState.vue'
import { fetchCaseQueue, fetchCaseStats, type CaseQueue } from '@/api/dispute'
import type { CaseListRow, CaseStatsView } from '@/types/dispute'
import {
  CASE_STATUS_TEXT,
  DAMAGE_TEXT,
  LIABILITY_TEXT,
  REASON_TEXT,
  STAGE_TEXT,
  caseTagType,
  impactText,
  money,
  subReasonText,
} from '@/constants/dispute'
import { formatDateTime } from '@/utils/datetime'
import { toAppError, type AppError } from '@/utils/errors'

const router = useRouter()
const rows = ref<CaseListRow[]>([])
const loading = ref(true)
const error = ref<AppError | null>(null)
const queue = ref<CaseQueue>('pending')
const stats = ref<CaseStatsView | null>(null)

const QUEUES: { value: CaseQueue; label: string; hint: string }[] = [
  { value: 'pending', label: '待处理', hint: '升级 / 待复核 / 待受理，以及不会自动开审的 L3 举证案件' },
  { value: 'evidence', label: '举证中', hint: '所有仍在举证期的案件，含 L2 小法庭候选' },
  { value: 'voting', label: '陪审投票中', hint: '已开审，等待陪审员投满票' },
  { value: 'appeal', label: '复核待受理', hint: '已结案、仍在 7 天窗口内且有未处理的复核申请' },
]

const current = computed(() => QUEUES.find((item) => item.value === queue.value) ?? QUEUES[0])
const verdictCount = computed(() => rows.value.filter((row) => row.status === 'VERDICT').length)
const appealCount = computed(() => rows.value.filter((row) => row.hasAppeal).length)

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [list, overview] = await Promise.all([
      fetchCaseQueue(queue.value),
      fetchCaseStats().catch(() => null),
    ])
    rows.value = list
    stats.value = overview
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    loading.value = false
  }
}

function open(row: CaseListRow): void {
  void router.push({ name: 'case-detail', params: { id: row.id } })
}

watch(queue, load)
onMounted(load)
</script>

<template>
  <div class="case-list">
    <PageHeader
      title="争议案件"
      description="举证 → 小法庭 → 复核 → 执行。陪审阶段双方身份脱敏，任何一方都看不到实时票数。"
    >
      <template #actions>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <el-radio-group v-model="queue" class="case-list__queues">
      <el-radio-button v-for="item in QUEUES" :key="item.value" :value="item.value">
        {{ item.label }}
      </el-radio-button>
    </el-radio-group>
    <p class="case-list__hint">{{ current.hint }}</p>

    <div class="case-list__summary">
      <div class="case-list__stat">
        <span>本队列</span>
        <strong>{{ rows.length }}</strong>
        <small>待复核 {{ verdictCount }} · 有复核申请 {{ appealCount }}</small>
      </div>
      <div class="case-list__stat">
        <el-tooltip
          content="已执行裁决中，认定卖家担责的比例。分母是已执行裁决数，被改判替代的原单不计入。"
          placement="top"
        >
          <span>商责率</span>
        </el-tooltip>
        <strong>{{ stats ? stats.sellerLiableRate.toFixed(1) + '%' : '—' }}</strong>
        <small>分母：已执行裁决 {{ stats?.executedVerdicts ?? 0 }} 件</small>
      </div>
      <div class="case-list__stat">
        <el-tooltip content="已结案案件中，被诉方逾期未答辩的比例。" placement="top">
          <span>逾期率</span>
        </el-tooltip>
        <strong>{{ stats ? stats.lateRespondRate.toFixed(1) + '%' : '—' }}</strong>
        <small>分母：已结案 {{ stats?.closedCases ?? 0 }} 件</small>
      </div>
      <div class="case-list__stat">
        <el-tooltip
          content="复核结果为改判或部分改判的申请数 / 已执行裁决数。这个比率偏高说明首轮裁决质量不稳。"
          placement="top"
        >
          <span>推翻率</span>
        </el-tooltip>
        <strong>{{ stats ? stats.overturnRate.toFixed(1) + '%' : '—' }}</strong>
        <small>改判 {{ stats?.overturnedAppeals ?? 0 }} 件</small>
      </div>
    </div>

    <ErrorState v-if="error" :error="error" @retry="load" />

    <el-table v-else v-loading="loading" :data="rows" border stripe>
      <el-table-column prop="id" label="案件号" width="90" />
      <el-table-column prop="orderId" label="订单号" width="90" />
      <el-table-column label="类型" width="96">
        <template #default="{ row }">
          <el-tag v-if="row.caseType === 'AFTER_SALE'" type="warning" effect="plain">售后</el-tag>
          <el-tag v-else-if="row.caseType === 'RECLAIM'" type="danger" effect="plain">申诉</el-tag>
          <span v-else>争议</span>
        </template>
      </el-table-column>
      <el-table-column label="层级" width="130">
        <template #default="{ row }">{{ STAGE_TEXT[row.stage as keyof typeof STAGE_TEXT] }}</template>
      </el-table-column>
      <el-table-column label="状态" width="140">
        <template #default="{ row }">
          <el-tag :type="caseTagType(row.status)" effect="light">
            {{ CASE_STATUS_TEXT[row.status as keyof typeof CASE_STATUS_TEXT] }}
          </el-tag>
          <el-tag v-if="row.hasAppeal" class="case-list__badge" type="warning" effect="dark" size="small">
            复核
          </el-tag>
          <el-tag v-if="row.lateRespond" class="case-list__badge" type="info" effect="dark" size="small">
            逾期
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="事由 / 具体情况" min-width="220">
        <template #default="{ row }">
          <div>{{ REASON_TEXT[row.reasonCode] ?? row.reasonCode }}</div>
          <small v-if="row.subReasonCode" class="case-list__sub">{{ subReasonText(row.subReasonCode) }}</small>
        </template>
      </el-table-column>
      <el-table-column label="影响范围" width="130">
        <template #default="{ row }">{{ row.impactScope ? impactText(row.impactScope) : '—' }}</template>
      </el-table-column>
      <el-table-column label="严重度" width="100">
        <template #default="{ row }">
          {{ row.damageLevel ? DAMAGE_TEXT[row.damageLevel as keyof typeof DAMAGE_TEXT] : '—' }}
        </template>
      </el-table-column>
      <el-table-column label="责任" width="110">
        <template #default="{ row }">
          {{ row.liability ? LIABILITY_TEXT[row.liability as keyof typeof LIABILITY_TEXT] : '未认定' }}
        </template>
      </el-table-column>
      <el-table-column label="争议金额" width="110" align="right">
        <template #default="{ row }">{{ money(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="申请时间" width="170">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="110" fixed="right">
        <template #default="{ row }">
          <el-button type="primary" link @click="open(row as CaseListRow)">去处理</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState text="当前队列没有案件" hint="换个队列看看，或稍后刷新" />
      </template>
    </el-table>
  </div>
</template>

<style scoped>
.case-list__queues {
  margin-bottom: 8px;
}
.case-list__hint {
  margin: 0 0 14px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.case-list__summary {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
.case-list__stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 18px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
}
.case-list__stat span {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.case-list__stat strong {
  font-size: 22px;
  font-weight: 600;
}
.case-list__stat small {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.case-list__badge {
  margin-left: 6px;
}

/* 子原因是事由下面的一行注解，不该抢走案由本身的视觉权重 */
.case-list__sub {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
