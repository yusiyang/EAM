<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowRight, Pencil, RefreshCw } from 'lucide-vue-next'
import { getList, errorText, type Draft } from './api'
import ModelEditDrawer from './ModelEditDrawer.vue'
import { draftStatus, manualTypeLabel, variantOfAsset, type ManualModel } from './manualEdit'
import { myDrafts, submitDraftForRelease } from './manualModeling'

const props = defineProps<{
  modelValue: boolean
  title?: string
  types: string[]
  editor: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  changed: []
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

interface Row {
  draft: Draft
  model: ManualModel
  label: string
  status: { label: string; tone: string }
  changeId: string
  changeStatus: string
  changeReason: string
}

const rows = ref<Row[]>([])
const changes = ref<Record<string, unknown>[]>([])
const loading = ref(false)
const error = ref('')
const editOpen = ref(false)
const editDraft = ref<Draft | null>(null)
const editModel = ref<ManualModel>('CAPABILITY')
const editVariant = ref<'VALUE_STREAM' | 'ACTIVITY' | 'TASK' | undefined>(undefined)
const resubmitting = ref('')

function modelOf(draft: Draft): ManualModel {
  switch (draft.type) {
    case 'CAPABILITY':
      return 'CAPABILITY'
    case 'PROCESS':
      return 'PROCESS'
    case 'DOMAIN':
      return 'DOMAIN'
    case 'BUSINESS_ROLE':
      return 'BUSINESS_ROLE'
    case 'BUSINESS_OBJECT':
      return 'BUSINESS_OBJECT'
    case 'ENTITY':
      return 'ENTITY'
    case 'PRODUCT':
      return 'PRODUCT'
    case 'MARKET':
      return 'MARKET'
    default:
      return 'CAPABILITY'
  }
}

function labelOf(draft: Draft): string {
  const model = modelOf(draft)
  if (model === 'PROCESS') return manualTypeLabel(model, variantOfAsset(draft))
  return manualTypeLabel(model)
}

function changeIdOf(draft: Draft): string {
  const change = changes.value.find((row) => String(row.draftId) === String(draft.id))
  return change ? String(change.id) : ''
}

function changeOf(draft: Draft): Record<string, unknown> | undefined {
  return changes.value.find((row) => String(row.draftId) === String(draft.id))
}

function statusOf(draft: Draft): { label: string; tone: string } {
  const change = changeOf(draft)
  const changeStatus = String(change?.status || '')
  if (changeStatus === 'RESUBMISSION_REQUIRED') return { label: '需重新提交', tone: 'failed' }
  if (changeStatus === 'RETURNED') return { label: '已退回', tone: 'failed' }
  if (changeStatus === 'RELEASE_FAILED') return { label: '发布失败', tone: 'failed' }
  return draftStatus(draft)
}

async function load() {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    const [drafts, changeRows] = await Promise.all([
      myDrafts(),
      getList<Record<string, unknown>>('/governance/changes').catch(() => []),
    ])
    changes.value = changeRows
    const wanted = new Set(props.types)
    rows.value = drafts
      .filter((draft) => wanted.has(draft.type) && draft.status !== 'RELEASED')
      .map((draft) => ({
        draft,
        model: modelOf(draft),
        label: labelOf(draft),
        status: statusOf(draft),
        changeId: '',
        changeStatus: String(changeOf(draft)?.status || ''),
        changeReason: String(changeOf(draft)?.reason || ''),
      }))
      .map((row) => ({ ...row, changeId: changeIdOf(row.draft) }))
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    loading.value = false
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) void load()
  },
  { immediate: true },
)

function edit(row: Row) {
  if (!props.editor) return
  editDraft.value = row.draft
  editModel.value = row.model
  editVariant.value = row.model === 'PROCESS' ? variantOfAsset(row.draft) : undefined
  editOpen.value = true
}

async function afterChanged() {
  emit('changed')
  await load()
}

async function resubmitRow(row: Row) {
  if (resubmitting.value || !props.editor) return
  resubmitting.value = String(row.draft.id)
  error.value = ''
  try {
    await submitDraftForRelease(row.draft, row.changeReason.trim() || `手动建模发布重提：${row.draft.name}`)
    await load()
    emit('changed')
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    resubmitting.value = ''
  }
}
</script>

<template>
  <el-drawer v-model="visible" :title="title || '备用与待发布'" size="min(680px, 94vw)" class="manual-standby-drawer">
    <div class="ms-body">
      <div class="ms-head">
        <p>这里列出当前账号尚未发布或正在评审的记录。新建记录保存后默认为“备用”，不会进入当前生效基线；配置完整并通过发布校验后，提交评审并由评审人确认正式发布。</p>
        <button type="button" class="button" :disabled="loading" @click="load">
          <RefreshCw :size="14" aria-hidden="true" />刷新
        </button>
      </div>
      <p v-if="error" class="ms-error" role="alert">{{ error }}</p>
      <p v-if="loading && !rows.length" class="ms-empty" role="status">正在读取备用记录…</p>
      <p v-else-if="!rows.length && !error" class="ms-empty">当前没有备用或待发布记录。</p>
      <div v-else class="ms-list">
        <article v-for="row in rows" :key="row.draft.id" class="ms-row">
          <div class="ms-main">
            <div class="ms-title-line">
              <span class="ms-type">{{ row.label }}</span>
              <span class="ms-status" :class="`is-${row.status.tone}`">{{ row.status.label }}</span>
            </div>
            <h3>{{ row.draft.name }}</h3>
            <p>{{ row.draft.code }} · 修订 {{ row.draft.revision }}<template v-if="row.draft.updatedAt"> · 更新于 {{ String(row.draft.updatedAt).replace('T', ' ').slice(0, 19) }}</template></p>
          </div>
          <div class="ms-actions">
            <RouterLink v-if="row.changeId" class="link" :to="{ path: '/governance', query: { change: row.changeId } }">
              查看评审<ArrowRight :size="12" aria-hidden="true" />
            </RouterLink>
            <button
              v-if="row.changeStatus === 'RELEASE_FAILED' && editor"
              type="button"
              class="button"
              :disabled="!!resubmitting"
              @click="resubmitRow(row)"
            >
              {{ resubmitting === String(row.draft.id) ? '处理中…' : '重试发布' }}
            </button>
            <button
              v-if="row.changeStatus === 'RESUBMISSION_REQUIRED' && editor"
              type="button"
              class="button"
              :disabled="!!resubmitting"
              @click="resubmitRow(row)"
            >
              {{ resubmitting === String(row.draft.id) ? '处理中…' : '更新基线并重新提交' }}
            </button>
            <button v-if="row.draft.status === 'DRAFT' && editor" type="button" class="button" @click="edit(row)">
              <Pencil :size="13" aria-hidden="true" />继续编辑
            </button>
            <span v-else-if="!editor" class="ms-readonly">当前角色只读</span>
          </div>
        </article>
      </div>
    </div>
    <ModelEditDrawer
      v-model="editOpen"
      :model="editModel"
      :draft="editDraft"
      :variant="editVariant"
      @saved="afterChanged"
      @published="afterChanged"
    />
  </el-drawer>
</template>

<style scoped>
.ms-body { display: grid; gap: 12px; padding-bottom: 14px; }
.ms-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }
.ms-head p { margin: 0; color: #6e8298; font-size: 11.5px; line-height: 1.65; }
.ms-head .button { flex: none; }
.ms-error { margin: 0; padding: 9px 11px; border: 1px solid #f0c7c3; border-radius: 9px; background: #fff5f4; color: #9b2c25; font-size: 12px; }
.ms-empty { margin: 0; padding: 26px 12px; border: 1px dashed #dfe7ef; border-radius: 11px; color: #8d9cac; font-size: 12px; text-align: center; }
.ms-list { display: grid; gap: 8px; }
.ms-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 11px 13px; border: 1px solid #e4ebf2; border-radius: 11px; background: #fff; }
.ms-main { display: grid; gap: 3px; min-width: 0; }
.ms-title-line { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.ms-type { color: #7b8c9e; font-size: 10.8px; }
.ms-status { padding: 1px 7px; border-radius: 999px; font-size: 10.5px; font-weight: 600; }
.ms-status.is-standby { background: #fdf3e3; color: #94621a; }
.ms-status.is-editing { background: #eef4fb; color: #37638e; }
.ms-status.is-review { background: #f1ebfb; color: #65439c; }
.ms-status.is-released { background: #eaf6ef; color: #2c6f47; }
.ms-status.is-failed { background: #fdecec; color: #a22424; }
.ms-main h3 { margin: 0; color: #263c52; font-size: 13px; line-height: 1.45; overflow-wrap: anywhere; }
.ms-main p { margin: 0; color: #8595a7; font-size: 10.8px; line-height: 1.5; }
.ms-actions { display: flex; align-items: center; gap: 8px; flex: none; }
.ms-actions .link { display: inline-flex; align-items: center; gap: 3px; font-size: 11.5px; }
.ms-readonly { color: #90a0b0; font-size: 11.5px; }
@media (max-width: 620px) {
  .ms-row { flex-direction: column; align-items: stretch; }
  .ms-actions { justify-content: flex-end; }
}
</style>
