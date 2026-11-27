<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import PageHeader from '@/components/PageHeader.vue'
import ErrorState from '@/components/ErrorState.vue'
import { fetchReviewStats } from '@/api/reviews'
import type { FulfilTier, ReviewStats } from '@/types/reviews'
import { toAppError, type AppError } from '@/utils/errors'

const TIER_TEXT: Record<FulfilTier, string> = {
  EXCELLENT: '10–12 分',
  GOOD: '6–9.9 分',
  LIMITED: '3–5.9 分',
  SEVERE: '0–2.9 分',
  BLOCKED: '负分',
}
const TIER_ORDER: FulfilTier[] = ['EXCELLENT', 'GOOD', 'LIMITED', 'SEVERE', 'BLOCKED']

const stats = ref<ReviewStats | null>(null)
const loading = ref(false)
const error = ref<AppError | null>(null)

const upheldRate = computed(() => {
  const data = stats.value
  if (!data || !data.handledAppeals) return '暂无'
  return `${((data.upheldAppeals / data.handledAppeals) * 100).toFixed(1)}%`
})

const tierRows = computed(() => {
  const counts = stats.value?.tierCounts
  if (!counts) return []
  const total = TIER_ORDER.reduce((sum, key) => sum + (counts[key] || 0), 0) || 1
  return TIER_ORDER.map((key) => ({
    key,
    label: TIER_TEXT[key],
    count: counts[key] || 0,
    percent: ((counts[key] || 0) / total) * 100,
  }))
})

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    stats.value = await fetchReviewStats()
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <PageHeader title="评价治理统计" description="折叠率、申诉成立率与履约分分布，用于判断规则是松是紧。" />
    <ErrorState v-if="error" :message="error.message" @retry="load" />
    <template v-else>
      <el-row :gutter="12" v-loading="loading">
        <el-col :span="6">
          <div class="kpi"><span>待处理申诉</span><strong>{{ stats?.pendingAppeals ?? '—' }}</strong></div>
        </el-col>
        <el-col :span="6">
          <div class="kpi"><span>待审评价</span><strong>{{ stats?.riskyReviews ?? '—' }}</strong></div>
        </el-col>
        <el-col :span="6">
          <div class="kpi"><span>申诉成立率</span><strong>{{ upheldRate }}</strong></div>
        </el-col>
        <el-col :span="6">
          <div class="kpi">
            <span>平均星级</span>
            <strong>{{ stats?.averageScore == null ? '暂无' : Number(stats.averageScore).toFixed(2) }}</strong>
          </div>
        </el-col>
      </el-row>

      <section class="card">
        <h3>履约分分布</h3>
        <p class="hint">负分档人数持续变多，通常说明扣分规则过紧而不是学生变坏。</p>
        <div v-for="row in tierRows" :key="row.key" class="tier">
          <span class="tier-label">{{ row.label }}</span>
          <div class="tier-bar"><span :style="{ width: `${row.percent}%` }"></span></div>
          <span class="tier-count">{{ row.count }} 人</span>
        </div>
        <div class="folded">
          <span>折叠 {{ stats?.foldedReviews ?? 0 }} 条</span>
          <span>隐藏 {{ stats?.hiddenReviews ?? 0 }} 条</span>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.kpi { background: #fff; border: 1px solid var(--el-border-color-light); border-radius: 8px; padding: 14px; }
.kpi span { display: block; font-size: 12px; color: var(--el-text-color-secondary); }
.kpi strong { font-size: 24px; }
.card { background: #fff; border: 1px solid var(--el-border-color-light); border-radius: 8px; padding: 16px; margin-top: 16px; }
.card h3 { margin: 0 0 6px; font-size: 15px; }
.hint { color: var(--el-text-color-secondary); font-size: 12px; }
.tier { display: grid; grid-template-columns: 90px 1fr 60px; align-items: center; gap: 10px; margin: 10px 0; }
.tier-bar { height: 10px; background: var(--el-fill-color); border-radius: 999px; overflow: hidden; }
.tier-bar span { display: block; height: 100%; background: var(--el-color-primary); }
.tier-count, .tier-label { font-size: 13px; }
.folded { display: flex; gap: 16px; margin-top: 12px; font-size: 13px; color: var(--el-text-color-secondary); }
</style>
