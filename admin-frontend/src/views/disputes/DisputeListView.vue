<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorState from '@/components/ErrorState.vue'
import { fetchPendingCases } from '@/api/dispute'
import type { DisputeCase } from '@/types/dispute'
import { CASE_STATUS_TEXT, REASON_TEXT, STAGE_TEXT, caseTagType } from '@/constants/dispute'
import { formatDateTime } from '@/utils/datetime'
import { toAppError, type AppError } from '@/utils/errors'

const router = useRouter()
const rows = ref<DisputeCase[]>([])
const loading = ref(true)
const error = ref<AppError | null>(null)

const verdictCount = computed(() => rows.value.filter((row) => row.status === 'VERDICT').length)
const escalatedCount = computed(() => rows.value.filter((row) => row.status === 'ESCALATED').length)

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    rows.value = await fetchPendingCases()
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    loading.value = false
  }
}

function open(row: DisputeCase): void {
  void router.push({ name: 'case-detail', params: { id: row.id } })
}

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

    <div class="case-list__summary">
      <div class="case-list__stat">
        <span>待处理</span>
        <strong>{{ rows.length }}</strong>
      </div>
      <div class="case-list__stat">
        <span>待复核裁决单</span>
        <strong>{{ verdictCount }}</strong>
      </div>
      <div class="case-list__stat">
        <span>由小法庭升级</span>
        <strong>{{ escalatedCount }}</strong>
      </div>
    </div>

    <ErrorState v-if="error" :error="error" @retry="load" />

    <el-table v-else v-loading="loading" :data="rows" border stripe>
      <el-table-column prop="id" label="案件号" width="96" />
      <el-table-column prop="orderId" label="订单号" width="96" />
      <el-table-column label="层级" width="140">
        <template #default="{ row }">{{ STAGE_TEXT[row.stage as keyof typeof STAGE_TEXT] }}</template>
      </el-table-column>
      <el-table-column label="状态" width="140">
        <template #default="{ row }">
          <el-tag :type="caseTagType(row.status)" effect="light">{{ CASE_STATUS_TEXT[row.status as keyof typeof CASE_STATUS_TEXT] }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="事由" min-width="160">
        <template #default="{ row }">{{ REASON_TEXT[row.reasonCode] ?? row.reasonCode }}</template>
      </el-table-column>
      <el-table-column label="申请时间" width="180">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button type="primary" link @click="open(row)">去处理</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState text="当前没有待处理的争议" hint="举证中的案件会在 24 小时后自动进入小法庭" />
      </template>
    </el-table>
  </div>
</template>

<style scoped>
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
</style>
