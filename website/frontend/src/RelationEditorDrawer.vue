<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { api, errorText, isData, segment, type Asset, type Data } from './api'
import {
  changeRelation,
  defaultRelationKey,
  loadRelationTypes,
  searchRelationCandidates,
  type RelationCandidate,
  type RelationChangeResult,
  type RelationRecord,
  type RelationTypeDefinition,
} from './relationFoundation'
import { label } from './ui'

const props = withDefaults(defineProps<{
  modelValue: boolean
  assetId: string
  assetName?: string
  relation?: RelationRecord | null
}>(), {
  assetName: '',
  relation: null,
})

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  changed: [result: RelationChangeResult]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

const catalog = ref<RelationTypeDefinition[]>([])
const currentAsset = ref<Asset | null>(null)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref<RelationChangeResult | null>(null)

const direction = ref<'OUT' | 'IN'>('OUT')
const relationType = ref('')
const counterpart = ref<RelationCandidate | null>(null)
const counterpartKeyword = ref('')
const candidates = ref<RelationCandidate[]>([])
const searchLoading = ref(false)
const relationName = ref('')
const relationId = ref('')
const relationKey = ref('')
const description = ref('')
const constraint = ref('')
const businessRule = ref('')
const evidence = ref('')
const strength = ref(3)
let searchTimer: number | undefined
let searchSequence = 0

const editing = computed(() => !!props.relation)
const title = computed(() => editing.value ? '编辑关系' : '新增关系')
const relationTypeLabel = computed(() => catalog.value.find((item) => item.code === relationType.value)?.name || relationType.value || '未选择')
const directionLabel = computed(() => direction.value === 'OUT' ? '当前资产 → 对方资产' : '对方资产 → 当前资产')
const knownSourceType = computed(() => props.relation?.sourceType
  || (direction.value === 'OUT' ? currentAsset.value?.type || '' : ''))
const knownTargetType = computed(() => props.relation?.targetType
  || (direction.value === 'IN' ? currentAsset.value?.type || '' : ''))
const sourceName = computed(() => props.relation?.sourceName
  || (direction.value === 'OUT' ? currentAsset.value?.name || props.assetName : counterpart.value?.name || '待选择'))
const targetName = computed(() => props.relation?.targetName
  || (direction.value === 'OUT' ? counterpart.value?.name || '待选择' : currentAsset.value?.name || props.assetName))
const typeOptions = computed(() => catalog.value.filter((type) => type.active
  && (!knownSourceType.value || !type.sourceTypes.length || type.sourceTypes.includes(knownSourceType.value))
  && (!knownTargetType.value || !type.targetTypes.length || type.targetTypes.includes(knownTargetType.value))))
const candidateSide = computed<'SOURCE' | 'TARGET'>(() => direction.value === 'OUT' ? 'TARGET' : 'SOURCE')

function baseMetadata(): Data {
  return isData(props.relation?.metadata) ? { ...props.relation.metadata } : {}
}

function clearSearch() {
  window.clearTimeout(searchTimer)
  searchSequence += 1
  candidates.value = []
  searchLoading.value = false
}

async function loadCandidates() {
  if (!props.modelValue || editing.value || !relationType.value) {
    clearSearch()
    return
  }
  const sequence = ++searchSequence
  searchLoading.value = true
  error.value = ''
  try {
    const rows = await searchRelationCandidates({
      assetId: props.assetId,
      type: relationType.value,
      side: candidateSide.value,
      keyword: counterpartKeyword.value.trim(),
      limit: 40,
    })
    if (sequence === searchSequence) candidates.value = rows
  } catch (failure) {
    if (sequence === searchSequence) {
      candidates.value = []
      error.value = errorText(failure)
    }
  } finally {
    if (sequence === searchSequence) searchLoading.value = false
  }
}

function scheduleSearch() {
  window.clearTimeout(searchTimer)
  searchTimer = window.setTimeout(() => { void loadCandidates() }, 260)
}

function onTypeChange() {
  counterpart.value = null
  if (!editing.value) {
    relationKey.value = relationType.value ? defaultRelationKey(relationType.value) : ''
    void loadCandidates()
  }
}

function setDirection(next: 'OUT' | 'IN') {
  if (direction.value === next) return
  direction.value = next
  counterpart.value = null
  counterpartKeyword.value = ''
  void loadCandidates()
}

function chooseCandidate(candidate: RelationCandidate) {
  counterpart.value = candidate
  candidates.value = []
  error.value = ''
}

async function prepare() {
  loading.value = true
  busy.value = false
  error.value = ''
  success.value = null
  candidates.value = []
  counterpart.value = null
  counterpartKeyword.value = ''
  clearSearch()
  try {
    const [types, asset] = await Promise.all([
      loadRelationTypes(),
      props.relation ? Promise.resolve(null) : api<Asset>(`/modeling/assets/${segment(props.assetId)}`, { timeout: 60000 }),
    ])
    catalog.value = types
    currentAsset.value = asset
    if (props.relation) {
      relationType.value = props.relation.type
      relationKey.value = props.relation.relationKey
      relationName.value = props.relation.name || ''
      const metadata = baseMetadata()
      relationId.value = String(props.relation.sourceRelationId || metadata.relationId || '')
      description.value = String(metadata.description ?? '')
      constraint.value = String(metadata.constraint ?? '')
      businessRule.value = String(metadata.businessRule ?? '')
      evidence.value = String(metadata.evidence ?? '')
      strength.value = Number(metadata.strength ?? 3) || 3
      direction.value = props.relation.sourceId === props.assetId ? 'OUT' : 'IN'
    } else {
      direction.value = 'OUT'
      relationType.value = ''
      relationKey.value = ''
      relationName.value = ''
      relationId.value = ''
      description.value = ''
      constraint.value = ''
      businessRule.value = ''
      evidence.value = ''
      strength.value = 3
    }
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    loading.value = false
  }
}

function close() {
  emit('update:modelValue', false)
}

async function save() {
  if (busy.value || success.value) return
  if (!relationType.value) { error.value = '请选择关系类型。'; return }
  if (!editing.value && !counterpart.value) { error.value = directionalError(); return }
  busy.value = true
  error.value = ''
  try {
    const metadata = baseMetadata()
    const values: [string, string][] = [
      ['description', description.value.trim()],
      ['constraint', constraint.value.trim()],
      ['businessRule', businessRule.value.trim()],
      ['evidence', evidence.value.trim()],
    ]
    for (const [key, value] of values) {
      if (value) metadata[key] = value
      else delete metadata[key]
    }
    const valueStrength = Number(strength.value)
    if (Number.isInteger(valueStrength) && valueStrength >= 1 && valueStrength <= 5) metadata.strength = valueStrength
    else delete metadata.strength
    const metadataJson = Object.keys(metadata).length ? JSON.stringify(metadata) : null
    const key = relationKey.value.trim() || defaultRelationKey(relationType.value)
    const base = {
      type: relationType.value,
      relationKey: key,
      sourceRelationId: relationId.value.trim() || null,
      name: relationName.value.trim() || null,
      metadataJson,
    }
    let result: RelationChangeResult
    if (props.relation) {
      result = await changeRelation({
        operation: 'UPDATE',
        sourceId: props.relation.sourceId,
        targetId: props.relation.targetId,
        ...base,
        previousTargetId: props.relation.targetId,
        previousType: props.relation.type,
        previousRelationKey: props.relation.relationKey,
      })
    } else if (direction.value === 'OUT') {
      result = await changeRelation({
        operation: 'ADD',
        sourceId: props.assetId,
        targetId: counterpart.value!.id,
        ...base,
      })
    } else {
      result = await changeRelation({
        operation: 'ADD',
        sourceId: counterpart.value!.id,
        targetId: props.assetId,
        ...base,
      })
    }
    success.value = result
    emit('changed', result)
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    busy.value = false
  }
}

function directionalError() {
  return direction.value === 'OUT' ? '请选择关系的目标资产。' : '请选择关系的来源资产。'
}

watch(() => props.modelValue, (open) => {
  if (open) void prepare()
  else clearSearch()
})

watch(counterpartKeyword, () => {
  if (!props.modelValue || editing.value) return
  scheduleSearch()
})

onBeforeUnmount(clearSearch)
</script>

<template>
  <el-drawer
    v-model="visible"
    :title="title"
    size="min(640px, 95vw)"
    class="relation-editor-drawer"
    :close-on-click-modal="!busy"
    :close-on-press-escape="!busy"
  >
    <div class="re-body">
      <p v-if="loading" class="re-state" role="status">正在读取资产与关系类型…</p>
      <div v-else-if="success" class="re-success" role="status">
        <strong>{{ success.action === 'REMOVE' ? '关系变更已保存到草稿' : '关系已保存到源资产草稿' }}</strong>
        <p>源资产：{{ sourceName }} · 草稿修订 {{ success.revision }}。提交评审并发布后，关系才会进入当前基线。</p>
        <div class="re-actions">
          <RouterLink class="button primary" :to="{ path: '/modeling', query: { draft: success.draftId } }">打开草稿</RouterLink>
          <button type="button" class="button" @click="close">关闭</button>
        </div>
      </div>
      <template v-else>
        <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
        <template v-if="editing">
          <div class="re-endpoints">
            <div><span>来源资产</span><strong>{{ sourceName }}</strong><small>{{ label(props.relation?.sourceType || '') }}</small></div>
            <b aria-hidden="true">→</b>
            <div><span>目标资产</span><strong>{{ targetName }}</strong><small>{{ label(props.relation?.targetType || '') }}</small></div>
          </div>
          <p class="re-hint">关系归属于源资产草稿；修改后需要提交评审，发布后才会生效。</p>
        </template>
        <template v-else>
          <div class="re-direction" role="group" aria-label="关系方向">
            <button type="button" class="segmented-button" :aria-pressed="direction === 'OUT'" @click="setDirection('OUT')">当前资产作为来源</button>
            <button type="button" class="segmented-button" :aria-pressed="direction === 'IN'" @click="setDirection('IN')">当前资产作为目标</button>
          </div>
          <p class="re-hint">{{ directionLabel }}。关系会保存到来源资产（{{ direction === 'OUT' ? (currentAsset?.name || assetName) : (counterpart?.name || '待选择') }}）的草稿。</p>
        </template>

        <label class="re-field">
          <span>关系类型 <b>*</b></span>
          <select v-model="relationType" aria-label="关系类型" @change="onTypeChange">
            <option value="">请选择关系类型</option>
            <option v-for="type in typeOptions" :key="type.code" :value="type.code">{{ type.name }} · {{ type.code }}</option>
          </select>
          <small v-if="relationTypeLabel && relationType !== '未选择'">当前选择：{{ relationTypeLabel }}</small>
        </label>

        <section v-if="!editing" class="re-picker">
          <header>
            <strong>{{ direction === 'OUT' ? '选择目标资产' : '选择来源资产' }}</strong>
            <span v-if="counterpart" class="re-picked">{{ counterpart.name }} · {{ counterpart.code }}
              <button type="button" class="link" @click="counterpart = null; void loadCandidates()">更换</button>
            </span>
          </header>
          <template v-if="!counterpart">
            <input v-model="counterpartKeyword" type="search" :placeholder="relationType ? '搜索名称或编码' : '请先选择关系类型'" :disabled="!relationType" aria-label="搜索关系对端资产" />
            <p v-if="!relationType" class="re-hint">先确定关系类型，系统会根据允许的资产类型给出候选。</p>
            <p v-else-if="searchLoading" class="re-hint" role="status">正在搜索…</p>
            <div v-else-if="candidates.length" class="re-candidates" role="listbox" aria-label="关系对端候选">
              <button v-for="item in candidates" :key="item.id" type="button" class="re-candidate" role="option" @click="chooseCandidate(item)">
                <strong>{{ item.name }}</strong>
                <small>{{ item.code }} · {{ label(item.type) }} · {{ label(item.domain) }}</small>
              </button>
            </div>
            <p v-else class="re-hint">没有符合当前关系和资产范围的候选。</p>
          </template>
        </section>

        <div class="re-endpoints" v-if="!editing && counterpart">
          <div><span>来源资产</span><strong>{{ sourceName }}</strong></div>
          <b aria-hidden="true">→</b>
          <div><span>目标资产</span><strong>{{ targetName }}</strong></div>
        </div>

        <label class="re-field">
          <span>关系ID</span>
          <input v-model.trim="relationId" type="text" maxlength="120" placeholder="例如 R1721" />
          <small>对应关系定义清单中的关系ID，导入关系会自动带入。</small>
        </label>
        <label class="re-field">
          <span>关系名称</span>
          <input v-model.trim="relationName" type="text" maxlength="400" placeholder="例如 业务支撑、数据来源" />
        </label>
        <label class="re-field">
          <span>关系描述</span>
          <textarea v-model="description" rows="2" maxlength="1000" placeholder="说明该关系表达的业务含义或证据" />
        </label>
        <label class="re-field">
          <span>约束条件</span>
          <textarea v-model="constraint" rows="2" maxlength="1000" placeholder="记录范围、成立条件或限制" />
        </label>
        <label class="re-field">
          <span>业务规则</span>
          <textarea v-model="businessRule" rows="2" maxlength="1000" placeholder="记录该关系对业务或影响分析的规则" />
        </label>
        <label class="re-field">
          <span>关系键</span>
          <input v-model.trim="relationKey" type="text" maxlength="120" placeholder="默认使用关系类型小写代码" />
          <small>平台技术标识；同一资产、同一类型可保留多个不同关系键的关系。</small>
        </label>
        <div class="re-row">
          <label class="re-field">
            <span>强度（1–5）</span>
            <input v-model.number="strength" type="number" min="1" max="5" step="1" />
          </label>
          <label class="re-field">
            <span>证据/来源</span>
            <input v-model.trim="evidence" type="text" maxlength="1000" placeholder="文件名、制度条款或来源编号" />
          </label>
        </div>
        <div class="re-actions">
          <button type="button" class="button" :disabled="busy" @click="close">取消</button>
          <button type="button" class="button primary" :disabled="busy" @click="save">{{ busy ? '保存中…' : '保存到草稿' }}</button>
        </div>
      </template>
    </div>
  </el-drawer>
</template>

<style scoped>
.re-body { display: grid; gap: 14px; padding-bottom: 16px; }
.re-state { color: var(--muted); font-size: 12px; }
.re-hint { margin: 0; color: var(--muted); font-size: 11.5px; line-height: 1.65; }
.re-endpoints { display: grid; grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr); gap: 10px; align-items: center; padding: 11px 13px; border: 1px solid #dbe5ef; border-radius: 9px; background: #f8fbfe; }
.re-endpoints div { display: grid; gap: 2px; min-width: 0; }
.re-endpoints span { color: #8394a7; font-size: 10.5px; }
.re-endpoints strong { color: #28435c; font-size: 13px; overflow-wrap: anywhere; }
.re-endpoints small { color: #8294a7; font-size: 11px; }
.re-endpoints > b { color: var(--action); font-size: 18px; }
.re-direction { display: inline-flex; gap: 0; padding: 3px; border-radius: 8px; background: #f1f5f9; width: fit-content; }
.re-direction button { border: 0; border-radius: 6px; background: transparent; color: #61768d; padding: 6px 11px; font: inherit; font-size: 12px; cursor: pointer; }
.re-direction button[aria-pressed='true'] { background: #fff; color: var(--action); box-shadow: 0 1px 4px rgba(35, 51, 70, .1); font-weight: 600; }
.re-field { display: grid; gap: 5px; min-width: 0; }
.re-field > span { color: #445d75; font-size: 12px; font-weight: 600; }
.re-field b { color: var(--action); }
.re-field small { color: var(--muted); font-size: 11px; line-height: 1.55; }
.re-field input, .re-field select, .re-field textarea, .re-picker input { box-sizing: border-box; width: 100%; padding: 8px 10px; border: 1px solid #d5e0eb; border-radius: 7px; background: #fff; color: #263b50; font: inherit; font-size: 12px; }
.re-field textarea { resize: vertical; line-height: 1.6; }
.re-field input:focus, .re-field select:focus, .re-field textarea:focus, .re-picker input:focus { outline: 0; border-color: #7e9fbe; box-shadow: 0 0 0 2px rgba(79, 123, 181, .13); }
.re-row { display: grid; grid-template-columns: minmax(110px, .45fr) minmax(0, 1fr); gap: 10px; }
.re-picker { display: grid; gap: 8px; padding: 11px 12px; border: 1px solid #e0e8f0; border-radius: 9px; background: #fbfdff; }
.re-picker header { display: flex; justify-content: space-between; gap: 10px; align-items: center; flex-wrap: wrap; }
.re-picker header strong { color: #405b75; font-size: 12px; }
.re-picked { color: #365873; font-size: 11.5px; }
.re-picked .link { margin-left: 5px; border: 0; background: none; padding: 0; font: inherit; cursor: pointer; }
.re-candidates { display: grid; gap: 5px; max-height: 220px; overflow: auto; }
.re-candidate { display: grid; gap: 2px; width: 100%; border: 1px solid #e1e9f1; border-radius: 7px; background: #fff; padding: 8px 10px; text-align: left; cursor: pointer; }
.re-candidate:hover { border-color: #b9ccde; background: #f4f9fd; }
.re-candidate strong { color: #29435d; font-size: 12.5px; }
.re-candidate small { color: #8192a5; font-size: 11px; }
.re-success { display: grid; gap: 9px; padding: 16px; border: 1px solid #c9e2d2; border-radius: 10px; background: #f5fbf7; }
.re-success > strong { color: #286b44; font-size: 14px; }
.re-success p { margin: 0; color: #567562; font-size: 12px; line-height: 1.65; overflow-wrap: anywhere; }
.re-actions { display: flex; justify-content: flex-end; gap: 8px; flex-wrap: wrap; padding-top: 2px; }
@media (max-width: 640px) { .re-row { grid-template-columns: minmax(0, 1fr); } }
</style>
