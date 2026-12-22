<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { ArrowLeft, ArrowRight, ChevronDown, ChevronRight, Download, Info, Layers3, ListTree, Network, Pencil, Plus, Search, Trash2, Upload, X } from 'lucide-vue-next'
import { ApiError, api, errorText, loadGraph, type Asset, type Edge, type GraphData } from './api'
import BusinessMap from './BusinessMap.vue'
import Pagination from './Pagination.vue'
import { saveJson } from './businessModel'
import { time } from './ui'
import {
  buildBusinessObjectAtlas,
  entityCountOf,
  fetchObjectEntityLinks,
  objectAction,
  objectSubject,
  type BusinessObjectTopic,
  type ObjectEntityLink,
} from './businessObjectModel'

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

type DisplayMode = 'atlas' | 'ledger'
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

const displayMode = ref<DisplayMode>('atlas')
const ledgerRef = ref<InstanceType<typeof BusinessMap> | null>(null)
const canEdit = computed(() => props.editor && !props.historical)
const activeTopic = ref('')
const selectedId = ref('')
const query = ref('')
const treemapMetric = ref<TreemapMetric>('objects')
const topicPage = ref(1)
const topicPageSize = ref(24)
const entityPage = ref(1)
const entityPageSize = ref(12)
const previewOpen = ref(false)
const previewObjectId = ref('')
const topicPreviewOpen = ref(false)
const topicPreviewName = ref('')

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
const activeTopicData = computed(() => topicByName.value.get(activeTopic.value) || null)
const selectedObject = computed(() => objects.value.find((object) => String(object.id) === selectedId.value) || null)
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
const pagedTopicObjects = computed(() => {
  const list = activeTopicData.value?.objectsByName || []
  const start = (topicPage.value - 1) * topicPageSize.value
  return list.slice(start, start + topicPageSize.value)
})
const previewObject = computed(() => objects.value.find((object) => String(object.id) === previewObjectId.value) || null)
const previewTopicName = computed(() => (previewObject.value ? objectSubject(previewObject.value) : ''))
const previewPurpose = computed(() => attr(previewObject.value, 'purpose') || '源清单未填写目的')
const previewDefinition = computed(() => attr(previewObject.value, 'definition') || '源清单未填写定义')
const previewScope = computed(() => attr(previewObject.value, 'scope') || '源清单未填写范围')
const previewEntities = computed(() => {
  const object = previewObject.value
  if (!object) return []
  return [...(atlas.value.entitiesByObject.get(String(object.id)) || [])].sort((a, b) =>
    String(a.name || '').localeCompare(String(b.name || ''), 'zh-CN'),
  )
})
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
const topTopic = computed(() => topics.value[0] || null)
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

const metricTopics = computed(() => {
  const metric = (topic: BusinessObjectTopic) => (treemapMetric.value === 'objects' ? topic.objects.length : topic.entityCount)
  return [...topics.value].sort((a, b) => metric(b) - metric(a) || a.name.localeCompare(b.name, 'zh-CN'))
})
const topicBento = computed(() => {
  const list = metricTopics.value
  const spans = list.length === 9 ? [9, 8, 7, 4, 4, 4, 4, 4, 4] : list.map(() => 4)
  return list.map((topic, index) => ({
    topic,
    span: spans[index] || 4,
    tier: index < 3 ? 'is-primary' : 'is-secondary',
  }))
})

const activeActions = computed(() => atlas.value.actionTotals)
const selectedOwner = computed(() => attr(selectedObject.value, 'objectOwner') || '未登记')
const selectedArchitect = computed(() => attr(selectedObject.value, 'architect') || '未登记')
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
  query.value = ''
  topicPage.value = 1
  previewOpen.value = false
  topicPreviewOpen.value = false
}

function openTopic(name: string) {
  activeTopic.value = name
  selectedId.value = ''
  query.value = ''
  topicPage.value = 1
  previewOpen.value = false
  topicPreviewOpen.value = false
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
}

function openObjectPreview(object: Asset) {
  previewObjectId.value = String(object.id)
  previewOpen.value = true
}

function closePreview() {
  previewOpen.value = false
}

function goFromPreview() {
  const target = previewObject.value
  if (!target) return
  previewOpen.value = false
  selectedId.value = String(target.id)
}

async function runInLedger(action: (ledger: InstanceType<typeof BusinessMap>) => void) {
  previewOpen.value = false
  topicPreviewOpen.value = false
  displayMode.value = 'ledger'
  await nextTick()
  await nextTick()
  if (ledgerRef.value) action(ledgerRef.value)
}

function createObjectInLedger() {
  if (!canEdit.value) return
  void runInLedger((ledger) => ledger.createBusinessObject())
}

function templatesInLedger() {
  if (!canEdit.value) return
  void runInLedger((ledger) => ledger.openTemplates())
}

function editObjectInLedger(object: Asset) {
  if (!canEdit.value) return
  void runInLedger((ledger) => ledger.editBusinessObject(object))
}

function retireObjectInLedger(object: Asset) {
  if (!canEdit.value) return
  void runInLedger((ledger) => ledger.retireBusinessObject(object))
}

function exportAtlasObjects() {
  saveJson('业务对象清单', objects.value)
}

function openSearchObject(object: Asset) {
  activeTopic.value = objectSubject(object)
  selectedId.value = String(object.id)
  query.value = ''
  topicPage.value = 1
  previewOpen.value = false
  topicPreviewOpen.value = false
}

function backFromDetail() {
  selectedId.value = ''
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
    const objectNameById = new Map(objectsForLoad.map((object) => [String(object.id), String(object.name || '')]))
    const entityById = new Map<string, Asset>()
    const edges: Edge[] = links.map((link, index) => {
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

watch(selectedId, () => { entityPage.value = 1 })
watch(activeTopic, () => { topicPage.value = 1 })

onMounted(() => { void loadAtlas() })
onBeforeUnmount(() => {
  loadSequence += 1
  loadAbort?.abort()
})
watch(() => props.baseline, () => { void loadAtlas(true) })
watch(() => props.refreshKey, () => { void loadAtlas(true) })
watch(displayMode, (mode) => {
  if (mode === 'ledger') {
    // 台账可能发生新增/编辑/退役，清掉会话快照，下一次加载重新读取当前基线。
    currentBaselineSnapshot = null
  }
})

watch(
  objects,
  () => {
    if (loadingObjects.value && !objects.value.length) return
    const ids = new Set(atlas.value.objects.map((object) => String(object.id)))
    if (selectedId.value && !ids.has(selectedId.value)) selectedId.value = ''
    if (previewObjectId.value && !ids.has(previewObjectId.value)) {
      previewOpen.value = false
      previewObjectId.value = ''
    }
    if (topicPreviewName.value && !atlas.value.topics.some((topic) => topic.name === topicPreviewName.value)) {
      topicPreviewOpen.value = false
      topicPreviewName.value = ''
    }
    if (activeTopic.value && !atlas.value.topics.some((topic) => topic.name === activeTopic.value)) activeTopic.value = ''
  },
)
</script>

<template>
  <div class="bo-model">
    <div class="bo-modebar">
      <div class="segmented bo-modes" role="group" aria-label="业务对象展示方式">
        <button type="button" :aria-pressed="displayMode === 'atlas'" @click="displayMode = 'atlas'">
          <Network :size="14" aria-hidden="true" />全景图谱
        </button>
        <button type="button" :aria-pressed="displayMode === 'ledger'" @click="displayMode = 'ledger'">
          <ListTree :size="14" aria-hidden="true" />对象台账
        </button>
      </div>
      <span v-if="displayMode === 'atlas'" class="bo-source-note">
        <Info :size="13" aria-hidden="true" />
        <template v-if="loadingObjects && !objects.length">正在读取业务对象清单…</template>
        <template v-else>
          源清单 {{ objects.length }} 条 · 按「主题」归为 {{ topics.length }} 类
          <template v-if="!entitiesReady"> · 实体关联加载中…</template>
          <template v-else> · 可向下查看承载实体</template>
        </template>
      </span>
      <span v-else class="bo-source-note">在台账中新增、编辑、导入导出或查看版本历史</span>
      <span v-if="historical" class="bo-history-tag">历史基线 · 只读</span>
    </div>

    <div v-if="displayMode === 'atlas' && objects.length" class="bo-actions">
      <button
        type="button"
        class="button primary bo-action-create"
        :disabled="!canEdit"
        :title="canEdit ? '新增业务对象，保存草稿并进入评审流程' : historical ? '历史基线只读' : '当前角色只读'"
        @click="createObjectInLedger"
      >
        <Plus :size="14" aria-hidden="true" />新增业务对象
      </button>
      <button
        type="button"
        class="button"
        :disabled="!canEdit"
        :title="canEdit ? '从已发布模板新建业务对象' : historical ? '历史基线只读' : '当前角色只读'"
        @click="templatesInLedger"
      >
        <ListTree :size="14" aria-hidden="true" />从模板新建
      </button>
      <RouterLink v-if="canEdit" class="button" to="/imports"><Upload :size="14" aria-hidden="true" />导入清单</RouterLink>
      <button v-else type="button" class="button" disabled :title="historical ? '历史基线只读' : '当前角色只读'">
        <Upload :size="14" aria-hidden="true" />导入清单
      </button>
      <button type="button" class="button" @click="exportAtlasObjects">
        <Download :size="14" aria-hidden="true" />导出清单 · {{ objects.length }}
      </button>
      <span class="bo-actions-note">数据实时读取当前基线；增删改通过对象台账进入草稿评审流程。</span>
    </div>

    <div v-if="loadingObjects && !objects.length" class="bo-loading" role="status" aria-live="polite">
      <div class="bo-loading-title"><span class="bo-loading-spinner" aria-hidden="true"></span>正在读取业务对象清单…</div>
      <div class="bo-loading-cards" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
      <div class="bo-loading-map" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
      <p class="bo-loading-note">先展示业务对象，实体关联数据到达后自动补充。</p>
    </div>
    <div v-else-if="loadError && !objects.length" class="bo-load-error inline-error" role="alert">
      业务对象加载失败：{{ loadError }}
      <button type="button" class="link" @click="retryLoad">重试</button>
    </div>
    <template v-else>
      <BusinessMap
        v-if="displayMode === 'ledger'"
        ref="ledgerRef"
        key="bo-ledger"
        :graph="ledgerGraph"
        :types="types"
        :editor="editor"
        :historical="historical"
        :relations="false"
      />

      <div v-else class="bo-layout">
      <aside class="bo-side panel" aria-label="业务对象目录">
        <header class="bo-side-head">
          <div>
            <strong>业务对象目录</strong>
            <span class="bo-side-total">{{ objects.length }} 个对象</span>
          </div>
        </header>
        <label class="bo-search">
          <Search :size="15" aria-hidden="true" />
          <input
            v-model="query"
            type="search"
            placeholder="搜索名称、编码、目的或定义"
            aria-label="搜索业务对象"
            @keydown.esc="clearQuery"
          />
          <button v-if="query" type="button" aria-label="清空搜索" @click="clearQuery"><X :size="13" aria-hidden="true" /></button>
        </label>
        <div class="bo-side-scroll">
          <template v-if="normalizedQuery">
            <div class="bo-side-caption"><span>搜索结果</span><b>{{ searchResults.length }}</b></div>
            <button
              v-for="object in searchResultsShown"
              :key="object.id"
              type="button"
              class="bo-dir-object"
              :class="{ 'is-selected': selectedId === String(object.id) }"
              @click="openSearchObject(object)"
            >
              <span class="bo-dir-obj-name">{{ object.name }}</span>
              <span class="bo-dir-obj-meta">{{ objectSubject(object) }} · {{ objectAction(object) }} · {{ entitiesReady ? `${entityCountOf(atlas, object.id)} 个实体` : '实体加载中' }}</span>
            </button>
            <p v-if="searchResults.length > searchResultsShown.length" class="bo-side-empty">
              共匹配 {{ searchResults.length }} 条，仅显示前 {{ searchResultsShown.length }} 条，请继续输入缩小范围。
            </p>
            <p v-if="!searchResults.length" class="bo-side-empty">没有找到匹配的业务对象，换一个名称、编码或关键词试试。</p>
          </template>
          <template v-else>
            <button type="button" class="bo-dir-all" :class="{ 'is-active': !activeTopic && !selectedObject }" @click="openAll">
              <Layers3 :size="15" aria-hidden="true" />
              <span>全部主题</span>
              <b>{{ objects.length }}</b>
            </button>
            <div v-for="topic in topics" :key="topic.name" class="bo-dir-group">
              <button
                type="button"
                class="bo-dir-topic"
                :class="{ 'is-active': activeTopic === topic.name }"
                :aria-expanded="activeTopic === topic.name"
                @click="requestTopic(topic.name)"
              >
                <span class="bo-dir-dot" :style="{ background: toneOf(topic.name).main }" aria-hidden="true"></span>
                <span class="bo-dir-topic-name">{{ topic.name }}</span>
                <small>{{ entitiesReady ? `${topic.entityCount} 实体` : '实体加载中' }}</small>
                <b>{{ topic.objects.length }}</b>
                <ChevronDown v-if="activeTopic === topic.name" :size="13" aria-hidden="true" />
                <ChevronRight v-else :size="13" aria-hidden="true" />
              </button>
              <div v-if="activeTopic === topic.name" class="bo-dir-children">
                <button
                  v-for="object in topic.objectsByName"
                  :key="object.id"
                  type="button"
                  class="bo-dir-object"
                  :class="{ 'is-selected': selectedId === String(object.id) }"
                  @click="openObject(object)"
                >
                  <span class="bo-dir-obj-name">{{ object.name }}</span>
                  <span class="bo-dir-obj-meta">{{ entitiesReady ? `${entityCountOf(atlas, object.id)} 个关联实体` : '实体加载中' }}</span>
                </button>
              </div>
            </div>
          </template>
        </div>
        <footer class="bo-side-foot">
          按源清单「主题」归类；点击主题查看对象，点击对象查看定义、范围与关联实体。
        </footer>
      </aside>

      <main class="bo-main">
        <Transition name="bo-swap" mode="out-in">
          <div :key="mainStateKey" class="bo-main-state">
        <!-- 业务对象详情 -->
        <template v-if="selectedObject">
          <div class="bo-backrow">
            <button type="button" class="bo-back" @click="backFromDetail">
              <ArrowLeft :size="14" aria-hidden="true" />{{ activeTopic ? `返回「${activeTopic}」` : '返回主题全景' }}
            </button>
          </div>
          <article class="bo-detail panel" :style="topicStyle(selectedTopicName)">
            <header class="bo-detail-head">
              <div class="bo-detail-topline">
                <div class="bo-detail-tags">
                  <span class="bo-topic-badge"><span class="bo-topic-dot" aria-hidden="true"></span>主题 · {{ selectedTopicName }}</span>
                  <span class="bo-action-badge" :class="actionClass(objectAction(selectedObject))">清单操作 · {{ objectAction(selectedObject) }}</span>
                  <code>{{ selectedObject.code }}</code>
                </div>
                <div class="bo-detail-actions">
                  <button
                    type="button"
                    class="button bo-edit-btn"
                    :disabled="!canEdit"
                    :title="canEdit ? '编辑业务对象属性并保存草稿进入评审流程' : historical ? '历史基线只读' : '当前角色只读'"
                    @click="editObjectInLedger(selectedObject)"
                  >
                    <Pencil :size="14" aria-hidden="true" />编辑对象
                  </button>
                  <button
                    type="button"
                    class="button bo-retire-btn"
                    :disabled="!canEdit"
                    :title="canEdit ? '发起业务对象退役申请' : historical ? '历史基线只读' : '当前角色只读'"
                    @click="retireObjectInLedger(selectedObject)"
                  >
                    <Trash2 :size="14" aria-hidden="true" />申请退役
                  </button>
                </div>
              </div>
              <h2>{{ selectedObject.name }}</h2>
              <div class="bo-purpose"><span>目的</span><p>{{ selectedPurpose }}</p></div>
            </header>

            <dl class="bo-detail-facts">
              <div>
                <dt>关联实体</dt>
                <dd>{{ entitiesReady ? `${selectedEntities.length} 个` : '加载中…' }}</dd>
              </div>
              <div>
                <dt>主题</dt>
                <dd>{{ selectedTopicName }}</dd>
              </div>
              <div>
                <dt>业务对象负责人</dt>
                <dd :class="{ 'is-empty': selectedOwner === '未登记' }">{{ selectedOwner }}</dd>
              </div>
              <div>
                <dt>专项架构师 · 业务架构方向</dt>
                <dd :class="{ 'is-empty': selectedArchitect === '未登记' }">{{ selectedArchitect }}</dd>
              </div>
            </dl>

            <div class="bo-detail-body">
              <section class="bo-prose">
                <h3><span class="bo-prose-mark" aria-hidden="true"></span>定义</h3>
                <p>{{ selectedDefinition }}</p>
              </section>
              <section class="bo-prose is-scope">
                <h3><span class="bo-prose-mark" aria-hidden="true"></span>范围</h3>
                <p>{{ selectedScope }}</p>
              </section>
            </div>

            <section class="bo-entity-section">
              <header class="bo-section-head">
                <div>
                  <h3>承载实体 <small>{{ entitiesReady ? `${selectedEntities.length} 个` : '加载中…' }}</small></h3>
                  <p>实体清单中通过「归属业务对象」关系挂接到当前业务对象的实体。</p>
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
                  <article v-for="(entity, index) in pagedSelectedEntities" :key="entity.id" class="bo-entity-card">
                    <span class="bo-entity-no">{{ String((entityPage - 1) * entityPageSize + index + 1).padStart(2, '0') }}</span>
                    <span class="bo-entity-info">
                      <span class="bo-entity-name" :title="entity.name">{{ entity.name }}</span>
                      <code class="bo-entity-code">{{ entity.code }}</code>
                    </span>
                  </article>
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
              <p v-else class="bo-empty-note">当前基线没有读取到归属于该对象的实体。</p>
            </section>

            <footer class="bo-detail-foot">
              <span>源清单专题：{{ attr(selectedObject, 'topic') || '实体模型' }}</span>
              <span>标准编码：{{ attr(selectedObject, 'standardCode') || selectedObject.code }}</span>
              <span>最后更新：{{ time(selectedObject.updatedAt) }}</span>
            </footer>
          </article>
        </template>

        <!-- 主题下的对象清单 -->
        <template v-else-if="activeTopicData">
          <div class="bo-backrow">
            <button type="button" class="bo-back" @click="openAll"><ArrowLeft :size="14" aria-hidden="true" />返回主题全景</button>
          </div>
          <header class="bo-topic-hero" :style="topicStyle(activeTopicData.name)">
            <div class="bo-topic-hero-main">
              <div class="bo-eyebrow">主题 · {{ activeTopicData.name }}</div>
              <h2>{{ activeTopicData.name }}</h2>
              <p>源清单中以「{{ activeTopicData.name }}」为主题的 {{ activeTopicData.objects.length }} 个业务对象，{{ entitiesReady ? `共关联 ${activeTopicData.entityCount} 个实体。` : '正在补充实体关联…' }}</p>
            </div>
            <div class="bo-topic-stats">
              <div><b>{{ activeTopicData.objects.length }}</b><span>业务对象</span></div>
              <div><b>{{ entitiesReady ? activeTopicData.entityCount : '…' }}</b><span>关联实体</span></div>
              <div><b>{{ entitiesReady ? topicAverage(activeTopicData) : '…' }}</b><span>平均每个对象</span></div>
            </div>
          </header>
          <section class="bo-topic-list panel" aria-label="主题下的业务对象">
            <Transition name="bo-page" mode="out-in">
              <div :key="`${activeTopicData.name}:${topicPage}:${topicPageSize}`" class="bo-object-grid">
                <button
                  v-for="object in pagedTopicObjects"
                  :key="object.id"
                  type="button"
                  class="bo-object-card"
                  :style="topicStyle(activeTopicData.name)"
                  @click="openObjectPreview(object)"
                >
                  <span class="bo-obj-card-top">
                    <span class="bo-topic-mini"><span class="bo-mini-dot" aria-hidden="true"></span>{{ activeTopicData.name }}</span>
                    <span class="bo-action-badge" :class="actionClass(objectAction(object))">{{ objectAction(object) }}</span>
                  </span>
                  <h3>{{ object.name }}</h3>
                  <p>{{ attr(object, 'purpose') || '源清单未填写目的' }}</p>
                  <span class="bo-obj-card-foot">
                    <span class="bo-obj-entities"><Layers3 :size="13" aria-hidden="true" />{{ entitiesReady ? `${entityCountOf(atlas, object.id)} 个关联实体` : '实体关联加载中…' }}</span>
                    <span class="bo-obj-link">查看信息 →</span>
                  </span>
                </button>
              </div>
            </Transition>
            <div v-if="activeTopicData.objects.length > topicPageSize" class="bo-pagination">
              <Pagination
                v-model:page="topicPage"
                v-model:page-size="topicPageSize"
                :total="activeTopicData.objects.length"
                :sizes="[12, 24, 36, 48]"
              />
            </div>
          </section>
        </template>

        <!-- 主题全景 -->
        <template v-else>
          <header class="bo-hero">
            <div class="bo-eyebrow">BUSINESS OBJECT ATLAS</div>
            <h2>业务对象全景</h2>
            <p>业务对象是业务概念层的稳定载体。按源清单「主题」铺开 {{ objects.length }} 个业务对象，看清主题构成与实体覆盖，再向下穿透到对象定义、范围和承载实体。</p>
          </header>

          <div class="bo-metrics">
            <article class="bo-metric is-primary">
              <span class="bo-metric-icon"><Layers3 :size="18" aria-hidden="true" /></span>
              <div><small>业务对象</small><strong>{{ objects.length }}</strong><em>来自当前基线业务对象清单</em></div>
            </article>
            <article class="bo-metric">
              <span class="bo-metric-icon is-teal"><Network :size="18" aria-hidden="true" /></span>
              <div><small>关联实体</small><strong>{{ entitiesReady ? linkedEntityCount : '…' }}</strong><em>{{ entitiesReady ? '实体清单归属关系' : '实体关联加载中…' }}</em></div>
            </article>
            <article class="bo-metric">
              <span class="bo-metric-icon is-amber"><ListTree :size="18" aria-hidden="true" /></span>
              <div><small>主题分类</small><strong>{{ topics.length }}</strong><em>最大主题「{{ topTopic?.name || '—' }}」</em></div>
            </article>
            <article class="bo-metric">
              <span class="bo-metric-icon is-violet"><Layers3 :size="18" aria-hidden="true" /></span>
              <div><small>平均实体覆盖</small><strong>{{ entitiesReady ? averageEntities : '…' }}</strong><em>{{ entitiesReady ? '每个业务对象承载实体数' : '实体关联加载中…' }}</em></div>
            </article>
          </div>

          <section class="bo-card bo-bento-card" aria-labelledby="bo-treemap-title">
            <header class="bo-card-head">
              <div>
                <h3 id="bo-treemap-title">主题版图</h3>
                <p>用区块宽度和排序粗略体现{{ treemapMetric === 'objects' ? '业务对象数量' : '关联实体数量' }}的层级差异，优先完整展示每个主题的信息；点击进入对象清单。</p>
              </div>
              <div class="segmented bo-metric-switch" role="group" aria-label="主题版图排序口径">
                <button type="button" :aria-pressed="treemapMetric === 'objects'" @click="treemapMetric = 'objects'">按对象数</button>
                <button
                  type="button"
                  :aria-pressed="treemapMetric === 'entities'"
                  :disabled="!entitiesReady"
                  :title="entitiesReady ? '按关联实体数量排序与区分区块宽度' : '实体关联数据加载中'"
                  @click="treemapMetric = 'entities'"
                >按实体数</button>
              </div>
            </header>
            <Transition name="bo-metric" mode="out-in">
              <div :key="treemapMetric" class="bo-topic-map" role="group" aria-label="业务对象主题版图">
                <button
                  v-for="item in topicBento"
                  :key="item.topic.name"
                  type="button"
                  class="bo-tm-cell"
                  :class="item.tier"
                  :style="bentoStyle(item)"
                  :title="bentoTitle(item.topic)"
                  @click="requestTopic(item.topic.name)"
                >
                  <span class="bo-tm-name">{{ item.topic.name }}</span>
                  <span class="bo-tm-count"><b>{{ bentoPrimaryCount(item.topic) }}</b><span>{{ bentoPrimaryUnit() }}</span></span>
                  <span class="bo-tm-sub">{{ entitiesReady ? bentoSecondary(item.topic) : '实体关联加载中…' }}</span>
                  <span class="bo-tm-arrow">进入主题 →</span>
                </button>
              </div>
            </Transition>
            <p class="bo-viz-foot"><Info :size="12" aria-hidden="true" />主题版图不做严格面积比例，仅用区块宽度和排序粗略体现数量差异，确保每个主题的名称、对象数、实体数和入口都完整可读。悬停可预览代表对象。</p>
          </section>

          <div class="bo-overview-cols">
            <section class="bo-card bo-rank-card" aria-labelledby="bo-rank-title">
              <header class="bo-card-head">
                <div>
                  <h3 id="bo-rank-title">实体关联 Top 10</h3>
                  <p>按承载实体数量排序，点击对象查看其定义与实体清单。</p>
                </div>
                <span class="bo-card-badge">{{ entitiesReady ? `共 ${linkedEntityCount} 个关联实体` : '实体关联加载中…' }}</span>
              </header>
              <div v-if="!entitiesReady" class="bo-rank-loading" role="status" aria-live="polite">
                <div v-for="n in 6" :key="n" class="bo-rank-skeleton-row" aria-hidden="true"><i></i><span></span><em></em><b></b></div>
                <p>{{ entityError ? `实体关联加载失败：${entityError}` : '实体关联数据加载中，完成后自动展示 Top 10。' }}
                  <button v-if="entityError" type="button" class="link" @click="retryLoad">重试</button>
                </p>
              </div>
              <div v-else class="bo-rank-list">
                <button v-for="(object, index) in topObjects" :key="object.id" type="button" class="bo-rank-item" @click="openObjectPreview(object)">
                  <span class="bo-rank-index" :class="{ 'is-top': index < 3 }">{{ index + 1 }}</span>
                  <span class="bo-rank-info">
                    <span class="bo-rank-name">{{ object.name }}</span>
                    <span class="bo-rank-topic" :style="topicStyle(objectSubject(object))">{{ objectSubject(object) }}</span>
                  </span>
                  <span class="bo-rank-bar" aria-hidden="true"><i :style="{ width: barWidth(object), background: toneOf(objectSubject(object)).main }"></i></span>
                  <b class="bo-rank-count">{{ entityCountOf(atlas, object.id) }}</b>
                </button>
              </div>
            </section>

            <section class="bo-card bo-action-card" aria-labelledby="bo-action-title">
              <header class="bo-card-head">
                <div>
                  <h3 id="bo-action-title">源清单操作标记</h3>
                  <p>「操作」字段反映对象在本次清单中的标记动作。</p>
                </div>
              </header>
              <div class="bo-action-grid">
                <div v-for="item in activeActions" :key="item.name" class="bo-action-stat" :class="actionClass(item.name)">
                  <strong>{{ item.count }}</strong>
                  <span>{{ item.name }}</span>
                  <small>{{ actionPercent(item.count) }}</small>
                </div>
              </div>
              <p class="bo-action-note">
                业务对象负责人、专项架构师字段在源清单中暂为空，详情中保留登记状态；可从台账继续补充维护。
              </p>
            </section>
          </div>

          <footer class="bo-source-foot">
            数据口径：当前基线业务对象清单 · {{ objects.length }} 条记录 · 关联实体来自实体清单「业务对象」归属关系（{{ entitiesReady ? `${linkedEntityCount} 条` : '加载中…' }}）。
          </footer>
        </template>
          </div>
        </Transition>
      </main>
    </div>
    </template>

    <el-drawer
      v-model="previewOpen"
      :with-header="false"
      :title="previewObject ? `${previewObject.name} · 对象信息` : '业务对象信息'"
      size="min(540px, 94vw)"
      class="bo-peek-drawer"
      modal-class="bo-peek-overlay"
      body-class="bo-peek-host"
    >
      <div v-if="previewObject" class="bo-peek" :style="topicStyle(previewTopicName)">
        <header class="bo-peek-head">
          <div class="bo-peek-head-top">
            <nav class="bo-peek-crumbs" aria-label="对象归属主题">
              <span>业务对象</span><span class="bo-peek-sep" aria-hidden="true">›</span><span class="bo-peek-cur">{{ previewTopicName }}</span>
            </nav>
            <button type="button" class="bo-peek-close" aria-label="关闭对象信息" title="关闭" @click="closePreview">
              <X :size="16" aria-hidden="true" />
            </button>
          </div>
          <h3>{{ previewObject.name }}</h3>
          <div class="bo-peek-meta">
            <span class="bo-peek-badge">主题 · {{ previewTopicName }}</span>
            <span class="bo-peek-action" :class="actionClass(objectAction(previewObject))">清单操作 · {{ objectAction(previewObject) }}</span>
            <code>{{ previewObject.code }}</code>
          </div>
        </header>

        <div class="bo-peek-scroll">
          <section class="bo-peek-purpose">
            <span>目的</span>
            <p>{{ previewPurpose }}</p>
          </section>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark" aria-hidden="true"></span>定义</h4>
            <p>{{ previewDefinition }}</p>
          </section>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark is-warm" aria-hidden="true"></span>范围</h4>
            <p>{{ previewScope }}</p>
          </section>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark is-teal" aria-hidden="true"></span>承载实体 <small>{{ entitiesReady ? `${previewEntities.length} 个` : '加载中…' }}</small></h4>
            <div v-if="entitiesReady && previewEntities.length" class="bo-peek-entities">
              <span v-for="entity in previewEntities.slice(0, 6)" :key="entity.id">{{ entity.name }}</span>
              <span v-if="previewEntities.length > 6" class="is-more">等 {{ previewEntities.length }} 个</span>
            </div>
            <p v-else-if="!entitiesReady" class="bo-peek-muted">实体关联加载中，稍后可在详情页查看完整实体清单。</p>
            <p v-else class="bo-peek-muted">当前基线没有读取到归属于该对象的实体。</p>
          </section>
          <p class="bo-peek-note">这里仅做关键信息预览，完整属性、承载实体与来源信息可在对象详情页查看。</p>
        </div>

        <footer class="bo-peek-foot">
          <span class="bo-peek-foot-note">先确认这是你要查看的对象，再跳转到详情，避免直接切页。</span>
          <div class="bo-peek-actions">
            <button type="button" class="button bo-peek-cancel" @click="closePreview">取消</button>
            <button type="button" class="button primary bo-peek-go" @click="goFromPreview">
              <ArrowRight :size="14" aria-hidden="true" />跳转到对象详情
            </button>
          </div>
        </footer>
      </div>
    </el-drawer>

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
              <span>全部主题</span><span class="bo-peek-sep" aria-hidden="true">›</span><span class="bo-peek-cur">{{ topicPreviewData.name }}</span>
            </nav>
            <button type="button" class="bo-peek-close" aria-label="关闭主题概览" title="关闭" @click="closeTopicPreview">
              <X :size="16" aria-hidden="true" />
            </button>
          </div>
          <h3>{{ topicPreviewData.name }}</h3>
          <div class="bo-peek-meta">
            <span class="bo-peek-badge">业务对象主题</span>
            <span>占全部对象的 {{ topicPreviewShare }}%</span>
          </div>
        </header>

        <div class="bo-peek-scroll">
          <section class="bo-peek-purpose">
            <span>概览</span>
            <p>源清单中以「{{ topicPreviewData.name }}」为主题的 {{ topicPreviewData.objects.length }} 个业务对象，{{ entitiesReady ? `共关联 ${topicPreviewData.entityCount} 个实体。` : '正在补充关联实体数据…' }}</p>
          </section>
          <div class="bo-topic-peek-stats">
            <div><b>{{ topicPreviewData.objects.length }}</b><span>业务对象</span></div>
            <div><b>{{ entitiesReady ? topicPreviewData.entityCount : '…' }}</b><span>关联实体</span></div>
            <div><b>{{ entitiesReady ? topicAverage(topicPreviewData) : '…' }}</b><span>平均每个对象</span></div>
          </div>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark is-teal" aria-hidden="true"></span>主题覆盖</h4>
            <div class="bo-topic-share" aria-hidden="true"><i :style="{ width: `${topicPreviewShare}%`, background: toneOf(topicPreviewData.name).main }"></i></div>
            <p class="bo-peek-muted">业务对象数量占全部 {{ objects.length }} 个对象的 {{ topicPreviewShare }}%。</p>
          </section>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark" aria-hidden="true"></span>代表性业务对象 <small>{{ entitiesReady ? '按关联实体数取前' : '示例' }} {{ topicPreviewTopObjects.length }} 个</small></h4>
            <div class="bo-peek-entities">
              <span v-for="object in topicPreviewTopObjects" :key="object.id">{{ object.name }}</span>
            </div>
          </section>
          <section class="bo-peek-sec">
            <h4><span class="bo-prose-mark is-warm" aria-hidden="true"></span>源清单操作标记</h4>
            <div class="bo-topic-peek-actions">
              <span v-for="item in topicPreviewData.actionCounts" :key="item.name"><b>{{ item.count }}</b>{{ item.name }}</span>
            </div>
          </section>
          <p class="bo-peek-note">这里仅做主题概览。跳转后将进入该主题下的业务对象清单，可继续打开单个对象预览。</p>
        </div>

        <footer class="bo-peek-foot">
          <span class="bo-peek-foot-note">先确认主题方向和数量，再跳转到主题清单。</span>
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
.bo-metric-enter-active, .bo-metric-leave-active { transition: opacity 0.2s ease, transform 0.2s cubic-bezier(0.22, 0.61, 0.36, 1); }
.bo-metric-enter-from { opacity: 0; transform: translateY(6px) scale(0.995); }
.bo-metric-leave-to { opacity: 0; transform: translateY(-4px) scale(0.995); }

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
.bo-modebar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; min-height: 30px; }
.bo-modes button { display: inline-flex; align-items: center; gap: 5px; }
.bo-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; }
.bo-actions .button { min-height: 31px; padding: 4px 10px; font-size: 12px; }
.bo-actions .button:disabled, .bo-detail-actions .button:disabled { opacity: 0.55; cursor: not-allowed; }
.bo-actions-note { margin-left: auto; color: #8e9bac; font-size: 10.5px; line-height: 1.6; }
.bo-source-note { margin-left: auto; display: inline-flex; align-items: center; gap: 5px; color: #8895a6; font-size: 11.5px; line-height: 1.6; }
.bo-source-note svg { flex: none; }
.bo-history-tag { padding: 1px 7px; border-radius: 999px; background: #fff7e6; color: #9a6a1c; font-size: 11px; }

.bo-layout { display: grid; grid-template-columns: 294px minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
.bo-side { position: sticky; top: 72px; max-height: calc(100vh - 86px); overflow: hidden; min-width: 0; }
.bo-side-head { padding: 13px 14px 8px; }
.bo-side-head strong { font-size: 13.5px; color: #27394d; }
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

.bo-hero { padding: 2px 2px 0; }
.bo-eyebrow { color: #9a6b3c; font-size: 10.5px; font-weight: 700; letter-spacing: 0.12em; text-transform: uppercase; }
.bo-hero h2 { margin: 3px 0 6px; color: #203044; font-size: 24px; line-height: 1.35; }
.bo-hero p { max-width: 810px; margin: 0; color: #6c7c8f; font-size: 12.5px; line-height: 1.75; }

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
.bo-topic-list .bo-object-grid { padding: 2px; }
.bo-pagination { margin-top: 8px; }
.bo-pagination :deep(.pagination-bar) { padding: 10px 2px 6px; gap: 8px; border-top: 1px solid #edf1f6; color: #8795a7; font-size: 11px; }
.bo-pagination :deep(.pagination-actions) { gap: 5px; }
.bo-pagination :deep(.pagination-actions .button) { min-height: 28px; padding: 2px 9px; transition: background-color 0.18s ease, border-color 0.18s ease, transform 0.16s ease; }
.bo-pagination :deep(.pagination-actions .button:active:not(:disabled)) { transform: translateY(1px); }
.bo-pagination :deep(.pagination-actions select) { min-height: 28px; font-size: 11.5px; }
.bo-object-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; min-width: 0; }
.bo-object-card { display: flex; flex-direction: column; align-items: flex-start; gap: 7px; min-width: 0; padding: 12px 13px 11px; border: 1px solid #e2e9f1; border-radius: 9px; background: #fff; font: inherit; text-align: left; cursor: pointer; transition: border-color 0.18s ease, box-shadow 0.2s ease, transform 0.2s cubic-bezier(0.22, 0.61, 0.36, 1); }
.bo-object-card:hover { border-color: var(--bo-tone-line); box-shadow: 0 5px 16px rgba(35, 57, 83, 0.08); transform: translateY(-1px); }
.bo-object-card:active:not(:disabled) { transform: translateY(0) scale(0.992); }
.bo-obj-card-top { display: flex; align-items: center; justify-content: space-between; gap: 6px; width: 100%; }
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
.bo-detail-actions .bo-retire-btn { color: #a13b3b; }
.bo-detail-actions .bo-retire-btn:hover:not(:disabled) { border-color: #e4b7b7; background: #fff5f5; color: #a22323; }
.bo-topic-badge { display: inline-flex; align-items: center; gap: 5px; padding: 2px 8px; border-radius: 999px; background: var(--bo-tone); color: #fff; font-size: 11px; font-weight: 600; line-height: 18px; }
.bo-topic-dot { width: 5px; height: 5px; border-radius: 50%; background: rgba(255, 255, 255, 0.82); }
.bo-detail-tags code { margin-left: 1px; color: #8d5961; font-family: var(--font-mono); font-size: 11px; }
.bo-detail-head h2 { margin: 10px 0 10px; color: #202f43; font-size: 24px; line-height: 1.4; }
.bo-purpose { display: flex; align-items: flex-start; gap: 8px; }
.bo-purpose > span { flex: none; margin-top: 2px; padding: 1px 7px; border-radius: 4px; background: #f3e8da; color: #8a5d2c; font-size: 10.5px; font-weight: 600; line-height: 17px; }
.bo-purpose p { margin: 0; color: #4e6075; font-size: 13px; line-height: 1.8; }

.bo-detail-facts { display: grid; grid-template-columns: 0.8fr 0.8fr 1.1fr 1.4fr; margin: 0; border-bottom: 1px solid #edf1f6; }
.bo-detail-facts > div { min-width: 0; padding: 11px 18px; border-right: 1px solid #edf1f6; }
.bo-detail-facts > div:last-child { border-right: 0; }
.bo-detail-facts dt { color: #8896a7; font-size: 10.5px; line-height: 1.5; }
.bo-detail-facts dd { margin: 3px 0 0; overflow-wrap: anywhere; color: #304257; font-size: 12.5px; font-weight: 600; line-height: 1.55; }
.bo-detail-facts dd.is-empty { color: #a1acb9; font-weight: 400; }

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
.bo-entity-card { display: flex; align-items: center; gap: 7px; min-width: 0; padding: 7px 9px; border: 1px solid #e5ecf3; border-radius: 7px; background: #fbfcfe; }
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
