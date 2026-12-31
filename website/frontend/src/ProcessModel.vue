<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  ArrowRight,
  ArrowUpRight,
  Building2,
  ChevronDown,
  ChevronRight,
  CircleAlert,
  Download,
  FileJson,
  Image as ImageIcon,
  FileSpreadsheet,
  Info,
  LayoutGrid,
  Layers,
  List,
  ListTree,
  Loader2,
  MapPin,
  Network,
  Pencil,
  Plus,
  RefreshCw,
  Route as RouteIcon,
  Search,
  TriangleAlert,
  Users,
  Workflow,
  X,
} from 'lucide-vue-next'
import { ApiError, api, download, errorText, sameId, segment, user, type Asset, type Data, type Draft } from './api'
import AttachmentImage from './AttachmentImage.vue'
import { businessTarget, draft } from './businessModel'
import {
  fetchDomainWorkspace,
  fetchDomainWorkspaceFallback,
  type DomainRecord,
} from './domainModel'
import BusinessMap from './BusinessMap.vue'
import { businessComponentByName } from './businessComponents'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import DomainContextDiagram from './DomainContextDiagram.vue'
import DomainErDiagram from './DomainErDiagram.vue'
import DomainValueStreamDiagram from './DomainValueStreamDiagram.vue'
import BpmnEditor from './BpmnEditor.vue'
import FieldEditor from './FieldEditor.vue'
import ModelBar from './ModelBar.vue'
import ModelAddDrawer, { type ModelAddOption } from './ModelAddDrawer.vue'
import ModelImportDrawer from './ModelImportDrawer.vue'
import ModelEditDrawer from './ModelEditDrawer.vue'
import ModelPdsList, { type PdsListRow } from './ModelPdsList.vue'
import ModelSearchWindow from './ModelSearchWindow.vue'
import ModelSelect from './ModelSelect.vue'
import ModelRowPreview from './ModelRowPreview.vue'
import ModelReferenceValue from './ModelReferenceValue.vue'
import PdsSection from './PdsSection.vue'
import ModelStandbyDrawer from './ModelStandbyDrawer.vue'
import { variantOfAsset, type ManualModel, type ProcessVariant } from './manualEdit'
import { PDS_SEARCH_FIELDS, matchesModelSearch, type SearchCondition } from './modelSearch'
import ProcessFlowViewer from './ProcessFlowViewer.vue'
import SourceSupplementDialog from './SourceSupplementDialog.vue'
import SourceDiagramImage from './SourceDiagramImage.vue'
import { assetFields } from './fields'
import { levelClass } from './levels'
import {
  loadSourceSupplements,
  persistSourceSupplements,
  type SourceSupplement,
  type SourceSupplementInput,
} from './sourceSupplements'
import {
  addProcessSourceVersion,
  createProcessSourceDiagram,
  fetchDiagramLedger,
  fetchProcessSourceVersions,
  migrateLocalSourceSupplement,
  renameProcessSourceDiagram,
  retireProcessSourceDiagram,
  structuralFlowToBpmn,
  uploadSourceImage,
  normalizeModelBpmn,
  type BpmnFlowDoc,
  type DiagramLedgerRow,
  type DiagramLedgerStatus,
  type ProcessSourceDocument,
  type ProcessSourceVersion,
  type SourceDiagramPayload,
} from './processSourceDiagrams'
import { importedFlow } from './bpmnLayout'
import { myDrafts } from './manualModeling'
import {
  SOURCE_VALIDATION_STORAGE_KEY,
  fingerprintFlow,
  loadValidationRecords,
  persistValidationRecords,
  validateSourceDiagramFlow,
  validationNeedsAttention,
  type DiagramValidationRecord,
  type DiagramValidationResult,
} from './sourceDiagramValidation'
import {
  clearLegacyProcessCache,
  isMissingEndpoint,
  legacyAsset,
  legacyScenario,
  legacyScenarios,
} from './processLegacy'
import {
  PROCESS_LEVEL_LABELS,
  buildAttrRows,
  buildStructuralFlow,
  compareOrderNo,
  csvCell,
  displayValue,
  firstText,
  flowNodeTypeLabel,
  levelOf,
  naturalSortAssets,
  safeFileName,
  type AttrRow,
  type FlowAnnotation,
  type FlowDoc,
  type FlowLane,
  type FlowNode,
  type ProcessDiagram,
  type ProcessScenarioDetail,
  type ProcessScenarioSummary,
  type ProcessScenariosPayload,
} from './processModel'

const props = withDefaults(defineProps<{
  baseline?: string
  editor?: boolean
  historical?: boolean
  refreshKey?: number
}>(), {
  baseline: '',
  editor: false,
  historical: false,
  refreshKey: 0,
})

const route = useRoute()
const router = useRouter()

const historicalView = computed(() => props.historical || Boolean(props.baseline))
const canEdit = computed(() => props.editor && !historicalView.value)
const cacheKey = computed(() => props.baseline || '')

const scenarioParam = computed(() => {
  if (typeof route.query.domain === 'string' && route.query.domain) return route.query.domain
  // 兼容旧链接中的 scenario 参数；新生成的地址统一使用 domain。
  return typeof route.query.scenario === 'string' ? route.query.scenario : ''
})
const processParam = computed(() => (typeof route.query.process === 'string' ? route.query.process : ''))
const viewParam = computed<'swimlane' | 'list'>(() => (route.query.view === 'list' ? 'list' : 'swimlane'))
const inWorkbench = computed(() => Boolean(scenarioParam.value))
type DomainPage = 'summary' | 'directory' | 'context' | 'value-stream' | 'er'
const domainPage = ref<DomainPage>(route.query.page === 'er' ? 'er' : 'summary')
const erFocusDiagramId = computed(() => typeof route.query.erDiagram === 'string' ? route.query.erDiagram : '')
const erFocusEntityId = computed(() => typeof route.query.erEntity === 'string' ? route.query.erEntity : '')
const erFocusObjectId = computed(() => typeof route.query.erObject === 'string' ? route.query.erObject : '')
const erFocusPageNo = computed(() => {
  const value = Number(route.query.erPage || 0)
  return Number.isFinite(value) && value > 0 ? value : 0
})

function setDomainPage(next: DomainPage) {
  domainPage.value = next
  if (next === 'er') {
    if (route.query.page === 'er') return
    void router.replace({ query: { ...route.query, page: 'er' } })
    return
  }
  if (route.query.page !== 'er' && !route.query.erDiagram && !route.query.erEntity && !route.query.erObject && !route.query.erPage) return
  const query = { ...route.query }
  delete query.page
  delete query.erDiagram
  delete query.erEntity
  delete query.erObject
  delete query.erPage
  void router.replace({ query })
}

function queryString(): string {
  return props.baseline ? `?baselineId=${encodeURIComponent(props.baseline)}` : ''
}

function isAbort(error: unknown): boolean {
  return (error instanceof DOMException && error.name === 'AbortError')
    || (error instanceof Error && error.name === 'AbortError')
}

/* ---------- 数据缓存与加载 ---------- */
const summaryCache = new Map<string, ProcessScenariosPayload>()
const detailCache = new Map<string, ProcessScenarioDetail>()
const diagramCache = new Map<string, ProcessSourceDocument[]>()
const fullCache = new Map<string, Asset>()
const domainCache = new Map<string, DomainRecord[]>()
type DomainContextAssets = { capabilities: Asset[]; stakeholders: Asset[]; events: Asset[] }
const contextCache = new Map<string, DomainContextAssets>()
const contextAssets = ref<DomainContextAssets | null>(null)
const contextBusy = ref(false)
const contextError = ref('')
const legacyKeys = new Set<string>()

const summary = ref<ProcessScenariosPayload | null>(null)
const summaryBusy = ref(false)
const summaryError = ref('')
const detail = ref<ProcessScenarioDetail | null>(null)
const detailBusy = ref(false)
const detailError = ref('')
const legacyMode = ref(false)
const domainRecords = ref<DomainRecord[]>([])
const domainRecordsBusy = ref(false)
const domainRecordsError = ref('')
const toolsRef = ref<InstanceType<typeof BusinessMap> | null>(null)
const domainToolBusy = ref(false)
const domainToolError = ref('')

// immediate watcher 会在 setup 期间执行，先声明其访问到的界面状态，避免 TDZ。
const diagramTab = ref<'source' | 'structural' | 'model' | ''>('')
const editError = ref('')
const previewOpen = ref(false)
const pendingRoleId = ref('')
const taskFilter = ref('')
const listQuery = ref('')
const listType = ref<'all' | 'L3' | 'L4' | 'ROLE'>('all')
const listStream = ref('')

let summaryAbort: AbortController | undefined
let detailAbort: AbortController | undefined
let diagramAbort: AbortController | undefined
let fullAbort: AbortController | undefined
let locateAbort: AbortController | undefined
let domainAbort: AbortController | undefined
let contextAbort: AbortController | undefined

const domainByName = computed(() => new Map(domainRecords.value.map((domain) => [domain.name, domain])))
function domainOf(topic: string | null | undefined): DomainRecord | undefined {
  return topic ? domainByName.value.get(topic) : undefined
}

async function loadDomainRecords(force = false) {
  const baseKey = cacheKey.value
  domainAbort?.abort()
  if (!force && domainCache.has(baseKey)) {
    domainRecords.value = domainCache.get(baseKey) || []
    domainRecordsBusy.value = false
    domainRecordsError.value = ''
    return
  }
  const controller = new AbortController()
  domainAbort = controller
  domainRecordsBusy.value = true
  domainRecordsError.value = ''
  try {
    let result
    try {
      result = await fetchDomainWorkspace(controller.signal, props.baseline)
    } catch (failure) {
      if (!(failure instanceof ApiError) || ![404, 405].includes(failure.status)) throw failure
      result = await fetchDomainWorkspaceFallback(controller.signal, props.baseline, force)
    }
    if (controller.signal.aborted) return
    domainCache.set(baseKey, result.domains || [])
    if (cacheKey.value === baseKey) domainRecords.value = result.domains || []
  } catch (failure) {
    if (controller.signal.aborted || isAbort(failure)) return
    if (domainAbort === controller) domainRecordsError.value = errorText(failure)
  } finally {
    if (domainAbort === controller) domainRecordsBusy.value = false
  }
}

async function loadContextAssets(force = false) {
  const baseKey = cacheKey.value
  if (!force && contextCache.has(baseKey)) {
    contextAssets.value = contextCache.get(baseKey)!
    contextBusy.value = false
    contextError.value = ''
    return
  }
  contextAbort?.abort()
  const controller = new AbortController()
  contextAbort = controller
  contextBusy.value = true
  contextError.value = ''
  if (!contextCache.has(baseKey)) contextAssets.value = null
  try {
    const baseline = props.baseline ? `&baselineId=${encodeURIComponent(props.baseline)}` : ''
    const fetchPage = (type: string, page: number) => api<{ items: Asset[]; total: number }>(
      `/modeling/assets?domain=BUSINESS&types=${encodeURIComponent(type)}&page=${page}&pageSize=200${baseline}`,
      { signal: controller.signal, timeout: 60000 },
    )
    const [capabilityFirst, stakeholderFirst, eventFirst] = await Promise.all([
      fetchPage('CAPABILITY', 1),
      fetchPage('STAKEHOLDER', 1),
      fetchPage('BUSINESS_EVENT', 1),
    ])
    const remaining = async (type: string, first: { items: Asset[]; total: number }) => {
      const pages = Math.max(0, Math.ceil(first.total / 200) - 1)
      if (!pages) return []
      const results = await Promise.all(Array.from({ length: pages }, (_, index) => fetchPage(type, index + 2)))
      return results.flatMap((result) => result.items || [])
    }
    const [capabilityRest, stakeholderRest, eventRest] = await Promise.all([
      remaining('CAPABILITY', capabilityFirst),
      remaining('STAKEHOLDER', stakeholderFirst),
      remaining('BUSINESS_EVENT', eventFirst),
    ])
    if (controller.signal.aborted) return
    const data: DomainContextAssets = {
      capabilities: [...(capabilityFirst.items || []), ...capabilityRest].filter((item) => item.type === 'CAPABILITY'),
      stakeholders: [...(stakeholderFirst.items || []), ...stakeholderRest].filter((item) => item.type === 'STAKEHOLDER'),
      events: [...(eventFirst.items || []), ...eventRest].filter((item) => item.type === 'BUSINESS_EVENT'),
    }
    contextCache.set(baseKey, data)
    if (cacheKey.value === baseKey) contextAssets.value = data
  } catch (failure) {
    if (controller.signal.aborted || isAbort(failure)) return
    if (contextAbort === controller) contextError.value = errorText(failure)
  } finally {
    if (contextAbort === controller) contextBusy.value = false
  }
}

function markLegacy(baseKey: string) {
  legacyKeys.add(baseKey)
  if (cacheKey.value === baseKey) legacyMode.value = true
}

async function loadSummary(force = false) {
  const baseKey = cacheKey.value
  summaryAbort?.abort()
  if (!force && summaryCache.has(baseKey)) {
    summary.value = summaryCache.get(baseKey)!
    summaryBusy.value = false
    summaryError.value = ''
    legacyMode.value = legacyKeys.has(baseKey)
    return
  }
  const controller = new AbortController()
  summaryAbort = controller
  summaryBusy.value = true
  summaryError.value = ''
  try {
    const result = await api<ProcessScenariosPayload>(`/modeling/process/scenarios${queryString()}`, { signal: controller.signal })
    if (controller.signal.aborted) return
    summaryCache.set(baseKey, result)
    legacyKeys.delete(baseKey)
    if (cacheKey.value === baseKey) {
      summary.value = result
      legacyMode.value = false
    }
  } catch (error) {
    if (controller.signal.aborted || isAbort(error)) return
    if (!isMissingEndpoint(error)) {
      if (summaryAbort === controller) summaryError.value = errorText(error)
      return
    }
    try {
      const result = await legacyScenarios(baseKey)
      if (controller.signal.aborted) return
      summaryCache.set(baseKey, result)
      markLegacy(baseKey)
      if (cacheKey.value === baseKey) summary.value = result
    } catch (legacyError) {
      if (controller.signal.aborted || isAbort(legacyError)) return
      if (summaryAbort === controller) summaryError.value = errorText(legacyError)
    }
  } finally {
    if (summaryAbort === controller) summaryBusy.value = false
  }
}

async function loadScenario(topic: string, force = false) {
  const safeTopic = topic.trim()
  if (!safeTopic) {
    detail.value = null
    detailBusy.value = false
    detailError.value = ''
    return
  }
  const baseKey = cacheKey.value
  const key = `${baseKey}|${safeTopic}`
  detailAbort?.abort()
  if (!force && detailCache.has(key)) {
    detail.value = detailCache.get(key)!
    detailBusy.value = false
    detailError.value = ''
    return
  }
  const controller = new AbortController()
  detailAbort = controller
  detailBusy.value = true
  detailError.value = ''
  if (!detailCache.has(key)) detail.value = null
  try {
    const result = await api<ProcessScenarioDetail>(
      `/modeling/process/scenarios/${segment(safeTopic)}${queryString()}`,
      { signal: controller.signal },
    )
    if (controller.signal.aborted) return
    detailCache.set(key, result)
    if (scenarioParam.value === safeTopic && cacheKey.value === baseKey) detail.value = result
  } catch (error) {
    if (controller.signal.aborted || isAbort(error)) return
    if (!(legacyMode.value || isMissingEndpoint(error))) {
      if (detailAbort === controller) detailError.value = errorText(error)
      return
    }
    try {
      const result = await legacyScenario(safeTopic, baseKey, controller.signal)
      if (controller.signal.aborted) return
      for (const [id, rows] of result.diagramsByActivity) {
        diagramCache.set(`${baseKey}|${id}`, rows)
      }
      markLegacy(baseKey)
      detailCache.set(key, result.detail)
      if (scenarioParam.value === safeTopic && cacheKey.value === baseKey) detail.value = result.detail
    } catch (legacyError) {
      if (controller.signal.aborted || isAbort(legacyError)) return
      if (detailAbort === controller) detailError.value = errorText(legacyError)
    }
  } finally {
    if (detailAbort === controller) detailBusy.value = false
  }
}

/* ---------- 查询参数同步 ---------- */
function syncQuery(next: { scenario?: string; process?: string; view?: 'swimlane' | 'list' }) {
  const query: Record<string, string> = { tab: 'process' }
  if (next.scenario) query.domain = next.scenario
  if (next.process) query.process = next.process
  if (next.scenario && next.view) query.view = next.view
  void router.replace({ query })
}

function enterScenario(topic: string) {
  if (!topic) return
  previewOpen.value = false
  locateError.value = ''
  domainPage.value = 'summary'
  syncQuery({ scenario: topic, view: viewParam.value })
}

function backToOverview() {
  previewOpen.value = false
  locateError.value = ''
  syncQuery({})
}

function setView(next: 'swimlane' | 'list') {
  if (!scenarioParam.value || viewParam.value === next) return
  syncQuery({ scenario: scenarioParam.value, process: processParam.value || undefined, view: next })
}

function onSwitchScenario(value: string | number | boolean) {
  const topic = String(value ?? '')
  if (!topic || topic === scenarioParam.value) return
  previewOpen.value = false
  locateError.value = ''
  syncQuery({ scenario: topic, view: viewParam.value })
}

function chooseNode(asset: Asset, view: 'swimlane' | 'list' = viewParam.value) {
  if (!asset || asset.attributes?.synthetic) return
  const id = String(asset.id)
  if (scenarioParam.value && processParam.value === id && viewParam.value === view) return
  if (!scenarioParam.value) return
  syncQuery({ scenario: scenarioParam.value, process: id, view })
}

/* ---------- 加载器：重试与刷新 ---------- */
const diagrams = ref<ProcessSourceDocument[]>([])
const diagramBusy = ref(false)
const diagramError = ref('')
const diagramForId = ref('')

const fullAsset = ref<Asset | null>(null)
const fullBusy = ref(false)
const fullError = ref('')
const fullForId = ref('')
const modelDraft = ref<Draft | null>(null)

function resetDiagramState() {
  diagramAbort?.abort()
  diagramBusy.value = false
  diagramError.value = ''
  diagrams.value = []
  diagramForId.value = ''
}

function resetFullState() {
  fullAbort?.abort()
  fullBusy.value = false
  fullError.value = ''
  fullAsset.value = null
  fullForId.value = ''
  modelDraft.value = null
}

function resetTransientState() {
  resetDiagramState()
  resetFullState()
  diagramTab.value = ''
  editError.value = ''
  previewOpen.value = false
}

async function loadDiagrams(activity: Asset) {
  const id = String(activity.id)
  const baseKey = cacheKey.value
  const key = `${baseKey}|${id}`
  diagramAbort?.abort()
  diagramForId.value = id
  diagramError.value = ''
  if (diagramCache.has(key)) {
    const cached = diagramCache.get(key)!
    diagrams.value = cached
    recordDiagramsValidation(activity, cached)
    diagramBusy.value = false
    return
  }
  const controller = new AbortController()
  diagramAbort = controller
  diagramBusy.value = true
  diagrams.value = []
  try {
    const rows = await api<ProcessSourceDocument[]>(`/modeling/assets/${segment(id)}/process-diagrams`, { signal: controller.signal })
    if (controller.signal.aborted) return
    const sorted = (Array.isArray(rows) ? [...rows] : []).sort((a, b) => {
      const pageDiff = Number(a.slideNo ?? 0) - Number(b.slideNo ?? 0)
      return pageDiff !== 0 ? pageDiff : String(a.id).localeCompare(String(b.id))
    })
    diagramCache.set(key, sorted)
    recordDiagramsValidation(activity, sorted)
    if (diagramForId.value === id && cacheKey.value === baseKey) diagrams.value = sorted
  } catch (error) {
    if (controller.signal.aborted || isAbort(error)) return
    if (diagramAbort === controller && diagramForId.value === id) diagramError.value = errorText(error)
  } finally {
    if (diagramAbort === controller) diagramBusy.value = false
  }
}

async function loadFull(asset: Asset, force = false): Promise<Asset | null> {
  const id = String(asset.id)
  const baseKey = cacheKey.value
  const key = `${baseKey}|${id}`
  if (!force && fullCache.has(key)) {
    const cached = fullCache.get(key)!
    fullForId.value = id
    fullBusy.value = false
    fullError.value = ''
    fullAsset.value = cached
    return cached
  }
  fullAbort?.abort()
  const controller = new AbortController()
  fullAbort = controller
  fullForId.value = id
  fullBusy.value = true
  fullError.value = ''
  fullAsset.value = null
  try {
    let result: Asset
    try {
      result = await api<Asset>(`/modeling/process/assets/${segment(id)}${queryString()}`, { signal: controller.signal })
    } catch (error) {
      if (controller.signal.aborted || isAbort(error)) return null
      if (!(legacyMode.value || isMissingEndpoint(error))) throw error
      result = await legacyAsset(baseKey, id, controller.signal)
      if (controller.signal.aborted) return null
      markLegacy(baseKey)
    }
    fullCache.set(key, result)
    if (fullForId.value === id && cacheKey.value === baseKey) fullAsset.value = result
    return result
  } catch (error) {
    if (controller.signal.aborted || isAbort(error)) return null
    if (fullAbort === controller && fullForId.value === id) fullError.value = errorText(error)
    return null
  } finally {
    if (fullAbort === controller) fullBusy.value = false
  }
}

function retryDiagrams() {
  const activity = selectedActivity.value
  if (!activity) return
  diagramCache.delete(`${cacheKey.value}|${activity.id}`)
  diagramForId.value = ''
  void loadDiagrams(activity)
}

function retryFull(asset: Asset | null) {
  if (!asset) return
  void loadFull(asset, true)
}

/* ---------- 基线 / 领域 / 刷新监听 ---------- */
watch(() => props.baseline, (value, previous) => {
  summaryAbort?.abort()
  detailAbort?.abort()
  contextAbort?.abort()
  resetTransientState()
  summaryBusy.value = false
  detailBusy.value = false
  summaryError.value = ''
  detailError.value = ''
  detail.value = null
  summary.value = summaryCache.get(value || '') || null
  contextAssets.value = contextCache.get(value || '') || null
  contextBusy.value = false
  contextError.value = ''
  legacyMode.value = legacyKeys.has(value || '')
  if (previous !== undefined) {
    pendingRoleId.value = ''
    if (scenarioParam.value) void loadScenario(scenarioParam.value)
  }
  void loadSummary(false)
  void loadDomainRecords(false)
}, { immediate: true })

watch([scenarioParam, domainPage, () => props.baseline], ([topic, page]) => {
  if (!topic || page !== 'context' || contextBusy.value) return
  void loadContextAssets()
}, { immediate: true })

watch(scenarioParam, (topic, previous) => {
  if (previous !== undefined && previous !== topic) {
    previewOpen.value = false
    listQuery.value = ''
    listType.value = 'all'
    listStream.value = ''
    taskFilter.value = ''
    editError.value = ''
    resetTransientState()
  }
  if (!topic) {
    detailAbort?.abort()
    detailBusy.value = false
    detailError.value = ''
    detail.value = null
    return
  }
  void loadScenario(topic)
}, { immediate: true })

watch(() => props.refreshKey, (value, previous) => {
  if (value === previous) return
  const baseKey = cacheKey.value
  summaryCache.delete(baseKey)
  domainCache.delete(baseKey)
  contextCache.delete(baseKey)
  contextAssets.value = null
  contextAbort?.abort()
  contextBusy.value = false
  contextError.value = ''
  legacyKeys.delete(baseKey)
  clearLegacyProcessCache(baseKey)
  const prefix = `${baseKey}|`
  for (const map of [detailCache, diagramCache, fullCache] as Map<string, unknown>[]) {
    for (const key of [...map.keys()]) {
      if (key.startsWith(prefix)) map.delete(key)
    }
  }
  resetTransientState()
  domainToolError.value = ''
  void loadSummary(true)
  void loadDomainRecords(true)
  if (scenarioParam.value) void loadScenario(scenarioParam.value, true)
  if (scenarioParam.value && domainPage.value === 'context') void loadContextAssets(true)
})

onBeforeUnmount(() => {
  summaryAbort?.abort()
  detailAbort?.abort()
  diagramAbort?.abort()
  fullAbort?.abort()
  locateAbort?.abort()
  domainAbort?.abort()
  contextAbort?.abort()
  if (groupSwitchTimer != null) window.clearTimeout(groupSwitchTimer)
})

/* ---------- 领域定位（/business?asset=...） ---------- */
const locateBusy = ref(false)
const locateError = ref('')
let lastLocated = ''

async function locateAsset(assetId: string) {
  locateAbort?.abort()
  const controller = new AbortController()
  locateAbort = controller
  locateBusy.value = true
  locateError.value = ''
  const baseKey = cacheKey.value
  try {
    let asset: Asset
    try {
      asset = await api<Asset>(`/modeling/process/assets/${segment(assetId)}${queryString()}`, { signal: controller.signal })
    } catch (error) {
      if (controller.signal.aborted || isAbort(error)) return
      if (!(legacyMode.value || isMissingEndpoint(error))) throw error
      asset = await legacyAsset(baseKey, assetId, controller.signal)
      if (controller.signal.aborted) return
      markLegacy(baseKey)
    }
    const topic = firstText(asset.attributes?.topic)
    if (!topic) {
      locateError.value = '该流程资产未归属到任何业务领域，无法在流程模型中定位。'
      return
    }
    if (asset.type === 'PROCESS') {
      const level = levelOf(asset)
      if (level === 'L2' || level === 'L3' || level === 'L4') {
        previewOpen.value = false
        locateError.value = ''
        domainPage.value = 'directory'
        syncQuery({ scenario: topic, process: String(asset.id), view: viewParam.value })
      } else {
        syncQuery({ scenario: topic, view: viewParam.value })
      }
      return
    }
    syncQuery({ scenario: topic, view: viewParam.value })
    if (asset.type === 'BUSINESS_ROLE') pendingRoleId.value = String(asset.id)
  } catch (error) {
    if (controller.signal.aborted || isAbort(error)) return
    locateError.value = errorText(error)
  } finally {
    if (locateAbort === controller) locateBusy.value = false
  }
}

watch([() => route.query.asset, () => props.baseline], ([rawAsset]) => {
  if (typeof rawAsset !== 'string' || !rawAsset.trim()) return
  const assetId = rawAsset.trim()
  const stamp = `${props.baseline}|${assetId}`
  if (stamp === lastLocated) return
  lastLocated = stamp
  void locateAsset(assetId)
}, { immediate: true })

watch(() => detail.value, (value) => {
  if (!value || !pendingRoleId.value) return
  const id = pendingRoleId.value
  pendingRoleId.value = ''
  const role = value.roles.find((item) => sameId(item.id, id))
  if (role) openAssetPreview(role)
})

/* ---------- 人工源图：服务端文档与版本，浏览器仅保留一次性迁移来源 ---------- */
const effectiveSourceDocuments = computed(() => diagrams.value.filter((row) => row.effective !== false))
const sourceFlowDocuments = computed(() => effectiveSourceDocuments.value.filter(
  (row) => row.contentKind !== 'IMAGE' && Boolean(row.flow),
))
const sourceImageDocuments = computed(() => effectiveSourceDocuments.value.filter(
  (row) => row.contentKind === 'IMAGE' || (!row.flow && Boolean(row.attachmentId)),
))
function sourceDocOf(id: string): ProcessSourceDocument | undefined {
  return diagrams.value.find((row) => String(row.id) === String(id))
}
function sourceOriginLabel(row: ProcessSourceDocument): string {
  if (row.origin === 'IMPORTED') return '导入源图（只读）'
  if (row.origin === 'UPLOAD') return '人工上传源图'
  if (row.origin === 'DRAW') return '人工绘制源图'
  return '人工源图'
}
function asFlowDiagram(row: ProcessSourceDocument): ProcessDiagram {
  return {
    id: row.id,
    title: row.title,
    topic: row.topic || undefined,
    sourceFileId: row.sourceFileId,
    sourceFileName: row.sourceFileName || row.fileName || undefined,
    relativePath: row.relativePath,
    slideNo: row.slideNo,
    pageKind: row.pageKind,
    width: typeof row.width === 'number' ? row.width : undefined,
    height: typeof row.height === 'number' ? row.height : undefined,
    updatedAt: row.updatedAt,
    flow: (row.flow || { width: 920, height: 120, lanes: [], nodes: [], edges: [] }) as FlowDoc,
  }
}
function sourceVersionKindLabel(kind?: string): string {
  return kind === 'IMAGE' ? '图片' : '流程图'
}

/* ---------- 源泳道图完整校验记录（服务端源图的本机校验缓存与忽略状态） ---------- */
const validationRecords = ref<DiagramValidationRecord[]>(loadValidationRecords())
const validationRecordByDiagram = computed(() => new Map(validationRecords.value.map((row) => [String(row.diagramId), row])))
const activeValidationByActivity = computed(() => {
  const map = new Map<string, DiagramValidationRecord[]>()
  for (const record of validationRecords.value) {
    if (!validationNeedsAttention(record)) continue
    const id = String(record.activityId)
    if (!map.has(id)) map.set(id, [])
    map.get(id)!.push(record)
  }
  return map
})
const activeValidationByTopic = computed(() => {
  const map = new Map<string, number>()
  for (const record of validationRecords.value) {
    if (!validationNeedsAttention(record)) continue
    const topic = String(record.topic || '')
    if (!topic) continue
    map.set(topic, (map.get(topic) || 0) + 1)
  }
  return map
})
function activityWarningRecords(activity: Asset | null | undefined): DiagramValidationRecord[] {
  return activity ? activeValidationByActivity.value.get(String(activity.id)) || [] : []
}
function activityWarningCount(activity: Asset | null | undefined): number {
  return activityWarningRecords(activity).length
}
function topicWarningCount(topic: string | null | undefined): number {
  return topic ? activeValidationByTopic.value.get(topic) || 0 : 0
}

const sourceDialogOpen = ref(false)
const sourceDialogActivity = ref<Asset | null>(null)
const sourceDialogExisting = ref<ProcessSourceDocument | null>(null)
const sourceDialogError = ref('')
const sourceDialogBusy = ref(false)
const sourceDialogSeedFlow = ref<FlowDoc | null>(null)
const sourceDialogSeedTitle = ref('')
const sourceDialogInitialTab = ref<'upload' | 'draw' | undefined>(undefined)
const sourceDialogReplacesId = ref('')

interface SourceDialogOpenOptions {
  existing?: ProcessSourceDocument | null
  seedFlow?: FlowDoc | null
  seedTitle?: string
  initialTab?: 'upload' | 'draw'
  replacesDiagramId?: string
}

function openSourceSupplement(activity?: Asset | null, options: SourceDialogOpenOptions = {}) {
  const target = activity || selectedActivity.value
  if (!target || historicalView.value) return
  sourceDialogActivity.value = target
  sourceDialogExisting.value = options.existing || null
  sourceDialogReplacesId.value = options.replacesDiagramId || options.existing?.replacesImportId || ''
  sourceDialogSeedFlow.value = options.seedFlow || null
  sourceDialogSeedTitle.value = options.seedTitle || ''
  sourceDialogInitialTab.value = options.initialTab
  sourceDialogError.value = ''
  sourceDialogOpen.value = true
}

async function refreshAfterSourceChanges(activityId?: string) {
  const baseKey = cacheKey.value
  summaryCache.delete(baseKey)
  const topic = scenarioParam.value
  if (topic) detailCache.delete(`${baseKey}|${topic}`)
  const targetId = activityId || (selectedActivity.value ? String(selectedActivity.value.id) : '')
  if (targetId) diagramCache.delete(`${baseKey}|${targetId}`)
  diagramForId.value = ''
  if (topic) await loadScenario(topic, true)
  await loadSummary(true)
  const target = targetId ? activityById.value.get(targetId) : null
  if (target && selectedActivity.value && String(selectedActivity.value.id) === targetId) {
    await loadDiagrams(target)
  }
}

async function saveSourceSupplement(input: SourceSupplementInput) {
  const activity = sourceDialogActivity.value
  if (!activity || sourceDialogBusy.value) return
  const existing = sourceDialogExisting.value
  const finalTitle = String(input.title || '').trim() || `${activity.name} · 源泳道图`
  sourceDialogBusy.value = true
  try {
    if (!existing) {
      let payload: SourceDiagramPayload
      if (input.kind === 'image') {
        if (!input.dataUrl) throw new Error('请先选择要上传的源泳道图图片。')
        const uploaded = await uploadSourceImage(input.dataUrl, input.fileName || '源泳道图.png')
        payload = {
          title: finalTitle,
          mode: 'upload',
          kind: 'image',
          attachmentId: uploaded.attachmentId,
          fileName: uploaded.fileName,
          width: uploaded.width,
          height: uploaded.height,
          replacesImportId: sourceDialogReplacesId.value || undefined,
        }
      } else {
        payload = {
          title: finalTitle,
          mode: input.mode,
          kind: 'flow',
          flow: input.flow,
          fileName: input.fileName || (input.mode === 'draw' ? '直接绘制' : '上传源泳道图.json'),
          replacesImportId: sourceDialogReplacesId.value || undefined,
        }
      }
      await createProcessSourceDiagram(String(activity.id), payload)
    } else {
      if (finalTitle !== String(existing.title || '')) {
        await renameProcessSourceDiagram(existing.id, finalTitle)
      }
      if (input.kind === 'image' && input.dataUrl) {
        const uploaded = await uploadSourceImage(input.dataUrl, input.fileName || '源泳道图.png')
        await addProcessSourceVersion(existing.id, {
          mode: 'upload',
          kind: 'image',
          attachmentId: uploaded.attachmentId,
          fileName: uploaded.fileName,
          width: uploaded.width,
          height: uploaded.height,
        })
      } else if (input.kind === 'flow') {
        const sameFlow = existing.contentKind === 'FLOW'
          && JSON.stringify(existing.flow || null) === JSON.stringify(input.flow || null)
        if (!sameFlow) {
          await addProcessSourceVersion(existing.id, {
            mode: input.mode,
            kind: 'flow',
            flow: input.flow,
            fileName: input.fileName || (input.mode === 'draw' ? '直接绘制' : '上传源泳道图.json'),
          })
        }
      }
    }
    sourceDialogExisting.value = null
    sourceDialogError.value = ''
    sourceDialogOpen.value = false
    sourceVersions.value = {}
    sourceVersionOpenId.value = ''
    diagramTab.value = 'source'
    await refreshAfterSourceChanges(String(activity.id))
  } catch (error) {
    sourceDialogError.value = errorText(error)
  } finally {
    sourceDialogBusy.value = false
  }
}

async function removeSourceSupplement() {
  const activity = sourceDialogActivity.value
  const existing = sourceDialogExisting.value
  if (!activity || !existing) {
    sourceDialogOpen.value = false
    return
  }
  if (sourceDialogBusy.value) return
  sourceDialogBusy.value = true
  try {
    await retireProcessSourceDiagram(existing.id)
    sourceDialogExisting.value = null
    sourceDialogError.value = ''
    sourceDialogOpen.value = false
    sourceVersions.value = {}
    sourceVersionOpenId.value = ''
    diagramTab.value = 'source'
    await refreshAfterSourceChanges(String(activity.id))
  } catch (error) {
    sourceDialogError.value = errorText(error)
  } finally {
    sourceDialogBusy.value = false
  }
}

function onSourceSupplementsStorage(event: StorageEvent) {
  if (event.key === SOURCE_VALIDATION_STORAGE_KEY) validationRecords.value = loadValidationRecords()
}
onMounted(() => window.addEventListener('storage', onSourceSupplementsStorage))
onBeforeUnmount(() => window.removeEventListener('storage', onSourceSupplementsStorage))

/* ---------- 旧浏览器本地补充源图一次性迁移 ---------- */
const sourceMigrationNotice = ref('')
let sourceMigrationRunning = false
async function migrateLegacyLocalSupplements() {
  if (sourceMigrationRunning || historicalView.value || !canEdit.value) return
  if (!user.value || !['ADMIN', 'DESIGNER'].includes(String(user.value.role || ''))) return
  const local: SourceSupplement[] = loadSourceSupplements()
  if (!local.length) return
  sourceMigrationRunning = true
  let migrated = 0
  let failed = 0
  const remaining = [...local]
  for (const record of local) {
    try {
      await migrateLocalSourceSupplement(record)
      const index = remaining.findIndex((row) => row.id === record.id)
      if (index >= 0) remaining.splice(index, 1)
      try {
        persistSourceSupplements(remaining)
      } catch {
        // 服务端已按 legacyLocalId 去重；本地删除失败时下次迁移不会产生重复记录。
      }
      migrated += 1
    } catch {
      failed += 1
    }
  }
  sourceMigrationRunning = false
  if (migrated) {
    sourceMigrationNotice.value = failed
      ? `已将 ${migrated} 条浏览器本地源图迁移到服务端；${failed} 条迁移失败，仍保留在本机。`
      : `已将 ${migrated} 条浏览器本地源图迁移到服务端。`
    await refreshAfterSourceChanges()
  } else if (failed) {
    sourceMigrationNotice.value = `${failed} 条浏览器本地源图迁移失败，已保留在本机，稍后可重试。`
  }
}
watch(
  [() => user.value?.role, canEdit, () => summary.value?.baselineId],
  () => { void migrateLegacyLocalSupplements() },
  { immediate: true },
)

/* ---------- 数据派生 ---------- */
const scenarios = computed<ProcessScenarioSummary[]>(() => summary.value?.scenarios || [])
const totals = computed(() => summary.value?.totals || null)
const streamList = computed(() => detail.value?.valueStreams || [])
const listStreamFilterOptions = computed(() => [
  { value: '', label: '全部价值流' },
  ...streamList.value.map((stream) => ({ value: String(stream.id), label: stream.name })),
])
const activityList = computed(() => detail.value?.activities || [])
const taskList = computed(() => detail.value?.tasks || [])
const roleList = computed(() => detail.value?.roles || [])

const streamById = computed(() => new Map(streamList.value.map((item) => [String(item.id), item])))
const activityById = computed(() => new Map(activityList.value.map((item) => [String(item.id), item])))

const tasksByActivity = computed(() => {
  const map = new Map<string, Asset[]>()
  for (const task of taskList.value) {
    const parentId = String(task.attributes?.parentId ?? '')
    if (!map.has(parentId)) map.set(parentId, [])
    map.get(parentId)!.push(task)
  }
  return map
})

const activitiesByStream = computed(() => {
  const map = new Map<string, Asset[]>()
  for (const activity of activityList.value) {
    let streamId = String(activity.attributes?.valueStreamId ?? '')
    if (!streamById.value.has(streamId)) {
      const byName = streamList.value.find((stream) => stream.name === String(activity.attributes?.valueStreamName || ''))
      streamId = byName ? String(byName.id) : ''
    }
    if (!map.has(streamId)) map.set(streamId, [])
    map.get(streamId)!.push(activity)
  }
  return map
})

const scenarioTitle = computed(() => detail.value?.topic || scenarioParam.value)
const currentDomain = computed(() => domainOf(scenarioTitle.value))
const contextDomainName = computed(() => currentDomain.value?.name || scenarioTitle.value)
function inContextDomain(asset: Asset): boolean {
  return String(asset.attributes?.domainName ?? '').trim() === contextDomainName.value
}
const contextCapabilities = computed(() => (contextAssets.value?.capabilities || []).filter(inContextDomain))
const contextStakeholders = computed(() => (contextAssets.value?.stakeholders || []).filter(inContextDomain))
const contextEvents = computed(() => (contextAssets.value?.events || []).filter(inContextDomain))
const splitDomainValues = (value?: string) => Array.from(new Set(String(value || '')
  .split(/[、；;，,\n]+/).map((part) => part.trim()).filter(Boolean)))
const currentDomainRoles = computed(() => splitDomainValues(currentDomain.value?.executiveRole))
const currentDomainSystems = computed(() => splitDomainValues(currentDomain.value?.systems))
const currentDomainDepartments = computed(() => splitDomainValues(currentDomain.value?.departments))
const domainRoleByName = computed(() => new Map((detail.value?.roles || []).map((role) => [role.name, role])))
const scenarioOrder = computed(() => detail.value?.order || scenarios.value.find((item) => item.topic === scenarioParam.value)?.order || '')
const activeScenarioSummary = computed(() => scenarios.value.find((item) => item.topic === scenarioParam.value) || null)

const sourceAvailable = computed(() => Boolean(detail.value?.current && detail.value?.diagram?.available))

function syntheticAsset(id: string, name: string, level: string, processKind: string): Asset {
  const topic = detail.value?.topic || scenarioParam.value
  return {
    id,
    code: id,
    name,
    domain: 'BUSINESS',
    type: 'PROCESS',
    status: 'ACTIVE',
    version: 1,
    orgId: '',
    attributes: { topic, level, processKind, synthetic: true, orderNo: '' },
  }
}

const SYNTHETIC_STREAM_ID = '__process_unassigned_stream__'
const SYNTHETIC_ACTIVITY_ID = '__process_unassigned_activity__'

const treeRows = computed<DirRow[]>(() => {
  const data = detail.value
  if (!data) return []
  const rows: DirRow[] = []
  const push = (asset: Asset, depth: number): number => {
    rows.push({ a: asset, depth, count: 0, end: 0 })
    return rows.length - 1
  }
  const close = (start: number, count: number) => {
    rows[start].count = count
    rows[start].end = rows.length
  }
  const byStream = new Map<string, Asset[]>()
  const orphanActivities: Asset[] = []
  for (const activity of data.activities) {
    let streamId = String(activity.attributes?.valueStreamId ?? '')
    if (!streamById.value.has(streamId)) {
      const byName = streamList.value.find((stream) => stream.name === String(activity.attributes?.valueStreamName || ''))
      streamId = byName ? String(byName.id) : ''
    }
    if (!streamId) {
      orphanActivities.push(activity)
      continue
    }
    if (!byStream.has(streamId)) byStream.set(streamId, [])
    byStream.get(streamId)!.push(activity)
  }
  const assignedTaskIds = new Set<string>()
  for (const activity of data.activities) {
    for (const task of tasksByActivity.value.get(String(activity.id)) || []) assignedTaskIds.add(String(task.id))
  }
  const orphanTasks = data.tasks.filter((task) => !assignedTaskIds.has(String(task.id)))

  const addActivity = (activity: Asset, depth: number) => {
    const start = push(activity, depth)
    const tasks = tasksByActivity.value.get(String(activity.id)) || []
    for (const task of tasks) push(task, depth + 1)
    close(start, tasks.length)
  }

  for (const stream of data.valueStreams) {
    const start = push(stream, 0)
    const activities = byStream.get(String(stream.id)) || []
    for (const activity of activities) addActivity(activity, 1)
    close(start, activities.length)
  }
  if (orphanActivities.length || orphanTasks.length) {
    const syntheticStream = syntheticAsset(SYNTHETIC_STREAM_ID, '未归属流程节点', 'L2', 'VALUE_STREAM')
    const start = push(syntheticStream, 0)
    let children = 0
    for (const activity of orphanActivities) {
      addActivity(activity, 1)
      children += 1
    }
    if (orphanTasks.length) {
      const syntheticActivity = syntheticAsset(SYNTHETIC_ACTIVITY_ID, '未归属活动', 'L3', 'ACTIVITY')
      const activityStart = push(syntheticActivity, 1)
      for (const task of orphanTasks) push(task, 2)
      close(activityStart, orphanTasks.length)
      children += 1
    }
    close(start, children)
  }
  return rows
})

const allTreeAssets = computed(() => treeRows.value.map((row) => row.a))
const treeTotal = computed(() => allTreeAssets.value.length)

const selectedAsset = computed<Asset | null>(() => {
  const data = detail.value
  if (!data) return null
  const key = processParam.value
  if (key) {
    const exact = allTreeAssets.value.find((item) => String(item.id) === key)
    if (exact) return exact
    const byCode = allTreeAssets.value.find((item) => item.code === key)
    if (byCode) return byCode
  }
  return data.valueStreams[0] || data.activities[0] || data.tasks[0] || null
})

const selectedKey = computed(() => (selectedAsset.value ? String(selectedAsset.value.id) : ''))
const selectedLevel = computed(() => levelOf(selectedAsset.value))

const selectedActivity = computed<Asset | null>(() => {
  const asset = selectedAsset.value
  return asset && asset.type === 'PROCESS' && levelOf(asset) === 'L3' ? asset : null
})

const selectedTask = computed<Asset | null>(() => {
  const asset = selectedAsset.value
  return asset && asset.type === 'PROCESS' && levelOf(asset) === 'L4' ? asset : null
})

function activityParentOf(task: Asset | null): Asset | null {
  if (!task) return null
  const parentId = String(task.attributes?.parentId ?? '')
  if (parentId && activityById.value.has(parentId)) return activityById.value.get(parentId)!
  const order = String(task.attributes?.orderNo ?? '')
  const cut = order.lastIndexOf('-')
  if (cut > 0) {
    const parentOrder = order.slice(0, cut)
    return activityList.value.find((activity) => String(activity.attributes?.orderNo || '') === parentOrder) || null
  }
  return null
}

const taskActivity = computed<Asset | null>(() => activityParentOf(selectedTask.value))

const selectedStream = computed<Asset | null>(() => {
  const asset = selectedAsset.value
  if (!asset) return null
  if (levelOf(asset) === 'L2') return asset
  let activity: Asset | null = null
  if (levelOf(asset) === 'L3') activity = asset
  else if (levelOf(asset) === 'L4') activity = taskActivity.value
  if (!activity) return null
  const streamId = String(activity.attributes?.valueStreamId ?? '')
  return streamById.value.get(streamId)
    || streamList.value.find((stream) => stream.name === String(activity?.attributes?.valueStreamName || ''))
    || null
})

const taskStream = computed<Asset | null>(() => {
  const activity = taskActivity.value
  if (!activity) return null
  const streamId = String(activity.attributes?.valueStreamId ?? '')
  return streamById.value.get(streamId)
    || streamList.value.find((stream) => stream.name === String(activity.attributes?.valueStreamName || ''))
    || null
})

const siblingTasks = computed(() => {
  const activity = taskActivity.value
  if (!activity) return []
  return naturalSortAssets(tasksByActivity.value.get(String(activity.id)) || [])
})

const selectedActivityTasks = computed(() => {
  const activity = selectedActivity.value
  if (!activity) return []
  return naturalSortAssets(tasksByActivity.value.get(String(activity.id)) || [])
})

const streamActivities = computed(() => {
  const stream = selectedStream.value
  if (!stream || selectedLevel.value !== 'L2') return []
  return naturalSortAssets(activitiesByStream.value.get(String(stream.id)) || [])
})

function serverDiagramCountOf(asset: Asset | null | undefined): number {
  const count = Number(asset?.attributes?.diagramCount ?? 0)
  return Number.isFinite(count) && count > 0 ? count : 0
}

function diagramCountOf(asset: Asset | null | undefined): number {
  return serverDiagramCountOf(asset)
}

const selectedActivityDiagramCount = computed(() => diagramCountOf(selectedActivity.value))
const detailCoveredCount = computed(() => activityList.value.filter((activity) => diagramCountOf(activity) > 0).length)

/* ---------- 服务端源泳道图的完整校验（自动验证一次 + 缓存结果与忽略状态） ---------- */
const validationRecordCountByActivity = computed(() => {
  const map = new Map<string, number>()
  for (const record of validationRecords.value) {
    const id = String(record.activityId)
    map.set(id, (map.get(id) || 0) + 1)
  }
  return map
})

function recordDiagramsValidation(activity: Asset, rows: ProcessSourceDocument[], topicOverride = '') {
  if (!rows.length) return
  const topic = topicOverride || detail.value?.topic || scenarioParam.value
  let next = validationRecords.value
  let changed = false
  const activeIds = new Set(rows.filter((row) => row.effective !== false).map((row) => String(row.id)))
  const pruned = next.filter((row) => String(row.activityId) !== String(activity.id)
    || activeIds.has(String(row.diagramId)))
  if (pruned.length !== next.length) {
    next = pruned
    changed = true
  }
  for (const diagram of rows) {
    if (diagram.effective === false) continue
    const id = String(diagram.id)
    const result = diagram.flow
      ? validateSourceDiagramFlow(diagram.flow)
      : { fingerprint: 'none', hardErrors: [], warnings: [], ok: true, nodeCount: 0, edgeCount: 0, laneCount: 0 }
    const existing = validationRecordByDiagram.value.get(id)
    if (existing && existing.fingerprint === result.fingerprint
      && existing.hardCount === result.hardErrors.length
      && existing.warningCount === result.warnings.length) continue
    const record: DiagramValidationRecord = {
      diagramId: id,
      activityId: String(activity.id),
      topic,
      fingerprint: result.fingerprint,
      hardCount: result.hardErrors.length,
      warningCount: result.warnings.length,
      ignoredFingerprint: existing && existing.fingerprint === result.fingerprint ? existing.ignoredFingerprint : undefined,
      validatedAt: new Date().toISOString(),
    }
    next = existing ? next.map((row) => (row.diagramId === id ? record : row)) : [...next, record]
    changed = true
  }
  if (changed) {
    validationRecords.value = next
    persistValidationRecords(next)
  }
}

interface ValidatedServerDiagram {
  diagram: ProcessSourceDocument
  result: DiagramValidationResult
  ignored: boolean
}

const selectedDiagramValidations = computed<ValidatedServerDiagram[]>(() => {
  const list: ValidatedServerDiagram[] = []
  for (const diagram of diagrams.value) {
    if (diagram.effective === false || !diagram.flow) continue
    const result = validateSourceDiagramFlow(diagram.flow)
    const record = validationRecordByDiagram.value.get(String(diagram.id))
    const ignored = Boolean(record && record.fingerprint === result.fingerprint && record.ignoredFingerprint === result.fingerprint)
    list.push({ diagram, result, ignored })
  }
  return list
})

const activeSelectedDiagramValidations = computed(() =>
  selectedDiagramValidations.value.filter((item) =>
    item.result.hardErrors.length > 0 || (item.result.warnings.length > 0 && !item.ignored)),
)
const selectedValidationHardCount = computed(() =>
  activeSelectedDiagramValidations.value.reduce((sum, item) => sum + item.result.hardErrors.length, 0))
const selectedValidationWarningCount = computed(() =>
  activeSelectedDiagramValidations.value.reduce((sum, item) => sum + (item.result.hardErrors.length ? 0 : item.result.warnings.length), 0))
const selectedValidationDiagramCount = computed(() => activeSelectedDiagramValidations.value.length)
const showValidationDetails = ref(false)
watch(() => selectedActivity.value?.id, () => { showValidationDetails.value = false })

function ignoreSelectedDiagramWarnings(diagram: ProcessSourceDocument, result: DiagramValidationResult) {
  if (result.hardErrors.length) return
  const activity = selectedActivity.value
  if (!activity) return
  const id = String(diagram.id)
  const existing = validationRecordByDiagram.value.get(id)
  const record: DiagramValidationRecord = {
    diagramId: id,
    activityId: String(activity.id),
    topic: detail.value?.topic || scenarioParam.value,
    fingerprint: result.fingerprint,
    hardCount: result.hardErrors.length,
    warningCount: result.warnings.length,
    ignoredFingerprint: result.fingerprint,
    validatedAt: new Date().toISOString(),
  }
  const next = existing
    ? validationRecords.value.map((row) => (row.diagramId === id ? record : row))
    : [...validationRecords.value, record]
  validationRecords.value = next
  persistValidationRecords(next)
}

function ignoreAllSelectedWarnings() {
  const activity = selectedActivity.value
  if (!activity) return
  let next = validationRecords.value
  let changed = false
  for (const item of activeSelectedDiagramValidations.value) {
    if (item.result.hardErrors.length) continue
    const id = String(item.diagram.id)
    const existing = validationRecordByDiagram.value.get(id)
    const record: DiagramValidationRecord = {
      diagramId: id,
      activityId: String(activity.id),
      topic: detail.value?.topic || scenarioParam.value,
      fingerprint: item.result.fingerprint,
      hardCount: 0,
      warningCount: item.result.warnings.length,
      ignoredFingerprint: item.result.fingerprint,
      validatedAt: new Date().toISOString(),
    }
    next = existing
      ? next.map((row) => (row.diagramId === id ? record : row))
      : [...next, record]
    changed = true
  }
  if (changed) {
    validationRecords.value = next
    persistValidationRecords(next)
  }
}

function modifySourceDiagram(diagram: ProcessSourceDocument) {
  const activity = selectedActivity.value
  if (!activity) return
  const doc = sourceDocOf(diagram.id)
  if (doc?.managed) {
    openSourceSupplement(activity, { existing: doc })
    return
  }
  openSourceSupplement(activity, {
    seedFlow: diagram.flow,
    seedTitle: diagram.title || `${activity.name} · 源泳道图`,
    initialTab: 'draw',
    replacesDiagramId: String(diagram.id),
  })
}

let scenarioValidationTicket = 0
async function validateRemainingScenarioDiagrams() {
  const data = detail.value
  if (!data || historicalView.value || !sourceAvailable.value) return
  const ticket = ++scenarioValidationTicket
  const baseKey = cacheKey.value
  const pending = (data.activities || []).filter((activity) => {
    const count = serverDiagramCountOf(activity)
    return count > 0 && (validationRecordCountByActivity.value.get(String(activity.id)) || 0) < count
  })
  if (!pending.length) return
  let cursor = 0
  const worker = async () => {
    while (true) {
      if (ticket !== scenarioValidationTicket || cacheKey.value !== baseKey) return
      const index = cursor++
      if (index >= pending.length) return
      const activity = pending[index]
      if ((validationRecordCountByActivity.value.get(String(activity.id)) || 0) >= serverDiagramCountOf(activity)) continue
      const key = `${baseKey}|${String(activity.id)}`
      try {
        let rows: ProcessSourceDocument[]
        if (diagramCache.has(key)) {
          rows = diagramCache.get(key)!
        } else {
          const fetched = await api<ProcessSourceDocument[]>(`/modeling/assets/${segment(String(activity.id))}/process-diagrams`, { timeout: 60000 })
          if (ticket !== scenarioValidationTicket) return
          rows = (Array.isArray(fetched) ? [...fetched] : []).sort((a, b) => {
            const pageDiff = Number(a.slideNo ?? 0) - Number(b.slideNo ?? 0)
            return pageDiff !== 0 ? pageDiff : String(a.id).localeCompare(String(b.id))
          })
          if (cacheKey.value === baseKey) diagramCache.set(key, rows)
        }
        if (ticket !== scenarioValidationTicket) return
        if (detail.value?.topic !== data.topic || historicalView.value) return
        recordDiagramsValidation(activity, rows, data.topic)
      } catch {
        // 后台校验是增强能力；单个活动加载失败不影响当前交互，也不阻断手动打开时再次校验。
      }
    }
  }
  await Promise.all([worker(), worker(), worker()])
}

watch(
  () => [detail.value?.topic || '', detail.value?.current ? '1' : '0', activityList.value.length],
  () => {
    scenarioValidationTicket += 1
    if (detail.value && !historicalView.value) void validateRemainingScenarioDiagrams()
  },
  { immediate: true },
)

const streamCovered = computed(() => streamActivities.value.filter((activity) => diagramCountOf(activity) > 0).length)
const streamCoverage = computed(() => {
  if (!streamActivities.value.length) return 0
  return Math.round((streamCovered.value / streamActivities.value.length) * 100)
})

/* ---------- 待补源泳道图活动（跨价值流汇总） ---------- */
interface MissingDiagramItem {
  activity: Asset
  streamId: string
  streamName: string
  taskCount: number
}

function streamForActivity(activity: Asset): Asset | null {
  const streamId = String(activity.attributes?.valueStreamId ?? '')
  return streamById.value.get(streamId)
    || streamList.value.find((stream) => stream.name === String(activity.attributes?.valueStreamName || ''))
    || null
}

const missingDiagramItems = computed<MissingDiagramItem[]>(() => {
  if (!sourceAvailable.value || historicalView.value) return []
  return naturalSortAssets(activityList.value.filter((activity) => diagramCountOf(activity) === 0))
    .map((activity) => {
      const stream = streamForActivity(activity)
      return {
        activity,
        streamId: stream ? String(stream.id) : '',
        streamName: stream?.name || '未归属价值流',
        taskCount: (tasksByActivity.value.get(String(activity.id)) || []).length,
      }
    })
})

const missingStreamCount = computed(() => new Set(missingDiagramItems.value.map((item) => item.streamId || '__none__')).size)
const missingListCollapsed = ref(false)

watch(scenarioParam, () => {
  missingListCollapsed.value = false
})

function jumpToMissingActivity(activity: Asset) {
  chooseNode(activity, 'swimlane')
}

/* ---------- 选定节点后的按需加载 ---------- */
watch(() => selectedAsset.value?.id, () => {
  diagramTab.value = ''
  resetFullState()
})

watch(() => selectedTask.value?.id, (id) => {
  if (!id) return
  const task = selectedTask.value
  if (task) void loadFull(task)
})

watch([
  () => selectedActivity.value?.id,
  () => sourceAvailable.value,
  () => selectedActivityDiagramCount.value,
  () => detail.value,
], () => {
  const activity = selectedActivity.value
  if (!activity || !sourceAvailable.value || selectedActivityDiagramCount.value <= 0) {
    resetDiagramState()
    return
  }
  const key = `${cacheKey.value}|${activity.id}`
  if (diagramForId.value === String(activity.id) && diagramCache.has(key)) {
    diagrams.value = diagramCache.get(key)!
    diagramError.value = ''
    diagramBusy.value = false
    return
  }
  void loadDiagrams(activity)
}, { immediate: true })

/* ---------- 泳道图标签页 ---------- */
type ActivityTabKey = 'source' | 'structural' | 'model'

const activityTabs = computed<{ key: ActivityTabKey; label: string; count?: number }[]>(() => {
  const activity = selectedActivity.value
  if (!activity) return []
  const tabs: { key: ActivityTabKey; label: string; count?: number }[] = []
  if (sourceAvailable.value && selectedActivityDiagramCount.value > 0) {
    tabs.push({ key: 'source', label: '源泳道图', count: selectedActivityDiagramCount.value })
  }
  tabs.push({ key: 'structural', label: '结构泳道图' })
  const hasDraftFlow = Boolean(modelDraft.value && String(modelDraft.value.assetId) === String(activity.id))
  if (activity.attributes?.hasModelDiagram || hasDraftFlow || canEdit.value) tabs.push({ key: 'model', label: '模型图' })
  return tabs
})

const activeActivityTab = computed<ActivityTabKey | ''>(() => {
  const tabs = activityTabs.value
  if (!tabs.length) return ''
  const current = diagramTab.value
  if (current && tabs.some((tab) => tab.key === current)) return current
  return tabs[0].key
})

watch(activeActivityTab, (tab) => {
  if (tab !== 'model') return
  const activity = selectedActivity.value
  if (activity) {
    void loadFull(activity)
    void loadModelDraft(activity)
  }
})

const structural = computed(() => {
  const activity = selectedActivity.value
  if (!activity) return null
  const tasks = selectedActivityTasks.value
  if (!tasks.length) return null
  return buildStructuralFlow(activity, tasks)
})

const structuralDiagrams = computed<ProcessDiagram[]>(() => {
  const activity = selectedActivity.value
  const built = structural.value
  if (!activity || !built) return []
  return [{
    id: `structural:${String(activity.id)}`,
    title: `${activity.name} · 结构泳道图`,
    topic: detail.value?.topic,
    flow: built.flow,
  }]
})

const structuralNotice = computed(() => {
  if (!selectedActivity.value) return ''
  const count = selectedActivityTasks.value.length
  if (historicalView.value) {
    return `历史基线只读 · 结构泳道图由当前基线内 ${count} 个 L4 任务按角色与顺序号生成。`
  }
  return `暂无源资料泳道图 · 以下结构泳道图由 ${count} 个 L4 任务按角色与顺序号生成（降级视图）。`
})

const bpmnModel = computed<Data>(() => {
  const draft = modelDraft.value
  const activeDraft = draft && selectedActivity.value && String(draft.assetId) === String(selectedActivity.value.id)
    ? draft
    : null
  const attrs = ((activeDraft?.attributes || fullAsset.value?.attributes || {}) as Data)
  return { ...attrs, flow: attrs.flow ?? null }
})

const modelFlowPresent = computed(() => {
  const flow = bpmnModel.value.flow as Data | undefined
  return Boolean(flow && Array.isArray(flow.nodes) && flow.nodes.length)
})

const modelDraftPending = computed(() => Boolean(
  modelDraft.value
  && selectedActivity.value
  && String(modelDraft.value.assetId) === String(selectedActivity.value.id)
  && modelDraft.value.status === 'DRAFT',
))
const modelDraftSubmitted = computed(() => Boolean(
  modelDraft.value
  && selectedActivity.value
  && String(modelDraft.value.assetId) === String(selectedActivity.value.id)
  && modelDraft.value.status === 'SUBMITTED',
))

async function loadModelDraft(activity: Asset) {
  try {
    const drafts = await myDrafts()
    if (selectedActivity.value && String(selectedActivity.value.id) === String(activity.id)) {
      modelDraft.value = drafts.find((item) => ['DRAFT', 'SUBMITTED'].includes(String(item.status || ''))
        && String(item.assetId) === String(activity.id)) || null
    }
  } catch {
    // 草稿读取失败仅影响“草稿”标记，不阻断已发布模型图展示。
  }
}

const sourceModelStarter = computed<BpmnFlowDoc | null>(() => {
  const rows = sourceFlowDocuments.value
    .filter((doc) => doc.flow || doc.bpmn)
    .map((doc) => ({ bpmn: doc.bpmn, flow: doc.flow })) as unknown as Data[]
  const imported = rows.length ? importedFlow(rows) : null
  const normalized = normalizeModelBpmn(imported)
  if (normalized) return normalized
  const firstFlow = sourceFlowDocuments.value.find((doc) => doc.flow)?.flow
  return structuralFlowToBpmn(firstFlow || null)
})

const structuralModelStarter = computed<BpmnFlowDoc | null>(() => structuralFlowToBpmn(structural.value?.flow || null))

const drawerFlowStarters = computed(() => ({
  source: sourceModelStarter.value,
  structural: structuralModelStarter.value,
}))

function onModelSaved(draft: Draft) {
  if (!draft || draft.type !== 'PROCESS' || !draft.assetId) return
  const selected = selectedActivity.value
  if (!selected || String(selected.id) !== String(draft.assetId)) return
  if (String(draft.attributes?.level || '') !== 'L3' && String(draft.attributes?.processKind || '') !== 'ACTIVITY') return
  modelDraft.value = draft
  fullCache.delete(`${cacheKey.value}|${String(draft.assetId)}`)
}

function onModelPublished() {
  const activity = selectedActivity.value
  const baseKey = cacheKey.value
  summaryCache.delete(baseKey)
  if (scenarioParam.value) detailCache.delete(`${baseKey}|${scenarioParam.value}`)
  void loadSummary(true)
  if (scenarioParam.value) void loadScenario(scenarioParam.value, true)
  if (activity) {
    void loadModelDraft(activity)
  }
}

/* ---------- 人工源图版本历史 ---------- */
const sourceVersionOpenId = ref('')
const sourceVersions = ref<Record<string, ProcessSourceVersion[]>>({})
const sourceVersionBusyId = ref('')
const sourceVersionError = ref('')

async function toggleSourceVersions(doc: ProcessSourceDocument) {
  if (!doc.managed) return
  sourceVersionError.value = ''
  if (sourceVersionOpenId.value === doc.id) {
    sourceVersionOpenId.value = ''
    return
  }
  sourceVersionOpenId.value = doc.id
  if (sourceVersions.value[doc.id]) return
  sourceVersionBusyId.value = doc.id
  try {
    sourceVersions.value = { ...sourceVersions.value, [doc.id]: await fetchProcessSourceVersions(doc.id) }
  } catch (error) {
    sourceVersionError.value = errorText(error)
  } finally {
    if (sourceVersionBusyId.value === doc.id) sourceVersionBusyId.value = ''
  }
}

function sourceVersionTime(value?: string | null): string {
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12: false })
}

/* ---------- 流程图纸台账 ---------- */
const ledgerOpen = ref(false)
const ledgerKeyword = ref('')
const ledgerStatus = ref<DiagramLedgerStatus>('')
const ledgerRows = ref<DiagramLedgerRow[]>([])
const ledgerBusy = ref(false)
const ledgerError = ref('')
let ledgerTimer: number | undefined
let ledgerTicket = 0
const ledgerStatusOptions: { value: DiagramLedgerStatus; label: string }[] = [
  { value: '', label: '全部活动' },
  { value: 'MISSING', label: '缺源图' },
  { value: 'COVERED', label: '已补齐' },
  { value: 'MANUAL', label: '有人工源图' },
  { value: 'REPLACED', label: '人工替代' },
  { value: 'MODEL', label: '有模型图' },
]

function ledgerStatusLabel(row: DiagramLedgerRow): string {
  if (row.sourceStatus === 'MISSING') return '缺源图'
  if (row.sourceStatus === 'MANUAL') return '有人工源图'
  return '已补齐'
}

async function loadLedger() {
  const ticket = ++ledgerTicket
  ledgerBusy.value = true
  ledgerError.value = ''
  try {
    const rows = await fetchDiagramLedger(ledgerKeyword.value, ledgerStatus.value)
    if (ticket !== ledgerTicket) return
    ledgerRows.value = Array.isArray(rows) ? rows : []
  } catch (error) {
    if (ticket !== ledgerTicket) return
    ledgerError.value = errorText(error)
  } finally {
    if (ticket === ledgerTicket) ledgerBusy.value = false
  }
}

function openLedger() {
  ledgerOpen.value = true
  ledgerKeyword.value = ''
  ledgerStatus.value = ''
  ledgerRows.value = []
  void loadLedger()
}

function scheduleLedgerLoad() {
  if (!ledgerOpen.value) return
  if (ledgerTimer != null) window.clearTimeout(ledgerTimer)
  ledgerTimer = window.setTimeout(() => { void loadLedger() }, 260)
}

function goLedgerRow(row: DiagramLedgerRow) {
  ledgerOpen.value = false
  if (!row.topic) return
  domainPage.value = 'directory'
  syncQuery({ scenario: row.topic, process: row.assetId, view: 'swimlane' })
}

watch([ledgerKeyword, ledgerStatus], scheduleLedgerLoad)

onBeforeUnmount(() => {
  if (ledgerTimer != null) window.clearTimeout(ledgerTimer)
})

/* ---------- 字段展示 ---------- */
const L2_PRIMARY = [
  'orderNo', 'domainName', 'streamClass', 'purpose', 'definition', 'scope', 'scopeStart', 'scopeEnd', 'activitiesText',
]
const L3_PRIMARY = [
  'orderNo', 'domainName', 'eventName', 'verbClass', 'verb', 'purpose', 'definition', 'scope',
  'scopeStart', 'scopeEnd', 'scopeInclude', 'scopeExclude', 'inputInfo', 'inputEntities',
  'outputInfo', 'outputEntities', 'subdomain', 'customers', 'products', 'channels', 'partners',
]
const L4_PRIMARY = [
  'flowName', 'orderNo', 'pds', 'definition', 'scope', 'scopeInclude', 'scopeExclude', 'inputInfo', 'outputInfo',
  'entities', 'primaryEntity', 'businessComponent', 'customers', 'products', 'channels', 'partners',
  'businessRole', 'operationMode',
]
const ROLE_PRIMARY = ['domainName', 'purpose', 'definition', 'scope', 'scopeInclude', 'scopeExclude']
const STAKEHOLDER_PRIMARY = ['domainName', 'relationType', 'purpose', 'definition', 'scope', 'actualDepartment']
const BUSINESS_EVENT_PRIMARY = [
  'domainName', 'externalStakeholder', 'eventType', 'trigger', 'purpose', 'definition', 'scope',
  'dailyFrequency', 'annualGrowthRate',
]

function primaryKeysFor(asset: Asset | null | undefined): string[] {
  if (!asset) return []
  if (asset.type === 'BUSINESS_ROLE') return ROLE_PRIMARY
  if (asset.type === 'STAKEHOLDER') return STAKEHOLDER_PRIMARY
  if (asset.type === 'BUSINESS_EVENT') return BUSINESS_EVENT_PRIMARY
  if (asset.type === 'BUSINESS_COMPONENT') return ['seq', 'category', 'group', 'description']
  const level = levelOf(asset)
  if (level === 'L2') return L2_PRIMARY
  if (level === 'L4') return L4_PRIMARY
  return L3_PRIMARY
}

function splitAttrs(asset: Asset | null | undefined, primaryKeys: string[]): { primary: AttrRow[]; extra: AttrRow[] } {
  const all = buildAttrRows(asset, null)
  const labels = new Map(assetFields('BUSINESS', asset?.type || '', asset?.attributes).map((field) => [field.key, field.label]))
  const relabel = (row: AttrRow): AttrRow => ({ ...row, label: labels.get(row.key) || row.label })
  const primarySet = new Set(primaryKeys)
  const primary: AttrRow[] = []
  for (const key of primaryKeys) {
    const found = all.find((row) => row.key === key)
    if (found) primary.push(relabel(found))
  }
  return { primary, extra: all.filter((row) => !primarySet.has(row.key)).map(relabel) }
}

const taskDisplayAsset = computed<Asset | null>(() => {
  const task = selectedTask.value
  if (!task) return null
  if (fullAsset.value && sameId(fullAsset.value.id, task.id)) {
    return {
      ...task,
      name: fullAsset.value.name || task.name,
      attributes: { ...task.attributes, ...(fullAsset.value.attributes || {}) },
    }
  }
  return task
})

const selectedDisplayAsset = computed<Asset | null>(() => (selectedTask.value ? taskDisplayAsset.value : selectedAsset.value))
const selectedFields = computed(() => splitAttrs(selectedDisplayAsset.value, primaryKeysFor(selectedDisplayAsset.value)))
const PDS_FIELD_KEYS = new Set(['purpose', 'pds', 'definition', 'scope'])
function withoutPds(rows: AttrRow[]): AttrRow[] {
  return rows.filter((row) => !PDS_FIELD_KEYS.has(row.key))
}
type PdsValues = {
  purpose: string
  definition: string
  scope: string
  purposeLabel: string
  definitionLabel: string
  scopeLabel: string
}
function pdsForAsset(asset: Asset | null | undefined): PdsValues | null {
  if (!asset) return null
  const attributes = asset.attributes || {}
  const fields = assetFields('BUSINESS', asset.type, attributes)
  if (!fields.some((field) => PDS_FIELD_KEYS.has(field.key))) return null
  const purposeKey = fields.some((field) => field.key === 'purpose') ? 'purpose' : 'pds'
  const label = (key: string, fallback: string) => fields.find((field) => field.key === key)?.label || fallback
  return {
    purpose: firstText(attributes.purpose, attributes.pds),
    definition: firstText(attributes.definition),
    scope: firstText(attributes.scope),
    purposeLabel: label(purposeKey, '目的'),
    definitionLabel: label('definition', '定义'),
    scopeLabel: label('scope', '范围'),
  }
}
const selectedPds = computed(() => pdsForAsset(selectedDisplayAsset.value))
const selectedPrimaryFields = computed(() => withoutPds(selectedFields.value.primary))
const selectedExtraFields = computed(() => withoutPds(selectedFields.value.extra))

const filteredActivityTasks = computed(() => {
  const needle = taskFilter.value.trim().toLowerCase()
  if (!needle) return selectedActivityTasks.value
  return selectedActivityTasks.value.filter((task) => {
    const hay = [
      firstText(task.attributes?.flowName, task.name),
      task.attributes?.orderNo,
      task.attributes?.pds,
      task.attributes?.businessRole,
      task.attributes?.operationMode,
      task.code,
    ].join(' ').toLowerCase()
    return hay.includes(needle)
  })
})

/* ---------- 流程总览 ---------- */
type OverviewFilter = 'all' | 'covered' | 'complete' | 'missing'
const overviewQuery = ref('')
const searchConditions = ref<SearchCondition[]>([])
const previewRow = ref<PdsListRow | null>(null)
const overviewFilter = ref<OverviewFilter>('all')
const overviewLevelFilter = ref('')
const overviewServiceFilter = ref('')
const overviewSort = ref<'order' | 'name' | 'scale'>('order')
const overviewView = ref<'directory' | 'blocks'>('blocks')
const blockPreviewTopic = ref('')
const blockPreviewOpen = ref(false)
const overviewTree = ref<InstanceType<typeof DirectoryTree> | null>(null)
const groupSwitching = ref(false)
let groupSwitchTimer: number | null = null

watch(overviewFilter, (next, prev) => {
  if (next === prev || historicalView.value || legacyMode.value) return
  groupSwitching.value = true
  if (groupSwitchTimer != null) window.clearTimeout(groupSwitchTimer)
  groupSwitchTimer = window.setTimeout(() => {
    groupSwitching.value = false
    groupSwitchTimer = null
  }, 260)
})
watch(overviewView, async (view) => {
  if (view !== 'directory') return
  await nextTick()
  overviewTree.value?.collapseDepth(1)
})
watch(overviewTree, async (tree) => {
  if (!tree) return
  await nextTick()
  tree.collapseDepth(1)
})
function setOverviewView(view: 'directory' | 'blocks') {
  overviewView.value = view
}

const scenarioIndexMap = computed(() => new Map(scenarios.value.map((item, index) => [item.topic, index])))

function coverageKnown(item: Pick<ProcessScenarioSummary, 'activities' | 'coveredActivities'>): boolean {
  return item.activities != null && item.coveredActivities != null
}

function coveragePercent(item: { activities: number; coveredActivities: number | null }): number {
  if (!item.activities || item.coveredActivities == null) return 0
  return Math.max(0, Math.min(100, Math.round((item.coveredActivities / item.activities) * 100)))
}

const totalCoverage = computed(() => {
  const value = totals.value
  if (!value || value.coveredActivities == null || !value.activities) return null
  return {
    covered: value.coveredActivities,
    activities: value.activities,
    missing: Math.max(0, value.activities - value.coveredActivities),
    diagrams: value.diagrams ?? 0,
    percent: coveragePercent({ activities: value.activities, coveredActivities: value.coveredActivities }),
  }
})
const overviewMetrics = computed(() => {
  const values = totals.value
  const coverage = totalCoverage.value
  return [
    { value: values?.scenarios ?? 0, label: '领域' },
    { value: values?.valueStreams ?? 0, label: '价值流 L2' },
    { value: values?.activities ?? 0, label: '活动 L3' },
    { value: values?.tasks ?? 0, label: '任务 L4' },
    { value: values?.roles ?? 0, label: '角色' },
    coverage
      ? { value: `${coverage.covered} / ${coverage.activities}`, label: `源图覆盖 ${coverage.percent}%` }
      : { value: '—', label: '源图覆盖' },
  ]
})

const filterOptions = computed<{ key: OverviewFilter; label: string; count: number }[]>(() => {
  const list = scenarios.value
  const base = { key: 'all' as OverviewFilter, label: '全部领域', count: list.length }
  if (historicalView.value || legacyMode.value) return [base]
  return [
    base,
    { key: 'covered', label: '已有源图', count: list.filter((item) => (item.coveredActivities ?? 0) > 0).length },
    { key: 'complete', label: '源图完整', count: list.filter((item) => item.activities > 0 && (item.missingDiagramActivities ?? 0) === 0).length },
    { key: 'missing', label: '待补源图', count: list.filter((item) => (item.missingDiagramActivities ?? 0) > 0).length },
  ]
})
const overviewLevelFilterOptions = computed(() => {
  const names = [...new Set(scenarios.value.map((item) => domainLevelLabel(domainOf(item.topic))))]
  const order = new Map(DOMAIN_LEVEL_ORDER.map((name, index) => [name, index]))
  names.sort((a, b) => (order.get(a) ?? Number.MAX_SAFE_INTEGER) - (order.get(b) ?? Number.MAX_SAFE_INTEGER)
    || a.localeCompare(b, 'zh-CN'))
  return [{ value: '', label: '全部业务领域层级' }, ...names.map((name) => ({ value: name, label: name }))]
})
const overviewServiceFilterOptions = computed(() => {
  const level = overviewLevelFilter.value
  const counts = new Map<string, number>()
  for (const item of scenarios.value) {
    const domain = domainOf(item.topic)
    if (level && domainLevelLabel(domain) !== level) continue
    const service = serviceClassLabel(domain)
    counts.set(service, (counts.get(service) ?? 0) + 1)
  }
  const names = [...counts.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0], 'zh-CN'))
    .map(([name]) => name)
  return [{ value: '', label: '全部产品服务分类' }, ...names.map((name) => ({ value: name, label: name }))]
})
watch(overviewLevelFilter, () => {
  if (overviewServiceFilter.value
    && !overviewServiceFilterOptions.value.some((option) => option.value === overviewServiceFilter.value)) {
    overviewServiceFilter.value = ''
  }
})
const overviewSortOptions = [
  { value: 'order', label: '按领域序号' },
  { value: 'name', label: '按领域名称' },
  { value: 'scale', label: '按模型规模' },
]
const scenarioSelectOptions = computed(() => {
  const options = scenarios.value.map((item) => ({
    value: item.topic,
    label: `${item.order ? `${item.order} · ` : ''}${item.topic}`,
  }))
  if (scenarioParam.value && !scenarios.value.some((item) => item.topic === scenarioParam.value)) {
    options.unshift({ value: scenarioParam.value, label: scenarioParam.value })
  }
  return options
})

function overviewDirectoryAsset(item: ProcessScenarioSummary): Asset {
  const domain = domainOf(item.topic)
  return {
    id: `process-domain:${item.topic}`, code: domain?.code || '', name: item.topic, domain: 'BUSINESS', type: 'DOMAIN',
    status: 'ACTIVE', version: 0, orgId: '',
    attributes: {
      domainLevelName: domain?.domainLevelName || '', serviceClass: domain?.serviceClass || '', synthetic: true,
    },
  }
}
function overviewLevelAsset(levelName: string, serviceCount: number, domainCount: number): Asset {
  return {
    id: `process-domain-level:${levelName}`,
    code: '', name: levelName, domain: 'BUSINESS', type: 'DOMAIN_LEVEL',
    status: 'READ_ONLY', version: 0, orgId: '',
    attributes: {
      classificationGroup: 'level', domainLevelName: levelName, serviceCount, domainCount, synthetic: true,
    },
  }
}
function overviewServiceAsset(levelName: string, serviceName: string, domainCount: number): Asset {
  return {
    id: `process-domain-service:${levelName}|${serviceName}`,
    code: '', name: serviceName, domain: 'BUSINESS', type: 'DOMAIN_SERVICE',
    status: 'READ_ONLY', version: 0, orgId: '',
    attributes: {
      classificationGroup: 'service', domainLevelName: levelName, serviceClass: serviceName, domainCount, synthetic: true,
    },
  }
}
const overviewDirRows = computed<DirRow[]>(() => {
  const sorted = [...scenarios.value].sort((a, b) => {
    if (a.order && b.order) {
      const compared = compareOrderNo(a.order, b.order)
      if (compared) return compared
    }
    return a.topic.localeCompare(b.topic, 'zh-CN')
  })
  const blocks = buildDomainBlocks(sorted)
  const rows: DirRow[] = []
  for (const block of blocks) {
    const levelIndex = rows.length
    const levelEnd = levelIndex + 1 + block.categories.length + block.entryCount
    rows.push({
      a: overviewLevelAsset(block.label, block.categories.length, block.entryCount),
      depth: 0, count: block.categories.length, end: levelEnd,
    })
    for (const category of block.categories) {
      const serviceIndex = rows.length
      const serviceEnd = serviceIndex + 1 + category.entries.length
      rows.push({
        a: overviewServiceAsset(block.label, category.label, category.entries.length),
        depth: 1, count: category.entries.length, end: serviceEnd,
      })
      for (const entry of category.entries) {
        rows.push({ a: overviewDirectoryAsset(entry.item), depth: 2, count: 0, end: 0 })
      }
    }
  }
  return rows
})
function overviewDirMeta(a: Asset): DirMeta {
  if (a.attributes?.classificationGroup === 'level') {
    return {
      tag: '业务领域层级',
      extra: `${a.attributes.serviceCount || 0} 个分类 · ${a.attributes.domainCount || 0} 个领域`,
    }
  }
  if (a.attributes?.classificationGroup === 'service') {
    return {
      tag: '产品服务分类',
      extra: `${a.attributes.domainCount || 0} 个领域`,
    }
  }
  const item = scenarios.value.find((scenario) => `process-domain:${scenario.topic}` === String(a.id))
  const domain = item ? domainOf(item.topic) : undefined
  return { code: domain?.code || a.code }
}
function isOverviewFolder(a: Asset): boolean {
  return a.type === 'DOMAIN_LEVEL' || a.type === 'DOMAIN_SERVICE'
}
function selectOverviewDomain(a: Asset) {
  if (isOverviewFolder(a)) return
  enterScenario(a.name)
}
function clearOverviewFilter() {
  overviewQuery.value = ''
  searchConditions.value = []
  overviewFilter.value = 'all'
  overviewLevelFilter.value = ''
  overviewServiceFilter.value = ''
  overviewTree.value?.clearSearch()
}

const filteredScenarios = computed<ProcessScenarioSummary[]>(() => {
  const needle = overviewQuery.value.trim().toLowerCase()
  const filter = historicalView.value || legacyMode.value ? 'all' : overviewFilter.value
  const list = scenarios.value.filter((item) => {
    const domain = domainOf(item.topic)
    if (overviewLevelFilter.value && domainLevelLabel(domain) !== overviewLevelFilter.value) return false
    if (overviewServiceFilter.value && serviceClassLabel(domain) !== overviewServiceFilter.value) return false
    if (!matchesModelSearch(overviewSearchValues(item), overviewQuery.value, searchConditions.value)) return false
    if (filter === 'covered') return (item.coveredActivities ?? 0) > 0
    if (filter === 'complete') return item.activities > 0 && (item.missingDiagramActivities ?? 0) === 0
    if (filter === 'missing') return (item.missingDiagramActivities ?? 0) > 0
    return true
  })
  const orderMap = scenarioIndexMap.value
  const sorted = [...list]
  if (overviewSort.value === 'name') {
    sorted.sort((a, b) => a.topic.localeCompare(b.topic, 'zh-CN'))
  } else if (overviewSort.value === 'scale') {
    sorted.sort((a, b) => b.tasks - a.tasks || b.activities - a.activities || ((orderMap.get(a.topic) ?? 0) - (orderMap.get(b.topic) ?? 0)))
  } else {
    sorted.sort((a, b) => {
      if (a.order && b.order) {
        const compared = compareOrderNo(a.order, b.order)
        if (compared !== 0) return compared
      } else if (a.order) {
        return -1
      } else if (b.order) {
        return 1
      }
      return (orderMap.get(a.topic) ?? 0) - (orderMap.get(b.topic) ?? 0)
    })
  }
  if (needle) {
    const rank = (item: ProcessScenarioSummary) => {
      const name = item.topic.toLowerCase()
      const domain = domainOf(item.topic)
      const code = String(domain?.code || '').toLowerCase()
      if (name === needle) return 0
      if (name.startsWith(needle)) return 1
      if (name.includes(needle)) return 2
      if (code === needle) return 3
      if (code.includes(needle)) return 4
      return 5
    }
    sorted.sort((a, b) => rank(a) - rank(b))
  }
  return sorted
})
function serviceClassLabel(domain?: DomainRecord): string {
  const value = String(domain?.serviceClass ?? '').trim()
  return !value || value === '/' ? '未分类' : value
}
function domainLevelLabel(domain?: DomainRecord): string {
  const value = String(domain?.domainLevelName ?? '').trim()
  return value || '未分类'
}
const DOMAIN_LEVEL_ORDER = ['产品领域', '管理领域', '客户领域', '业务领域']
const DOMAIN_LEVEL_TONES: Record<string, string> = {
  产品领域: 'product',
  管理领域: 'management',
  客户领域: 'customer',
  业务领域: 'business',
}
type DomainClassificationEntry = { item: ProcessScenarioSummary; domain?: DomainRecord }
type DomainClassificationCategory = {
  key: string
  label: string
  entries: DomainClassificationEntry[]
}
type DomainClassificationBlock = {
  key: string
  label: string
  tone: string
  categories: DomainClassificationCategory[]
  entryCount: number
}
function buildDomainBlocks(items: ProcessScenarioSummary[]): DomainClassificationBlock[] {
  type Entry = DomainClassificationEntry
  const levels = new Map<string, Map<string, Entry[]>>()
  for (const item of items) {
    const domain = domainOf(item.topic)
    const level = domainLevelLabel(domain)
    const service = serviceClassLabel(domain)
    let services = levels.get(level)
    if (!services) {
      services = new Map<string, Entry[]>()
      levels.set(level, services)
    }
    const entries = services.get(service)
    if (entries) entries.push({ item, domain })
    else services.set(service, [{ item, domain }])
  }
  const levelOrder = new Map(DOMAIN_LEVEL_ORDER.map((name, index) => [name, index]))
  return [...levels.entries()]
    .sort((a, b) => {
      const aIndex = levelOrder.get(a[0])
      const bIndex = levelOrder.get(b[0])
      if (aIndex != null || bIndex != null) {
        return (aIndex ?? Number.MAX_SAFE_INTEGER) - (bIndex ?? Number.MAX_SAFE_INTEGER)
      }
      return a[0].localeCompare(b[0], 'zh-CN')
    })
    .map(([label, services]) => {
      const categories = [...services.entries()]
        .map(([service, entries]) => ({ key: `${label}|${service}`, label: service, entries }))
        .sort((a, b) => {
          if ((a.label === '未分类') !== (b.label === '未分类')) return a.label === '未分类' ? 1 : -1
          return b.entries.length - a.entries.length || a.label.localeCompare(b.label, 'zh-CN')
        })
      return {
        key: label,
        label,
        tone: DOMAIN_LEVEL_TONES[label] || 'other',
        categories,
        entryCount: categories.reduce((total, category) => total + category.entries.length, 0),
      }
    })
}
const domainBlocks = computed(() => buildDomainBlocks(filteredScenarios.value))
const domainBlockCategoryCount = computed(() => domainBlocks.value.reduce((total, block) => total + block.categories.length, 0))
const blockPreview = computed(() => {
  const topic = blockPreviewTopic.value
  if (!topic) return null
  const item = scenarios.value.find((scenario) => scenario.topic === topic)
  if (!item) return null
  const domain = domainOf(topic)
  return {
    item,
    domain,
    blockLabel: domainLevelLabel(domain),
    serviceClass: serviceClassLabel(domain),
  }
})
const blockPreviewTitle = computed(() => blockPreview.value ? `${blockPreview.value.item.topic} · 领域速览` : '领域速览')
function openBlockPreview(entry: { item: ProcessScenarioSummary; domain?: DomainRecord }) {
  blockPreviewTopic.value = entry.item.topic
  blockPreviewOpen.value = true
}
function closeBlockPreview() {
  blockPreviewOpen.value = false
}
function goFromBlockPreview() {
  const topic = blockPreview.value?.item.topic
  if (!topic) return
  blockPreviewOpen.value = false
  enterScenario(topic)
}
const overviewListRows = computed<PdsListRow[]>(() => filteredScenarios.value.map((item) => {
  const domain = domainOf(item.topic)
  return {
    id: item.topic, code: domain?.code || item.order || '', name: item.topic, level: domainLevelLabel(domain),
    purpose: domain?.purpose || '', definition: domain?.definition || '', scope: domain?.scope || '',
  }
}))
function overviewSearchValues(item: ProcessScenarioSummary) {
  const domain = domainOf(item.topic)
  return {
    ...(domain || {}), code: domain?.code || item.order || '', name: item.topic, levelLabel: domainLevelLabel(domain), topic: item.topic,
  }
}
function selectOverviewRow(row: PdsListRow) {
  previewRow.value = row
}
function goOverviewPreview() {
  const row = previewRow.value
  if (!row) return
  previewRow.value = null
  enterScenario(row.id)
}

const hasActiveOverviewFilter = computed(() => Boolean(overviewQuery.value.trim())
  || Boolean(overviewLevelFilter.value)
  || Boolean(overviewServiceFilter.value)
  || (!historicalView.value && !legacyMode.value && overviewFilter.value !== 'all'))

watch([historicalView, legacyMode], ([historical, legacy]) => {
  if (historical || legacy) overviewFilter.value = 'all'
})

function qualityInfo(item: ProcessScenarioSummary): { label: string; tone: string } {
  if (!item.activities) return { label: '无活动', tone: 'is-muted' }
  const covered = item.coveredActivities ?? 0
  const missing = item.missingDiagramActivities ?? 0
  if (missing === 0) return { label: '源图完整', tone: 'is-ok' }
  if (covered === 0) return { label: '待补源图', tone: 'is-warn' }
  return { label: `待补 ${missing}`, tone: 'is-warn' }
}

/* ---------- 目录树元信息 ---------- */

function dirMeta(asset: Asset): DirMeta {
  const attrs = asset.attributes || {}
  if (attrs.synthetic) return { level: String(attrs.level || 'L2'), tag: '未归属', code: '' }
  const level = levelOf(asset)
  if (level === 'L2') return { level: 'L2', tag: '价值流', extra: firstText(attrs.streamClass), code: asset.code }
  if (level === 'L3') {
    const count = diagramCountOf(asset)
    const model = Boolean(attrs.hasModelDiagram)
    const extra = sourceAvailable.value && count > 0 ? `${count} 张源图` : model ? '模型图' : '结构图'
    const warning = historicalView.value ? 0 : activityWarningCount(asset)
    return { level: 'L3', tag: '活动', extra, code: asset.code, warning: warning || undefined }
  }
  if (level === 'L4') return { level: 'L4', tag: '任务', extra: firstText(attrs.operationMode), code: asset.code }
  return { level, code: asset.code }
}

function onTreeSelect(asset: Asset) {
  if (asset.attributes?.synthetic) {
    const index = treeRows.value.findIndex((row) => sameId(row.a.id, asset.id))
    if (index >= 0) {
      const depth = treeRows.value[index].depth
      const child = treeRows.value.slice(index + 1).find((row) => row.depth > depth)
      if (child) chooseNode(child.a)
    }
    return
  }
  chooseNode(asset)
}

function onTreeOpenDetail(asset: Asset) {
  if (asset.attributes?.synthetic) return
  openAssetPreview(asset)
}

/* ---------- 流程清单与导出 ---------- */
type ListRowKind = 'L3' | 'L4' | 'ROLE'
interface ListRow {
  key: string
  kind: ListRowKind
  asset: Asset
  levelLabel: string
  order: string
  code: string
  name: string
  streamId: string
  streamName: string
  parentName: string
  tag: string
  summary: string
}

function diagramSummaryOf(asset: Asset): string {
  const count = diagramCountOf(asset)
  const model = Boolean(asset.attributes?.hasModelDiagram)
  if (historicalView.value) return model ? '模型图 / 结构图' : '结构图'
  if (count > 0) return `${count} 张源图${model ? ' · 模型图' : ''}`
  return model ? '无源图 · 有模型图' : '无源图 · 结构降级'
}

const allListRows = computed<ListRow[]>(() => {
  const data = detail.value
  if (!data) return []
  const rows: ListRow[] = []
  const streamOf = (activity: Asset) => {
    const streamId = String(activity.attributes?.valueStreamId ?? '')
    const stream = streamById.value.get(streamId)
      || streamList.value.find((item) => item.name === String(activity.attributes?.valueStreamName || ''))
    return { streamId: stream ? String(stream.id) : '', streamName: stream?.name || String(activity.attributes?.valueStreamName || '') }
  }
  for (const activity of naturalSortAssets(data.activities)) {
    const stream = streamOf(activity)
    rows.push({
      key: `act-${activity.id}`,
      kind: 'L3',
      asset: activity,
      levelLabel: '活动',
      order: String(activity.attributes?.orderNo ?? ''),
      code: activity.code,
      name: activity.name,
      streamId: stream.streamId,
      streamName: stream.streamName,
      parentName: '',
      tag: diagramSummaryOf(activity),
      summary: firstText(activity.attributes?.definition, activity.attributes?.purpose, activity.attributes?.scope),
    })
    for (const task of naturalSortAssets(tasksByActivity.value.get(String(activity.id)) || [])) {
      rows.push({
        key: `task-${task.id}`,
        kind: 'L4',
        asset: task,
        levelLabel: '任务',
        order: String(task.attributes?.orderNo ?? ''),
        code: task.code,
        name: firstText(task.attributes?.flowName, task.name),
        streamId: stream.streamId,
        streamName: stream.streamName,
        parentName: activity.name,
        tag: [firstText(task.attributes?.businessRole), firstText(task.attributes?.operationMode)].filter(Boolean).join(' · '),
        summary: firstText(task.attributes?.pds, task.attributes?.definition),
      })
    }
  }
  const assigned = new Set<string>()
  for (const activity of data.activities) {
    for (const task of tasksByActivity.value.get(String(activity.id)) || []) assigned.add(String(task.id))
  }
  for (const task of naturalSortAssets(data.tasks)) {
    if (assigned.has(String(task.id))) continue
    rows.push({
      key: `orphan-${task.id}`,
      kind: 'L4',
      asset: task,
      levelLabel: '任务',
      order: String(task.attributes?.orderNo ?? ''),
      code: task.code,
      name: firstText(task.attributes?.flowName, task.name),
      streamId: '',
      streamName: '',
      parentName: '',
      tag: [firstText(task.attributes?.businessRole), firstText(task.attributes?.operationMode)].filter(Boolean).join(' · '),
      summary: firstText(task.attributes?.pds, task.attributes?.definition),
    })
  }
  for (const role of naturalSortAssets(data.roles, '')) {
    rows.push({
      key: `role-${role.id}`,
      kind: 'ROLE',
      asset: role,
      levelLabel: '角色',
      order: '',
      code: role.code,
      name: role.name,
      streamId: '',
      streamName: '',
      parentName: firstText(role.attributes?.domainName),
      tag: '角色',
      summary: firstText(role.attributes?.purpose, role.attributes?.definition),
    })
  }
  return rows
})

const filteredListRows = computed<ListRow[]>(() => {
  const needle = listQuery.value.trim().toLowerCase()
  return allListRows.value.filter((row) => {
    if (listType.value !== 'all' && row.kind !== listType.value) return false
    if (listStream.value && (row.kind === 'ROLE' || row.streamId !== listStream.value)) return false
    if (!needle) return true
    const hay = [
      row.name, row.code, row.order, row.streamName, row.parentName, row.tag, row.summary, row.levelLabel,
    ].join(' ').toLowerCase()
    return hay.includes(needle)
  })
})

const hasListFilter = computed(() => Boolean(listQuery.value.trim()) || listType.value !== 'all' || Boolean(listStream.value))

function clearListFilter() {
  listQuery.value = ''
  listType.value = 'all'
  listStream.value = ''
}

function onListRow(row: ListRow) {
  if (row.kind === 'ROLE') {
    openAssetPreview(row.asset)
    return
  }
  chooseNode(row.asset, 'swimlane')
}

function exportListCsv() {
  const rows = filteredListRows.value
  if (!rows.length) return
  const header = ['层级', '序号', '编码', '名称', '所属价值流', '所属活动 / 领域', '角色/操作类型', '说明']
  const lines = [header.map(csvCell).join(',')]
  for (const row of rows) {
    lines.push([row.levelLabel, row.order, row.code, row.name, row.streamName, row.parentName, row.tag, row.summary].map(csvCell).join(','))
  }
  const content = `\uFEFF${lines.join('\r\n')}`
  download(new Blob([content], { type: 'text/csv;charset=utf-8' }), `${safeFileName(`${scenarioTitle.value}-流程清单`)}.csv`)
}

function exportListJson() {
  const rows = filteredListRows.value
  if (!rows.length) return
  const payload = {
    scenario: scenarioTitle.value,
    order: scenarioOrder.value || null,
    baselineId: detail.value?.baselineId ?? null,
    historical: historicalView.value,
    exportedAt: new Date().toISOString(),
    filter: {
      type: listType.value,
      query: listQuery.value.trim(),
      valueStreamId: listStream.value || null,
    },
    counts: {
      matched: rows.length,
      total: allListRows.value.length,
    },
    rows: rows.map((row) => ({
      kind: row.kind,
      level: row.levelLabel,
      orderNo: row.order || null,
      code: row.code,
      name: row.name,
      valueStream: row.kind === 'ROLE' ? null : (row.streamName || null),
      activity: row.kind === 'L4' ? (row.parentName || null) : null,
      domain: row.kind === 'ROLE' ? (row.parentName || null) : null,
      tag: row.tag || null,
      summary: row.summary || null,
      assetId: String(row.asset.id),
    })),
  }
  download(new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json;charset=utf-8' }), `${safeFileName(`${scenarioTitle.value}-流程清单`)}.json`)
}

/* ---------- 浅层展开抽屉 ---------- */
interface PreviewAssetState {
  kind: 'asset'
  asset: Asset
  levelLabel: string
  streamName: string
  parentName: string
  fields: AttrRow[]
  extra: AttrRow[]
  canOpen: boolean
  detailTarget?: 'process' | 'stakeholder' | 'event' | 'component'
  previewOrigin?: 'directory' | 'value-stream' | 'context'
}

interface PreviewNodeState {
  kind: 'node'
  node: FlowNode
  diagramTitle: string
  sourceFileName: string
  slideNo: number | null
  relativePath: string
  pageKind: string
  laneName: string
  activity: Asset | null
  streamName: string
  task: Asset | null
  taskExact: boolean
  taskSummary: AttrRow[]
  incoming: string[]
  outgoing: string[]
  annotations: string[]
  relatedTasks: Asset[]
  structural: boolean
}

type PreviewState = PreviewAssetState | PreviewNodeState

const preview = ref<PreviewState | null>(null)
const previewPds = computed(() => (preview.value?.kind === 'asset' ? pdsForAsset(preview.value.asset) : null))
const previewFields = computed(() => (preview.value?.kind === 'asset' ? withoutPds(preview.value.fields) : []))
const previewExtraFields = computed(() => (preview.value?.kind === 'asset' ? withoutPds(preview.value.extra) : []))
const previewSeq = ref(0)
const editingId = ref('')
const manualOpen = ref(false)
const manualModel = ref<ManualModel>('PROCESS')
const manualAsset = ref<Asset | undefined>()
const manualDraft = ref<Draft | null>(null)
const manualVariant = ref<ProcessVariant | undefined>()
const manualTopic = ref('')
const manualParentId = ref('')
const standbyOpen = ref(false)
const addOpen = ref(false)
const importOpen = ref(false)

function openManualCreate(model: ManualModel, variant?: ProcessVariant, topic = '', parentId = '') {
  if (!canEdit.value) return
  manualModel.value = model
  manualAsset.value = undefined
  manualDraft.value = null
  manualVariant.value = variant
  manualTopic.value = topic
  manualParentId.value = parentId
  manualOpen.value = true
}

function createProcessNode() {
  openManualCreate('PROCESS', 'VALUE_STREAM', inWorkbench.value ? scenarioTitle.value : '')
}

function createValueStream() {
  openManualCreate('PROCESS', 'VALUE_STREAM', scenarioTitle.value)
}

function createActivity() {
  if (!selectedAsset.value) return
  openManualCreate('PROCESS', 'ACTIVITY', scenarioTitle.value, String(selectedAsset.value.id))
}

function createTask() {
  if (!selectedActivity.value) return
  openManualCreate('PROCESS', 'TASK', scenarioTitle.value, String(selectedActivity.value.id))
}

function createBusinessRole() {
  openManualCreate('BUSINESS_ROLE', undefined, scenarioTitle.value || currentDomain.value?.name || '')
}

const createOptions = computed<ModelAddOption[]>(() => [
  { key: 'domain', title: '领域', description: '新建业务领域并维护目的、范围与责任分工', icon: Building2 },
  { key: 'process', title: '流程资产', description: '新建价值流、活动或任务', icon: Workflow },
      { key: 'role', title: '业务角色', description: '新建流程角色', icon: Users },
  {
    key: 'template',
    title: '从模板新建',
    description: domainRecordsBusy.value ? '正在读取领域数据，请稍候' : domainRecords.value.length ? '选择已发布模板快速创建' : '暂无可用于模板新建的领域',
    icon: ListTree,
    disabled: domainRecordsBusy.value || !domainRecords.value.length,
  },
])

async function chooseCreate(key: string) {
  addOpen.value = false
  await nextTick()
  if (key === 'domain') openDomainDialog()
  else if (key === 'process') createProcessNode()
  else if (key === 'role') createBusinessRole()
  else if (key === 'template') createDomainFromTemplate()
}

function openPreview(state: PreviewState) {
  preview.value = state
  previewSeq.value += 1
  editError.value = ''
  previewOpen.value = true
}

function closePreview() {
  previewOpen.value = false
}

const previewTitle = computed(() => {
  const state = preview.value
  if (!state) return '浅层展开'
  return state.kind === 'node' ? state.node.name : state.asset.name
})

function assetLevelLabel(asset: Asset): string {
  if (asset.type === 'BUSINESS_ROLE') return '业务角色'
  if (asset.type === 'DOMAIN') return '业务领域'
  if (asset.type === 'STAKEHOLDER') return '外部干系人'
  if (asset.type === 'BUSINESS_EVENT') return '业务事件'
  if (asset.type === 'BUSINESS_COMPONENT') return '业务组件'
  const level = levelOf(asset)
  if (level === 'L2') return 'L2 价值流'
  if (level === 'L3') return 'L3 活动'
  if (level === 'L4') return 'L4 任务'
  return PROCESS_LEVEL_LABELS[level] || '流程资产'
}

function lineageOfAsset(asset: Asset): { streamName: string; parentName: string } {
  if (asset.type === 'BUSINESS_ROLE') return { streamName: firstText(asset.attributes?.domainName), parentName: '' }
  const level = levelOf(asset)
  if (level === 'L3') {
    const streamId = String(asset.attributes?.valueStreamId ?? '')
    const stream = streamById.value.get(streamId)
      || streamList.value.find((item) => item.name === String(asset.attributes?.valueStreamName || ''))
    return { streamName: stream?.name || firstText(asset.attributes?.valueStreamName), parentName: '' }
  }
  if (level === 'L4') {
    const activity = activityParentOf(asset)
    if (!activity) return { streamName: '', parentName: '' }
    const streamId = String(activity.attributes?.valueStreamId ?? '')
    const stream = streamById.value.get(streamId)
      || streamList.value.find((item) => item.name === String(activity.attributes?.valueStreamName || ''))
    return { streamName: stream?.name || '', parentName: activity.name }
  }
  return { streamName: '', parentName: '' }
}

function openAssetPreview(asset: Asset, origin: 'directory' | 'value-stream' = 'directory') {
  const keys = primaryKeysFor(asset)
  const { primary, extra } = splitAttrs(asset, keys)
  const { streamName, parentName } = lineageOfAsset(asset)
  const canOpen = asset.type === 'PROCESS'
    && ['L2', 'L3', 'L4'].includes(levelOf(asset))
    && !asset.attributes?.synthetic
    && allTreeAssets.value.some((item) => sameId(item.id, asset.id))
  openPreview({
    kind: 'asset',
    asset,
    levelLabel: assetLevelLabel(asset),
    streamName,
    parentName,
    fields: primary,
    extra,
    canOpen,
    detailTarget: 'process',
    previewOrigin: origin,
  })
}

function openValueStreamNodePreview(asset: Asset) {
  openAssetPreview(asset, 'value-stream')
}

function openContextAssetPreview(asset: Asset) {
  if (asset.type !== 'STAKEHOLDER' && asset.type !== 'BUSINESS_EVENT') return
  const keys = primaryKeysFor(asset)
  const { primary, extra } = splitAttrs(asset, keys)
  const labels = new Map(assetFields('BUSINESS', asset.type, asset.attributes).map((field) => [field.key, field.label]))
  const relabel = (rows: AttrRow[]) => rows.map((row) => ({ ...row, label: labels.get(row.key) || row.label }))
  openPreview({
    kind: 'asset',
    asset,
    levelLabel: assetLevelLabel(asset),
    streamName: '',
    parentName: '',
    fields: relabel(primary),
    extra: relabel(extra),
    canOpen: true,
    detailTarget: asset.type === 'STAKEHOLDER' ? 'stakeholder' : 'event',
    previewOrigin: 'context',
  })
}

function openContextComponentPreview(name: string) {
  const component = businessComponentByName.get(name)
  if (!component) return
  const asset: Asset = {
    id: `business-component:${component.name}`,
    code: `BC-${String(component.seq).padStart(2, '0')}`,
    name: component.name,
    domain: 'BUSINESS',
    type: 'BUSINESS_COMPONENT',
    status: 'ACTIVE',
    version: 1,
    orgId: '',
    attributes: { seq: component.seq, category: component.category, group: component.group, description: component.description },
  }
  openPreview({
    kind: 'asset',
    asset,
    levelLabel: '业务组件',
    streamName: '',
    parentName: '',
    fields: [
      { key: 'seq', label: '序号', value: String(component.seq) },
      { key: 'category', label: '一级分类', value: component.category },
      { key: 'group', label: '二级分组', value: component.group },
      { key: 'description', label: '财务公司视角说明', value: component.description },
    ],
    extra: [],
    canOpen: true,
    detailTarget: 'component',
    previewOrigin: 'context',
  })
}

function normalizeNodeName(value: unknown): string {
  return String(value ?? '').replace(/\s+/g, '').replace(/[（）()【】\[\]]/g, '').toLowerCase()
}

function onDiagramNodeClick(payload: { node: FlowNode; diagram: ProcessDiagram | null; lane: FlowLane | null }) {
  const activity = selectedActivity.value
  const sourceDiagram = payload.diagram
  const flowDoc: FlowDoc = sourceDiagram?.flow || { width: 0, height: 0, nodes: [], edges: [], lanes: [], annotations: [] }
  const rawId = String(payload.node.rawId ?? '')
  const tasks = selectedActivityTasks.value
  let task: Asset | null = rawId ? tasks.find((item) => sameId(item.id, rawId)) || null : null
  let taskExact = Boolean(task)
  if (!task) {
    const exactName = String(payload.node.name ?? '').trim()
    if (exactName) {
      const byExactName = tasks.find((item) => String(item.attributes?.flowName || item.name || '').trim() === exactName)
      if (byExactName) {
        task = byExactName
        taskExact = true
      }
    }
  }
  if (!task) {
    const target = normalizeNodeName(payload.node.name)
    if (target) {
      const byNormalized = tasks.find((item) => {
        const candidate = normalizeNodeName(firstText(item.attributes?.flowName, item.name))
        return Boolean(candidate) && (candidate === target || candidate.includes(target) || target.includes(candidate))
      })
      if (byNormalized) task = byNormalized
    }
  }
  const targetName = normalizeNodeName(payload.node.name)
  const relatedTasks = task
    ? []
    : tasks.filter((item) => {
      const candidate = normalizeNodeName(firstText(item.attributes?.flowName, item.name))
      return Boolean(candidate && targetName) && (candidate.includes(targetName) || targetName.includes(candidate))
    }).slice(0, 8)

  const nodeById = new Map((flowDoc.nodes || []).map((item) => [item.id, item]))
  const incoming = Array.from(new Set((flowDoc.edges || [])
    .filter((edge) => edge.to === payload.node.id)
    .map((edge) => firstText(nodeById.get(edge.from)?.name, edge.from))))
  const outgoing = Array.from(new Set((flowDoc.edges || [])
    .filter((edge) => edge.from === payload.node.id)
    .map((edge) => firstText(nodeById.get(edge.to)?.name, edge.to))))

  let laneName = payload.lane?.name || ''
  if (!laneName && payload.node.laneId) {
    laneName = (flowDoc.lanes || []).find((lane) => lane.id === payload.node.laneId)?.name || ''
  }
  const activityAttrs = activity?.attributes || {}
  const streamId = String(activityAttrs.valueStreamId ?? '')
  const stream = streamById.value.get(streamId)
    || streamList.value.find((item) => item.name === String(activityAttrs.valueStreamName || ''))
    || null
  const taskSummary = task ? buildAttrRows(task, ['pds', 'businessRole', 'operationMode', 'primaryEntity', 'definition']) : []
  const annotations = (flowDoc.annotations || [])
    .map((item) => String(item.text ?? '').trim())
    .filter(Boolean)

  openPreview({
    kind: 'node',
    node: payload.node,
    diagramTitle: firstText(sourceDiagram?.title, flowDoc.title, activity?.name) || '流程图',
    sourceFileName: sourceDiagram?.sourceFileName ? String(sourceDiagram.sourceFileName) : '',
    slideNo: sourceDiagram?.slideNo ?? null,
    relativePath: sourceDiagram?.relativePath ? String(sourceDiagram.relativePath) : '',
    pageKind: sourceDiagram?.pageKind ? String(sourceDiagram.pageKind) : '',
    laneName: laneName || '未分泳道',
    activity,
    streamName: stream?.name || firstText(activityAttrs.valueStreamName),
    task,
    taskExact,
    taskSummary,
    incoming,
    outgoing,
    annotations,
    relatedTasks,
    structural: String(sourceDiagram?.id || '').startsWith('structural:'),
  })
}

const previewGoLabel = computed(() => {
  const state = preview.value
  if (!state) return ''
  if (state.kind === 'node') return state.task ? '查看任务详情' : state.activity ? '定位所属活动' : ''
  return state.canOpen ? '查看详情' : ''
})

const previewEditTarget = computed<Asset | null>(() => {
  if (!canEdit.value) return null
  const state = preview.value
  if (!state) return null
  if (state.kind === 'node') return state.task || state.activity
  return state.asset.type === 'PROCESS' && !state.asset.attributes?.synthetic ? state.asset : null
})

const previewEditLabel = computed(() => {
  const state = preview.value
  if (!state) return '编辑'
  if (state.kind === 'node') return state.task ? '编辑任务' : '编辑活动'
  return `编辑${PROCESS_LEVEL_LABELS[levelOf(state.asset)] || '资产'}`
})

function goFromPreview() {
  const state = preview.value
  if (!state) return
  if (state.kind === 'node') {
    const target = state.task || state.activity
    previewOpen.value = false
    if (target) chooseNode(target, 'swimlane')
    return
  }
  if (!state.canOpen) return
  previewOpen.value = false
  const target = state.detailTarget || 'process'
  if (target === 'component') {
    void router.push({ path: '/business', query: { tab: 'capability', dimension: 'component', component: state.asset.name } })
    return
  }
  if (target === 'stakeholder' || target === 'event') {
    void router.push(businessTarget(state.asset))
    return
  }
  if (state.previewOrigin === 'value-stream') {
    domainPage.value = 'directory'
    chooseNode(state.asset, 'swimlane')
    return
  }
  chooseNode(state.asset)
}

function goTaskFromPreview(task: Asset) {
  previewOpen.value = false
  chooseNode(task, 'swimlane')
}

/* ---------- 编辑入口（创建草稿） ---------- */
function isEditing(asset: Asset | null | undefined): boolean {
  return Boolean(asset) && editingId.value === String(asset?.id)
}

async function editAsset(asset: Asset) {
  if (!canEdit.value || !asset || asset.attributes?.synthetic) return
  editingId.value = String(asset.id)
  editError.value = ''
  try {
    const full = await loadFull(asset, false)
    const latest = full
    if (!latest) throw new Error(fullError.value || '无法读取流程资产最新版本。')
    let existingDraft: Draft | null = null
    try {
      const drafts = await myDrafts()
      existingDraft = drafts.find((item) => item.status === 'DRAFT' && String(item.assetId) === String(latest.id)) || null
    } catch {
      existingDraft = null
    }
    manualModel.value = 'PROCESS'
    manualDraft.value = existingDraft
    manualAsset.value = existingDraft ? undefined : latest
    manualVariant.value = variantOfAsset(latest)
    manualTopic.value = String(latest.attributes?.topic || latest.attributes?.domainName || scenarioTitle.value || '')
    manualParentId.value = ''
    manualOpen.value = true
    previewOpen.value = false
  } catch (error) {
    editError.value = errorText(error)
  } finally {
    editingId.value = ''
  }
}

async function editFromPreview() {
  const target = previewEditTarget.value
  if (target) await editAsset(target)
}

/* ---------- 新增领域（创建草稿） ---------- */
const domainOpen = ref(false)
const domainCode = ref('')
const domainName = ref('')
const domainForm = ref<Record<string, unknown>>({})
const domainBusy = ref(false)
const domainError = ref('')
const domainFieldList = assetFields('BUSINESS', 'DOMAIN')

function openDomainDialog() {
  if (!canEdit.value) return
  openManualCreate('DOMAIN')
}

async function createDomain() {
  if (domainBusy.value || !canEdit.value) return
  const code = domainCode.value.trim()
  const name = domainName.value.trim()
  if (!code || !name) {
    domainError.value = '请填写领域编码和领域名称。'
    return
  }
  domainBusy.value = true
  domainError.value = ''
  try {
    const attrs: Data = {}
    for (const [key, value] of Object.entries(domainForm.value)) {
      if (value == null) continue
      if (typeof value === 'string' && !value.trim()) continue
      attrs[key] = value
    }
    const created = await draft('DOMAIN', code, name, attrs)
    domainOpen.value = false
    await router.push({ path: '/modeling', query: { draft: String(created.id) } })
  } catch (error) {
    domainError.value = errorText(error)
  } finally {
    domainBusy.value = false
  }
}

/* ---------- 领域属性维护（共享建模工具） ---------- */
function domainAsset(domain: DomainRecord): Asset {
  return {
    id: domain.id, code: domain.code, name: domain.name, domain: 'BUSINESS', type: 'DOMAIN', status: 'ACTIVE',
    version: domain.version, orgId: '',
    attributes: {
      domainLevelName: domain.domainLevelName, serviceClass: domain.serviceClass, purpose: domain.purpose,
      definition: domain.definition, scope: domain.scope, scopeInclude: domain.scopeInclude,
      scopeExclude: domain.scopeExclude, capabilityText: domain.capabilityText, executiveRole: domain.executiveRole,
      systems: domain.systems, departments: domain.departments, standardCode: domain.standardCode || '',
      sourceCode: domain.sourceCode || '',
    },
  }
}
const domainToolGraph = computed(() => ({ nodes: domainRecords.value.map(domainAsset), edges: [] }))
async function waitForDomainTools(): Promise<InstanceType<typeof BusinessMap> | null> {
  for (let attempt = 0; attempt < 30 && !toolsRef.value; attempt += 1) {
    await nextTick()
    if (!toolsRef.value) await new Promise((resolve) => window.setTimeout(resolve, 25))
  }
  return toolsRef.value
}
async function runDomainTools(action: (tools: InstanceType<typeof BusinessMap>) => void) {
  if (!canEdit.value) return
  const tools = await waitForDomainTools()
  if (tools) action(tools)
}
function createDomainFromTemplate() { void runDomainTools((tools) => tools.openTemplates()) }
async function fullDomainAsset(domain: DomainRecord): Promise<Asset> {
  return api<Asset>(`/modeling/assets/${segment(domain.id)}?version=${segment(String(domain.version))}`, { timeout: 60000 })
}
async function openEditDomain(domain?: DomainRecord) {
  if (!domain || !canEdit.value || domainToolBusy.value) return
  domainToolBusy.value = true
  domainToolError.value = ''
  try {
    const asset = await fullDomainAsset(domain)
    manualModel.value = 'DOMAIN'
    manualAsset.value = asset
    manualDraft.value = null
    manualVariant.value = undefined
    manualTopic.value = ''
    manualParentId.value = ''
    manualOpen.value = true
  } catch (failure) { domainToolError.value = errorText(failure) }
  finally { domainToolBusy.value = false }
}
async function openRetireDomain(domain?: DomainRecord) {
  if (!domain || !canEdit.value || domainToolBusy.value) return
  domainToolBusy.value = true
  domainToolError.value = ''
  try {
    const asset = await fullDomainAsset(domain)
    await runDomainTools((tools) => tools.retireBusinessObject(asset))
  } catch (failure) { domainToolError.value = errorText(failure) }
  finally { domainToolBusy.value = false }
}
</script>

<template>
  <div class="process-model">
    <Transition name="pm-view" mode="out-in">
      <!-- 流程总览 -->
      <div v-if="!inWorkbench" key="overview" class="pm-overview">
        <p v-if="historicalView" class="pm-banner is-readonly">
          <Info :size="14" />
          <span>历史基线只读：仅统计基线内流程模型资产；源资料泳道图不随基线版本化。</span>
        </p>
        <p v-if="legacyMode && !historicalView" class="pm-banner is-legacy" role="status">
          <Info :size="14" />
          <span>兼容模式：领域数据通过模型图谱实时聚合；模型图标记暂不可用。</span>
        </p>
        <p v-if="locateBusy" class="pm-banner is-info" role="status">
          <Loader2 class="spin" :size="14" /><span>正在定位流程资产…</span>
        </p>
        <p v-if="locateError" class="inline-error" role="alert">{{ locateError }}</p>
        <p v-if="sourceMigrationNotice" class="pm-banner is-info" role="status">
          <Info :size="14" />
          <span>{{ sourceMigrationNotice }}</span>
          <button type="button" class="link" @click="sourceMigrationNotice = ''">知道了</button>
        </p>

        <template v-if="summaryBusy && !summary">
          <div class="pm-skeleton" role="status" aria-live="polite">
            <div class="pm-sk-stats">
              <div v-for="n in 5" :key="n" class="pm-sk-stat"><span class="pm-sk-line w-50" /><span class="pm-sk-line w-70 tall" /></div>
            </div>
            <div class="pm-sk-toolbar"><span class="pm-sk-line w-30 tall" /><span class="pm-sk-line w-20 tall" /><span class="pm-sk-line w-20 tall" /></div>
            <div class="pm-sk-grid">
              <div v-for="n in 6" :key="n" class="pm-sk-card">
                <span class="pm-sk-line w-30" />
                <span class="pm-sk-line w-80 tall" />
                <span class="pm-sk-line w-60" />
                <span class="pm-sk-line w-90" />
              </div>
            </div>
            <span class="pm-sr">正在读取流程总览…</span>
          </div>
        </template>

        <div v-else-if="summaryError && !summary" class="panel pm-state" role="alert">
          <CircleAlert :size="24" />
          <h3>流程总览加载失败</h3>
          <p>{{ summaryError }}</p>
          <div class="pm-state-actions">
            <button type="button" class="button primary" @click="loadSummary(true)"><RefreshCw :size="14" />重新加载</button>
          </div>
        </div>

        <template v-else-if="summary">
          <ModelBar :metrics="overviewMetrics" :readonly="historicalView">
            <template #controls>
              <div class="segmented pm-overview-tabs" role="group" aria-label="领域视图切换">
                <button type="button" :aria-pressed="overviewView === 'blocks'" @click="setOverviewView('blocks')">
                  <LayoutGrid :size="14" aria-hidden="true" />领域分块图
                </button>
                <button type="button" :aria-pressed="overviewView === 'directory'" @click="setOverviewView('directory')">
                  <ListTree :size="14" aria-hidden="true" />领域目录
                </button>
              </div>
            </template>
            <template #actions>
              <button v-if="canEdit" type="button" class="button primary" @click="addOpen = true"><Plus :size="14" aria-hidden="true" />新增</button>
              <button v-if="canEdit" type="button" class="button" @click="standbyOpen = true">备用与待发布</button>
              <button v-if="canEdit" type="button" class="button" @click="importOpen = true">导入清单</button>
              <button v-if="!historicalView" type="button" class="button" @click="openLedger">图纸台账</button>
            </template>
          </ModelBar>

          <p v-if="domainRecordsError" class="pm-banner is-legacy" role="alert">
            <Info :size="14" /><span>领域属性加载失败：{{ domainRecordsError }}</span>
            <button type="button" class="link" @click="loadDomainRecords(true)">重试</button>
          </p>

          <Transition name="model-view-swap" mode="out-in">
          <div :key="overviewView" class="pm-overview-body" :class="{ 'is-blocks': overviewView === 'blocks' }">
            <DirectoryTree
              v-if="overviewView === 'directory'"
              ref="overviewTree"
              class="pm-overview-tree"
              title="领域流程目录"
              :rows="overviewDirRows"
              :total="scenarios.length"
              :meta="overviewDirMeta"
              :expand-only="isOverviewFolder"
              empty-text="当前基线暂无领域流程。"
              search-placeholder="搜索领域或编码"
              :context-menu="false"
              @select="selectOverviewDomain"
            />
            <div class="pm-overview-main">
          <ModelSearchWindow v-model="overviewQuery" v-model:conditions="searchConditions" :fields="PDS_SEARCH_FIELDS" placeholder="搜索名称或编号" />
          <div class="panel pm-toolbar">
            <ModelSelect v-model="overviewLevelFilter" class="model-filter-select" :options="overviewLevelFilterOptions" aria-label="按业务领域层级筛选" />
            <ModelSelect v-model="overviewServiceFilter" class="model-filter-select" :options="overviewServiceFilterOptions" aria-label="按产品服务分类筛选" />
            <div class="pm-filter-chips" role="group" aria-label="按源图覆盖筛选领域">
              <button
                v-for="option in filterOptions"
                :key="option.key"
                type="button"
                class="pm-filter-chip"
                :class="{ 'is-on': overviewFilter === option.key }"
                :aria-pressed="overviewFilter === option.key"
                @click="overviewFilter = option.key"
              >
                {{ option.label }}<em>{{ option.count }}</em>
              </button>
            </div>
            <label class="pm-sort">
              <span>排序</span>
              <ModelSelect v-model="overviewSort" :options="overviewSortOptions" aria-label="领域排序方式" />
            </label>
            <button v-if="hasActiveOverviewFilter" type="button" class="link pm-clear-filter" @click="clearOverviewFilter">清除筛选</button>
            <span v-if="summaryBusy" class="pm-updating" role="status"><Loader2 class="spin" :size="13" />正在刷新…</span>
          </div>

          <p v-if="summaryError && summary" class="inline-error pm-inline-alert" role="alert">
            {{ summaryError }}
            <button type="button" class="link" @click="loadSummary(true)">重试</button>
          </p>

          <div class="pm-result-line" role="status">
            <span>共显示 <b>{{ filteredScenarios.length }}</b> 个领域<template v-if="hasActiveOverviewFilter">（全部 {{ scenarios.length }} 个）</template><template v-if="overviewView === 'blocks'"> · <b>{{ domainBlocks.length }}</b> 个业务领域层级 · <b>{{ domainBlockCategoryCount }}</b> 个产品服务分类</template></span>
            <span v-if="!historicalView && !legacyMode" class="pm-legend">
              <i class="pm-dot is-ok"></i>源图完整
              <i class="pm-dot is-warn"></i>待补源图
            </span>
          </div>

          <div v-if="groupSwitching" class="pm-grid-loading" role="status" aria-live="polite">
            <Loader2 class="spin" :size="18" />
            <span>正在切换分组…</span>
          </div>
          <template v-else-if="filteredScenarios.length">
            <div v-if="overviewView === 'blocks'" class="db-board" role="list" aria-label="领域分块图">
              <section
                v-for="block in domainBlocks"
                :key="block.key"
                class="db-block"
                :class="`is-${block.tone}`"
                role="listitem"
                :aria-label="`${block.label}：${block.categories.length} 个产品服务分类，共 ${block.entryCount} 个领域`"
              >
                <header class="db-rail">
                  <span class="db-rail-icon" aria-hidden="true">
                    <Layers v-if="block.tone === 'product'" :size="22" />
                    <Building2 v-else-if="block.tone === 'management'" :size="22" />
                    <Users v-else-if="block.tone === 'customer'" :size="22" />
                    <LayoutGrid v-else :size="22" />
                  </span>
                  <h3>{{ block.label }}</h3>
                  <small>{{ block.entryCount }} 个领域</small>
                  <em>{{ block.categories.length }} 个分类</em>
                </header>
                <div class="db-cats">
                  <section
                    v-for="category in block.categories"
                    :key="category.key"
                    class="db-cat"
                    :aria-label="`${category.label}：${category.entries.length} 个领域`"
                  >
                    <header class="db-cat-head">
                      <h4>{{ category.label }}</h4>
                      <span class="db-cat-count">{{ category.entries.length }}</span>
                    </header>
                    <div class="db-block-nodes">
                      <button
                        v-for="entry in category.entries"
                        :key="entry.item.topic"
                        type="button"
                        class="db-node"
                        :class="{ 'is-active': blockPreviewTopic === entry.item.topic }"
                        :title="entry.item.topic"
                        :aria-label="`${entry.item.topic}，查看领域速览`"
                        aria-haspopup="dialog"
                        @click="openBlockPreview(entry)"
                      >{{ entry.item.topic }}</button>
                    </div>
                  </section>
                </div>
              </section>
            </div>
            <div v-else class="panel process-pds-list">
              <ModelPdsList :rows="overviewListRows" resize-key="process-domain" @select="selectOverviewRow" empty-text="当前条件下没有领域流程。" />
            </div>
          </template>

          <div v-else class="panel pm-empty">
            <Search :size="24" />
              <h3>{{ scenarios.length ? '没有符合筛选条件的领域' : '当前基线暂无领域' }}</h3>
            <p v-if="!scenarios.length">请先在导入中心发布包含流程模型数据的基线。</p>
            <button v-if="hasActiveOverviewFilter" type="button" class="button" @click="clearOverviewFilter">清除筛选</button>
          </div>
            </div>
          </div>
          </Transition>
        </template>

        <div v-else class="panel pm-empty">
          <Layers :size="24" />
            <h3>暂无领域数据</h3>
          <button type="button" class="button" @click="loadSummary(true)"><RefreshCw :size="14" />刷新</button>
        </div>
      </div>

        <!-- 领域工作台 -->
      <div v-else key="workbench" class="pm-workbench">
        <div class="panel pm-wb-head">
          <button type="button" class="button pm-back" @click="backToOverview">
            <ArrowLeft :size="15" />返回列表
          </button>
          <div class="pm-wb-title">
            <span class="pm-order pm-order-lg">{{ scenarioOrder || '—' }}</span>
            <div class="pm-wb-title-text">
              <h2>{{ scenarioTitle }}</h2>
              <small v-if="detail && !detailBusy">
                价值流 {{ streamList.length }} · 活动 {{ activityList.length }} · 任务 {{ taskList.length }} · 角色 {{ roleList.length }}
                <template v-if="sourceAvailable"> · 源图覆盖 {{ detailCoveredCount }} / {{ activityList.length }}<template v-if="missingDiagramItems.length">（待补 {{ missingDiagramItems.length }}）</template></template>
              </small>
              <small v-else-if="detail?.order">目录序号 {{ detail.order }}</small>
            </div>
          </div>
          <label class="pm-scenario-switch">
              <span>切换领域</span>
              <ModelSelect :model-value="scenarioParam" :options="scenarioSelectOptions" aria-label="切换领域" :disabled="!scenarios.length || summaryBusy" @change="onSwitchScenario" />
          </label>
        </div>

        <div class="panel pm-domain-page-bar">
          <div class="segmented pm-domain-page-tabs" role="group" aria-label="领域详情页">
            <button type="button" :aria-pressed="domainPage === 'summary'" @click="setDomainPage('summary')">
              <Info :size="14" aria-hidden="true" />PDS信息
            </button>
            <button type="button" :aria-pressed="domainPage === 'context'" @click="setDomainPage('context')">
              <Network :size="14" aria-hidden="true" />上下文背景图
            </button>
            <button type="button" :aria-pressed="domainPage === 'value-stream'" @click="setDomainPage('value-stream')">
              <Workflow :size="14" aria-hidden="true" />价值流图
            </button>
            <button type="button" :aria-pressed="domainPage === 'directory'" @click="setDomainPage('directory')">
              <ListTree :size="14" aria-hidden="true" />目录列表
            </button>
            <button type="button" :aria-pressed="domainPage === 'er'" @click="setDomainPage('er')">
              <ImageIcon :size="14" aria-hidden="true" />领域ER图
            </button>
          </div>
        </div>

        <Transition name="model-view-swap" mode="out-in">
        <div :key="domainPage" class="pm-domain-page">
        <section v-if="currentDomain && domainPage === 'summary'" class="panel pm-domain-panel" :aria-label="`PDS信息 ${currentDomain.name}`">
          <header class="pm-domain-panel-head">
            <div class="pm-domain-panel-title">
              <span class="pm-domain-kind">{{ currentDomain.domainLevelName || '业务领域' }}</span>
              <h3>PDS信息</h3>
              <small>产品服务分类：{{ currentDomain.serviceClass || '未分类' }} · 业务领域编码：{{ currentDomain.code }}</small>
            </div>
            <div class="pm-domain-panel-actions">
              <button v-if="canEdit" type="button" class="link" :disabled="domainToolBusy" @click="openEditDomain(currentDomain)">
                <Pencil :size="12" aria-hidden="true" />编辑领域
              </button>
              <button v-if="canEdit" type="button" class="link" @click="createValueStream">
                <Plus :size="12" aria-hidden="true" />新增价值流
              </button>
              <button v-if="canEdit" type="button" class="link" @click="createBusinessRole">
                <Users :size="12" aria-hidden="true" />新增角色
              </button>
              <button v-if="canEdit" type="button" class="link pm-domain-retire" :disabled="domainToolBusy" @click="openRetireDomain(currentDomain)">申请退役</button>
            </div>
          </header>
          <p v-if="domainToolError" class="inline-error" role="alert">{{ domainToolError }}</p>
          <PdsSection
            :purpose="currentDomain.purpose"
            :definition="currentDomain.definition"
            :scope="currentDomain.scope"
            scope-label="范围-描述"
          />
          <div class="pm-domain-extra">
            <div class="pm-domain-extra-row is-two">
              <div><span>范围-包括</span><p>{{ currentDomain.scopeInclude || '—' }}</p></div>
              <div><span>范围-不包括</span><p>{{ currentDomain.scopeExclude || '—' }}</p></div>
            </div>
            <div class="pm-domain-extra-row">
              <div><span>能力描述</span><p>{{ currentDomain.capabilityText || '—' }}</p></div>
            </div>
            <div class="pm-domain-extra-row is-three">
              <div>
                <span>执行角色</span>
                <div v-if="currentDomainRoles.length" class="pm-domain-tags">
                  <i v-for="name in currentDomainRoles" :key="name">
                    <button
                      v-if="domainRoleByName.has(name)"
                      type="button"
                      class="pm-domain-role-link"
                      :title="`查看业务角色：${name}`"
                      @click="openAssetPreview(domainRoleByName.get(name)!)"
                    >{{ name }}</button>
                    <template v-else>{{ name }}</template>
                  </i>
                </div>
                <p v-else>—</p>
              </div>
              <div>
                <span>关联系统</span>
                <div v-if="currentDomainSystems.length" class="pm-domain-tags is-soft">
                  <i v-for="name in currentDomainSystems" :key="name"><ModelReferenceValue field-key="systems" :value="name" /></i>
                </div>
                <p v-else>—</p>
              </div>
              <div>
                <span>相关部门</span>
                <div v-if="currentDomainDepartments.length" class="pm-domain-tags">
                  <i v-for="name in currentDomainDepartments" :key="name"><ModelReferenceValue field-key="departments" :value="name" /></i>
                </div>
                <p v-else>—</p>
              </div>
            </div>
          </div>
        </section>

        <p v-if="historicalView" class="pm-banner is-readonly">
          <Info :size="14" />
          <span>历史基线只读：展示基线内流程资产；源资料泳道图不随基线版本化，右侧为结构泳道图。</span>
        </p>
        <p v-if="legacyMode && !historicalView" class="pm-banner is-legacy" role="status">
          <Info :size="14" />
          <span>兼容模式：领域数据通过模型图谱实时聚合；模型图标记暂不可用。</span>
        </p>
        <p v-if="locateBusy" class="pm-banner is-info" role="status"><Loader2 class="spin" :size="14" /><span>正在定位流程资产…</span></p>
        <p v-if="locateError" class="inline-error" role="alert">{{ locateError }}</p>

        <section v-if="domainPage === 'directory' && detail && !detailBusy && viewParam !== 'list' && missingDiagramItems.length" class="panel pm-missing" :class="{ 'is-collapsed': missingListCollapsed }">
          <button type="button" class="pm-missing-head" :aria-expanded="!missingListCollapsed" @click="missingListCollapsed = !missingListCollapsed">
            <CircleAlert :size="15" class="pm-missing-icon" />
            <strong class="pm-missing-title">待补源泳道图 <em>{{ missingDiagramItems.length }}</em> 个活动</strong>
            <span class="pm-missing-sub">分布在 {{ missingStreamCount }} 个价值流</span>
            <ChevronDown :size="15" class="pm-missing-caret" />
          </button>
          <div class="pm-missing-fold">
            <div class="pm-missing-body">
              <div class="pm-missing-chips">
                <button
                  v-for="item in missingDiagramItems"
                  :key="item.activity.id"
                  type="button"
                  class="pm-missing-chip"
                  :class="{ 'is-cur': selectedActivity && sameId(selectedActivity.id, item.activity.id) }"
                  :title="`${item.streamName} · ${item.taskCount} 个 L4 任务`"
                  @click="jumpToMissingActivity(item.activity)"
                >
                  <span class="pm-missing-chip-no">{{ item.activity.attributes.orderNo || '—' }}</span>
                  <span class="pm-missing-chip-name">{{ item.activity.name }}</span>
                  <small>{{ item.streamName }}</small>
                </button>
              </div>
            </div>
          </div>
        </section>

        <div v-if="!detail && detailBusy" class="pm-layout pm-layout-skeleton" role="status" aria-live="polite">
          <div class="panel pm-tree-panel pm-sk-tree">
            <span class="pm-sk-line w-40 tall" />
            <span v-for="n in 7" :key="n" class="pm-sk-line" :style="{ width: `${82 - (n % 3) * 13}%` }" />
            <span class="pm-sr">正在读取领域流程目录…</span>
          </div>
          <div class="panel pm-sk-detail">
            <span class="pm-sk-line w-30" />
            <span class="pm-sk-line w-60 tall" />
            <span class="pm-sk-line w-90" />
            <div class="pm-sk-canvas">
            <Loader2 class="spin" :size="22" /><span>正在读取领域流程模型…</span>
            </div>
          </div>
        </div>

        <div v-else-if="!detail && detailError" class="panel pm-state" role="alert">
          <CircleAlert :size="24" />
          <h3>领域流程模型读取失败</h3>
          <p>{{ detailError }}</p>
          <div class="pm-state-actions">
            <button type="button" class="button primary" @click="loadScenario(scenarioParam, true)"><RefreshCw :size="14" />重新加载</button>
            <button type="button" class="button" @click="backToOverview">返回流程总览</button>
          </div>
        </div>

        <template v-else-if="detail">
          <p v-if="detailError" class="inline-error" role="alert">
            {{ detailError }}
            <button type="button" class="link" @click="loadScenario(scenarioParam, true)">重试</button>
          </p>

          <template v-if="domainPage === 'er'">
            <DomainErDiagram
              :domain-name="scenarioTitle"
              :baseline="baseline"
              :focus-entity-id="erFocusEntityId"
              :focus-object-id="erFocusObjectId"
              :focus-diagram-id="erFocusDiagramId"
              :focus-page-no="erFocusPageNo"
            />
          </template>

          <template v-else-if="domainPage === 'context'">
            <div v-if="contextBusy && !contextAssets" class="panel pm-state pm-context-state" role="status" aria-live="polite">
              <Loader2 class="spin" :size="22" />
              <h3>正在读取领域上下文…</h3>
            </div>
            <div v-else-if="contextError" class="panel pm-state pm-context-state" role="alert">
              <CircleAlert :size="24" />
              <h3>领域上下文背景数据读取失败</h3>
              <p>{{ contextError }}</p>
              <div class="pm-state-actions">
                <button type="button" class="button primary" @click="loadContextAssets(true)"><RefreshCw :size="14" />重新加载</button>
              </div>
            </div>
            <DomainContextDiagram
              v-else
              :domain="currentDomain"
              :domain-name="scenarioTitle"
              :capabilities="contextCapabilities"
              :stakeholders="contextStakeholders"
              :events="contextEvents"
              @select-asset="openContextAssetPreview"
              @select-component="openContextComponentPreview"
            />
          </template>

          <template v-else-if="domainPage === 'value-stream'">
            <DomainValueStreamDiagram
              :domain-name="scenarioTitle"
              :streams="streamList"
              :activities="activityList"
              @select="openValueStreamNodePreview"
            />
          </template>

          <template v-else-if="domainPage === 'directory'">
            <div class="panel pm-dir-toolbar">
              <div class="segmented pm-view-tabs" role="group" aria-label="目录视图切换">
                <button type="button" :aria-pressed="viewParam === 'swimlane'" @click="setView('swimlane')">
                  <Workflow :size="15" aria-hidden="true" />泳道工作台
                </button>
                <button type="button" :aria-pressed="viewParam === 'list'" @click="setView('list')">
                  <ListTree :size="15" aria-hidden="true" />流程清单
                </button>
              </div>
            </div>

            <!-- 流程清单 -->
          <Transition name="model-view-swap" mode="out-in">
          <section v-if="viewParam === 'list'" key="list" class="panel pm-list-panel">
            <div class="pm-list-tools">
              <label class="search pm-list-search">
                <Search :size="15" />
              <input v-model="listQuery" type="search" placeholder="搜索名称、编号或角色" aria-label="搜索流程清单" />
              </label>
              <div class="segmented pm-list-types" role="group" aria-label="按类型筛选">
                <button type="button" :aria-pressed="listType === 'all'" @click="listType = 'all'">全部</button>
                <button type="button" :aria-pressed="listType === 'L3'" @click="listType = 'L3'">活动</button>
                <button type="button" :aria-pressed="listType === 'L4'" @click="listType = 'L4'">任务</button>
                <button type="button" :aria-pressed="listType === 'ROLE'" @click="listType = 'ROLE'">角色</button>
              </div>
              <label class="pm-stream-filter">
                <span>价值流</span>
                <ModelSelect v-model="listStream" :options="listStreamFilterOptions" aria-label="按价值流筛选" />
              </label>
              <button v-if="hasListFilter" type="button" class="link" @click="clearListFilter">清除筛选</button>
              <div class="pm-list-export">
                <button type="button" class="button" :disabled="!filteredListRows.length" @click="exportListCsv">
                  <FileSpreadsheet :size="14" />导出 CSV · {{ filteredListRows.length }}
                </button>
                <button type="button" class="button" :disabled="!filteredListRows.length" @click="exportListJson">
                  <FileJson :size="14" />导出 JSON
                </button>
              </div>
            </div>
            <div class="pm-list-summary">
              <span>共 {{ allListRows.length }} 条流程清单，当前筛选后 <b>{{ filteredListRows.length }}</b> 条</span>
              <small>角色 {{ roleList.length }} 个 · 不归属具体价值流</small>
            </div>
            <div v-if="allListRows.length" class="pm-list-scroll">
            <div class="pm-list-table" role="table" aria-label="流程清单">
                <div class="pm-list-row pm-list-head" role="row">
                  <span role="columnheader">层级</span>
                  <span role="columnheader">序号</span>
                  <span role="columnheader">名称 / 编码</span>
                  <span role="columnheader">所属价值流</span>
                  <span role="columnheader">所属活动 / 领域</span>
                  <span role="columnheader">角色 / 操作类型 / 图</span>
                  <span role="columnheader">说明</span>
                  <span role="columnheader" aria-hidden="true"></span>
                </div>
                <button
                  v-for="row in filteredListRows"
                  :key="row.key"
                  type="button"
                  class="pm-list-row pm-list-item"
                  role="row"
                  @click="onListRow(row)"
                >
                  <span role="cell"><i class="pm-level-tag" :class="row.kind === 'ROLE' ? 'is-role' : levelClass(row.kind)">{{ row.levelLabel }}</i></span>
                  <span role="cell" class="pm-list-order">{{ row.order || '—' }}</span>
                  <span role="cell" class="pm-list-name">
                    <strong>{{ row.name }}</strong>
                    <small>{{ row.code }}</small>
                  </span>
                  <span role="cell" class="pm-list-text">{{ row.streamName || '—' }}</span>
                  <span role="cell" class="pm-list-text">{{ row.parentName || '—' }}</span>
                  <span role="cell" class="pm-list-text">{{ row.tag || '—' }}</span>
                  <span role="cell" class="pm-list-text pm-list-desc" :title="row.summary">{{ row.summary || '—' }}</span>
                  <span role="cell" class="pm-list-go"><ChevronRight :size="15" /></span>
                </button>
              </div>
            </div>
            <div v-else class="pm-empty pm-empty-inline">
              <ListTree :size="24" />
              <h3>当前领域暂无流程清单数据</h3>
              <p>价值流、活动、任务与角色均为空。</p>
            </div>
            <div v-if="allListRows.length && !filteredListRows.length" class="pm-empty pm-empty-inline">
              <Search :size="24" />
              <h3>没有匹配当前筛选条件的流程项</h3>
              <button type="button" class="button" @click="clearListFilter">清除筛选</button>
            </div>
          </section>

          <!-- 泳道工作台 -->
          <div v-else key="swimlane" class="pm-layout">
            <DirectoryTree
              class="panel tree-panel pm-tree-panel"
              title="流程目录"
              :rows="treeRows"
              :total="treeTotal"
              :selected-id="selectedKey"
              :editor="false"
              :historical="true"
              :meta="dirMeta"
              empty-text="当前领域暂无流程节点。"
              search-placeholder="搜索价值流或活动"
              @select="onTreeSelect"
              @locate="onTreeSelect"
              @open-detail="onTreeOpenDetail"
            />

            <div class="pm-main">
              <Transition name="pm-panel" mode="out-in">
                <!-- L2 价值流 -->
                <section v-if="selectedAsset && selectedLevel === 'L2' && !selectedAsset.attributes?.synthetic" :key="`l2-${selectedAsset.id}`" class="panel pm-detail pm-l2">
                  <header class="pm-detail-head">
                    <nav class="pm-crumbs" aria-label="流程层级路径">
                      <button type="button" class="pm-crumb" @click="backToOverview">{{ scenarioTitle }}</button>
                      <ChevronRight :size="13" />
                      <span class="pm-crumb is-cur">价值流</span>
                    </nav>
                    <div class="pm-title-row">
                      <span class="pm-level-pill" :class="levelClass('L2')">L2 价值流</span>
                      <h3>{{ selectedAsset.name }}</h3>
                      <span v-if="selectedAsset.attributes.orderNo" class="pm-chip">{{ selectedAsset.attributes.orderNo }}</span>
                      <button v-if="canEdit" type="button" class="button pm-edit-btn" :disabled="isEditing(selectedAsset)" @click="editAsset(selectedAsset)">
                        <Pencil :size="14" />{{ isEditing(selectedAsset) ? '正在打开编辑窗口…' : '编辑价值流' }}
                      </button>
                      <button v-if="canEdit" type="button" class="button pm-edit-btn" @click="createActivity">
                        <Plus :size="14" />新增活动
                      </button>
                    </div>
                    <p class="pm-code-line">
                      编码 <code>{{ selectedAsset.code }}</code>
                    </p>
                    <p v-if="editError" class="inline-error" role="alert">{{ editError }}</p>
                  </header>

                  <div class="pm-detail-body">
                    <div class="pm-pds-block">
                      <PdsSection v-if="selectedPds" v-bind="selectedPds" />
                    </div>
                    <section class="pm-subpanel">
                      <div class="pm-sec-head"><h4>价值流属性</h4><span class="pm-sec-count">{{ selectedPrimaryFields.length }} 项</span></div>
                      <dl v-if="selectedPrimaryFields.length" class="pm-def-grid">
                        <div v-for="row in selectedPrimaryFields" :key="row.key" class="pm-def-row">
                          <dt>{{ row.label }}</dt>
                          <dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd>
                        </div>
                      </dl>
                      <p v-else class="pm-muted-note">该价值流暂未维护定义、目的与范围等属性。</p>
                      <details v-if="selectedExtraFields.length" class="pm-details">
                        <summary>查看全部字段（{{ selectedExtraFields.length }}）</summary>
                        <dl class="pm-def-grid">
                          <div v-for="row in selectedExtraFields" :key="row.key" class="pm-def-row">
                            <dt>{{ row.label }}</dt>
                            <dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd>
                          </div>
                        </dl>
                      </details>
                    </section>

                    <section class="pm-subpanel">
                      <div class="pm-sec-head">
                        <h4>包含活动</h4>
                        <span class="pm-sec-count">
                          {{ streamActivities.length }} 个活动
                          <template v-if="sourceAvailable && streamActivities.length"> · 有源图 {{ streamCovered }} / {{ streamActivities.length }}</template>
                        </span>
                      </div>
                      <div v-if="sourceAvailable && streamActivities.length" class="pm-stream-cover">
                        <div class="pm-cover-track" role="img" :aria-label="`当前价值流源泳道图覆盖率 ${streamCoverage}%`">
                          <i :style="{ width: `${streamCoverage}%` }"></i>
                        </div>
                        <span>{{ streamCoverage }}% 活动已关联源泳道图</span>
                      </div>
                      <ul v-if="streamActivities.length" class="pm-flow-list">
                        <li v-for="activity in streamActivities" :key="activity.id">
                          <button type="button" class="pm-flow-row" @click="chooseNode(activity, 'swimlane')">
                            <span class="pm-flow-order">{{ activity.attributes.orderNo || '—' }}</span>
                            <span class="pm-flow-body">
                              <strong>{{ activity.name }}</strong>
                              <small>{{ firstText(activity.attributes.definition, activity.attributes.purpose, activity.attributes.scope) || '暂未维护活动定义' }}</small>
                            </span>
                            <span v-if="sourceAvailable" class="pm-flow-pill" :class="diagramCountOf(activity) > 0 ? 'is-ok' : (activity.attributes.hasModelDiagram ? 'is-info' : 'is-warn')">
                              {{ diagramCountOf(activity) > 0 ? `${diagramCountOf(activity)} 张源图` : (activity.attributes.hasModelDiagram ? '模型图' : '结构图') }}
                            </span>
                            <span v-else-if="activity.attributes.hasModelDiagram" class="pm-flow-pill is-info">模型图</span>
                            <ChevronRight :size="15" class="pm-flow-arrow" />
                          </button>
                        </li>
                      </ul>
                      <p v-else class="pm-muted-note">该价值流下暂无活动。</p>
                    </section>

                    <section v-if="roleList.length" class="pm-subpanel">
                      <div class="pm-sec-head"><h4>领域角色</h4><span class="pm-sec-count">{{ roleList.length }} 个角色</span></div>
                      <div class="pm-role-chips">
                        <button
                          v-for="role in roleList"
                          :key="role.id"
                          type="button"
                          class="pm-role-chip"
                          :title="firstText(role.attributes.purpose, role.attributes.definition) || role.name"
                          @click="openAssetPreview(role)"
                        >
                          <Users :size="13" />{{ role.name }}
                        </button>
                      </div>
                    </section>
                  </div>
                </section>

                <!-- L3 活动 -->
                <section v-else-if="selectedActivity" :key="`l3-${selectedActivity.id}`" class="panel pm-detail pm-l3">
                  <header class="pm-detail-head">
                    <nav class="pm-crumbs" aria-label="流程层级路径">
                      <button type="button" class="pm-crumb" @click="backToOverview">{{ scenarioTitle }}</button>
                      <ChevronRight :size="13" />
                      <button v-if="selectedStream" type="button" class="pm-crumb" @click="chooseNode(selectedStream)">{{ selectedStream.name }}</button>
                      <ChevronRight v-if="selectedStream" :size="13" />
                      <span class="pm-crumb is-cur">活动</span>
                    </nav>
                    <div class="pm-title-row">
                      <span class="pm-level-pill" :class="levelClass('L3')">L3 活动</span>
                      <h3>{{ selectedActivity.name }}</h3>
                      <span v-if="selectedActivity.attributes.orderNo" class="pm-chip">{{ selectedActivity.attributes.orderNo }}</span>
                      <span v-if="sourceAvailable" class="pm-quality" :class="selectedActivityDiagramCount > 0 ? 'is-ok' : 'is-warn'">
                        {{ selectedActivityDiagramCount > 0 ? `${selectedActivityDiagramCount} 张源泳道图` : '无源泳道图' }}
                      </span>
                      <span v-if="selectedActivity.attributes.hasModelDiagram" class="pm-quality is-info">含模型图</span>
                      <button v-if="canEdit" type="button" class="button pm-edit-btn" :disabled="isEditing(selectedActivity)" @click="editAsset(selectedActivity)">
                        <Pencil :size="14" />{{ isEditing(selectedActivity) ? '正在打开编辑窗口…' : '编辑活动' }}
                      </button>
                      <button v-if="canEdit" type="button" class="button pm-edit-btn" @click="createTask">
                        <Plus :size="14" />新增任务
                      </button>
                    </div>
                    <p class="pm-code-line">
                      编码 <code>{{ selectedActivity.code }}</code>
                      <template v-if="selectedStream"> · 所属价值流 <button type="button" class="link pm-inline-link" @click="chooseNode(selectedStream)">{{ selectedStream.name }}</button></template>
                      <template v-if="selectedActivityTasks.length"> · 关联 {{ selectedActivityTasks.length }} 个 L4 任务</template>
                    </p>
                    <p v-if="editError" class="inline-error" role="alert">{{ editError }}</p>
                  </header>

                  <div class="pm-detail-body">
                    <div class="pm-pds-block">
                      <PdsSection v-if="selectedPds" v-bind="selectedPds" />
                    </div>
                    <section class="pm-subpanel pm-diagram-panel">
                      <div class="pm-sec-head">
                        <h4>流程泳道图</h4>
                        <div v-if="activityTabs.length" class="segmented pm-diagram-tabs" role="tablist" aria-label="活动流程图类型">
                          <button
                            v-for="tab in activityTabs"
                            :key="tab.key"
                            type="button"
                            role="tab"
                            :aria-selected="activeActivityTab === tab.key"
                            :aria-pressed="activeActivityTab === tab.key"
                            @click="diagramTab = tab.key"
                          >
                            <Workflow v-if="tab.key === 'source'" :size="14" />
                            <RouteIcon v-else-if="tab.key === 'structural'" :size="14" />
                            <Network v-else :size="14" />
                            {{ tab.label }}<em v-if="tab.count != null">{{ tab.count }}</em>
                          </button>
                        </div>
                        <button
                          v-if="canEdit && selectedActivity && !historicalView"
                          type="button"
                          class="button pm-supplement-btn"
                          :class="{ primary: selectedActivityDiagramCount === 0 }"
                          data-testid="supplement-source-trigger"
                          @click="openSourceSupplement(selectedActivity)"
                        >
                          <Plus :size="14" aria-hidden="true" />
                          {{ selectedActivityDiagramCount === 0 ? '补齐源泳道图' : '新增人工源图' }}
                        </button>
                      </div>

                      <Transition name="model-view-swap" mode="out-in">
                      <div :key="activeActivityTab || 'empty'" class="pm-activity-tab-state">
                      <template v-if="activeActivityTab === 'source'">
                        <div v-if="activeSelectedDiagramValidations.length" class="pm-validation-box" :class="{ 'is-hard': selectedValidationHardCount > 0 }">
                          <div class="pm-validation-head">
                            <TriangleAlert :size="15" aria-hidden="true" />
                            <strong v-if="selectedValidationHardCount">源图校验未通过：{{ selectedValidationHardCount }} 项格式/结构问题</strong>
                            <strong v-else>源图校验提示：{{ selectedValidationWarningCount }} 项建议</strong>
                            <span class="pm-validation-sub">{{ selectedValidationDiagramCount }} 张源泳道图待处理 · {{ selectedValidationHardCount ? '请修改源图' : '可忽略或修改' }}</span>
                            <button type="button" class="link" @click="showValidationDetails = !showValidationDetails">{{ showValidationDetails ? '收起' : '查看提示' }}</button>
                            <button v-if="selectedValidationWarningCount" type="button" class="link" @click="ignoreAllSelectedWarnings">忽略全部</button>
                            <button v-if="activeSelectedDiagramValidations.length === 1" type="button" class="link" @click="modifySourceDiagram(activeSelectedDiagramValidations[0].diagram)">修改</button>
                          </div>
                          <div v-if="showValidationDetails" class="pm-validation-details">
                            <section v-for="item in activeSelectedDiagramValidations" :key="item.diagram.id">
                              <div class="pm-validation-diagram">
                                <strong>{{ item.diagram.title || item.diagram.sourceFileName || '源泳道图' }}</strong>
                                <span v-if="item.diagram.sourceFileName" class="pm-validation-source">
                                  {{ item.diagram.sourceFileName }}<template v-if="item.diagram.slideNo"> · 第 {{ item.diagram.slideNo }} 页</template>
                                </span>
                                <span class="pm-validation-count">{{ item.result.hardErrors.length ? `${item.result.hardErrors.length} 项物理校验问题` : `${item.result.warnings.length} 项建议` }}</span>
                                <button v-if="!item.result.hardErrors.length" type="button" class="link" @click="ignoreSelectedDiagramWarnings(item.diagram, item.result)">忽略此图</button>
                                <button type="button" class="link" @click="modifySourceDiagram(item.diagram)">修改此图</button>
                              </div>
                              <ul class="pm-validation-list">
                                <li v-for="(issue, index) in [...item.result.hardErrors, ...(item.result.hardErrors.length ? [] : item.result.warnings)]" :key="index">
                                  <em :class="{ 'is-hard': item.result.hardErrors.length }">{{ issue.category }}</em><span>{{ issue.message }}</span>
                                </li>
                              </ul>
                            </section>
                          </div>
                        </div>
                        <div v-if="selectedActivity.attributes.sourceImageAttachmentId" class="pm-uploaded-source">
                          <p class="pm-local-source-note">
                            <Info :size="14" aria-hidden="true" />
                            <span>已上传源泳道图（正式附件）：{{ selectedActivity.attributes.sourceImageFileName || '源泳道图' }}</span>
                            <button type="button" class="link" @click="editAsset(selectedActivity)">替换或移除</button>
                          </p>
                          <AttachmentImage
                            :attachment-id="String(selectedActivity.attributes.sourceImageAttachmentId)"
                            :alt="String(selectedActivity.attributes.sourceImageFileName || selectedActivity.name)"
                          />
                        </div>
                        <p v-if="diagramError" class="inline-error" role="alert">
                          源资料泳道图加载失败：{{ diagramError }}
                          <button type="button" class="link" @click="retryDiagrams">重试</button>
                        </p>
                        <div v-else-if="diagramBusy" class="pm-skeleton pm-canvas-skeleton" role="status" aria-live="polite">
                          <div class="pm-sk-tools"><span class="pm-sk-line w-40 tall" /><span class="pm-sk-line w-25 tall" /></div>
                          <div class="pm-sk-canvas"><Loader2 class="spin" :size="22" /><span>正在加载源资料泳道图…</span></div>
                          <span class="pm-sk-line w-60" />
                        </div>
                        <div v-else-if="effectiveSourceDocuments.length" class="pm-source-docs">
                          <article v-for="doc in effectiveSourceDocuments" :key="doc.id" class="pm-source-doc">
                            <header class="pm-source-doc-head">
                              <div class="pm-source-doc-title">
                                <span class="pm-source-origin" :class="`is-${String(doc.origin || 'imported').toLowerCase()}`">{{ sourceOriginLabel(doc) }}</span>
                                <strong>{{ doc.title || doc.sourceFileName || '源泳道图' }}</strong>
                                <span v-if="doc.managed" class="pm-chip">v{{ doc.version }}</span>
                                <span v-if="doc.replacesImportId" class="pm-chip is-replace">人工替代</span>
                                <span v-if="doc.managed && doc.fileName" class="pm-source-file">{{ doc.fileName }}</span>
                                <span v-if="doc.managed === false && doc.sourceFileName" class="pm-source-file">
                                  {{ doc.sourceFileName }}<template v-if="doc.slideNo"> · 第 {{ doc.slideNo }} 页</template>
                                </span>
                              </div>
                              <div class="pm-source-doc-actions">
                                <button v-if="doc.managed" type="button" class="link" @click="toggleSourceVersions(doc)">
                                  {{ sourceVersionOpenId === doc.id ? '收起历史' : `版本历史${doc.version && doc.version > 1 ? `（${doc.version}）` : ''}` }}
                                </button>
                                <button v-if="canEdit && !historicalView" type="button" class="link" @click="modifySourceDiagram(doc)">
                                  {{ doc.managed ? '修改' : '替换为人工源图' }}
                                </button>
                              </div>
                            </header>
                            <SourceDiagramImage
                              v-if="doc.contentKind === 'IMAGE' || (!doc.flow && doc.attachmentId)"
                              :diagram-id="doc.id"
                              :alt="doc.title || doc.fileName || '人工上传源泳道图'"
                            />
                            <ProcessFlowViewer
                              v-else-if="doc.flow"
                              :key="`src-${selectedActivity.id}-${doc.id}-${doc.version || 0}`"
                              :diagrams="[asFlowDiagram(doc)]"
                              :title="selectedActivity.name"
                              @node-click="onDiagramNodeClick"
                            />
                            <p v-else class="pm-muted-note">该源图缺少可展示的内容，请重新上传或绘制。</p>
                            <div v-if="sourceVersionOpenId === doc.id" class="pm-source-versions">
                              <p v-if="sourceVersionBusyId === doc.id" class="pm-muted-note">正在读取版本历史…</p>
                              <p v-else-if="sourceVersionError" class="inline-error" role="alert">{{ sourceVersionError }}</p>
                              <ol v-else-if="(sourceVersions[doc.id] || []).length">
                                <li v-for="version in sourceVersions[doc.id]" :key="version.version">
                                  <span class="pm-chip">v{{ version.version }}</span>
                                  <strong>{{ sourceVersionKindLabel(version.contentKind) }}</strong>
                                  <span v-if="version.fileName" class="pm-source-file">{{ version.fileName }}</span>
                                  <span class="pm-source-version-meta">{{ sourceVersionTime(version.createdAt) }}<template v-if="version.changeNote"> · {{ version.changeNote }}</template></span>
                                </li>
                              </ol>
                              <p v-else class="pm-muted-note">暂无版本记录。</p>
                            </div>
                          </article>
                        </div>
                        <div v-else class="pm-diagram-empty">
                          <Info :size="20" />
                          <p>该活动尚未读取到可展示的源泳道图，可补齐人工源图或查看结构泳道图。</p>
                          <button type="button" class="button" @click="diagramTab = 'structural'"><RouteIcon :size="14" />查看结构泳道图</button>
                        </div>
                      </template>

                      <template v-else-if="activeActivityTab === 'structural'">
                        <ProcessFlowViewer
                          v-if="structuralDiagrams.length"
                          :key="`struct-${selectedActivity.id}`"
                          :diagrams="structuralDiagrams"
                          :title="selectedActivity.name"
                          :notice="structuralNotice"
                          @node-click="onDiagramNodeClick"
                        />
                        <div v-else class="pm-diagram-empty">
                          <RouteIcon :size="20" />
                          <p>{{ historicalView ? '该活动在历史基线中未关联可用于生成结构泳道图的 L4 任务。' : '该活动暂无源资料泳道图，且尚未关联 L4 任务，无法生成结构泳道图。' }}</p>
                        </div>
                      </template>

                      <template v-else-if="activeActivityTab === 'model'">
                        <div class="pm-model-toolbar">
                          <div class="pm-model-toolbar-info">
                            <span v-if="modelDraftPending" class="pm-chip is-draft">草稿修订 {{ modelDraft?.revision }}</span>
                            <span v-else-if="modelDraftSubmitted" class="pm-chip is-draft">已提交评审</span>
                            <span v-else-if="modelFlowPresent" class="pm-chip">已发布模型图</span>
                            <span v-if="modelDraftPending" class="pm-muted-note">草稿已保存，待提交评审；评审发布后进入新基线，旧基线保持不变。</span>
                            <span v-else-if="modelDraftSubmitted" class="pm-muted-note">已提交评审；评审通过并发布后进入新基线，旧基线保持不变。</span>
                            <span v-else-if="modelFlowPresent" class="pm-muted-note">模型图随资产草稿、评审与基线版本化。</span>
                          </div>
                          <div class="pm-model-toolbar-actions">
                            <button v-if="canEdit" type="button" class="button primary" :disabled="isEditing(selectedActivity)" @click="editAsset(selectedActivity)">
                              <Pencil :size="14" aria-hidden="true" />{{ modelFlowPresent ? '编辑模型图' : '创建模型图' }}
                            </button>
                            <button v-if="modelDraftPending || modelDraftSubmitted" type="button" class="button" @click="standbyOpen = true">备用与待发布</button>
                          </div>
                        </div>
                        <p v-if="fullError" class="inline-error" role="alert">
                          模型图加载失败：{{ fullError }}
                          <button type="button" class="link" @click="retryFull(selectedActivity)">重试</button>
                        </p>
                        <div v-else-if="fullBusy" class="pm-canvas-skeleton pm-canvas-skeleton-simple" role="status" aria-live="polite">
                          <div class="pm-sk-canvas"><Loader2 class="spin" :size="22" /><span>正在读取活动模型图…</span></div>
                        </div>
                        <div v-else-if="fullAsset" class="pm-model-wrap">
                          <BpmnEditor
                            v-if="modelFlowPresent"
                            :key="`${String(fullAsset.id)}-${modelDraftPending ? 'draft' : 'published'}-${modelDraft?.revision ?? 0}`"
                            :model-value="bpmnModel"
                            readonly
                          />
                          <div v-else class="pm-diagram-empty">
                            <Network :size="20" />
                            <p>{{ canEdit ? '该活动尚无模型图。点击“创建模型图”，可从源泳道图、结构泳道图开始，或使用空白图。' : '该活动暂无人工维护的模型图。' }}</p>
                          </div>
                        </div>
                        <div v-else class="pm-diagram-empty">
                          <Network :size="20" />
                          <p>该活动暂无人工维护的模型图。</p>
                        </div>
                      </template>

                      <div v-else class="pm-diagram-empty">
                        <RouteIcon :size="20" />
                        <p>当前活动暂无可展示的泳道图。</p>
                      </div>
                      </div>
                      </Transition>
                    </section>

                    <div class="pm-l3-lower">
                      <section class="pm-subpanel">
                        <div class="pm-sec-head"><h4>流程属性</h4><span class="pm-sec-count">{{ selectedPrimaryFields.length }} 项</span></div>
                        <dl v-if="selectedPrimaryFields.length" class="pm-def-grid">
                          <div v-for="row in selectedPrimaryFields" :key="row.key" class="pm-def-row">
                            <dt>{{ row.label }}</dt>
                            <dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd>
                          </div>
                        </dl>
                        <p v-else class="pm-muted-note">该活动暂未维护属性字段。</p>
                        <details v-if="selectedExtraFields.length" class="pm-details">
                          <summary>查看全部字段（{{ selectedExtraFields.length }}）</summary>
                          <dl class="pm-def-grid">
                            <div v-for="row in selectedExtraFields" :key="row.key" class="pm-def-row">
                              <dt>{{ row.label }}</dt>
                              <dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd>
                            </div>
                          </dl>
                        </details>
                      </section>

                      <section class="pm-subpanel">
                        <div class="pm-sec-head"><h4>关联 L4 任务</h4><span class="pm-sec-count">{{ selectedActivityTasks.length }} 个任务</span></div>
                        <template v-if="selectedActivityTasks.length">
                          <label class="search pm-task-search">
                            <Search :size="14" />
                            <input v-model="taskFilter" type="search" placeholder="筛选任务" aria-label="筛选关联 L4 任务" />
                          </label>
                          <ul v-if="filteredActivityTasks.length" class="pm-task-list">
                            <li v-for="task in filteredActivityTasks" :key="task.id">
                              <button type="button" class="pm-task-row" @click="chooseNode(task)">
                                <span class="pm-task-order">{{ task.attributes.orderNo || '—' }}</span>
                                <span class="pm-task-body">
                                  <strong>{{ firstText(task.attributes.flowName, task.name) }}</strong>
                                  <small>{{ [firstText(task.attributes.businessRole), firstText(task.attributes.operationMode)].filter(Boolean).join(' · ') || firstText(task.attributes.pds) || '暂未维护任务摘要' }}</small>
                                </span>
                                <ChevronRight :size="15" />
                              </button>
                            </li>
                          </ul>
                          <p v-else class="pm-muted-note">没有匹配「{{ taskFilter }}」的 L4 任务。</p>
                        </template>
                        <p v-else class="pm-muted-note">该活动未关联 L4 任务，泳道图可能仅来自源资料。</p>
                      </section>
                    </div>
                  </div>
                </section>

                <!-- L4 任务 -->
                <section v-else-if="selectedTask" :key="`l4-${selectedTask.id}`" class="panel pm-detail pm-l4">
                  <header class="pm-detail-head">
                    <nav class="pm-crumbs" aria-label="流程层级路径">
                      <button type="button" class="pm-crumb" @click="backToOverview">{{ scenarioTitle }}</button>
                      <ChevronRight :size="13" />
                      <button v-if="taskStream" type="button" class="pm-crumb" @click="chooseNode(taskStream)">{{ taskStream.name }}</button>
                      <ChevronRight v-if="taskStream" :size="13" />
                      <button v-if="taskActivity" type="button" class="pm-crumb" @click="chooseNode(taskActivity)">{{ taskActivity.name }}</button>
                      <ChevronRight v-if="taskActivity" :size="13" />
                      <span class="pm-crumb is-cur">任务</span>
                    </nav>
                    <div class="pm-title-row">
                      <span class="pm-level-pill" :class="levelClass('L4')">L4 任务</span>
                      <h3>{{ firstText(selectedTask.attributes.flowName, selectedTask.name) }}</h3>
                      <span v-if="selectedTask.attributes.orderNo" class="pm-chip">{{ selectedTask.attributes.orderNo }}</span>
                      <button v-if="taskActivity" type="button" class="button primary pm-edit-btn" @click="chooseNode(taskActivity, 'swimlane')">
                        <Workflow :size="14" />查看所属活动泳道图
                      </button>
                      <button v-if="canEdit" type="button" class="button pm-edit-btn" :disabled="isEditing(selectedTask)" @click="editAsset(selectedTask)">
                        <Pencil :size="14" />{{ isEditing(selectedTask) ? '正在打开编辑窗口…' : '编辑任务' }}
                      </button>
                    </div>
                    <p class="pm-code-line">
                      编码 <code>{{ selectedTask.code }}</code>
                      <template v-if="taskActivity"> · 所属活动 <button type="button" class="link pm-inline-link" @click="chooseNode(taskActivity)">{{ taskActivity.name }}</button></template>
                      <template v-if="taskStream"> · 所属价值流 {{ taskStream.name }}</template>
                    </p>
                    <p v-if="editError" class="inline-error" role="alert">{{ editError }}</p>
                  </header>

                  <div class="pm-detail-body pm-l4-body">
                    <div class="pm-pds-block">
                      <PdsSection v-if="selectedPds" v-bind="selectedPds" />
                    </div>
                    <section class="pm-subpanel">
                      <div class="pm-sec-head">
                        <h4>任务属性</h4>
                        <span class="pm-sec-count">{{ taskDisplayAsset && fullAsset && sameId(fullAsset.id, selectedTask.id) ? '完整字段' : '概要字段' }}</span>
                      </div>
                      <dl v-if="selectedPrimaryFields.length" class="pm-def-grid">
                        <div v-for="row in selectedPrimaryFields" :key="row.key" class="pm-def-row">
                          <dt>{{ row.label }}</dt>
                          <dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd>
                        </div>
                      </dl>
                      <p v-else class="pm-muted-note">该任务暂未维护目的、角色等属性。</p>
                      <div v-if="fullBusy" class="pm-inline-loading" role="status"><Loader2 class="spin" :size="14" />正在加载任务完整属性…</div>
                      <p v-else-if="fullError" class="inline-error" role="alert">
                        任务完整属性加载失败：{{ fullError }}
                        <button type="button" class="link" @click="retryFull(selectedTask)">重试</button>
                      </p>
                      <details v-if="selectedExtraFields.length" class="pm-details">
                        <summary>查看全部字段（{{ selectedExtraFields.length }}）</summary>
                        <dl class="pm-def-grid">
                          <div v-for="row in selectedExtraFields" :key="row.key" class="pm-def-row">
                            <dt>{{ row.label }}</dt>
                            <dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd>
                          </div>
                        </dl>
                      </details>
                    </section>

                    <section class="pm-subpanel">
                      <div class="pm-sec-head"><h4>同活动任务</h4><span class="pm-sec-count">{{ siblingTasks.length }} 个任务</span></div>
                      <p v-if="taskActivity" class="pm-muted-note pm-sibling-note">
                        所属活动：<button type="button" class="link" @click="chooseNode(taskActivity)">{{ taskActivity.name }}</button>
                        <span v-if="taskStream"> · {{ taskStream.name }}</span>
                      </p>
                      <ul v-if="siblingTasks.length" class="pm-task-list pm-task-list-compact">
                        <li v-for="task in siblingTasks" :key="task.id">
                          <button
                            type="button"
                            class="pm-task-row"
                            :class="{ 'is-cur': sameId(task.id, selectedTask.id) }"
                            :aria-current="sameId(task.id, selectedTask.id) ? 'true' : undefined"
                            @click="chooseNode(task)"
                          >
                            <span class="pm-task-order">{{ task.attributes.orderNo || '—' }}</span>
                            <span class="pm-task-body">
                              <strong>{{ firstText(task.attributes.flowName, task.name) }}</strong>
                              <small>{{ [firstText(task.attributes.businessRole), firstText(task.attributes.operationMode)].filter(Boolean).join(' · ') || '—' }}</small>
                            </span>
                            <ChevronRight :size="15" />
                          </button>
                        </li>
                      </ul>
                      <p v-else class="pm-muted-note">未找到同一活动下的其他任务。</p>
                    </section>
                  </div>
                </section>

                <section v-else key="empty" class="panel pm-empty">
                  <Layers :size="24" />
            <h3>当前领域暂无可展示的流程节点</h3>
            <button type="button" class="button" @click="backToOverview">返回流程总览</button>
                </section>
              </Transition>
            </div>
          </div>
          </Transition>
          </template>
        </template>

        <div v-else class="panel pm-empty">
          <Layers :size="24" />
            <h3>正在等待领域数据…</h3>
          <button type="button" class="button" @click="loadScenario(scenarioParam, true)"><RefreshCw :size="14" />重新加载</button>
        </div>
        </div>
        </Transition>
      </div>
    </Transition>

    <!-- 浅层展开抽屉 -->
    <el-drawer
      v-model="previewOpen"
      :with-header="false"
      :title="previewTitle"
      size="min(540px, 94vw)"
      class="pp-drawer"
      modal-class="pp-overlay"
      body-class="pp-host"
    >
      <div v-if="preview" :key="previewSeq" class="pp" :class="preview.kind === 'node' ? 'is-node' : 'is-asset'">
        <header class="pp-head">
          <div class="pp-head-top">
            <nav class="pp-crumbs" aria-label="流程模型路径">
              <template v-if="preview.kind === 'node'">
                <span class="pp-crumb">{{ scenarioTitle }}</span>
                <span class="pp-crumb-sep">›</span>
                <template v-if="preview.streamName">
                  <span class="pp-crumb">{{ preview.streamName }}</span>
                  <span class="pp-crumb-sep">›</span>
                </template>
                <span class="pp-crumb">{{ preview.activity?.name || '流程节点' }}</span>
                <span class="pp-crumb-sep">›</span>
                <span class="pp-crumb is-cur">节点浅层展开</span>
              </template>
              <template v-else>
                <span class="pp-crumb">{{ scenarioTitle }}</span>
                <span class="pp-crumb-sep">›</span>
                <span class="pp-crumb">{{ preview.levelLabel }}</span>
                <span class="pp-crumb-sep">›</span>
                <span class="pp-crumb is-cur">浅层展开</span>
              </template>
            </nav>
            <button type="button" class="pp-close" title="关闭浅层展开" aria-label="关闭浅层展开" @click="closePreview">
              <X :size="16" />
            </button>
          </div>
          <div class="pp-title-row">
            <h3 class="pp-title">{{ preview.kind === 'node' ? preview.node.name : preview.asset.name }}</h3>
            <span v-if="preview.kind === 'node'" class="pp-badge">{{ flowNodeTypeLabel(preview.node.type) }}</span>
            <span v-else class="pp-lv" :class="levelClass(preview.levelLabel)">{{ preview.levelLabel }}</span>
            <template v-if="preview.kind === 'node'">
              <span v-if="preview.structural" class="pp-badge is-soft">结构泳道图任务</span>
              <span v-else-if="preview.taskExact" class="pp-badge is-soft">已关联 L4 任务</span>
              <span v-else-if="preview.task" class="pp-badge is-soft">名称匹配 L4 任务</span>
            </template>
          </div>
          <div class="pp-meta">
            <template v-if="preview.kind === 'node'">
              <span>泳道 <b>{{ preview.laneName }}</b></span>
              <span>所属活动 <b>{{ preview.activity?.name || '—' }}</b></span>
              <span v-if="preview.streamName">所属价值流 <b>{{ preview.streamName }}</b></span>
              <span v-if="preview.slideNo != null">来源第 {{ preview.slideNo }} 页</span>
            </template>
            <template v-else>
              <span>编码 <b class="pp-code">{{ preview.asset.code }}</b></span>
              <span v-if="preview.asset.attributes?.orderNo">序号 <b>{{ preview.asset.attributes.orderNo }}</b></span>
              <span v-if="preview.streamName">{{ preview.asset.type === 'BUSINESS_ROLE' ? '业务领域' : '价值流' }} <b>{{ preview.streamName }}</b></span>
              <span v-if="preview.parentName">所属活动 <b>{{ preview.parentName }}</b></span>
            </template>
          </div>
        </header>

        <div class="pp-scroll">
          <PdsSection v-if="previewPds" v-bind="previewPds" compact />
          <template v-if="preview.kind === 'node'">
            <section class="pp-sec">
              <div class="pp-sec-head"><span class="pp-ico"><RouteIcon :size="14" /></span><h4>节点上下文</h4></div>
              <dl class="pp-summary">
                <div><dt>节点名称</dt><dd>{{ preview.node.name }}</dd></div>
                <div><dt>节点类型</dt><dd>{{ flowNodeTypeLabel(preview.node.type) }}</dd></div>
                <div><dt>所属泳道</dt><dd>{{ preview.laneName }}</dd></div>
                <div><dt>所属活动</dt><dd>{{ preview.activity ? preview.activity.name : '—' }}<template v-if="preview.activity?.attributes?.orderNo">（{{ preview.activity.attributes.orderNo }}）</template></dd></div>
                <div v-if="preview.streamName"><dt>所属价值流</dt><dd>{{ preview.streamName }}</dd></div>
                <div v-if="preview.node.rawId"><dt>节点标识</dt><dd class="pp-mono">{{ preview.node.rawId }}</dd></div>
              </dl>
            </section>

            <section v-if="preview.incoming.length || preview.outgoing.length" class="pp-sec">
              <div class="pp-sec-head"><span class="pp-ico"><ArrowRight :size="14" /></span><h4>连接关系</h4></div>
              <div class="pp-link-group">
                <span class="pp-link-label">上游节点</span>
                <div v-if="preview.incoming.length" class="pp-link-chips">
                  <span v-for="name in preview.incoming.slice(0, 8)" :key="`in-${name}`" class="pp-link-chip">{{ name }}</span>
                  <span v-if="preview.incoming.length > 8" class="pp-link-more">+{{ preview.incoming.length - 8 }}</span>
                </div>
                <span v-else class="pp-muted">无直接上游连线</span>
              </div>
              <div class="pp-link-group">
                <span class="pp-link-label">下游节点</span>
                <div v-if="preview.outgoing.length" class="pp-link-chips">
                  <span v-for="name in preview.outgoing.slice(0, 8)" :key="`out-${name}`" class="pp-link-chip">{{ name }}</span>
                  <span v-if="preview.outgoing.length > 8" class="pp-link-more">+{{ preview.outgoing.length - 8 }}</span>
                </div>
                <span v-else class="pp-muted">无直接下游连线</span>
              </div>
            </section>

            <section class="pp-sec">
              <div class="pp-sec-head">
                <span class="pp-ico"><ListTree :size="14" /></span>
                <h4>关联 L4 任务</h4>
                <span v-if="preview.task" class="pp-sec-tag">{{ preview.taskExact ? '直接关联' : '名称匹配' }}</span>
              </div>
              <template v-if="preview.task">
                <button type="button" class="pp-task-card" @click="goTaskFromPreview(preview.task)">
                  <div class="pp-task-title">
                    <strong>{{ firstText(preview.task.attributes.flowName, preview.task.name) }}</strong>
                    <ChevronRight :size="15" />
                  </div>
                  <small>{{ [preview.task.attributes.orderNo ? `序号 ${preview.task.attributes.orderNo}` : '', preview.task.code].filter(Boolean).join(' · ') }}</small>
                  <dl v-if="preview.taskSummary.length" class="pp-summary pp-summary-compact">
                    <div v-for="row in preview.taskSummary" :key="row.key"><dt>{{ row.label }}</dt><dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd></div>
                  </dl>
                </button>
              </template>
              <template v-else-if="preview.relatedTasks.length">
                <p class="pp-muted">未找到完全同名的 L4 任务，以下为名称相似的任务：</p>
                <div class="pp-related-list">
                  <button v-for="task in preview.relatedTasks" :key="task.id" type="button" class="pp-related-item" @click="goTaskFromPreview(task)">
                    <span>{{ firstText(task.attributes.flowName, task.name) }}</span>
                    <small>{{ task.attributes.orderNo || task.code }}</small>
                  </button>
                </div>
              </template>
              <p v-else class="pp-muted">{{ preview.structural ? '结构泳道图节点未能映射到任务资产。' : '未匹配到同名或近似的 L4 任务。' }}</p>
            </section>

            <section v-if="preview.annotations.length" class="pp-sec">
              <div class="pp-sec-head"><span class="pp-ico"><Info :size="14" /></span><h4>本页注释</h4><span class="pp-sec-tag">{{ preview.annotations.length }} 条</span></div>
              <ul class="pp-note-list">
                <li v-for="(note, index) in preview.annotations" :key="`note-${index}`">{{ note }}</li>
              </ul>
            </section>

            <section class="pp-sec">
              <div class="pp-sec-head"><span class="pp-ico"><MapPin :size="14" /></span><h4>来源页信息</h4></div>
              <dl class="pp-summary">
                <div><dt>图页标题</dt><dd>{{ preview.diagramTitle }}</dd></div>
                <div v-if="preview.sourceFileName"><dt>来源文件</dt><dd>{{ preview.sourceFileName }}</dd></div>
                <div v-if="preview.slideNo != null"><dt>页码</dt><dd>第 {{ preview.slideNo }} 页</dd></div>
                <div v-if="preview.relativePath"><dt>相对路径</dt><dd class="pp-mono">{{ preview.relativePath }}</dd></div>
                <div v-if="preview.pageKind"><dt>图页类型</dt><dd>{{ preview.pageKind }}</dd></div>
                <div><dt>图数据来源</dt><dd>{{ preview.structural ? '结构泳道图（由 L4 任务自动生成）' : '源资料泳道图（eam_process_diagram.flow）' }}</dd></div>
              </dl>
            </section>
          </template>

          <template v-else>
            <section class="pp-sec">
              <div class="pp-sec-head"><span class="pp-ico"><Layers :size="14" /></span><h4>关键属性</h4><span v-if="previewFields.length" class="pp-sec-tag">{{ previewFields.length }} 项</span></div>
              <dl v-if="previewFields.length" class="pp-summary">
                <div v-for="row in previewFields" :key="row.key"><dt>{{ row.label }}</dt><dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd></div>
              </dl>
              <p v-else class="pp-muted">该资产暂无可展示的属性字段。</p>
            </section>
            <section v-if="previewExtraFields.length" class="pp-sec">
              <div class="pp-sec-head"><span class="pp-ico"><ListTree :size="14" /></span><h4>其他字段</h4><span class="pp-sec-tag">{{ previewExtraFields.length }} 项</span></div>
              <dl class="pp-summary">
                <div v-for="row in previewExtraFields" :key="row.key"><dt>{{ row.label }}</dt><dd><ModelReferenceValue :field-key="row.key" :value="row.value" :topic="scenarioTitle" /></dd></div>
              </dl>
            </section>
          </template>
        </div>

        <footer class="pp-foot">
          <p v-if="editError" class="pp-edit-error" role="alert">{{ editError }}</p>
          <div class="pp-foot-actions">
            <button type="button" class="button pp-cancel" @click="closePreview">关闭</button>
            <button v-if="previewEditTarget" type="button" class="button" :disabled="Boolean(editingId)" @click="editFromPreview">
              <Pencil :size="14" />{{ editingId ? '正在打开编辑窗口…' : previewEditLabel }}
            </button>
            <button v-if="previewGoLabel" type="button" class="button primary pp-go" @click="goFromPreview">
              <ListTree :size="14" />{{ previewGoLabel }}
            </button>
          </div>
        </footer>
      </div>
    </el-drawer>

    <el-drawer
      v-model="blockPreviewOpen"
      :with-header="false"
      :title="blockPreviewTitle"
      size="min(540px, 94vw)"
      class="pp-drawer"
      modal-class="pp-overlay"
      body-class="pp-host"
      @closed="blockPreviewTopic = ''"
    >
      <div v-if="blockPreview" :key="blockPreview.item.topic" class="pp dm-preview">
        <header class="pp-head">
          <div class="pp-head-top">
            <nav class="pp-crumbs" aria-label="领域分块路径">
              <span class="pp-crumb">领域分块图</span>
              <span class="pp-crumb-sep" aria-hidden="true">›</span>
              <span class="pp-crumb">{{ blockPreview.blockLabel }}</span>
              <span class="pp-crumb-sep" aria-hidden="true">›</span>
              <span class="pp-crumb is-cur">{{ blockPreview.serviceClass }}</span>
            </nav>
            <button type="button" class="pp-close" aria-label="关闭领域速览" title="关闭" @click="closeBlockPreview">
              <X :size="16" aria-hidden="true" />
            </button>
          </div>
          <div class="pp-title-row">
            <h3 class="pp-title">{{ blockPreview.item.topic }}</h3>
            <span class="pp-badge">{{ blockPreview.blockLabel }}</span>
          </div>
          <div class="pp-meta">
            <span v-if="blockPreview.domain?.code">编码 <b class="pp-code">{{ blockPreview.domain.code }}</b></span>
            <span>业务领域层级名称 <b>{{ blockPreview.blockLabel }}</b></span>
            <span>产品服务分类 <b>{{ blockPreview.serviceClass }}</b></span>
          </div>
        </header>

        <div class="pp-scroll">
          <section class="pp-sec">
            <div class="pp-sec-head">
              <span class="pp-ico"><Network :size="14" aria-hidden="true" /></span>
              <h4>领域模型</h4>
            </div>
            <dl class="db-stats">
              <div><dt>价值流 L2</dt><dd>{{ blockPreview.item.valueStreams }}</dd></div>
              <div><dt>活动 L3</dt><dd>{{ blockPreview.item.activities }}</dd></div>
              <div><dt>任务 L4</dt><dd>{{ blockPreview.item.tasks }}</dd></div>
              <div><dt>角色</dt><dd>{{ blockPreview.item.roles }}</dd></div>
            </dl>
          </section>

          <section class="pp-sec">
            <div class="pp-sec-head">
              <span class="pp-ico"><ListTree :size="14" aria-hidden="true" /></span>
              <h4>领域属性</h4>
            </div>
            <dl class="pp-summary">
              <div><dt>目的</dt><dd>{{ blockPreview.domain?.purpose || '—' }}</dd></div>
              <div><dt>定义</dt><dd>{{ blockPreview.domain?.definition || '—' }}</dd></div>
              <div><dt>范围-描述</dt><dd>{{ blockPreview.domain?.scope || '—' }}</dd></div>
            </dl>
          </section>
        </div>

        <footer class="pp-foot">
          <div class="pp-foot-actions">
            <button type="button" class="button pp-cancel" @click="closeBlockPreview">关闭</button>
            <button type="button" class="button primary pp-go" @click="goFromBlockPreview">
              <ListTree :size="14" aria-hidden="true" />查看领域详情
            </button>
          </div>
        </footer>
      </div>
    </el-drawer>

    <el-dialog
      v-model="domainOpen"
      title="新增领域"
      width="min(620px, 94vw)"
      :show-close="!domainBusy"
      :close-on-click-modal="false"
      :close-on-press-escape="!domainBusy"
    >
      <div class="pm-domain-form">
        <label class="field">
          <span>领域编码</span>
          <input v-model="domainCode" type="text" placeholder="如 CLR" :disabled="domainBusy" />
        </label>
        <label class="field">
          <span>领域名称</span>
          <input v-model="domainName" type="text" placeholder="如 清算管理" :disabled="domainBusy" />
        </label>
        <FieldEditor v-model="domainForm" :fields="domainFieldList" :disabled="domainBusy" />
        <p v-if="domainError" class="inline-error" role="alert">{{ domainError }}</p>
      </div>
      <template #footer>
        <div class="pm-domain-actions">
          <button type="button" class="button" :disabled="domainBusy" @click="domainOpen = false">取消</button>
          <button type="button" class="button primary" :disabled="domainBusy || !domainCode.trim() || !domainName.trim()" @click="createDomain">
            {{ domainBusy ? '正在打开编辑窗口…' : '创建领域草稿' }}
          </button>
        </div>
      </template>
    </el-dialog>

    <SourceSupplementDialog
      v-model="sourceDialogOpen"
      :activity="sourceDialogActivity"
      :existing="sourceDialogExisting"
      :starter-flow="structural?.flow || null"
      :seed-flow="sourceDialogSeedFlow"
      :seed-title="sourceDialogSeedTitle"
      :initial-tab="sourceDialogInitialTab"
      :replaces-import-id="sourceDialogReplacesId"
      :busy="sourceDialogBusy"
      :error="sourceDialogError"
      @save="saveSourceSupplement"
      @remove="removeSourceSupplement"
    />

    <ModelAddDrawer v-model="addOpen" :options="createOptions" @select="chooseCreate" />
    <ModelImportDrawer v-model="importOpen" model-label="流程" model-type="PROCESS" />

    <BusinessMap
      v-if="domainRecords.length"
      ref="toolsRef"
      :graph="domainToolGraph"
      :types="['DOMAIN']"
      :editor="editor"
      :historical="historical"
      :relations="false"
      tools-only
    />
    <ModelEditDrawer
      v-model="manualOpen"
      :model="manualModel"
      :asset="manualAsset"
      :draft="manualDraft"
      :variant="manualVariant"
      :topic="manualTopic"
      :parent-id="manualParentId"
      :historical="historical"
      :flow-starters="drawerFlowStarters"
      @saved="onModelSaved"
      @published="onModelPublished"
    />
    <ModelStandbyDrawer v-model="standbyOpen" title="流程模型 · 备用与待发布" :types="['PROCESS', 'DOMAIN', 'BUSINESS_ROLE']" :editor="editor" />
    <ModelRowPreview v-if="previewRow" :row="previewRow" @close="previewRow = null" @go="goOverviewPreview" />
    <el-dialog v-model="ledgerOpen" title="流程图纸台账" width="min(1100px, 96vw)" top="6vh" class="pm-ledger-dialog">
      <div class="pm-ledger">
        <div class="pm-ledger-tools">
          <label class="pm-ledger-search">
            <Search :size="14" aria-hidden="true" />
            <input v-model="ledgerKeyword" type="search" placeholder="搜索活动名称、编码或领域" aria-label="搜索图纸台账" />
          </label>
          <div class="segmented pm-ledger-status" role="group" aria-label="按图纸状态筛选">
            <button
              v-for="option in ledgerStatusOptions"
              :key="option.value"
              type="button"
              :aria-pressed="ledgerStatus === option.value"
              :class="{ 'is-on': ledgerStatus === option.value }"
              @click="ledgerStatus = option.value"
            >
              {{ option.label }}
            </button>
          </div>
          <button type="button" class="button" :disabled="ledgerBusy" @click="loadLedger">
            <RefreshCw :size="14" :class="{ spin: ledgerBusy }" aria-hidden="true" />刷新
          </button>
        </div>
        <p class="pm-ledger-hint">统计来自服务端当前来源图库：有效导入源图 + 有效人工源图，被有效替代的导入源图不计入。模型图来自当前已发布基线。</p>
        <p v-if="ledgerError" class="inline-error" role="alert">图纸台账加载失败：{{ ledgerError }}</p>
        <div class="pm-ledger-table-wrap">
          <table class="pm-ledger-table">
            <thead>
              <tr>
                <th>活动</th>
                <th>业务领域</th>
                <th>源图</th>
                <th>导入 / 人工 / 替代</th>
                <th>模型图</th>
                <th>状态</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in ledgerRows" :key="row.assetId">
                <td>
                  <strong>{{ row.assetName }}</strong>
                  <small>{{ row.assetCode }}<template v-if="row.orderNo"> · {{ row.orderNo }}</template></small>
                </td>
                <td>{{ row.topic || '—' }}</td>
                <td class="is-num">{{ row.sourceCount }}</td>
                <td class="is-num">{{ row.importedCount }} / {{ row.manualCount }} / {{ row.replacedCount }}</td>
                <td>{{ row.hasModelDiagram ? '有模型图' : '无' }}</td>
                <td>
                  <span class="pm-ledger-state" :class="`is-${String(row.sourceStatus || '').toLowerCase()}`">{{ ledgerStatusLabel(row) }}</span>
                </td>
                <td><button type="button" class="link" @click="goLedgerRow(row)">定位活动</button></td>
              </tr>
            </tbody>
          </table>
          <p v-if="ledgerBusy && !ledgerRows.length" class="pm-muted-note" role="status">正在读取图纸台账…</p>
          <p v-else-if="!ledgerBusy && !ledgerRows.length" class="pm-muted-note">没有符合条件的 L3 活动。</p>
        </div>
      </div>
    </el-dialog>
  </div>
</template>

<style scoped>
.process-model {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  min-width: 0;
}

.pm-overview,
.pm-workbench {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  min-width: 0;
  align-content: start;
}
.pm-domain-page {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  min-width: 0;
  align-content: start;
}
.pm-overview-body {
  display: grid;
  grid-template-columns: clamp(260px, 23%, 340px) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
  min-width: 0;
}
.pm-overview-tree {
  position: sticky;
  top: 72px;
  max-height: calc(100dvh - 96px);
  min-height: 0;
}
.pm-overview-main {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  align-content: start;
  min-width: 0;
}
@media (max-width: 960px) {
  .pm-overview-body { grid-template-columns: minmax(0, 1fr); }
  .pm-overview-tree { position: static; max-height: 360px; }
}

.pm-banner {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  margin: 0;
  padding: 9px 12px;
  border-radius: 8px;
  font-size: 12.5px;
  line-height: 1.6;
  border: 1px solid transparent;
}

.pm-banner svg {
  flex: none;
  margin-top: 2px;
}

.pm-banner.is-readonly {
  background: #fdf8ef;
  border-color: #f0dfc0;
  color: #7a5b23;
}

.pm-banner.is-info {
  background: #f2f8ff;
  border-color: #d6e6f7;
  color: #36587a;
}

.pm-banner.is-legacy {
  background: #f4f9f5;
  border-color: #d4e7d8;
  color: #3f6144;
}

.pm-sr {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

/* ---------- 骨架 ---------- */
.pm-skeleton {
  display: grid;
  gap: 12px;
}

.pm-sk-line {
  display: block;
  height: 10px;
  border-radius: 5px;
  background: linear-gradient(90deg, #edf0f4 25%, #f7f9fb 37%, #edf0f4 63%);
  background-size: 400% 100%;
  animation: pm-shimmer 1.3s ease infinite;
}

.pm-sk-line.tall {
  height: 22px;
}

.pm-sk-line.w-20 { width: 20%; }
.pm-sk-line.w-25 { width: 25%; }
.pm-sk-line.w-30 { width: 30%; }
.pm-sk-line.w-40 { width: 40%; }
.pm-sk-line.w-50 { width: 50%; }
.pm-sk-line.w-60 { width: 60%; }
.pm-sk-line.w-70 { width: 70%; }
.pm-sk-line.w-80 { width: 80%; }
.pm-sk-line.w-90 { width: 90%; }

.pm-sk-stats {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr)) minmax(220px, 1.4fr);
  gap: 0;
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
  overflow: hidden;
}

.pm-sk-stat {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 16px;
  border-right: 1px solid #eef1f4;
}

.pm-sk-toolbar {
  display: flex;
  gap: 12px;
  align-items: center;
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
}

.pm-sk-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(286px, 1fr));
  gap: 12px;
}

.pm-sk-card {
  display: flex;
  flex-direction: column;
  gap: 11px;
  padding: 15px;
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
}

.pm-layout-skeleton {
  display: grid;
  grid-template-columns: clamp(260px, 23%, 340px) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}

.pm-sk-tree {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 16px;
  min-height: 420px;
}

.pm-sk-detail {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 18px;
  min-height: 420px;
}

.pm-sk-canvas {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 300px;
  margin-top: 4px;
  border-radius: 8px;
  background: #f7f9fb;
  color: #7c8797;
  font-size: 12.5px;
}

.pm-canvas-skeleton {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #fbfcfd;
}

.pm-canvas-skeleton .pm-sk-canvas {
  min-height: 420px;
  margin-top: 0;
}

.pm-canvas-skeleton-simple {
  padding: 12px;
}

.pm-canvas-skeleton-simple .pm-sk-canvas {
  min-height: 360px;
}

.pm-sk-tools {
  display: flex;
  gap: 10px;
  align-items: center;
}

@keyframes pm-shimmer {
  0% { background-position: 100% 50%; }
  100% { background-position: 0 50%; }
}

/* ---------- 状态与空态 ---------- */
.pm-state,
.pm-empty {
  align-items: center;
  text-align: center;
  padding: 38px 20px;
  gap: 8px;
  color: var(--muted);
}

.pm-state {
  align-items: center;
}

.pm-state h3,
.pm-empty h3 {
  margin: 0;
  font-size: 15px;
  color: var(--ink);
}

.pm-state p,
.pm-empty p {
  margin: 0;
  max-width: 480px;
  font-size: 13px;
  line-height: 1.65;
}

.pm-state > svg,
.pm-empty > svg {
  color: #92a0ab;
}

.pm-state-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: center;
  margin-top: 4px;
}

.pm-empty-inline {
  padding: 26px 18px;
  border-top: 1px solid #eef1f4;
}

/* ---------- 总览统计 ---------- */
.pm-stats {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr)) minmax(230px, 1.5fr);
  overflow: hidden;
}

.pm-stat {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 15px 16px;
  border-right: 1px solid #eef1f4;
  min-width: 0;
}

.pm-stat:last-child {
  border-right: 0;
}

.pm-stat-label {
  font-size: 11.5px;
  color: #8590a0;
  letter-spacing: 0.02em;
}

.pm-stat strong {
  font-size: 26px;
  line-height: 1.2;
  font-weight: 700;
  color: #26303c;
  font-variant-numeric: tabular-nums;
}

.pm-stat strong em {
  font-style: normal;
  font-size: 15px;
  font-weight: 500;
  color: #7c8797;
}

.pm-stat small {
  font-size: 11.5px;
  color: #96a0ae;
  line-height: 1.45;
}

.pm-stat-cover {
  gap: 6px;
  background: linear-gradient(160deg, #fffafa, #fff5f2);
}

.pm-stat-cover.is-muted {
  background: #fafbfc;
}

.pm-stat-cover-top {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 8px;
}

.pm-stat-cover-top > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.pm-cover-percent {
  font-size: 17px;
  font-weight: 700;
  color: #a00000;
  font-variant-numeric: tabular-nums;
}

.pm-cover-track {
  height: 6px;
  border-radius: 999px;
  background: #f0e2e2;
  overflow: hidden;
}

.pm-cover-track i {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, #b95a44, #8f3030);
  transition: width 0.32s cubic-bezier(0.2, 0.75, 0.25, 1);
}

/* ---------- 工具栏 ---------- */
.pm-toolbar {
  flex-direction: row;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 11px 14px;
}

.pm-overview-search {
  flex: 1 1 260px;
  max-width: 420px;
}

.pm-filter-chips {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.pm-filter-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border: 1px solid #dde3ea;
  border-radius: 999px;
  background: #fff;
  color: #5d6877;
  font-size: 12.5px;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease, color 0.16s ease, transform 0.12s ease;
}

.pm-filter-chip em {
  font-style: normal;
  font-size: 11px;
  padding: 0 5px;
  min-width: 18px;
  text-align: center;
  border-radius: 999px;
  background: #f0f3f6;
  color: #6e7988;
  font-variant-numeric: tabular-nums;
}

.pm-filter-chip:hover {
  border-color: #c4a3a3;
  color: #8f2020;
}

.pm-filter-chip:active {
  transform: scale(0.97);
}

.pm-filter-chip.is-on {
  border-color: #d9a3a3;
  background: #fff3f1;
  color: #8f2020;
  font-weight: 600;
}

.pm-filter-chip.is-on em {
  background: #f6dede;
  color: #8f2020;
}

.pm-sort,
.pm-scenario-switch,
.pm-stream-filter {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #7c8797;
  white-space: nowrap;
}

.pm-sort :deep(.model-select-trigger),
.pm-scenario-switch :deep(.model-select-trigger),
.pm-stream-filter :deep(.model-select-trigger) {
  height: 32px;
  padding: 0 26px 0 8px;
  border: 1px solid #d9dee6;
  border-radius: 7px;
  background: #fff;
  color: #333b47;
  font-size: 12.5px;
}

.pm-scenario-switch :deep(.model-select-trigger) {
  max-width: 230px;
}

.pm-stream-filter :deep(.model-select-trigger) {
  max-width: 230px;
}

.pm-clear-filter {
  margin-left: auto;
  font-size: 12.5px;
}

.pm-toolbar-actions {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.pm-clear-filter + .pm-toolbar-actions {
  margin-left: 0;
}

.pm-domain-form {
  display: grid;
  gap: 10px;
}

.pm-domain-note {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: #6c7787;
}

.pm-domain-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.pm-updating {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: #7c8797;
}

.pm-inline-alert {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.pm-result-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 0 3px;
  font-size: 12.5px;
  color: #7c8797;
}

.pm-result-line b {
  color: #333c48;
  font-variant-numeric: tabular-nums;
}

.pm-legend {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
}

.pm-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
  margin-left: 8px;
}

.pm-dot:first-child {
  margin-left: 0;
}

.pm-dot.is-ok { background: #2f8f6b; }
.pm-dot.is-warn { background: #c58c2c; }

/* ---------- 领域卡片 ---------- */
.pm-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(292px, 1fr));
  gap: 12px;
}

.pm-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 11px;
  width: 100%;
  padding: 15px 16px 13px;
  text-align: left;
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
  color: var(--ink);
  cursor: pointer;
  box-shadow: 0 1px 2px rgba(20, 30, 50, 0.03);
  animation: pm-card-in 0.26s cubic-bezier(0.2, 0.75, 0.25, 1) both;
  animation-delay: calc(var(--i, 0) * 18ms);
  transition: border-color 0.18s ease, box-shadow 0.2s ease, transform 0.18s ease;
}

.pm-card:hover {
  border-color: #d2aeae;
  box-shadow: 0 8px 22px rgba(86, 40, 34, 0.1);
  transform: translateY(-2px);
}

.pm-card:active {
  transform: translateY(0);
}

.pm-card:focus-visible {
  outline: 2px solid rgba(143, 48, 48, 0.45);
  outline-offset: 2px;
}

.pm-card-top {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.pm-order {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 32px;
  height: 24px;
  padding: 0 7px;
  border-radius: 6px;
  background: #fbf0ee;
  color: #8f3030;
  font-size: 12px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
}

.pm-order-lg {
  min-width: 40px;
  height: 34px;
  font-size: 15px;
  border-radius: 8px;
}

.pm-card-title {
  flex: 1 1 auto;
  min-width: 0;
  font-size: 15px;
  font-weight: 700;
  color: #232b36;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.pm-quality {
  flex: none;
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
  line-height: 1.5;
}

.pm-quality.is-ok {
  background: #eaf6f0;
  color: #25734f;
}

.pm-quality.is-warn {
  background: #fdf3e2;
  color: #9a6616;
}

.pm-quality.is-info {
  background: #ebf3fb;
  color: #2f6596;
}

.pm-quality.is-muted {
  background: #eff2f5;
  color: #707b8a;
}

.pm-card-metrics {
  display: flex;
  align-items: baseline;
  gap: 12px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: #8b95a4;
}

.pm-card-metrics span {
  display: inline-flex;
  align-items: baseline;
  gap: 3px;
}

.pm-card-metrics b {
  font-size: 14px;
  font-weight: 700;
  color: #3b4553;
  font-variant-numeric: tabular-nums;
}

.pm-card-cover {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 9px 10px;
  border-radius: 8px;
  background: #fafbfc;
  border: 1px solid #eef1f4;
}

.pm-card-cover.is-hist {
  color: #8b95a4;
  font-size: 11.5px;
  min-height: 64px;
  justify-content: center;
}

.pm-cover-head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: #7c8797;
}

.pm-cover-head b {
  font-weight: 600;
  color: #4a5361;
  font-variant-numeric: tabular-nums;
}

.pm-cover-foot {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: #8b95a4;
}

.pm-cover-missing {
  color: #a5711f;
}

.pm-cover-ok {
  color: #2c7d5b;
}

.pm-card-warn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: #9a6a1c;
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
}
.pm-card-warn svg {
  flex: none;
}

.pm-card-go {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  align-self: flex-end;
  margin-top: auto;
  font-size: 12px;
  color: #8f3030;
  font-weight: 600;
  transition: gap 0.16s ease;
}

.pm-card:hover .pm-card-go {
  gap: 5px;
}

/* TransitionGroup 列表动画 */
.pm-card-move {
  transition: transform 0.24s cubic-bezier(0.2, 0.75, 0.25, 1);
}

.pm-card-enter-active {
  transition: opacity 0.22s ease, transform 0.22s ease;
}

.pm-card-leave-active {
  display: none;
}

.pm-card-enter-from {
  opacity: 0;
  transform: translateY(6px);
}

.pm-grid-loading {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 200px;
  padding: 32px 16px;
  border: 1px dashed #e2e6ec;
  border-radius: var(--radius-panel);
  background: #fafbfc;
  color: #7c8797;
  font-size: 13px;
  animation: pm-fade-in 0.16s ease both;
}

.pm-grid-loading .spin {
  color: #8f3030;
}

@keyframes pm-fade-in {
  from { opacity: 0; }
  to { opacity: 1; }
}

.spin {
  animation: pm-spin 0.9s linear infinite;
}

@keyframes pm-spin {
  to { transform: rotate(360deg); }
}

@keyframes pm-card-in {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: none; }
}

/* ---------- 工作台头部 ---------- */
.pm-wb-head {
  flex-direction: row;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding: 11px 14px;
}

.pm-back {
  flex: none;
}

.pm-wb-title {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1 1 220px;
}

.pm-wb-title-text {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.pm-wb-title-text h2 {
  margin: 0;
  font-size: 17px;
  line-height: 1.35;
  font-weight: 700;
  color: #222a35;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.pm-wb-title-text small {
  font-size: 11.5px;
  color: #8590a0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.pm-view-tabs {
  flex: none;
}

.pm-view-tabs button {
  transition: background-color 0.16s ease, color 0.16s ease;
  cursor: pointer;
}

/* ---------- 工作台布局 ---------- */
.pm-layout {
  display: grid;
  grid-template-columns: clamp(290px, 27%, 390px) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
  min-width: 0;
  animation: pm-view-in 0.2s ease both;
}

.pm-tree-panel {
  position: sticky;
  top: 72px;
  max-height: calc(100dvh - 96px);
  min-height: 420px;
}

.pm-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pm-detail {
  min-width: 0;
  overflow: hidden;
}

.pm-detail-head {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px 16px 13px;
  border-bottom: 1px solid #eef1f4;
  background: linear-gradient(180deg, #fdfdfe, #ffffff);
}

.pm-crumbs {
  display: flex;
  align-items: center;
  gap: 3px;
  flex-wrap: wrap;
  font-size: 12px;
  color: #9099a8;
}

.pm-crumb {
  border: 0;
  background: none;
  padding: 1px 3px;
  border-radius: 4px;
  color: #788394;
  font-size: 12px;
  cursor: pointer;
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: color 0.16s ease, background-color 0.16s ease;
}

button.pm-crumb:hover {
  color: #8f3030;
  background: #fbf1ef;
}

.pm-crumb.is-cur {
  color: #566171;
  cursor: default;
  font-weight: 600;
}

.pm-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.pm-title-row h3 {
  margin: 0;
  font-size: 18px;
  line-height: 1.35;
  font-weight: 700;
  color: #202834;
  overflow-wrap: anywhere;
}

.pm-level-pill {
  flex: none;
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  border-radius: 6px;
  font-size: 11.5px;
  font-weight: 700;
  letter-spacing: 0.02em;
}

.pm-chip {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 7px;
  border-radius: 6px;
  border: 1px solid #e2e7ee;
  background: #f8fafc;
  color: #667182;
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.pm-edit-btn {
  margin-left: auto;
  flex: none;
}

.pm-code-line {
  margin: 0;
  font-size: 12px;
  line-height: 1.65;
  color: #7c8797;
  overflow-wrap: anywhere;
}

.pm-code-line code {
  font-family: var(--font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
  font-size: 11.5px;
  padding: 1px 5px;
  border-radius: 4px;
  background: #f1f4f7;
  color: #4a5361;
}

.pm-inline-link {
  display: inline;
  font-size: 12px;
  vertical-align: baseline;
}

.pm-detail-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 13px 14px 15px;
  min-width: 0;
}
.pm-pds-block { min-width: 0; }
.pm-l4-body > .pm-pds-block { grid-column: 1 / -1; }

.pm-subpanel {
  min-width: 0;
  padding: 12px 13px 13px;
  border: 1px solid #e7ebf1;
  border-radius: 10px;
  background: #fff;
  box-shadow: 0 1px 2px rgba(20, 30, 50, 0.03);
}

.pm-diagram-panel {
  padding: 11px 12px 12px;
  background: #fcfdfe;
}
.pm-activity-tab-state {
  min-width: 0;
}

.pm-sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 9px;
}

.pm-sec-head h4 {
  margin: 0;
  font-size: 13.5px;
  font-weight: 700;
  color: #2f3946;
}

.pm-sec-count {
  font-size: 11.5px;
  color: #8b95a4;
  font-variant-numeric: tabular-nums;
}

.pm-supplement-btn {
  flex: none;
  min-height: 28px;
  padding: 3px 10px;
  font-size: 12px;
}

.pm-local-source-note {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px 7px;
  margin: 0 0 7px;
  padding: 5px 9px;
  border: 1px solid #cfe4d8;
  border-radius: 7px;
  background: #f3faf5;
  color: #476958;
  font-size: 12px;
  line-height: 1.6;
}

.pm-local-source-note svg {
  flex: none;
  color: #2e8b58;
}

.pm-validation-box {
  margin: 0 0 8px;
  border: 1px solid #ead9ae;
  border-radius: 8px;
  background: #fffbf2;
  color: #6f5721;
  font-size: 12px;
}
.pm-validation-box.is-hard {
  border-color: #e7b9b9;
  background: #fff7f7;
  color: #7d2c2c;
}
.pm-validation-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 8px;
  padding: 7px 10px;
  line-height: 1.6;
}
.pm-validation-head > svg {
  flex: none;
  color: #b17b1a;
}
.pm-validation-box.is-hard .pm-validation-head > svg {
  color: #b24b4b;
}
.pm-validation-head strong {
  font-size: 12.5px;
}
.pm-validation-sub {
  color: #937d55;
  font-size: 11.5px;
}
.pm-validation-box.is-hard .pm-validation-sub {
  color: #a06c6c;
}
.pm-validation-head .link {
  padding: 0;
  font-size: 11.5px;
}
.pm-validation-details {
  display: grid;
  gap: 8px;
  padding: 6px 10px 8px;
  border-top: 1px solid #f0e2c4;
}
.pm-validation-box.is-hard .pm-validation-details {
  border-top-color: #f0d0d0;
}
.pm-validation-details section {
  display: grid;
  gap: 4px;
}
.pm-validation-diagram {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 8px;
  font-size: 12px;
}
.pm-validation-diagram strong {
  font-size: 12px;
}
.pm-validation-source {
  color: #97866a;
  font-size: 11.5px;
}
.pm-validation-count {
  color: #916b20;
  font-size: 11.5px;
  font-weight: 600;
}
.pm-validation-box.is-hard .pm-validation-count {
  color: #a14141;
}
.pm-validation-diagram .link {
  padding: 0;
  font-size: 11.5px;
}
.pm-validation-list {
  display: grid;
  gap: 3px;
  margin: 0;
  padding: 0;
  list-style: none;
  max-height: 190px;
  overflow: auto;
  color: #78623a;
  font-size: 11.5px;
  line-height: 1.65;
}
.pm-validation-list li {
  display: flex;
  align-items: flex-start;
  gap: 6px;
}
.pm-validation-list em {
  flex: none;
  padding: 0 5px;
  border-radius: 4px;
  background: #f4e7c2;
  color: #775512;
  font-style: normal;
  font-size: 10.5px;
  line-height: 18px;
}
.pm-validation-list em.is-hard {
  background: #f8dcdc;
  color: #9a3030;
}

.pm-def-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 9px 12px;
  margin: 0;
}

.pm-def-row {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  gap: 10px;
  align-items: start;
  min-width: 0;
}

.pm-def-row dt {
  margin: 0;
  padding-top: 1px;
  font-size: 11.5px;
  line-height: 1.7;
  font-weight: 600;
  color: #8d97a7;
  overflow-wrap: anywhere;
}

.pm-def-row dd {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: #3c4553;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.pm-details {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed #e6ebf1;
}

.pm-details summary {
  cursor: pointer;
  font-size: 12px;
  color: #6f7b8c;
  user-select: none;
  margin-bottom: 8px;
}

.pm-details summary:hover {
  color: #8f3030;
}

.pm-muted-note {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: #8b95a4;
}

.pm-inline-loading {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-top: 10px;
  font-size: 12px;
  color: #7c8797;
}

/* ---------- 待补源泳道图定位条 ---------- */
.pm-missing {
  padding: 0;
  overflow: hidden;
  border-color: #f0dcbd;
  background: linear-gradient(180deg, #fffbf4 0%, #fffdf9 100%);
}

.pm-missing-head {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 10px 14px;
  border: 0;
  background: transparent;
  color: #7a4f0e;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.16s ease;
}

.pm-missing-head:hover {
  background: rgba(197, 140, 44, 0.08);
}

.pm-missing-icon {
  flex: none;
  color: #c58c2c;
}

.pm-missing-title {
  flex: none;
  font-weight: 700;
  color: #6f470c;
}

.pm-missing-title em {
  font-style: normal;
  font-variant-numeric: tabular-nums;
  padding: 0 6px;
  margin: 0 1px;
  border-radius: 999px;
  background: #f6e3c2;
  color: #8a5a12;
  font-size: 12px;
}

.pm-missing-sub {
  flex: 1 1 auto;
  min-width: 0;
  font-size: 12px;
  color: #a2814c;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pm-missing-caret {
  flex: none;
  color: #b28d55;
  transition: transform 0.2s ease;
}

.pm-missing.is-collapsed .pm-missing-caret {
  transform: rotate(-90deg);
}

.pm-missing-fold {
  display: grid;
  grid-template-rows: 1fr;
  transition: grid-template-rows 0.22s ease, opacity 0.18s ease;
}

.pm-missing.is-collapsed .pm-missing-fold {
  grid-template-rows: 0fr;
  opacity: 0;
}

.pm-missing-body {
  min-height: 0;
  overflow: hidden;
}

.pm-missing-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 138px;
  overflow-y: auto;
  padding: 0 14px 4px;
}

.pm-missing-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  padding: 4px 9px 4px 5px;
  border: 1px solid #eed9b8;
  border-radius: 8px;
  background: #fff;
  color: #4a3a20;
  font-size: 12px;
  line-height: 1.4;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease, transform 0.14s ease, box-shadow 0.16s ease;
}

.pm-missing-chip:hover {
  border-color: #d9a35a;
  background: #fff7ea;
  transform: translateY(-1px);
  box-shadow: 0 2px 6px rgba(154, 102, 22, 0.12);
}

.pm-missing-chip.is-cur {
  border-color: #c58c2c;
  background: #fdf0d8;
  box-shadow: 0 0 0 2px rgba(197, 140, 44, 0.18);
}

.pm-missing-chip-no {
  flex: none;
  padding: 1px 5px;
  border-radius: 5px;
  background: #f8ecd6;
  color: #8a5a12;
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.pm-missing-chip-name {
  min-width: 0;
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 600;
  color: #3d3322;
}

.pm-missing-chip small {
  flex: none;
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11px;
  color: #a2814c;
}

.pm-missing-note {
  display: flex;
  align-items: center;
  gap: 5px;
  margin: 0;
  padding: 4px 14px 10px;
  font-size: 11.5px;
  color: #a2814c;
}

.pm-missing-note svg {
  flex: none;
}

/* ---------- L2 活动列表 / 角色 ---------- */
.pm-stream-cover {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 9px;
  font-size: 11.5px;
  color: #7c8797;
}

.pm-stream-cover .pm-cover-track {
  flex: 1 1 auto;
  max-width: 320px;
}

.pm-flow-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.pm-flow-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 9px 10px;
  border: 1px solid #edf0f4;
  border-radius: 8px;
  background: #fff;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease, transform 0.14s ease;
}

.pm-flow-row:hover {
  border-color: #e1c3c0;
  background: #fffaf9;
  transform: translateX(2px);
}

.pm-flow-order {
  flex: none;
  min-width: 62px;
  padding: 2px 6px;
  border-radius: 5px;
  background: #f5f7fa;
  color: #6f7b8c;
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  text-align: center;
}

.pm-flow-body {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.pm-flow-body strong {
  font-size: 13px;
  font-weight: 600;
  color: #2c3542;
  overflow-wrap: anywhere;
}

.pm-flow-body small {
  font-size: 11.5px;
  color: #8b95a4;
  line-height: 1.5;
  overflow: hidden;
  text-overflow: ellipsis;
  display: -webkit-box;
  -webkit-line-clamp: 1;
  -webkit-box-orient: vertical;
}

.pm-flow-pill {
  flex: none;
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
  white-space: nowrap;
}

.pm-flow-pill.is-ok { background: #eaf6f0; color: #25734f; }
.pm-flow-pill.is-warn { background: #fdf3e2; color: #9a6616; }
.pm-flow-pill.is-info { background: #ebf3fb; color: #2f6596; }
.pm-flow-pill.is-muted { background: #eff2f5; color: #707b8a; }

.pm-flow-arrow {
  flex: none;
  color: #a5aebb;
  transition: transform 0.16s ease, color 0.16s ease;
}

.pm-flow-row:hover .pm-flow-arrow {
  color: #8f3030;
  transform: translateX(2px);
}

.pm-role-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 168px;
  overflow-y: auto;
  padding-right: 2px;
}

.pm-role-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 9px;
  border: 1px solid #e2e7ee;
  border-radius: 999px;
  background: #fafbfc;
  color: #4f5a69;
  font-size: 12px;
  line-height: 1.4;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease, color 0.16s ease;
}

.pm-role-chip:hover {
  border-color: #d3b2ad;
  background: #fff7f5;
  color: #8f3030;
}

/* ---------- L3 泳道与下半区 ---------- */
.pm-diagram-tabs button {
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.pm-diagram-tabs em {
  font-style: normal;
  font-size: 11px;
  padding: 0 5px;
  border-radius: 999px;
  background: rgba(0, 0, 0, 0.06);
  font-variant-numeric: tabular-nums;
}

.pm-diagram-notice {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 0 0 10px;
  padding: 8px 10px;
  border-radius: 8px;
  background: #f2f8ff;
  color: #36587a;
  font-size: 12px;
  line-height: 1.6;
}

.pm-diagram-notice svg {
  flex: none;
  margin-top: 2px;
}

.pm-diagram-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 240px;
  padding: 22px 18px;
  border: 1px dashed #d9e0e8;
  border-radius: 10px;
  background: #fbfcfd;
  color: #8b95a4;
  text-align: center;
}

.pm-diagram-empty p {
  margin: 0;
  max-width: 420px;
  font-size: 12.5px;
  line-height: 1.6;
}

.pm-model-wrap {
  border: 1px solid #e3e8ef;
  border-radius: 10px;
  padding: 10px;
  background: #fff;
  overflow: auto;
}

.pm-l3-lower,
.pm-l4-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.pm-l4-body {
  padding: 13px 14px 15px;
}

.pm-task-search {
  margin-bottom: 8px;
  flex: none;
}

.pm-task-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
  max-height: 360px;
  overflow-y: auto;
  padding-right: 2px;
}

.pm-task-list-compact {
  max-height: 440px;
}

.pm-task-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 8px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: #fafbfc;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease;
}

.pm-task-row:hover {
  border-color: #e3c7c4;
  background: #fffaf9;
}

.pm-task-row.is-cur {
  border-color: #d9a3a3;
  background: #fff4f2;
  box-shadow: inset 3px 0 0 #a43c3c;
}

.pm-task-order {
  flex: none;
  max-width: 108px;
  padding: 2px 6px;
  border-radius: 5px;
  background: #f0f3f7;
  color: #647084;
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pm-task-body {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.pm-task-body strong {
  font-size: 12.5px;
  font-weight: 600;
  color: #2f3845;
  overflow-wrap: anywhere;
}

.pm-task-body small {
  font-size: 11px;
  color: #8b95a4;
  line-height: 1.45;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pm-task-row > svg {
  flex: none;
  color: #a5aebb;
}

.pm-sibling-note {
  margin-bottom: 8px;
}

/* ---------- 流程清单 ---------- */
.pm-list-panel {
  min-width: 0;
  overflow: hidden;
}

.pm-list-tools {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 12px 14px;
  border-bottom: 1px solid #eef1f4;
}

.pm-list-search {
  flex: 1 1 260px;
  max-width: 420px;
}

.pm-list-types button {
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.pm-list-export {
  display: flex;
  gap: 6px;
  margin-left: auto;
  flex-wrap: wrap;
}

.pm-list-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding: 9px 15px;
  background: #fafbfc;
  border-bottom: 1px solid #eef1f4;
  font-size: 12px;
  color: #7c8797;
}

.pm-list-summary b {
  color: #333c48;
  font-variant-numeric: tabular-nums;
}

.pm-list-summary small {
  font-size: 11.5px;
  color: #929cab;
}

.pm-list-scroll {
  overflow: auto;
  max-height: 66vh;
}

.pm-list-table {
  min-width: 960px;
}

.pm-list-row {
  display: grid;
  grid-template-columns: 72px 112px minmax(170px, 1.5fr) minmax(130px, 1fr) minmax(130px, 1fr) minmax(150px, 1.15fr) minmax(160px, 1.2fr) 22px;
  gap: 10px;
  align-items: center;
  width: 100%;
  padding: 9px 14px;
  border: 0;
  border-bottom: 1px solid #eef1f4;
  background: #fff;
  text-align: left;
  font-size: 12px;
  color: #4d5868;
}

.pm-list-head {
  position: sticky;
  top: 0;
  z-index: 1;
  background: #fafbfc;
  color: #7d8898;
  font-size: 11.5px;
  font-weight: 600;
}

.pm-list-item {
  cursor: pointer;
  transition: background-color 0.14s ease;
}

.pm-list-item:hover {
  background: #fffaf9;
}

.pm-list-item:focus-visible {
  outline: none;
  background: #fff4f2;
  box-shadow: inset 3px 0 0 #a43c3c;
}

.pm-list-order {
  font-variant-numeric: tabular-nums;
  color: #647084;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pm-list-name {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.pm-list-name strong {
  font-size: 12.5px;
  font-weight: 600;
  color: #2b3441;
  overflow-wrap: anywhere;
}

.pm-list-name small {
  font-family: var(--font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
  font-size: 10.5px;
  color: #909aa9;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pm-list-text {
  min-width: 0;
  overflow-wrap: anywhere;
  line-height: 1.5;
}

.pm-list-desc {
  color: #7c8797;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.pm-list-go {
  color: #a5aebb;
  display: inline-flex;
  justify-content: center;
  transition: transform 0.16s ease, color 0.16s ease;
}

.pm-list-item:hover .pm-list-go {
  color: #8f3030;
  transform: translateX(2px);
}

.pm-level-tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 7px;
  border-radius: 5px;
  font-style: normal;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}

.pm-level-tag.is-role { background: #f1ecf8; color: #6943a1; }

/* ---------- 视图切换动效 ---------- */
.pm-view-enter-active,
.pm-view-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}

.pm-view-enter-from {
  opacity: 0;
  transform: translateY(4px);
}

.pm-view-leave-to {
  opacity: 0;
  transform: translateY(-3px);
}

.pm-panel-enter-active,
.pm-panel-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}

.pm-panel-enter-from {
  opacity: 0;
  transform: translateY(4px);
}

.pm-panel-leave-to {
  opacity: 0;
  transform: translateY(-3px);
}

@keyframes pm-view-in {
  from { opacity: 0; }
  to { opacity: 1; }
}

/* ---------- 浅层展开抽屉 ---------- */
:global(.pp-overlay) {
  background-color: rgba(20, 29, 38, 0.42);
}

:global(.el-drawer.pp-drawer) {
  border-radius: 14px 0 0 14px;
  overflow: hidden;
  box-shadow: 0 22px 60px rgba(20, 30, 48, 0.24);
}

:global(.el-drawer__body.pp-host) {
  padding: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.pp {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: #f5f7fb;
  color: #2b313b;
  --lc: #8f3030;
  --lc2: #b95a44;
}

.pp.is-asset {
  --lc: #3f566b;
  --lc2: #668097;
}

.pp-head {
  position: relative;
  flex: none;
  padding: 14px 18px 15px;
  color: #fff;
  background: linear-gradient(135deg, var(--lc), var(--lc2));
  overflow: hidden;
}

.pp-head::after {
  content: '';
  position: absolute;
  right: -46px;
  top: -56px;
  width: 170px;
  height: 170px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.08);
  pointer-events: none;
}

.pp-head > * {
  position: relative;
  z-index: 1;
}

.pp-head-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.pp-crumbs {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  font-size: 11.5px;
  line-height: 1.6;
  color: rgba(255, 255, 255, 0.72);
  min-width: 0;
}

.pp-crumb {
  overflow-wrap: anywhere;
}

.pp-crumb.is-cur {
  color: rgba(255, 255, 255, 0.92);
  font-weight: 600;
}

.pp-crumb-sep {
  opacity: 0.55;
}

.pp-close {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 1px solid rgba(255, 255, 255, 0.28);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.12);
  color: #fff;
  cursor: pointer;
  transition: background-color 0.16s ease, transform 0.12s ease;
}

.pp-close:hover {
  background: rgba(255, 255, 255, 0.24);
}

.pp-close:active {
  transform: scale(0.94);
}

.pp-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 8px;
}

.pp-title {
  margin: 0;
  font-size: 18px;
  line-height: 1.4;
  font-weight: 700;
  color: #fff;
  overflow-wrap: anywhere;
}

.pp-badge {
  flex: none;
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.2);
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.5;
  white-space: nowrap;
}

.pp-badge.is-soft {
  background: rgba(255, 255, 255, 0.12);
  border: 1px solid rgba(255, 255, 255, 0.22);
}

.pp-lv {
  flex: none;
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.5;
  white-space: nowrap;
}

.pp-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 5px 12px;
  margin-top: 9px;
  font-size: 11.5px;
  line-height: 1.6;
  color: rgba(255, 255, 255, 0.76);
}

.pp-meta b {
  color: #fff;
  font-weight: 600;
}
.pp-theme-desc {
  margin: 8px 0 0;
  color: rgba(255, 255, 255, 0.78);
  font-size: 11.5px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}

.pp-code {
  font-family: var(--font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
  font-size: 11px;
}

.pp-scroll {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 14px 16px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.pp-sec {
  min-width: 0;
  padding: 11px 13px 12px;
  background: #fff;
  border: 1px solid #e3e8ef;
  border-radius: 10px;
  box-shadow: 0 1px 2px rgba(20, 30, 50, 0.04);
  animation: pp-in 0.26s cubic-bezier(0.2, 0.75, 0.25, 1) both;
}

.pp-sec:nth-child(1) { animation-delay: 0.03s; }
.pp-sec:nth-child(2) { animation-delay: 0.08s; }
.pp-sec:nth-child(3) { animation-delay: 0.13s; }
.pp-sec:nth-child(4) { animation-delay: 0.18s; }
.pp-sec:nth-child(5) { animation-delay: 0.23s; }
.pp-sec:nth-child(6) { animation-delay: 0.28s; }

.pp-sec-head {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 8px;
}

.pp-sec-head h4 {
  margin: 0;
  font-size: 13px;
  font-weight: 700;
  color: #303946;
}

.pp-ico {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 23px;
  height: 23px;
  border-radius: 6px;
  background: #fbf0ee;
  color: var(--lc);
}

.pp.is-asset .pp-ico {
  background: #edf2f6;
}

.pp-sec-tag {
  margin-left: auto;
  padding: 1px 7px;
  border-radius: 999px;
  background: #f1f4f7;
  color: #7c8797;
  font-size: 10.5px;
  white-space: nowrap;
}

.pp-summary {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.pp-summary > div {
  display: grid;
  grid-template-columns: 74px minmax(0, 1fr);
  gap: 8px;
}

.pp-summary dt {
  font-size: 11.5px;
  line-height: 1.75;
  font-weight: 600;
  color: #8d97a7;
}

.pp-summary dd {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.75;
  color: #3c4453;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  text-align: justify;
}

.pp-summary-compact {
  margin-top: 7px;
  padding-top: 7px;
  border-top: 1px dashed #e7ebf1;
}

.pp-summary-compact > div {
  grid-template-columns: 68px minmax(0, 1fr);
}

.pp-mono {
  font-family: var(--font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
  font-size: 11px !important;
  color: #667182 !important;
}

.pp-muted {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.65;
  color: #8b95a4;
}

.pp-remark {
  margin: 0;
  padding: 9px 10px;
  border-radius: 8px;
  background: #f8fafc;
  color: #5f6b7c;
  font-size: 12px;
  line-height: 1.7;
}

.pp-link-group {
  display: grid;
  grid-template-columns: 68px minmax(0, 1fr);
  gap: 8px;
  align-items: start;
  padding: 4px 0;
}

.pp-link-group + .pp-link-group {
  border-top: 1px dashed #edf0f4;
  margin-top: 4px;
  padding-top: 7px;
}

.pp-link-label {
  font-size: 11.5px;
  line-height: 1.8;
  font-weight: 600;
  color: #8d97a7;
}

.pp-link-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  min-width: 0;
}

.pp-link-chip {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid #e1e7ee;
  background: #f8fafc;
  color: #485360;
  font-size: 11.5px;
  line-height: 1.55;
  max-width: 100%;
  overflow-wrap: anywhere;
}

.pp-link-more {
  display: inline-flex;
  align-items: center;
  padding: 2px 6px;
  color: #8b95a4;
  font-size: 11.5px;
}

.pp-task-card {
  display: block;
  width: 100%;
  padding: 10px 11px;
  border: 1px solid #ead6d3;
  border-radius: 9px;
  background: #fffaf9;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.16s ease, box-shadow 0.18s ease, transform 0.16s ease;
}

.pp-task-card:hover {
  border-color: #d6a6a0;
  box-shadow: 0 4px 12px rgba(120, 45, 35, 0.1);
  transform: translateY(-1px);
}

.pp-task-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: #2e3642;
}

.pp-task-title strong {
  font-size: 13px;
  font-weight: 700;
  overflow-wrap: anywhere;
}

.pp-task-title svg {
  flex: none;
  color: #a06a66;
}

.pp-task-card > small {
  display: block;
  margin-top: 2px;
  font-size: 11px;
  color: #8b95a4;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.pp-related-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-top: 8px;
}

.pp-related-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 9px;
  border: 1px solid #e6ebf1;
  border-radius: 7px;
  background: #fafbfc;
  text-align: left;
  color: #3f4957;
  font-size: 12.5px;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease;
}

.pp-related-item:hover {
  border-color: #d6a6a0;
  background: #fff8f7;
}

.pp-related-item span {
  min-width: 0;
  overflow-wrap: anywhere;
}

.pp-related-item small {
  flex: none;
  font-size: 11px;
  color: #8b95a4;
  font-variant-numeric: tabular-nums;
}

.pp-note-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.pp-note-list li {
  position: relative;
  padding: 6px 9px 6px 18px;
  border-radius: 7px;
  background: #f8fafc;
  color: #586373;
  font-size: 12px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}

.pp-note-list li::before {
  content: '';
  position: absolute;
  left: 8px;
  top: 12px;
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: #b06a64;
}

.pp-foot {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 11px 16px 13px;
  background: #fff;
  border-top: 1px solid #e3e8ef;
  box-shadow: 0 -4px 14px rgba(20, 30, 50, 0.05);
  animation: pp-foot-in 0.26s ease 0.1s both;
}

.pp-foot-note {
  font-size: 11.5px;
  line-height: 1.55;
  color: #8b95a4;
}

.pp-edit-error {
  margin: 0;
  padding: 7px 9px;
  border-radius: 7px;
  background: var(--danger-soft, #fdecea);
  color: var(--danger, #b42318);
  font-size: 12px;
  line-height: 1.5;
}

.pp-foot-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}

.pp-foot-actions .button {
  transition: border-color 0.16s ease, background-color 0.16s ease, transform 0.12s ease;
}

.pp-foot-actions .button:active {
  transform: scale(0.97);
}

.pp-go {
  min-width: 128px;
}

@keyframes pp-in {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: none; }
}

@keyframes pp-foot-in {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: none; }
}

/* ---------- 响应式 ---------- */
@media (max-width: 1100px) {
  .pm-stats,
  .pm-sk-stats {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .pm-stat,
  .pm-sk-stat {
    border-bottom: 1px solid #eef1f4;
  }

  .pm-stat-cover,
  .pm-sk-stat:last-child {
    grid-column: span 3;
    border-right: 0;
  }

  .pm-stat:nth-child(3n),
  .pm-sk-stat:nth-child(3n) {
    border-right: 0;
  }

  .pm-layout,
  .pm-layout-skeleton {
    grid-template-columns: clamp(260px, 32%, 320px) minmax(0, 1fr);
  }

  .pm-l3-lower,
  .pm-l4-body {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 900px) {
  .pm-layout,
  .pm-layout-skeleton {
    grid-template-columns: minmax(0, 1fr);
  }

  .pm-tree-panel {
    position: static;
    max-height: 360px;
    min-height: 280px;
  }

  .pm-view-tabs {
    margin-left: 0;
  }

  .pm-def-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .pm-stats,
  .pm-sk-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .pm-stat-cover,
  .pm-sk-stat:last-child {
    grid-column: span 2;
  }

  .pm-stat:nth-child(3n),
  .pm-sk-stat:nth-child(3n) {
    border-right: 1px solid #eef1f4;
  }

  .pm-stat:nth-child(2n),
  .pm-sk-stat:nth-child(2n) {
    border-right: 0;
  }

  .pm-toolbar {
    gap: 8px;
  }

  .pm-sort {
    margin-left: 0;
  }

  .pm-clear-filter {
    margin-left: 0;
  }

  .pm-list-export {
    margin-left: 0;
    width: 100%;
  }

  .pm-wb-title-text small {
    white-space: normal;
  }
}

@media (prefers-reduced-motion: reduce) {
  .pm-sk-line,
  .pm-card,
  .pm-sec,
  .pm-foot,
  .pm-layout,
  .pm-grid-loading,
  .spin {
    animation: none !important;
  }

  .pm-card,
  .pm-card-go,
  .pm-flow-row,
  .pm-flow-arrow,
  .pm-filter-chip,
  .pm-missing-head,
  .pm-missing-fold,
  .pm-missing-caret,
  .pm-missing-chip,
  .pm-task-row,
  .pm-role-chip,
  .pm-list-item,
  .pm-list-go,
  .pm-cover-track i,
  .pm-card-move,
  .pm-card-enter-active,
  .pm-view-enter-active,
  .pm-view-leave-active,
  .pm-panel-enter-active,
  .pm-panel-leave-active,
  .pp-close,
  .pp-task-card,
  .pp-related-item,
  .pp-foot-actions .button {
    transition: none !important;
  }
}

/* ---------- 领域属性（流程总览卡片 + 工作台内嵌定义） ---------- */
.pm-domain-kind {
  flex: none;
  display: inline-flex;
  align-items: center;
  max-width: 92px;
  padding: 1px 6px;
  overflow: hidden;
  border-radius: 999px;
  background: #eef4fa;
  color: #55728d;
  font-size: 10px;
  font-weight: 600;
  line-height: 1.65;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.pm-card-purpose {
  display: -webkit-box;
  margin: -3px 0 0;
  overflow: hidden;
  color: #5e7489;
  font-size: 11.5px;
  line-height: 1.7;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}
.pm-domain-panel {
  display: grid;
  gap: 9px;
  padding: 11px 14px 12px;
  background: linear-gradient(120deg, #fcfaf7, #fff 55%);
}
.pm-domain-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  flex-wrap: wrap;
}
.pm-domain-panel-title {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
  min-width: 0;
}
.pm-domain-panel-title h3 {
  margin: 0;
  color: #293e53;
  font-size: 13px;
  line-height: 1.5;
}
.pm-domain-panel-title small {
  color: #8a99aa;
  font-size: 10.5px;
}
.pm-domain-panel-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-left: auto;
  font-size: 12px;
}
.pm-domain-panel-actions .link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 12px;
}
.pm-domain-panel-actions .link:disabled { opacity: 0.5; cursor: wait; }
.pm-domain-chevron-open { transform: rotate(180deg); }
.pm-domain-chevron-open, .pm-domain-panel-actions svg { transition: transform 0.16s ease; }
.pm-domain-retire { color: #a24a39; }
.pm-domain-meaning {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 18px;
}
.pm-domain-meaning > div, .pm-domain-extra-row > div { min-width: 0; }
.pm-domain-meaning span, .pm-domain-extra-row span {
  display: inline-block;
  margin-bottom: 3px;
  color: #8a6a43;
  font-size: 10.5px;
  font-weight: 600;
}
.pm-domain-meaning p, .pm-domain-extra-row p {
  margin: 0;
  color: #566b80;
  font-size: 11.5px;
  line-height: 1.75;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.pm-domain-extra {
  display: grid;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid #edf1f6;
}
.pm-domain-extra-row { display: grid; gap: 10px 18px; }
.pm-domain-extra-row.is-two { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.pm-domain-extra-row.is-three { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.pm-domain-extra-row span { color: #6f879e; }
.pm-domain-tags { display: flex; flex-wrap: wrap; gap: 4px; }
.pm-domain-tags i {
  padding: 2px 6px;
  border: 1px solid #e0e9f1;
  border-radius: 5px;
  background: #f7fafc;
  color: #48647d;
  font-size: 10.5px;
  font-style: normal;
  line-height: 1.55;
}
.pm-domain-tags.is-soft i { border-color: #e8e4db; background: #fcfaf6; color: #716858; }
.pm-domain-tags .pm-domain-role-link { padding: 0; border: 0; background: none; color: #365f85; font: inherit; font-size: inherit; line-height: inherit; text-align: left; text-decoration: underline dotted; text-underline-offset: 2px; cursor: pointer; }
.pm-domain-tags .pm-domain-role-link:hover { color: #9b3d30; }
.pm-domain-tags .pm-domain-role-link:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; border-radius: 2px; }
@media (max-width: 900px) {
  .pm-domain-meaning, .pm-domain-extra-row.is-two, .pm-domain-extra-row.is-three { grid-template-columns: minmax(0, 1fr); }
}

/* ---------- 领域目录 / 领域分块图切换 ---------- */
.pm-overview-tabs { flex: none; }
.pm-overview-tabs button { white-space: nowrap; }
.pm-overview-body.is-blocks { grid-template-columns: minmax(0, 1fr); }

/* ---------- 领域分块图 ---------- */
.db-board {
  display: grid;
  gap: 14px;
  padding: 1px 1px 4px;
}
.db-block {
  display: grid;
  grid-template-columns: 92px minmax(0, 1fr);
  overflow: hidden;
  border: 1px solid #ecdcdc;
  border-radius: 12px;
  background: #fff;
  box-shadow: 0 1px 2px rgba(86, 24, 24, 0.04);
}
.db-rail {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-width: 0;
  padding: 16px 8px;
  color: #fff;
  text-align: center;
  background: linear-gradient(170deg, #b00000, #7a0000);
}
.db-block.is-management .db-rail { background: linear-gradient(170deg, #7f1d1d, #3f0d0d); }
.db-block.is-customer .db-rail { background: linear-gradient(170deg, #b4532a, #7c3211); }
.db-block.is-business .db-rail { background: linear-gradient(170deg, #9a6a2f, #5e3c12); }
.db-block.is-other .db-rail { background: linear-gradient(170deg, #6b7280, #3f4652); }
.db-rail-icon {
  display: inline-grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.16);
}
.db-rail h3 {
  margin: 0;
  min-width: 0;
  color: #fff;
  font-size: 17px;
  font-weight: 700;
  line-height: 1.45;
  letter-spacing: 0.04em;
  overflow-wrap: anywhere;
}
.db-rail small {
  color: rgba(255, 255, 255, 0.82);
  font-size: 11px;
  line-height: 1.4;
}
.db-rail em {
  color: rgba(255, 255, 255, 0.66);
  font-size: 10px;
  font-style: normal;
  line-height: 1.4;
}
.db-cats {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  align-items: start;
  gap: 9px;
  min-width: 0;
  padding: 10px;
  background: linear-gradient(180deg, #fffafa, #fff);
}
.db-cat {
  min-width: 0;
  overflow: hidden;
  border: 1px solid #f1dfe1;
  border-radius: 8px;
  background: #fff;
}
.db-cat-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  background: #fbecec;
}
.db-cat-head h4 {
  margin: 0;
  min-width: 0;
  color: #8f1e1e;
  font-size: 12.5px;
  font-weight: 700;
  line-height: 1.45;
  overflow-wrap: anywhere;
}
.db-cat-count {
  flex: none;
  display: inline-grid;
  place-items: center;
  min-width: 20px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: rgba(160, 0, 0, 0.1);
  color: #a32c2c;
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}
.db-block-nodes {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 9px 10px 10px;
}
.db-node {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: auto;
  min-width: 86px;
  max-width: 100%;
  min-height: 30px;
  padding: 4px 10px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: #fbeaea;
  color: #7d2525;
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  line-height: 1.45;
  text-align: center;
  overflow-wrap: anywhere;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease, color 0.16s ease, transform 0.16s ease, box-shadow 0.16s ease;
}
.db-node:hover {
  border-color: #e3a3a3;
  background: #fff1f1;
  color: #a00000;
  transform: translateY(-1px);
  box-shadow: 0 2px 6px rgba(160, 0, 0, 0.08);
}
.db-node:active { transform: translateY(0); }
.db-node.is-active {
  border-color: #b00000;
  background: #fff0f0;
  color: #a00000;
  box-shadow: 0 0 0 2px rgba(176, 0, 0, 0.08);
}
.db-node:focus-visible {
  outline: 2px solid rgba(176, 0, 0, 0.3);
  outline-offset: 1px;
  border-color: #c98383;
  color: #a00000;
}
@media (max-width: 760px) {
  .db-block { grid-template-columns: minmax(0, 1fr); }
  .db-rail {
    flex-direction: row;
    justify-content: flex-start;
    gap: 8px;
    padding: 10px 12px;
    text-align: left;
  }
  .db-rail-icon { width: 28px; height: 28px; }
  .db-rail h3 { font-size: 15px; }
  .db-cats { grid-template-columns: minmax(0, 1fr); padding: 9px; }
}

/* ---------- 领域节点缓冲抽屉 ---------- */
.dm-preview { --lc: #a30000; --lc2: #870000; }
.db-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 6px;
  margin: 0;
}
.db-stats > div {
  min-width: 0;
  padding: 8px 9px;
  border: 1px solid #e4e9f0;
  border-radius: 8px;
  background: #fff;
}
.db-stats dt {
  color: #8997a8;
  font-size: 10.5px;
  line-height: 1.4;
  white-space: nowrap;
}
.db-stats dd {
  margin: 2px 0 0;
  color: #30445a;
  font-size: 18px;
  font-weight: 700;
  line-height: 1.3;
  font-variant-numeric: tabular-nums;
}

@media (max-width: 480px) {
  .db-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (prefers-reduced-motion: reduce) {
  .db-node { transition: none; }
  .db-node:hover { transform: none; }
}

/* ---------- 领域详情四页 ---------- */
.pm-domain-page-bar {
  display: flex;
  align-items: center;
  padding: 8px 12px;
}
.pm-domain-page-tabs { flex-wrap: wrap; }
.pm-domain-page-tabs button { white-space: nowrap; }
.pm-dir-toolbar {
  display: flex;
  justify-content: flex-end;
  padding: 8px 12px;
}
.pm-context-state { min-height: 220px; }
.pm-uploaded-source { display: grid; gap: 8px; margin-bottom: 10px; }

/* ---------- 服务端源图与模型图入口 ---------- */
.pm-source-docs { display: grid; gap: 12px; }
.pm-source-doc { display: grid; gap: 8px; padding: 10px 11px; border: 1px solid #e2e9f1; border-radius: 10px; background: #fbfdff; min-width: 0; }
.pm-source-doc-head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.pm-source-doc-title { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; min-width: 0; }
.pm-source-doc-title strong { color: #2c4259; font-size: 13px; }
.pm-source-doc-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.pm-source-origin { padding: 1px 7px; border-radius: 999px; font-size: 11px; font-weight: 600; background: #eef2f7; color: #516377; }
.pm-source-origin.is-imported { background: #f1f0ea; color: #75683f; }
.pm-source-origin.is-upload { background: #eaf4ee; color: #256b46; }
.pm-source-origin.is-draw { background: #edf2fb; color: #345f95; }
.pm-source-file { color: #78889a; font-size: 11.5px; overflow-wrap: anywhere; }
.pm-source-versions { padding: 8px 10px; border: 1px dashed #d4deea; border-radius: 8px; background: #fff; }
.pm-source-versions ol { display: grid; gap: 6px; margin: 0; padding: 0; list-style: none; }
.pm-source-versions li { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; font-size: 12px; color: #4d6076; }
.pm-source-version-meta { color: #8493a5; font-size: 11.5px; }
.pm-chip.is-draft { background: #fff4dd; color: #8a5c11; }
.pm-chip.is-replace { background: #f3ecfa; color: #694391; }
.pm-model-toolbar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 8px; }
.pm-model-toolbar-info { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; min-width: 0; }
.pm-model-toolbar-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.pm-ledger { display: grid; gap: 10px; min-width: 0; }
.pm-ledger-tools { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.pm-ledger-search { display: flex; align-items: center; gap: 6px; flex: 1 1 240px; min-height: 32px; padding: 0 9px; border: 1px solid #dbe3ed; border-radius: 7px; background: #fff; color: #7c8b9d; }
.pm-ledger-search input { flex: 1; min-width: 0; border: 0; outline: 0; font-size: 12.5px; color: #2d3d4f; background: transparent; }
.pm-ledger-status { flex-wrap: wrap; }
.pm-ledger-status button.is-on { color: #fff; background: #3c6a9e; }
.pm-ledger-hint { margin: 0; color: #7d8c9e; font-size: 11.5px; line-height: 1.6; }
.pm-ledger-table-wrap { max-height: 56vh; overflow: auto; border: 1px solid #e2e9f1; border-radius: 9px; }
.pm-ledger-table { width: 100%; border-collapse: collapse; font-size: 12.5px; }
.pm-ledger-table th { position: sticky; top: 0; z-index: 1; padding: 8px 10px; text-align: left; font-weight: 600; color: #52657a; background: #f5f8fb; white-space: nowrap; }
.pm-ledger-table td { padding: 8px 10px; border-top: 1px solid #edf1f6; color: #3b4d61; vertical-align: top; }
.pm-ledger-table td strong { display: block; color: #263b51; font-size: 12.5px; }
.pm-ledger-table td small { color: #8594a6; font-size: 11px; }
.pm-ledger-table td.is-num { font-variant-numeric: tabular-nums; white-space: nowrap; }
.pm-ledger-state { padding: 1px 7px; border-radius: 999px; font-size: 11px; font-weight: 600; background: #eef2f7; color: #516377; white-space: nowrap; }
.pm-ledger-state.is-missing { background: #fdeeee; color: #a33b3b; }
.pm-ledger-state.is-manual { background: #eef1fb; color: #3f5b99; }
.pm-ledger-state.is-covered { background: #eaf5ee; color: #2b6f49; }
</style>
