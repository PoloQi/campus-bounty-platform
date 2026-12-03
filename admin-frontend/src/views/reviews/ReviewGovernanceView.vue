<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorState from '@/components/ErrorState.vue'
import { fetchPendingAppeals, fetchRiskyReviews, handleAppeal } from '@/api/reviews'
import type { AdminReviewRow, AppealResult, ReviewAppeal } from '@/types/reviews'
import { errorMessage, toAppError, type AppError } from '@/utils/errors'
import { formatDateTime } from '@/utils/datetime'

const APPEAL_TYPE_TEXT: Record<string, string> = {
  FALSE: '虚假评价',
  MALICIOUS: '恶意差评',
  IRRELEVANT: '与交易无关',
  ABUSIVE: '言语不当',
}

const RESULT_OPTIONS: { value: AppealResult; label: string; hint: string }[] = [
  { value: 'UPHELD', label: '成立并隐藏', hint: '评价不再展示，也不计入口碑分' },
  { value: 'FOLD_OR_HIDE', label: '折叠且不计分', hint: '仍可看到，但权重归零' },
  { value: 'REJECTED', label: '驳回', hint: '评价与分数都不动' },
]

const risky = ref<AdminReviewRow[]>([])
const appeals = ref<ReviewAppeal[]>([])
const loading = ref(false)
const error = ref<AppError | null>(null)
const dialogVisible = ref(false)
const target = ref<ReviewAppeal | null>(null)
const busy = ref(false)
const form = reactive({ result: 'FOLD_OR_HIDE' as AppealResult, comment: '' })

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [pendingReviews, page] = await Promise.all([fetchRiskyReviews(), fetchPendingAppeals(0)])
    risky.value = pendingReviews
    appeals.value = page.content
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    loading.value = false
  }
}

/**
 * el-table 插槽的 row 类型是 DefaultRow（宽泛索引签名），直接当 ReviewAppeal 用会编译报错。
 * 收窄只放在这一处，模板里不必到处 as。
 */
function openHandle(value: unknown): void {
  const row = value as ReviewAppeal
  target.value = row
  form.result = 'FOLD_OR_HIDE'
  form.comment = ''
  dialogVisible.value = true
}

async function submit(): Promise<void> {
  if (!target.value) return
  if (form.result !== 'REJECTED' && form.comment.trim().length < 4) {
    ElMessage.warning('执行处置时必须写清理由，至少 4 个字')
    return
  }
  busy.value = true
  try {
    await handleAppeal(target.value.id, { result: form.result, comment: form.comment.trim() })
    ElMessage.success('已处置，被评价人的分数会同步重算')
    dialogVisible.value = false
    await load()
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  } finally {
    busy.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <PageHeader title="评价治理" description="待审评价来自突增等异常信号；申诉由被评价方提出。处置后口碑分即时重算。" />
    <ErrorState v-if="error" :error="error" @retry="load" />
    <template v-else>
      <section class="card">
        <div class="card-head">
          <h3>待处理申诉</h3>
          <el-button size="small" :loading="loading" @click="load">刷新</el-button>
        </div>
        <el-table v-if="appeals.length" :data="appeals" v-loading="loading" empty-text="暂无待处理申诉">
          <el-table-column prop="id" label="申诉" width="80" />
          <el-table-column prop="reviewId" label="评价" width="80" />
          <el-table-column label="类型" width="120">
            <template #default="{ row }">{{ APPEAL_TYPE_TEXT[row.type] || row.type }}</template>
          </el-table-column>
          <el-table-column prop="reason" label="理由" min-width="220" show-overflow-tooltip />
          <el-table-column label="提出时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button size="small" type="primary" @click="openHandle(row)">处理</el-button>
            </template>
          </el-table-column>
        </el-table>
        <EmptyState v-else description="没有待处理的申诉。" />
      </section>

      <section class="card">
        <div class="card-head">
          <h3>系统标注的待审评价</h3>
        </div>
        <el-table v-if="risky.length" :data="risky" v-loading="loading">
          <el-table-column prop="id" label="评价" width="80" />
          <el-table-column prop="toUserId" label="被评价人" width="110" />
          <el-table-column prop="content" label="内容" min-width="200" show-overflow-tooltip />
          <el-table-column prop="score" label="星级" width="80" />
          <el-table-column label="权重" width="90">
            <template #default="{ row }">{{ Number(row.weight).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column prop="flags" label="命中信号" min-width="160" />
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
        </el-table>
        <EmptyState v-else description="近期没有被系统标注的异常评价。" />
      </section>
    </template>

    <el-dialog v-model="dialogVisible" title="处置申诉" width="520px">
      <p class="hint">申诉理由：{{ target?.reason }}</p>
      <el-radio-group v-model="form.result" class="results">
        <el-radio v-for="option in RESULT_OPTIONS" :key="option.value" :value="option.value">
          {{ option.label }}
          <span class="sub">{{ option.hint }}</span>
        </el-radio>
      </el-radio-group>
      <el-input v-model="form.comment" type="textarea" :rows="3" maxlength="300" show-word-limit
                placeholder="处理意见，会通知申诉人" />
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="busy" @click="submit">提交处置</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.card { background: #fff; border: 1px solid var(--el-border-color-light); border-radius: 8px; padding: 16px; margin-bottom: 16px; }
.card-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; }
.card-head h3 { margin: 0; font-size: 15px; }
.hint, .sub { color: var(--el-text-color-secondary); font-size: 12px; }
.results { display: flex; flex-direction: column; gap: 8px; margin: 12px 0; }
.results .sub { margin-left: 6px; }
</style>
