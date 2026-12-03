<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh, Search } from '@element-plus/icons-vue'
import PageHeader from '@/components/PageHeader.vue'
import FilterBar from '@/components/FilterBar.vue'
import QueryTable from '@/components/QueryTable.vue'
import Pager from '@/components/Pager.vue'
import StatusTag from '@/components/StatusTag.vue'
import TimeText from '@/components/TimeText.vue'
import {
  approveProvider,
  fetchProviders,
  reinstateProvider,
  rejectProvider,
  suspendProvider,
} from '@/api/providers'
import { usePagedQuery } from '@/composables/usePagedQuery'
import { useRouteFilters } from '@/composables/useRouteFilters'
import { useConfirm } from '@/composables/useConfirm'
import { serviceProviderStatusSelect } from '@/constants/options'
import type { ProviderAdminRow } from '@/types/providers'
import type { ProviderFilters } from '@/types/query'
import { toAppError } from '@/utils/errors'

const { confirm } = useConfirm()

/**
 * 默认看全部而不是只看待审：
 * 「待审」在排序上已经置顶，再默认过滤一次，管理员就看不到自己昨天驳回了谁。
 */
const DEFAULT_FILTERS: ProviderFilters = { keyword: '', status: '' }

const { filters, page, hydrate, apply, goPage, reset } = useRouteFilters<ProviderFilters>(DEFAULT_FILTERS)

/** 待审总数由后端给出（不是本页统计）：它要能回答「还有多少人没处理」 */
const pendingCount = ref(0)

const { items, loading, error, hasNext, canNext, totalPages, load } =
  usePagedQuery<ProviderAdminRow, ProviderFilters>(
    async (params, signal) => {
      const result = await fetchProviders(params, signal)
      pendingCount.value = result.pendingCount
      return result
    },
    () => ({ ...filters }),
  )

const isFiltered = computed(() => filters.keyword !== '' || filters.status !== '')

const pendingInPage = computed(() => items.value.filter((row) => row.status === 'PENDING').length)

async function submit(): Promise<void> {
  await apply()
  await load(0)
}

async function changePage(target: number): Promise<void> {
  await goPage(target)
  await load(target)
}

async function clearAll(): Promise<void> {
  await reset()
  await load(0)
}

/* ───────────────────────────── 行展示 ───────────────────────────── */

function asRow(value: unknown): ProviderAdminRow {
  return value as ProviderAdminRow
}

function displayName(value: unknown): string {
  const row = value as Partial<ProviderAdminRow> | null
  return row?.nickname?.trim() || row?.username || `用户 #${row?.userId ?? '—'}`
}

function initial(value: unknown): string {
  const row = value as Partial<ProviderAdminRow> | null
  const first = Array.from(displayName(row))[0]
  return first ? first.toUpperCase() : '#'
}

/** 分数统一两位小数：4.5 与 4.50 在审核台账里不该出现两种写法 */
function score(value: unknown): string {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric.toFixed(2) : '—'
}

/** 履约分只保留一位：它是 0.5 步进的，两位小数会显得平台在精确计量 */
function points(value: unknown): string {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric.toFixed(1) : '—'
}

/** 快照与当前值不一致时标出来：审核员判断的是申请那天，但要看得见变化 */
function drifted(value: unknown): boolean {
  const row = value as Partial<ProviderAdminRow> | null
  if (!row) return false
  return Number(row.snapshotFulfilPoints) !== Number(row.fulfilPoints)
    || Number(row.snapshotCreditScore) !== Number(row.creditScore)
}

function rowClass(payload: { row?: unknown }): string {
  const row = payload?.row as ProviderAdminRow | undefined
  if (row?.status === 'PENDING') return 'is-pending-row'
  if (row?.status === 'SUSPENDED') return 'is-muted-row'
  return ''
}

/* ───────────────────────────── 四个动作 ───────────────────────────── */

const acting = ref<number | null>(null)

const APPROVE_IMPACT =
  '通过后该同学可以立刻发布技能服务并设置档期。服务帖仍受履约分决定的发布额度限制，买家支付的钱照常进入平台托管。'

const REJECT_IMPACT =
  '驳回后该同学不能发布服务。审核意见会原样展示给他，他整改后可以重新提交申请；重新提交会清空上一轮的审核记录。'

const SUSPEND_IMPACT =
  '暂停后该同学名下所有在架服务会立即下架，未售出的档期一并关闭，不能发布新服务、不能接受新预约。已成交订单不受影响，按原状态继续走完。恢复资格不会自动重新上架，需要他自己重新发布。'

const REINSTATE_IMPACT =
  '恢复后该同学重新获得发布与接单资格。此前被下架的服务不会自动恢复，需要他重新上架并补档期。'

function rowsOf(row: ProviderAdminRow) {
  return [
    { label: '店铺', value: row.shopName },
    { label: '服务者', value: `${displayName(row)}（#${row.userId}）` },
    { label: '申请时信用', value: `${score(row.snapshotCreditScore)} 分口碑 / ${points(row.snapshotFulfilPoints)} 分履约` },
    { label: '当前信用', value: `${score(row.creditScore)} 分口碑 / ${points(row.fulfilPoints)} 分履约` },
  ]
}

async function run(row: ProviderAdminRow, action: () => Promise<unknown>, success: string): Promise<void> {
  acting.value = row.id
  try {
    await action()
    ElMessage.success(success)
    // 筛选了状态时，动作会让这一行消失 —— 说一句，免得管理员以为操作失败
    const dropped = filters.status !== '' && filters.status !== row.status
    if (dropped) ElMessage.info(`#${row.id} 已移出「${filters.status}」筛选结果`)
    await load()
  } catch (cause) {
    ElMessage.error(toAppError(cause).message)
  } finally {
    acting.value = null
  }
}

async function approve(value: unknown): Promise<void> {
  const row = asRow(value)
  const ok = await confirm({
    title: `通过「${row.shopName}」的服务者申请？`,
    rows: rowsOf(row),
    impact: APPROVE_IMPACT,
    confirmText: '通过',
  })
  if (!ok) return
  await run(row, () => approveProvider(row.id, '材料齐全'), `已通过 #${row.id} 的服务者申请`)
}

async function reject(value: unknown): Promise<void> {
  const row = asRow(value)
  let reason: string
  try {
    const input = await ElMessageBox.prompt(
      `${REJECT_IMPACT}\n\n写清需要整改什么，比只写「不符合要求」有用得多。`,
      `驳回「${row.shopName}」`,
      {
        confirmButtonText: '确认驳回',
        cancelButtonText: '返回',
        inputType: 'textarea',
        inputPlaceholder: '例如：店铺简介与实际服务不符，请写清交付内容',
        inputValidator: (value: string) => (value && value.trim().length >= 2 ? true : '驳回必须填写意见（至少 2 个字）'),
        customClass: 'admin-confirm-box',
      },
    )
    reason = input.value.trim()
  } catch {
    return
  }
  await run(row, () => rejectProvider(row.id, reason), `已驳回 #${row.id}，意见已通知该同学`)
}

async function suspend(value: unknown): Promise<void> {
  const row = asRow(value)
  let reason: string
  try {
    const input = await ElMessageBox.prompt(
      `${SUSPEND_IMPACT}\n\n请写清原因：它既会展示给该同学，也会写进审计日志。`,
      `暂停「${row.shopName}」的服务者资格？`,
      {
        confirmButtonText: '确认暂停',
        cancelButtonText: '返回',
        inputType: 'textarea',
        inputPlaceholder: '例如：多次交付与约定不符，管理员复核后暂停',
        inputValidator: (value: string) => (value && value.trim().length >= 2 ? true : '暂停必须填写原因（至少 2 个字）'),
        customClass: 'admin-confirm-box',
      },
    )
    reason = input.value.trim()
  } catch {
    return
  }
  await run(row, () => suspendProvider(row.id, reason), `已暂停 #${row.id}，在架服务已下架`)
}

async function reinstate(value: unknown): Promise<void> {
  const row = asRow(value)
  const ok = await confirm({
    title: `恢复「${row.shopName}」的服务者资格？`,
    rows: rowsOf(row),
    impact: REINSTATE_IMPACT,
    confirmText: '恢复',
  })
  if (!ok) return
  await run(row, () => reinstateProvider(row.id, '整改完成'), `已恢复 #${row.id} 的服务者资格`)
}

onMounted(async () => {
  hydrate()
  await load(page.value)
})
</script>

<template>
  <div>
    <PageHeader
      title="服务者审核"
      description="技能服务只对认证的校内服务者开放。信用门槛已自动初筛，这里处理需要人判断的部分：通过、驳回、暂停与恢复。每次动作都会写入审计日志。"
    >
      <template #actions>
        <el-button :icon="Refresh" :loading="loading" @click="load()">刷新</el-button>
      </template>
    </PageHeader>

    <FilterBar :loading="loading" @submit="submit" @reset="clearAll">
      <div class="filter-field">
        <label for="p-keyword">关键词</label>
        <el-input
          id="p-keyword"
          v-model="filters.keyword"
          placeholder="店铺名 / 昵称 / 用户名"
          :prefix-icon="Search"
          clearable
        />
      </div>

      <div class="filter-field">
        <label for="p-status">审核状态</label>
        <el-select id="p-status" v-model="filters.status" placeholder="全部状态">
          <el-option label="全部状态" value="" />
          <el-option
            v-for="option in serviceProviderStatusSelect"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
      </div>
    </FilterBar>

    <div v-if="items.length" class="provider-stats">
      <div class="provider-stat">
        <span class="provider-stat__label">待处理</span>
        <span class="provider-stat__value" :class="{ 'is-warning': pendingCount > 0 }">{{ pendingCount }}</span>
      </div>
      <div class="provider-stat">
        <span class="provider-stat__label">本页记录</span>
        <span class="provider-stat__value">{{ items.length }}</span>
      </div>
      <div class="provider-stat">
        <span class="provider-stat__label">其中待审</span>
        <span class="provider-stat__value">{{ pendingInPage }}</span>
      </div>
      <p class="provider-stats__note">
        队列默认把待审顶在最前；同状态内按提交时间倒序。信用快照是申请那一刻的值，当前值用于判断他现在有没有出问题。
      </p>
    </div>

    <QueryTable
      :loading="loading"
      :error="error"
      :empty="items.length === 0"
      :empty-text="page > 0 ? '这一页没有记录了' : isFiltered ? '没有符合条件的申请' : '还没有人提交服务者申请'"
      :empty-hint="
        page > 0
          ? '筛选条件变化后页码可能已经翻过头，回到第一页看看。'
          : isFiltered
            ? '关键词只匹配店铺名、昵称与用户名，不含申请说明。'
            : '学生端在「服务者中心」提交申请后会出现在这里；不满足信用门槛的申请在提交时就被挡下了。'
      "
      @retry="load()"
    >
      <el-table :data="items" row-key="id" class="data-table provider-table" :row-class-name="rowClass">
        <el-table-column label="编号" width="72">
          <template #default="{ row }"><span class="mono">#{{ row.id }}</span></template>
        </el-table-column>

        <el-table-column label="店铺 / 服务者" min-width="220">
          <template #default="{ row }">
            <div class="provider-cell">
              <span class="provider-cell__avatar">{{ initial(row) }}</span>
              <div class="provider-cell__info">
                <span class="provider-cell__name">{{ row.shopName }}</span>
                <span class="provider-cell__who">{{ displayName(row) }} · @{{ row.username || '—' }}</span>
                <!-- 在架服务并进身份列：它是个位数量级的小数字，
                     单开一列会把「操作」挤出屏幕，而这页最需要的恰恰是操作 -->
                <span class="provider-cell__services" :class="{ 'is-muted': row.openServiceCount === 0 }">
                  在架服务 {{ row.openServiceCount }}
                </span>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="状态" width="96">
          <template #default="{ row }"><StatusTag kind="serviceProviderStatus" :value="row.status" /></template>
        </el-table-column>

        <el-table-column label="信用（申请时 → 当前）" width="168">
          <template #default="{ row }">
            <div class="provider-credit" :class="{ 'is-drifted': drifted(row) }">
              <span class="provider-credit__line">
                口碑 {{ score(row.snapshotCreditScore) }} → <b>{{ score(row.creditScore) }}</b>
              </span>
              <span class="provider-credit__line">
                履约 {{ points(row.snapshotFulfilPoints) }} → <b>{{ points(row.fulfilPoints) }}</b>
              </span>
              <span class="provider-credit__exp">
                {{ row.snapshotReviewCount }} 条评价 / {{ row.snapshotOrdersCompleted }} 单
              </span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="提交时间" width="132">
          <template #default="{ row }"><TimeText :value="row.appliedAt" /></template>
        </el-table-column>

        <el-table-column label="审核意见" min-width="160">
          <template #default="{ row }">
            <span v-if="row.reviewComment" class="provider-comment">{{ row.reviewComment }}</span>
            <span v-else class="is-muted">—</span>
            <span v-if="row.reviewedAt" class="provider-reviewed">审核于 <TimeText :value="row.reviewedAt" /></span>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="132" align="right" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 'PENDING'">
              <el-button link type="primary" :loading="acting === row.id" @click.stop="approve(row)">通过</el-button>
              <el-button link type="danger" :loading="acting === row.id" @click.stop="reject(row)">驳回</el-button>
            </template>
            <template v-else-if="row.status === 'APPROVED'">
              <el-button link type="danger" :loading="acting === row.id" @click.stop="suspend(row)">暂停</el-button>
            </template>
            <template v-else-if="row.status === 'SUSPENDED'">
              <el-button link type="primary" :loading="acting === row.id" @click.stop="reinstate(row)">恢复</el-button>
            </template>
            <template v-else>
              <el-button link type="primary" :loading="acting === row.id" @click.stop="approve(row)">复核通过</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>

      <template #empty-action>
        <el-button v-if="page > 0" @click="changePage(0)">回到第一页</el-button>
        <el-button v-else-if="isFiltered" @click="clearAll">重置筛选</el-button>
      </template>

      <template #pager>
        <Pager
          :page="page"
          :has-next="hasNext && canNext"
          :total-pages="totalPages"
          :loading="loading"
          @change="changePage"
        />
      </template>
    </QueryTable>
  </div>
</template>
