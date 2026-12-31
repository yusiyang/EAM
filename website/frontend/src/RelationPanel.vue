<script setup lang="ts">
import { computed, onBeforeUnmount, ref, useId, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { GitFork, Maximize2, Minimize2 } from 'lucide-vue-next'
import { api, errorText, segment, user, type Asset, type Data } from './api'
import { label, text } from './ui'
import RelationEditorDrawer from './RelationEditorDrawer.vue'
import {
  changeRelation,
  loadRelationTypes,
  queryRelations,
  type RelationChangeResult,
  type RelationRecord,
  type RelationTypeDefinition,
} from './relationFoundation'

interface ErRelation { id: string; sourceId: string; targetId: string; sourceName?: string; targetName?: string; cardinality?: string; rawCardinality?: string; relationType?: string; sourceRelationId?: string; relationName?: string; description?: string; constraintText?: string; ruleText?: string; confirmationState?: string }
interface Attribute { id: string; name: string; pk?: boolean; fk?: boolean; type?: string; definition?: string; valueScope?: string; sourceOccurrences?: unknown[] }
interface KeyRow { id: string; keyKind: string; name: string; attributes?: string[]; targetAttributes?: string[]; confirmationState?: string }
interface Occurrence { diagramId: string; diagramName: string; diagramVersion: number; topic?: string; pageNo: number; title?: string; occurrenceKey?: string }

const props = withDefaults(defineProps<{ assetId: string; assetName?: string; baselineId?: string; returnToEntity?: string; editable?: boolean }>(), { assetName: '', baselineId: '', returnToEntity: '', editable: true })
const emit = defineEmits<{ select: [Asset] }>()
const relations = ref<RelationRecord[]>([]), relationTotal = ref(0), relationPage = ref(1), relationLoadingMore = ref(false), relationTypeOptions = ref<RelationTypeDefinition[]>([])
const relationTypeFilter = ref(''), relationDirection = ref<'BOTH' | 'IN' | 'OUT'>('BOTH')
const relationEditorOpen = ref(false), editingRelation = ref<RelationRecord | null>(null), relationNotice = ref<RelationChangeResult | null>(null)
const erRelations = ref<ErRelation[]>([]), attributes = ref<Attribute[]>([]), keys = ref<KeyRow[]>([]), occurrences = ref<Occurrence[]>([])
const busy = ref(false), error = ref('')
const erLimit = ref(20)
const chartSvg = ref<SVGSVGElement | null>(null)
const nodePositions = ref<Record<string, { x: number; y: number }>>({})
const zoom = ref(1), panX = ref(0), panY = ref(0), chartExpanded = ref(false)
let dragState: { mode: 'pan' | 'node' | 'center'; key?: string; startX: number; startY: number; originX: number; originY: number; originPositions?: Record<string, { x: number; y: number }>; moved: boolean } | null = null
let targets: Record<string, { x: number; y: number }> = {}
let velocities: Record<string, { x: number; y: number }> = {}
let animationFrame: number | null = null
const centerId = computed(() => String(props.assetId))
const markerId = `rel-${String(useId()).replace(/[^a-zA-Z0-9_-]/g, '')}`
type RelationCategory = 'hierarchy' | 'dependency' | 'association' | 'structure' | 'other'
const relationColors: Record<RelationCategory, string> = { hierarchy: '#2f80c2', dependency: '#d97706', association: '#1f9d55', structure: '#8a95a5', other: '#8a95a5' }
const relationLabels: Record<RelationCategory, string> = { hierarchy: '隶属', dependency: '依赖', association: '关联', structure: '结构', other: '其他' }
const relationDashes: Record<RelationCategory, string> = { hierarchy: '', dependency: '6 4', association: '', structure: '2 3', other: '2 3' }
function relationCategory(relationType?: string, rawType?: string): RelationCategory {
  const raw = `${rawType || ''} ${relationType || ''}`.toUpperCase()
  if (/从属|隶属|PART_OF|IN_TOPIC|IN_DOMAIN|BELONGS_TO|CONTAINS|COMPOSED_OF|上级|下级/.test(raw)) return 'hierarchy'
  if (/依赖|DEPENDS_ON|READS|WRITES|REQUIRES|REALIZED_BY|SUPPORTS|CALLS|PROVIDES|HOSTS|FLOWS_TO|TRIGGERS|STARTS|INPUT_ENTITY|OUTPUT_ENTITY/.test(raw)) return 'dependency'
  if (/关联|RELATES_TO|MAPS_TO|CORRESPONDS_TO|SERVES_CUSTOMER|USES_PRODUCT|VIA_CHANNEL|WITH_PARTNER|OPERATES|PRIMARY_ENTITY|PERFORMED_BY/.test(raw)) return 'association'
  if (/SEQUENCE|PARALLEL|EXCLUSIVE|USES_COMPONENT|HAS_CONDITION|HAS_INFO|CONFIGURES_CONDITION/.test(raw)) return 'structure'
  return 'other'
}
const canEdit = computed(() => props.editable && !props.baselineId && ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))

function query(extra = '') { return `${props.baselineId ? `baselineId=${segment(props.baselineId)}` : ''}${extra ? `&${extra}` : ''}` }
function relationQuery(page: number) {
  return {
    assetId: props.assetId,
    baselineId: props.baselineId || undefined,
    direction: relationDirection.value,
    type: relationTypeFilter.value || undefined,
    page,
    pageSize: 100,
  }
}
async function load() {
  if (!props.assetId) return
  busy.value = true; error.value = ''
  try {
    const q = query()
    const [rel, types, erRel, attr, key, occ] = await Promise.all([
      queryRelations(relationQuery(1)),
      loadRelationTypes(),
      api<{ items: ErRelation[] }>(`/er/relations?entityId=${segment(props.assetId)}&pageSize=200${q ? `&${q}` : ''}`, { timeout: 60000 }),
      api<{ items: Attribute[] }>(`/er/attributes?entityId=${segment(props.assetId)}&pageSize=200${q ? `&${q}` : ''}`, { timeout: 60000 }),
      api<{ items: KeyRow[] }>(`/er/keys?entityId=${segment(props.assetId)}&pageSize=200${q ? `&${q}` : ''}`, { timeout: 60000 }),
      api<Occurrence[]>(`/er/assets/${segment(props.assetId)}/occurrences${props.baselineId ? `?baselineId=${segment(props.baselineId)}` : ''}`, { timeout: 60000 }),
    ])
    relations.value = rel.items
    relationTotal.value = rel.total
    relationPage.value = rel.page
    relationTypeOptions.value = types.filter((item) => item.active)
    erRelations.value = erRel.items || []
    attributes.value = attr.items || []
    keys.value = key.items || []
    occurrences.value = occ
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = false }
}
async function loadMoreRelations() {
  if (busy.value || relationLoadingMore.value || relations.value.length >= relationTotal.value) return
  relationLoadingMore.value = true
  try {
    const next = await queryRelations(relationQuery(relationPage.value + 1))
    const seen = new Set(relations.value.map((item) => item.id))
    relations.value = [...relations.value, ...next.items.filter((item) => !seen.has(item.id))]
    relationTotal.value = next.total
    relationPage.value = next.page
  } catch (failure) { error.value = errorText(failure) } finally { relationLoadingMore.value = false }
}
function openAddRelation() {
  editingRelation.value = null
  relationNotice.value = null
  relationEditorOpen.value = true
}
function openEditRelation(relation: RelationRecord) {
  editingRelation.value = relation
  relationNotice.value = null
  relationEditorOpen.value = true
}
function onRelationChanged(result: RelationChangeResult) {
  relationNotice.value = result
}
async function removeRelation(relation: RelationRecord) {
  if (!window.confirm(`确认从源资产草稿中移除“${relation.typeName || relation.type}”关系？`)) return
  try {
    const result = await changeRelation({
      operation: 'REMOVE',
      sourceId: relation.sourceId,
      previousTargetId: relation.targetId,
      previousType: relation.type,
      previousRelationKey: relation.relationKey,
    })
    relationNotice.value = result
    error.value = ''
  } catch (failure) { error.value = errorText(failure) }
}
async function reloadRelations() {
  relationNotice.value = null
  await load()
}
watch(() => [props.assetId, props.baselineId], () => { chartExpanded.value = false; void load() }, { immediate: true })

const endpoint = (rel: RelationRecord) => {
  const outgoing = String(rel.sourceId) === String(props.assetId)
  return { outgoing, id: outgoing ? rel.targetId : rel.sourceId, name: outgoing ? rel.targetName : rel.sourceName, code: outgoing ? rel.targetCode : rel.sourceCode, type: outgoing ? rel.targetType : rel.sourceType }
}
function metadata(rel: RelationRecord) { return (rel.metadata || {}) as Data }
function relationItemCategory(rel: RelationRecord): RelationCategory {
  const category = String(rel.category || '').toLowerCase()
  return category in relationColors ? category as RelationCategory : relationCategory(rel.type, String(rel.rawType || metadata(rel).rawType || ''))
}
const relationsWithConstraint = computed(() => relations.value.map(rel => ({
  relation: rel,
  endpoint: endpoint(rel),
  relationId: String(rel.sourceRelationId || metadata(rel).relationId || ''),
  relationName: String(rel.name || metadata(rel).name || ''),
  relationType: String(rel.rawType || metadata(rel).rawType || ''),
  constraint: String(metadata(rel).constraint || metadata(rel).constraintText || ''),
  rule: String(metadata(rel).businessRule || metadata(rel).ruleText || ''),
  description: String(metadata(rel).description || ''),
  category: relationItemCategory(rel),
  er: erRelations.value.find(er => (String(er.sourceId) === String(rel.sourceId) && String(er.targetId) === String(rel.targetId))
    || (String(er.sourceId) === String(rel.targetId) && String(er.targetId) === String(rel.sourceId))
    || (er.sourceRelationId && rel.sourceRelationId && er.sourceRelationId === rel.sourceRelationId)),
})))
const displayedErRelations = computed(() => erRelations.value.slice(0, erLimit.value))

function clonePositions(source: Record<string, { x: number; y: number }>) {
  return Object.fromEntries(Object.entries(source).map(([key, value]) => [key, { x: value.x, y: value.y }]))
}
function stopAnimation() {
  if (animationFrame != null) { cancelAnimationFrame(animationFrame); animationFrame = null }
}
function animatePositions() {
  animationFrame = null
  const center = centerId.value
  let active = false
  const next: Record<string, { x: number; y: number }> = {}
  const nextVelocity: Record<string, { x: number; y: number }> = {}
  for (const node of chartNodes.value) {
    const current = nodePositions.value[node.id] || { x: 210, y: 170 }
    const target = targets[node.id] || current
    const velocity = velocities[node.id] || { x: 0, y: 0 }
    const dx = target.x - current.x, dy = target.y - current.y
    if (Math.abs(dx) < 0.08 && Math.abs(dy) < 0.08 && Math.abs(velocity.x) < 0.08 && Math.abs(velocity.y) < 0.08) {
      next[node.id] = { x: target.x, y: target.y }
      nextVelocity[node.id] = { x: 0, y: 0 }
      continue
    }
    active = true
    const stiffness = node.id === center ? 0.42 : 0.24
    const damping = node.id === center ? 0.7 : 0.76
    const vx = (velocity.x + dx * stiffness) * damping
    const vy = (velocity.y + dy * stiffness) * damping
    nextVelocity[node.id] = { x: vx, y: vy }
    next[node.id] = { x: current.x + vx, y: current.y + vy }
  }
  nodePositions.value = next
  velocities = nextVelocity
  if (active) animationFrame = requestAnimationFrame(animatePositions)
}
function ensureAnimation() {
  if (animationFrame == null) animationFrame = requestAnimationFrame(animatePositions)
}

const chartNodes = computed(() => {
  const map = new Map<string, { id: string; name: string; code: string; type: string; edge: string }>()
  map.set(String(props.assetId), { id: String(props.assetId), name: props.assetName || '当前资产', code: '当前资产', type: 'SELF', edge: '' })
  for (const item of relationsWithConstraint.value) {
    if (!item.endpoint.id || map.has(String(item.endpoint.id))) continue
    map.set(String(item.endpoint.id), { id: String(item.endpoint.id), name: item.endpoint.name, code: item.endpoint.code, type: item.endpoint.type, edge: item.relation.typeName || label(item.relation.type) })
  }
  for (const er of erRelations.value) {
    const otherId = String(er.sourceId) === String(props.assetId) ? String(er.targetId) : String(er.sourceId)
    const otherName = String(er.sourceId) === String(props.assetId) ? er.targetName : er.sourceName
    if (!map.has(otherId)) map.set(String(otherId), { id: otherId, name: otherName || otherId, code: 'ER关系', type: 'ENTITY', edge: er.cardinality || '关联' })
  }
  return [...map.values()]
})
const chartNodesPositioned = computed(() => chartNodes.value.map(node => ({ ...node, x: nodePositions.value[node.id]?.x ?? 210, y: nodePositions.value[node.id]?.y ?? 170 })))
const centerPosition = computed(() => chartNodesPositioned.value.find(node => node.id === centerId.value) || { x: 210, y: 170 })
const chartEdges = computed(() => {
  const center = centerId.value
  const edges: { id: string; otherId: string; outgoing: boolean; category: RelationCategory; label: string; detail: string }[] = []
  for (const item of relationsWithConstraint.value) {
    const otherId = String(item.endpoint.id || '')
    if (!otherId || otherId === center) continue
    const outgoing = item.endpoint.outgoing
    const relationName = item.relation.name || item.relation.typeName || label(item.relation.type)
    edges.push({
      id: `relation-${item.relation.id}`, otherId, outgoing, category: item.category, label: relationName,
      detail: `${outgoing ? '出项（当前 → 关联）' : '入项（关联 → 当前）'} · ${relationLabels[item.category]} · ${relationName}${item.relation.sourceRelationId ? ` · ${item.relation.sourceRelationId}` : ''}`,
    })
  }
  for (const er of erRelations.value) {
    const outgoing = String(er.sourceId) === center
    const otherId = outgoing ? String(er.targetId) : String(er.sourceId)
    if (!otherId || otherId === center) continue
    const relationName = er.relationName || er.relationType || '关联'
    edges.push({
      id: `er-${er.id}`, otherId, outgoing, category: relationCategory(er.relationType, er.relationType),
      label: relationName,
      detail: `${outgoing ? '出项（当前 → 关联）' : '入项（关联 → 当前）'} · ${relationLabels[relationCategory(er.relationType, er.relationType)]} · ${relationName} · 基数 ${er.cardinality || '未知'}`,
    })
  }
  return edges
})
const chartEdgesPositioned = computed(() => {
  const center = centerPosition.value
  const positions = new Map(chartNodesPositioned.value.map(node => [node.id, node]))
  const totals = new Map<string, number>()
  for (const edge of chartEdges.value) totals.set(edge.otherId, (totals.get(edge.otherId) || 0) + 1)
  const seen = new Map<string, number>()
  return chartEdges.value.flatMap(edge => {
    const target = positions.get(edge.otherId)
    if (!target) return []
    const total = totals.get(edge.otherId) || 1
    const index = seen.get(edge.otherId) || 0
    seen.set(edge.otherId, index + 1)
    const dx = target.x - center.x, dy = target.y - center.y
    const length = Math.hypot(dx, dy) || 1
    const unitX = dx / length, unitY = dy / length
    const normalX = -unitY, normalY = unitX
    const offset = total > 1 ? (index - (total - 1) / 2) * 18 : 0
    const midX = (center.x + target.x) / 2, midY = (center.y + target.y) / 2
    const ctrlX = midX + normalX * offset * 2, ctrlY = midY + normalY * offset * 2
    const startDx = ctrlX - center.x, startDy = ctrlY - center.y
    const startLen = Math.hypot(startDx, startDy) || 1
    const endDx = target.x - ctrlX, endDy = target.y - ctrlY
    const endLen = Math.hypot(endDx, endDy) || 1
    const sx = center.x + (Math.abs(offset) > 0.01 ? startDx / startLen : unitX) * 29
    const sy = center.y + (Math.abs(offset) > 0.01 ? startDy / startLen : unitY) * 29
    const ex = target.x - (Math.abs(offset) > 0.01 ? endDx / endLen : unitX) * 23
    const ey = target.y - (Math.abs(offset) > 0.01 ? endDy / endLen : unitY) * 23
    const d = total > 1 ? `M ${sx} ${sy} Q ${ctrlX} ${ctrlY} ${ex} ${ey}` : `M ${sx} ${sy} L ${ex} ${ey}`
    return [{
      ...edge, d, color: relationColors[edge.category], dash: relationDashes[edge.category],
      markerStart: !edge.outgoing ? `url(#${markerId}-${edge.category}-start)` : undefined,
      markerEnd: edge.outgoing ? `url(#${markerId}-${edge.category}-end)` : undefined,
    }]
  })
})
const chartTransform = computed(() => `translate(${210 + panX.value} ${170 + panY.value}) scale(${zoom.value}) translate(-210 -170)`)
function layoutNodes() {
  stopAnimation()
  const nodes = chartNodes.value, positions: Record<string, { x: number; y: number }> = {}
  const centerX = 210, centerY = 170
  nodes.forEach((node, index) => {
    if (index === 0) { positions[node.id] = { x: centerX, y: centerY }; return }
    const zeroBased = index - 1
    const ring = Math.floor(zeroBased / 12)
    const ringCount = Math.max(1, Math.min(12, nodes.length - 1 - ring * 12))
    const slot = zeroBased % 12
    const radius = Math.min(168, 76 + ring * 48 + Math.min(ringCount, 6) * 4)
    const angle = (slot / ringCount) * Math.PI * 2 - Math.PI / 2 + ring * 0.38
    positions[node.id] = { x: centerX + Math.cos(angle) * radius, y: centerY + Math.sin(angle) * radius }
  })
  nodePositions.value = positions
  targets = clonePositions(positions)
  velocities = {}
  zoom.value = 1; panX.value = 0; panY.value = 0
}
watch(() => [props.assetId, chartNodes.value.map(node => node.id).join('|')], layoutNodes, { immediate: true })
onBeforeUnmount(stopAnimation)
function unitsPerPixel() {
  const rect = chartSvg.value?.getBoundingClientRect()
  if (!rect?.width || !rect?.height) return 1
  return 1 / Math.min(rect.width / 420, rect.height / 340)
}
function onBackgroundDown(event: PointerEvent) {
  if (event.button !== 0) return
  stopAnimation()
  dragState = { mode: 'pan', startX: event.clientX, startY: event.clientY, originX: panX.value, originY: panY.value, moved: false }
  chartSvg.value?.setPointerCapture?.(event.pointerId)
}
function onNodeDown(event: PointerEvent, node: { id: string }) {
  if (event.button !== 0) return
  event.stopPropagation()
  stopAnimation()
  const position = nodePositions.value[node.id] || { x: 210, y: 170 }
  if (node.id === centerId.value) {
    const snapshot = clonePositions(nodePositions.value)
    targets = clonePositions(snapshot)
    velocities = {}
    dragState = { mode: 'center', key: node.id, startX: event.clientX, startY: event.clientY, originX: position.x, originY: position.y, originPositions: snapshot, moved: false }
  } else {
    targets = { ...targets, [node.id]: { x: position.x, y: position.y } }
    dragState = { mode: 'node', key: node.id, startX: event.clientX, startY: event.clientY, originX: position.x, originY: position.y, moved: false }
  }
  chartSvg.value?.setPointerCapture?.(event.pointerId)
}
function onPointerMove(event: PointerEvent) {
  if (!dragState) return
  const dx = (event.clientX - dragState.startX) * unitsPerPixel()
  const dy = (event.clientY - dragState.startY) * unitsPerPixel()
  if (Math.abs(dx) + Math.abs(dy) > 1.5) dragState.moved = true
  if (dragState.mode === 'pan') { panX.value = dragState.originX + dx; panY.value = dragState.originY + dy }
  else if (dragState.mode === 'center' && dragState.originPositions) {
    const moveX = dx / zoom.value, moveY = dy / zoom.value
    const nextTargets: Record<string, { x: number; y: number }> = {}
    for (const node of chartNodes.value) {
      const origin = dragState.originPositions[node.id] || nodePositions.value[node.id] || { x: 210, y: 170 }
      nextTargets[node.id] = { x: origin.x + moveX, y: origin.y + moveY }
    }
    targets = nextTargets
    ensureAnimation()
  } else if (dragState.mode === 'node' && dragState.key) {
    targets = { ...targets, [dragState.key]: { x: dragState.originX + dx / zoom.value, y: dragState.originY + dy / zoom.value } }
    ensureAnimation()
  }
}
function onPointerUp(event: PointerEvent) {
  const state = dragState
  dragState = null
  chartSvg.value?.releasePointerCapture?.(event.pointerId)
  if (state?.mode === 'node' && !state.moved && state.key) {
    const node = chartNodes.value.find(item => item.id === state.key)
    if (node) selectNeighbor(node)
  }
  if (state && state.mode !== 'pan') ensureAnimation()
}
function onWheel(event: WheelEvent) {
  event.preventDefault()
  zoom.value = Math.min(3, Math.max(0.45, zoom.value * (event.deltaY < 0 ? 1.12 : 0.9)))
}
function zoomBy(factor: number) { zoom.value = Math.min(3, Math.max(0.45, zoom.value * factor)) }
function selectNeighbor(node: { id: string; name: string; type: string; code: string }) {
  if (node.id === String(props.assetId)) return
  chartExpanded.value = false
  const domain = node.type === 'ENTITY' || node.type === 'BUSINESS_OBJECT' || node.type === 'PROCESS' || node.type === 'DOMAIN' ? 'BUSINESS' : 'BUSINESS'
  emit('select', { id: node.id, name: node.name, code: node.code, type: node.type === 'SELF' ? 'ENTITY' : node.type, domain, status: 'ACTIVE', version: 0, orgId: '', attributes: {} } as unknown as Asset)
}
function fieldText(field: Attribute) { return [field.type || '类型未知', field.definition || ''].filter(Boolean).join(' · ') }
function clip(value: string, max = 10) { return value.length > max ? value.slice(0, max) + '…' : value }
</script>
<template>
  <section class="relation-panel">
    <div class="relation-heading">
      <h4><GitFork :size="16" />关联关系与约束</h4>
      <div class="relation-heading-actions">
        <span v-if="busy" class="muted">加载中…</span>
        <button v-if="canEdit" type="button" class="button primary relation-add" @click="openAddRelation">新增关系</button>
      </div>
    </div>
    <div v-if="relationTypeOptions.length" class="relation-filters">
      <select v-model="relationDirection" aria-label="按入向或出向筛选" @change="reloadRelations">
        <option value="BOTH">全部方向</option>
        <option value="OUT">只看当前资产指向其他资产</option>
        <option value="IN">只看其他资产指向当前资产</option>
      </select>
      <select v-model="relationTypeFilter" aria-label="按关系类型筛选" @change="reloadRelations">
        <option value="">全部关系类型</option>
        <option v-for="item in relationTypeOptions" :key="item.code" :value="item.code">{{ item.name }} · {{ item.code }}</option>
      </select>
    </div>
    <p v-if="error" class="inline-error">{{ error }}</p>
    <p v-if="relationNotice" class="relation-notice" role="status">
      关系变更已保存到源资产草稿，修订 {{ relationNotice.revision }}。
      <RouterLink class="link" :to="{ path: '/modeling', query: { draft: relationNotice.draftId } }">打开草稿</RouterLink>
    </p>
    <template v-if="!busy || relations.length || erRelations.length">
      <Teleport to="body" :disabled="!chartExpanded">
        <div v-if="chartExpanded" class="chart-backdrop" @click="chartExpanded = false"></div>
        <div v-if="chartNodes.length > 1" class="relation-chart" :class="{ expanded: chartExpanded }" aria-label="关联关系图">
          <div class="chart-tools">
            <button class="chart-btn" aria-label="缩小关系图" @click="zoomBy(0.85)">−</button>
            <span class="chart-zoom">{{ Math.round(zoom * 100) }}%</span>
            <button class="chart-btn" aria-label="放大关系图" @click="zoomBy(1.18)">＋</button>
            <button class="chart-btn chart-reset" @click="layoutNodes">重置布局</button>
            <button class="chart-btn chart-expand" :aria-label="chartExpanded ? '关闭放大关系图' : '放大关系图'" @click="chartExpanded = !chartExpanded">
              <Minimize2 v-if="chartExpanded" :size="14" /><Maximize2 v-else :size="14" /><span>{{ chartExpanded ? '关闭' : '放大' }}</span>
            </button>
          </div>
          <svg ref="chartSvg" viewBox="0 0 420 340" preserveAspectRatio="xMidYMid meet" role="img" @wheel.prevent="onWheel" @pointerdown="onBackgroundDown" @pointermove="onPointerMove" @pointerup="onPointerUp" @pointercancel="onPointerUp">
            <defs>
              <template v-for="(color, category) in relationColors" :key="category">
                <marker :id="`${markerId}-${category}-end`" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0 0L10 5L0 10Z" :fill="color" /></marker>
                <marker :id="`${markerId}-${category}-start`" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0 0L10 5L0 10Z" :fill="color" /></marker>
              </template>
            </defs>
            <g :transform="chartTransform">
              <g v-for="edge in chartEdgesPositioned" :key="edge.id" class="chart-edge">
                <path :d="edge.d" fill="none" :stroke="edge.color" :stroke-dasharray="edge.dash || undefined" stroke-width="1.8" :marker-start="edge.markerStart" :marker-end="edge.markerEnd" />
                <title>{{ edge.detail }}</title>
              </g>
              <g v-for="node in chartNodesPositioned" :key="node.id" class="chart-node" :class="{ center: node.id === String(assetId) }" :transform="`translate(${node.x} ${node.y})`" @pointerdown="onNodeDown($event, node)">
                <circle :r="node.id === String(assetId) ? 29 : 23" :fill="node.id === String(assetId) ? 'var(--action)' : '#ffffff'" stroke="var(--action)" stroke-width="1.6" />
                <text y="3" text-anchor="middle" :fill="node.id === String(assetId) ? '#fff' : '#23343f'">{{ clip(node.name, node.id === String(assetId) ? 5 : 4) }}</text>
                <title>{{ node.name }} · {{ node.code }} {{ node.edge ? `· ${node.edge}` : '' }}</title>
              </g>
            </g>
          </svg>
          <div class="chart-legend" aria-label="关系图例">
            <span class="legend-title">图例</span>
            <span v-for="(color, category) in relationColors" :key="category" class="legend-item">
              <i class="legend-line" :style="{ borderColor: color, borderTopStyle: category === 'dependency' ? 'dashed' : ['structure', 'other'].includes(category) ? 'dotted' : 'solid' }"></i>
              {{ relationLabels[category] }}
            </span>
            <span class="legend-divider"></span>
            <span class="legend-item"><b class="legend-arrow">→</b>出项 <small>当前 → 关联</small></span>
            <span class="legend-item"><b class="legend-arrow">←</b>入项 <small>关联 → 当前</small></span>
          </div>
          <p class="chart-hint">共 {{ chartNodes.length - 1 }} 个关联节点 · 滚轮缩放 · 拖拽空白平移 · 拖拽中心整体移动 · 拖拽普通节点单独调整</p>
        </div>
      </Teleport>
      <p v-if="!busy && chartNodes.length <= 1" class="muted relation-empty">暂无已发布关联关系</p>
      <div v-if="relationsWithConstraint.length" class="relation-cards">
        <article v-for="item in relationsWithConstraint" :key="item.relation.id" class="relation-card">
          <header>
            <button class="link relation-target" @click="selectNeighbor(item.endpoint)">{{ item.endpoint.name }}</button>
            <span class="relation-type">{{ item.endpoint.outgoing ? '出项 →' : '入项 ←' }}</span>
            <span class="chip chip-neutral">{{ relationLabels[item.category] }}</span>
            <span v-if="item.er?.cardinality" class="chip chip-info">基数 {{ item.er.cardinality }}</span>
            <span v-if="canEdit" class="relation-card-actions">
              <button type="button" class="link" @click="openEditRelation(item.relation)">编辑</button>
              <button type="button" class="link danger" @click="removeRelation(item.relation)">移除</button>
            </span>
          </header>
          <dl class="relation-fields">
            <div><dt>关系ID</dt><dd>{{ item.relationId || '—' }}</dd></div>
            <div><dt>关系名称</dt><dd>{{ item.relationName || '—' }}</dd></div>
            <div><dt>关系类型</dt><dd>{{ item.relationType || item.relation.typeName || item.relation.type || '—' }}</dd></div>
            <div><dt>关系描述</dt><dd>{{ item.description || '—' }}</dd></div>
            <div><dt>约束条件</dt><dd>{{ item.constraint || '—' }}</dd></div>
            <div><dt>业务规则</dt><dd>{{ item.rule || '—' }}</dd></div>
          </dl>
        </article>
      </div>
      <button v-if="relations.length < relationTotal" class="button load-more" :disabled="relationLoadingMore" @click="loadMoreRelations">已显示 {{ relations.length }} / {{ relationTotal }} 条，加载更多</button>
      <div v-if="erRelations.length" class="er-rel-list">
        <h5>ER 图纸补充关系（{{ erRelations.length }}）</h5>
        <ul class="compact-list">
          <li v-for="rel in displayedErRelations" :key="rel.id">
            <div>
              <strong>{{ rel.sourceName }} → {{ rel.targetName }}</strong>
              <small>{{ rel.relationName || rel.relationType }} · 基数 {{ rel.cardinality || '未知' }} <template v-if="rel.sourceRelationId"> · {{ rel.sourceRelationId }}</template></small>
              <p v-if="rel.constraintText || rel.ruleText || rel.description" class="muted constraint-note">{{ [rel.description, rel.constraintText, rel.ruleText].filter(Boolean).join('；') }}</p>
            </div>
            <span class="chip" :class="rel.confirmationState === 'UNCONFIRMED' ? 'chip-warning' : 'chip-neutral'">{{ label(rel.confirmationState) }}</span>
          </li>
        </ul>
        <button v-if="erRelations.length > erLimit" class="button load-more" @click="erLimit += 50">加载更多 ER 关系</button>
      </div>
      <div v-if="attributes.length || keys.length" class="er-attributes">
        <h5>实体属性与主外键</h5>
        <div class="table-scroll">
          <table v-if="attributes.length">
            <thead><tr><th>字段</th><th>键</th><th>类型 / 定义</th></tr></thead>
            <tbody><tr v-for="field in attributes" :key="field.id"><td>{{ field.name }}</td><td><span v-if="field.pk" class="key-tag pk">PK</span><span v-if="field.fk" class="key-tag fk">FK</span><span v-if="!field.pk && !field.fk" class="muted">—</span></td><td>{{ fieldText(field) }}</td></tr></tbody>
          </table>
        </div>
        <ul v-if="keys.length" class="compact-list key-list">
          <li v-for="key in keys" :key="key.id"><div><strong>{{ key.keyKind }} · {{ key.name }}</strong><small>{{ (key.attributes || []).join('、') }} <template v-if="key.targetAttributes?.length"> → {{ key.targetAttributes.join('、') }}</template></small></div><span class="chip chip-neutral">{{ label(key.confirmationState) }}</span></li>
        </ul>
      </div>
      <div v-if="occurrences.length" class="occurrences">
        <h5>出现在 ER 图纸</h5>
        <ul class="compact-list">
          <li v-for="(item, index) in occurrences" :key="`${item.diagramId}-${index}`">
            <RouterLink class="link" :to="{ path: `/er/diagrams/${item.diagramId}`, query: { page: item.pageNo, occurrence: item.occurrenceKey, ...(returnToEntity ? { from: 'entity', asset: returnToEntity } : {}) } }">{{ item.diagramName }} · 第 {{ item.pageNo }} 页</RouterLink>
            <span>v{{ item.diagramVersion }}</span>
          </li>
        </ul>
      </div>
    </template>
    <RelationEditorDrawer
      v-model="relationEditorOpen"
      :asset-id="assetId"
      :asset-name="assetName"
      :relation="editingRelation"
      @changed="onRelationChanged"
    />
  </section>
</template>
<style scoped>
.relation-panel { display: flex; flex-direction: column; gap: 10px; }
.relation-heading { display: flex; align-items: center; gap: 10px; justify-content: space-between; }
.relation-heading-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.relation-add { min-height: 30px; padding: 4px 10px; font-size: 12px; }
.relation-filters { display: flex; flex-wrap: wrap; gap: 8px; }
.relation-filters select { min-height: 30px; padding: 4px 8px; border: 1px solid #d7e2ed; border-radius: 7px; background: #fff; color: #486077; font: inherit; font-size: 11.5px; }
.relation-notice { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; margin: 0; padding: 8px 10px; border: 1px solid #cbe3d4; border-radius: 8px; background: #f6fbf8; color: #396d50; font-size: 12px; line-height: 1.55; }
.relation-card-actions { display: inline-flex; gap: 7px; margin-left: auto; }
.relation-card-actions .link { border: 0; background: none; padding: 0; font: inherit; font-size: 11.5px; cursor: pointer; }
.relation-card-actions .danger { color: #a33932; }
.relation-chart { border: 1px solid var(--line); border-radius: var(--radius-panel); background: #fbfcfd; padding: 4px; position: relative; }
.relation-chart > svg { width: 100%; height: 300px; display: block; cursor: grab; touch-action: none; user-select: none; }
.chart-tools { position: absolute; right: 8px; top: 8px; z-index: 2; display: flex; align-items: center; gap: 4px; background: rgba(255,255,255,.92); border: 1px solid var(--line); border-radius: 7px; padding: 2px 4px; box-shadow: 0 1px 3px rgba(0,0,0,.06); }
.chart-btn { border: 0; background: none; color: var(--ink); min-width: 24px; height: 24px; border-radius: 5px; cursor: pointer; font-size: 14px; padding: 0 5px; display: inline-flex; align-items: center; justify-content: center; }
.chart-btn svg { width: 14px; height: 14px; flex: 0 0 auto; }
.chart-btn:hover { background: var(--selected-surface); color: var(--action); }
.chart-expand { display: inline-flex; align-items: center; gap: 3px; padding: 0 7px; font-size: 11px; }
.chart-backdrop { position: fixed; inset: 0; z-index: 130; background: rgba(32, 42, 50, .42); }
.relation-chart.expanded { position: fixed; inset: 20px; z-index: 131; display: flex; flex-direction: column; padding: 8px; background: #fbfcfd; border-radius: 12px; box-shadow: var(--overlay); }
.relation-chart.expanded > svg { flex: none; width: 100%; height: calc(100vh - 120px); min-height: 420px; }
.relation-chart.expanded .chart-tools { top: 14px; right: 14px; }
.relation-chart.expanded .chart-hint { padding: 8px; }
.chart-reset { font-size: 11px; }
.chart-zoom { font-size: 11px; color: var(--muted); min-width: 38px; text-align: center; }
.chart-legend { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 12px; padding: 6px 10px; border-top: 1px solid var(--line); background: #fff; font-size: 11px; color: var(--muted); }
.legend-title { font-weight: 700; color: var(--ink); }
.legend-item { display: inline-flex; align-items: center; gap: 4px; white-space: nowrap; }
.legend-item small { color: var(--muted); font-size: 10px; }
.legend-line { display: inline-block; width: 24px; height: 0; border-top-width: 2px; border-top-style: solid; }
.legend-divider { width: 1px; height: 14px; background: var(--line); }
.legend-arrow { font-size: 14px; line-height: 1; color: var(--ink); font-weight: 700; }
.chart-hint { margin: 0; padding: 4px 8px 6px; font-size: 11px; color: var(--muted); text-align: center; }
.chart-node { cursor: grab; }
.chart-node:active { cursor: grabbing; }
.chart-node.center { cursor: move; }
.chart-node text { font-size: 9px; pointer-events: none; }
.chart-node:hover circle { stroke-width: 2.6; }
.relation-cards { display: flex; flex-direction: column; gap: 8px; }
.relation-card { border: 1px solid var(--line); border-radius: var(--radius-controls); padding: 10px; background: #fff; display: flex; flex-direction: column; gap: 5px; }
.relation-card header { display: flex; gap: 7px; align-items: center; flex-wrap: wrap; }
.relation-target { font-weight: 600; }
.relation-type { color: var(--muted); font-size: 12px; }
.relation-name { font-size: 13px; font-weight: 600; }
.relation-card p { font-size: 12px; color: var(--muted); margin: 0; }
.relation-fields { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px 14px; margin: 4px 0 0; padding-top: 8px; border-top: 1px dashed var(--line); }
.relation-fields > div { min-width: 0; }
.relation-fields dt { color: var(--muted); font-size: 10.5px; line-height: 1.5; }
.relation-fields dd { margin: 3px 0 0; color: var(--ink); font-size: 12px; line-height: 1.65; white-space: pre-wrap; overflow-wrap: anywhere; }
.constraint-list { margin: 2px 0 0; display: grid; grid-template-columns: auto 1fr; gap: 3px 8px; font-size: 12px; }
.constraint-list dt { color: var(--muted); }
.constraint-list dd { margin: 0; }
.er-rel-list h5, .er-attributes h5, .occurrences h5 { margin: 4px 0 6px; font-size: 12px; color: var(--muted); font-weight: 600; }
.constraint-note { font-size: 12px; margin: 2px 0 0; }
.key-tag { display: inline-block; font-size: 10px; padding: 1px 5px; border-radius: 4px; margin-right: 3px; font-weight: 600; }
.key-tag.pk { background: #fff2cc; color: #8a5a00; }
.key-tag.fk { background: #dbeef3; color: #1d6375; }
.er-attributes table { font-size: 12px; }
.er-attributes th, .er-attributes td { padding: 6px 8px; }
.relation-empty { font-size: 12px; margin: 0; }
.load-more { align-self: flex-start; }
</style>
