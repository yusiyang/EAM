<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { Check, Info, Plus, RefreshCw, Route as RouteIcon, Send, Trash2, Upload, Workflow } from 'lucide-vue-next'
import { api, errorText, segment, uploadAttachment, type Asset, type Data, type Draft } from './api'
import AttachmentImage from './AttachmentImage.vue'
import BpmnEditor from './BpmnEditor.vue'
import FieldEditor from './FieldEditor.vue'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'
import {
  CODE_PATTERN,
  draftStatus,
  generatedCode,
  manualSections,
  manualTypeLabel,
  missingRequiredFields,
  nextOrderNo,
  variantOfAsset,
  type ManualContext,
  type ManualModel,
  type ProcessVariant,
} from './manualEdit'
import {
  assetsOfType,
  domainWorkspace,
  draftRelations,
  entityWorkspace,
  myDrafts,
  outgoingRelations,
  saveManualDraft,
  scenarioDetail,
  submitDraftForRelease,
  validateDraft,
  type DomainRow,
  type ProcessScenarioDetailLite,
  type RelationItem,
} from './manualModeling'
import { blankModelBpmn, cloneBpmnFlow, type BpmnFlowDoc } from './processSourceDiagrams'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    model: ManualModel | ''
    asset?: Asset | null
    draft?: Draft | null
    variant?: ProcessVariant
    topic?: string
    parentId?: string
    productLine?: string
    productGroup?: string
    marketParentCode?: string
    marketParentOverride?: boolean
    marketClass?: string
    historical?: boolean
    /** 从流程工作台打开时提供的模型图起点（已规范化为模型图 BPMN 结构）。 */
    flowStarters?: { source?: BpmnFlowDoc | null; structural?: BpmnFlowDoc | null }
  }>(),
  { historical: false, asset: null, draft: null, variant: undefined, topic: '', parentId: '', productLine: '', productGroup: '', marketParentCode: '', marketParentOverride: false, marketClass: '' },
)

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: [draft: Draft]
  published: [payload: { changeIds: string[] }]
}>()

interface DomainOption {
  id?: string
  code?: string
  name: string
  standby?: boolean
}

interface ParentOption {
  id: string
  code: string
  name: string
  orderNo: string
  published: boolean
  standby?: boolean
  valueStreamCode?: string
  valueStreamName?: string
}

interface MarketOption {
  id: string
  code: string
  name: string
  marketClass: string
  level: string
  published: boolean
}

interface ObjectOption {
  name: string
  code?: string
  published: boolean
}

interface EntityState {
  id: string
  code: string
  name: string
  object: string
  objectCode?: string
  core: boolean
  origin: 'asset' | 'standby' | 'change'
  draft?: Draft
}

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

const loading = ref(false)
const lookupsBusy = ref(false)
const loadError = ref('')
const busy = ref(false)
const busyLabel = ref('')
const errors = ref<string[]>([])
const fieldErrors = ref<Record<string, string>>({})
const boundEntityErrors = ref<Record<string, string>>({})
const notice = ref('')
const publishOpen = ref(false)
const publishReason = ref('')
const publishedChangeIds = ref<string[]>([])

const currentDraft = ref<Draft | null>(null)
const currentAsset = ref<Asset | null>(null)
const code = ref('')
const name = ref('')
const attributes = ref<Data>({})

const variant = ref<ProcessVariant>('ACTIVITY')
const domains = ref<DomainOption[]>([])
const valueStreams = ref<ParentOption[]>([])
const activities = ref<ParentOption[]>([])
const scenario = ref<ProcessScenarioDetailLite | null>(null)
const ownProcessDrafts = ref<Draft[]>([])
const selectedTopic = ref('')
const selectedValueStreamId = ref('')
const selectedActivityId = ref('')
const initialRelationTargetId = ref('')
const baseRelations = ref<RelationItem[]>([])
const relationsReady = ref(false)

const productLines = ref<string[]>([])
const productGroups = ref<string[]>([])

const markets = ref<MarketOption[]>([])
const selectedMarketParentId = ref('')

const entityCatalog = ref<EntityState[]>([])
const objectOptions = ref<ObjectOption[]>([])
const boundIds = ref<string[]>([])
const coreId = ref('')
const initialBoundIds = ref<Set<string>>(new Set())
const entitySearch = ref('')
const entityBusy = ref(false)
const businessObjectName = ref('')
const businessObjectCode = ref('')
const isCoreValue = ref(false)
const initialObjectNames = ref<string[]>([])
const initialObjectCodes = ref<string[]>([])

const imageBusy = ref(false)
const imageError = ref('')
const imageInput = ref<HTMLInputElement>()
const bodyRef = ref<HTMLElement | null>(null)
const closeConfirmOpen = ref(false)
const savedSnapshot = ref('')
const savedSnapshotNoFlow = ref('')
let pendingClose: (() => void) | null = null

let openTicket = 0
let scenarioTicket = 0

const isNew = computed(() => !currentDraft.value && !currentAsset.value)
const codeLocked = computed(() => !isNew.value)
const kindLabel = computed(() => (props.model ? manualTypeLabel(props.model, props.model === 'PROCESS' ? variant.value : undefined) : ''))
const canChooseVariant = computed(
  () => props.model === 'PROCESS' && !currentAsset.value && (isNew.value || currentDraft.value?.baseVersion == null),
)
const locked = computed(() => props.historical || (!!currentDraft.value && currentDraft.value.status !== 'DRAFT'))
const isL3Process = computed(() => props.model === 'PROCESS' && variant.value === 'ACTIVITY')
const flowCanvasReady = computed(() => {
  const flow = attributes.value.flow
  return !!flow && typeof flow === 'object' && !Array.isArray(flow) && Array.isArray((flow as Data).nodes)
})
const flowEditorModel = computed<Data>(() => ({ ...attributes.value, flow: attributes.value.flow ?? null }))
const flowError = ref('')

function startModelFlow(kind: 'source' | 'structural' | 'blank') {
  if (locked.value) return
  flowError.value = ''
  const starter: Data | null = kind === 'blank'
    ? (blankModelBpmn() as unknown as Data)
    : cloneBpmnFlow(kind === 'source' ? props.flowStarters?.source : props.flowStarters?.structural)
  if (!starter) {
    flowError.value = kind === 'source'
      ? '当前活动没有可转换为模型图的源泳道图。'
      : '当前活动没有可转换为模型图的结构泳道图（需先关联 L4 任务）。'
    return
  }
  attributes.value = { ...attributes.value, flow: starter }
}

function onFlowUpdate(value: Data) {
  if (locked.value) return
  attributes.value = { ...attributes.value, flow: (value?.flow ?? null) as Data | null }
}

function clearModelFlow() {
  if (locked.value) return
  if (!window.confirm('确认移除当前模型泳道图？保存草稿或提交后才会生效。')) return
  const next = { ...attributes.value }
  delete next.flow
  attributes.value = next
}

const drawerTitle = computed(() => `${isNew.value ? '新增' : locked.value ? '查看' : '编辑'}${kindLabel.value}`)
const statusInfo = computed(() => {
  if (currentDraft.value) return draftStatus(currentDraft.value)
  if (currentAsset.value) return { label: '已发布', tone: 'released' as const }
  return { label: '新建 · 未保存', tone: 'standby' as const }
})

const context = computed<ManualContext>(() => ({
  domains: domains.value,
  valueStreams: valueStreams.value,
  activities: activities.value,
  productLines: productLines.value,
  productGroups: productGroups.value,
  objects: objectOptions.value,
}))
const sections = computed(() => (props.model ? manualSections(props.model, props.model === 'PROCESS' ? variant.value : undefined, context.value) : []))

const suggestions = computed<Record<string, Record<string, string>>>(() => {
  const result: Record<string, Record<string, string>> = {}
  const asMap = (values: string[]) => Object.fromEntries(values.filter(Boolean).map((item) => [item, item]))
  if (productLines.value.length) result.productLine = asMap(productLines.value)
  if (productGroups.value.length) result.productGroup = asMap(productGroups.value)
  if (domains.value.length) result.domainName = asMap(domains.value.map((item) => item.name))
  return result
})

const domainSelectOptions = computed(() => {
  const names = domains.value.map((item) => item.name)
  if (selectedTopic.value && !names.includes(selectedTopic.value)) names.push(selectedTopic.value)
  return names
})
const variantSelectOptions: ModelSelectOption[] = [
  { value: 'VALUE_STREAM', label: '价值流（L2）' },
  { value: 'ACTIVITY', label: '活动（L3）' },
  { value: 'TASK', label: '任务（L4）' },
]
const domainSelectModelOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '请选择领域' },
  ...domainSelectOptions.value.map((name) => ({ value: name, label: name })),
])
const valueStreamSelectModelOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '请选择价值流' },
  ...valueStreams.value.map((item) => ({
    value: item.id,
    label: `${item.orderNo ? `${item.orderNo} · ` : ''}${item.name}${item.standby ? '（备用）' : ''}`,
  })),
])
const activitySelectModelOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '请选择活动' },
  ...activities.value.map((item) => ({
    value: item.id,
    label: `${item.orderNo ? `${item.orderNo} · ` : ''}${item.name}${item.standby ? '（备用）' : ''}`,
  })),
])

const marketParentOptions = computed(() => {
  const selfId = String(currentDraft.value?.assetId || currentAsset.value?.id || '')
  const cls = String(attributes.value.marketClass || '')
  return markets.value
    .filter((item) => item.id !== selfId && (!cls || !item.marketClass || item.marketClass === cls))
    .sort((a, b) => a.code.localeCompare(b.code))
})
const selectedMarketParent = computed(() => markets.value.find((item) => item.id === selectedMarketParentId.value))
const identityCodeLabel = computed(() => {
  if (props.model === 'DOMAIN') return '业务领域编码'
  if (props.model === 'PROCESS' && variant.value === 'VALUE_STREAM') return '价值流编码'
  if (props.model === 'PROCESS' && variant.value === 'ACTIVITY') return '活动编码'
  if (props.model === 'PRODUCT') return '产品编码'
  if (props.model === 'ENTITY') return '实体编号'
  if (props.model === 'BUSINESS_ROLE') return '角色编号'
  return '编号'
})
const identityNameLabel = computed(() => {
  if (props.model === 'CAPABILITY') return '三级业务能力'
  if (props.model === 'DOMAIN') return '业务领域名称'
  if (props.model === 'PROCESS') return variant.value === 'VALUE_STREAM' ? '价值流' : variant.value === 'ACTIVITY' ? '活动名称' : '流程名称'
  if (props.model === 'BUSINESS_ROLE') return '角色'
  if (props.model === 'ENTITY') return '实体名称'
  if (props.model === 'PRODUCT') return '基础产品'
  if (props.model === 'MARKET') return attributes.value.marketClass === '渠道' ? '渠道细分' : attributes.value.marketClass === '合作方' ? '合作方分类' : attributes.value.marketClass === '客户' ? '客户细分' : '市场分类名称'
  return '名称'
})
const marketParentFieldLabel = computed(() => {
  if (attributes.value.marketClass === '渠道') return '渠道细分（上级）'
  if (attributes.value.marketClass === '合作方') return '合作方分类（上级）'
  if (attributes.value.marketClass === '客户') return '客户细分（上级）'
  return '上级分类'
})
const marketLevelValue = computed(() => {
  const parent = selectedMarketParent.value
  if (parent) {
    const parentLevel = Number(parent.level)
    if (Number.isFinite(parentLevel)) return String(parentLevel + 1)
  }
  const own = Number(attributes.value.marketLevel)
  return Number.isFinite(own) ? String(own) : ''
})
const marketParentSelectModelOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '无上级（根节点）' },
  ...marketParentOptions.value.map((item) => ({
    value: item.id,
    label: `${item.code} · ${item.name}${item.published ? '' : '（备用）'}`,
  })),
])

function sameObject(entity: { object: string; objectCode?: string }, objectName: string, objectCode: string): boolean {
  const eo = String(entity.object || '').trim()
  const ec = String(entity.objectCode || '').trim()
  const n = objectName.trim()
  const c = objectCode.trim()
  if (n && (eo === n || ec === n)) return true
  if (c && (ec === c || eo === c)) return true
  return false
}

const currentEntityId = computed(() =>
  currentDraft.value ? draftEntityKey(currentDraft.value) : String(currentAsset.value?.id || ''),
)

const targetObjectOption = computed(() => {
  const codeValue = businessObjectCode.value.trim()
  const nameValue = businessObjectName.value.trim()
  return (
    (codeValue ? objectOptions.value.find((item) => item.code && item.code === codeValue) : undefined) ||
    objectOptions.value.find((item) => item.name === nameValue) ||
    undefined
  )
})

const entityObjectSelectOptions = computed(() => {
  const list = [...objectOptions.value]
  const nameValue = businessObjectName.value.trim()
  if (nameValue && !list.some((item) => item.name === nameValue && (!businessObjectCode.value || item.code === businessObjectCode.value))) {
    list.unshift({ name: nameValue, code: businessObjectCode.value || '', published: false })
  }
  return list
})
function objectKey(option: ObjectOption): string {
  return option.code ? `c:${option.code}` : `n:${option.name}`
}
const selectedObjectKey = computed(() => {
  const match =
    (businessObjectCode.value ? objectOptions.value.find((item) => item.code === businessObjectCode.value) : undefined) ||
    objectOptions.value.find((item) => item.name === businessObjectName.value.trim())
  if (match) return objectKey(match)
  return businessObjectCode.value ? `c:${businessObjectCode.value}` : `n:${businessObjectName.value.trim()}`
})
const entityObjectModelOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '请选择业务对象' },
  ...entityObjectSelectOptions.value.map((item) => ({
    value: objectKey(item),
    label: `${item.name}${item.code ? ` · ${item.code}` : ''}${item.published ? '' : '（备用）'}`,
  })),
])
function pickEntityObject(key: string) {
  const option = entityObjectSelectOptions.value.find((item) => objectKey(item) === key)
  if (!option) return
  businessObjectName.value = option.name
  businessObjectCode.value = option.code || ''
}

const selectedProcessParent = computed(() => {
  if (variant.value === 'ACTIVITY') return valueStreams.value.find((item) => item.id === selectedValueStreamId.value)
  if (variant.value === 'TASK') return activities.value.find((item) => item.id === selectedActivityId.value)
  return undefined
})
const attributeErrors = computed<Record<string, string>>(() =>
  Object.fromEntries(
    Object.entries(fieldErrors.value)
      .filter(([key]) => key.startsWith('attr.'))
      .map(([key, message]) => [key.slice(5), message]),
  ),
)
const dirty = computed(() => !locked.value && !loading.value && savedSnapshot.value !== '' && snapshot() !== savedSnapshot.value)

function stableValue(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(stableValue)
  if (value && typeof value === 'object') {
    const sorted: Record<string, unknown> = {}
    for (const key of Object.keys(value as Record<string, unknown>).sort()) sorted[key] = stableValue((value as Record<string, unknown>)[key])
    return sorted
  }
  return value
}
function snapshot(omitFlow = false): string {
  const attributesSnapshot: Data = omitFlow ? { ...attributes.value } : attributes.value
  if (omitFlow) delete attributesSnapshot.flow
  return JSON.stringify(
    stableValue({
      code: code.value,
      name: name.value,
      attributes: attributesSnapshot,
      variant: props.model === 'PROCESS' ? variant.value : '',
      topic: selectedTopic.value,
      valueStream: selectedValueStreamId.value,
      activity: selectedActivityId.value,
      businessObject: businessObjectName.value,
      businessObjectCode: businessObjectCode.value,
      isCore: isCoreValue.value,
      bound: [...boundIds.value].sort(),
      coreId: coreId.value,
      marketParent: selectedMarketParentId.value,
    }),
  )
}
function clearFieldError(key: string) {
  if (!(key in fieldErrors.value)) return
  const next = { ...fieldErrors.value }
  delete next[key]
  fieldErrors.value = next
}
function clearBoundEntityError(id: string) {
  if (!(id in boundEntityErrors.value)) return
  const next = { ...boundEntityErrors.value }
  delete next[id]
  boundEntityErrors.value = next
}
function clearFieldErrors() {
  fieldErrors.value = {}
}
function clearAllValidation() {
  fieldErrors.value = {}
  boundEntityErrors.value = {}
  errors.value = []
}
function scrollToFirstError() {
  void nextTick(() => {
    const root = bodyRef.value
    if (!root) return
    const target = root.querySelector<HTMLElement>(
      '.me-field.has-error, .field.has-error, .me-entity-block.has-error, .model-select-host.is-invalid, input.is-invalid, textarea.is-invalid',
    )
    if (target) {
      target.scrollIntoView({ block: 'center', behavior: 'smooth' })
      const focusable = target.matches('input, textarea, button')
        ? target
        : target.querySelector<HTMLElement>('input:not([disabled]), textarea:not([disabled]), button:not([disabled])')
      focusable?.focus({ preventScroll: true })
    } else if (errors.value.length) {
      root.scrollIntoView({ block: 'start', behavior: 'smooth' })
    }
  })
}

const boundEntities = computed(() =>
  boundIds.value.map((id) => entityCatalog.value.find((item) => item.id === id)).filter((item): item is EntityState => !!item),
)
const standbyCandidates = computed(() =>
  entityCatalog.value.filter((item) => item.origin === 'standby' && !boundIds.value.includes(item.id)),
)
const publishedCandidates = computed(() => {
  const q = entitySearch.value.trim().toLowerCase()
  if (!q) return []
  const names = [name.value.trim(), ...initialObjectNames.value].filter(Boolean)
  const codes = [code.value.trim(), ...initialObjectCodes.value].filter(Boolean)
  return entityCatalog.value
    .filter((item) => {
      if (item.origin !== 'asset' || boundIds.value.includes(item.id)) return false
      const free = !item.object.trim()
      const ours = names.some((n) => sameObject(item, n, '')) || codes.some((c) => sameObject(item, '', c))
      if (!free && !ours) return false
      return `${item.name} ${item.code}`.toLowerCase().includes(q)
    })
    .slice(0, 30)
})

function entityLabel(state: EntityState): string {
  if (state.origin === 'asset') return '已发布'
  if (state.origin === 'standby') return '备用'
  if (state.draft?.status === 'SUBMITTED') return '评审中'
  if (state.draft && state.draft.status !== 'DRAFT') return draftStatus(state.draft).label
  return '变更中'
}

/** 新建备用草稿的 API 视图不返回 assetId，使用 draft.id 作为草稿阶段的稳定标识。 */
function draftEntityKey(draft: Draft): string {
  return draft.baseVersion == null ? `draft:${draft.id}` : String(draft.assetId ?? draft.id)
}

function draftNodeKey(draft: Draft): string {
  return draft.baseVersion == null ? `draft:${draft.id}` : String(draft.assetId ?? draft.id)
}

function entityTone(state: EntityState): string {
  if (state.origin === 'asset') return 'released'
  if (state.origin === 'standby') return 'standby'
  if (state.draft?.status === 'SUBMITTED') return 'review'
  return 'editing'
}

async function loadBaseRelations(ticket: number) {
  relationsReady.value = false
  try {
    if (currentDraft.value) {
      baseRelations.value = draftRelations(currentDraft.value)
    } else if (currentAsset.value) {
      baseRelations.value = await outgoingRelations(currentAsset.value)
      if (ticket !== openTicket) return
    } else {
      baseRelations.value = []
    }
    relationsReady.value = true
  } catch (failure) {
    if (ticket === openTicket) loadError.value = `读取已有关系失败：${errorText(failure)}`
  }
}

function variantDraft(d: Draft): ProcessVariant {
  return variantOfAsset(d)
}

function buildProcessCandidates(topic: string) {
  const streams: ParentOption[] = []
  const acts: ParentOption[] = []
  const pushUnique = (list: ParentOption[], item: ParentOption) => {
    if (!list.some((existing) => existing.id === item.id)) list.push(item)
  }
  for (const asset of scenario.value?.valueStreams || []) {
    pushUnique(streams, {
      id: String(asset.id),
      code: asset.code,
      name: asset.name,
      orderNo: String(asset.attributes?.orderNo || ''),
      published: true,
    })
  }
  for (const asset of scenario.value?.activities || []) {
    pushUnique(acts, {
      id: String(asset.id),
      code: asset.code,
      name: asset.name,
      orderNo: String(asset.attributes?.orderNo || ''),
      published: true,
      valueStreamCode: String(asset.attributes?.valueStreamCode || ''),
      valueStreamName: String(asset.attributes?.valueStreamName || ''),
    })
  }
  for (const draft of ownProcessDrafts.value) {
    const attrs = draft.attributes || {}
    const draftTopic = String(attrs.topic || attrs.domainName || '').trim()
    if (draftTopic !== topic) continue
    const kind = variantDraft(draft)
    if (kind === 'VALUE_STREAM') {
      pushUnique(streams, {
        id: draftNodeKey(draft),
        code: draft.code,
        name: draft.name,
        orderNo: String(attrs.orderNo || ''),
        published: draft.baseVersion != null,
        standby: draft.baseVersion == null,
      })
    } else if (kind === 'ACTIVITY') {
      pushUnique(acts, {
        id: draftNodeKey(draft),
        code: draft.code,
        name: draft.name,
        orderNo: String(attrs.orderNo || ''),
        published: draft.baseVersion != null,
        standby: draft.baseVersion == null,
        valueStreamCode: String(attrs.valueStreamCode || ''),
        valueStreamName: String(attrs.valueStreamName || ''),
      })
    }
  }
  const byOrder = (a: ParentOption, b: ParentOption) => a.orderNo.localeCompare(b.orderNo, 'zh-CN', { numeric: true }) || a.name.localeCompare(b.name, 'zh-CN')
  valueStreams.value = streams.sort(byOrder)
  activities.value = acts.sort(byOrder)
}

async function loadScenario(topic: string) {
  const ticket = ++scenarioTicket
  scenario.value = null
  valueStreams.value = []
  activities.value = []
  if (topic) {
    try {
      const result = await scenarioDetail(topic)
      if (ticket !== scenarioTicket) return
      scenario.value = result
    } catch {
      if (ticket !== scenarioTicket) return
      scenario.value = null
    }
  }
  buildProcessCandidates(topic)
  restoreParentSelection()
}

function restoreParentSelection() {
  if (props.model !== 'PROCESS') return
  const editing = !isNew.value
  const attrs = attributes.value
  if (variant.value === 'ACTIVITY') {
    let match: ParentOption | undefined
    const attrCode = String(attrs.valueStreamCode || '').trim()
    const attrName = String(attrs.valueStreamName || '').trim()
    if (editing) {
      match =
        valueStreams.value.find((item) => (!!attrCode && item.code === attrCode) || (!!attrName && item.name === attrName)) ||
        (props.parentId ? valueStreams.value.find((item) => item.id === props.parentId) : undefined)
      if (!match && (attrCode || attrName)) {
        match = { id: '', code: attrCode, name: attrName || attrCode, orderNo: '', published: false }
      }
    } else if (props.parentId) {
      match = valueStreams.value.find((item) => item.id === props.parentId)
    }
    if (match && match.id && !valueStreams.value.some((item) => item.id === match!.id)) valueStreams.value.push(match)
    selectedValueStreamId.value = match?.id || ''
    const ids = new Set(valueStreams.value.map((item) => item.id).filter(Boolean))
    const rel = baseRelations.value.find((item) => item.type === 'PART_OF' && ids.has(String(item.targetId)))
    initialRelationTargetId.value = rel ? String(rel.targetId) : ''
  } else if (variant.value === 'TASK') {
    let match: ParentOption | undefined
    const order = String(attrs.orderNo || '')
    if (editing) {
      match = activities.value
        .filter((item) => item.orderNo && order.startsWith(`${item.orderNo}-`))
        .sort((a, b) => b.orderNo.length - a.orderNo.length)[0]
      if (!match && props.parentId) match = activities.value.find((item) => item.id === props.parentId)
      if (!match) {
        const ids = new Set(activities.value.map((item) => item.id).filter(Boolean))
        const rel = baseRelations.value.find((item) => item.type === 'PART_OF' && ids.has(String(item.targetId)))
        if (rel) match = activities.value.find((item) => item.id === String(rel.targetId))
      }
      if (!match && order) {
        const parentOrder = order.replace(/-\d+$/, '')
        const candidate = activities.value.find((item) => item.orderNo && item.orderNo === parentOrder)
        if (candidate) match = candidate
      }
    } else if (props.parentId) {
      match = activities.value.find((item) => item.id === props.parentId)
    }
    selectedActivityId.value = match?.id || ''
    const ids = new Set(activities.value.map((item) => item.id).filter(Boolean))
    const rel = baseRelations.value.find((item) => item.type === 'PART_OF' && ids.has(String(item.targetId)))
    initialRelationTargetId.value = rel ? String(rel.targetId) : ''
  }
  refreshAutoOrderNo()
}

function refreshAutoOrderNo() {
  if (props.model !== 'PROCESS' || !isNew.value) return
  const topic = selectedTopic.value
  const drafts = ownProcessDrafts.value.filter((draft) => String(draft.attributes?.topic || draft.attributes?.domainName || '').trim() === topic)
  if (variant.value === 'VALUE_STREAM') {
    const existing = [
      ...(scenario.value?.valueStreams || []).map((asset) => String(asset.attributes?.orderNo || '')),
      ...drafts.filter((draft) => variantDraft(draft) === 'VALUE_STREAM').map((draft) => String(draft.attributes?.orderNo || '')),
    ]
    attributes.value = { ...attributes.value, orderNo: nextOrderNo('L2', existing) }
    return
  }
  if (variant.value === 'ACTIVITY') {
    const parent = selectedProcessParent.value
    if (!parent) return
    const matches = (attrs: Data | undefined) => {
      const codeValue = String(attrs?.valueStreamCode || '').trim()
      const nameValue = String(attrs?.valueStreamName || '').trim()
      return (!!parent.code && codeValue === parent.code) || (!!parent.name && nameValue === parent.name)
    }
    const existing = [
      ...(scenario.value?.activities || []).filter((asset) => matches(asset.attributes)).map((asset) => String(asset.attributes?.orderNo || '')),
      ...drafts.filter((draft) => variantDraft(draft) === 'ACTIVITY' && matches(draft.attributes)).map((draft) => String(draft.attributes?.orderNo || '')),
    ]
    attributes.value = { ...attributes.value, orderNo: nextOrderNo('L3', existing, parent.orderNo || '1') }
    return
  }
  const parent = selectedProcessParent.value
  if (!parent) return
  const prefix = `${parent.orderNo || ''}-`
  const existing = [
    ...(scenario.value?.tasks || [])
      .filter((asset) => parent.orderNo && String(asset.attributes?.orderNo || '').startsWith(prefix))
      .map((asset) => String(asset.attributes?.orderNo || '')),
    ...drafts
      .filter(
        (draft) =>
          variantDraft(draft) === 'TASK' &&
          parent.orderNo &&
          String(draft.attributes?.orderNo || '').startsWith(prefix),
      )
      .map((draft) => String(draft.attributes?.orderNo || '')),
  ]
  attributes.value = { ...attributes.value, orderNo: nextOrderNo('L4', existing, parent.orderNo || '1-1-1') }
}

async function onTopicChange(value: string) {
  if (locked.value) return
  selectedTopic.value = value
  selectedValueStreamId.value = ''
  selectedActivityId.value = ''
  initialRelationTargetId.value = ''
  attributes.value = { ...attributes.value, topic: value, domainName: value }
  if (props.model === 'PROCESS') {
    await loadScenario(value)
    refreshAutoOrderNo()
  }
}

function onParentChange(value: string) {
  if (variant.value === 'ACTIVITY') selectedValueStreamId.value = value
  else if (variant.value === 'TASK') selectedActivityId.value = value
  refreshAutoOrderNo()
}

function onVariantChange(value: string) {
  if (!canChooseVariant.value) return
  variant.value = value === 'VALUE_STREAM' || value === 'TASK' ? value : 'ACTIVITY'
  selectedValueStreamId.value = ''
  selectedActivityId.value = ''
  initialRelationTargetId.value = ''
  refreshAutoOrderNo()
}

async function loadEntityCatalog(ticket: number, drafts: Draft[]) {
  const workspace = await entityWorkspace()
  if (ticket !== openTicket) return
  const objectByCode = new Map(workspace.objects.map((item) => [item.code, item]))
  const objectByName = new Map(workspace.objects.map((item) => [item.name, item]))
  const catalog = new Map<string, EntityState>()
  for (const item of workspace.entities) {
    const objName = String(item.object || '').trim()
    const obj = objectByName.get(objName)
    catalog.set(String(item.id), {
      id: String(item.id),
      code: item.code,
      name: item.name,
      object: objName,
      objectCode: obj?.code || '',
      core: !!item.core,
      origin: 'asset',
    })
  }
  for (const draft of drafts) {
    if (draft.type !== 'ENTITY' || draft.status === 'RELEASED') continue
    const id = draftEntityKey(draft)
    const attrs = draft.attributes || {}
    const existing = catalog.get(id)
    const objName = String(attrs.businessObject !== undefined ? attrs.businessObject || '' : existing?.object || '').trim()
    const explicitCode = String(attrs.businessObjectCode || '').trim()
    const objOpt = (explicitCode ? objectByCode.get(explicitCode) : undefined) || objectByName.get(objName)
    const rawCore = attrs.isCore
    const coreValue = rawCore === undefined ? !!existing?.core : rawCore === true || rawCore === 'true'
    if (draft.baseVersion == null) {
      catalog.set(id, {
        id,
        code: draft.code,
        name: draft.name,
        object: objName,
        objectCode: explicitCode || objOpt?.code || '',
        core: coreValue,
        origin: 'standby',
        draft,
      })
    } else {
      const base = existing || { id: String(draft.assetId ?? draft.id), code: draft.code, name: draft.name, object: '', core: false, origin: 'asset' as const }
      catalog.set(id, {
        ...base,
        code: draft.code,
        name: draft.name,
        object: objName,
        objectCode: explicitCode || objOpt?.code || base.objectCode || '',
        core: coreValue,
        origin: 'change',
        draft,
      })
    }
  }
  entityCatalog.value = [...catalog.values()]
  const options = new Map<string, ObjectOption>()
  for (const item of workspace.objects) options.set(`c:${item.code}`, { name: item.name, code: item.code, published: true })
  for (const draft of drafts) {
    if (draft.type !== 'BUSINESS_OBJECT' || draft.status === 'RELEASED') continue
    const key = `c:${draft.code}`
    if (!options.has(key)) options.set(key, { name: draft.name, code: draft.code, published: draft.baseVersion != null })
  }
  objectOptions.value = [...options.values()]
}

function initObjectBinding() {
  if (props.model !== 'BUSINESS_OBJECT') return
  const targetNames = [currentDraft.value?.name || '', currentAsset.value?.name || '', ...initialObjectNames.value].map((item) => item.trim()).filter(Boolean)
  const targetCodes = [currentDraft.value?.code || '', currentAsset.value?.code || '', ...initialObjectCodes.value].map((item) => item.trim()).filter(Boolean)
  const ids = entityCatalog.value.filter((item) => targetNames.some((n) => sameObject(item, n, '')) || targetCodes.some((c) => sameObject(item, '', c))).map((item) => item.id)
  boundIds.value = ids
  coreId.value = entityCatalog.value.find((item) => ids.includes(item.id) && item.core)?.id || ''
  initialBoundIds.value = new Set(ids)
}

function initEntityBinding() {
  if (props.model !== 'ENTITY') return
  const state = entityCatalog.value.find((item) => item.id === currentEntityId.value)
  let nameValue = String(attributes.value.businessObject ?? state?.object ?? '').trim()
  let codeValue = String(attributes.value.businessObjectCode ?? state?.objectCode ?? '').trim()
  const option =
    (codeValue ? objectOptions.value.find((item) => item.code === codeValue) : undefined) ||
    objectOptions.value.find((item) => item.name === nameValue)
  if (option) {
    if (!nameValue) nameValue = option.name
    if (!codeValue) codeValue = option.code || ''
  }
  businessObjectName.value = nameValue
  businessObjectCode.value = codeValue
  const rawCore = attributes.value.isCore
  isCoreValue.value = rawCore === undefined ? !!state?.core : rawCore === true || rawCore === 'true'
}

function initMarketParent() {
  if (props.model !== 'MARKET') return
  const attrs = attributes.value
  const parentCode = String((props.marketParentOverride ? props.marketParentCode : attrs.parentCode || props.marketParentCode) || '').trim()
  const parentName = props.marketParentOverride ? '' : String(attrs.parentName || '').trim()
  const match =
    (parentCode ? markets.value.find((item) => item.code === parentCode || item.id === parentCode) : undefined) ||
    (parentName ? markets.value.find((item) => item.name === parentName) : undefined)
  selectedMarketParentId.value = match?.id || ''
  const ids = new Set(markets.value.map((item) => item.id))
  const rel = baseRelations.value.find((item) => item.type === 'PART_OF' && ids.has(String(item.targetId)))
  if (rel) initialRelationTargetId.value = String(rel.targetId)
  else initialRelationTargetId.value = match && match.published ? match.id : ''
}

async function loadLookups(ticket: number) {
  lookupsBusy.value = true
  try {
    const drafts = await myDrafts().catch(() => [] as Draft[])
    if (ticket !== openTicket) return
    if (props.model === 'PROCESS') ownProcessDrafts.value = drafts.filter((draft) => draft.type === 'PROCESS' && draft.status !== 'RELEASED')
    if (props.model === 'PROCESS' || props.model === 'DOMAIN' || props.model === 'BUSINESS_ROLE') {
      const rows = await domainWorkspace().catch(() => [] as DomainRow[])
      if (ticket !== openTicket) return
      const map = new Map<string, DomainOption>()
      for (const row of rows) map.set(row.name, { id: row.id, code: row.code, name: row.name })
      for (const draft of drafts) {
        if (draft.type !== 'DOMAIN' || draft.status === 'RELEASED') continue
        if (!map.has(draft.name)) map.set(draft.name, { id: draftNodeKey(draft), code: draft.code, name: draft.name, standby: draft.baseVersion == null })
      }
      domains.value = [...map.values()]
      if (props.model === 'PROCESS') {
        await loadBaseRelations(ticket)
        if (ticket !== openTicket) return
        if (selectedTopic.value) await loadScenario(selectedTopic.value)
        else restoreParentSelection()
      }
    } else if (props.model === 'ENTITY' || props.model === 'BUSINESS_OBJECT') {
      await loadEntityCatalog(ticket, drafts)
      if (ticket !== openTicket) return
      if (props.model === 'ENTITY') initEntityBinding()
      if (props.model === 'BUSINESS_OBJECT') {
        if (currentDraft.value?.baseVersion != null && currentDraft.value.assetId) {
          try {
            const original = await api<Asset>(`/modeling/assets/${segment(String(currentDraft.value.assetId))}`, { timeout: 60000 })
            if (ticket !== openTicket) return
            initialObjectNames.value = [original.name]
            initialObjectCodes.value = [original.code]
          } catch {
            /* keep current names only */
          }
        }
        await loadBaseRelations(ticket)
        if (ticket !== openTicket) return
        initObjectBinding()
      }
    } else if (props.model === 'PRODUCT') {
      const products = await assetsOfType('PRODUCT').catch(() => [] as Asset[])
      if (ticket !== openTicket) return
      const lines = new Set<string>()
      const groups = new Set<string>()
      const collect = (attrs: Data | undefined) => {
        const line = String(attrs?.productLine || attrs?.productGroup || attrs?.parentName || '').trim()
        const group = String(attrs?.productGroup || attrs?.parentName || '').trim()
        if (line) lines.add(line)
        if (group) groups.add(group)
      }
      for (const asset of products) collect(asset.attributes)
      for (const draft of drafts) if (draft.type === 'PRODUCT' && draft.status !== 'RELEASED') collect(draft.attributes)
      if (props.productLine) lines.add(props.productLine)
      if (props.productGroup) groups.add(props.productGroup)
      collect(attributes.value)
      productLines.value = [...lines].sort((a, b) => a.localeCompare(b, 'zh-CN'))
      productGroups.value = [...groups].sort((a, b) => a.localeCompare(b, 'zh-CN'))
    } else if (props.model === 'MARKET') {
      const assets = await assetsOfType('MARKET').catch(() => [] as Asset[])
      if (ticket !== openTicket) return
      const list: MarketOption[] = assets.map((asset) => ({
        id: String(asset.id),
        code: asset.code,
        name: asset.name,
        marketClass: String(asset.attributes?.marketClass || ''),
        level: String(asset.attributes?.marketLevel || ''),
        published: true,
      }))
      for (const draft of drafts) {
        if (draft.type !== 'MARKET' || draft.status === 'RELEASED') continue
        if (list.some((item) => item.id === String(draft.assetId))) continue
        list.push({
          id: draftNodeKey(draft),
          code: draft.code,
          name: draft.name,
          marketClass: String(draft.attributes?.marketClass || ''),
          level: String(draft.attributes?.marketLevel || ''),
          published: draft.baseVersion != null,
        })
      }
      markets.value = list
      await loadBaseRelations(ticket)
      if (ticket !== openTicket) return
      initMarketParent()
    }
  } catch (failure) {
    if (ticket === openTicket) loadError.value = errorText(failure)
  } finally {
    if (ticket === openTicket) lookupsBusy.value = false
  }
}

async function initialize() {
  const ticket = ++openTicket
  errors.value = []
  fieldErrors.value = {}
  boundEntityErrors.value = {}
  savedSnapshot.value = ''
  savedSnapshotNoFlow.value = ''
  closeConfirmOpen.value = false
  pendingClose = null
  notice.value = ''
  loadError.value = ''
  imageError.value = ''
  flowError.value = ''
  publishedChangeIds.value = []
  publishOpen.value = false
  publishReason.value = ''
  loading.value = true
  relationsReady.value = false
  currentDraft.value = props.draft
    ? { ...props.draft, attributes: { ...(props.draft.attributes || {}) }, relations: (props.draft.relations || []).map((item) => ({ ...item })) }
    : null
  currentAsset.value = props.asset || null
  const source = currentDraft.value || currentAsset.value
  code.value = source?.code || generatedCode()
  name.value = source?.name || ''
  attributes.value = { ...(source?.attributes || {}) }
  if (props.model === 'PROCESS') {
    variant.value = source ? variantOfAsset(source, props.variant) : props.variant || 'ACTIVITY'
    selectedTopic.value = String(attributes.value.topic || attributes.value.domainName || props.topic || '').trim()
    selectedValueStreamId.value = ''
    selectedActivityId.value = ''
    initialRelationTargetId.value = ''
  }
  if (props.model === 'PRODUCT') {
    if (props.productLine) attributes.value = { ...attributes.value, productLine: props.productLine }
    if (props.productGroup) attributes.value = { ...attributes.value, productGroup: props.productGroup }
  }
  if (props.model === 'MARKET' && !attributes.value.marketClass && props.marketClass) {
    attributes.value = { ...attributes.value, marketClass: props.marketClass }
  }
  if (props.model === 'ENTITY') {
    businessObjectName.value = String(attributes.value.businessObject || '').trim()
    businessObjectCode.value = String(attributes.value.businessObjectCode || '').trim()
    isCoreValue.value = attributes.value.isCore === true || attributes.value.isCore === 'true'
  }
  if (props.model === 'BUSINESS_ROLE' && !attributes.value.domainName && (props.topic || domains.value.length)) {
    const preset = props.topic || ''
    if (preset) attributes.value = { ...attributes.value, domainName: preset }
  }
  boundIds.value = []
  coreId.value = ''
  initialBoundIds.value = new Set()
  initialObjectNames.value = []
  initialObjectCodes.value = []
  entityCatalog.value = []
  objectOptions.value = []
  productsLinesReset()
  const initialCore = JSON.stringify(stableValue({ code: code.value, name: name.value, attributes: attributes.value }))
  const initialSnapshot = snapshot()
  const initialNoFlow = snapshot(true)
  try {
    await loadLookups(ticket)
  } finally {
    if (ticket === openTicket) {
      loading.value = false
      const endCore = JSON.stringify(stableValue({ code: code.value, name: name.value, attributes: attributes.value }))
      savedSnapshot.value = endCore === initialCore ? snapshot() : initialSnapshot
      savedSnapshotNoFlow.value = endCore === initialCore ? snapshot(true) : initialNoFlow
    }
  }
}

function productsLinesReset() {
  productLines.value = []
  productGroups.value = []
  markets.value = []
  selectedMarketParentId.value = ''
  domains.value = []
  valueStreams.value = []
  activities.value = []
  scenario.value = null
  ownProcessDrafts.value = []
  initialRelationTargetId.value = ''
  baseRelations.value = []
  entitySearch.value = ''
  imageError.value = ''
  imageBusy.value = false
  if (imageInput.value) imageInput.value.value = ''
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) void initialize()
  },
  { immediate: true },
)
watch(
  () => [props.model, props.asset?.id, props.draft?.id, props.variant] as const,
  () => {
    if (props.modelValue) void initialize()
  },
)

watch(
  () => attributes.value.marketClass,
  (value, old) => {
    if (props.model !== 'MARKET' || value === old) return
    const parent = selectedMarketParent.value
    if (parent && parent.marketClass && parent.marketClass !== String(value || '')) {
      selectedMarketParentId.value = ''
      initialRelationTargetId.value = ''
    }
  },
)

watch(code, () => clearFieldError('identity.code'))
watch(name, () => clearFieldError('identity.name'))
watch(
  () => attributes.value,
  (next, previous) => {
    if (!previous || !fieldErrors.value || !Object.keys(fieldErrors.value).length) return
    const keys = new Set([...Object.keys(next || {}), ...Object.keys(previous || {})])
    for (const key of keys) {
      if (JSON.stringify(next?.[key]) !== JSON.stringify(previous?.[key])) clearFieldError(`attr.${key}`)
    }
  },
  { deep: true },
)
watch(selectedTopic, () => clearFieldError('process.topic'))
watch(selectedValueStreamId, () => clearFieldError('process.parent'))
watch(selectedActivityId, () => clearFieldError('process.parent'))
watch(businessObjectName, () => clearFieldError('entity.object'))
watch(businessObjectCode, () => clearFieldError('entity.object'))
watch(isCoreValue, () => clearFieldError('entity.core'))
watch(boundIds, () => {
  clearFieldError('object.bound')
  for (const id of Object.keys(boundEntityErrors.value)) {
    if (!boundIds.value.includes(id)) clearBoundEntityError(id)
  }
})
watch(coreId, () => clearFieldError('object.core'))
watch(selectedMarketParentId, () => clearFieldError('market.parent'))
watch(publishReason, () => clearFieldError('publish.reason'))

function onMarketParentChange(value: string) {
  selectedMarketParentId.value = value
}

function pickEntitySearchResult(entity: EntityState) {
  if (!boundIds.value.includes(entity.id)) boundIds.value = [...boundIds.value, entity.id]
  clearBoundEntityError(entity.id)
  if (entity.core && !coreId.value) coreId.value = entity.id
}

function addStandbyCandidate(entity: EntityState) {
  if (!boundIds.value.includes(entity.id)) boundIds.value = [...boundIds.value, entity.id]
  clearBoundEntityError(entity.id)
  if (entity.core && !coreId.value) coreId.value = entity.id
}

function toggleBound(id: string, checked: boolean) {
  if (locked.value) return
  if (checked) {
    if (!boundIds.value.includes(id)) boundIds.value = [...boundIds.value, id]
  } else {
    boundIds.value = boundIds.value.filter((item) => item !== id)
    if (coreId.value === id) coreId.value = ''
  }
}

function setCore(id: string) {
  if (locked.value) return
  if (boundIds.value.includes(id)) coreId.value = id
}

function buildRelationsForSave(): RelationItem[] | undefined {
  if (!relationsReady.value) return undefined
  const next = baseRelations.value.map((item) => ({ ...item }))
  if (props.model === 'PROCESS' && (variant.value === 'ACTIVITY' || variant.value === 'TASK')) {
    const parent = selectedProcessParent.value
    const initial = initialRelationTargetId.value
    if (parent) {
      if (initial && initial !== parent.id) {
        const filtered = next.filter((item) => !(item.type === 'PART_OF' && String(item.targetId) === initial))
        next.splice(0, next.length, ...filtered)
      }
      if (parent.published) {
        if (!next.some((item) => item.type === 'PART_OF' && String(item.targetId) === parent.id)) {
          next.push({ targetId: parent.id, type: 'PART_OF' })
        }
      } else {
        const filtered = next.filter((item) => !(item.type === 'PART_OF' && String(item.targetId) === parent.id))
        next.splice(0, next.length, ...filtered)
      }
    } else if (initial) {
      const filtered = next.filter((item) => !(item.type === 'PART_OF' && String(item.targetId) === initial))
      next.splice(0, next.length, ...filtered)
    }
  } else if (props.model === 'MARKET') {
    const parent = selectedMarketParent.value
    const initial = initialRelationTargetId.value
    if (parent) {
      if (initial && initial !== parent.id) {
        const filtered = next.filter((item) => !(item.type === 'PART_OF' && String(item.targetId) === initial))
        next.splice(0, next.length, ...filtered)
      }
      if (parent.published) {
        if (!next.some((item) => item.type === 'PART_OF' && String(item.targetId) === parent.id)) {
          next.push({ targetId: parent.id, type: 'PART_OF' })
        }
      } else {
        const filtered = next.filter((item) => !(item.type === 'PART_OF' && String(item.targetId) === parent.id))
        next.splice(0, next.length, ...filtered)
      }
    } else if (initial) {
      const filtered = next.filter((item) => !(item.type === 'PART_OF' && String(item.targetId) === initial))
      next.splice(0, next.length, ...filtered)
    }
  } else {
    return undefined
  }
  return JSON.stringify(next) === JSON.stringify(baseRelations.value) ? undefined : next
}

function buildAttributes(): Data {
  const result: Data = { ...attributes.value }
  const model = props.model
  if (model === 'PROCESS') {
    result.level = variant.value === 'VALUE_STREAM' ? 'L2' : variant.value === 'ACTIVITY' ? 'L3' : 'L4'
    result.processKind = variant.value
    result.topic = selectedTopic.value.trim()
    result.domainName = selectedTopic.value.trim()
    if (variant.value === 'ACTIVITY') {
      result.valueStreamCode = selectedProcessParent.value?.code || String(result.valueStreamCode || '')
      result.valueStreamName = selectedProcessParent.value?.name || String(result.valueStreamName || '')
    } else {
      delete result.valueStreamCode
      delete result.valueStreamName
    }
    if (variant.value === 'TASK') result.flowName = String(result.flowName || '').trim() || name.value.trim()
  } else if (model === 'DOMAIN') {
    result.topic = name.value.trim()
  } else if (model === 'BUSINESS_ROLE') {
    result.topic = String(result.domainName || '').trim()
  } else if (model === 'ENTITY') {
    result.businessObject = businessObjectName.value.trim()
    result.businessObjectCode = businessObjectCode.value.trim()
    result.isCore = isCoreValue.value === true
  } else if (model === 'PRODUCT') {
    if (!result.productTier) result.productTier = '基础产品'
    result.parentName = String(result.productGroup || '').trim()
  } else if (model === 'MARKET') {
    const parent = selectedMarketParent.value
    if (parent) {
      result.parentCode = parent.code
      result.parentName = parent.name
      const level = Number(parent.level)
      result.marketLevel = String((Number.isFinite(level) && parent.level !== '' ? level : 0) + 1)
    } else {
      result.parentCode = ''
      result.parentName = ''
      if (!result.marketLevel) result.marketLevel = '0'
    }
  }
  return result
}

interface ValidationIssue {
  key: string
  message: string
}

function addValidationIssue(list: ValidationIssue[], key: string, message: string) {
  if (!list.some((item) => item.key === key)) list.push({ key, message })
}

function identityIssues(): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  const codeValue = code.value.trim()
  const nameValue = name.value.trim()
  if (!codeValue) addValidationIssue(issues, 'identity.code', '请输入编号')
  else if (!CODE_PATTERN.test(codeValue)) addValidationIssue(issues, 'identity.code', '编号格式不正确')
  if (!nameValue) addValidationIssue(issues, 'identity.name', '请输入名称')
  else if (nameValue.length > 200) addValidationIssue(issues, 'identity.name', '名称最多 200 个字符')
  return issues
}

function sectionIssues(): ValidationIssue[] {
  return missingRequiredFields(sections.value, attributes.value).map((field) => ({
    key: `attr.${field.key}`,
    message: '必填',
  }))
}

function processIssues(): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  if (!selectedTopic.value.trim()) addValidationIssue(issues, 'process.topic', '请选择所属领域')
  const order = String(attributes.value.orderNo || '').trim()
  if (variant.value === 'VALUE_STREAM') {
    if (order && !/^\d+$/.test(order)) addValidationIssue(issues, 'attr.orderNo', '序号须为纯数字')
  } else if (variant.value === 'ACTIVITY') {
    if (!selectedProcessParent.value) addValidationIssue(issues, 'process.parent', '请选择所属价值流')
    if (order && !/^\d+(?:-\d+){2,}$/.test(order)) addValidationIssue(issues, 'attr.orderNo', '序号至少三段')
  } else {
    if (!selectedProcessParent.value) addValidationIssue(issues, 'process.parent', '请选择所属活动')
    if (order && !/^\d+(?:-\d+){3,}$/.test(order)) addValidationIssue(issues, 'attr.orderNo', '序号至少四段')
  }
  return issues
}

function entityRuleIssues(publish: boolean): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  const nameValue = businessObjectName.value.trim()
  if (!nameValue) addValidationIssue(issues, 'entity.object', '请选择业务对象')
  const option = targetObjectOption.value
  if (nameValue && !option) addValidationIssue(issues, 'entity.object', '业务对象不存在')
  if (option) {
    const siblings = entityCatalog.value.filter((item) => item.id !== currentEntityId.value && sameObject(item, option.name, option.code || ''))
    const coreCount = siblings.filter((item) => item.core).length + (isCoreValue.value ? 1 : 0)
    if (publish) {
      if (!option.published) addValidationIssue(issues, 'entity.object', '业务对象尚未发布')
      if (coreCount !== 1) addValidationIssue(issues, 'entity.core', '业务对象须有唯一核心实体')
    } else if (coreCount > 1) {
      addValidationIssue(issues, 'entity.core', '业务对象已有核心实体')
    }
  }
  const state = entityCatalog.value.find((item) => item.id === currentEntityId.value)
  if (state?.core) {
    const changedObject =
      state.object !== nameValue || (!!state.objectCode && !!businessObjectCode.value && state.objectCode !== businessObjectCode.value)
    if (changedObject || !isCoreValue.value) {
      const others = entityCatalog.value.filter((item) => item.id !== state.id && item.core && sameObject(item, state.object, state.objectCode || ''))
      if (!others.length) addValidationIssue(issues, 'entity.core', '请先在业务对象中改选核心实体')
    }
  }
  return issues
}

function objectIssues(publish: boolean): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  if (coreId.value && !boundIds.value.includes(coreId.value)) addValidationIssue(issues, 'object.core', '请从已绑定实体中选择')
  if (publish) {
    if (!boundIds.value.length) addValidationIssue(issues, 'object.bound', '至少绑定一个实体')
    if (!coreId.value) addValidationIssue(issues, 'object.core', '请选择核心实体')
    if (boundIds.value.some((id) => !entityCatalog.value.some((item) => item.id === id))) {
      addValidationIssue(issues, 'object.bound', '实体目录已变化，请重新打开')
    }
    issues.push(...boundEntityIssues())
  }
  return issues
}

function boundEntityIssues(): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  for (const id of boundIds.value) {
    const state = entityCatalog.value.find((item) => item.id === id)
    if (!state) {
      addValidationIssue(issues, `object.entity:${id}`, '实体不存在')
      continue
    }
    if (state.origin === 'asset' || !state.draft) continue
    if (state.draft.status === 'SUBMITTED') continue
    if (state.draft.status !== 'DRAFT') {
      addValidationIssue(issues, `object.entity:${id}`, '当前状态不可提交')
      continue
    }
    const draft = state.draft
    const reasons: string[] = []
    if (!String(draft.name || '').trim()) reasons.push('名称')
    if (!String(draft.code || '').trim()) reasons.push('编号')
    if (!String(draft.attributes?.businessObject || '').trim()) reasons.push('业务对象')
    const missing = missingRequiredFields(manualSections('ENTITY', undefined, {}), draft.attributes || {})
    if (missing.length) reasons.push(`缺少：${missing.map((field) => field.label).join('、')}`)
    if (reasons.length) addValidationIssue(issues, `object.entity:${id}`, reasons.join('；'))
  }
  return issues
}

function marketIssues(): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  const parent = selectedMarketParent.value
  if (selectedMarketParentId.value && !parent) addValidationIssue(issues, 'market.parent', '上级分类不存在')
  if (parent && parent.marketClass && attributes.value.marketClass && parent.marketClass !== String(attributes.value.marketClass)) {
    addValidationIssue(issues, 'market.parent', '上级须为同一市场分类')
  }
  return issues
}

function localValidation(publish: boolean): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  if (props.model) {
    issues.push(...identityIssues())
    issues.push(...sectionIssues())
  }
  if (props.model === 'PROCESS') issues.push(...processIssues())
  if (props.model === 'ENTITY') issues.push(...entityRuleIssues(publish))
  if (props.model === 'BUSINESS_OBJECT') issues.push(...objectIssues(publish))
  if (props.model === 'MARKET') issues.push(...marketIssues())
  return issues
}

function applyIssues(issues: ValidationIssue[]) {
  const fields: Record<string, string> = {}
  const rows: Record<string, string> = {}
  const general: string[] = []
  for (const issue of issues) {
    if (issue.key.startsWith('object.entity:')) {
      const id = issue.key.slice('object.entity:'.length)
      if (!rows[id]) rows[id] = issue.message
    } else if (issue.key === 'general') {
      general.push(issue.message)
    } else if (!fields[issue.key]) {
      fields[issue.key] = issue.message
    }
  }
  fieldErrors.value = fields
  boundEntityErrors.value = rows
  errors.value = general
}

async function writeEntityBinding(state: EntityState, desiredObject: string, desiredCore: boolean, targetCode: string): Promise<Draft> {
  if (state.draft) {
    if (state.draft.status !== 'DRAFT') throw new Error(`实体“${state.name}”的草稿已提交评审，无法修改绑定。`)
    const attrs = {
      ...(state.draft.attributes || {}),
      businessObject: desiredObject,
      businessObjectCode: desiredObject ? targetCode : '',
      isCore: desiredCore,
    }
    const saved = await saveManualDraft({
      draft: state.draft,
      type: 'ENTITY',
      code: state.draft.code,
      name: state.draft.name,
      attributes: attrs,
    })
    state.draft = saved
    state.name = saved.name
    state.object = desiredObject
    state.objectCode = desiredObject ? targetCode : ''
    state.core = desiredCore
    state.origin = saved.baseVersion == null ? 'standby' : 'change'
    return saved
  }
  const full = await api<Asset>(`/modeling/assets/${segment(state.id)}`, { timeout: 60000 })
  const attrs = {
    ...(full.attributes || {}),
    businessObject: desiredObject,
    businessObjectCode: desiredObject ? targetCode : '',
    isCore: desiredCore,
  }
  const saved = await saveManualDraft({
    asset: full,
    type: 'ENTITY',
    code: full.code,
    name: full.name,
    attributes: attrs,
  })
  state.draft = saved
  state.name = saved.name
  state.object = desiredObject
  state.objectCode = desiredObject ? targetCode : ''
  state.core = desiredCore
  state.origin = 'change'
  return saved
}

async function syncBoundEntities(objectDraft: Draft) {
  const all = new Set([...boundIds.value, ...initialBoundIds.value])
  const targetName = objectDraft.name
  const targetCode = objectDraft.code
  for (const id of all) {
    const state = entityCatalog.value.find((item) => item.id === id)
    if (!state) continue
    const isBound = boundIds.value.includes(id)
    const desiredObject = isBound ? targetName : ''
    const desiredCore = isBound && id === coreId.value
    if (state.object === desiredObject && state.core === desiredCore) continue
    await writeEntityBinding(state, desiredObject, desiredCore, targetCode)
  }
  initialBoundIds.value = new Set(boundIds.value)
}

function buildPublishLabel() {
  return kindLabel.value
}

async function saveDraftFlowOnly(draft: Draft, flow: Data | null): Promise<Draft> {
  return api<Draft>(`/modeling/drafts/${segment(String(draft.id))}/flow`, {
    method: 'PATCH',
    body: { revision: draft.revision, flow: flow ?? null },
  })
}

async function saveInternal(silent = false): Promise<Draft | null> {
  if (busy.value || locked.value || !props.model) return null
  errors.value = []
  fieldErrors.value = {}
  boundEntityErrors.value = {}
  if (!silent) notice.value = ''
  const issues = localValidation(false)
  if (issues.length) {
    applyIssues(issues)
    scrollToFirstError()
    return null
  }
  busy.value = true
  busyLabel.value = '正在保存备用…'
  try {
    const built = buildAttributes()
    const relations = buildRelationsForSave()
    const flowOnly = Boolean(
      currentDraft.value
      && currentDraft.value.status === 'DRAFT'
      && isL3Process.value
      && savedSnapshot.value !== ''
      && snapshot(true) === savedSnapshotNoFlow.value
      && snapshot() !== savedSnapshot.value,
    )
    const saved = flowOnly && currentDraft.value
      ? await saveDraftFlowOnly(currentDraft.value, (built.flow ?? null) as Data | null)
      : await saveManualDraft({
          draft: currentDraft.value,
          asset: currentDraft.value ? null : currentAsset.value,
          type: props.model,
          code: code.value,
          name: name.value,
          attributes: built,
          relations,
        })
    currentDraft.value = saved
    if (props.model === 'BUSINESS_OBJECT') {
      busyLabel.value = '正在同步承载实体绑定…'
      await syncBoundEntities(saved)
    }
    if (props.model === 'ENTITY') {
      const id = draftEntityKey(saved)
      const state: EntityState = {
        id,
        code: saved.code,
        name: saved.name,
        object: businessObjectName.value.trim(),
        objectCode: businessObjectCode.value.trim(),
        core: isCoreValue.value === true,
        origin: saved.baseVersion == null ? 'standby' : 'change',
        draft: saved,
      }
      const index = entityCatalog.value.findIndex((item) => item.id === id)
      if (index >= 0) entityCatalog.value[index] = state
      else entityCatalog.value = [...entityCatalog.value, state]
    }
    if (props.model === 'PROCESS' || props.model === 'MARKET') {
      const savedRelations = draftRelations(saved)
      baseRelations.value = savedRelations
      const parentId = selectedProcessParent.value?.id || selectedMarketParent.value?.id || ''
      initialRelationTargetId.value = parentId && savedRelations.some((item) => item.type === 'PART_OF' && String(item.targetId) === parentId) ? parentId : ''
    }
    savedSnapshot.value = snapshot()
    savedSnapshotNoFlow.value = snapshot(true)
    if (!silent) {
      notice.value = flowOnly
        ? '模型泳道图已保存到草稿（仅修改 attributes.flow，未改动其他字段）。确认无误后点击“提交发布”。'
        : `已保存为${draftStatus(saved).label}。可在模型页面继续编辑，确认无误后点击“提交发布”。`
    }
    emit('saved', saved)
    return saved
  } catch (failure) {
    errors.value = [errorText(failure)]
    return null
  } finally {
    busy.value = false
    busyLabel.value = ''
  }
}

function preparePublish() {
  if (locked.value || busy.value) return
  clearAllValidation()
  notice.value = ''
  const issues = localValidation(true)
  if (issues.length) {
    applyIssues(issues)
    publishOpen.value = false
    scrollToFirstError()
    return
  }
  if (!publishReason.value.trim()) publishReason.value = `手动建模发布：${name.value.trim() || kindLabel.value}`
  publishOpen.value = true
}

function validateForPublishAfterSave(draft: Draft): { targets: { label: string; draft: Draft }[]; issues: ValidationIssue[] } {
  const issues: ValidationIssue[] = []
  const targets: { label: string; draft: Draft }[] = []
  const model = props.model
  if (!model) return { targets, issues: [{ key: 'general', message: '缺少模型类型' }] }
  if (model === 'BUSINESS_OBJECT') {
    if (!boundIds.value.length) addValidationIssue(issues, 'object.bound', '至少绑定一个实体')
    if (!coreId.value) addValidationIssue(issues, 'object.core', '请选择核心实体')
    if (boundIds.value.some((id) => !entityCatalog.value.some((item) => item.id === id))) {
      addValidationIssue(issues, 'object.bound', '实体目录已变化，请重新打开')
    }
    issues.push(...boundEntityIssues())
    for (const id of boundIds.value) {
      const state = entityCatalog.value.find((item) => item.id === id)
      if (!state) continue
      if (state.origin === 'asset' || !state.draft) continue
      if (state.draft.status === 'SUBMITTED' || state.draft.status !== 'DRAFT') continue
      targets.push({ label: `实体“${state.name}”`, draft: state.draft })
    }
    targets.push({ label: '业务对象', draft })
  } else if (model === 'ENTITY') {
    issues.push(...entityRuleIssues(true))
    targets.push({ label: '实体', draft })
  } else {
    targets.push({ label: kindLabel.value, draft })
  }
  return { targets, issues }
}

async function confirmPublish() {
  if (busy.value || locked.value) return
  if (!publishReason.value.trim()) {
    applyIssues([{ key: 'publish.reason', message: '请填写发布说明' }])
    scrollToFirstError()
    return
  }
  clearAllValidation()
  const saved = await saveInternal(true)
  if (!saved) {
    publishOpen.value = false
    return
  }
  busy.value = true
  busyLabel.value = '正在校验并提交发布评审…'
  try {
    const { targets, issues } = validateForPublishAfterSave(saved)
    if (issues.length) {
      applyIssues(issues)
      publishOpen.value = false
      scrollToFirstError()
      return
    }
    for (const target of targets) {
      try {
        await validateDraft(target.draft)
      } catch (failure) {
        errors.value = [`服务端校验未通过（${target.label}）：${errorText(failure)}`]
        publishOpen.value = false
        scrollToFirstError()
        return
      }
    }
    const changeIds: string[] = []
    const failures: string[] = []
    let objectSubmitted = false
    for (const target of targets) {
      try {
        const result = await submitDraftForRelease(target.draft, publishReason.value.trim())
        if (result.changeId) changeIds.push(result.changeId)
        if (props.model === 'BUSINESS_OBJECT' && target.label === '业务对象') objectSubmitted = true
        if (props.model === 'BUSINESS_OBJECT') {
          const state = entityCatalog.value.find((item) => item.draft?.id === target.draft.id)
          if (state?.draft) {
            state.draft = { ...state.draft, status: 'SUBMITTED' }
            state.origin = 'change'
          }
        } else if (target.draft.id === currentDraft.value?.id) {
          currentDraft.value = { ...currentDraft.value!, status: 'SUBMITTED' }
        }
      } catch (failure) {
        failures.push(`${target.label}“${target.draft.name}”：${errorText(failure)}`)
      }
    }
    publishedChangeIds.value = changeIds
    if (failures.length) {
      errors.value = [`已提交 ${changeIds.length} 项，以下 ${failures.length} 项提交失败：`, ...failures]
      publishOpen.value = false
      scrollToFirstError()
      if (objectSubmitted && currentDraft.value) currentDraft.value = { ...currentDraft.value, status: 'SUBMITTED' }
      return
    }
    clearAllValidation()
    notice.value =
      targets.length > 1
        ? `已提交发布评审（共 ${targets.length} 项）。各资产由评审人分别确认；若后续工单因前序发布导致基线变化提示“需重新提交”，可在“备用与待发布”中更新基线并重新提交。`
        : '已提交发布评审。评审人通过后将自动发布到当前基线并生成新版本。'
    publishOpen.value = false
    savedSnapshot.value = snapshot()
    savedSnapshotNoFlow.value = snapshot(true)
    emit('published', { changeIds })
  } catch (failure) {
    errors.value = [errorText(failure)]
    publishOpen.value = false
    scrollToFirstError()
  } finally {
    busy.value = false
    busyLabel.value = ''
  }
}

async function pickImage(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  imageError.value = ''
  if (!file) return
  const ext = (file.name.split('.').pop() || '').toLowerCase()
  if (!['png', 'jpg', 'jpeg'].includes(ext)) {
    imageError.value = '源泳道图仅支持 PNG、JPG、JPEG 图像文件。'
    return
  }
  if (!file.size) {
    imageError.value = '图像文件内容为空。'
    return
  }
  if (file.size > 5 * 1024 * 1024) {
    imageError.value = '图像文件不能超过 5MB，请压缩后重新上传。'
    return
  }
  if (!['image/png', 'image/jpeg'].includes(file.type)) {
    imageError.value = '文件类型与扩展名不符，请上传真实的 PNG/JPEG 图像。'
    return
  }
  imageBusy.value = true
  try {
    const uploaded = await uploadAttachment(file)
    attributes.value = {
      ...attributes.value,
      sourceImageAttachmentId: uploaded.id,
      sourceImageFileName: uploaded.fileName,
      sourceImageMediaType: uploaded.mediaType,
      sourceImageSize: uploaded.sizeBytes,
      sourceImageUploadedAt: new Date().toISOString(),
    }
    notice.value = `源泳道图已上传：${uploaded.fileName}。保存备用后随该资产版本提交发布。`
  } catch (failure) {
    imageError.value = errorText(failure)
  } finally {
    imageBusy.value = false
  }
}

function removeImage() {
  if (locked.value) return
  const next = { ...attributes.value }
  delete next.sourceImageAttachmentId
  delete next.sourceImageFileName
  delete next.sourceImageMediaType
  delete next.sourceImageSize
  delete next.sourceImageUploadedAt
  attributes.value = next
  imageError.value = ''
  notice.value = '已移除源泳道图引用；保存备用后生效。'
}

function closeDrawer() {
  closeConfirmOpen.value = false
  const done = pendingClose
  pendingClose = null
  if (done) done()
  else visible.value = false
}

function requestClose() {
  if (busy.value) return
  if (!dirty.value) {
    closeDrawer()
    return
  }
  closeConfirmOpen.value = true
}

function handleBeforeClose(done: () => void) {
  if (busy.value) return
  if (!dirty.value) {
    done()
    return
  }
  pendingClose = done
  closeConfirmOpen.value = true
}

function discardAndClose() {
  closeDrawer()
}

function cancelClose() {
  closeConfirmOpen.value = false
  pendingClose = null
}

async function saveDraftAndClose() {
  if (busy.value) return
  const saved = await saveInternal(false)
  if (!saved) {
    closeConfirmOpen.value = false
    pendingClose = null
    return
  }
  closeDrawer()
}

function onGlobalKeydown(event: KeyboardEvent) {
  if (!props.modelValue || event.key !== 'Escape') return
  event.preventDefault()
  event.stopPropagation()
  if (closeConfirmOpen.value) cancelClose()
  else requestClose()
}

window.addEventListener('keydown', onGlobalKeydown)
function onBeforeUnload(event: BeforeUnloadEvent) {
  if (!props.modelValue || !dirty.value) return
  event.preventDefault()
  event.returnValue = ''
}
window.addEventListener('beforeunload', onBeforeUnload)
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onGlobalKeydown)
  window.removeEventListener('beforeunload', onBeforeUnload)
})
</script>

<template>
  <el-drawer
    v-model="visible"
    :title="drawerTitle"
    size="min(780px, 96vw)"
    class="manual-edit-drawer"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    :before-close="handleBeforeClose"
    @closed="cancelClose"
  >
    <div ref="bodyRef" class="me-body">
      <div class="me-top">
        <div class="me-badges">
          <span class="me-kind">{{ kindLabel }}</span>
          <span class="me-status" :class="`is-${statusInfo.tone}`">{{ statusInfo.label }}</span>
          <span v-if="lookupsBusy || loading" class="me-loading" role="status">正在读取关联目录…</span>
        </div>
        <p class="me-tip">
          <Info :size="13" aria-hidden="true" />
          先“保存备用”，在模型页面继续完善；确认满足完整性规则后“提交发布”，由评审人通过后正式生效。
        </p>
      </div>

      <p v-if="loadError" class="me-alert me-alert-error" role="alert">{{ loadError }}</p>
      <div v-if="errors.length" class="me-alert me-alert-error" role="alert">
        <strong>操作未完成</strong>
        <ul>
          <li v-for="item in errors" :key="item">{{ item }}</li>
        </ul>
      </div>

      <section class="me-panel">
        <h3>基础信息</h3>
        <div class="me-identity">
          <label class="me-field" :class="{ 'has-error': !!fieldErrors['identity.code'] }">
            <span>{{ identityCodeLabel }} <b class="me-req">*</b></span>
            <div class="me-code-row">
              <input
                v-model.trim="code"
                :class="{ 'is-invalid': !!fieldErrors['identity.code'] }"
                :disabled="codeLocked || locked"
                maxlength="64"
                placeholder="默认 UUID 编号"
              />
              <button v-if="!codeLocked && !locked" type="button" class="me-mini" title="重新生成 UUID 编号" @click="code = generatedCode()">
                <RefreshCw :size="13" aria-hidden="true" />UUID
              </button>
            </div>
            <small v-if="fieldErrors['identity.code']" class="me-field-error" role="alert">{{ fieldErrors['identity.code'] }}</small>
            <small v-if="!codeLocked">源数据缺编号时默认使用 UUID；也可手动填写合法编号，保存后不可修改。</small>
            <small v-else>编号已随资产保存，不可修改。</small>
          </label>
          <label class="me-field" :class="{ 'has-error': !!fieldErrors['identity.name'] }">
            <span>{{ identityNameLabel }} <b class="me-req">*</b></span>
            <input v-model="name" :class="{ 'is-invalid': !!fieldErrors['identity.name'] }" :disabled="locked" maxlength="200" placeholder="名称" />
            <small v-if="fieldErrors['identity.name']" class="me-field-error" role="alert">{{ fieldErrors['identity.name'] }}</small>
            <small>最多 200 个字符。</small>
          </label>
        </div>
      </section>

      <section v-if="model === 'ENTITY'" class="me-panel">
        <div class="me-panel-head">
          <h3>业务对象与核心实体</h3>
          <p>实体必须绑定且仅绑定一个业务对象；核心实体在业务对象编辑窗口中统一选择。发布前还会校验业务对象有且仅有一个核心实体。</p>
        </div>
        <div class="me-custom-grid">
          <div class="me-field" :class="{ 'has-error': !!fieldErrors['entity.object'] }">
            <span>业务对象名称 <b class="me-req">*</b></span>
            <ModelSelect
              variant="field"
              :model-value="selectedObjectKey"
              :options="entityObjectModelOptions"
              :disabled="locked || lookupsBusy"
              :invalid="!!fieldErrors['entity.object']"
              aria-label="业务对象名称"
              @update:model-value="pickEntityObject(String($event))"
            />
            <small v-if="fieldErrors['entity.object']" class="me-field-error" role="alert">{{ fieldErrors['entity.object'] }}</small>
            <small v-if="!entityObjectSelectOptions.length">暂无业务对象，请先新增业务对象</small>
          </div>
          <div class="me-field me-core-field" :class="{ 'has-error': !!fieldErrors['entity.core'] }">
            <span>是否核心实体</span>
            <label class="me-check">
              <input v-model="isCoreValue" type="checkbox" :disabled="locked" />
              <span>是</span>
            </label>
            <small v-if="fieldErrors['entity.core']" class="me-field-error" role="alert">{{ fieldErrors['entity.core'] }}</small>
          </div>
        </div>
        <p class="me-note"><Info :size="13" aria-hidden="true" />新建实体建议先选择“备用”业务对象并保持“备用”状态；在业务对象中绑定实体并选定核心实体后再统一发布。</p>
      </section>

      <section v-if="model === 'MARKET'" class="me-panel">
        <div class="me-panel-head">
          <h3>分类关系</h3>
          <p>客户、渠道、合作方各自成树，上级必须属于同一市场分类；CPC 树形图由层级自动推导，不需要上传图像。</p>
        </div>
        <div class="me-custom-grid">
          <div class="me-field" :class="{ 'has-error': !!fieldErrors['market.parent'] }">
            <span>{{ marketParentFieldLabel }}</span>
            <ModelSelect
              variant="field"
              :model-value="selectedMarketParentId"
              :options="marketParentSelectModelOptions"
              :disabled="locked || lookupsBusy"
              :invalid="!!fieldErrors['market.parent']"
              :aria-label="marketParentFieldLabel"
              @update:model-value="onMarketParentChange(String($event))"
            />
            <small v-if="fieldErrors['market.parent']" class="me-field-error" role="alert">{{ fieldErrors['market.parent'] }}</small>
            <small v-if="!marketParentOptions.length">暂无上级，可作为根节点</small>
            <small v-else>同步上级编码、名称与层级</small>
          </div>
          <span class="me-static"><span>所在层级</span><strong>{{ marketLevelValue || '—' }}</strong></span>
        </div>
      </section>

      <section v-for="section in sections" :key="section.title" class="me-panel">
        <div class="me-panel-head">
          <h3>{{ section.title }}</h3>
          <p v-if="section.hint">{{ section.hint }}</p>
        </div>
        <FieldEditor
          :model-value="attributes"
          :fields="section.fields"
          :disabled="locked"
          :suggestions="suggestions"
          :errors="attributeErrors"
          @update:model-value="attributes = $event"
        />
      </section>

      <section v-if="model === 'DOMAIN'" class="me-panel me-note-panel">
        <p class="me-note"><Info :size="13" aria-hidden="true" />保存时自动以领域名称写入场景主题（topic），并建议领域层级名称使用“××领域”。</p>
      </section>

      <section v-if="model === 'PROCESS'" class="me-panel">
        <div class="me-panel-head">
          <h3>流程挂接</h3>
          <p>流程总览按“所属领域（topic）”分组；活动/任务必须挂接已存在或备用的上级节点，发布校验会检查序号格式与归属。</p>
        </div>
        <div class="me-custom-grid">
          <div v-if="canChooseVariant" class="me-field">
            <span>流程层级</span>
            <ModelSelect
              variant="field"
              :model-value="variant"
              :options="variantSelectOptions"
              :disabled="locked"
              aria-label="流程层级"
              @update:model-value="onVariantChange(String($event))"
            />
          </div>
          <span v-else class="me-static"><span>流程层级</span><strong>{{ kindLabel }}</strong></span>
          <div class="me-field" :class="{ 'has-error': !!fieldErrors['process.topic'] }">
            <span>所属业务领域 <b class="me-req">*</b></span>
            <ModelSelect
              variant="field"
              :model-value="selectedTopic"
              :options="domainSelectModelOptions"
              :disabled="locked || lookupsBusy"
              :invalid="!!fieldErrors['process.topic']"
              aria-label="所属业务领域"
              @update:model-value="onTopicChange(String($event))"
            />
            <small v-if="fieldErrors['process.topic']" class="me-field-error" role="alert">{{ fieldErrors['process.topic'] }}</small>
            <small>对应流程总览中的场景主题</small>
          </div>
          <div v-if="variant === 'ACTIVITY'" class="me-field" :class="{ 'has-error': !!fieldErrors['process.parent'] }">
            <span>所属价值流 <b class="me-req">*</b></span>
            <ModelSelect
              variant="field"
              :model-value="selectedValueStreamId"
              :options="valueStreamSelectModelOptions"
              :disabled="locked || lookupsBusy"
              :invalid="!!fieldErrors['process.parent']"
              aria-label="所属价值流"
              @update:model-value="onParentChange(String($event))"
            />
            <small v-if="fieldErrors['process.parent']" class="me-field-error" role="alert">{{ fieldErrors['process.parent'] }}</small>
            <small v-if="!valueStreams.length">暂无价值流，请先新增价值流</small>
            <small v-else>按 valueStreamCode / valueStreamName 归属</small>
          </div>
          <div v-if="variant === 'TASK'" class="me-field" :class="{ 'has-error': !!fieldErrors['process.parent'] }">
            <span>所属活动 <b class="me-req">*</b></span>
            <ModelSelect
              variant="field"
              :model-value="selectedActivityId"
              :options="activitySelectModelOptions"
              :disabled="locked || lookupsBusy"
              :invalid="!!fieldErrors['process.parent']"
              aria-label="所属活动"
              @update:model-value="onParentChange(String($event))"
            />
            <small v-if="fieldErrors['process.parent']" class="me-field-error" role="alert">{{ fieldErrors['process.parent'] }}</small>
            <small v-if="!activities.length">暂无活动，请先新增活动</small>
            <small v-else>按所属关系与序号前缀归属</small>
          </div>
        </div>
        <p v-if="variant !== 'VALUE_STREAM' && selectedProcessParent && !selectedProcessParent.published" class="me-note me-note-warn">
          <Info :size="13" aria-hidden="true" />所选上级仍为备用草稿，发布关系需等待上级正式存在；当前先通过编码/序号归属保存。
        </p>
        <div v-if="variant === 'ACTIVITY'" class="me-image-block">
          <div class="me-image-head">
            <div>
              <h4>源泳道图（外部图像）</h4>
              <p>源泳道图来自外部导入，无法从流程字段推导；维护时必须上传对应图像文件（PNG / JPG / JPEG，≤ 5MB）。</p>
            </div>
            <div class="me-image-actions">
              <input ref="imageInput" type="file" accept=".png,.jpg,.jpeg,image/png,image/jpeg" hidden @change="pickImage" />
              <button type="button" class="button" :disabled="locked || imageBusy" @click="imageInput?.click()">
                <Upload :size="14" aria-hidden="true" />{{ imageBusy ? '上传中…' : attributes.sourceImageAttachmentId ? '替换源图' : '上传源图' }}
              </button>
              <button v-if="attributes.sourceImageAttachmentId" type="button" class="button danger-text" :disabled="locked || imageBusy" @click="removeImage">
                <Trash2 :size="14" aria-hidden="true" />移除
              </button>
            </div>
          </div>
          <p v-if="imageError" class="me-alert me-alert-error" role="alert">{{ imageError }}</p>
          <p v-if="attributes.sourceImageFileName" class="me-image-name">当前图像：{{ attributes.sourceImageFileName }}</p>
          <AttachmentImage v-if="attributes.sourceImageAttachmentId" :attachment-id="String(attributes.sourceImageAttachmentId)" :alt="attributes.sourceImageFileName ? String(attributes.sourceImageFileName) : '源泳道图'" />
          <p v-if="!attributes.sourceImageAttachmentId" class="me-note">未上传源泳道图；该项为选填，但存在源图时只能通过上传文件维护，不会使用本机浏览器缓存充当正式源图。</p>
        </div>
      </section>

      <section v-if="isL3Process" class="me-panel me-flow-panel">
        <div class="me-panel-head">
          <h3>模型泳道图</h3>
          <p>模型图保存在流程资产的 attributes.flow，随草稿、评审和基线版本化；提交发布时校验开始/结束节点、边引用与可达性。</p>
        </div>
        <template v-if="flowCanvasReady">
          <div class="me-flow-toolbar">
            <span class="me-flow-tip">节点类型包含开始、任务、网关与结束；可直接拖动节点、调整泳道并连接流程。</span>
            <button v-if="!locked" type="button" class="button danger-text" :disabled="busy" @click="clearModelFlow">
              <Trash2 :size="14" aria-hidden="true" />移除模型图
            </button>
          </div>
          <BpmnEditor :model-value="flowEditorModel" :readonly="locked" :disabled="busy" @update:model-value="onFlowUpdate" />
          <p class="me-flow-hint">
            保存时若只改动模型图，会通过草稿模型图接口仅写入 attributes.flow；提交发布后再由 ModelRules 校验并随评审进入新基线。
          </p>
        </template>
        <template v-else>
          <p class="me-note"><Info :size="13" aria-hidden="true" />当前没有模型图。{{ locked ? '' : '可从已有源图或结构图转换，也可以从空白图画布开始。' }}</p>
          <div v-if="!locked" class="me-flow-starters">
            <button type="button" class="button" :disabled="busy || !flowStarters?.source" @click="startModelFlow('source')">
              <Workflow :size="14" aria-hidden="true" />从源泳道图生成
            </button>
            <button type="button" class="button" :disabled="busy || !flowStarters?.structural" @click="startModelFlow('structural')">
              <RouteIcon :size="14" aria-hidden="true" />从结构泳道图生成
            </button>
            <button type="button" class="button" :disabled="busy" @click="startModelFlow('blank')">
              <Plus :size="14" aria-hidden="true" />空白图
            </button>
          </div>
          <p v-if="!locked && !flowStarters?.source" class="me-note">当前活动没有可转换为模型图的源泳道图。</p>
          <p v-if="!locked && !flowStarters?.structural" class="me-note">当前活动没有可转换为模型图的结构泳道图（需先关联 L4 任务）。</p>
          <p v-if="flowError" class="me-alert me-alert-error" role="alert">{{ flowError }}</p>
        </template>
      </section>

      <section v-if="model === 'PRODUCT'" class="me-panel me-note-panel">
        <p class="me-note"><Info :size="13" aria-hidden="true" />产品线 / 产品组来自现有产品目录与目录定义（只读层级）；本窗口维护基础产品。编号缺失时使用 UUID。</p>
      </section>

      <section v-if="model === 'BUSINESS_OBJECT'" class="me-panel">
        <div class="me-panel-head">
          <h3>承载实体与核心实体</h3>
          <p>先在实体模型中创建若干“备用”实体并绑定本业务对象，再回到这里配置。发布校验要求：至少绑定一个实体、全部实体绑定本对象、有且仅有一个核心实体。</p>
        </div>
        <p v-if="entityBusy || lookupsBusy" class="me-loading" role="status">正在读取实体目录…</p>
        <div v-if="boundEntities.length" class="me-entity-list">
          <div
            v-for="item in boundEntities"
            :key="item.id"
            class="me-entity-block"
            :class="{ 'has-error': !!boundEntityErrors[item.id] }"
          >
            <div class="me-entity-row">
              <label class="me-entity-check">
                <input
                  type="checkbox"
                  :checked="boundIds.includes(item.id)"
                  :disabled="locked"
                  @change="toggleBound(item.id, ($event.target as HTMLInputElement).checked)"
                />
                <span class="me-entity-name">{{ item.name }}</span>
                <small>{{ item.code }}</small>
              </label>
              <span class="me-entity-tag" :class="`is-${entityTone(item)}`">{{ entityLabel(item) }}</span>
              <label
                class="me-entity-core"
                :class="{ 'is-invalid': !!fieldErrors['object.core'] }"
                :title="boundIds.includes(item.id) ? '设为该业务对象的唯一核心实体' : '请先勾选绑定'"
              >
                <input
                  type="radio"
                  name="manual-core-entity"
                  :checked="coreId === item.id"
                  :disabled="locked || !boundIds.includes(item.id)"
                  @change="setCore(item.id)"
                />
                <span>核心实体</span>
              </label>
            </div>
            <p v-if="boundEntityErrors[item.id]" class="me-field-error me-entity-error" role="alert">{{ boundEntityErrors[item.id] }}</p>
          </div>
        </div>
        <p v-else class="me-empty-hint">尚未绑定任何实体。请从下方勾选“备用”实体，或在实体模型新建实体后回到此窗口配置。</p>
        <p v-if="fieldErrors['object.bound']" class="me-field-error me-section-error" role="alert">{{ fieldErrors['object.bound'] }}</p>
        <p v-if="fieldErrors['object.core']" class="me-field-error me-section-error" role="alert">{{ fieldErrors['object.core'] }}</p>

        <div v-if="standbyCandidates.length" class="me-add-block">
          <h4>可绑定的备用实体</h4>
          <div class="me-add-list">
            <div v-for="item in standbyCandidates" :key="item.id" class="me-add-row">
              <div>
                <strong>{{ item.name }}</strong>
                <small>{{ item.code }}{{ item.object ? ` · 当前归属：${item.object}` : ' · 未归属业务对象' }}</small>
              </div>
              <button type="button" class="button" :disabled="locked" @click="addStandbyCandidate(item)">
                <Plus :size="13" aria-hidden="true" />绑定
              </button>
            </div>
          </div>
        </div>

        <div class="me-add-block">
          <h4>绑定已发布/未归属实体</h4>
          <label class="me-field">
            <span>搜索实体名称或编号</span>
            <input v-model="entitySearch" :disabled="locked || lookupsBusy" placeholder="搜索名称或编号" />
          </label>
          <div v-if="publishedCandidates.length" class="me-add-list">
            <div v-for="item in publishedCandidates" :key="item.id" class="me-add-row">
              <div>
                <strong>{{ item.name }}</strong>
                <small>{{ item.code }}{{ item.object ? ` · 当前归属：${item.object}` : ' · 未归属业务对象' }}</small>
              </div>
              <button type="button" class="button" :disabled="locked" @click="pickEntitySearchResult(item)">
                <Plus :size="13" aria-hidden="true" />绑定
              </button>
            </div>
          </div>
          <p v-else-if="entitySearch.trim()" class="me-empty-hint">没有符合条件的可绑定实体。</p>
          <p v-else class="me-note">仅显示未归属或已归属本对象的已发布实体，防止把其他业务对象的实体误移走。绑定已发布实体会创建变更草稿。</p>
        </div>

        <p v-if="model === 'BUSINESS_OBJECT' && coreId" class="me-note me-note-success"><Check :size="13" aria-hidden="true" />已选择核心实体：{{ boundEntities.find((item) => item.id === coreId)?.name || '' }}</p>
      </section>

      <p v-if="notice" class="me-notice" role="status">{{ notice }}</p>
      <div v-if="publishedChangeIds.length" class="me-change-links">
        <span>已提交工单：</span>
        <RouterLink v-for="id in publishedChangeIds" :key="id" class="link" :to="{ path: '/governance', query: { change: id } }">{{ id }}</RouterLink>
      </div>

      <section v-if="publishOpen && !locked" class="me-publish-panel">
        <h4>确认提交发布评审</h4>
        <p>提交前已校验本记录及关联实体。评审人通过后，系统将自动正式发布并生成新基线版本。</p>
        <label class="me-field" :class="{ 'has-error': !!fieldErrors['publish.reason'] }">
          <span>发布说明 <b class="me-req">*</b></span>
          <textarea
            v-model="publishReason"
            :class="{ 'is-invalid': !!fieldErrors['publish.reason'] }"
            rows="2"
            maxlength="2000"
            placeholder="发布原因"
          ></textarea>
          <small v-if="fieldErrors['publish.reason']" class="me-field-error" role="alert">{{ fieldErrors['publish.reason'] }}</small>
        </label>
        <div class="me-publish-actions">
          <button type="button" class="button" :disabled="busy" @click="publishOpen = false">返回编辑</button>
          <button type="button" class="button primary" :disabled="busy" @click="confirmPublish">{{ busy ? busyLabel : '确认提交发布' }}</button>
        </div>
      </section>

      <div class="me-actions">
        <button type="button" class="button" :disabled="busy" @click="requestClose">关闭</button>
        <button v-if="!locked" type="button" class="button" :disabled="busy" @click="saveInternal(false)">
          {{ busy && busyLabel.includes('保存') ? busyLabel : '保存备用' }}
        </button>
        <button v-if="!locked && !publishOpen" type="button" class="button primary" :disabled="busy || lookupsBusy" @click="preparePublish">
          <Send :size="14" aria-hidden="true" />提交发布
        </button>
      </div>
    </div>
  </el-drawer>
  <Teleport to="body">
    <Transition name="me-confirm-fade">
      <div v-if="closeConfirmOpen" class="me-confirm-overlay" role="presentation" @click.self="cancelClose">
        <div class="me-confirm-card" role="alertdialog" aria-modal="true" aria-labelledby="me-confirm-title">
          <h4 id="me-confirm-title">有未保存的修改</h4>
          <p>退出后当前修改可能丢失，是否先保存草稿？</p>
          <div class="me-confirm-actions">
            <button type="button" class="button" autofocus @click="cancelClose">取消</button>
            <button type="button" class="button me-discard-btn" :disabled="busy" @click="discardAndClose">坚持退出</button>
            <button type="button" class="button primary" :disabled="busy" @click="saveDraftAndClose">
              {{ busy ? busyLabel : '保存草稿' }}
            </button>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.me-body { display: grid; gap: 14px; padding-bottom: 16px; }
.me-top { display: grid; gap: 8px; }
.me-badges { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.me-kind { padding: 2px 8px; border-radius: 999px; background: #edf4fb; color: #335d86; font-size: 11.5px; font-weight: 600; }
.me-status { padding: 2px 8px; border-radius: 999px; font-size: 11.5px; font-weight: 600; }
.me-status.is-standby { background: #fdf3e3; color: #94621a; }
.me-status.is-editing { background: #eef4fb; color: #37638e; }
.me-status.is-review { background: #f1ebfb; color: #65439c; }
.me-status.is-released { background: #eaf6ef; color: #2c6f47; }
.me-status.is-failed { background: #fdecec; color: #a22424; }
.me-loading { color: #7b8b9d; font-size: 11.5px; }
.me-tip { display: flex; gap: 6px; align-items: flex-start; margin: 0; color: #72869b; font-size: 11.5px; line-height: 1.6; }
.me-panel { display: grid; gap: 10px; padding: 14px 15px; border: 1px solid #e4ebf2; border-radius: 12px; background: #fff; }
.me-panel h3 { margin: 0; color: #263c52; font-size: 14px; line-height: 1.4; }
.me-panel-head { display: grid; gap: 4px; }
.me-panel-head p { margin: 0; color: #7a8b9d; font-size: 11.5px; line-height: 1.6; }
.me-note-panel { background: #f8fafc; }
.me-note { display: flex; gap: 6px; align-items: flex-start; margin: 0; color: #64788e; font-size: 11.5px; line-height: 1.6; }
.me-note-warn { padding: 7px 9px; border: 1px solid #f1dfb5; border-radius: 8px; background: #fffaf0; color: #855f17; }
.me-note-success { padding: 7px 9px; border: 1px solid #cfe8d7; border-radius: 8px; background: #f2fbf5; color: #2f6f48; }
.me-identity { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.me-field { display: grid; gap: 5px; min-width: 0; color: #40546a; font-size: 12px; }
.me-field > span { display: inline-flex; align-items: baseline; gap: 3px; font-weight: 600; }
.me-field input, .me-field select, .me-field textarea { width: 100%; min-width: 0; padding: 7px 9px; border: 1px solid #d8e1eb; border-radius: 8px; background: #fff; color: #22384e; font: inherit; font-size: 12.5px; }
.me-field input:disabled, .me-field select:disabled, .me-field textarea:disabled { background: #f5f8fb; color: #8292a4; }
.me-field small { color: #8494a6; font-size: 10.8px; line-height: 1.55; }
.me-field.has-error input,
.me-field.has-error textarea,
.me-field input.is-invalid,
.me-field textarea.is-invalid { border-color: #dc9f99 !important; background: #fffafa !important; }
.me-field.has-error input:focus,
.me-field.has-error textarea:focus { outline: 0; box-shadow: 0 0 0 3px rgba(192, 57, 43, 0.09); }
.me-field.has-error > :deep(.model-select-host) .model-select-trigger { border-color: #dc9f99 !important; background: #fffafa !important; }
.me-field small.me-field-error,
.me-field-error { margin: 0; color: #a23a33; font-size: 10.8px; font-weight: 500; line-height: 1.45; }
.me-section-error { margin-top: -2px; }
.me-req { color: #c0392b; font-weight: 700; }
.me-code-row { display: flex; align-items: center; gap: 6px; }
.me-code-row input { flex: 1; }
.me-mini { display: inline-flex; align-items: center; gap: 4px; flex: none; height: 32px; padding: 0 9px; border: 1px solid #d6e1ec; border-radius: 8px; background: #f7fafc; color: #46617c; font: inherit; font-size: 11.5px; cursor: pointer; }
.me-mini:hover { background: #eef5fb; }
.me-custom-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.me-static { display: grid; gap: 6px; color: #40546a; font-size: 12px; }
.me-static span { font-weight: 600; }
.me-static strong { padding: 7px 9px; border: 1px solid #e4ebf2; border-radius: 8px; background: #f7fafb; color: #3f5670; font-size: 12.5px; font-weight: 600; }
.me-check { display: inline-flex; align-items: center; gap: 7px; color: #40546a; font-size: 12.5px; cursor: pointer; }
.me-core-check { align-self: end; min-height: 34px; }
.me-core-field { align-content: start; gap: 4px; }
.me-core-field .me-check { min-height: 34px; }
.me-alert { margin: 0; padding: 9px 11px; border-radius: 9px; font-size: 12px; line-height: 1.65; }
.me-alert-error { border: 1px solid #f0c7c3; background: #fff5f4; color: #9b2c25; }
.me-alert ul { margin: 6px 0 0; padding-left: 18px; }
.me-alert li + li { margin-top: 3px; }
.me-notice { margin: 0; padding: 9px 11px; border: 1px solid #cfe6d7; border-radius: 9px; background: #f3fbf6; color: #2f6b47; font-size: 12px; line-height: 1.6; }
.me-change-links { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; color: #5d7389; font-size: 12px; }
.me-image-block { display: grid; gap: 9px; padding: 11px 12px; border: 1px dashed #d6e0ea; border-radius: 10px; background: #fbfdfe; }
.me-image-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
.me-image-head h4 { margin: 0; color: #30465d; font-size: 12.5px; }
.me-image-head p { margin: 4px 0 0; color: #7c8d9f; font-size: 11px; line-height: 1.6; }
.me-image-actions { display: flex; gap: 6px; flex: none; }
.me-image-name { margin: 0; color: #54708c; font-size: 11.5px; }
.me-entity-list { display: grid; gap: 6px; }
.me-entity-block { display: grid; gap: 4px; }
.me-entity-row { display: flex; align-items: center; gap: 10px; padding: 8px 10px; border: 1px solid #e5ecf3; border-radius: 9px; background: #fbfdfe; }
.me-entity-block.has-error .me-entity-row { border-color: #dc9f99; background: #fffafa; }
.me-entity-error { padding-left: 2px; }
.me-entity-check { display: flex; align-items: center; gap: 7px; flex: 1; min-width: 0; color: #2f455c; font-size: 12.5px; }
.me-entity-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 600; }
.me-entity-check small { color: #8494a6; font-size: 10.8px; }
.me-entity-tag { flex: none; padding: 1px 7px; border-radius: 999px; font-size: 10.5px; font-weight: 600; }
.me-entity-tag.is-released { background: #eaf6ef; color: #2e6f47; }
.me-entity-tag.is-standby { background: #fdf3e3; color: #94621a; }
.me-entity-tag.is-editing { background: #eef4fb; color: #37638e; }
.me-entity-tag.is-review { background: #f1ebfb; color: #65439c; }
.me-entity-core { display: inline-flex; align-items: center; gap: 4px; flex: none; color: #4b6278; font-size: 11.5px; cursor: pointer; }
.me-entity-core.is-invalid { color: #a23a33; }
.me-entity-core input:disabled + span { color: #a7b3c0; }
.me-empty-hint { margin: 0; padding: 11px; border: 1px dashed #e0e8f0; border-radius: 9px; background: #fbfcfd; color: #8a99a9; font-size: 11.5px; text-align: center; }
.me-add-block { display: grid; gap: 8px; padding-top: 4px; }
.me-add-block h4 { margin: 0; color: #40566c; font-size: 12.5px; }
.me-add-list { display: grid; gap: 6px; max-height: 220px; overflow: auto; }
.me-add-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 7px 9px; border: 1px solid #e7edf4; border-radius: 8px; background: #fff; }
.me-add-row > div { display: grid; gap: 2px; min-width: 0; }
.me-add-row strong { color: #2d435a; font-size: 12px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.me-add-row small { color: #8797a8; font-size: 10.8px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.me-add-row .button { flex: none; }
.me-publish-panel { display: grid; gap: 9px; padding: 13px 14px; border: 1px solid #e4d6be; border-radius: 12px; background: #fffcf6; }
.me-publish-panel h4 { margin: 0; color: #694d16; font-size: 13px; }
.me-publish-panel p { margin: 0; color: #8a6f3f; font-size: 11.5px; line-height: 1.6; }
.me-publish-actions { display: flex; justify-content: flex-end; gap: 8px; }
.me-actions { display: flex; justify-content: flex-end; gap: 8px; padding-top: 4px; }
.button.danger-text { color: #a23a33; }
.me-confirm-overlay {
  position: fixed;
  inset: 0;
  z-index: 5000;
  display: grid;
  place-items: center;
  padding: 20px;
  background: rgba(26, 40, 58, 0.38);
  backdrop-filter: blur(2px);
}
.me-confirm-card {
  width: min(440px, 100%);
  display: grid;
  gap: 10px;
  padding: 20px 20px 18px;
  border-radius: 14px;
  background: #fff;
  box-shadow: 0 24px 60px rgba(20, 38, 60, 0.28);
}
.me-confirm-card h4 { margin: 0; color: #22384e; font-size: 16px; }
.me-confirm-card p { margin: 0; color: #5f7287; font-size: 12.5px; line-height: 1.65; }
.me-confirm-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 6px; flex-wrap: wrap; }
.me-discard-btn { color: #a23a33; }
.me-discard-btn:hover { border-color: #e3b6b2; background: #fff8f7; }
.me-confirm-fade-enter-active, .me-confirm-fade-leave-active { transition: opacity 0.16s ease; }
.me-confirm-fade-enter-from, .me-confirm-fade-leave-to { opacity: 0; }
@media (max-width: 640px) {
  .me-identity, .me-custom-grid { grid-template-columns: minmax(0, 1fr); }
  .me-image-head { flex-direction: column; }
  .me-entity-row { flex-wrap: wrap; }
  .me-entity-check { flex-basis: 100%; }
}
.me-flow-panel { gap: 10px; }
.me-flow-toolbar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.me-flow-tip { color: #6d7f92; font-size: 11.5px; line-height: 1.6; }
.me-flow-starters { display: flex; flex-wrap: wrap; gap: 8px; }
.me-flow-starters .button { display: inline-flex; align-items: center; gap: 5px; }
.me-flow-hint { margin: 0; color: #7c8c9e; font-size: 11.5px; line-height: 1.65; }
</style>
