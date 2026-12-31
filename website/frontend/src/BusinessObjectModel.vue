<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ArrowRight, ChevronDown, ChevronRight, Download, FileImage, Layers3, ListTree, Network, Pencil, Plus, Search, Trash2, Upload, X } from 'lucide-vue-next'
import { ApiError, api, errorText, loadGraph, type Asset, type Edge, type GraphData } from './api'
import BusinessMap from './BusinessMap.vue'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import ModelBar from './ModelBar.vue'
import ModelAddDrawer, { type ModelAddOption } from './ModelAddDrawer.vue'
import ModelImportDrawer from './ModelImportDrawer.vue'
import ModelEditDrawer from './ModelEditDrawer.vue'
import ModelPdsList, { type PdsListRow } from './ModelPdsList.vue'
import ModelSelect from './ModelSelect.vue'
import ModelSearchWindow from './ModelSearchWindow.vue'
import ModelRowPreview from './ModelRowPreview.vue'
import ModelStandbyDrawer from './ModelStandbyDrawer.vue'
import { PDS_SEARCH_FIELDS, matchesModelSearch, type SearchCondition, type SearchField } from './modelSearch'
import Pagination from './Pagination.vue'
import { saveJson } from './businessModel'
import {
  buildBusinessObjectAtlas,
  entityCountOf,
  fetchObjectEntityLinks,
  objectAction,
  objectSubject,
  type BusinessObjectTopic,
  type ObjectEntityLink,
} from './businessObjectModel'
import { domainErTarget, findBusinessObjectErOccurrences, type ErObjectOccurrence } from './domainEr'
import { entityWorkspace } from './manualModeling'

const props = withDefaults(defineProps<{
  types: string[]
  editor: boolean
  historical: boolean
  baseline?: string
  refreshKey?: number
}>(), {
  baseline: '',
  refreshKey: 0,
})
const route = useRoute()
const router = useRouter()

type TreemapMetric = 'objects' | 'entities'

interface TopicTone {
  main: string
  deep: string
  bg: string
  line: string
}

const TOPIC_TONES: Record<string, TopicTone> = {
  事件: { main: '#b4612c', deep: '#8e4920', bg: '#fff3e9', line: '#edc9ac' },
  资源项: { main: '#287c6d', deep: '#1d5c51', bg: '#eaf7f2', line: '#aedacf' },
  业务方向: { main: '#37679f', deep: '#294e7a', bg: '#edf3fb', line: '#b8cee7' },
  协议: { main: '#7057a6', deep: '#533f80', bg: '#f3effa', line: '#cfc0e8' },
  参与人: { main: '#a44f6b', deep: '#7e3b52', bg: '#fceef3', line: '#e8bfce' },
  产品: { main: '#9b761f', deep: '#765912', bg: '#fbf5e5', line: '#e6d7a3' },
  账户: { main: '#267b96', deep: '#1b5d74', bg: '#eaf6fa', line: '#afd8e5' },
  介质: { main: '#5d6d82', deep: '#445266', bg: '#f0f3f7', line: '#cbd4df' },
  渠道: { main: '#906237', deep: '#6d4926', bg: '#f9f1e8', line: '#e0c6a7' },
  未分类: { main: '#64748b', deep: '#475569', bg: '#f1f5f9', line: '#cbd5e1' },
}
const FALLBACK_TONE = TOPIC_TONES['未分类']

const toolsRef = ref<InstanceType<typeof BusinessMap> | null>(null)
const boTree = ref<InstanceType<typeof DirectoryTree> | null>(null)
const canEdit = computed(() => props.editor && !props.historical)
const activeTopic = ref('')
const expandedTopics = ref<string[]>([])
const selectedId = ref('')
const query = ref('')
const listQuery = ref('')
const searchConditions = ref<SearchCondition[]>([])
const previewRow = ref<PdsListRow | null>(null)
const boTopicFilter = ref('')
const boActionFilter = ref('')
const treemapMetric = ref<TreemapMetric>('objects')
const topicPage = ref(1)
const topicPageSize = ref(24)
const entityPage = ref(1)
const entityPageSize = ref(12)
const topicPreviewOpen = ref(false)
const topicPreviewName = ref('')
const manualOpen = ref(false)
const manualAsset = shallowRef<Asset>()
const standbyOpen = ref(false)
const addOpen = ref(false)
const importOpen = ref(false)

const rawObjects = shallowRef<Asset[]>([])
const rawEntities = shallowRef<Asset[]>([])
const rawEdges = shallowRef<Edge[]>([])
const loadingObjects = ref(true)
const loadingEntities = ref(false)
const entitiesReady = ref(false)
const loadError = ref('')
const entityError = ref('')
let loadSequence = 0
let loadAbort: AbortController | undefined

interface AssetPage {
  items: Asset[]
  total: number
  page: number
  pageSize: number
  baselineId?: string
}

interface ObjectSnapshot {
  objects: Asset[]
  entities: Asset[]
  edges: Edge[]
  savedAt: number
}

let currentBaselineSnapshot: ObjectSnapshot | null = null
const SNAPSHOT_TTL = 60_000

const ledgerGraph = computed<GraphData>(() => ({
  nodes: [...rawObjects.value, ...rawEntities.value],
  edges: rawEdges.value,
}))
const atlas = computed(() => buildBusinessObjectAtlas(ledgerGraph.value))
const objects = computed(() => atlas.value.objects)
const topics = computed(() => atlas.value.topics)
const topicByName = computed(() => new Map(topics.value.map((topic) => [topic.name, topic])))

function boDirectoryTopicAsset(topic: BusinessObjectTopic): Asset {
  return {
    id: `bo-dir:topic:${topic.name}`,
    code: '',
    name: topic.name,
    domain: 'BUSINESS',
    type: 'BUSINESS_OBJECT_DIRECTORY_TOPIC',
    status: 'ACTIVE',
    version: 0,
    orgId: '',
    attributes: { synthetic: true, directoryTopic: true, directoryObjectCount: topic.objectsByName.length },
  }
}

const boDirRows = computed<DirRow[]>(() => {
  const rows: DirRow[] = []
  for (const topic of topics.value) {
    const start = rows.length
    rows.push({ a: boDirectoryTopicAsset(topic), depth: 0, count: topic.objectsByName.length, end: 0 })
    for (const object of topic.objectsByName) rows.push({ a: object, depth: 1, count: 0, end: 0 })
    rows[start].end = rows.length
  }
  return rows
})

function boDirMeta(asset: Asset): DirMeta {
  if (asset.attributes?.directoryTopic) {
    const topic = topics.value.find((item) => item.name === asset.name)
    return {
      tag: '主题',
      extra: topic ? `${topic.objectsByName.length} 个对象 · ${entitiesReady.value ? `${topic.entityCount} 个实体` : '实体加载中'}` : '',
    }
  }
  return {
    code: asset.code,
    extra: entitiesReady.value ? `${entityCountOf(atlas.value, asset.id)} 个关联实体` : '实体加载中',
  }
}

function boDirSearchText(asset: Asset): string {
  if (asset.attributes?.directoryTopic) return asset.name
  const attrs = asset.attributes || {}
  return [asset.name, asset.code, attrs.purpose, attrs.definition, attrs.scope, attrs.subject, attrs.sourceAction]
    .filter(Boolean).join(' ')
}

function boDirExpandOnly(asset: Asset): boolean {
  return Boolean(asset.attributes?.directoryTopic)
}

const boDirectorySelectedId = computed(() =>
  !selectedId.value && activeTopic.value ? `bo-dir:topic:${activeTopic.value}` : selectedId.value)

function selectBoDirectoryNode(asset: Asset) {
  if (asset.attributes?.directoryTopic) return
  const object = objects.value.find((item) => String(item.id) === String(asset.id))
  if (object) openObject(object)
}

const activeTopicData = computed(() => topicByName.value.get(activeTopic.value) || null)
const selectedObject = computed(() => objects.value.find((object) => String(object.id) === selectedId.value) || null)
const erLinkBusy = ref(false)
const erLinkError = ref('')
type BoDetailTab = 'info' | 'er'
const boDetailTab = ref<BoDetailTab>('info')
const erBoxLoading = ref(false)
const erBoxError = ref('')
const erBoxMarkup = ref('')
const erBoxOccurrences = shallowRef<ErObjectOccurrence[]>([])
const erBoxOccurrenceKey = ref('')
const erBoxLoadedFor = ref('')
let erBoxAbort: AbortController | null = null
let erBoxLoadSequence = 0
let erBoxRenderSequence = 0
const erBoxSvgCache = new Map<string, string>()
function erBoxOccurrenceKeyOf(occurrence: ErObjectOccurrence): string {
  return [occurrence.diagramId, occurrence.pageNo, occurrence.nodeId].join('|')
}
function sortErBoxOccurrences(occurrences: ErObjectOccurrence[]): ErObjectOccurrence[] {
  return [...occurrences].sort((a, b) => {
    const aReference = a.nodeId.startsWith('bo_@') ? 1 : 0
    const bReference = b.nodeId.startsWith('bo_@') ? 1 : 0
    return aReference - bReference
      || a.topic.localeCompare(b.topic, 'zh-CN')
      || a.pageNo - b.pageNo
  })
}
const erBoxOccurrenceOptions = computed(() => erBoxOccurrences.value.map((occurrence) => ({
  value: erBoxOccurrenceKeyOf(occurrence),
  label: `${occurrence.topic} ER 图${occurrence.nodeId.startsWith('bo_@') ? '（跨领域引用）' : ''}`,
})))
const allObjectsSorted = computed(() => [...objects.value]
  .sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id)
    || String(a.name).localeCompare(String(b.name), 'zh-CN')))
const boTopicFilterOptions = computed(() => topics.value.map((topic) => topic.name).sort((a, b) => a.localeCompare(b, 'zh-CN')))
const boActionOptions = computed(() => [...new Set(objects.value.map((object) => objectAction(object)).filter(Boolean))]
  .sort((a, b) => a.localeCompare(b, 'zh-CN')))
const boTopicFilterSelectOptions = computed(() => [
  { value: '', label: '全部主题' },
  ...boTopicFilterOptions.value.map((name) => ({ value: name, label: name })),
])
const boActionFilterSelectOptions = computed(() => [
  { value: '', label: '全部操作标记' },
  ...boActionOptions.value.map((name) => ({ value: name, label: name })),
])
const boSearchFields: SearchField[] = [
  ...PDS_SEARCH_FIELDS,
  { key: 'subject', label: '主题' },
  { key: 'action', label: '操作标记' },
]
function objectSearchValues(object: Asset) {
  return {
    ...object.attributes, code: object.code, name: object.name, levelLabel: '对象',
    subject: objectSubject(object), action: objectAction(object),
  }
}
const filteredAllObjects = computed(() => allObjectsSorted.value.filter((object) =>
  (!boTopicFilter.value || objectSubject(object) === boTopicFilter.value)
  && (!boActionFilter.value || objectAction(object) === boActionFilter.value)
  && matchesModelSearch(objectSearchValues(object), listQuery.value, searchConditions.value)))
const pagedAllObjects = computed(() => {
  const start = (topicPage.value - 1) * topicPageSize.value
  return filteredAllObjects.value.slice(start, start + topicPageSize.value)
})
function businessObjectListRow(object: Asset): PdsListRow {
  return {
    id: String(object.id), code: object.code, name: object.name, level: '对象',
    purpose: attr(object, 'purpose'), definition: attr(object, 'definition'), scope: attr(object, 'scope'),
  }
}
const allObjectListRows = computed<PdsListRow[]>(() => pagedAllObjects.value.map(businessObjectListRow))
const allObjectMeasureRows = computed<PdsListRow[]>(() => filteredAllObjects.value.map(businessObjectListRow))
const selectedTopicName = computed(() => (selectedObject.value ? objectSubject(selectedObject.value) : ''))
const selectedEntities = computed(() => {
  const object = selectedObject.value
  if (!object) return []
  return atlas.value.entitiesByObject.get(String(object.id)) || []
})
const selectedEntitiesByName = computed(() =>
  [...selectedEntities.value].sort((a, b) => String(a.name || '').localeCompare(String(b.name || ''), 'zh-CN')),
)
const pagedSelectedEntities = computed(() => {
  const start = (entityPage.value - 1) * entityPageSize.value
  return selectedEntitiesByName.value.slice(start, start + entityPageSize.value)
})
const filteredTopicObjects = computed(() => (activeTopicData.value?.objectsByName || [])
  .filter((object) => (!boActionFilter.value || objectAction(object) === boActionFilter.value)
    && matchesModelSearch(objectSearchValues(object), listQuery.value, searchConditions.value)))
const pagedTopicObjects = computed(() => {
  const list = filteredTopicObjects.value
  const start = (topicPage.value - 1) * topicPageSize.value
  return list.slice(start, start + topicPageSize.value)
})
const topicObjectListRows = computed<PdsListRow[]>(() => pagedTopicObjects.value.map(businessObjectListRow))
const topicObjectMeasureRows = computed<PdsListRow[]>(() => filteredTopicObjects.value.map(businessObjectListRow))
function selectObjectRow(row: PdsListRow) {
  previewRow.value = row
}
function goObjectPreview() {
  const row = previewRow.value
  if (!row) return
  previewRow.value = null
  const object = objects.value.find((item) => String(item.id) === row.id)
  if (object) openObject(object)
}
const topicPreviewData = computed(() => topicByName.value.get(topicPreviewName.value) || null)
const topicPreviewTopObjects = computed(() => {
  const topic = topicPreviewData.value
  if (!topic) return []
  return [...topic.objects]
    .sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id) || String(a.name).localeCompare(String(b.name), 'zh-CN'))
    .slice(0, 6)
})
const topicPreviewShare = computed(() => {
  const topic = topicPreviewData.value
  if (!topic || !objects.value.length) return '0'
  return ((topic.objects.length / objects.value.length) * 100).toFixed(0)
})
const mainStateKey = computed(() => {
  if (selectedObject.value) return `detail:${selectedObject.value.id}`
  if (activeTopicData.value) return `topic:${activeTopicData.value.name}`
  return 'overview'
})

const linkedEntityCount = computed(() => atlas.value.linkedEntityCount || atlas.value.entityCount)
const averageEntities = computed(() => (objects.value.length ? (linkedEntityCount.value / objects.value.length).toFixed(1) : '0'))
const objectMetrics = computed(() => [
  { value: objects.value.length || (loadingObjects.value ? '…' : 0), label: '业务对象' },
  { value: entitiesReady.value ? linkedEntityCount.value : '…', label: '关联实体' },
  { value: objects.value.length ? topics.value.length : '…', label: '主题分类' },
  { value: entitiesReady.value ? averageEntities.value : '…', label: '平均实体覆盖' },
])
const topObjects = computed(() =>
  [...objects.value].sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id) || String(a.name).localeCompare(String(b.name), 'zh-CN')).slice(0, 10),
)
const maxEntityCount = computed(() => Math.max(1, topObjects.value[0] ? entityCountOf(atlas.value, topObjects.value[0].id) : 1))

const normalizedQuery = computed(() => query.value.trim().toLowerCase())
const searchResults = computed(() => {
  const q = normalizedQuery.value
  if (!q) return []
  return [...objects.value]
    .filter((object) => {
      const attrs = object.attributes || {}
      return [object.name, object.code, attrs.purpose, attrs.definition, attrs.scope, attrs.subject, attrs.sourceAction]
        .some((value) => String(value ?? '').toLowerCase().includes(q))
    })
    .sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id) || String(a.name).localeCompare(String(b.name), 'zh-CN'))
})
const searchResultsShown = computed(() => searchResults.value.slice(0, 40))

const topicBento = computed(() => {
  // 区块位置和宽度固定，切换口径时只改变区块内的文字，避免整张版图忽闪。
  const list = [...topics.value].sort((a, b) => b.objects.length - a.objects.length || a.name.localeCompare(b.name, 'zh-CN'))
  const spans = list.length === 9 ? [9, 8, 7, 4, 4, 4, 4, 4, 4] : list.map(() => 4)
  return list.map((topic, index) => ({
    topic,
    span: spans[index] || 4,
    tier: index < 3 ? 'is-primary' : 'is-secondary',
  }))
})

const activeActions = computed(() => atlas.value.actionTotals)
const selectedOwner = computed(() => attr(selectedObject.value, 'objectOwner') || '—')
const selectedArchitect = computed(() => attr(selectedObject.value, 'architect') || '—')
const selectedPurpose = computed(() => attr(selectedObject.value, 'purpose') || '源清单未填写目的')
const selectedDefinition = computed(() => attr(selectedObject.value, 'definition') || '源清单未填写定义')
const selectedScope = computed(() => attr(selectedObject.value, 'scope') || '源清单未填写范围')

function attr(object: Asset | null | undefined, key: string): string {
  const value = object?.attributes?.[key]
  return value == null ? '' : String(value).trim()
}

function toneOf(topic: string): TopicTone {
  return TOPIC_TONES[topic] || FALLBACK_TONE
}

function topicStyle(topic: string): Record<string, string> {
  const tone = toneOf(topic)
  return { '--bo-tone': tone.main, '--bo-tone-deep': tone.deep, '--bo-tone-bg': tone.bg, '--bo-tone-line': tone.line }
}

function bentoStyle(item: { topic: BusinessObjectTopic; span: number }): Record<string, string> {
  return {
    gridColumn: `span ${item.span}`,
    '--bo-tone': toneOf(item.topic.name).main,
    '--bo-tone-deep': toneOf(item.topic.name).deep,
  }
}

function bentoPrimaryCount(topic: BusinessObjectTopic): number {
  return treemapMetric.value === 'objects' ? topic.objects.length : topic.entityCount
}

function bentoPrimaryUnit(): string {
  return treemapMetric.value === 'objects' ? '个业务对象' : '个关联实体'
}

function bentoSecondary(topic: BusinessObjectTopic): string {
  return treemapMetric.value === 'objects' ? `关联 ${topic.entityCount} 个实体` : `包含 ${topic.objects.length} 个对象`
}

function bentoTitle(topic: BusinessObjectTopic): string {
  const examples = [...topic.objects]
    .sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id) || String(a.name).localeCompare(String(b.name), 'zh-CN'))
    .slice(0, 4)
    .map((object) => object.name)
  return `${topic.name}：${topic.objects.length} 个业务对象，${topic.entityCount} 个关联实体。代表对象：${examples.join('、')}`
}

function actionClass(action: string): string {
  if (action === '增加') return 'is-add'
  if (action === '修改') return 'is-change'
  if (action === '确认') return 'is-confirm'
  return 'is-plain'
}

function actionPercent(count: number): string {
  return objects.value.length ? `${((count / objects.value.length) * 100).toFixed(0)}%` : '0%'
}

function barWidth(object: Asset): string {
  const count = entityCountOf(atlas.value, object.id)
  return `${Math.max(5, Math.round((count / maxEntityCount.value) * 100))}%`
}

function topicAverage(topic: BusinessObjectTopic): string {
  return topic.objects.length ? (topic.entityCount / topic.objects.length).toFixed(1) : '0'
}

function openAll() {
  activeTopic.value = ''
  selectedId.value = ''
  replaceAssetQuery()
  query.value = ''
  listQuery.value = ''
  searchConditions.value = []
  boTopicFilter.value = ''
  boActionFilter.value = ''
  topicPage.value = 1
  topicPreviewOpen.value = false
  void nextTick(() => boTree.value?.clearSearch())
}

function openTopic(name: string) {
  activeTopic.value = name
  selectedId.value = ''
  replaceAssetQuery()
  query.value = ''
  listQuery.value = ''
  searchConditions.value = []
  boActionFilter.value = ''
  topicPage.value = 1
  topicPreviewOpen.value = false
  expandTopic(name)
  void nextTick(() => boTree.value?.clearSearch())
}

function isTopicExpanded(name: string): boolean {
  return expandedTopics.value.includes(name)
}

function expandTopic(name: string) {
  if (!expandedTopics.value.includes(name)) expandedTopics.value = [...expandedTopics.value, name]
}

function collapseTopic(name: string) {
  expandedTopics.value = expandedTopics.value.filter((item) => item !== name)
}

function expandAllTopics() {
  expandedTopics.value = topics.value.map((topic) => topic.name)
}

function collapseAllTopics() {
  expandedTopics.value = []
}
const hasExpandableTopics = computed(() => topics.value.some((topic) => topic.objects.length > 0))
const hasCollapsedTopics = computed(() => topics.value.some((topic) =>
  topic.objects.length > 0 && !expandedTopics.value.includes(topic.name)))
const allTopicsToggleLabel = computed(() => (hasCollapsedTopics.value ? '全部展开' : '全部折叠'))
function toggleAllTopics() {
  if (hasCollapsedTopics.value) expandAllTopics()
  else collapseAllTopics()
}

function onDirectoryTopicClick(name: string) {
  if (isTopicExpanded(name)) collapseTopic(name)
  else expandTopic(name)
}

function openTopicPreview(name: string) {
  topicPreviewName.value = name
  topicPreviewOpen.value = true
}

function requestTopic(name: string) {
  if (activeTopic.value === name) {
    openTopic(name)
    return
  }
  openTopicPreview(name)
}

function closeTopicPreview() {
  topicPreviewOpen.value = false
}

function goFromTopicPreview() {
  const name = topicPreviewName.value
  if (!topicPreviewData.value) return
  openTopic(name)
}

function openObject(object: Asset) {
  selectedId.value = String(object.id)
  replaceAssetQuery(String(object.id))
  void nextTick(() => boTree.value?.reveal(object))
}

function replaceAssetQuery(assetId?: string) {
  const next: Record<string, any> = { ...route.query }
  if (assetId) next.asset = assetId
  else delete next.asset
  if (next.from === 'er') delete next.from
  delete next.erDomain
  delete next.erDiagram
  delete next.erPage
  void router.replace({ query: next })
}

function syncSelectionFromRoute() {
  const assetId = typeof route.query.asset === 'string' ? route.query.asset : ''
  if (!assetId) return
  const object = objects.value.find((item) => String(item.id) === assetId)
  if (!object) return
  const topic = objectSubject(object)
  activeTopic.value = topic
  expandTopic(topic)
  selectedId.value = assetId
  void nextTick(() => boTree.value?.reveal(object))
}

async function goToBusinessObjectEr() {
  if (!selectedObject.value || erLinkBusy.value) return
  const object = selectedObject.value
  erLinkError.value = ''
  const contextDomain = typeof route.query.erDomain === 'string' ? route.query.erDomain : ''
  const contextDiagram = typeof route.query.erDiagram === 'string' ? route.query.erDiagram : ''
  if (route.query.from === 'er' && contextDomain && contextDiagram) {
    const pageNo = Number(route.query.erPage || 0)
    void router.push(domainErTarget(contextDomain, {
      diagramId: contextDiagram,
      objectId: String(object.id),
      pageNo: Number.isFinite(pageNo) && pageNo > 0 ? pageNo : undefined,
    }))
    return
  }
  const current = erBoxOccurrences.value.find((item) => erBoxOccurrenceKeyOf(item) === erBoxOccurrenceKey.value)
  if (current) {
    await router.push(domainErTarget(current.domain, {
      diagramId: current.diagramId,
      objectId: String(object.id),
      pageNo: current.pageNo,
    }))
    return
  }
  erLinkBusy.value = true
  try {
    const hits = await findBusinessObjectErOccurrences(object, props.baseline)
    if (!hits.length) {
      erLinkError.value = '当前业务对象未出现在已提供的 ER 图中。'
      return
    }
    const target = orderedErBoxOccurrences(hits)[0]
    await router.push(domainErTarget(target.domain, {
      diagramId: target.diagramId,
      objectId: String(object.id),
      pageNo: target.pageNo,
    }))
  } catch (failure) {
    erLinkError.value = 'ER 图定位失败：' + errorText(failure)
  } finally {
    erLinkBusy.value = false
  }
}

function resetErBox() {
  erBoxAbort?.abort()
  erBoxAbort = null
  erBoxLoadSequence += 1
  erBoxRenderSequence += 1
  erBoxLoading.value = false
  erBoxError.value = ''
  erBoxMarkup.value = ''
  erBoxOccurrences.value = []
  erBoxOccurrenceKey.value = ''
  erBoxLoadedFor.value = ''
}

function orderedErBoxOccurrences(occurrences: ErObjectOccurrence[]): ErObjectOccurrence[] {
  const sorted = sortErBoxOccurrences(occurrences)
  const contextDiagram = typeof route.query.erDiagram === 'string' ? route.query.erDiagram : ''
  if (route.query.from === 'er' && contextDiagram) {
    const contextPage = Number(route.query.erPage || 0)
    const exact = sorted.findIndex((item) => item.diagramId === contextDiagram
      && (!contextPage || item.pageNo === contextPage))
    const index = exact >= 0 ? exact : sorted.findIndex((item) => item.diagramId === contextDiagram)
    if (index > 0) sorted.unshift(...sorted.splice(index, 1))
  }
  return sorted
}

function setBoDetailTab(tab: BoDetailTab) {
  if (boDetailTab.value === tab) return
  boDetailTab.value = tab
  if (tab === 'er') void loadErBox()
}

async function fetchErBoxSvg(topic: string): Promise<string> {
  const cached = erBoxSvgCache.get(topic)
  if (cached) return cached
  const response = await fetch(`${import.meta.env.BASE_URL}er-drawio/${encodeURIComponent(topic)}.svg`)
  if (!response.ok) throw new Error(`未找到「${topic}」的领域 ER 图资源（${response.status}）`)
  const text = await response.text()
  erBoxSvgCache.set(topic, text)
  return text
}

function extractErBoxMarkup(svgText: string, nodeId: string): string | null {
  const cleaned = svgText
    .replace(/^\s*<\?xml[^>]*\?>\s*/i, '')
    .replace(/^\s*<!DOCTYPE[^>]*>\s*/i, '')
  const document = new DOMParser().parseFromString(cleaned, 'image/svg+xml')
  if (document.getElementsByTagName('parsererror').length) return null
  const root = document.documentElement
  const viewBox = (root.getAttribute('viewBox') || '').trim().split(/[\s,]+/).map(Number)
  let viewX = 0
  let viewY = 0
  if (viewBox.length === 4 && viewBox.every((value) => Number.isFinite(value)) && viewBox[2] > 0 && viewBox[3] > 0) {
    viewX = viewBox[0]
    viewY = viewBox[1]
  }
  const group = Array.from(root.getElementsByTagName('g'))
    .find((element) => element.getAttribute('data-cell-id') === nodeId)
  if (!group) return null
  const rect = group.getElementsByTagName('rect')[0]
  const width = Number(rect?.getAttribute('width') || 0)
  const height = Number(rect?.getAttribute('height') || 0)
  if (!(width > 0) || !(height > 0)) return null
  const x = Number(rect?.getAttribute('x') || 0)
  const y = Number(rect?.getAttribute('y') || 0)
  const padding = 10
  const crop = `${x - padding} ${y - padding} ${width + padding * 2} ${height + padding * 2}`
  const start = cleaned.search(/<svg\b/i)
  const end = start >= 0 ? cleaned.indexOf('>', start) + 1 : -1
  if (start < 0 || end <= start) return null
  let rootTag = cleaned.slice(start, end).replace(/\s(?:x|y|overflow)="[^"]*"/g, '')
  if (rootTag.endsWith('/>')) rootTag = `${rootTag.slice(0, -2)}>`
  rootTag = rootTag.replace(/>$/, ` x="${viewX}" y="${viewY}" overflow="hidden">`)
  const innerSvg = `${cleaned.slice(0, start)}${rootTag}${cleaned.slice(end)}`
  return [
    `<svg class="bo-er-crop-svg" xmlns="http://www.w3.org/2000/svg" viewBox="${crop}" preserveAspectRatio="xMidYMid meet" aria-hidden="true" focusable="false">`,
    innerSvg,
    '</svg>',
  ].join('')
}

async function renderErBoxOccurrence(occurrence: ErObjectOccurrence, loadToken = erBoxLoadSequence) {
  const token = ++erBoxRenderSequence
  erBoxOccurrenceKey.value = erBoxOccurrenceKeyOf(occurrence)
  erBoxError.value = ''
  erBoxMarkup.value = ''
  erBoxLoading.value = true
  try {
    const svgText = await fetchErBoxSvg(occurrence.topic)
    if (token !== erBoxRenderSequence || loadToken !== erBoxLoadSequence) return
    const markup = extractErBoxMarkup(svgText, occurrence.nodeId)
    if (!markup) {
      erBoxError.value = `领域 ER 图「${occurrence.topic}」中未找到该业务对象的方框。`
      return
    }
    erBoxMarkup.value = markup
    const object = selectedObject.value
    if (object) erBoxLoadedFor.value = String(object.id)
  } catch (failure) {
    if (token !== erBoxRenderSequence || loadToken !== erBoxLoadSequence) return
    erBoxError.value = errorText(failure)
  } finally {
    if (token === erBoxRenderSequence) erBoxLoading.value = false
  }
}

async function loadErBox(force = false) {
  const object = selectedObject.value
  if (!object) return
  if (!force && erBoxLoadedFor.value === String(object.id)) return
  resetErBox()
  const token = erBoxLoadSequence
  const controller = new AbortController()
  erBoxAbort = controller
  erBoxLoading.value = true
  try {
    const occurrences = await findBusinessObjectErOccurrences(object, props.baseline, controller.signal)
    if (token !== erBoxLoadSequence) return
    const sorted = orderedErBoxOccurrences(occurrences)
    erBoxOccurrences.value = sorted
    if (!sorted.length) {
      erBoxLoadedFor.value = String(object.id)
      erBoxLoading.value = false
      return
    }
    await renderErBoxOccurrence(sorted[0], token)
  } catch (failure) {
    if (token !== erBoxLoadSequence || controller.signal.aborted) return
    erBoxError.value = errorText(failure)
    erBoxLoading.value = false
  }
}

function selectErBoxOccurrence(value: string | number | boolean) {
  const occurrence = erBoxOccurrences.value.find((item) => erBoxOccurrenceKeyOf(item) === String(value))
  if (occurrence) void renderErBoxOccurrence(occurrence)
}

async function runTools(action: (tools: InstanceType<typeof BusinessMap>) => void) {
  currentBaselineSnapshot = null
  topicPreviewOpen.value = false
  for (let attempt = 0; attempt < 20 && !toolsRef.value; attempt += 1) {
    await nextTick()
    if (!toolsRef.value) await new Promise((resolve) => window.setTimeout(resolve, 25))
  }
  if (toolsRef.value) action(toolsRef.value)
}

function createBusinessObject() {
  if (!canEdit.value) return
  manualAsset.value = undefined
  manualOpen.value = true
}

function createBusinessObjectFromTemplate() {
  if (!canEdit.value) return
  void runTools((tools) => tools.openTemplates())
}

const createOptions = computed<ModelAddOption[]>(() => [
  { key: 'blank', title: '新增业务对象', description: '新建业务对象备用记录，再绑定承载实体与核心实体', icon: Plus },
  {
    key: 'template',
    title: '从模板新建',
    description: loadingObjects.value ? '正在读取业务对象数据，请稍候' : objects.value.length ? '选择已发布模板快速创建' : '暂无可用于模板新建的业务对象',
    icon: ListTree,
    disabled: loadingObjects.value || !objects.value.length,
  },
])

async function chooseCreate(key: string) {
  addOpen.value = false
  await nextTick()
  if (key === 'template') createBusinessObjectFromTemplate()
  else createBusinessObject()
}

function editBusinessObject(object: Asset) {
  if (!canEdit.value) return
  manualAsset.value = object
  manualOpen.value = true
}

function retireBusinessObject(object: Asset) {
  if (!canEdit.value) return
  void runTools((tools) => tools.retireBusinessObject(object))
}

function exportAtlasObjects() {
  saveJson('业务对象清单', objects.value)
}

function openSearchObject(object: Asset) {
  activeTopic.value = objectSubject(object)
  expandTopic(objectSubject(object))
  selectedId.value = String(object.id)
  replaceAssetQuery(String(object.id))
  query.value = ''
  topicPage.value = 1
  topicPreviewOpen.value = false
}

function backFromDetail() {
  selectedId.value = ''
  replaceAssetQuery()
}

function clearQuery() {
  query.value = ''
}

async function fetchObjectPages(signal: AbortSignal): Promise<Asset[]> {
  const firstTwo = await Promise.all([1, 2].map((page) => api<AssetPage>(
    `/modeling/assets?domain=BUSINESS&types=BUSINESS_OBJECT&page=${page}&pageSize=200`,
    { signal, timeout: 60000 },
  )))
  const total = firstTwo[0]?.total || 0
  const items = firstTwo.flatMap((page) => page.items || [])
  const pageCount = Math.max(1, Math.ceil(total / 200))
  if (pageCount > 2) {
    const rest = await Promise.all(Array.from({ length: pageCount - 2 }, (_, index) => api<AssetPage>(
      `/modeling/assets?domain=BUSINESS&types=BUSINESS_OBJECT&page=${index + 3}&pageSize=200`,
      { signal, timeout: 60000 },
    )))
    for (const page of rest) items.push(...(page.items || []))
  }
  return items.filter((item) => item.type === 'BUSINESS_OBJECT').slice(0, total || items.length)
}

async function loadAtlas(force = false) {
  const sequence = ++loadSequence
  loadAbort?.abort()
  const controller = new AbortController()
  loadAbort = controller
  const signal = controller.signal

  loadError.value = ''
  entityError.value = ''
  loadingObjects.value = true
  loadingEntities.value = true
  entitiesReady.value = false

  if (props.baseline) {
    rawObjects.value = []
    rawEntities.value = []
    rawEdges.value = []
    try {
      const graph = await loadGraph(`businessView=object&baselineId=${encodeURIComponent(props.baseline)}`, { signal, refresh: true })
      if (sequence !== loadSequence) return
      rawObjects.value = graph.nodes.filter((node) => node.type === 'BUSINESS_OBJECT')
      rawEntities.value = graph.nodes.filter((node) => node.type === 'ENTITY')
      rawEdges.value = graph.edges || []
      entitiesReady.value = true
      loadingObjects.value = false
      loadingEntities.value = false
    } catch (error) {
      if (sequence !== loadSequence) return
      loadError.value = errorText(error)
      loadingObjects.value = false
      loadingEntities.value = false
    }
    return
  }

  if (!force && currentBaselineSnapshot && Date.now() - currentBaselineSnapshot.savedAt < SNAPSHOT_TTL) {
    rawObjects.value = currentBaselineSnapshot.objects
    rawEntities.value = currentBaselineSnapshot.entities
    rawEdges.value = currentBaselineSnapshot.edges
    loadingObjects.value = false
    loadingEntities.value = false
    entitiesReady.value = true
    loadAbort = undefined
    return
  }

  // 重要：先只加载业务对象清单（约 260KB）立即完成首屏；随后只请求轻量的
  // “对象 → 承载实体”归属索引（约 1949 条四字段记录），不再下载完整图谱。
  rawObjects.value = []
  rawEntities.value = []
  rawEdges.value = []
  let objectsForLoad: Asset[] = []
  try {
    const objectsTask = fetchObjectPages(signal)
      .then((list) => ({ ok: true as const, list }))
      .catch((error: unknown) => ({ ok: false as const, error }))

    const first = await objectsTask
    if (sequence !== loadSequence) return
    if (!first.ok) {
      loadError.value = errorText(first.error)
      loadingObjects.value = false
      loadingEntities.value = false
      return
    }
    objectsForLoad = first.list
    rawObjects.value = objectsForLoad
    loadingObjects.value = false

    // 对象清单渲染后才开始第二阶段：轻量实体归属索引在后台补齐，页面保持可交互。
    const linksTask = fetchObjectEntityLinks(signal)
      .then((links) => ({ ok: true as const, links }))
      .catch((error: unknown) => ({ ok: false as const, error }))
    const second = await linksTask
    if (sequence !== loadSequence) return
    if (!second.ok) {
      // 兼容尚未升级后端的短暂窗口：旧接口不支持轻量索引时回退到完整图谱。
      if (second.error instanceof ApiError && second.error.status === 404) {
        const graph = await loadGraph('businessView=object', { signal, refresh: force })
        if (sequence !== loadSequence) return
        const entities = graph.nodes.filter((node) => node.type === 'ENTITY')
        rawEntities.value = entities
        rawEdges.value = graph.edges || []
        entitiesReady.value = true
        loadingEntities.value = false
        currentBaselineSnapshot = { objects: objectsForLoad, entities, edges: graph.edges || [], savedAt: Date.now() }
        return
      }
      entityError.value = errorText(second.error)
      loadingEntities.value = false
      return
    }
    const links: ObjectEntityLink[] = second.links
    const workspaceLinks: ObjectEntityLink[] = []
    try {
      const workspace = await entityWorkspace()
      if (sequence !== loadSequence) return
      const objectByName = new Map(objectsForLoad.map((object) => [String(object.name || '').trim(), object]))
      for (const entity of workspace.entities || []) {
        const objectName = String(entity.object || '').trim()
        if (!objectName) continue
        const target = objectByName.get(objectName)
        if (!target) continue
        workspaceLinks.push({ objectId: String(target.id), entityId: String(entity.id), entityCode: entity.code, entityName: entity.name })
      }
    } catch {
      /* 轻量实体工作区不可用时仍使用关系归属索引 */
    }
    if (sequence !== loadSequence) return
    const linkMap = new Map<string, ObjectEntityLink>()
    for (const link of [...links, ...workspaceLinks]) {
      const key = `${String(link.entityId)}|${String(link.objectId)}`
      if (!linkMap.has(key)) linkMap.set(key, link)
    }
    const mergedLinks = [...linkMap.values()]
    const objectNameById = new Map(objectsForLoad.map((object) => [String(object.id), String(object.name || '')]))
    const entityById = new Map<string, Asset>()
    const edges: Edge[] = mergedLinks.map((link, index) => {
      const entityId = String(link.entityId)
      const objectId = String(link.objectId)
      if (!entityById.has(entityId)) {
        entityById.set(entityId, {
          id: entityId,
          code: String(link.entityCode || ''),
          name: String(link.entityName || ''),
          domain: 'BUSINESS',
          type: 'ENTITY',
          status: 'ACTIVE',
          version: 1,
          orgId: objectsForLoad[0]?.orgId || '',
          attributes: { businessObject: objectNameById.get(objectId) || '' },
        })
      }
      return { id: `bo-entity-link-${index}`, sourceId: entityId, targetId: objectId, type: 'BELONGS_TO_OBJECT' }
    })
    const entities = [...entityById.values()]
    rawEntities.value = entities
    rawEdges.value = edges
    entitiesReady.value = true
    loadingEntities.value = false
    currentBaselineSnapshot = { objects: objectsForLoad, entities, edges, savedAt: Date.now() }
  } catch (error) {
    if (sequence !== loadSequence) return
    if (!rawObjects.value.length) loadError.value = errorText(error)
    else entityError.value = errorText(error)
    loadingObjects.value = false
    loadingEntities.value = false
  }
}

function retryLoad() {
  void loadAtlas(true)
}

watch(selectedId, () => {
  entityPage.value = 1
  erLinkError.value = ''
  boDetailTab.value = 'info'
  resetErBox()
})
watch(activeTopic, () => { topicPage.value = 1 })
watch([boTopicFilter, boActionFilter, listQuery, searchConditions], () => { topicPage.value = 1 })

onMounted(() => { void loadAtlas() })
onBeforeUnmount(() => {
  loadSequence += 1
  loadAbort?.abort()
  erBoxAbort?.abort()
  erBoxLoadSequence += 1
  erBoxRenderSequence += 1
})
watch(boTree, async (tree) => {
  if (!tree) return
  await nextTick()
  tree.collapseAll()
})
watch(() => props.baseline, () => {
  boDetailTab.value = 'info'
  resetErBox()
  void loadAtlas(true)
})
watch(() => props.refreshKey, () => { void loadAtlas(true) })
watch(
  objects,
  () => {
    if (loadingObjects.value && !objects.value.length) return
    const ids = new Set(atlas.value.objects.map((object) => String(object.id)))
    if (selectedId.value && !ids.has(selectedId.value)) selectedId.value = ''
    const routeAssetId = typeof route.query.asset === 'string' ? route.query.asset : ''
    if (routeAssetId && selectedId.value !== routeAssetId && ids.has(routeAssetId)) syncSelectionFromRoute()
    if (topicPreviewName.value && !atlas.value.topics.some((topic) => topic.name === topicPreviewName.value)) {
      topicPreviewOpen.value = false
      topicPreviewName.value = ''
    }
    const topicNames = new Set(atlas.value.topics.map((topic) => topic.name))
    if (expandedTopics.value.some((name) => !topicNames.has(name))) {
      expandedTopics.value = expandedTopics.value.filter((name) => topicNames.has(name))
    }
    if (activeTopic.value && !atlas.value.topics.some((topic) => topic.name === activeTopic.value)) activeTopic.value = ''
  },
)
watch(() => route.query.asset, (value) => {
  if (typeof value === 'string' && value) {
    if (selectedId.value !== value) syncSelectionFromRoute()
  } else if (!value && selectedId.value) {
    selectedId.value = ''
  }
})
</script>

<template>
  <div class="bo-model">
    <ModelBar :metrics="objectMetrics" :readonly="historical">
      <template #actions>
      <div class="bo-actions" role="group" aria-label="业务对象维护">
        <button
          type="button"
          class="button primary bo-action-create"
          :disabled="!canEdit"
          :title="canEdit ? '新增业务对象，保存备用后在业务对象中配置实体' : historical ? '历史基线只读' : '当前角色只读'"
          @click="addOpen = true"
        >
          <Plus :size="14" aria-hidden="true" />新增
        </button>
        <button v-if="canEdit" type="button" class="button" @click="standbyOpen = true">备用与待发布</button>
        <button v-if="canEdit" type="button" class="button" @click="importOpen = true"><Upload :size="14" aria-hidden="true" />导入清单</button>
        <button v-else type="button" class="button" disabled :title="historical ? '历史基线只读' : '当前角色只读'">
          <Upload :size="14" aria-hidden="true" />导入清单
        </button>
        <button type="button" class="button" @click="exportAtlasObjects">
          <Download :size="14" aria-hidden="true" />导出清单
        </button>
      </div>
      </template>
    </ModelBar>

    <div v-if="loadingObjects && !objects.length" class="bo-loading" role="status" aria-live="polite">
      <div class="bo-loading-title"><span class="bo-loading-spinner" aria-hidden="true"></span>正在读取业务对象清单…</div>
      <div class="bo-loading-cards" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
      <div class="bo-loading-map" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
    </div>
    <div v-else-if="loadError && !objects.length" class="bo-load-error inline-error" role="alert">
      业务对象加载失败：{{ loadError }}
      <button type="button" class="link" @click="retryLoad">重试</button>
    </div>
    <template v-else>
      <div class="bo-layout">
      <DirectoryTree
        ref="boTree"
        class="bo-tree-panel"
        title="业务对象目录"
        :rows="boDirRows"
        :total="objects.length"
        :selected-id="boDirectorySelectedId"
        :meta="boDirMeta"
        :search-text="boDirSearchText"
        :expand-only="boDirExpandOnly"
        :swap-key="baseline || 'current'"
        :context-menu="false"
        search-placeholder="搜索名称或编码"
        empty-text="当前暂无业务对象数据。"
        @select="selectBoDirectoryNode"
        @locate="selectBoDirectoryNode"
      />

      <main class="bo-main">
        <Transition name="bo-swap" mode="out-in">
          <div :key="mainStateKey" class="bo-main-state">
        <!-- 业务对象详情 -->
        <template v-if="selectedObject">
          <div class="bo-backrow">
            <button type="button" class="bo-back" @click="backFromDetail">
            <ArrowLeft :size="14" aria-hidden="true" />返回列表
            </button>
          </div>
          <article class="bo-detail panel" :style="topicStyle(selectedTopicName)">
            <header class="bo-detail-head">
              <div class="bo-detail-topline">
                <div class="bo-detail-tags">
                  <code>{{ selectedObject.code }}</code>
                </div>
                <div class="bo-detail-actions">
                  <button
                    type="button"
                    class="button bo-er-link-btn"
                    :disabled="erLinkBusy"
                    title="在对应领域的 ER 图中定位该业务对象"
                    @click="goToBusinessObjectEr"
                  >
                    <FileImage :size="14" aria-hidden="true" />{{ erLinkBusy ? '正在定位ER图…' : '跳转到ER图' }}
                  </button>
                  <button
                    type="button"
                    class="button bo-edit-btn"
                    :disabled="!canEdit"
                    :title="canEdit ? '编辑业务对象、绑定承载实体并配置核心实体' : historical ? '历史基线只读' : '当前角色只读'"
                    @click="editBusinessObject(selectedObject)"
                  >
                    <Pencil :size="14" aria-hidden="true" />编辑对象
                  </button>
                  <button
                    type="button"
                    class="button bo-retire-btn"
                    :disabled="!canEdit"
                    :title="canEdit ? '发起业务对象退役申请' : historical ? '历史基线只读' : '当前角色只读'"
                    @click="retireBusinessObject(selectedObject)"
                  >
                    <Trash2 :size="14" aria-hidden="true" />申请退役
                  </button>
                </div>
              </div>
              <h2>{{ selectedObject.name }}</h2>
              <div class="bo-purpose"><span>目的</span><p>{{ selectedPurpose }}</p></div>
            </header>
            <div class="bo-detail-tabs" role="tablist" aria-label="业务对象详情视图">
              <button
                type="button"
                id="bo-tab-info"
                role="tab"
                aria-controls="bo-panel-info"
                :aria-selected="boDetailTab === 'info'"
                :class="{ 'is-active': boDetailTab === 'info' }"
                @click="setBoDetailTab('info')"
              >基本信息</button>
              <button
                type="button"
                id="bo-tab-er"
                role="tab"
                aria-controls="bo-panel-er"
                :aria-selected="boDetailTab === 'er'"
                :class="{ 'is-active': boDetailTab === 'er' }"
                @click="setBoDetailTab('er')"
              ><FileImage :size="14" aria-hidden="true" />ER 图</button>
            </div>
            <p v-if="erLinkError" class="inline-error bo-er-link-error" role="alert">{{ erLinkError }}</p>

            <div v-if="boDetailTab === 'info'" id="bo-panel-info" class="bo-info-panel" role="tabpanel" aria-labelledby="bo-tab-info">
            <dl class="bo-detail-facts bo-source-facts">
              <div class="bo-fact-wide"><dt>定义</dt><dd>{{ selectedDefinition }}</dd></div>
              <div class="bo-fact-wide"><dt>范围</dt><dd>{{ selectedScope }}</dd></div>
              <div><dt>主题</dt><dd>{{ selectedTopicName || '—' }}</dd></div>
              <div><dt>业务对象负责人</dt><dd :class="{ 'is-empty': selectedOwner === '—' }">{{ selectedOwner }}</dd></div>
              <div><dt>专项架构师-业务架构方向</dt><dd :class="{ 'is-empty': selectedArchitect === '—' }">{{ selectedArchitect }}</dd></div>
              <div><dt>操作</dt><dd><span class="bo-action-badge" :class="actionClass(objectAction(selectedObject))">{{ objectAction(selectedObject) || '—' }}</span></dd></div>
              <div><dt>关联实体</dt><dd>{{ entitiesReady ? `${selectedEntities.length} 个` : '加载中…' }}</dd></div>
            </dl>

            <section class="bo-entity-section">
              <header class="bo-section-head">
                <div>
                  <h3>承载实体 <small>{{ entitiesReady ? `${selectedEntities.length} 个` : '加载中…' }}</small></h3>
                </div>
              </header>
              <div v-if="!entitiesReady && entityError" class="bo-entity-load-error inline-error" role="alert">
                实体关联加载失败：{{ entityError }}
                <button type="button" class="link" @click="retryLoad">重试</button>
              </div>
              <div v-else-if="!entitiesReady" class="bo-entity-loading" role="status" aria-live="polite">
                <span class="bo-loading-spinner" aria-hidden="true"></span>正在加载承载实体…
              </div>
              <template v-else-if="selectedEntities.length">
                <div class="bo-entity-grid">
                  <RouterLink
                    v-for="(entity, index) in pagedSelectedEntities"
                    :key="entity.id"
                    class="bo-entity-card"
                    :to="{ path: '/business', query: { tab: 'entity', view: 'ledger', asset: String(entity.id) } }"
                    :title="`查看实体：${entity.name}`"
                    :aria-label="`查看实体：${entity.name}`"
                  >
                    <span class="bo-entity-no">{{ String((entityPage - 1) * entityPageSize + index + 1).padStart(2, '0') }}</span>
                    <span class="bo-entity-info">
                      <span class="bo-entity-name" :title="entity.name">{{ entity.name }}</span>
                      <code class="bo-entity-code">{{ entity.code }}</code>
                    </span>
                  </RouterLink>
                </div>
                <div v-if="selectedEntities.length > entityPageSize" class="bo-pagination">
                  <Pagination
                    v-model:page="entityPage"
                    v-model:page-size="entityPageSize"
                    :total="selectedEntities.length"
                    :sizes="[12, 24, 48]"
                  />
                </div>
              </template>
              <p v-else class="bo-empty-note">暂无关联实体</p>
            </section>
            </div>
            <section v-else id="bo-panel-er" class="bo-er-panel" role="tabpanel" aria-labelledby="bo-tab-er">
              <div class="bo-er-panel-head">
                <div>
                  <h3>业务对象 ER 图</h3>
                  <p>直接提取自领域 ER 图中该业务对象的方框（含框内承载实体）。</p>
                </div>
                <div v-if="erBoxOccurrences.length" class="bo-er-source">
                  <span>来源领域 ER 图</span>
                  <ModelSelect
                    v-if="erBoxOccurrences.length > 1"
                    v-model="erBoxOccurrenceKey"
                    class="model-filter-select bo-er-source-select"
                    :options="erBoxOccurrenceOptions"
                    aria-label="选择业务对象所在的领域ER图"
                    @change="selectErBoxOccurrence"
                  />
                  <strong v-else>{{ erBoxOccurrences[0].topic }} ER 图{{ erBoxOccurrences[0].nodeId.startsWith('bo_@') ? '（跨领域引用）' : '' }}</strong>
                </div>
              </div>
              <div v-if="erBoxLoading" class="bo-er-loading" role="status" aria-live="polite">
                <span class="bo-loading-spinner" aria-hidden="true"></span>正在读取领域 ER 图…
              </div>
              <div v-else-if="erBoxError" class="bo-er-error inline-error" role="alert">
                {{ erBoxError }}
                <button type="button" class="link" @click="loadErBox(true)">重试</button>
              </div>
              <div v-else-if="erBoxMarkup" class="bo-er-box-stage" v-html="erBoxMarkup"></div>
              <div v-else class="bo-empty-note bo-er-empty">
                <span>{{ erBoxLoadedFor ? '当前业务对象未出现在已提供的领域 ER 图中。' : '正在查找领域 ER 图…' }}</span>
                <button type="button" class="link" @click="loadErBox(true)">重新查找</button>
              </div>
            </section>
          </article>
        </template>

        <!-- 主题下的对象清单 -->
        <template v-else-if="activeTopicData">
          <div class="bo-backrow">
            <button type="button" class="bo-back" @click="openAll"><ArrowLeft :size="14" aria-hidden="true" />返回全量列表</button>
          </div>
          <header class="bo-topic-hero" :style="topicStyle(activeTopicData.name)">
            <div class="bo-topic-hero-main">
              <h2>{{ activeTopicData.name }}</h2>
            </div>
            <div class="bo-topic-stats">
              <div><b>{{ activeTopicData.objects.length }}</b><span>业务对象</span></div>
              <div><b>{{ entitiesReady ? activeTopicData.entityCount : '…' }}</b><span>关联实体</span></div>
              <div><b>{{ entitiesReady ? topicAverage(activeTopicData) : '…' }}</b><span>平均每个对象</span></div>
            </div>
          </header>
          <section class="panel bo-pds-panel" aria-label="主题下的业务对象">
            <ModelSearchWindow v-model="listQuery" v-model:conditions="searchConditions" :fields="boSearchFields" placeholder="搜索名称、编号或主题" />
            <div class="filter bo-list-filters">
              <ModelSelect v-model="boActionFilter" class="model-filter-select" :options="boActionFilterSelectOptions" aria-label="按操作标记筛选" />
              <span class="list-count">{{ filteredTopicObjects.length }} 个业务对象</span>
            </div>
            <div class="simple-list-scroll">
            <ModelPdsList :rows="topicObjectListRows" :measure-rows="topicObjectMeasureRows" resize-key="business-object" empty-text="当前条件下没有业务对象。" @select="selectObjectRow" />
            </div>
            <div v-if="filteredTopicObjects.length > topicPageSize" class="bo-pagination">
              <Pagination
                v-model:page="topicPage"
                v-model:page-size="topicPageSize"
                :total="filteredTopicObjects.length"
                :sizes="[12, 24, 36, 48]"
              />
            </div>
          </section>
        </template>

        <!-- 业务对象全量列表 -->
        <template v-else>
          <section class="panel bo-pds-panel bo-all-list" aria-label="业务对象全量列表">
            <header class="bo-list-head">
              <div>
                <h2>业务对象清单</h2>
                <span>{{ filteredAllObjects.length }} 个业务对象</span>
              </div>
            </header>
            <ModelSearchWindow v-model="listQuery" v-model:conditions="searchConditions" :fields="boSearchFields" placeholder="搜索名称、编号或主题" />
            <div class="filter bo-list-filters">
              <ModelSelect v-model="boTopicFilter" class="model-filter-select" :options="boTopicFilterSelectOptions" aria-label="按主题筛选" />
              <ModelSelect v-model="boActionFilter" class="model-filter-select" :options="boActionFilterSelectOptions" aria-label="按操作标记筛选" />
            </div>
            <div class="simple-list-scroll">
            <ModelPdsList :rows="allObjectListRows" :measure-rows="allObjectMeasureRows" resize-key="business-object" empty-text="当前条件下没有业务对象。" @select="selectObjectRow" />
            </div>
            <div v-if="filteredAllObjects.length > topicPageSize" class="bo-pagination">
              <Pagination
                v-model:page="topicPage"
                v-model:page-size="topicPageSize"
                :total="filteredAllObjects.length"
                :sizes="[12, 24, 36, 48]"
              />
            </div>
          </section>
        </template>
          </div>
        </Transition>
      </main>
    </div>
      <BusinessMap
        v-if="objects.length"
        ref="toolsRef"
        :graph="ledgerGraph"
        :types="types"
        :editor="editor"
        :historical="historical"
        :relations="false"
        tools-only
      />
      <ModelRowPreview v-if="previewRow" :row="previewRow" @close="previewRow = null" @go="goObjectPreview" />
    </template>

    <ModelAddDrawer v-model="addOpen" :options="createOptions" @select="chooseCreate" />
    <ModelImportDrawer v-model="importOpen" model-label="业务对象" model-type="BUSINESS_OBJECT" />
    <ModelEditDrawer v-model="manualOpen" model="BUSINESS_OBJECT" :asset="manualAsset" :historical="historical" />
    <ModelStandbyDrawer v-model="standbyOpen" title="业务对象模型 · 备用与待发布" :types="['BUSINESS_OBJECT']" :editor="editor" />

    <el-drawer
      v-model="topicPreviewOpen"
      :with-header="false"
      :title="topicPreviewData ? `${topicPreviewData.name} · 主题概览` : '主题概览'"
      size="min(520px, 94vw)"
      class="bo-peek-drawer"
      modal-class="bo-peek-overlay"
      body-class="bo-peek-host"
    >
      <div v-if="topicPreviewData" class="bo-peek is-topic" :style="topicStyle(topicPreviewData.name)">
        <header class="bo-peek-head">
          <div class="bo-peek-head-top">
            <nav class="bo-peek-crumbs" aria-label="主题预览">
              <span class="bo-peek-cur">主题预览</span>
            </nav>
            <button type="button" class="bo-peek-close" aria-label="关闭主题概览" title="关闭" @click="closeTopicPreview">
              <X :size="16" aria-hidden="true" />
            </button>
          </div>
          <h3>{{ topicPreviewData.name }}</h3>
          <div class="bo-peek-meta">
            <span class="bo-peek-badge">占全部对象 {{ topicPreviewShare }}%</span>
          </div>
        </header>

        <div class="bo-peek-scroll">
          <div class="bo-topic-peek-stats">
            <div><b>{{ topicPreviewData.objects.length }}</b><span>业务对象</span></div>
            <div><b>{{ entitiesReady ? topicPreviewData.entityCount : '…' }}</b><span>关联实体</span></div>
            <div><b>{{ entitiesReady ? topicAverage(topicPreviewData) : '…' }}</b><span>平均每个对象</span></div>
          </div>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark" aria-hidden="true"></span>代表对象</h4>
            <div class="bo-peek-entities">
              <span v-for="object in topicPreviewTopObjects" :key="object.id">{{ object.name }}</span>
            </div>
          </section>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark is-warm" aria-hidden="true"></span>操作标记</h4>
            <div class="bo-topic-peek-actions">
              <span v-for="item in topicPreviewData.actionCounts" :key="item.name"><b>{{ item.count }}</b>{{ item.name }}</span>
            </div>
          </section>
        </div>

        <footer class="bo-peek-foot">
          <div class="bo-peek-actions">
            <button type="button" class="button bo-peek-cancel" @click="closeTopicPreview">取消</button>
            <button type="button" class="button primary bo-peek-go" @click="goFromTopicPreview">
              <ArrowRight :size="14" aria-hidden="true" />跳转到主题清单
            </button>
          </div>
        </footer>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.bo-model { display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr); min-width: 0; }
.bo-model button { transition: background-color 0.18s ease, color 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease, transform 0.16s ease, filter 0.18s ease, opacity 0.18s ease; }
.bo-model button:active:not(:disabled) { transform: scale(0.985); }
.bo-model button:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 2px; }
.bo-main { display: block; min-width: 0; }
.bo-main-state { display: grid; gap: 12px; align-content: start; min-width: 0; }
.bo-swap-enter-active, .bo-swap-leave-active { transition: opacity 0.18s ease, transform 0.18s ease; }
.bo-swap-enter-from { opacity: 0; transform: translateY(7px); }
.bo-swap-leave-to { opacity: 0; transform: translateY(-4px); }
.bo-page-enter-active, .bo-page-leave-active { transition: opacity 0.16s ease, transform 0.16s ease; }
.bo-page-enter-from { opacity: 0; transform: translateY(5px); }
.bo-page-leave-to { opacity: 0; transform: translateY(-3px); }
.bo-metric-text-enter-active, .bo-metric-text-leave-active { transition: opacity 0.16s ease, transform 0.16s ease; }
.bo-metric-text-enter-from { opacity: 0; transform: translateY(3px); }
.bo-metric-text-leave-to { opacity: 0; transform: translateY(-3px); }

.bo-loading { display: grid; gap: 14px; padding: 18px 20px 22px; border: 1px solid #e4eaf1; border-radius: 12px; background: #fff; }
.bo-loading-title { display: flex; align-items: center; gap: 8px; color: #3f5268; font-size: 13px; }
.bo-loading-spinner { display: inline-block; flex: none; width: 16px; height: 16px; border: 2px solid #d8e3ee; border-top-color: #4b7bb5; border-radius: 50%; animation: bo-spin 0.8s linear infinite; }
.bo-loading-cards { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.bo-loading-cards i { display: block; height: 72px; border-radius: 10px; background: linear-gradient(90deg, #eef2f7 25%, #f8fafc 37%, #eef2f7 63%); background-size: 400% 100%; animation: bo-shimmer 1.5s ease infinite; }
.bo-loading-map { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.bo-loading-map i { display: block; height: 180px; border-radius: 10px; background: linear-gradient(90deg, #eef2f7 25%, #f8fafc 37%, #eef2f7 63%); background-size: 400% 100%; animation: bo-shimmer 1.5s ease infinite; }
.bo-loading-map i:first-child { grid-column: span 2; }
.bo-loading-note { margin: 0; color: #929fb0; font-size: 11px; }
.bo-load-error { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.bo-modebar { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; min-height: 30px; }
.bo-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; margin-left: auto; }
.bo-actions .button { min-height: 31px; padding: 4px 10px; font-size: 12px; }
.bo-actions .button:disabled, .bo-detail-actions .button:disabled { opacity: 0.55; cursor: not-allowed; }
.bo-actions-note { margin-left: auto; color: #8e9bac; font-size: 10.5px; line-height: 1.6; }
.bo-source-note { margin-left: auto; display: inline-flex; align-items: center; gap: 5px; color: #8895a6; font-size: 11.5px; line-height: 1.6; }
.bo-source-note svg { flex: none; }
.bo-history-tag { padding: 1px 7px; border-radius: 999px; background: #fff7e6; color: #9a6a1c; font-size: 11px; }

.bo-layout { display: grid; grid-template-columns: 280px minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
.bo-tree-panel { position: sticky; top: 72px; max-height: calc(100dvh - 86px); min-height: 0; }
.bo-side { position: sticky; top: 72px; max-height: calc(100vh - 86px); overflow: hidden; min-width: 0; }
.bo-side-head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 3px 8px; padding: 13px 14px 8px; }
.bo-side-head strong { font-size: 13.5px; color: #27394d; }
.bo-side-tools { display: inline-flex; align-items: center; gap: 8px; }
.bo-side-tools .link { display: inline-flex; align-items: center; justify-content: center; min-height: 26px; padding: 0 5px; border-radius: 5px; color: #8c6c49; font-size: 12px; white-space: nowrap; }
.bo-side-tools .link:hover { color: var(--action); background: #fbf6ef; }
.bo-side-total { margin-left: 7px; color: #8997a8; font-size: 11.5px; }
.bo-search { display: flex; align-items: center; gap: 6px; margin: 0 10px 8px; padding: 0 8px; border: 1px solid #dce4ed; border-radius: 8px; background: #fff; transition: border-color 0.18s ease, box-shadow 0.18s ease; }
.bo-search:focus-within { border-color: #adc3da; box-shadow: 0 0 0 2px rgba(75, 123, 181, 0.1); }
.bo-search > svg { flex: none; color: #8d9aab; }
.bo-search input { flex: 1; min-width: 0; height: 32px; border: 0; outline: 0; background: transparent; color: #2f4054; font-size: 12.5px; }
.bo-search input::placeholder { color: #a0aab7; }
.bo-search > button { display: inline-grid; place-items: center; width: 21px; height: 21px; padding: 0; border: 0; border-radius: 4px; background: none; color: #97a3b1; cursor: pointer; }
.bo-search > button:hover { background: #f1f4f8; color: #526275; }
.bo-side-scroll { flex: 1; min-height: 220px; overflow: auto; padding: 2px 8px 8px; display: grid; align-content: start; gap: 4px; }
.bo-side-caption { display: flex; justify-content: space-between; padding: 3px 6px 3px; color: #8997a7; font-size: 11.5px; }
.bo-side-caption b { color: #5d6f83; font-weight: 600; }
.bo-side-empty { margin: 8px 4px; color: #8a98a8; font-size: 12px; line-height: 1.75; }
.bo-side-foot { padding: 9px 13px 11px; border-top: 1px solid #eef1f5; color: #95a1af; font-size: 10.5px; line-height: 1.65; }

.bo-dir-all { display: flex; align-items: center; gap: 7px; width: 100%; min-height: 33px; padding: 5px 7px; border: 0; border-radius: 6px; background: none; color: #37485c; font: inherit; font-size: 12.5px; text-align: left; cursor: pointer; }
.bo-dir-all > svg { flex: none; color: #8293a7; }
.bo-dir-all > span { flex: 1; }
.bo-dir-all b { color: #748398; font-size: 11.5px; font-variant-numeric: tabular-nums; }
.bo-dir-all:hover { background: #f5f8fb; }
.bo-dir-all.is-active { background: #fff4e9; color: #a34b11; font-weight: 600; }
.bo-dir-all.is-active > svg, .bo-dir-all.is-active b { color: #a34b11; }
.bo-dir-group { display: grid; gap: 1px; }
.bo-dir-topic { display: flex; align-items: center; gap: 6px; width: 100%; min-height: 33px; padding: 4px 6px; border: 0; border-radius: 6px; background: none; color: #334457; font: inherit; font-size: 12.5px; text-align: left; cursor: pointer; }
.bo-dir-topic:hover { background: #f5f8fb; }
.bo-dir-topic.is-active { background: #f1f7fd; color: #214c7b; font-weight: 600; }
.bo-dir-dot { flex: none; width: 9px; height: 9px; border-radius: 3px; }
.bo-dir-topic-name { flex: 1; min-width: 0; }
.bo-dir-topic small { color: #8c99a9; font-size: 10.5px; font-variant-numeric: tabular-nums; }
.bo-dir-topic b { min-width: 24px; text-align: right; color: #6f7f93; font-size: 11.5px; font-variant-numeric: tabular-nums; }
.bo-dir-topic > svg { flex: none; color: #a2afbd; }
.bo-dir-children { display: grid; gap: 1px; margin: 1px 0 4px 14px; padding-left: 5px; border-left: 1px dashed #dbe4ee; animation: bo-dir-in 0.2s cubic-bezier(0.22, 0.61, 0.36, 1) both; }
.bo-dir-object { display: flex; flex-direction: column; align-items: flex-start; gap: 1px; width: 100%; padding: 5px 7px; border: 0; border-radius: 5px; background: none; font: inherit; text-align: left; cursor: pointer; }
.bo-dir-object:hover { background: #f5f8fb; }
.bo-dir-object.is-selected { background: #edf4fc; box-shadow: inset 2px 0 0 #4d7dab; }
.bo-dir-obj-name { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #324357; font-size: 12px; line-height: 1.55; }
.bo-dir-obj-meta { color: #93a0af; font-size: 10.5px; line-height: 1.45; }

.bo-backrow { min-height: 20px; }
.bo-back { display: inline-flex; align-items: center; gap: 4px; padding: 0; border: 0; background: none; color: #8a5b2f; font: inherit; font-size: 12px; cursor: pointer; }
.bo-back:hover { color: var(--action); transform: translateX(-2px); }


.bo-metrics { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.bo-metric { display: flex; align-items: center; gap: 10px; min-width: 0; padding: 12px 13px; border: 1px solid #e4eaf1; border-radius: 10px; background: #fff; }
.bo-metric-icon { flex: none; display: inline-grid; place-items: center; width: 34px; height: 34px; border-radius: 9px; background: #eef4fb; color: #4c7aad; }
.bo-metric-icon.is-teal { background: #eaf7f2; color: #247d6b; }
.bo-metric-icon.is-amber { background: #fbf3e5; color: #997224; }
.bo-metric-icon.is-violet { background: #f3effa; color: #7256a4; }
.bo-metric div { min-width: 0; }
.bo-metric small { display: block; color: #7d8b9d; font-size: 11.5px; line-height: 1.45; }
.bo-metric strong { display: block; color: #243449; font-size: 22px; line-height: 1.3; font-variant-numeric: tabular-nums; }
.bo-metric em { display: block; margin-top: 1px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #8d99a8; font-size: 10.5px; font-style: normal; line-height: 1.45; }

.bo-card { min-width: 0; padding: 14px 16px 16px; border: 1px solid #e4eaf1; border-radius: 10px; background: #fff; }
.bo-card-head { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; margin-bottom: 10px; }
.bo-card-head h3 { margin: 0; color: #27394e; font-size: 14px; line-height: 1.5; }
.bo-card-head p { margin: 2px 0 0; color: #8794a5; font-size: 11.5px; line-height: 1.65; }
.bo-card-badge { padding: 2px 7px; border-radius: 999px; background: #f2f6fa; color: #6e8299; font-size: 10.5px; white-space: nowrap; }
.bo-metric-switch button { padding: 3px 9px; font-size: 11.5px; }

.bo-topic-map { display: grid; grid-template-columns: repeat(24, minmax(0, 1fr)); grid-auto-rows: 162px; gap: 9px; }
.bo-tm-cell { position: relative; display: flex; flex-direction: column; align-items: flex-start; justify-content: flex-start; gap: 3px; min-width: 0; overflow: hidden; box-sizing: border-box; padding: 13px 14px; border: 0; border-radius: 10px; background: linear-gradient(142deg, var(--bo-tone), var(--bo-tone-deep)); color: #fff; font: inherit; text-align: left; cursor: pointer; transition: transform 0.2s cubic-bezier(0.22, 0.61, 0.36, 1), box-shadow 0.2s ease, filter 0.2s ease; }
.bo-tm-cell::after { content: ''; position: absolute; right: -34px; bottom: -48px; width: 130px; height: 130px; border-radius: 50%; background: rgba(255, 255, 255, 0.08); pointer-events: none; }
.bo-tm-cell > * { position: relative; z-index: 1; }
.bo-tm-cell:hover, .bo-tm-cell:focus-visible { z-index: 2; transform: translateY(-2px); filter: brightness(1.06); box-shadow: 0 8px 22px rgba(25, 43, 65, 0.24); outline: none; }
.bo-tm-cell:active:not(:disabled) { transform: translateY(0) scale(0.992); }
.bo-tm-name { font-size: 16px; font-weight: 700; line-height: 1.3; white-space: nowrap; }
.bo-tm-metric { display: flex; flex-direction: column; align-items: flex-start; gap: 1px; }
.bo-tm-count { display: inline-flex; align-items: baseline; gap: 3px; font-size: 10px; line-height: 1.4; opacity: 0.94; white-space: nowrap; }
.bo-tm-count b { font-size: 21px; line-height: 1.2; font-weight: 700; font-variant-numeric: tabular-nums; }
.bo-tm-sub { font-size: 10px; line-height: 1.5; opacity: 0.84; white-space: nowrap; }
.bo-tm-arrow { margin-top: auto; font-size: 10px; line-height: 1.5; opacity: 0.9; white-space: nowrap; }
.bo-tm-cell.is-primary { padding: 16px 18px; gap: 4px; }
.bo-tm-cell.is-primary .bo-tm-name { font-size: 23px; }
.bo-tm-cell.is-primary .bo-tm-count { font-size: 12px; }
.bo-tm-cell.is-primary .bo-tm-count b { font-size: 29px; }
.bo-tm-cell.is-primary .bo-tm-sub, .bo-tm-cell.is-primary .bo-tm-arrow { font-size: 11px; }
.bo-tm-cell.is-secondary { padding: 11px 10px; gap: 1px; }
.bo-tm-cell.is-secondary .bo-tm-count b { font-size: 20px; }
.bo-viz-foot { display: flex; align-items: flex-start; gap: 5px; margin: 8px 0 0; color: #909cab; font-size: 10.5px; line-height: 1.65; }
.bo-viz-foot svg { flex: none; margin-top: 2px; }

.bo-overview-cols { display: grid; grid-template-columns: minmax(0, 1.35fr) minmax(260px, 0.65fr); align-items: stretch; gap: 12px; min-width: 0; }
.bo-pagination { margin-top: 8px; }
.bo-pagination :deep(.pagination-bar) { padding: 10px 2px 6px; gap: 8px; border-top: 1px solid #edf1f6; color: #8795a7; font-size: 11px; }
.bo-pagination :deep(.pagination-actions) { gap: 5px; }
.bo-pagination :deep(.pagination-actions .button) { min-height: 28px; padding: 2px 9px; transition: background-color 0.18s ease, border-color 0.18s ease, transform 0.16s ease; }
.bo-pagination :deep(.pagination-actions .button:active:not(:disabled)) { transform: translateY(1px); }
.bo-pagination :deep(.pagination-actions select) { min-height: 28px; font-size: 11.5px; }
.bo-rank-loading { display: grid; gap: 5px; padding: 3px 0 0; }
.bo-rank-loading p { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin: 5px 0 0; color: #8d9aab; font-size: 11px; line-height: 1.6; }
.bo-rank-skeleton-row { display: flex; align-items: center; gap: 8px; height: 27px; }
.bo-rank-skeleton-row i, .bo-rank-skeleton-row span, .bo-rank-skeleton-row em, .bo-rank-skeleton-row b { display: block; border-radius: 4px; background: linear-gradient(90deg, #eef2f7 25%, #f8fafc 37%, #eef2f7 63%); background-size: 400% 100%; animation: bo-shimmer 1.5s ease infinite; }
.bo-rank-skeleton-row i { width: 15px; height: 10px; }
.bo-rank-skeleton-row span { width: 128px; height: 11px; margin-right: auto; }
.bo-rank-skeleton-row em { width: 120px; height: 6px; }
.bo-rank-skeleton-row b { width: 22px; height: 10px; }
.bo-rank-list { display: grid; gap: 0; }
.bo-rank-item { display: flex; align-items: center; gap: 8px; width: 100%; padding: 5px 3px; border: 0; border-bottom: 1px solid #f0f3f7; border-radius: 5px; background: none; font: inherit; text-align: left; cursor: pointer; }
.bo-rank-item:last-child { border-bottom: 0; }
.bo-rank-item:hover { background: #f7fafc; }
.bo-rank-item:hover .bo-rank-name { color: #a14d18; }
.bo-rank-index { flex: none; width: 17px; color: #9ba7b6; font-size: 10.5px; text-align: right; font-variant-numeric: tabular-nums; }
.bo-rank-index.is-top { color: #b06a28; font-weight: 700; }
.bo-rank-info { flex: 0 1 200px; display: flex; align-items: center; gap: 5px; min-width: 0; }
.bo-rank-name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #36475b; font-size: 12px; line-height: 1.6; }
.bo-rank-topic { flex: none; padding: 0 4px; border: 1px solid var(--bo-tone-line); border-radius: 3px; background: var(--bo-tone-bg); color: var(--bo-tone); font-size: 9.5px; line-height: 16px; }
.bo-rank-bar { flex: 1; min-width: 32px; height: 6px; overflow: hidden; border-radius: 3px; background: #edf2f7; }
.bo-rank-bar i { display: block; height: 100%; border-radius: inherit; }
.bo-rank-count { flex: none; width: 23px; color: #425972; font-size: 11.5px; text-align: right; font-variant-numeric: tabular-nums; }
.bo-action-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.bo-action-stat { display: grid; grid-template-columns: 1fr auto; grid-template-areas: 'n p' 'l p'; align-items: center; column-gap: 5px; padding: 8px 10px; border: 1px solid #e7edf3; border-radius: 8px; background: #fbfcfe; }
.bo-action-stat strong { grid-area: n; color: #3d4f64; font-size: 19px; line-height: 1.25; font-variant-numeric: tabular-nums; }
.bo-action-stat span { grid-area: l; color: #7c8b9d; font-size: 11px; }
.bo-action-stat small { grid-area: p; color: #98a4b2; font-size: 10px; }
.bo-action-stat.is-add strong { color: #2e7b59; }
.bo-action-stat.is-change strong { color: #a36a21; }
.bo-action-stat.is-confirm strong { color: #3f6d9e; }
.bo-action-stat.is-plain strong { color: #778595; }
.bo-action-note { margin: 10px 0 0; padding-top: 9px; border-top: 1px dashed #e5eaf0; color: #8a97a7; font-size: 10.5px; line-height: 1.7; }
.bo-source-foot { padding: 0 2px 4px; color: #97a2b0; font-size: 10.5px; line-height: 1.6; }

.bo-topic-hero { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px 20px; padding: 16px 18px; border: 1px solid var(--bo-tone-line); border-radius: 11px; background: linear-gradient(125deg, var(--bo-tone-bg), #fff 80%); }
.bo-topic-hero h2 { margin: 1px 0 4px; color: #243448; font-size: 24px; line-height: 1.35; }
.bo-topic-hero .bo-eyebrow { color: var(--bo-tone); letter-spacing: 0.04em; }
.bo-topic-hero p { margin: 0; color: #65768a; font-size: 12px; line-height: 1.7; }
.bo-topic-stats { display: flex; align-items: center; gap: 18px; }
.bo-topic-stats div { display: flex; flex-direction: column; align-items: flex-end; }
.bo-topic-stats b { color: #263a50; font-size: 22px; line-height: 1.3; font-variant-numeric: tabular-nums; }
.bo-topic-stats span { color: #8290a1; font-size: 10.5px; }
.bo-topic-list { padding: 12px 14px 5px; background: #fff; }
.bo-all-list { padding-top: 0; }
.bo-list-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  padding: 15px 17px 11px;
  border-bottom: 1px solid #edf1f5;
}
.bo-list-head > div {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.bo-list-head h2 { margin: 0; color: #243448; font-size: 16px; font-weight: 600; line-height: 1.4; }
.bo-list-head span { color: #8593a5; font-size: 11.5px; }
.bo-pds-panel { overflow: hidden; }
.bo-list-filters { padding: 10px 12px; gap: 8px; }
.bo-list-filters .list-count { margin-left: auto; color: #8593a5; font-size: 12px; font-variant-numeric: tabular-nums; }
.bo-topic-list .bo-object-grid { padding: 2px; }
.bo-object-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; min-width: 0; }
.bo-object-card { display: flex; flex-direction: column; align-items: flex-start; gap: 7px; min-width: 0; padding: 12px 13px 11px; border: 1px solid #e2e9f1; border-radius: 9px; background: #fff; font: inherit; text-align: left; cursor: pointer; transition: border-color 0.18s ease, box-shadow 0.2s ease, transform 0.2s cubic-bezier(0.22, 0.61, 0.36, 1); }
.bo-object-card:hover { border-color: var(--bo-tone-line); box-shadow: 0 5px 16px rgba(35, 57, 83, 0.08); transform: translateY(-1px); }
.bo-object-card:active:not(:disabled) { transform: translateY(0) scale(0.992); }
.bo-obj-card-top { display: flex; align-items: center; justify-content: flex-end; gap: 6px; width: 100%; }
.bo-topic-mini { display: inline-flex; align-items: center; gap: 4px; padding: 1px 7px; border-radius: 999px; background: var(--bo-tone-bg); color: var(--bo-tone); font-size: 10.5px; font-weight: 600; }
.bo-mini-dot { width: 5px; height: 5px; border-radius: 50%; background: var(--bo-tone); }
.bo-object-card h3 { margin: 0; color: #293a4f; font-size: 14px; line-height: 1.5; }
.bo-object-card p { display: -webkit-box; margin: 0; overflow: hidden; color: #69798c; font-size: 12px; line-height: 1.68; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.bo-obj-card-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; width: 100%; margin-top: auto; padding-top: 3px; }
.bo-obj-entities { display: inline-flex; align-items: center; gap: 3px; color: #718296; font-size: 10.5px; }
.bo-obj-link { color: #9c5f2d; font-size: 10.5px; }

.bo-action-badge { display: inline-flex; align-items: center; padding: 1px 6px; border-radius: 4px; font-size: 10.5px; font-weight: 600; line-height: 17px; white-space: nowrap; }
.bo-action-badge.is-add, .bo-action-stat.is-add span { color: #2d7657; background: #ebf7f0; }
.bo-action-badge.is-change { color: #99651e; background: #fbf3e4; }
.bo-action-badge.is-confirm { color: #3c6898; background: #edf4fb; }
.bo-action-badge.is-plain { color: #778595; background: #f0f3f7; }

.bo-detail { overflow: hidden; border-top: 3px solid var(--bo-tone); }
.bo-detail-head { padding: 17px 20px 15px; border-bottom: 1px solid #e9eef4; background: linear-gradient(125deg, var(--bo-tone-bg), #fff 76%); }
.bo-detail-tags { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; }
.bo-detail-topline { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; }
.bo-detail-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin-left: auto; }
.bo-detail-actions .button { min-height: 30px; padding: 4px 10px; font-size: 12px; background: rgba(255, 255, 255, 0.72); }
.bo-er-link-error { margin: 10px 18px 0; }
.bo-detail-tabs {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 6px 18px 0;
  border-bottom: 1px solid #e9eef4;
  background: #fff;
}
.bo-detail-tabs button {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 34px;
  margin-bottom: -1px;
  padding: 6px 12px;
  border: 0;
  border-bottom: 2px solid transparent;
  background: none;
  color: #7b8da1;
  font: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  transition: color 0.16s ease, border-color 0.16s ease, background-color 0.16s ease;
}
.bo-detail-tabs button:hover { color: #9b3d30; background: #fff7f5; }
.bo-detail-tabs button.is-active { color: #a30000; border-bottom-color: #a30000; }
.bo-detail-tabs button:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: -2px; }
.bo-info-panel { min-width: 0; }
.bo-er-panel {
  display: grid;
  gap: 14px;
  min-height: 300px;
  padding: 18px 20px 22px;
}
.bo-er-panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 16px;
}
.bo-er-panel-head h3 { margin: 0; color: #2d3f54; font-size: 14px; line-height: 1.5; }
.bo-er-panel-head p { margin: 3px 0 0; color: #8a97a8; font-size: 11px; line-height: 1.6; }
.bo-er-source {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  color: #7d8fa2;
  font-size: 11.5px;
}
.bo-er-source strong { color: #3d5369; font-size: 12px; font-weight: 600; }
.bo-er-source :deep(.bo-er-source-select) { min-width: 190px; max-width: 320px; }
.bo-er-loading {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 18px;
  border: 1px dashed #dbe4ee;
  border-radius: 10px;
  background: #fbfcfe;
  color: #77899d;
  font-size: 12.5px;
}
.bo-er-error { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 12px; }
.bo-er-box-stage {
  display: grid;
  place-items: center;
  min-height: 220px;
  padding: 18px;
  overflow: auto;
  border: 1px solid #f0dee1;
  border-radius: 12px;
  background: radial-gradient(circle at 1px 1px, #f1dfe3 1px, transparent 0) 0 0 / 18px 18px, #fffafa;
}
.bo-er-box-stage :deep(svg.bo-er-crop-svg) {
  display: block;
  width: auto;
  height: auto;
  max-width: 100%;
  max-height: min(64vh, 660px);
  margin: 0 auto;
}
.bo-er-empty { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.bo-detail-actions .bo-retire-btn { color: #a13b3b; }
.bo-detail-actions .bo-retire-btn:hover:not(:disabled) { border-color: #e4b7b7; background: #fff5f5; color: #a22323; }
.bo-topic-badge { display: inline-flex; align-items: center; gap: 5px; padding: 2px 8px; border-radius: 999px; background: var(--bo-tone); color: #fff; font-size: 11px; font-weight: 600; line-height: 18px; }
.bo-topic-dot { width: 5px; height: 5px; border-radius: 50%; background: rgba(255, 255, 255, 0.82); }
.bo-detail-tags code { margin-left: 1px; color: #8d5961; font-family: var(--font-mono); font-size: 11px; }
.bo-detail-head h2 { margin: 10px 0 10px; color: #202f43; font-size: 24px; line-height: 1.4; }
.bo-purpose { display: flex; align-items: flex-start; gap: 8px; }
.bo-purpose > span { flex: none; margin-top: 2px; padding: 1px 7px; border-radius: 4px; background: #f3e8da; color: #8a5d2c; font-size: 10.5px; font-weight: 600; line-height: 17px; }
.bo-purpose p { margin: 0; color: #4e6075; font-size: 13px; line-height: 1.8; }

.bo-detail-facts { display: grid; grid-template-columns: 0.8fr 1fr 1.35fr; margin: 0; border-bottom: 1px solid #edf1f6; }
.bo-detail-facts > div { min-width: 0; padding: 11px 18px; border-right: 1px solid #edf1f6; }
.bo-detail-facts > div:last-child { border-right: 0; }
.bo-detail-facts dt { color: #8896a7; font-size: 10.5px; line-height: 1.5; }
.bo-detail-facts dd { margin: 3px 0 0; overflow-wrap: anywhere; color: #304257; font-size: 12.5px; font-weight: 600; line-height: 1.55; }
.bo-detail-facts dd.is-empty { color: #a1acb9; font-weight: 400; }
.bo-source-facts { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.bo-source-facts > div { border-bottom: 1px solid #edf1f6; }
.bo-source-facts .bo-fact-wide { grid-column: span 2; }
.bo-source-facts dd { font-weight: 400; white-space: pre-wrap; }

.bo-detail-body { display: grid; grid-template-columns: 1.08fr 0.92fr; border-bottom: 1px solid #edf1f6; }
.bo-prose { min-width: 0; padding: 16px 20px 19px; }
.bo-prose + .bo-prose { border-left: 1px solid #edf1f6; background: #fcfdfe; }
.bo-prose h3 { display: flex; align-items: center; gap: 4px; margin: 0 0 7px; color: #304358; font-size: 13px; }
.bo-prose-mark { display: inline-block; width: 4px; height: 13px; border-radius: 2px; background: #6d89a9; }
.bo-prose.is-scope .bo-prose-mark { background: #b18958; }
.bo-prose p { margin: 0; color: #53657a; font-size: 12.5px; line-height: 1.9; white-space: pre-wrap; overflow-wrap: anywhere; }

.bo-entity-section { padding: 16px 20px 18px; }
.bo-section-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px; margin-bottom: 10px; }
.bo-section-head h3 { margin: 0; color: #2d3f54; font-size: 14px; line-height: 1.5; }
.bo-section-head h3 small { margin-left: 3px; color: #8c99a9; font-size: 11.5px; font-weight: 500; }
.bo-section-head p { margin: 2px 0 0; color: #8a97a8; font-size: 11px; line-height: 1.6; }
.bo-entity-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(190px, 1fr)); gap: 7px; }
.bo-entity-card { display: flex; align-items: center; gap: 7px; min-width: 0; padding: 7px 9px; border: 1px solid #e5ecf3; border-radius: 7px; background: #fbfcfe; color: inherit; text-decoration: none; transition: border-color 0.16s ease, background-color 0.16s ease, box-shadow 0.16s ease; }
.bo-entity-card:hover { border-color: #bfd3e6; background: #f6fafd; box-shadow: 0 2px 7px rgba(63, 101, 140, 0.08); }
.bo-entity-card:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; }
.bo-entity-no { flex: none; display: inline-grid; place-items: center; width: 21px; height: 21px; border-radius: 5px; background: #edf4fb; color: #6b86a3; font-size: 9.5px; font-variant-numeric: tabular-nums; }
.bo-entity-info { display: flex; flex-direction: column; min-width: 0; }
.bo-entity-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #37495e; font-size: 12px; font-weight: 500; line-height: 1.55; }
.bo-entity-code { color: #94a1b0; font-family: var(--font-mono); font-size: 9.5px; line-height: 1.45; }
.bo-entity-loading { display: flex; align-items: center; gap: 8px; padding: 16px; border: 1px dashed #dbe4ee; border-radius: 8px; color: #77899d; font-size: 12px; background: #fbfcfe; }
.bo-entity-load-error { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 12px; }
.bo-empty-note { margin: 0; padding: 12px; border: 1px dashed #dbe4ee; border-radius: 8px; color: #8c99a9; font-size: 12px; }
.bo-detail-foot { display: flex; flex-wrap: wrap; gap: 4px 18px; padding: 9px 20px; border-top: 1px solid #edf1f6; background: #fbfcfd; color: #94a0af; font-size: 10.5px; line-height: 1.6; }

/* ---------- 对象信息预览抽屉 ---------- */
:global(.el-drawer__body.bo-peek-host) { padding: 0; overflow: hidden; display: flex; flex-direction: column; }
.bo-peek { flex: 1; min-height: 0; display: flex; flex-direction: column; background: #f5f7fb; color: #2b3340; }
.bo-peek-head { position: relative; flex: none; padding: 16px 18px 18px; overflow: hidden; color: #fff; background: linear-gradient(135deg, var(--bo-tone, #546371), var(--bo-tone-deep, #354b60)); }
.bo-peek-head::after { content: ''; position: absolute; right: -48px; top: -60px; width: 190px; height: 190px; border-radius: 50%; background: rgba(255, 255, 255, 0.1); pointer-events: none; }
.bo-peek-head-top { position: relative; z-index: 1; display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.bo-peek-crumbs { display: flex; align-items: center; flex-wrap: wrap; gap: 5px; color: rgba(255, 255, 255, 0.84); font-size: 11.5px; line-height: 18px; }
.bo-peek-sep { opacity: 0.62; }
.bo-peek-cur { color: #fff; font-weight: 600; }
.bo-peek-close { flex: none; display: grid; place-items: center; width: 28px; height: 28px; padding: 0; border: 1px solid rgba(255, 255, 255, 0.35); border-radius: 8px; background: rgba(255, 255, 255, 0.14); color: #fff; cursor: pointer; transition: background-color 0.18s ease, transform 0.18s ease; }
.bo-peek-close:hover { background: rgba(255, 255, 255, 0.27); }
.bo-peek-close:active { transform: scale(0.94); }
.bo-peek-head h3 { position: relative; z-index: 1; margin: 10px 0 9px; font-size: 23px; line-height: 1.35; letter-spacing: 0.01em; }
.bo-peek-meta { position: relative; z-index: 1; display: flex; align-items: center; flex-wrap: wrap; gap: 7px; color: rgba(255, 255, 255, 0.84); font-size: 10.5px; }
.bo-peek-badge, .bo-peek-action { display: inline-flex; align-items: center; padding: 1px 7px; border: 1px solid rgba(255, 255, 255, 0.24); border-radius: 999px; background: rgba(255, 255, 255, 0.16); color: #fff; line-height: 18px; }
.bo-peek-meta code { color: rgba(255, 255, 255, 0.78); font-family: var(--font-mono); font-size: 10px; }
.bo-peek-scroll { flex: 1; min-height: 0; display: grid; gap: 11px; align-content: start; overflow: auto; padding: 14px 16px 16px; background: #f5f7fb; animation: bo-peek-in 0.24s ease both; }
.bo-peek-purpose { display: flex; align-items: flex-start; gap: 8px; padding: 11px 12px; border: 1px solid #e3e9f1; border-radius: 9px; background: #fff; }
.bo-peek-purpose > span { flex: none; margin-top: 2px; padding: 1px 7px; border-radius: 4px; background: var(--bo-tone-bg); color: var(--bo-tone); font-size: 10.5px; font-weight: 600; line-height: 17px; }
.bo-peek-purpose p { margin: 0; color: #43566c; font-size: 12.5px; line-height: 1.8; }
.bo-peek-sec { padding: 12px 13px 13px; border: 1px solid #e3e9f1; border-radius: 9px; background: #fff; }
.bo-peek-sec h4 { display: flex; align-items: center; gap: 5px; margin: 0 0 6px; color: #2e435a; font-size: 12.5px; }
.bo-peek-sec h4 small { margin-left: 2px; color: #8e9baa; font-size: 10.5px; font-weight: 500; }
.bo-peek-sec p { margin: 0; color: #566a80; font-size: 12px; line-height: 1.85; white-space: pre-wrap; overflow-wrap: anywhere; }
.bo-prose-mark.is-warm { background: #b18958; }
.bo-prose-mark.is-teal { background: #2e8d7f; }
.bo-peek-entities { display: flex; flex-wrap: wrap; gap: 5px; }
.bo-peek-entities > span { display: inline-flex; max-width: 100%; padding: 2px 7px; border-radius: 5px; background: #f1f6fb; color: #45627f; font-size: 11px; line-height: 1.65; overflow-wrap: anywhere; }
.bo-peek-entities > span.is-more { background: #f4f1ea; color: #8d6838; }
.bo-topic-peek-stats { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.bo-topic-peek-stats > div { display: flex; flex-direction: column; align-items: center; gap: 2px; padding: 10px 8px; border: 1px solid #e3e9f1; border-radius: 9px; background: #fff; }
.bo-topic-peek-stats b { color: #263d55; font-size: 21px; line-height: 1.3; font-variant-numeric: tabular-nums; }
.bo-topic-peek-stats span { color: #8392a4; font-size: 10.5px; }
.bo-topic-share { height: 8px; margin: 2px 0 7px; overflow: hidden; border-radius: 4px; background: #eaf0f6; }
.bo-topic-share i { display: block; height: 100%; border-radius: inherit; transition: width 0.35s ease; }
.bo-topic-peek-actions { display: flex; flex-wrap: wrap; gap: 6px; }
.bo-topic-peek-actions span { display: inline-flex; align-items: center; gap: 4px; padding: 3px 8px; border-radius: 6px; background: #f5f8fb; color: #5e738a; font-size: 11px; line-height: 1.6; }
.bo-topic-peek-actions b { color: #334c66; font-size: 12px; font-variant-numeric: tabular-nums; }
.bo-peek-muted { color: #8a98a9 !important; font-size: 11.5px !important; }
.bo-peek-note { margin: 0; padding: 0 2px; color: #8e9baa; font-size: 10.5px; line-height: 1.65; }
.bo-peek-foot { flex: none; display: flex; flex-direction: column; gap: 9px; padding: 11px 16px 13px; border-top: 1px solid #e3e8ef; background: #fff; box-shadow: 0 -4px 14px rgba(20, 30, 50, 0.05); animation: bo-peek-foot-in 0.26s ease 0.08s both; }
.bo-peek-foot-note { color: #8d97a7; font-size: 11px; line-height: 1.55; }
.bo-peek-actions { display: flex; justify-content: flex-end; gap: 8px; }
.bo-peek-cancel { min-width: 72px; }
.bo-peek-go { padding-left: 15px; padding-right: 15px; box-shadow: 0 3px 10px rgba(192, 0, 0, 0.2); }
.bo-peek-go:hover { box-shadow: 0 4px 12px rgba(192, 0, 0, 0.27); }
.bo-peek-actions .button:active { transform: translateY(1px); }

@keyframes bo-shimmer {
  0% { background-position: 100% 0; }
  100% { background-position: 0 0; }
}
@keyframes bo-spin {
  to { transform: rotate(360deg); }
}
@keyframes bo-dir-in {
  from { opacity: 0; transform: translateY(-4px); }
  to { opacity: 1; transform: translateY(0); }
}
@keyframes bo-peek-in {
  from { opacity: 0; transform: translateX(7px); }
  to { opacity: 1; transform: translateX(0); }
}
@keyframes bo-peek-foot-in {
  from { opacity: 0; transform: translateY(4px); }
  to { opacity: 1; transform: translateY(0); }
}

@media (max-width: 1180px) {
  .bo-layout { grid-template-columns: 250px minmax(0, 1fr); }
  .bo-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .bo-overview-cols { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 900px) {
  .bo-layout { grid-template-columns: minmax(0, 1fr); }
  .bo-side { position: static; max-height: 48vh; }
  .bo-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .bo-object-grid { grid-template-columns: minmax(0, 1fr); }
  .bo-detail-facts { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .bo-detail-facts > div:nth-child(2) { border-right: 0; }
  .bo-detail-facts > div:nth-child(-n + 2) { border-bottom: 1px solid #edf1f6; }
  .bo-detail-body { grid-template-columns: minmax(0, 1fr); }
  .bo-prose + .bo-prose { border-left: 0; border-top: 1px solid #edf1f6; }
  .bo-rank-info { flex-basis: 150px; }
}
@media (prefers-reduced-motion: reduce) {
  .bo-model *, .bo-model *::before, .bo-model *::after,
  .bo-peek *, .bo-peek *::before, .bo-peek *::after {
    animation-duration: 0.01ms !important;
    animation-iteration-count: 1 !important;
    transition-duration: 0.01ms !important;
  }
}
</style>
