<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorState from '@/components/ErrorState.vue'
import { fetchRuleHistory, fetchRules, updateRule } from '@/api/rules'
import { useAuthStore } from '@/stores/auth'
import type { Liability, RuleCatalog, RuleCatalogHistory } from '@/types/dispute'
import { DAMAGE_TEXT, LIABILITY_TEXT, REASON_TEXT, impactText, subReasonText } from '@/constants/dispute'
import { formatDateTime } from '@/utils/datetime'
import { errorMessage, toAppError, type AppError } from '@/utils/errors'

const rows = ref<RuleCatalog[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref<AppError | null>(null)
const auth = useAuthStore()
const canEdit = computed(() => auth.isAdmin)

const editing = ref<RuleCatalog | null>(null)
const dialogVisible = ref(false)
const history = ref<RuleCatalogHistory[]>([])
const historyVisible = ref(false)
const historyTitle = ref('')

const editForm = ref({
  defaultRatio: 0,
  defaultLiability: 'SELLER' as Liability,
  enabled: true,
  note: '',
})

const ratioPercent = computed(() => `${(Number(editForm.value.defaultRatio) * 100).toFixed(0)}%`)
const LIABILITY_OPTIONS = (Object.keys(LIABILITY_TEXT) as Liability[]).map((item) => ({
  value: item,
  label: LIABILITY_TEXT[item],
}))

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    rows.value = await fetchRules()
  } catch (failure) {
    error.value = toAppError(failure)
  } finally {
    loading.value = false
  }
}

function openEdit(row: RuleCatalog): void {
  editing.value = row
  editForm.value = {
    defaultRatio: Number(row.defaultRatio),
    defaultLiability: row.defaultLiability,
    enabled: row.enabled,
    note: '',
  }
  dialogVisible.value = true
}

async function submitEdit(): Promise<void> {
  if (!editing.value) return
  if (editForm.value.note.trim().length < 4) {
    ElMessage.warning('必须写清调整理由（至少 4 个字），否则事后无法判断是纠错还是顺手改的')
    return
  }
  const changed =
    Number(editForm.value.defaultRatio) !== Number(editing.value.defaultRatio) ||
    editForm.value.defaultLiability !== editing.value.defaultLiability ||
    editForm.value.enabled !== editing.value.enabled
  if (!changed) {
    ElMessage.warning('比例、责任归属、启用状态都没有变化，不需要新版本')
    return
  }
  busy.value = true
  try {
    await updateRule(editing.value.ruleCode, {
      defaultRatio: Number(editForm.value.defaultRatio),
      defaultLiability: editForm.value.defaultLiability,
      enabled: editForm.value.enabled,
      note: editForm.value.note.trim(),
    })
    ElMessage.success('规则已更新，并留下版本快照')
    dialogVisible.value = false
    await load()
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  } finally {
    busy.value = false
  }
}

async function openHistory(row: RuleCatalog): Promise<void> {
  historyTitle.value = `${row.ruleCode} 的版本记录`
  historyVisible.value = true
  history.value = []
  try {
    history.value = await fetchRuleHistory(row.ruleCode)
  } catch (failure) {
    ElMessage.error(errorMessage(failure))
  }
}

onMounted(load)
</script>

<template>
  <div class="rule-list">
    <PageHeader
      title="判责规则库"
      description="判责按「争议事由 × 具体情形 × 影响范围 × 违约方」查规则。改比例必须写理由，每次改动都会留下版本快照。"
    >
      <template #actions>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <el-alert
      class="rule-list__alert"
      type="info"
      :closable="false"
      show-icon
      title="规则身份不可改"
      description="ruleCode / 事由 / 具体情形 / 影响范围 / 违约方 是这条规则的身份。改身份等于换了一条规则，历史裁决的引用会瞬间指向别处——要换口径就调比例，要换身份就新增一条。损害程度已退出身份维度，只表示平台认定的严重度（用于信用扣分）。"
    />

    <ErrorState v-if="error" :error="error" @retry="load" />

    <el-table v-else v-loading="loading" :data="rows" border stripe>
      <el-table-column prop="ruleCode" label="规则" width="180" fixed />
      <el-table-column label="争议事由" width="130">
        <template #default="{ row }">{{ REASON_TEXT[row.reasonCode] ?? row.reasonCode }}</template>
      </el-table-column>
      <el-table-column label="具体情形" width="150">
        <template #default="{ row }">
          <span :class="{ 'rule-list__any': row.subReasonCode === 'ANY' }">
            {{ row.subReasonCode === 'ANY' ? '不区分（事由级）' : subReasonText(row.subReasonCode) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="影响范围" width="130">
        <template #default="{ row }">
          <span :class="{ 'rule-list__any': row.impactScope === 'ANY' }">
            {{ row.impactScope === 'ANY' ? '不区分' : impactText(row.impactScope) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="严重度" width="100">
        <template #default="{ row }">{{ DAMAGE_TEXT[row.damageLevel as keyof typeof DAMAGE_TEXT] }}</template>
      </el-table-column>
      <el-table-column prop="partyRole" label="违约方" width="100" />
      <el-table-column label="责任归属" width="120">
        <template #default="{ row }">{{ LIABILITY_TEXT[row.defaultLiability as keyof typeof LIABILITY_TEXT] }}</template>
      </el-table-column>
      <el-table-column label="退款比例" width="110" align="right">
        <template #default="{ row }">{{ (Number(row.defaultRatio) * 100).toFixed(0) }}%</template>
      </el-table-column>
      <el-table-column label="版本" width="80" align="center">
        <template #default="{ row }">v{{ row.version }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'info'" effect="light">
            {{ row.enabled ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="判责要素" min-width="240">
        <template #default="{ row }">
          <span class="rule-list__factors">{{ row.factors }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="140" fixed="right">
        <template #default="{ row }">
          <el-button v-if="canEdit" type="primary" link @click="openEdit(row as RuleCatalog)">调整</el-button>
          <el-button link @click="openHistory(row as RuleCatalog)">版本</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState text="规则库为空" hint="首次启动会自动补齐 17 条种子规则" />
      </template>
    </el-table>

    <el-dialog v-model="dialogVisible" title="调整规则" width="520px">
      <template v-if="editing">
        <el-descriptions :column="1" border size="small" class="rule-list__desc">
          <el-descriptions-item label="规则">{{ editing.ruleCode }}（v{{ editing.version }}）</el-descriptions-item>
          <el-descriptions-item label="组合">
            {{ REASON_TEXT[editing.reasonCode] ?? editing.reasonCode }} ·
            {{ DAMAGE_TEXT[editing.damageLevel] }} · {{ editing.partyRole }}
          </el-descriptions-item>
        </el-descriptions>

        <el-form label-width="110px" class="rule-list__form">
          <el-form-item label="退款比例">
            <el-input-number v-model="editForm.defaultRatio" :min="0" :max="1" :step="0.05" :precision="2" />
            <span class="rule-list__hint">约 {{ ratioPercent }}，即退给买家的比例</span>
          </el-form-item>
          <el-form-item label="责任归属">
            <el-select v-model="editForm.defaultLiability" style="width: 180px">
              <el-option v-for="item in LIABILITY_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="是否启用">
            <el-switch v-model="editForm.enabled" />
            <span class="rule-list__hint">停用后不能再作为裁决依据，但历史裁决仍可追溯</span>
          </el-form-item>
          <el-form-item label="调整理由">
            <el-input
              v-model="editForm.note"
              type="textarea"
              :rows="3"
              maxlength="300"
              show-word-limit
              placeholder="例如：校内跑腿迟到 1-6 小时的实际影响偏小，从 30% 调到 20%"
            />
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="busy" @click="submitEdit">保存并升版本</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="historyVisible" :title="historyTitle" size="520px">
      <EmptyState v-if="!history.length" text="还没有版本记录" hint="每次调整都会在这里留一条快照" />
      <el-table v-else :data="history" border size="small">
        <el-table-column label="版本" width="70">
          <template #default="{ row }">v{{ row.version }}</template>
        </el-table-column>
        <el-table-column label="比例" width="120">
          <template #default="{ row }">
            {{ row.oldRatio === null ? '—' : (Number(row.oldRatio) * 100).toFixed(0) + '%' }}
            →
            {{ row.newRatio === null ? '—' : (Number(row.newRatio) * 100).toFixed(0) + '%' }}
          </template>
        </el-table-column>
        <el-table-column label="理由" min-width="200">
          <template #default="{ row }">
            <p class="rule-list__factors">{{ row.note }}</p>
            <p class="rule-list__hint">{{ formatDateTime(row.createdAt) }}</p>
          </template>
        </el-table-column>
      </el-table>
    </el-drawer>
  </div>
</template>

<style scoped>
.rule-list__alert {
  margin-bottom: 16px;
}
.rule-list__factors {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
/* 「ANY」是规则声明的「这一维不设限」，不是某个具体情形，弱化显示以免被当成事实 */
.rule-list__any {
  color: var(--el-text-color-secondary);
  font-style: italic;
}
.rule-list__hint {
  margin-left: 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.rule-list__desc {
  margin-bottom: 16px;
}
.rule-list__form {
  margin-top: 8px;
}
</style>
