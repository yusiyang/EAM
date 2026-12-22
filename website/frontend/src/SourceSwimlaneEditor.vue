<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, Download, GitBranch, Plus, RotateCcw, Trash2 } from 'lucide-vue-next'
import type { FlowDoc, FlowEdge, FlowLane, FlowNode } from './processModel'

type NodeKind = 'task' | 'gateway' | 'start' | 'end' | 'event'

const props = defineProps<{
  initialFlow?: FlowDoc | null
  starterFlow?: FlowDoc | null
  title?: string
  active?: boolean
}>()

const emit = defineEmits<{ change: [flow: FlowDoc] }>()

interface EditorLane {
  id: string
  name: string
}

interface EditorNode {
  id: string
  name: string
  laneId: string
  type: NodeKind
}

interface EditorEdge {
  id: string
  from: string
  to: string
  label: string
}

const NODE_KIND_OPTIONS: { value: NodeKind; label: string; defaultName: string }[] = [
  { value: 'task', label: '任务', defaultName: '新任务' },
  { value: 'gateway', label: '判断（网关）', defaultName: '条件判断' },
  { value: 'start', label: '起点', defaultName: '开始' },
  { value: 'end', label: '终点', defaultName: '新终点' },
  { value: 'event', label: '事件', defaultName: '事件' },
]
const NODE_KIND_MAP = new Map(NODE_KIND_OPTIONS.map((option) => [option.value, option]))

const NODE_W = 176
const NODE_H = 56
const NODE_GAP = 36
const LANE_H = 112
const TOP = 18
const BOTTOM = 18
const LABEL_W = 128
const LEFT = LABEL_W + 28

const lanes = ref<EditorLane[]>([])
const nodes = ref<EditorNode[]>([])
const edges = ref<EditorEdge[]>([])
const selectedNodeId = ref('')
const selectedEdgeId = ref('')
const connectFromId = ref('')
const editorMessage = ref('')
const svgRef = ref<SVGSVGElement>()
const canvasWrap = ref<HTMLElement>()
const zoom = ref(1)
const dragId = ref('')
const dragPreview = ref<{ x: number; y: number; laneIndex: number; target: number } | null>(null)
const panDrag = ref<{ startX: number; startY: number; scrollLeft: number; scrollTop: number; moved: boolean } | null>(null)
let sequence = 0

function uid(prefix: string): string {
  sequence += 1
  return `${prefix}-${Date.now().toString(36)}-${sequence}`
}

function normalizeKind(value: unknown): NodeKind {
  const t = String(value || 'task').toLowerCase()
  if (t === 'start' || t === 'end' || t === 'event' || t === 'task') return t
  if (t === 'gateway' || t === 'decision') return 'gateway'
  return 'task'
}

function kindOption(kind: NodeKind) {
  return NODE_KIND_MAP.get(kind) || NODE_KIND_MAP.get('task')!
}

function loadFrom(flow: FlowDoc | null | undefined) {
  const inputLanes = Array.isArray(flow?.lanes) && flow.lanes.length
    ? flow.lanes.map((lane, index) => ({
        id: String(lane.id || uid('lane')),
        name: String(lane.name || `泳道${index + 1}`),
      }))
    : [{ id: uid('lane'), name: '主责角色' }]
  const laneIds = new Set(inputLanes.map((lane) => lane.id))
  const usedNodeIds = new Set<string>()
  const idMap = new Map<string, string>()
  const rawNodes = Array.isArray(flow?.nodes) ? flow.nodes : []
  const nextNodes: EditorNode[] = rawNodes.map((node, index) => {
    const originalId = String(node.id || uid('node'))
    let id = originalId
    while (usedNodeIds.has(id)) id = uid('node')
    if (!idMap.has(originalId)) idMap.set(originalId, id)
    usedNodeIds.add(id)
    return {
      id,
      name: String(node.name || ''),
      type: normalizeKind(node.type),
      laneId: laneIds.has(String(node.laneId)) ? String(node.laneId) : inputLanes[index % inputLanes.length].id,
    }
  })
  const usedEdgeIds = new Set<string>()
  const nextEdges: EditorEdge[] = []
  for (const raw of Array.isArray(flow?.edges) ? flow.edges : []) {
    const from = idMap.get(String(raw.from)) ?? String(raw.from)
    const to = idMap.get(String(raw.to)) ?? String(raw.to)
    if (!usedNodeIds.has(from) || !usedNodeIds.has(to) || from === to) continue
    let id = String(raw.id || uid('edge'))
    while (usedEdgeIds.has(id)) id = uid('edge')
    usedEdgeIds.add(id)
    nextEdges.push({ id, from, to, label: String(raw.label || '') })
  }
  lanes.value = inputLanes
  nodes.value = nextNodes
  edges.value = nextEdges
  selectedNodeId.value = nextNodes[0]?.id || ''
  selectedEdgeId.value = ''
  connectFromId.value = ''
  editorMessage.value = ''
  dragId.value = ''
  dragPreview.value = null
}

loadFrom(props.initialFlow)

function wrapRows(text: string, maxChars: number, maxRows: number): string[] {
  const rows: string[] = []
  const clean = text.trim()
  for (let i = 0; i < clean.length && rows.length < maxRows; i += maxChars) rows.push(clean.slice(i, i + maxChars))
  if (clean.length > maxChars * maxRows && rows.length) rows[rows.length - 1] = `${rows[rows.length - 1].slice(0, Math.max(1, maxChars - 1))}…`
  return rows.length ? rows : ['未命名']
}

interface NodeLayoutItem {
  id: string
  index: number
  laneIndex: number
  kind: NodeKind
  text: string
  rows: string[]
  slotX: number
  slotY: number
  shapeCenterX: number
  shapeCenterY: number
  shapeW: number
  shapeH: number
  centerY: number
  portLeft: number
  portRight: number
  labelX: number
  labelY: number
  labelAnchor: 'start' | 'middle'
  labelSize: number
}

const nodeLayouts = computed<NodeLayoutItem[]>(() =>
  nodes.value.map((node, index) => {
    const kind = node.type
    const laneIndex = Math.max(0, lanes.value.findIndex((lane) => lane.id === node.laneId))
    const slotX = LEFT + index * (NODE_W + NODE_GAP)
    const slotY = TOP + laneIndex * LANE_H + (LANE_H - NODE_H) / 2
    const shapeCenterX = kind === 'task' || kind === 'gateway' ? NODE_W / 2 : 27
    const shapeCenterY = NODE_H / 2
    const shapeW = kind === 'task' ? NODE_W : kind === 'gateway' ? 112 : kind === 'event' ? 32 : 36
    const shapeH = kind === 'task' ? NODE_H : kind === 'gateway' ? 50 : kind === 'event' ? 32 : 36
    const text = node.name.trim() || kindOption(kind).defaultName
    const rows = kind === 'task'
      ? wrapRows(text, 10, 2)
      : kind === 'gateway'
        ? wrapRows(text, 6, 2)
        : wrapRows(text, 10, 1)
    const labelX = kind === 'task' || kind === 'gateway' ? slotX + shapeCenterX : slotX + 51
    const labelY = kind === 'task' || kind === 'gateway'
      ? slotY + shapeCenterY + 4
      : slotY + shapeCenterY + 4
    return {
      id: node.id,
      index,
      laneIndex,
      kind,
      text,
      rows,
      slotX,
      slotY,
      shapeCenterX,
      shapeCenterY,
      shapeW,
      shapeH,
      centerY: slotY + shapeCenterY,
      portLeft: slotX + shapeCenterX - shapeW / 2,
      portRight: slotX + shapeCenterX + shapeW / 2,
      labelX,
      labelY,
      labelAnchor: kind === 'task' || kind === 'gateway' ? 'middle' : 'start',
      labelSize: kind === 'gateway' ? 10.5 : 12.5,
    }
  }),
)

const flow = computed<FlowDoc>(() => {
  const count = Math.max(1, nodeLayouts.value.length)
  const width = Math.max(960, LEFT + count * (NODE_W + NODE_GAP) - NODE_GAP + 32)
  const height = TOP + Math.max(1, lanes.value.length) * LANE_H + BOTTOM
  const laneOut: FlowLane[] = lanes.value.map((lane, index) => ({
    id: lane.id,
    name: lane.name.trim() || `泳道${index + 1}`,
    x: 0,
    y: TOP + index * LANE_H,
    w: width,
    h: LANE_H,
    labelX: 0,
    labelW: LABEL_W,
  }))
  const nodeOut: FlowNode[] = nodeLayouts.value.map((item) => ({
    id: item.id,
    type: item.kind,
    name: item.text,
    x: item.slotX + item.shapeCenterX - item.shapeW / 2,
    y: item.slotY + item.shapeCenterY - item.shapeH / 2,
    w: item.shapeW,
    h: item.shapeH,
    shape: item.kind === 'task' ? 'round' : item.kind === 'gateway' ? 'diamond' : 'circle',
    laneId: lanes.value[item.laneIndex]?.id || lanes.value[0]?.id,
  }))
  const validIds = new Set(nodeOut.map((node) => node.id))
  const edgeOut: FlowEdge[] = edges.value
    .filter((edge) => validIds.has(edge.from) && validIds.has(edge.to) && edge.from !== edge.to)
    .map((edge, index) => ({
      id: edge.id || `draw-edge-${index + 1}`,
      from: edge.from,
      to: edge.to,
      arrowEnd: true,
      type: 'sequence',
      ...(edge.label.trim() ? { label: edge.label.trim() } : {}),
    }))
  return {
    title: props.title?.trim() || '源泳道图',
    width,
    height,
    lanes: laneOut,
    nodes: nodeOut,
    edges: edgeOut,
    annotations: [],
  }
})

const edgePaths = computed(() => {
  const byId = new Map(nodeLayouts.value.map((item) => [item.id, item]))
  const result: { id: string; d: string; labelX: number; labelY: number; label: string }[] = []
  for (const edge of edges.value) {
    const from = byId.get(edge.from)
    const to = byId.get(edge.to)
    if (!from || !to) continue
    const x1 = from.portRight
    const y1 = from.centerY
    const x2 = to.portLeft
    const y2 = to.centerY
    const midX = x1 + (x2 - x1) / 2
    result.push({
      id: edge.id,
      d: `M ${x1} ${y1} H ${midX} V ${y2} H ${x2}`,
      labelX: midX,
      labelY: (y1 + y2) / 2 - 5,
      label: edge.label.trim(),
    })
  }
  return result
})

const selectedNode = computed(() => nodes.value.find((node) => node.id === selectedNodeId.value) || null)
const selectedEdge = computed(() => edges.value.find((edge) => edge.id === selectedEdgeId.value) || null)
const selectedIndex = computed(() => nodes.value.findIndex((node) => node.id === selectedNodeId.value))
const connectFromNode = computed(() => nodes.value.find((node) => node.id === connectFromId.value) || null)

function nodeName(id: string): string {
  const node = nodes.value.find((item) => item.id === id)
  return node?.name.trim() || '未命名节点'
}

function nodeFill(kind: NodeKind): string {
  if (kind === 'start') return '#e8f6ef'
  if (kind === 'end') return '#fdeeee'
  if (kind === 'gateway') return '#fff5dc'
  if (kind === 'event') return '#eef2f8'
  return '#ffffff'
}

function nodeStroke(kind: NodeKind): string {
  if (kind === 'start') return '#2e9d6c'
  if (kind === 'end') return '#c9493f'
  if (kind === 'gateway') return '#c8a24a'
  if (kind === 'event') return '#8fa2b8'
  return '#9fb2c8'
}

function selectNode(id: string) {
  selectedNodeId.value = id
  selectedEdgeId.value = ''
  connectFromId.value = ''
  editorMessage.value = ''
}

function selectEdge(id: string) {
  selectedEdgeId.value = id
  selectedNodeId.value = ''
  connectFromId.value = ''
  editorMessage.value = ''
}

function addLane() {
  lanes.value.push({ id: uid('lane'), name: `新泳道${lanes.value.length + 1}` })
}

function removeLane(id: string) {
  if (lanes.value.length <= 1) return
  const fallback = lanes.value.find((lane) => lane.id !== id)?.id || ''
  lanes.value = lanes.value.filter((lane) => lane.id !== id)
  for (const node of nodes.value) if (node.laneId === id) node.laneId = fallback
}

function addNode(kind: NodeKind) {
  const laneId = selectedNode.value?.laneId || lanes.value[0]?.id
  if (!laneId) return
  const node: EditorNode = { id: uid('node'), name: kindOption(kind).defaultName, laneId, type: kind }
  nodes.value.push(node)
  selectedNodeId.value = node.id
  selectedEdgeId.value = ''
  connectFromId.value = ''
  editorMessage.value = ''
}

function insertNodeBeforeSelected(kind: NodeKind) {
  const laneId = selectedNode.value?.laneId || lanes.value[0]?.id
  if (!laneId) return
  const index = selectedIndex.value >= 0 ? selectedIndex.value : nodes.value.length
  const node: EditorNode = { id: uid('node'), name: kindOption(kind).defaultName, laneId, type: kind }
  const next = [...nodes.value]
  next.splice(index, 0, node)
  nodes.value = next
  selectedNodeId.value = node.id
  selectedEdgeId.value = ''
  connectFromId.value = ''
  editorMessage.value = ''
}

function removeNode(id: string) {
  const index = nodes.value.findIndex((node) => node.id === id)
  if (index < 0) return
  nodes.value = nodes.value.filter((node) => node.id !== id)
  edges.value = edges.value.filter((edge) => edge.from !== id && edge.to !== id)
  if (connectFromId.value === id) connectFromId.value = ''
  if (selectedNodeId.value === id) selectedNodeId.value = nodes.value[Math.min(index, nodes.value.length - 1)]?.id || ''
  if (selectedEdgeId.value && !edges.value.some((edge) => edge.id === selectedEdgeId.value)) selectedEdgeId.value = ''
}

function removeEdge(id: string) {
  edges.value = edges.value.filter((edge) => edge.id !== id)
  if (selectedEdgeId.value === id) selectedEdgeId.value = ''
}

function deleteSelection() {
  if (selectedEdgeId.value) removeEdge(selectedEdgeId.value)
  else if (selectedNodeId.value) removeNode(selectedNodeId.value)
}

function moveSelected(offset: number) {
  const index = selectedIndex.value
  const target = index + offset
  if (index < 0 || target < 0 || target >= nodes.value.length) return
  const next = [...nodes.value]
  ;[next[index], next[target]] = [next[target], next[index]]
  nodes.value = next
}

function beginConnect() {
  if (!selectedNodeId.value) return
  connectFromId.value = selectedNodeId.value
  selectedEdgeId.value = ''
  editorMessage.value = ''
}

function cancelConnect() {
  connectFromId.value = ''
  editorMessage.value = ''
}

function addEdge(fromId: string, toId: string) {
  if (fromId === toId) return
  if (edges.value.some((edge) => edge.from === fromId && edge.to === toId)) {
    connectFromId.value = ''
    editorMessage.value = '这两个节点之间已有同向连线，已取消本次连线。'
    return
  }
  const edge: EditorEdge = { id: uid('edge'), from: fromId, to: toId, label: '' }
  edges.value = [...edges.value, edge]
  connectFromId.value = ''
  selectedNodeId.value = ''
  selectedEdgeId.value = edge.id
  editorMessage.value = ''
}

function loadStarter() {
  if (props.starterFlow) {
    loadFrom(props.starterFlow)
    void nextTick(fitWidthIfNeeded)
  }
}

function clearAll() {
  loadFrom(null)
  void nextTick(() => { zoom.value = 1 })
}

function setZoom(value: number) {
  zoom.value = Math.max(0.2, Math.min(2.5, Math.round(value * 100) / 100))
}

function fitWidth() {
  const wrap = canvasWrap.value
  if (!wrap) return
  setZoom((wrap.clientWidth - 28) / flow.value.width)
}

function fitWidthIfNeeded() {
  const wrap = canvasWrap.value
  if (wrap && flow.value.width * zoom.value > wrap.clientWidth - 28) fitWidth()
}

function nodeTransform(id: string): string {
  const item = nodeLayouts.value.find((node) => node.id === id)
  if (!item) return ''
  if (dragId.value === id && dragPreview.value) {
    return `translate(${dragPreview.value.x - item.shapeCenterX} ${dragPreview.value.y - item.shapeCenterY})`
  }
  return `translate(${item.slotX} ${item.slotY})`
}

function onNodePointerDown(id: string, event: PointerEvent) {
  if (event.button !== 0 && event.pointerType === 'mouse') return
  if (connectFromId.value) {
    if (connectFromId.value !== id) addEdge(connectFromId.value, id)
    else editorMessage.value = '请点击另一个节点作为连线目标。'
    event.preventDefault()
    return
  }
  selectedNodeId.value = id
  selectedEdgeId.value = ''
  editorMessage.value = ''
  dragId.value = id
  dragPreview.value = null
  try {
    ;(event.currentTarget as Element).setPointerCapture(event.pointerId)
  } catch {
    // Pointer capture is an enhancement only.
  }
  event.preventDefault()
}

function onPointerMove(event: PointerEvent) {
  if (!dragId.value || !svgRef.value) return
  const wrap = canvasWrap.value
  if (wrap) {
    const view = wrap.getBoundingClientRect()
    const edge = 44
    if (event.clientX < view.left + edge) wrap.scrollLeft = Math.max(0, wrap.scrollLeft - 18)
    else if (event.clientX > view.right - edge) wrap.scrollLeft += 18
    if (event.clientY < view.top + edge) wrap.scrollTop = Math.max(0, wrap.scrollTop - 14)
    else if (event.clientY > view.bottom - edge) wrap.scrollTop += 14
  }
  const rect = svgRef.value.getBoundingClientRect()
  const scale = flow.value.width ? rect.width / flow.value.width : 1
  const x = (event.clientX - rect.left) / scale
  const y = (event.clientY - rect.top) / scale
  const preview = {
    x,
    y,
    laneIndex: Math.max(0, Math.min(lanes.value.length - 1, Math.floor((y - TOP) / LANE_H))),
    target: Math.max(0, Math.min(nodes.value.length - 1, Math.floor((x - LEFT + NODE_GAP / 2) / (NODE_W + NODE_GAP)))),
  }
  // 拖过相邻节点的中线时立即重排，其他节点实时让位，形成“挤进去”的效果。
  const currentIndex = nodes.value.findIndex((node) => node.id === dragId.value)
  if (currentIndex >= 0 && preview.target !== currentIndex) {
    const next = [...nodes.value]
    const [moved] = next.splice(currentIndex, 1)
    next.splice(Math.max(0, Math.min(next.length, preview.target)), 0, moved)
    nodes.value = next
  }
  dragPreview.value = preview
}

function onPointerUp() {
  const id = dragId.value
  const preview = dragPreview.value
  dragId.value = ''
  dragPreview.value = null
  if (!id || !preview) return
  const fromIndex = nodes.value.findIndex((node) => node.id === id)
  if (fromIndex < 0) return
  const moved: EditorNode = { ...nodes.value[fromIndex], laneId: lanes.value[preview.laneIndex]?.id || nodes.value[fromIndex].laneId }
  const next = nodes.value.filter((node) => node.id !== id)
  next.splice(Math.max(0, Math.min(next.length, preview.target)), 0, moved)
  if (moved.laneId !== nodes.value[fromIndex].laneId || preview.target !== fromIndex) nodes.value = next
}

function onWheelZoom(event: WheelEvent) {
  const wrap = canvasWrap.value
  if (!wrap) return
  event.preventDefault()
  const rect = wrap.getBoundingClientRect()
  const px = event.clientX - rect.left
  const py = event.clientY - rect.top
  const oldZoom = zoom.value
  const contentX = (wrap.scrollLeft + px) / oldZoom
  const contentY = (wrap.scrollTop + py) / oldZoom
  const factor = Math.max(0.8, Math.min(1.25, Math.exp(-event.deltaY * 0.0015)))
  const nextZoom = Math.max(0.2, Math.min(2.5, Math.round(oldZoom * factor * 100) / 100))
  if (nextZoom === oldZoom) return
  zoom.value = nextZoom
  void nextTick(() => {
    const target = canvasWrap.value
    if (!target) return
    target.scrollLeft = Math.max(0, contentX * nextZoom - px)
    target.scrollTop = Math.max(0, contentY * nextZoom - py)
  })
}

function onCanvasPointerDown(event: PointerEvent) {
  if (event.button !== 0 && event.pointerType === 'mouse') return
  const wrap = canvasWrap.value
  if (!wrap) return
  panDrag.value = {
    startX: event.clientX,
    startY: event.clientY,
    scrollLeft: wrap.scrollLeft,
    scrollTop: wrap.scrollTop,
    moved: false,
  }
  try {
    wrap.setPointerCapture(event.pointerId)
  } catch {
    // Pointer capture is an enhancement only.
  }
  event.preventDefault()
}

function onCanvasPointerMove(event: PointerEvent) {
  const pan = panDrag.value
  if (pan && canvasWrap.value) {
    const dx = event.clientX - pan.startX
    const dy = event.clientY - pan.startY
    if (Math.abs(dx) + Math.abs(dy) > 2) pan.moved = true
    canvasWrap.value.scrollLeft = pan.scrollLeft - dx
    canvasWrap.value.scrollTop = pan.scrollTop - dy
    return
  }
  onPointerMove(event)
}

function onCanvasPointerUp() {
  if (panDrag.value) {
    panDrag.value = null
    return
  }
  onPointerUp()
}

function exportJson() {
  const payload = {
    format: 'eam-source-swimlane',
    version: 1,
    title: props.title || '',
    flow: flow.value,
  }
  const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `${(props.title || '源泳道图').replace(/[\\/:*?"<>|]+/g, '_')}.json`
  link.click()
  URL.revokeObjectURL(url)
}

function isTypingTarget(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null
  if (!el) return false
  return el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT' || el.isContentEditable
}

function onKeydown(event: KeyboardEvent) {
  if (!props.active) return
  if (event.key === 'Escape' && connectFromId.value) {
    event.preventDefault()
    event.stopPropagation()
    cancelConnect()
    return
  }
  if ((event.key === 'Delete' || event.key === 'Backspace') && !isTypingTarget(event.target)) {
    if (selectedNodeId.value || selectedEdgeId.value) {
      event.preventDefault()
      event.stopPropagation()
      deleteSelection()
    }
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown, true)
  void nextTick(fitWidthIfNeeded)
})
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown, true))

watch([lanes, nodes, edges], () => emit('change', flow.value), { deep: true })
</script>

<template>
  <div class="swe">
    <div class="swe-toolbar">
      <span class="swe-tool-label" title="添加到所有节点末尾">末尾添加</span>
      <button type="button" class="swe-palette" title="添加任务节点" @click="addNode('task')"><Plus :size="13" />任务</button>
      <button type="button" class="swe-palette" title="添加判断（网关）节点" @click="addNode('gateway')"><Plus :size="13" />判断</button>
      <button type="button" class="swe-palette is-start" title="添加起点" @click="addNode('start')"><Plus :size="13" />起点</button>
      <button type="button" class="swe-palette is-end" title="添加终点" @click="addNode('end')"><Plus :size="13" />终点</button>
      <span class="swe-tool-sep" aria-hidden="true"></span>
      <button type="button" class="button" @click="addLane"><Plus :size="14" />添加泳道</button>
      <button type="button" class="button" :disabled="!starterFlow" @click="loadStarter"><RotateCcw :size="14" />载入结构泳道图</button>
      <button type="button" class="button" :disabled="!selectedNodeId && !selectedEdgeId" title="删除选中的节点或连线（Delete）" @click="deleteSelection">
        <Trash2 :size="14" />删除选中
      </button>
      <button type="button" class="button" @click="clearAll">清空</button>
      <button type="button" class="button" @click="exportJson"><Download :size="14" />导出 JSON</button>
      <span class="swe-zoom" role="group" aria-label="画布缩放">
        <button type="button" title="缩小画布" aria-label="缩小画布" @click="setZoom(zoom - 0.1)">−</button>
        <b>{{ Math.round(zoom * 100) }}%</b>
        <button type="button" title="放大画布" aria-label="放大画布" @click="setZoom(zoom + 0.1)">＋</button>
        <button type="button" class="swe-zoom-fit" @click="fitWidth">适应宽度</button>
      </span>
      <span class="swe-count">{{ lanes.length }} 条泳道 · {{ nodes.length }} 个节点 · {{ edges.length }} 条连线</span>
    </div>
    <div v-if="connectFromId" class="swe-connect-banner" role="status">
      <GitBranch :size="14" aria-hidden="true" />
      <span>正在从「{{ nodeName(connectFromId) }}」连线：点击画布中的目标节点完成</span>
      <button type="button" class="link" @click="cancelConnect">取消连线（Esc）</button>
    </div>
    <p v-if="editorMessage" class="swe-message" role="status">{{ editorMessage }}</p>
    <div class="swe-body">
      <div
        ref="canvasWrap"
        class="swe-canvas-wrap"
        :class="{ 'is-panning': !!panDrag }"
        title="滚轮缩放 · 在空白处按住拖动可平移画布"
        @wheel.prevent="onWheelZoom"
        @pointerdown="onCanvasPointerDown"
        @pointermove="onCanvasPointerMove"
        @pointerup="onCanvasPointerUp"
        @pointercancel="onCanvasPointerUp"
      >
        <svg
          ref="svgRef"
          class="swe-canvas"
          :class="{ 'is-connecting': !!connectFromId }"
          :width="flow.width"
          :height="flow.height"
          :style="{ width: `${flow.width * zoom}px`, height: `${flow.height * zoom}px` }"
          :viewBox="`0 0 ${flow.width} ${flow.height}`"
          role="img"
          aria-label="直接绘制源泳道图"
        >
          <defs>
            <marker id="swe-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
              <path d="M0 0 L10 5 L0 10 Z" fill="#65758b" />
            </marker>
            <marker id="swe-arrow-selected" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
              <path d="M0 0 L10 5 L0 10 Z" fill="#c95a16" />
            </marker>
          </defs>
          <rect x="0" y="0" :width="flow.width" :height="flow.height" fill="#ffffff" />
          <g v-for="(lane, laneIndex) in flow.lanes" :key="lane.id">
            <rect
              :x="0"
              :y="lane.y"
              :width="lane.w"
              :height="lane.h"
              :fill="laneIndex % 2 ? '#fbfcfe' : '#f7f9fc'"
              stroke="#dbe3ed"
              stroke-width="1"
            />
            <rect :x="0" :y="lane.y" :width="LABEL_W" :height="lane.h" fill="#eaf0f7" stroke="#dbe3ed" stroke-width="1" />
            <text :x="LABEL_W / 2" :y="lane.y + lane.h / 2 + 4" text-anchor="middle" font-size="12.5" font-weight="700" fill="#334155">
              {{ lane.name.length > 8 ? `${lane.name.slice(0, 7)}…` : lane.name }}
            </text>
          </g>
          <g v-for="edge in edgePaths" :key="`line-${edge.id}`">
            <path
              :d="edge.d"
              fill="none"
              :stroke="edge.id === selectedEdgeId ? '#c95a16' : '#65758b'"
              :stroke-width="edge.id === selectedEdgeId ? 2.2 : 1.5"
              :marker-end="edge.id === selectedEdgeId ? 'url(#swe-arrow-selected)' : 'url(#swe-arrow)'"
              pointer-events="none"
            />
            <text
              v-if="edge.label"
              :x="edge.labelX"
              :y="edge.labelY"
              text-anchor="middle"
              font-size="10.5"
              fill="#4d6079"
              pointer-events="none"
            >{{ edge.label }}</text>
            <path :d="edge.d" class="swe-edge-hit" @pointerdown.stop="selectEdge(edge.id)" />
          </g>
          <g
            v-for="item in nodeLayouts"
            :key="item.id"
            class="swe-node"
            :class="[
              `kind-${item.kind}`,
              { 'is-selected': item.id === selectedNodeId, 'is-dragging': item.id === dragId, 'is-connect-target': !!connectFromId },
            ]"
            :transform="nodeTransform(item.id)"
            @pointerdown.stop="onNodePointerDown(item.id, $event)"
          >
            <rect class="swe-node-hit" x="0" y="0" :width="NODE_W" :height="NODE_H" fill="transparent" pointer-events="all" />
            <rect
              v-if="item.kind === 'task'"
              :width="item.shapeW"
              :height="item.shapeH"
              rx="10"
              :fill="nodeFill(item.kind)"
              :stroke="nodeStroke(item.kind)"
              :stroke-width="item.id === selectedNodeId ? 2 : 1.4"
            />
            <polygon
              v-else-if="item.kind === 'gateway'"
              :points="`${item.shapeCenterX},${item.shapeCenterY - item.shapeH / 2} ${item.shapeCenterX + item.shapeW / 2},${item.shapeCenterY} ${item.shapeCenterX},${item.shapeCenterY + item.shapeH / 2} ${item.shapeCenterX - item.shapeW / 2},${item.shapeCenterY}`"
              :fill="nodeFill(item.kind)"
              :stroke="nodeStroke(item.kind)"
              :stroke-width="item.id === selectedNodeId ? 2 : 1.4"
            />
            <circle
              v-else
              :cx="item.shapeCenterX"
              :cy="item.shapeCenterY"
              :r="item.shapeW / 2"
              :fill="nodeFill(item.kind)"
              :stroke="nodeStroke(item.kind)"
              :stroke-width="item.id === selectedNodeId ? 2.4 : 1.6"
            />
            <text
              v-for="(row, i) in item.rows"
              :key="`${item.id}-row-${i}`"
              :x="item.kind === 'task' || item.kind === 'gateway' ? item.shapeCenterX : item.shapeCenterX + item.shapeW / 2 + 9"
              :y="item.kind === 'task' || item.kind === 'gateway' ? item.shapeCenterY + 4 + (i - (item.rows.length - 1) / 2) * 15 : item.shapeCenterY + 4"
              :text-anchor="item.labelAnchor"
              :font-size="item.labelSize"
              :font-weight="item.id === selectedNodeId ? 700 : 500"
              :fill="item.kind === 'start' ? '#246347' : item.kind === 'end' ? '#8a3333' : '#243142'"
            >
              {{ row }}
            </text>
          </g>
        </svg>
      </div>
      <aside class="swe-side">
        <div class="swe-side-block">
          <div class="swe-side-head"><strong>泳道</strong><button type="button" class="link" @click="addLane">＋添加</button></div>
          <div class="swe-lane-list">
            <div v-for="(lane, index) in lanes" :key="lane.id" class="swe-lane-row">
              <span class="swe-lane-dot" :style="{ background: index % 2 ? '#9db4d1' : '#d8a36d' }" aria-hidden="true"></span>
              <input v-model="lane.name" maxlength="40" :aria-label="`泳道${index + 1}名称`" />
              <button type="button" class="swe-icon-btn" :disabled="lanes.length <= 1" :aria-label="`删除泳道 ${lane.name}`" title="删除泳道" @click="removeLane(lane.id)">
                <Trash2 :size="13" />
              </button>
            </div>
          </div>
        </div>
        <div class="swe-side-block">
          <div class="swe-side-head"><strong>节点与连线</strong></div>
          <div class="swe-step-list">
            <button
              v-for="(node, index) in nodes"
              :key="node.id"
              type="button"
              class="swe-step-item"
              :class="{ 'is-selected': node.id === selectedNodeId }"
              @click="selectNode(node.id)"
            >
              <em :class="`kind-${node.type}`">{{ kindOption(node.type).label.slice(0, 1) }}</em>
              <span>{{ node.name.trim() || kindOption(node.type).defaultName }}</span>
              <small>{{ index + 1 }}</small>
            </button>
            <p v-if="!nodes.length" class="swe-empty">暂无节点。可从上方工具栏添加任务、判断、起点或终点；也可先载入结构泳道图作为底稿。</p>
            <template v-if="edges.length">
              <div class="swe-subhead">连线（{{ edges.length }}）</div>
              <button
                v-for="edge in edges"
                :key="edge.id"
                type="button"
                class="swe-step-item swe-edge-item"
                :class="{ 'is-selected': edge.id === selectedEdgeId }"
                @click="selectEdge(edge.id)"
              >
                <GitBranch :size="12" aria-hidden="true" />
                <span>{{ nodeName(edge.from) }} → {{ nodeName(edge.to) }}</span>
              </button>
            </template>
          </div>
        </div>
        <div v-if="selectedNode" class="swe-side-block">
          <div class="swe-side-head"><strong>选中节点</strong><span class="swe-muted">{{ kindOption(selectedNode.type).label }}</span></div>
          <div class="swe-insert-block">
            <span class="swe-insert-label">向左插入新节点（新增一列，后方节点全部右移）</span>
            <div class="swe-move-row">
              <button
                v-for="option in NODE_KIND_OPTIONS.slice(0, 4)"
                :key="`insert-before-${option.value}`"
                type="button"
                class="button swe-insert-btn"
                :title="`在「${selectedNode.name || kindOption(selectedNode.type).defaultName}」左侧插入${option.label}，新节点独占一列并把已有后续节点右移`"
                @click="insertNodeBeforeSelected(option.value)"
              >＋ {{ option.value === 'gateway' ? '判断' : option.label }}</button>
            </div>
          </div>
          <label class="swe-field">
            <span>节点名称</span>
            <input v-model="selectedNode.name" maxlength="40" placeholder="输入节点名称" />
          </label>
          <label class="swe-field">
            <span>节点类型</span>
            <select v-model="selectedNode.type">
              <option v-for="option in NODE_KIND_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</option>
            </select>
          </label>
          <label class="swe-field">
            <span>所属泳道</span>
            <select v-model="selectedNode.laneId">
              <option v-for="(lane, index) in lanes" :key="lane.id" :value="lane.id">{{ lane.name.trim() || `泳道${index + 1}` }}</option>
            </select>
          </label>
          <div class="swe-move-row">
            <button type="button" class="button" :disabled="selectedIndex <= 0" @click="moveSelected(-1)"><ArrowLeft :size="13" />左移</button>
            <button type="button" class="button" :disabled="selectedIndex >= nodes.length - 1" @click="moveSelected(1)">右移<ArrowRight :size="13" /></button>
            <button type="button" class="button" :disabled="!selectedNode" @click="beginConnect"><GitBranch :size="13" />连线</button>
            <button type="button" class="button swe-danger" @click="deleteSelection"><Trash2 :size="13" />删除</button>
          </div>
        </div>
        <div v-else-if="selectedEdge" class="swe-side-block">
          <div class="swe-side-head"><strong>选中连线</strong><span class="swe-muted">连线</span></div>
          <p class="swe-edge-info">{{ nodeName(selectedEdge.from) }} → {{ nodeName(selectedEdge.to) }}</p>
          <label class="swe-field">
            <span>连线标签（可留空）</span>
            <input v-model="selectedEdge.label" maxlength="40" placeholder="如：是 / 否 / 条件" />
          </label>
          <div class="swe-move-row">
            <button type="button" class="button swe-danger" @click="deleteSelection"><Trash2 :size="13" />删除连线</button>
          </div>
        </div>
        <p class="swe-tip">滚轮缩放画布；在空白处按住拖动可平移画布。选中节点后可在属性面板「向左插入新节点」，或直接把节点拖到其他节点左侧，后续节点会自动右移让位。选中节点后点「连线」，再点画布中的目标节点即可创建连线；选中节点或连线可按 Delete 删除。拖动节点可调整所属泳道和顺序；“载入结构泳道图”会重置当前绘制内容。</p>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.swe { display: grid; gap: 8px; min-width: 0; }
.swe-toolbar { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.swe-tool-label { color: var(--muted); font-size: 11.5px; }
.swe-toolbar .button { min-height: 30px; padding: 4px 9px; font-size: 12px; }
.swe-tool-sep { width: 1px; height: 20px; margin: 0 2px; background: #dbe3ee; }
.swe-zoom { display: inline-flex; align-items: center; gap: 1px; height: 28px; padding: 0 5px; border: 1px solid #d6e0ec; border-radius: 6px; color: #53657c; font-size: 11.5px; }
.swe-zoom button { display: inline-grid; place-items: center; min-width: 21px; height: 21px; padding: 0 4px; border: 0; border-radius: 4px; background: none; color: #53657c; font: inherit; font-size: 13px; cursor: pointer; }
.swe-zoom button:hover { background: #eef4fb; color: #2f5c8a; }
.swe-zoom b { min-width: 36px; text-align: center; font-weight: 600; font-variant-numeric: tabular-nums; }
.swe-zoom .swe-zoom-fit { width: auto; padding: 0 6px; font-size: 11px; }
.swe-palette { display: inline-flex; align-items: center; gap: 2px; min-height: 30px; padding: 4px 8px; border: 1px solid #d6e0ec; border-radius: 6px; background: #fff; color: #3d4f64; font: inherit; font-size: 12px; font-weight: 600; cursor: pointer; }
.swe-palette:hover { border-color: #e0a26c; background: #fff8f1; color: #9b4a12; }
.swe-palette.is-start { border-color: #bfe0d1; color: #256749; }
.swe-palette.is-end { border-color: #efc5c5; color: #8f3333; }
.swe-count { margin-left: auto; color: var(--muted); font-size: 12px; font-variant-numeric: tabular-nums; }
.swe-connect-banner { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; padding: 6px 10px; border: 1px solid #bfd9f0; border-radius: 7px; background: #f1f8ff; color: #2c5d8d; font-size: 12px; }
.swe-connect-banner .link { font-size: 12px; }
.swe-message { margin: 0; padding: 5px 9px; border: 1px solid #e5d2a6; border-radius: 6px; background: #fffaf0; color: #72591f; font-size: 12px; }
.swe-body { display: grid; grid-template-columns: minmax(0, 1fr) 256px; gap: 12px; min-width: 0; align-items: start; }
.swe-canvas-wrap { border: 1px solid var(--line); border-radius: 10px; overflow: auto; max-height: calc(100vh - 300px); background: #fff; min-width: 0; cursor: grab; }
.swe-canvas-wrap.is-panning { cursor: grabbing; }
.swe-canvas-wrap.is-panning .swe-node { cursor: grabbing; }
.swe-canvas { display: block; touch-action: none; user-select: none; font-family: var(--font-sans); }
.swe-canvas.is-connecting .swe-node { cursor: crosshair; }
.swe-node { cursor: grab; }
.swe-node.is-selected { filter: drop-shadow(0 0 3px rgba(201, 90, 22, 0.42)); }
.swe-node.is-dragging { cursor: grabbing; opacity: .82; }
.swe-edge-hit { fill: none; stroke: transparent; stroke-width: 14; cursor: pointer; pointer-events: stroke; }
.swe-side { display: grid; gap: 10px; align-content: start; min-width: 0; max-height: calc(100vh - 280px); overflow: auto; padding-right: 2px; }
.swe-side-block { display: grid; gap: 7px; padding: 9px; border: 1px solid var(--line); border-radius: 9px; background: #fbfcfe; min-width: 0; }
.swe-side-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: 12.5px; }
.swe-side-head .link { font-size: 12px; }
.swe-lane-list, .swe-step-list { display: grid; gap: 5px; max-height: 172px; overflow: auto; }
.swe-lane-row { display: flex; align-items: center; gap: 5px; min-width: 0; }
.swe-lane-dot { flex: none; width: 8px; height: 8px; border-radius: 50%; }
.swe-lane-row input { flex: 1; min-width: 0; height: 27px; padding: 2px 6px; border: 1px solid #dbe2eb; border-radius: 5px; font-size: 12.5px; }
.swe-icon-btn { flex: none; display: inline-grid; place-items: center; width: 24px; height: 24px; border: 0; border-radius: 4px; background: none; color: #8a95a5; cursor: pointer; padding: 0; }
.swe-icon-btn:hover:not(:disabled) { background: #fdeaea; color: #b00000; }
.swe-icon-btn:disabled { opacity: .3; cursor: default; }
.swe-step-item { display: flex; align-items: center; gap: 7px; width: 100%; min-height: 28px; padding: 3px 6px; border: 1px solid transparent; border-radius: 5px; background: none; font: inherit; font-size: 12.5px; text-align: left; color: #39485a; cursor: pointer; }
.swe-step-item:hover { background: #f1f5fa; }
.swe-step-item.is-selected { background: #fff3e8; border-color: #efc4a3; color: #a53f08; font-weight: 600; }
.swe-step-item em { flex: none; display: inline-grid; place-items: center; width: 21px; height: 21px; border-radius: 50%; background: #e8eef6; font-style: normal; font-size: 10.5px; color: #52657d; }
.swe-step-item em.kind-task { border-radius: 4px; background: #e6eef8; color: #365a83; }
.swe-step-item em.kind-gateway { border-radius: 3px; background: #fff1cf; color: #8a620b; }
.swe-step-item em.kind-start { background: #dff3e9; color: #23623f; }
.swe-step-item em.kind-end { background: #fbe0e0; color: #8c2e2e; }
.swe-step-item > span { min-width: 0; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.swe-step-item small { flex: none; color: #97a2b1; font-size: 11px; font-variant-numeric: tabular-nums; }
.swe-edge-item svg { flex: none; color: #7790ae; }
.swe-subhead { margin-top: 4px; color: #7c8a9c; font-size: 11.5px; font-weight: 600; }
.swe-edge-info { margin: 0; color: #52657d; font-size: 12px; line-height: 1.6; }
.swe-empty { margin: 0; padding: 4px 2px; color: var(--muted); font-size: 12px; line-height: 1.7; }
.swe-field { display: grid; gap: 3px; font-size: 12px; color: #667487; }
.swe-field input, .swe-field select { width: 100%; min-height: 29px; padding: 3px 7px; border: 1px solid #dbe2eb; border-radius: 5px; background: #fff; font-size: 12.5px; color: #2e3a49; }
.swe-move-row { display: flex; flex-wrap: wrap; gap: 5px; }
.swe-move-row .button { min-height: 27px; padding: 3px 7px; font-size: 12px; }
.swe-insert-block { display: grid; gap: 5px; padding: 6px 7px; border: 1px dashed #cfdce9; border-radius: 6px; background: #f5f9fd; }
.swe-insert-label { color: #587693; font-size: 11px; line-height: 1.55; }
.swe-insert-btn { border-color: #c8d8e8; background: #fff; color: #365c82; }
.swe-danger { color: #a42a2a; }
.swe-muted { color: var(--muted); font-size: 11.5px; }
.swe-tip { margin: 0; color: #7f8b9d; font-size: 11.5px; line-height: 1.7; }
@media (max-width: 960px) {
  .swe-body { grid-template-columns: minmax(0, 1fr); }
  .swe-side { max-height: none; }
  .swe-canvas-wrap { max-height: 48vh; }
}
</style>
