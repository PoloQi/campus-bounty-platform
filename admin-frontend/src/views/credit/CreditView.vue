<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorState from '@/components/ErrorState.vue'
import { fetchCreditEvents, grantTrainingBonus, recalcCredit } from '@/api/credit'
import type { CreditEventRow } from '@/types/reviews'
import { errorMessage, toAppError, type AppError } from '@/utils/errors'
import { formatDateTime } from '@/utils/datetime'

const EVENT_TEXT: Record<string, string> = {
  ON_TIME: '按时交付',
  EARLY: '提前完成',
  LIABLE: '判责扣分',
  TRAINING: '培训/志愿加分',
  RESET: '月度重置',
  REVERSAL: '改判冲正',
  JURY: '参与评审',
  JURY_AGREE: '评审与终局一致',
  REVIEW: '收到评价',
}

const userId = ref<number | ''>('')
const events = ref<CreditEventRow[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref<AppError | null>(null)
const loaded = ref(false)
const grantVisible = ref(false)
const grant = reactive({ note: '' })

async function load(): Promise<void> {
  if (!userId.value) {
    ElMessage.warning('请输入用户 ID')
    return
  }
  loading.value = true
  error.value = null
  try {
    events.value = await fetchCreditEvents(Number(userId.value))
    loaded.value = true
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    loading.value = false
  }
}

async function recalc(): Promise<void> {
  busy.value = true
  error.value = null
  try {
    const result = await recalcCredit(userId.value ? [Number(userId.value)] : undefined)
    ElMessage.success(`扫描 ${result.scanned} 人，更新 ${result.changed} 人，耗时 ${result.elapsedMs}ms`)
    if (userId.value) await load()
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    busy.value = false
  }
}

async function submitGrant(): Promise<void> {
  if (!userId.value) return
  if (grant.note.trim().length < 4) {
    ElMessage.warning('必须写明授予理由，会进审计日志')
    return
  }
  busy.value = true
  try {
    await grantTrainingBonus(Number(userId.value), grant.note.trim())
    ElMessage.success('已授予培训加分（每月上限 +6，不涉及任何金额）')
    grantVisible.value = false
    grant.note = ''
    await load()
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="信用中心" description="查看某人的履约分流水、手动重算口碑分、授予培训加分。所有动作都会写审计日志。" />
    <section class="card">
      <div class="toolbar">
        <el-input v-model="userId" placeholder="用户 ID" style="width: 160px" />
        <el-button type="primary" :loading="loading" @click="load">查事件流水</el-button>
        <el-button :loading="busy" @click="recalc">重算口碑分</el-button>
        <el-button :disabled="!userId" @click="grantVisible = true">授予培训加分</el-button>
      </div>
      <p class="hint">重算只处理指定用户，同步返回结果，便于答辩现场演示「改一条规则，分数立刻跟着动」。</p>
    </section>

    <ErrorState v-if="error" :message="error.message" @retry="load" />
    <section v-else-if="loaded" class="card">
      <h3>用户 #{{ userId }} 的履约分事件</h3>
      <el-table v-if="events.length" :data="events">
        <el-table-column label="轨道" width="100">
          <template #default="{ row }">{{ row.track === 'FULFIL' ? '履约' : row.track === 'JURY' ? '评审' : '口碑' }}</template>
        </el-table-column>
        <el-table-column label="事件" width="150">
          <template #default="{ row }">{{ EVENT_TEXT[row.eventType] || row.eventType }}</template>
        </el-table-column>
        <el-table-column label="变化" width="100">
          <template #default="{ row }">
            <span :class="Number(row.delta) < 0 ? 'down' : Number(row.delta) > 0 ? 'up' : 'flat'">
              {{ Number(row.delta) > 0 ? '+' : '' }}{{ Number(row.delta).toFixed(1) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="之后" width="90">
          <template #default="{ row }">{{ Number(row.scoreAfter).toFixed(1) }}</template>
        </el-table-column>
        <el-table-column prop="note" label="说明" min-width="200" show-overflow-tooltip />
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
      <EmptyState v-else description="该用户还没有履约分变动记录。" />
    </section>
    <section v-else class="card">
      <EmptyState description="输入用户 ID 后查看信用明细。" />
    </section>

    <el-dialog v-model="grantVisible" title="授予培训/志愿加分" width="460px">
      <p class="hint">+2 分，每人每月上限 +6 分。平台内没有任何培训载体，因此由管理员人工授予；此操作不涉及任何金额。</p>
      <el-input v-model="grant.note" type="textarea" :rows="3" maxlength="200" show-word-limit
                placeholder="写明事由，例如完成志愿答疑 1 次" />
      <template #footer>
        <el-button @click="grantVisible = false">取消</el-button>
        <el-button type="primary" :loading="busy" @click="submitGrant">确认授予</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.card { background: #fff; border: 1px solid var(--el-border-color-light); border-radius: 8px; padding: 16px; margin-bottom: 16px; }
.card h3 { margin: 0 0 12px; font-size: 15px; }
.toolbar { display: flex; gap: 10px; flex-wrap: wrap; }
.hint { color: var(--el-text-color-secondary); font-size: 12px; margin: 10px 0 0; }
.up { color: #2f7d32; }
.down { color: #c45656; }
.flat { color: var(--el-text-color-secondary); }
</style>
