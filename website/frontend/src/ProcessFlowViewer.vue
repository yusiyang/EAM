<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import {
  Download,
  Info,
  Map as MapIcon,
  Maximize2,
  MessageSquareText,
  Minimize2,
  Pencil,
  Plus,
  RefreshCw,
  RotateCcw,
  Scan,
  Trash2,
} from 'lucide-vue-next'
import { download } from './api'
import type { FlowDoc, FlowLane, FlowNode, ProcessDiagram } from './processModel'
import { validateSourceDiagramFlow } from './sourceDiagramValidation'
import {
  buildEdgePathD,
  computeFlowScene,
  FLOW_FONT_STACK,
  FLOW_SIZES,
  FLOW_TOKENS,
  flowPortPoint,
  probeFlowEdgeAnchor,
  simplifyOrtho,
  type BranchLabelView,
  type FlowEdgeManual,
  type FlowEdgeView,
  type FlowLaneView,
  type FlowLegendItem,
  type FlowManual,
  type FlowNodeManual,
  type FlowNodeView,
  type FlowSlotProbe,
  type LabelSide,
  type Pt,
  type Side,
} from './flowLayout'

const props = withDefaults(defineProps<{
  diagrams: ProcessDiagram[]
  title?: string
  notice?: string
  emptyText?: string
}>(), {
  title: '',
  notice: '',
  emptyText: '当前流程尚无可展示的源资料流程图。',
})

const emit = defineEmits<{
  'node-click': [payload: { node: FlowNode; diagram: ProcessDiagram | null; lane: FlowLane | null }]
}>()

const selectedId = ref('')
const selectedNodeId = ref('')
const activeLaneId = ref('')
const expanded = ref(false)
const zoom = ref(1)
const panX = ref(0)
const panY = ref(0)
const dragging = ref(false)
const fitMode = ref<'width' | 'page' | 'free'>('width')
const showAnnotations = ref(true)
const showMinimap = ref(true)
const size = ref({ width: 0, height: 0 })
const wrapRef = ref<HTMLElement | null>(null)
const minimapBoxRef = ref<HTMLElement | null>(null)
const svgRef = ref<SVGSVGElement | null>(null)
const markerId = useId()
const exportBusy = ref('')
const exportError = ref('')

/* ---------- 手动编辑：仅本机展示层（localStorage 按图 id 持久化，不改模型数据） ---------- */
const EDIT_STORE_KEY = 'eam.process.flow.edits.v1'
type EditMode = 'structured' | 'free'
type NodeCreateKind = 'task' | 'gateway' | 'start' | 'end'

interface DiagramEdit {
  /** 拓扑/文字/增删改动后的流程图副本（缺省沿用原始 flow） */
  doc?: FlowDoc
  /** 布局引擎手动覆盖（节点圆心 / 事件名称 / 连线端口 / 手折线） */
  manual?: FlowManual
}

type FlowDragState =
  | {
      kind: 'node'
      pointerId: number
      id: string
      startClientX: number
      startClientY: number
      grabX: number
      grabY: number
      origCx: number
      origCy: number
      cx: number
      cy: number
      /** 未吸附的节点中心横坐标，用于判断在目标泳道节点序列中的插入位置。 */
      pointerX: number
      moved: boolean
      laneId: string
    }
  | {
      kind: 'label'
      pointerId: number
      id: string
      startClientX: number
      startClientY: number
      grabX: number
      grabY: number
      dx: number
      dy: number
      moved: boolean
      snappedSide: LabelSide | null
    }
  | {
      kind: 'link'
      pointerId: number
      fromId: string
      fromSide: Side
      cursor: Pt
      toId: string
      toSide: Side | null
      fromAnchor: Pt
      fromPerp: number | null
      fromSlots: FlowSlotProbe['slots']
      toAnchor: Pt | null
      toPerp: number | null
      toSlots: FlowSlotProbe['slots']
    }
  | {
      kind: 'seg'
      pointerId: number
      edgeId: string
      segIndex: number
      horizontal: boolean
      grab: number
      startClientX: number
      startClientY: number
      pts: Pt[]
      moved: boolean
    }

function loadEdits(): Record<string, DiagramEdit> {
  if (typeof localStorage === 'undefined') return {}
  try {
    const raw = localStorage.getItem(EDIT_STORE_KEY)
    if (!raw) return {}
    const parsed = JSON.parse(raw) as unknown
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {}
    return parsed as Record<string, DiagramEdit>
  } catch {
    return {}
  }
}

function saveEdits() {
  if (typeof localStorage === 'undefined') return
  try {
    if (Object.keys(edits.value).length) localStorage.setItem(EDIT_STORE_KEY, JSON.stringify(edits.value))
    else localStorage.removeItem(EDIT_STORE_KEY)
  } catch {
    /* 存储不可用时编辑仅在本页生效 */
  }
}

const edits = ref<Record<string, DiagramEdit>>(loadEdits())
const editOn = ref(false)
const editMode = ref<EditMode>('structured')
const editSel = ref<{ kind: 'node' | 'edge'; id: string } | null>(null)
const editValidationNotice = ref('')
let editSessionSnapshot: Record<string, DiagramEdit> | null = null
const flowDrag = ref<FlowDragState | null>(null)
const hoverNodeId = ref('')
const hoverEdgeId = ref('')
const innerRef = ref<SVGGElement | null>(null)
let editUid = 0

let dragStart: { x: number; y: number; panX: number; panY: number } | null = null
let pressedNodeId = ''
let pressedLaneId = ''
let movedDuringPress = false
let minimapDragging = false
let previousOverflow = ''

const EMPTY_FLOW: FlowDoc = { width: 1280, height: 720, nodes: [], edges: [], lanes: [], annotations: [] }

const diagram = computed<ProcessDiagram | null>(() => {
  const list = props.diagrams || []
  if (!list.length) return null
  return list.find((item) => item.id === selectedId.value) || list[0]
})

const editKey = computed(() => diagram.value?.id || '')
const baseFlow = computed<FlowDoc>(() => diagram.value?.flow || EMPTY_FLOW)
const activeEdit = computed<DiagramEdit | null>(() => (editKey.value ? edits.value[editKey.value] || null : null))
const flow = computed<FlowDoc>(() => activeEdit.value?.doc || baseFlow.value)
const hasEdits = computed(() => {
  const item = activeEdit.value
  if (!item) return false
  if (item.doc) return true
  const manual = item.manual
  if (!manual) return false
  return Boolean((manual.nodes && Object.keys(manual.nodes).length) || (manual.edges && Object.keys(manual.edges).length))
})
const editing = computed(() => editOn.value && Boolean(diagram.value))

const selectedDiagramTitle = computed(() => diagram.value?.title || props.title || flow.value.title || '流程图')

const diagramSource = computed(() => {
  const item = diagram.value
  if (!item) return ''
  const page = item.slideNo != null ? `第 ${item.slideNo} 页` : ''
  const file = item.sourceFileName || ''
  return [page, file].filter(Boolean).join(' · ')
})

function diagramOptionLabel(item: ProcessDiagram, index: number): string {
  const base = item.title || `流程图 ${index + 1}`
  if (item.slideNo == null) return base
  const page = `第 ${item.slideNo} 页`
  return base.includes(page) ? base : `${base}（${page}）`
}

// 整张图由确定性布局流水线一次算完：文字测量 → 节点 → 泳道 → 分层布局 → 端口与通道分离路由 → 终态边界校验。
const scene = computed(() => computeFlowScene(flow.value, { title: selectedDiagramTitle.value, manual: activeEdit.value?.manual || null }))
const diagramKey = computed(() => diagram.value?.id || 'scene')

const viewW = computed(() => Math.max(1, scene.value.width || 1))
const viewH = computed(() => Math.max(1, scene.value.height || 1))

const nodeMap = computed(() => new Map(scene.value.nodes.map((node) => [node.id, node])))
const edgeMap = computed(() => new Map(scene.value.edges.map((edge) => [edge.id, edge])))
const rawNodeMap = computed(() => new Map((flow.value.nodes || []).map((node) => [node.id, node])))
const rawEdgeMap = computed(() => new Map((flow.value.edges || []).map((edge) => [edge.id, edge])))

const highlightedNodeIds = computed<Set<string> | null>(() => {
  if (!activeLaneId.value) return null
  const set = new Set<string>()
  for (const node of scene.value.nodes) {
    if (node.laneId === activeLaneId.value) set.add(node.id)
  }
  return set
})

const activeLaneName = computed(() => scene.value.lanes.find((lane) => lane.id === activeLaneId.value)?.name || '')

function edgeDim(edge: FlowEdgeView): boolean {
  const highlight = highlightedNodeIds.value
  return Boolean(highlight && !highlight.has(edge.from) && !highlight.has(edge.to))
}

function edgeSelected(edge: FlowEdgeView): boolean {
  return Boolean(selectedNodeId.value && (edge.from === selectedNodeId.value || edge.to === selectedNodeId.value))
}

function pillDim(pill: BranchLabelView): boolean {
  const highlight = highlightedNodeIds.value
  if (!highlight) return false
  const edge = edgeMap.value.get(pill.edgeId)
  return edge ? !highlight.has(edge.from) && !highlight.has(edge.to) : true
}

const legendCy = computed(() => scene.value.legend.y + scene.value.legend.h / 2)
const legendTextY = computed(() => legendCy.value + FLOW_SIZES.legendFont * 0.36)

function legendGatewayPoints(item: FlowLegendItem): string {
  const cx = item.x + 12
  const cy = legendCy.value
  return `${cx},${cy - 9} ${cx + 9},${cy} ${cx},${cy + 9} ${cx - 9},${cy}`
}

function miniNodeFill(node: FlowNodeView): string {
  if (node.kind === 'gateway') return '#e6cf9f'
  if (node.kind === 'start') return '#8fd0b4'
  if (node.kind === 'end') return '#e08e86'
  if (node.kind === 'event') return '#b9c3d0'
  return '#b7cbe6'
}

const sparseMessage = computed(() => {
  const d = scene.value.diagnostics
  const nodes = d.nodeCount
  const edges = d.edgeCount
  if (!nodes) return '未识别到流程节点：该页可能是版式说明或标题页，可结合流程属性与任务清单查看完整上下文。'
  if (nodes < 4 || (nodes < 8 && edges === 0)) {
    return `图形较稀疏（${nodes} 个节点 / ${edges} 条连线），可能为简化示意页，可结合流程属性与任务清单查看完整上下文。`
  }
  return ''
})

const viewTransform = computed(() => {
  const w = viewW.value
  const h = viewH.value
  return `translate(${w / 2 + panX.value} ${h / 2 + panY.value}) scale(${zoom.value}) translate(${-w / 2} ${-h / 2})`
})

const containScale = computed(() => {
  const { width, height } = size.value
  if (!width || !height) return 1
  return Math.min(width / viewW.value, height / viewH.value)
})

const fitWidthZoom = computed(() => {
  const { width, height } = size.value
  if (!width || !height) return 1
  const page = Math.min(width / viewW.value, height / viewH.value)
  if (!page) return 1
  return Math.max(1, (width / viewW.value) / page)
})

const zoomPercent = computed(() => {
  const raw = Math.round(containScale.value * zoom.value * 100)
  return Math.max(10, Math.min(990, raw))
})

function measure() {
  const el = wrapRef.value
  if (!el) return
  const rect = el.getBoundingClientRect()
  if (rect.width > 0 && rect.height > 0) {
    size.value = { width: rect.width, height: rect.height }
  }
}

function fitWidth() {
  measure()
  const z = Math.max(1, fitWidthZoom.value)
  zoom.value = z
  panX.value = 0
  panY.value = (viewH.value * (z - 1)) / 2
  fitMode.value = 'width'
}

function fitPage() {
  measure()
  zoom.value = 1
  panX.value = 0
  panY.value = 0
  fitMode.value = 'page'
}

function zoomBy(factor: number) {
  fitMode.value = 'free'
  zoom.value = Math.min(6, Math.max(0.2, zoom.value * factor))
}

function resetView() {
  fitPage()
}

function resetTransient() {
  selectedNodeId.value = ''
  activeLaneId.value = ''
  exportError.value = ''
  editSel.value = null
  hoverNodeId.value = ''
  hoverEdgeId.value = ''
  cancelFlowDrag()
}

function toggleLane(laneId: string) {
  activeLaneId.value = activeLaneId.value === laneId ? '' : laneId
  if (activeLaneId.value) selectedNodeId.value = ''
}

function selectNodeFromCanvas(node: FlowNodeView) {
  const current = nodeMap.value.get(node.id) || node
  selectedNodeId.value = current.id
  emit('node-click', { node: current.rawNode, diagram: diagram.value, lane: current.resolvedLane })
}

function onNodeKey(node: FlowNodeView, event: KeyboardEvent) {
  if (event.key !== 'Enter' && event.key !== ' ') return
  event.preventDefault()
  if (editing.value) {
    editSel.value = { kind: 'node', id: node.id }
    selectedNodeId.value = ''
    activeLaneId.value = ''
    return
  }
  selectNodeFromCanvas(node)
}

function onDiagramChange() {
  resetTransient()
  void nextTick(() => fitWidth())
}

watch(() => props.diagrams, (list) => {
  const items = list || []
  if (!items.length) {
    selectedId.value = ''
    resetTransient()
    return
  }
  if (!selectedId.value || !items.some((item) => item.id === selectedId.value)) {
    selectedId.value = items[0].id
  }
  resetTransient()
  showAnnotations.value = true
  void nextTick(() => fitWidth())
}, { immediate: true })

if (import.meta.env.DEV && typeof window !== 'undefined') {
  watch([scene, editOn, editMode, editSel, () => (flowDrag.value ? flowDrag.value.kind : '')], () => {
    const value = scene.value
    ;(window as unknown as { __flowDebug?: unknown }).__flowDebug = {
      diagramId: diagram.value?.id || '',
      title: value.title,
      diagnostics: value.diagnostics,
      scene: value,
      edits: activeEdit.value,
      editOn: editOn.value,
      editMode: editMode.value,
      editSel: editSel.value ? { kind: editSel.value.kind, id: editSel.value.id } : null,
      dragKind: flowDrag.value ? flowDrag.value.kind : '',
      buildExportSvg,
    }
  }, { immediate: true, flush: 'post' })
}

watch(wrapRef, (el, _prev, onCleanup) => {
  if (!el) return
  measure()
  if (fitMode.value === 'width') fitWidth()
  if (typeof ResizeObserver === 'undefined') return
  const observer = new ResizeObserver(() => {
    measure()
    if (fitMode.value === 'width') fitWidth()
    else if (fitMode.value === 'page') fitPage()
  })
  observer.observe(el)
  onCleanup(() => observer.disconnect())
}, { flush: 'post' })

function unitsPerPixel(): number {
  const rect = svgRef.value?.getBoundingClientRect()
  if (!rect || !rect.width || !rect.height) return 1
  const scale = Math.min(rect.width / viewW.value, rect.height / viewH.value)
  return scale > 0 ? 1 / scale : 1
}

function onPointerDown(event: PointerEvent) {
  if (event.button !== 0) return
  if (flowDrag.value) return
  const target = event.target as Element | null
  if (!target) return
  pressedNodeId = target.closest('[data-node-id]')?.getAttribute('data-node-id') || ''
  pressedLaneId = target.closest('[data-lane-id]')?.getAttribute('data-lane-id') || ''
  movedDuringPress = false
  dragStart = { x: event.clientX, y: event.clientY, panX: panX.value, panY: panY.value }
  try {
    svgRef.value?.setPointerCapture(event.pointerId)
  } catch {
    /* ignore */
  }
}

function onPointerMove(event: PointerEvent) {
  const fd = flowDrag.value
  if (fd) {
    if (event.pointerId === fd.pointerId) updateFlowDrag(fd, event)
    return
  }
  if (editing.value) updateHover(event)
  if (!dragStart) return
  const dx = event.clientX - dragStart.x
  const dy = event.clientY - dragStart.y
  if (!movedDuringPress && Math.hypot(dx, dy) < 4) return
  movedDuringPress = true
  dragging.value = true
  fitMode.value = 'free'
  const unit = unitsPerPixel()
  panX.value = dragStart.panX + dx * unit
  panY.value = dragStart.panY + dy * unit
}

function onPointerUp(event: PointerEvent) {
  const fd = flowDrag.value
  if (fd) {
    if (event.pointerId === fd.pointerId) finishFlowDrag(fd)
    return
  }
  const wasDragging = movedDuringPress
  const nodeId = pressedNodeId
  const laneId = pressedLaneId
  dragStart = null
  dragging.value = false
  pressedNodeId = ''
  pressedLaneId = ''
  movedDuringPress = false
  try {
    svgRef.value?.releasePointerCapture(event.pointerId)
  } catch {
    /* ignore */
  }
  if (wasDragging) return
  if (nodeId) {
    const node = nodeMap.value.get(nodeId)
    if (node) selectNodeFromCanvas(node)
    return
  }
  if (laneId) {
    toggleLane(laneId)
    return
  }
  selectedNodeId.value = ''
  if (activeLaneId.value) activeLaneId.value = ''
  if (editing.value) editSel.value = null
}

function onPointerCancel(event: PointerEvent) {
  const fd = flowDrag.value
  if (fd) {
    if (event.pointerId === fd.pointerId) cancelFlowDrag()
    return
  }
  dragStart = null
  dragging.value = false
  pressedNodeId = ''
  pressedLaneId = ''
  movedDuringPress = false
  try {
    svgRef.value?.releasePointerCapture(event.pointerId)
  } catch {
    /* ignore */
  }
}

function onCanvasLeave() {
  if (flowDrag.value) return
  hoverNodeId.value = ''
  hoverEdgeId.value = ''
}

function onWheel(event: WheelEvent) {
  fitMode.value = 'free'
  const factor = event.deltaY < 0 ? 1.12 : 0.9
  zoom.value = Math.min(6, Math.max(0.2, zoom.value * factor))
}

const minimapView = computed(() => {
  const z = zoom.value
  const w = viewW.value
  const h = viewH.value
  const cx = w / 2 - panX.value / z
  const cy = h / 2 - panY.value / z
  const vw = w / z
  const vh = h / z
  const x1 = Math.max(0, cx - vw / 2)
  const y1 = Math.max(0, cy - vh / 2)
  const x2 = Math.min(w, cx + vw / 2)
  const y2 = Math.min(h, cy + vh / 2)
  return { x: x1, y: y1, w: Math.max(0, x2 - x1), h: Math.max(0, y2 - y1) }
})

function panFromMinimap(event: PointerEvent) {
  const box = minimapBoxRef.value
  if (!box) return
  const rect = box.getBoundingClientRect()
  if (!rect.width || !rect.height) return
  const aspect = viewW.value / viewH.value
  const boxW = Math.min(rect.width, rect.height * aspect)
  const boxH = boxW / aspect
  const offsetX = (rect.width - boxW) / 2
  const offsetY = (rect.height - boxH) / 2
  const rx = Math.min(1, Math.max(0, (event.clientX - rect.left - offsetX) / boxW))
  const ry = Math.min(1, Math.max(0, (event.clientY - rect.top - offsetY) / boxH))
  fitMode.value = 'free'
  panX.value = zoom.value * viewW.value * (0.5 - rx)
  panY.value = zoom.value * viewH.value * (0.5 - ry)
}

function onMinimapDown(event: PointerEvent) {
  if (event.button !== 0) return
  event.stopPropagation()
  event.preventDefault()
  minimapDragging = true
  try {
    ;(event.currentTarget as Element).setPointerCapture(event.pointerId)
  } catch {
    /* ignore */
  }
  panFromMinimap(event)
}

function onMinimapMove(event: PointerEvent) {
  if (!minimapDragging) return
  event.stopPropagation()
  panFromMinimap(event)
}

function onMinimapUp(event: PointerEvent) {
  if (!minimapDragging) return
  minimapDragging = false
  try {
    ;(event.currentTarget as Element).releasePointerCapture(event.pointerId)
  } catch {
    /* ignore */
  }
}

/* ------------------------------------------------------------------ */
/* 手动编辑：拖拽 / 连线 / 文字环绕吸附 / 折线段锚点 / 属性面板           */
/* ------------------------------------------------------------------ */

const EDIT_SIDES: Side[] = ['right', 'bottom', 'left', 'top']
const SIDE_NORMALS: Record<Side, Pt> = {
  right: { x: 1, y: 0 },
  left: { x: -1, y: 0 },
  top: { x: 0, y: -1 },
  bottom: { x: 0, y: 1 },
}
const LABEL_SNAP_DIST = 22 // 文字框中心距正上/下/左/右吸附点小于该值时轻微吸附
const LABEL_CLEARANCE = FLOW_SIZES.eventRadius + 6 // 结构化拖拽时文字框距圆心的最小净空
const NODE_KIND_DEFAULT_NAME: Record<NodeCreateKind, string> = {
  task: '新任务',
  gateway: '条件判断',
  start: '开始',
  end: '新终点',
}
const NODE_TYPE_OPTIONS: { value: string; label: string }[] = [
  { value: 'task', label: '任务' },
  { value: 'gateway', label: '判断（网关）' },
  { value: 'start', label: '起点' },
  { value: 'end', label: '终点' },
  { value: 'event', label: '事件' },
]

interface PortHandle {
  key: string
  nodeId: string
  side: Side
  x: number
  y: number
}

interface SegHandle {
  key: string
  edgeId: string
  segIndex: number
  x: number
  y: number
  horizontal: boolean
}

function round2(v: number): number {
  return Math.round(v * 100) / 100
}

function round1(v: number): number {
  return Math.round(v * 10) / 10
}

function isHorizSide(side: Side): boolean {
  return side === 'left' || side === 'right'
}

function nextEditId(kind: 'node' | 'edge'): string {
  const used = new Set<string>(
    kind === 'node' ? (flow.value.nodes || []).map((n) => n.id) : (flow.value.edges || []).map((e) => e.id),
  )
  let id = ''
  do {
    editUid += 1
    id = `${kind === 'node' ? 'xn' : 'xe'}-${Date.now().toString(36)}${editUid.toString(36)}`
  } while (used.has(id))
  return id
}

function toTablePoint(event: { clientX: number; clientY: number }): Pt {
  const inner = innerRef.value
  const ctm = inner && typeof inner.getScreenCTM === 'function' ? inner.getScreenCTM() : null
  if (!inner || !ctm) return { x: 0, y: 0 }
  const p = new DOMPoint(event.clientX, event.clientY).matrixTransform(ctm.inverse())
  return { x: p.x, y: p.y }
}

function sideCenterPoint(node: FlowNodeView, side: Side): Pt {
  return flowPortPoint(node, side, isHorizSide(side) ? node.cy : node.cx)
}

function projectToSide(node: FlowNodeView, side: Side, p: Pt): Pt {
  if (node.kind !== 'task' && node.kind !== 'gateway') return sideCenterPoint(node, side)
  const horiz = isHorizSide(side)
  const center = horiz ? node.cy : node.cx
  const lim = Math.max(0, (horiz ? node.h : node.w) / 2 - 8)
  const perp = Math.max(center - lim, Math.min(center + lim, horiz ? p.y : p.x))
  return flowPortPoint(node, side, perp)
}

function sideFromPoint(node: FlowNodeView, p: Pt): Side {
  const dx = (p.x - node.cx) / Math.max(1, node.w / 2)
  const dy = (p.y - node.cy) / Math.max(1, node.h / 2)
  if (Math.abs(dx) >= Math.abs(dy)) return dx >= 0 ? 'right' : 'left'
  return dy >= 0 ? 'bottom' : 'top'
}

function nodeAtPoint(p: Pt, excludeId: string): FlowNodeView | null {
  let best: FlowNodeView | null = null
  let bestD = Infinity
  for (const node of scene.value.nodes) {
    if (node.id === excludeId) continue
    const pad = 10
    if (p.x < node.x - pad || p.x > node.x + node.w + pad || p.y < node.y - pad || p.y > node.y + node.h + pad) continue
    const d = Math.hypot(p.x - node.cx, p.y - node.cy)
    if (d < bestD) {
      bestD = d
      best = node
    }
  }
  return best
}

function laneIndexAtY(y: number): number {
  const lanes = scene.value.lanes
  if (!lanes.length) return 0
  for (let i = 0; i < lanes.length; i++) {
    if (y < lanes[i].y + lanes[i].h) return i
  }
  return lanes.length - 1
}

/** 标准方位（正上/正下/正左/正右）下文字框中心位置，间距与引擎 eventLabelBox 保持一致 */
function cardinalLabelCenter(node: FlowNodeView, side: LabelSide, lw: number, lh: number): Pt {
  const r = FLOW_SIZES.eventRadius
  if (side === 'top') return { x: node.cx, y: node.cy - r - 6 - lh / 2 }
  if (side === 'bottom') return { x: node.cx, y: node.cy + r + 6 + lh / 2 }
  if (side === 'left') return { x: node.cx - r - 8 - lw / 2, y: node.cy }
  return { x: node.cx + r + 8 + lw / 2, y: node.cy }
}

/** 文字框与圆心的净空：沿圆心→文字框中心方向单调外推，找到净空 ≥ need 的最近位置 */
function pushOutOfCircle(cx: number, cy: number, bx: number, by: number, bw: number, bh: number, need: number): Pt {
  const gapOf = (x: number, y: number) =>
    Math.hypot(Math.max(Math.abs(x - cx) - bw / 2, 0), Math.max(Math.abs(y - cy) - bh / 2, 0))
  if (gapOf(bx, by) >= need) return { x: bx, y: by }
  let dx = bx - cx
  let dy = by - cy
  const len = Math.hypot(dx, dy)
  if (len < 0.001) {
    dx = 0
    dy = 1
  } else {
    dx /= len
    dy /= len
  }
  let lo = 0
  let hi = Math.max(need, len) * 2
  while (gapOf(cx + dx * hi, cy + dy * hi) < need && hi < 4000) hi *= 2
  for (let i = 0; i < 24; i++) {
    const mid = (lo + hi) / 2
    if (gapOf(cx + dx * mid, cy + dy * mid) >= need) hi = mid
    else lo = mid
  }
  return { x: cx + dx * hi, y: cy + dy * hi }
}

/* ---------- 编辑数据写入（按图 id 存 localStorage，不改模型数据） ---------- */

function withDoc(e: DiagramEdit): FlowDoc {
  if (!e.doc) {
    const copy = JSON.parse(JSON.stringify(baseFlow.value)) as FlowDoc
    copy.nodes = Array.isArray(copy.nodes) ? copy.nodes : []
    copy.edges = Array.isArray(copy.edges) ? copy.edges : []
    copy.lanes = Array.isArray(copy.lanes) ? copy.lanes : []
    e.doc = copy
  }
  return e.doc
}

function manualNode(e: DiagramEdit, id: string): FlowNodeManual {
  if (!e.manual) e.manual = {}
  if (!e.manual.nodes) e.manual.nodes = {}
  if (!e.manual.nodes[id]) e.manual.nodes[id] = {}
  return e.manual.nodes[id]
}

function manualEdge(e: DiagramEdit, id: string): FlowEdgeManual {
  if (!e.manual) e.manual = {}
  if (!e.manual.edges) e.manual.edges = {}
  if (!e.manual.edges[id]) e.manual.edges[id] = {}
  return e.manual.edges[id]
}

function pruneNodeManual(mn: FlowNodeManual): FlowNodeManual | null {
  const out: FlowNodeManual = {}
  if (typeof mn.col === 'number' && Number.isFinite(mn.col)) out.col = Math.max(0, Math.round(mn.col))
  if (typeof mn.cx === 'number' && Number.isFinite(mn.cx)) out.cx = round2(mn.cx)
  if (typeof mn.cy === 'number' && Number.isFinite(mn.cy)) out.cy = round2(mn.cy)
  if (typeof mn.labelDx === 'number' && Number.isFinite(mn.labelDx) && typeof mn.labelDy === 'number' && Number.isFinite(mn.labelDy)) {
    out.labelDx = round2(mn.labelDx)
    out.labelDy = round2(mn.labelDy)
  } else if (mn.labelSide === 'top' || mn.labelSide === 'bottom' || mn.labelSide === 'left' || mn.labelSide === 'right') {
    out.labelSide = mn.labelSide
  }
  return Object.keys(out).length ? out : null
}

function pruneEdgeManual(me: FlowEdgeManual): FlowEdgeManual | null {
  const out: FlowEdgeManual = {}
  if (me.fromSide === 'top' || me.fromSide === 'bottom' || me.fromSide === 'left' || me.fromSide === 'right') out.fromSide = me.fromSide
  if (me.toSide === 'top' || me.toSide === 'bottom' || me.toSide === 'left' || me.toSide === 'right') out.toSide = me.toSide
  if (typeof me.fromPerp === 'number' && Number.isFinite(me.fromPerp)) out.fromPerp = round1(me.fromPerp)
  if (typeof me.toPerp === 'number' && Number.isFinite(me.toPerp)) out.toPerp = round1(me.toPerp)
  if (Array.isArray(me.points) && me.points.length >= 2) {
    const pts = simplifyOrtho(me.points.filter((p) => p && Number.isFinite(p.x) && Number.isFinite(p.y)))
    if (pts.length >= 2) out.points = pts.map((p) => ({ x: round2(p.x), y: round2(p.y) }))
  }
  return Object.keys(out).length ? out : null
}

function pruneEdit(e: DiagramEdit) {
  if (e.manual) {
    if (e.manual.nodes) {
      const next: Record<string, FlowNodeManual> = {}
      for (const [id, mn] of Object.entries(e.manual.nodes)) {
        const pruned = mn ? pruneNodeManual(mn) : null
        if (pruned) next[id] = pruned
      }
      if (Object.keys(next).length) e.manual.nodes = next
      else delete e.manual.nodes
    }
    if (e.manual.edges) {
      const next: Record<string, FlowEdgeManual> = {}
      for (const [id, me] of Object.entries(e.manual.edges)) {
        const pruned = me ? pruneEdgeManual(me) : null
        if (pruned) next[id] = pruned
      }
      if (Object.keys(next).length) e.manual.edges = next
      else delete e.manual.edges
    }
    if (!e.manual.nodes && !e.manual.edges) delete e.manual
  }
}

function updateEdit(mutate: (e: DiagramEdit) => void) {
  const key = editKey.value
  if (!key) return
  const e: DiagramEdit = activeEdit.value ? (JSON.parse(JSON.stringify(activeEdit.value)) as DiagramEdit) : {}
  mutate(e)
  pruneEdit(e)
  const store: Record<string, DiagramEdit> = { ...edits.value }
  if (!e.doc && !e.manual) delete store[key]
  else store[key] = e
  edits.value = store
  editValidationNotice.value = ''
  // 编辑会话内先只更新预览；点击“完成编辑”才真正写入本机存储，退出则回滚。
  if (!editOn.value) saveEdits()
}

/* ---------- 选中态派生 ---------- */

const editSelectedNode = computed<FlowNodeView | null>(() => {
  const sel = editSel.value
  return sel && sel.kind === 'node' ? nodeMap.value.get(sel.id) || null : null
})
const editSelectedEdge = computed<FlowEdgeView | null>(() => {
  const sel = editSel.value
  return sel && sel.kind === 'edge' ? edgeMap.value.get(sel.id) || null : null
})
const editNodeName = computed(() => {
  const node = editSelectedNode.value
  if (!node) return ''
  return rawNodeMap.value.get(node.id)?.name ?? node.name
})
const editNodeType = computed(() => editSelectedNode.value?.kind || 'task')
const editNodeLaneId = computed(() => editSelectedNode.value?.laneId || '')
const editEdgeLabel = computed(() => {
  const edge = editSelectedEdge.value
  if (!edge) return ''
  return rawEdgeMap.value.get(edge.id)?.label ?? ''
})
const editEdgeRouteText = computed(() => {
  const edge = editSelectedEdge.value
  if (!edge) return ''
  const from = nodeMap.value.get(edge.from)?.displayName || edge.from
  const to = nodeMap.value.get(edge.to)?.displayName || edge.to
  return `${from} → ${to}`
})
const editEdgeHasManual = computed(() => {
  const edge = editSelectedEdge.value
  if (!edge) return false
  return Boolean(activeEdit.value?.manual?.edges?.[edge.id])
})

function editEdgeSelected(edge: FlowEdgeView): boolean {
  return Boolean(editing.value && editSel.value?.kind === 'edge' && editSel.value.id === edge.id)
}

function nodeDragging(node: FlowNodeView): boolean {
  const d = flowDrag.value
  return Boolean(d && d.kind === 'node' && d.id === node.id && d.moved)
}

function labelDragging(node: FlowNodeView): boolean {
  const d = flowDrag.value
  return Boolean(d && d.kind === 'label' && d.id === node.id && d.moved)
}

function nodeDragTransform(node: FlowNodeView): string | undefined {
  const d = flowDrag.value
  if (!d || d.kind !== 'node' || d.id !== node.id || !d.moved) return undefined
  const dx = d.cx - node.cx
  const dy = d.cy - node.cy
  if (Math.abs(dx) < 0.01 && Math.abs(dy) < 0.01) return undefined
  return `translate(${round2(dx)} ${round2(dy)})`
}

const linkTargetId = computed(() => {
  const d = flowDrag.value
  return d && d.kind === 'link' && d.toId && d.toId !== d.fromId ? d.toId : ''
})

const segDraggingEdgeId = computed(() => {
  const d = flowDrag.value
  return d && d.kind === 'seg' && d.moved ? d.edgeId : ''
})

const dropLaneId = computed(() => {
  const d = flowDrag.value
  return d && d.kind === 'node' && d.moved && editMode.value === 'structured' ? d.laneId : ''
})

const labelHitNodes = computed(() =>
  scene.value.nodes.flatMap((node) => {
    const box = node.labelBox
    if (!box || node.kind === 'task' || node.kind === 'gateway' || !node.lines.length) return []
    return [{ node, x: round2(box.x - 4), y: round2(box.y - 4), w: round2(box.w + 8), h: round2(box.h + 8) }]
  }),
)

const portHandles = computed<PortHandle[]>(() => {
  if (!editing.value || flowDrag.value) return []
  const ids = new Set<string>()
  if (hoverNodeId.value) ids.add(hoverNodeId.value)
  if (editSel.value?.kind === 'node') ids.add(editSel.value.id)
  if (!ids.size) return []
  const out: PortHandle[] = []
  for (const node of scene.value.nodes) {
    if (!ids.has(node.id)) continue
    for (const side of EDIT_SIDES) {
      const c = sideCenterPoint(node, side)
      const nrm = SIDE_NORMALS[side]
      out.push({ key: `${node.id}:${side}`, nodeId: node.id, side, x: round2(c.x + nrm.x * 13), y: round2(c.y + nrm.y * 13) })
    }
  }
  return out
})

const segHandles = computed<SegHandle[]>(() => {
  if (!editing.value) return []
  const out: SegHandle[] = []
  const d = flowDrag.value
  if (d) {
    if (d.kind !== 'seg' || !d.moved) return out
    const a = d.pts[d.segIndex]
    const b = d.pts[d.segIndex + 1]
    if (!a || !b) return out
    out.push({ key: `${d.edgeId}#${d.segIndex}`, edgeId: d.edgeId, segIndex: d.segIndex, x: round2((a.x + b.x) / 2), y: round2((a.y + b.y) / 2), horizontal: d.horizontal })
    return out
  }
  const focus = new Set<string>()
  if (editSel.value?.kind === 'edge') focus.add(editSel.value.id)
  if (hoverEdgeId.value) focus.add(hoverEdgeId.value)
  if (!focus.size) return out
  for (const edge of scene.value.edges) {
    if (!focus.has(edge.id)) continue
    const pts = edge.points
    // 只给不直接连接节点的中间段提供锚点（p1–p2 … p(n-2)–p(n-1)）
    for (let i = 1; i <= pts.length - 3; i++) {
      const a = pts[i]
      const b = pts[i + 1]
      const len = Math.abs(b.x - a.x) + Math.abs(b.y - a.y)
      if (len < 8) continue
      out.push({ key: `${edge.id}#${i}`, edgeId: edge.id, segIndex: i, x: round2((a.x + b.x) / 2), y: round2((a.y + b.y) / 2), horizontal: Math.abs(a.y - b.y) < 0.01 })
    }
  }
  return out
})

const linkPreview = computed(() => {
  const d = flowDrag.value
  if (!d || d.kind !== 'link') return null
  const a = d.fromAnchor
  const na = SIDE_NORMALS[d.fromSide]
  const valid = Boolean(d.toId && d.toId !== d.fromId && d.toAnchor && d.toSide)
  const b: Pt = valid && d.toAnchor ? d.toAnchor : d.cursor
  const nb = valid && d.toSide ? SIDE_NORMALS[d.toSide] : null
  const dist = Math.hypot(b.x - a.x, b.y - a.y)
  const k = Math.max(24, Math.min(96, dist * 0.45))
  const c1 = { x: a.x + na.x * k, y: a.y + na.y * k }
  const c2 = nb ? { x: b.x + nb.x * k, y: b.y + nb.y * k } : { x: b.x, y: b.y }
  const path = `M ${round2(a.x)} ${round2(a.y)} C ${round2(c1.x)} ${round2(c1.y)} ${round2(c2.x)} ${round2(c2.y)} ${round2(b.x)} ${round2(b.y)}`
  return { path, a, b, valid, fromSlots: d.fromSlots, toSlots: valid ? d.toSlots : [] }
})

const labelGhost = computed(() => {
  const d = flowDrag.value
  if (!d || d.kind !== 'label' || !d.moved) return null
  const node = nodeMap.value.get(d.id)
  const lb = node?.labelBox
  if (!node || !lb) return null
  const cx = node.cx + d.dx
  const cy = node.cy + d.dy
  const lines = node.lines
  return {
    x: round2(cx - lb.w / 2),
    y: round2(cy - lb.h / 2),
    w: lb.w,
    h: lb.h,
    cx: round2(cx),
    firstLineY: round2(cy - ((lines.length - 1) * node.lineHeight) / 2 + node.fontSize * 0.35),
    lines,
    fontSize: node.fontSize,
    fontWeight: node.fontWeight,
    lineHeight: node.lineHeight,
    snapped: Boolean(d.snappedSide),
  }
})

const segPreview = computed(() => {
  const d = flowDrag.value
  if (!d || d.kind !== 'seg' || !d.moved) return null
  return buildEdgePathD(d.pts, d.pts.slice(0, -1).map(() => []))
})

/* ---------- 指针拖拽（节点 / 文字 / 连线 / 折线段） ---------- */

function captureFlowPointer(pointerId: number) {
  try {
    svgRef.value?.setPointerCapture(pointerId)
  } catch {
    /* ignore */
  }
}

function releaseFlowPointer(pointerId: number) {
  try {
    if (svgRef.value?.hasPointerCapture(pointerId)) svgRef.value.releasePointerCapture(pointerId)
  } catch {
    /* ignore */
  }
}

function cancelFlowDrag() {
  const d = flowDrag.value
  if (!d) return
  flowDrag.value = null
  releaseFlowPointer(d.pointerId)
}

function updateFlowDrag(d: FlowDragState, event: PointerEvent) {
  if (d.kind === 'node') updateNodeDrag(d, event)
  else if (d.kind === 'label') updateLabelDrag(d, event)
  else if (d.kind === 'link') updateLinkDrag(d, event)
  else updateSegDrag(d, event)
}

function finishFlowDrag(d: FlowDragState) {
  flowDrag.value = null
  releaseFlowPointer(d.pointerId)
  if (d.kind === 'node') finishNodeDrag(d)
  else if (d.kind === 'label') finishLabelDrag(d)
  else if (d.kind === 'link') finishLinkDrag(d)
  else finishSegDrag(d)
}

function updateHover(event: PointerEvent) {
  const target = event.target as Element | null
  if (!target || typeof target.closest !== 'function') return
  const nodeEl = target.closest('[data-node-id]')
  const edgeEl = target.closest('[data-edge-hit]')
  const nextNode = nodeEl ? nodeEl.getAttribute('data-node-id') || '' : ''
  const nextEdge = edgeEl ? edgeEl.getAttribute('data-edge-hit') || '' : ''
  if (hoverNodeId.value !== nextNode) hoverNodeId.value = nextNode
  if (hoverEdgeId.value !== nextEdge) hoverEdgeId.value = nextEdge
}

/* 节点拖拽 */
function onFlowNodeDown(node: FlowNodeView, event: PointerEvent) {
  if (!editing.value) return
  event.stopPropagation()
  event.preventDefault()
  if (event.button !== 0 || flowDrag.value) return
  editSel.value = { kind: 'node', id: node.id }
  selectedNodeId.value = ''
  activeLaneId.value = ''
  const p = toTablePoint(event)
  flowDrag.value = {
    kind: 'node',
    pointerId: event.pointerId,
    id: node.id,
    startClientX: event.clientX,
    startClientY: event.clientY,
    grabX: p.x - node.cx,
    grabY: p.y - node.cy,
    origCx: node.cx,
    origCy: node.cy,
    cx: node.cx,
    cy: node.cy,
    pointerX: node.cx,
    moved: false,
    laneId: node.laneId,
  }
  captureFlowPointer(event.pointerId)
}

function updateNodeDrag(d: Extract<FlowDragState, { kind: 'node' }>, event: PointerEvent) {
  if (!d.moved && Math.hypot(event.clientX - d.startClientX, event.clientY - d.startClientY) < 3) return
  d.moved = true
  const p = toTablePoint(event)
  const node = nodeMap.value.get(d.id)
  if (!node) return
  if (editMode.value === 'structured') {
    // 结构化：横向可拖到其他节点左侧/右侧并实时吸附到目标槽位，纵向吸附目标泳道中线
    const lanes = scene.value.lanes
    const pointerX = p.x - d.grabX
    d.pointerX = pointerX
    if (lanes.length) {
      const idx = Math.max(0, Math.min(lanes.length - 1, laneIndexAtY(p.y - d.grabY)))
      const lane = lanes[idx]
      d.laneId = lane.id
      d.cy = lane.y + lane.h / 2
    } else {
      d.laneId = ''
      d.cy = d.origCy
    }
    const snapSlots = scene.value.columns.map((column) => column.cx)
    let nearest = node.cx
    let nearestDistance = Number.POSITIVE_INFINITY
    for (const cx of snapSlots) {
      const distance = Math.abs(pointerX - cx)
      if (distance < nearestDistance) {
        nearestDistance = distance
        nearest = cx
      }
    }
    d.cx = nearest
  } else {
    // 自由：跟随光标，限制在表格外扩 160px 内
    const t = scene.value.table
    let cx = p.x - d.grabX
    let cy = p.y - d.grabY
    if (t.w > 0 && t.h > 0) {
      const pad = 160
      cx = Math.max(t.x - pad, Math.min(t.x + t.w + pad, cx))
      cy = Math.max(t.y - pad, Math.min(t.y + t.h + pad, cy))
    }
    d.cx = cx
    d.cy = cy
  }
}

function finishNodeDrag(d: Extract<FlowDragState, { kind: 'node' }>) {
  if (!d.moved) return
  const node = nodeMap.value.get(d.id)
  if (!node) return
  if (editMode.value === 'structured') {
    const laneChanged = Boolean(d.laneId) && d.laneId !== node.laneId
    const columns = scene.value.columns
    let insertion = 0
    while (insertion < columns.length && d.pointerX > columns[insertion].cx) insertion += 1
    const finalColumns = new Map<string, number>()
    let columnChanged = false
    if (insertion < node.col) {
      // 向左插入一个“节点列”：目标列及其后的所有泳道节点全部右移一列，被拖节点占目标列。
      columnChanged = true
      for (const item of scene.value.nodes) {
        finalColumns.set(item.id, item.id === d.id ? insertion : item.col >= insertion ? item.col + 1 : item.col)
      }
    } else if (insertion - 1 > node.col) {
      // 向右拖动时等价于把原列抽走，再插到新位置。
      columnChanged = true
      const targetCol = insertion - 1
      for (const item of scene.value.nodes) {
        let col = item.col
        if (item.id === d.id) col = targetCol
        else if (item.col > node.col && item.col < insertion) col = item.col - 1
        finalColumns.set(item.id, col)
      }
    }
    if (columnChanged) {
      updateEdit((e) => {
        for (const item of scene.value.nodes) {
          const col = finalColumns.get(item.id)
          if (col === undefined) continue
          const mn = manualNode(e, item.id)
          mn.col = col
          // 列位置由布局引擎重算；清掉旧的像素级手动位置，避免盖住新的列排布。
          delete mn.cx
          delete mn.cy
        }
        if (laneChanged) {
          const doc = withDoc(e)
          const raw = doc.nodes!.find((n) => n.id === d.id)
          if (raw) raw.laneId = d.laneId
        }
      })
      return
    }
    const hasManualPos = Boolean(activeEdit.value?.manual?.nodes?.[d.id])
    if (!laneChanged && !hasManualPos) return
    updateEdit((e) => {
      if (laneChanged) {
        const doc = withDoc(e)
        const raw = doc.nodes!.find((n) => n.id === d.id)
        if (raw) raw.laneId = d.laneId
      }
      const mn = e.manual?.nodes?.[d.id]
      if (mn) {
        delete mn.cx
        delete mn.cy
      }
    })
    return
  }
  if (Math.abs(d.cx - node.cx) < 0.01 && Math.abs(d.cy - node.cy) < 0.01) return
  updateEdit((e) => {
    const mn = manualNode(e, d.id)
    mn.cx = round2(d.cx)
    mn.cy = round2(d.cy)
  })
}

/* 起点/终点文字拖拽 */
function onLabelDown(node: FlowNodeView, event: PointerEvent) {
  if (!editing.value) return
  event.stopPropagation()
  event.preventDefault()
  if (event.button !== 0 || flowDrag.value) return
  const lb = node.labelBox
  if (!lb) return
  editSel.value = { kind: 'node', id: node.id }
  selectedNodeId.value = ''
  activeLaneId.value = ''
  const p = toTablePoint(event)
  const boxCx = lb.x + lb.w / 2
  const boxCy = lb.y + lb.h / 2
  flowDrag.value = {
    kind: 'label',
    pointerId: event.pointerId,
    id: node.id,
    startClientX: event.clientX,
    startClientY: event.clientY,
    grabX: p.x - boxCx,
    grabY: p.y - boxCy,
    dx: boxCx - node.cx,
    dy: boxCy - node.cy,
    moved: false,
    snappedSide: null,
  }
  captureFlowPointer(event.pointerId)
}

function updateLabelDrag(d: Extract<FlowDragState, { kind: 'label' }>, event: PointerEvent) {
  if (!d.moved && Math.hypot(event.clientX - d.startClientX, event.clientY - d.startClientY) < 3) return
  d.moved = true
  const node = nodeMap.value.get(d.id)
  const lb = node?.labelBox
  if (!node || !lb) return
  const p = toTablePoint(event)
  let bx = p.x - d.grabX
  let by = p.y - d.grabY
  if (editMode.value === 'structured') {
    // 靠近正上/下/左/右时轻微吸附到标准方位
    let bestSide: LabelSide | null = null
    let bestD = LABEL_SNAP_DIST
    for (const side of ['top', 'bottom', 'left', 'right'] as LabelSide[]) {
      const c = cardinalLabelCenter(node, side, lb.w, lb.h)
      const dist = Math.hypot(bx - c.x, by - c.y)
      if (dist <= bestD) {
        bestD = dist
        bestSide = side
      }
    }
    if (bestSide) {
      const c = cardinalLabelCenter(node, bestSide, lb.w, lb.h)
      bx = c.x
      by = c.y
      d.snappedSide = bestSide
    } else {
      // 非标准方位：按文字框实际边缘与圆保持净空，避免遮盖
      const pushed = pushOutOfCircle(node.cx, node.cy, bx, by, lb.w, lb.h, LABEL_CLEARANCE)
      bx = pushed.x
      by = pushed.y
      d.snappedSide = null
    }
  }
  d.dx = bx - node.cx
  d.dy = by - node.cy
}

function finishLabelDrag(d: Extract<FlowDragState, { kind: 'label' }>) {
  if (!d.moved) return
  updateEdit((e) => {
    const mn = manualNode(e, d.id)
    if (editMode.value === 'structured' && d.snappedSide) {
      mn.labelSide = d.snappedSide
      delete mn.labelDx
      delete mn.labelDy
    } else {
      mn.labelDx = round2(d.dx)
      mn.labelDy = round2(d.dy)
      delete mn.labelSide
    }
  })
}

/* 连线落点模拟：把“待提交的新边 + 钉住的方位”交给真实布局引擎预演一遍。
   引擎提交时会联动重排其他自动连线的选边与槽位对齐，仅按槽位公式预测会有偏差，
   因此悬停目标节点时用整图预演给出与松开落点完全一致的锚点与槽位 */
interface LinkSimResult {
  fromPoint: Pt
  toPoint: Pt
  fromSlots: FlowSlotProbe['slots']
  toSlots: FlowSlotProbe['slots']
}
let linkSimCache: { key: string; res: LinkSimResult | null } | null = null

function simulateLinkAnchor(fromId: string, fromSide: Side, toId: string, toSide: Side): LinkSimResult | null {
  const key = `${fromId}|${fromSide}|${toId}|${toSide}`
  if (linkSimCache && linkSimCache.key === key) return linkSimCache.res
  let res: LinkSimResult | null = null
  try {
    const doc = JSON.parse(JSON.stringify(flow.value)) as FlowDoc
    doc.nodes = Array.isArray(doc.nodes) ? doc.nodes : []
    doc.edges = Array.isArray(doc.edges) ? doc.edges : []
    doc.lanes = Array.isArray(doc.lanes) ? doc.lanes : []
    const probeEdgeId = '__flow_link_probe__'
    doc.edges.push({ id: probeEdgeId, from: fromId, to: toId, arrowEnd: true })
    const manual: FlowManual = activeEdit.value?.manual
      ? (JSON.parse(JSON.stringify(activeEdit.value.manual)) as FlowManual)
      : {}
    if (!manual.edges) manual.edges = {}
    manual.edges[probeEdgeId] = { fromSide, toSide }
    const sim = computeFlowScene(doc, { title: selectedDiagramTitle.value, manual })
    const probeEdge = sim.edges.find((e) => e.id === probeEdgeId)
    if (probeEdge) {
      const slotsOf = (nodeId: string, side: Side): FlowSlotProbe['slots'] => {
        const out: FlowSlotProbe['slots'] = []
        for (const e of sim.edges) {
          if (e.from === nodeId && e.fromSide === side) {
            out.push({ edgeId: e.id === probeEdgeId ? null : e.id, perp: isHorizSide(side) ? e.fromPort.y : e.fromPort.x, point: { x: e.fromPort.x, y: e.fromPort.y } })
          } else if (e.to === nodeId && e.toSide === side) {
            out.push({ edgeId: e.id === probeEdgeId ? null : e.id, perp: isHorizSide(side) ? e.toPort.y : e.toPort.x, point: { x: e.toPort.x, y: e.toPort.y } })
          }
        }
        return out
      }
      res = {
        fromPoint: { x: probeEdge.fromPort.x, y: probeEdge.fromPort.y },
        toPoint: { x: probeEdge.toPort.x, y: probeEdge.toPort.y },
        fromSlots: slotsOf(fromId, probeEdge.fromSide),
        toSlots: slotsOf(toId, probeEdge.toSide),
      }
    }
  } catch {
    res = null
  }
  linkSimCache = { key, res }
  return res
}

/* 端口拖出连线 */
function onPortDown(nodeId: string, side: Side, event: PointerEvent) {
  if (!editing.value) return
  event.stopPropagation()
  event.preventDefault()
  if (event.button !== 0 || flowDrag.value) return
  const node = nodeMap.value.get(nodeId)
  if (!node) return
  editSel.value = null
  selectedNodeId.value = ''
  activeLaneId.value = ''
  linkSimCache = null
  const p = toTablePoint(event)
  const structured = editMode.value === 'structured'
  const probe = structured ? probeFlowEdgeAnchor(scene.value, nodeId, side, { x: p.x, y: p.y }) : null
  flowDrag.value = {
    kind: 'link',
    pointerId: event.pointerId,
    fromId: nodeId,
    fromSide: side,
    cursor: { x: p.x, y: p.y },
    toId: '',
    toSide: null,
    fromAnchor: probe ? probe.point : sideCenterPoint(node, side),
    fromPerp: probe ? probe.perp : null,
    fromSlots: probe ? probe.slots : [],
    toAnchor: null,
    toPerp: null,
    toSlots: [],
  }
  captureFlowPointer(event.pointerId)
}

function updateLinkDrag(d: Extract<FlowDragState, { kind: 'link' }>, event: PointerEvent) {
  const p = toTablePoint(event)
  d.cursor = { x: p.x, y: p.y }
  const fromNode = nodeMap.value.get(d.fromId)
  if (!fromNode) return
  const target = nodeAtPoint(p, d.fromId)
  const structured = editMode.value === 'structured'
  const sim = structured && target ? simulateLinkAnchor(d.fromId, d.fromSide, target.id, sideFromPoint(target, p)) : null
  if (structured) {
    if (sim) {
      d.fromAnchor = sim.fromPoint
      d.fromPerp = isHorizSide(d.fromSide) ? sim.fromPoint.y : sim.fromPoint.x
      d.fromSlots = sim.fromSlots
    } else {
      const pf = probeFlowEdgeAnchor(scene.value, d.fromId, d.fromSide, { x: p.x, y: p.y })
      if (pf) {
        d.fromAnchor = pf.point
        d.fromPerp = pf.perp
        d.fromSlots = pf.slots
      }
    }
  } else {
    const anchor = projectToSide(fromNode, d.fromSide, p)
    d.fromAnchor = anchor
    d.fromPerp = isHorizSide(d.fromSide) ? anchor.y : anchor.x
    d.fromSlots = []
  }
  if (target) {
    const side = sideFromPoint(target, p)
    let anchor: Pt
    let perp: number | null = null
    let slots: FlowSlotProbe['slots'] = []
    if (sim) {
      anchor = sim.toPoint
      perp = isHorizSide(side) ? sim.toPoint.y : sim.toPoint.x
      slots = sim.toSlots
    } else if (structured) {
      const pt = probeFlowEdgeAnchor(scene.value, target.id, side, { x: fromNode.cx, y: fromNode.cy })
      anchor = pt ? pt.point : sideCenterPoint(target, side)
      perp = pt ? pt.perp : null
      slots = pt ? pt.slots : []
    } else {
      anchor = projectToSide(target, side, p)
      perp = isHorizSide(side) ? anchor.y : anchor.x
    }
    d.toId = target.id
    d.toSide = side
    d.toAnchor = anchor
    d.toPerp = perp
    d.toSlots = slots
  } else {
    d.toId = ''
    d.toSide = null
    d.toAnchor = null
    d.toPerp = null
    d.toSlots = []
  }
}

function finishLinkDrag(d: Extract<FlowDragState, { kind: 'link' }>) {
  const toSide = d.toSide
  const targetId = d.toId
  if (!targetId || targetId === d.fromId || !toSide) return
  const newId = nextEditId('edge')
  const structured = editMode.value === 'structured'
  updateEdit((e) => {
    const doc = withDoc(e)
    doc.edges!.push({ id: newId, from: d.fromId, to: targetId, arrowEnd: true })
    const me = manualEdge(e, newId)
    me.fromSide = d.fromSide
    me.toSide = toSide
    // 结构化只钉住方位，端口位置由引擎按槽位自动均分；自由编辑按光标投影位置钉住端口
    if (!structured) {
      if (typeof d.fromPerp === 'number' && Number.isFinite(d.fromPerp)) me.fromPerp = round2(d.fromPerp)
      if (typeof d.toPerp === 'number' && Number.isFinite(d.toPerp)) me.toPerp = round2(d.toPerp)
    }
  })
  editSel.value = { kind: 'edge', id: newId }
}

/* 折线段拖动锚点 */
function onEdgeHitDown(edge: FlowEdgeView, event: PointerEvent) {
  if (!editing.value) return
  event.stopPropagation()
  event.preventDefault()
  if (event.button !== 0 || flowDrag.value) return
  editSel.value = { kind: 'edge', id: edge.id }
  selectedNodeId.value = ''
  activeLaneId.value = ''
}

function onSegHandleDown(handle: SegHandle, event: PointerEvent) {
  if (!editing.value) return
  event.stopPropagation()
  event.preventDefault()
  if (event.button !== 0 || flowDrag.value) return
  const edge = edgeMap.value.get(handle.edgeId)
  if (!edge) return
  editSel.value = { kind: 'edge', id: handle.edgeId }
  selectedNodeId.value = ''
  activeLaneId.value = ''
  const p = toTablePoint(event)
  const pts = edge.points.map((pt) => ({ x: pt.x, y: pt.y }))
  const anchor = pts[handle.segIndex]
  if (!anchor) return
  flowDrag.value = {
    kind: 'seg',
    pointerId: event.pointerId,
    edgeId: handle.edgeId,
    segIndex: handle.segIndex,
    horizontal: handle.horizontal,
    grab: handle.horizontal ? p.y - anchor.y : p.x - anchor.x,
    startClientX: event.clientX,
    startClientY: event.clientY,
    pts,
    moved: false,
  }
  captureFlowPointer(event.pointerId)
}

function updateSegDrag(d: Extract<FlowDragState, { kind: 'seg' }>, event: PointerEvent) {
  if (!d.moved && Math.hypot(event.clientX - d.startClientX, event.clientY - d.startClientY) < 2) return
  d.moved = true
  const p = toTablePoint(event)
  const i = d.segIndex
  const pts = d.pts
  if (i < 0 || i + 1 >= pts.length) return
  const cur = d.horizontal ? pts[i].y : pts[i].x
  let v = (d.horizontal ? p.y : p.x) - d.grab
  if (editMode.value === 'structured') v = Math.round(v / 4) * 4
  else v = Math.round(v * 2) / 2
  // 限位在相邻平行段两端坐标之间，避免折线拖折返
  const prev = pts[i - 1]
  const next = pts[i + 2]
  if (prev && next) {
    const pv = d.horizontal ? prev.y : prev.x
    const nv = d.horizontal ? next.y : next.x
    const lo = Math.min(pv, nv, cur)
    const hi = Math.max(pv, nv, cur)
    v = Math.max(lo, Math.min(hi, v))
  }
  if (d.horizontal) {
    pts[i].y = v
    pts[i + 1].y = v
  } else {
    pts[i].x = v
    pts[i + 1].x = v
  }
}

function finishSegDrag(d: Extract<FlowDragState, { kind: 'seg' }>) {
  if (!d.moved) return
  const edge = edgeMap.value.get(d.edgeId)
  if (!edge) return
  const pts = simplifyOrtho(d.pts)
  if (pts.length < 2) return
  const fromPerp = isHorizSide(edge.fromSide) ? edge.fromPort.y : edge.fromPort.x
  const toPerp = isHorizSide(edge.toSide) ? edge.toPort.y : edge.toPort.x
  updateEdit((e) => {
    const me = manualEdge(e, d.edgeId)
    // 钉住当前端口（方位 + 位置），保证手工折线端点与端口坐标一致，引擎直接采用手折线
    me.fromSide = edge.fromSide
    me.toSide = edge.toSide
    me.fromPerp = round1(fromPerp)
    me.toPerp = round1(toPerp)
    me.points = pts.map((pt) => ({ x: round2(pt.x), y: round2(pt.y) }))
  })
}

/* ---------- 编辑命令（工具栏 / 属性面板 / 键盘） ---------- */

function cloneEdits(value: Record<string, DiagramEdit>): Record<string, DiagramEdit> {
  return JSON.parse(JSON.stringify(value)) as Record<string, DiagramEdit>
}

function clearEditSession() {
  cancelFlowDrag()
  editSel.value = null
  hoverNodeId.value = ''
  hoverEdgeId.value = ''
  selectedNodeId.value = ''
  activeLaneId.value = ''
  editValidationNotice.value = ''
  editOn.value = false
}

function startEdit() {
  editSessionSnapshot = cloneEdits(edits.value)
  editValidationNotice.value = ''
  editOn.value = true
  cancelFlowDrag()
  editSel.value = null
  hoverNodeId.value = ''
  hoverEdgeId.value = ''
  selectedNodeId.value = ''
  activeLaneId.value = ''
  // 进入编辑即默认全屏，编辑期间尽量把画布空间全部让给当前泳道图。
  expanded.value = true
}

function completeEdit() {
  if (!editOn.value) return
  const validation = validateSourceDiagramFlow(flow.value)
  if (!validation.ok) {
    editValidationNotice.value = `源泳道图校验未通过：${validation.hardErrors.map((issue) => issue.message).join('；')}`
    return
  }
  if (validation.warnings.length) {
    const items = validation.warnings.slice(0, 4).map((issue, index) => `${index + 1}. 【${issue.category}】${issue.message}`).join('\n')
    const rest = validation.warnings.length > 4 ? `\n…另有 ${validation.warnings.length - 4} 项` : ''
    const accepted = window.confirm(`完成编辑前有 ${validation.warnings.length} 项建议提示：\n\n${items}${rest}\n\n点击“确定”忽略提示并保存；点击“取消”返回修改。`)
    if (!accepted) return
  }
  saveEdits()
  editSessionSnapshot = null
  clearEditSession()
  expanded.value = false
}

function requestExitEdit() {
  if (!editOn.value) {
    expanded.value = false
    return
  }
  const accepted = window.confirm('确认退出编辑？退出后本次尚未完成的修改将丢失。')
  if (!accepted) return
  if (editSessionSnapshot) {
    edits.value = cloneEdits(editSessionSnapshot)
    editSessionSnapshot = null
    saveEdits()
  }
  clearEditSession()
  expanded.value = false
}

function toggleEdit() {
  if (editOn.value) completeEdit()
  else startEdit()
}

function toggleFullscreenOrExit() {
  if (editOn.value) requestExitEdit()
  else expanded.value = !expanded.value
}

function onFlowBackdropClick() {
  if (editOn.value) requestExitEdit()
  else expanded.value = false
}

function setEditMode(mode: EditMode) {
  if (editMode.value === mode) return
  cancelFlowDrag()
  editMode.value = mode
}

function addFlowNode(kind: NodeCreateKind) {
  const lanes = scene.value.lanes
  const laneIdFromActive = activeLaneId.value && lanes.some((l) => l.id === activeLaneId.value) ? activeLaneId.value : ''
  const laneIdFromSelected = selectedNodeId.value ? nodeMap.value.get(selectedNodeId.value)?.laneId || '' : ''
  const laneId = laneIdFromActive || laneIdFromSelected || lanes[0]?.id || ''
  const lane = lanes.find((l) => l.id === laneId) || null
  const id = nextEditId('node')
  const node: FlowNode = {
    id,
    type: kind,
    name: NODE_KIND_DEFAULT_NAME[kind],
    x: 0,
    y: lane ? lane.y + Math.max(0, (lane.h - 44) / 2) : 0,
    w: kind === 'task' ? 132 : 44,
    h: 44,
  }
  if (laneId) node.laneId = laneId
  updateEdit((e) => {
    const doc = withDoc(e)
    doc.nodes!.push(node)
  })
  editSel.value = { kind: 'node', id }
  selectedNodeId.value = ''
}

function deleteEditSelection() {
  const sel = editSel.value
  if (!sel) return
  if (sel.kind === 'node') {
    const id = sel.id
    const incident = scene.value.edges.filter((edge) => edge.from === id || edge.to === id).map((edge) => edge.id)
    updateEdit((e) => {
      const doc = withDoc(e)
      doc.nodes = (doc.nodes || []).filter((n) => n.id !== id)
      const drop = new Set(incident)
      doc.edges = (doc.edges || []).filter((edge) => !drop.has(edge.id))
      if (e.manual?.nodes) delete e.manual.nodes[id]
      if (e.manual?.edges) for (const edgeId of incident) delete e.manual.edges[edgeId]
    })
  } else {
    const id = sel.id
    updateEdit((e) => {
      const doc = withDoc(e)
      doc.edges = (doc.edges || []).filter((edge) => edge.id !== id)
      if (e.manual?.edges) delete e.manual.edges[id]
    })
  }
  editSel.value = null
  if (flowDrag.value && flowDrag.value.kind === 'seg' && flowDrag.value.edgeId === sel.id) cancelFlowDrag()
}

function resetFlowEdits() {
  const key = editKey.value
  if (!key) return
  cancelFlowDrag()
  editSel.value = null
  hoverNodeId.value = ''
  hoverEdgeId.value = ''
  if (!edits.value[key]) return
  const store: Record<string, DiagramEdit> = { ...edits.value }
  delete store[key]
  edits.value = store
  if (!editOn.value) saveEdits()
}

function onNodeNameInput(event: Event) {
  const value = (event.target as HTMLInputElement).value
  const sel = editSel.value
  if (!sel || sel.kind !== 'node') return
  const id = sel.id
  if ((rawNodeMap.value.get(id)?.name ?? '') === value) return
  updateEdit((e) => {
    const doc = withDoc(e)
    const raw = doc.nodes!.find((n) => n.id === id)
    if (raw) raw.name = value
  })
}

function onNodeTypeChange(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  const sel = editSel.value
  if (!sel || sel.kind !== 'node') return
  const id = sel.id
  if ((rawNodeMap.value.get(id)?.type ?? '') === value) return
  updateEdit((e) => {
    const doc = withDoc(e)
    const raw = doc.nodes!.find((n) => n.id === id)
    if (raw) raw.type = value
  })
}

function onNodeLaneChange(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  const sel = editSel.value
  if (!sel || sel.kind !== 'node') return
  const id = sel.id
  updateEdit((e) => {
    const doc = withDoc(e)
    const raw = doc.nodes!.find((n) => n.id === id)
    if (raw) raw.laneId = value
    const mn = e.manual?.nodes?.[id]
    if (mn) {
      delete mn.cx
      delete mn.cy
    }
  })
}

function onEdgeLabelInput(event: Event) {
  const value = (event.target as HTMLInputElement).value
  const sel = editSel.value
  if (!sel || sel.kind !== 'edge') return
  const id = sel.id
  const nextLabel = value.trim() ? value : ''
  if ((rawEdgeMap.value.get(id)?.label ?? '') === nextLabel) return
  updateEdit((e) => {
    const doc = withDoc(e)
    const raw = doc.edges!.find((edge) => edge.id === id)
    if (!raw) return
    if (nextLabel) raw.label = nextLabel
    else delete raw.label
  })
}

function resetEdgeRoute(edgeId: string) {
  cancelFlowDrag()
  updateEdit((e) => {
    if (e.manual?.edges) delete e.manual.edges[edgeId]
  })
}

function blurTarget(event: Event) {
  const el = event.target as HTMLElement | null
  if (el && typeof el.blur === 'function') el.blur()
}

const EXPORT_STYLE = `text{font-family:${FLOW_FONT_STACK};-webkit-font-smoothing:antialiased}`

function exportBaseName(): string {
  const raw = selectedDiagramTitle.value || '流程图'
  return raw.replace(/[\\/:*?"<>|\r\n]+/g, '_').replace(/\s+/g, ' ').trim().slice(0, 80) || '流程图'
}

function buildExportSvg(): string {
  const source = svgRef.value
  if (!source) return ''
  const clone = source.cloneNode(true) as SVGSVGElement
  clone.setAttribute('xmlns', 'http://www.w3.org/2000/svg')
  clone.setAttribute('width', String(viewW.value))
  clone.setAttribute('height', String(viewH.value))
  clone.setAttribute('viewBox', `0 0 ${viewW.value} ${viewH.value}`)
  clone.setAttribute('font-family', FLOW_FONT_STACK)
  clone.removeAttribute('style')
  clone.removeAttribute('class')
  const sceneGroup = clone.querySelector('.flow-scene')
  if (sceneGroup) {
    sceneGroup.setAttribute('transform', '')
    sceneGroup.classList.remove('has-lane')
  }
  // 导出只保留成图本体：编辑层（端口手柄 / 连线预览 / 折线段锚点 / 文字热区 / 点击热区）与交互态全部剔除
  clone.querySelectorAll('.flow-edit-only').forEach((el) => el.remove())
  const stripClasses = [
    'is-dim',
    'is-selected',
    'is-lane',
    'has-lane',
    'is-lane-dim',
    'is-lane-active',
    'is-edit',
    'is-hover',
    'is-dragging',
    'is-link-target',
    'is-label-drag',
    'is-seg-dragging',
    'is-lane-drop',
  ]
  clone.querySelectorAll(stripClasses.map((c) => `.${c}`).join(', ')).forEach((el) => {
    el.classList.remove(...stripClasses)
  })
  clone.querySelectorAll('.flow-notes').forEach((el) => el.removeAttribute('style'))
  const ns = 'http://www.w3.org/2000/svg'
  const background = document.createElementNS(ns, 'rect')
  background.setAttribute('width', String(viewW.value))
  background.setAttribute('height', String(viewH.value))
  background.setAttribute('fill', '#ffffff')
  const style = document.createElementNS(ns, 'style')
  style.textContent = EXPORT_STYLE
  clone.insertBefore(background, clone.firstChild)
  clone.insertBefore(style, background)
  return new XMLSerializer().serializeToString(clone)
}

function exportSvg() {
  try {
    exportError.value = ''
    const text = buildExportSvg()
    if (!text) {
      exportError.value = '当前没有可导出的流程图画布。'
      return
    }
    download(new Blob([text], { type: 'image/svg+xml;charset=utf-8' }), `${exportBaseName()}.svg`)
  } catch (error) {
    exportError.value = error instanceof Error ? error.message : '导出 SVG 失败。'
  }
}

async function exportPng() {
  exportError.value = ''
  exportBusy.value = 'png'
  try {
    const text = buildExportSvg()
    if (!text) throw new Error('当前没有可导出的流程图画布。')
    const svgBlob = new Blob([text], { type: 'image/svg+xml;charset=utf-8' })
    const url = URL.createObjectURL(svgBlob)
    try {
      const image = new Image()
      await new Promise<void>((resolve, reject) => {
        image.onload = () => resolve()
        image.onerror = () => reject(new Error('导出 PNG 失败：浏览器无法渲染当前 SVG。'))
        image.src = url
      })
      const maxSide = 4096
      const scale = Math.max(0.2, Math.min(2, maxSide / Math.max(viewW.value, viewH.value)))
      const canvas = document.createElement('canvas')
      canvas.width = Math.max(1, Math.round(viewW.value * scale))
      canvas.height = Math.max(1, Math.round(viewH.value * scale))
      const context = canvas.getContext('2d')
      if (!context) throw new Error('当前浏览器不支持 Canvas 导出。')
      context.fillStyle = '#ffffff'
      context.fillRect(0, 0, canvas.width, canvas.height)
      context.drawImage(image, 0, 0, canvas.width, canvas.height)
      const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'))
      if (!blob) throw new Error('导出 PNG 失败。')
      download(blob, `${exportBaseName()}.png`)
    } finally {
      URL.revokeObjectURL(url)
    }
  } catch (error) {
    exportError.value = error instanceof Error ? error.message : '导出 PNG 失败。'
  } finally {
    exportBusy.value = ''
  }
}

function isTypingTarget(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null
  if (!el || typeof el.tagName !== 'string') return false
  const tag = el.tagName.toLowerCase()
  if (tag === 'input' || tag === 'textarea' || tag === 'select') return true
  return Boolean(el.isContentEditable)
}

function onKeydown(event: KeyboardEvent) {
  if (flowDrag.value && event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    cancelFlowDrag()
    return
  }
  if (event.key === 'Escape' && editing.value && editSel.value && !isTypingTarget(event.target)) {
    event.preventDefault()
    event.stopPropagation()
    editSel.value = null
    return
  }
  if ((event.key === 'Delete' || event.key === 'Backspace') && editing.value && editSel.value && !isTypingTarget(event.target)) {
    event.preventDefault()
    event.stopPropagation()
    deleteEditSelection()
    return
  }
  if (expanded.value && event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    if (editOn.value) requestExitEdit()
    else expanded.value = false
  }
}

watch(expanded, async (open) => {
  const restoreWidth = fitMode.value === 'width'
  if (typeof document === 'undefined') return
  if (open) {
    previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
  } else {
    document.body.style.overflow = previousOverflow
  }
  await nextTick()
  measure()
  if (open) fitPage()
  else if (restoreWidth || fitMode.value === 'page') fitWidth()
})

onMounted(() => {
  window.addEventListener('keydown', onKeydown, true)
  measure()
  if (fitMode.value === 'width') fitWidth()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown, true)
  if (expanded.value && typeof document !== 'undefined') document.body.style.overflow = previousOverflow
  if (import.meta.env.DEV && typeof window !== 'undefined') {
    const holder = window as unknown as { __flowDebug?: { diagramId?: string } }
    if (holder.__flowDebug && holder.__flowDebug.diagramId === (diagram.value?.id || '')) delete holder.__flowDebug
  }
})
</script>

<template>
  <div v-if="diagram" class="process-flow-root">
    <Teleport to="body" :disabled="!expanded">
      <Transition name="flow-fade">
        <div v-if="expanded" class="flow-backdrop" @click="onFlowBackdropClick"></div>
      </Transition>
      <section
        class="flow-frame"
        :class="{ expanded }"
        :role="expanded ? 'dialog' : undefined"
        :aria-modal="expanded ? 'true' : undefined"
        aria-label="流程图画布"
      >
        <div class="flow-tools">
          <div class="flow-title">
            <strong>{{ selectedDiagramTitle }}</strong>
            <small v-if="diagramSource">{{ diagramSource }}</small>
          </div>
          <select v-if="diagrams.length > 1" v-model="selectedId" aria-label="选择流程图" @change="onDiagramChange">
            <option v-for="(item, index) in diagrams" :key="item.id" :value="item.id">
              {{ diagramOptionLabel(item, index) }}
            </option>
          </select>
          <div class="flow-actions">
            <button type="button" class="flow-btn" title="缩小" aria-label="缩小流程图" @click="zoomBy(0.85)">−</button>
            <span class="flow-zoom" title="当前显示比例">{{ zoomPercent }}%</span>
            <button type="button" class="flow-btn" title="放大" aria-label="放大流程图" @click="zoomBy(1.15)">＋</button>
            <button type="button" class="flow-btn" :class="{ 'is-on': fitMode === 'width' }" title="适应宽度" aria-label="适应宽度" @click="fitWidth">
              <Scan :size="14" />
            </button>
            <button type="button" class="flow-btn" title="重置视图" aria-label="重置视图" @click="resetView">
              <RefreshCw :size="14" />
            </button>
            <button
              v-if="scene.notes.length"
              type="button"
              class="flow-btn flow-toggle"
              :class="{ 'is-on': showAnnotations }"
              :aria-pressed="showAnnotations"
              :title="showAnnotations ? '隐藏注释' : '显示注释'"
              :aria-label="showAnnotations ? '隐藏注释' : '显示注释'"
              @click="showAnnotations = !showAnnotations"
            >
              <MessageSquareText :size="14" />
            </button>
            <button
              v-if="scene.nodes.length || scene.lanes.length"
              type="button"
              class="flow-btn flow-toggle"
              :class="{ 'is-on': showMinimap }"
              :aria-pressed="showMinimap"
              title="迷你地图"
              aria-label="切换迷你地图"
              @click="showMinimap = !showMinimap"
            >
              <MapIcon :size="14" />
            </button>
            <button
              type="button"
              class="flow-btn flow-text flow-edit-toggle"
              :class="{ 'is-on': editOn }"
              :aria-pressed="editOn"
              :title="editOn ? '校验并保存本次编辑' : '编辑泳道图（结构化 / 自由），仅本机展示，不改模型数据'"
              @click="toggleEdit"
            >
              <Pencil :size="13" /><span>{{ editOn ? '完成编辑' : '编辑' }}</span>
            </button>
            <button type="button" class="flow-btn flow-text" title="导出 SVG 矢量图" :disabled="exportBusy === 'png'" @click="exportSvg">
              <Download :size="13" /><span>SVG</span>
            </button>
            <button type="button" class="flow-btn flow-text" title="导出 PNG 图片" :disabled="exportBusy === 'png'" @click="exportPng">
              <Download :size="13" /><span>{{ exportBusy === 'png' ? '…' : 'PNG' }}</span>
            </button>
            <button
              type="button"
              class="flow-btn flow-expand"
              :title="editOn ? '退出编辑（未完成的修改将丢失）' : expanded ? '退出全屏（Esc）' : '全屏查看'"
              :aria-label="editOn ? '退出编辑' : expanded ? '退出全屏' : '全屏查看'"
              @click="toggleFullscreenOrExit"
            >
              <Minimize2 v-if="expanded" :size="14" /><Maximize2 v-else :size="14" />
              <span>{{ editOn ? '退出' : expanded ? '关闭' : '全屏' }}</span>
            </button>
          </div>
        </div>
        <div v-if="editOn" class="flow-editbar">
          <div class="segmented flow-edit-modes" role="group" aria-label="编辑方式">
            <button
              type="button"
              :class="{ 'is-on': editMode === 'structured' }"
              :aria-pressed="editMode === 'structured'"
              title="结构化编辑：节点吸附泳道中央、连线+1锚点自动均分、折线段对齐 4px 网格、起止文字环绕吸附"
              @click="setEditMode('structured')"
            >结构化编辑</button>
            <button
              type="button"
              :class="{ 'is-on': editMode === 'free' }"
              :aria-pressed="editMode === 'free'"
              title="自由编辑：节点、文字、折线段均可任意摆放与调整，不套用吸附规则"
              @click="setEditMode('free')"
            >自由编辑</button>
          </div>
          <span class="editbar-sep" aria-hidden="true"></span>
          <button type="button" class="flow-btn" title="添加任务节点" @click="addFlowNode('task')"><Plus :size="12" /><span>任务</span></button>
          <button type="button" class="flow-btn" title="添加判断（网关）节点" @click="addFlowNode('gateway')"><Plus :size="12" /><span>判断</span></button>
          <button type="button" class="flow-btn" title="添加起点" @click="addFlowNode('start')"><Plus :size="12" /><span>起点</span></button>
          <button type="button" class="flow-btn" title="添加终点" @click="addFlowNode('end')"><Plus :size="12" /><span>终点</span></button>
          <button type="button" class="flow-btn" :disabled="!editSel" title="删除选中的节点或连线（Delete）" @click="deleteEditSelection"><Trash2 :size="12" /><span>删除</span></button>
          <button type="button" class="flow-btn" :class="{ 'has-edits': hasEdits }" :disabled="!hasEdits" title="放弃本图全部手动编辑，恢复自动布局" @click="resetFlowEdits"><RotateCcw :size="12" /><span>还原</span></button>
          <span class="editbar-hint" :title="editMode === 'structured'
            ? '拖拽节点：吸附目标泳道中线与目标列；向左插入时新建一个节点列，目标列及右侧所有泳道节点全部右移 · 悬停节点从 + 端口拖出连线：两端实时模拟“光标所在边 +1 锚点”自动均分，松开吸附 · 拖拽起点/终点文字：沿圆环绕行并保持净空，接近正上/下/左/右轻微吸附 · 点选或悬停连线后拖拽段锚点：横线上下拖、竖线左右拖，对齐 4px 网格'
            : '自由拖拽：节点任意摆放并跟随光标 · 连线端口随光标投影在边上 · 文字框任意移动 · 折线段锚点任意微调'">
            {{ editMode === 'structured' ? '拖节点换泳道 / 向左拖到其他节点前会新增一列并把右侧所有节点右移 · 从 + 端口拖出连线自动均分锚点 · 拖文字绕圆吸附 · 拖折线段锚点按 4px 网格' : '节点 / 文字 / 连线端与折线段均可任意拖拽，不套用吸附规则' }}
            <em class="editbar-local">仅本机展示</em>
          </span>
        </div>
        <p v-if="editValidationNotice || notice" class="flow-notice">
          <Info :size="14" />
          <span>{{ editValidationNotice || notice }}</span>
        </p>
        <div ref="wrapRef" class="flow-canvas-wrap">
          <svg
            ref="svgRef"
            :viewBox="`0 0 ${viewW} ${viewH}`"
            preserveAspectRatio="xMidYMid meet"
            role="img"
            :aria-label="selectedDiagramTitle"
            :font-family="FLOW_FONT_STACK"
            :class="{ dragging, 'is-editing': editing, 'is-linking': flowDrag?.kind === 'link' }"
            @pointerdown="onPointerDown"
            @pointermove="onPointerMove"
            @pointerup="onPointerUp"
            @pointercancel="onPointerCancel"
            @pointerleave="onCanvasLeave"
            @wheel.prevent="onWheel"
          >
            <defs>
              <marker :id="`${markerId}-end`" viewBox="0 0 10 10" refX="10" refY="5" markerWidth="10" markerHeight="10" markerUnits="userSpaceOnUse" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" :fill="FLOW_TOKENS.edge" />
              </marker>
              <marker :id="`${markerId}-start`" viewBox="0 0 10 10" refX="10" refY="5" markerWidth="10" markerHeight="10" markerUnits="userSpaceOnUse" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" :fill="FLOW_TOKENS.edge" />
              </marker>
              <marker :id="`${markerId}-accent`" viewBox="0 0 10 10" refX="10" refY="5" markerWidth="10" markerHeight="10" markerUnits="userSpaceOnUse" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#a8071a" />
              </marker>
            </defs>
            <g class="flow-scene" :class="{ 'has-lane': Boolean(activeLaneId) }" :transform="viewTransform">
              <g :key="diagramKey" ref="innerRef" class="flow-scene-inner" :transform="scene.sceneOffset">
                <g class="flow-lanes">
                  <rect
                    :x="scene.table.x"
                    :y="scene.table.y"
                    :width="scene.table.w"
                    :height="scene.table.h"
                    :rx="FLOW_TOKENS.tableRadius"
                    fill="#ffffff"
                  />
                  <template v-for="lane in scene.lanes" :key="`lane-bg-${lane.id}`">
                    <rect
                      class="lane-bg"
                      :class="{
                        'is-lane-active': activeLaneId === lane.id,
                        'is-lane-dim': Boolean(activeLaneId) && activeLaneId !== lane.id,
                        'is-lane-drop': dropLaneId === lane.id,
                      }"
                      :x="scene.table.x"
                      :y="lane.y"
                      :width="scene.table.w"
                      :height="lane.h"
                      :fill="lane.fill"
                    />
                    <rect
                      class="lane-head"
                      :class="{ 'is-lane-dim': Boolean(activeLaneId) && activeLaneId !== lane.id }"
                      :x="scene.table.x"
                      :y="lane.y"
                      :width="lane.headerW"
                      :height="lane.h"
                      :fill="FLOW_TOKENS.headerFill"
                    />
                  </template>
                  <line
                    v-for="(lineY, lineIndex) in scene.laneLines"
                    :key="`lane-line-${lineIndex}`"
                    :x1="scene.table.x"
                    :y1="lineY"
                    :x2="scene.table.x + scene.table.w"
                    :y2="lineY"
                    :stroke="FLOW_TOKENS.laneLine"
                    stroke-width="1.2"
                  />
                  <line
                    v-if="scene.lanes.length"
                    :x1="scene.table.x + scene.table.headerW"
                    :y1="scene.table.y"
                    :x2="scene.table.x + scene.table.headerW"
                    :y2="scene.table.y + scene.table.h"
                    :stroke="FLOW_TOKENS.headerLine"
                    stroke-width="1.2"
                  />
                  <rect
                    :x="scene.table.x"
                    :y="scene.table.y"
                    :width="scene.table.w"
                    :height="scene.table.h"
                    :rx="FLOW_TOKENS.tableRadius"
                    fill="none"
                    :stroke="FLOW_TOKENS.tableStroke"
                    :stroke-width="FLOW_TOKENS.tableStrokeWidth"
                  />
                </g>

                <g class="flow-lane-labels">
                  <g
                    v-for="lane in scene.lanes"
                    :key="`lane-label-${lane.id}`"
                    class="flow-lane-label"
                    :class="{ 'is-active': activeLaneId === lane.id, 'is-dim': Boolean(activeLaneId) && activeLaneId !== lane.id }"
                    :data-lane-id="lane.id"
                    role="button"
                    tabindex="0"
                    :aria-pressed="activeLaneId === lane.id"
                    :aria-label="`高亮泳道 ${lane.name}`"
                    @keydown.enter.prevent.stop="toggleLane(lane.id)"
                    @keydown.space.prevent.stop="toggleLane(lane.id)"
                  >
                    <title>点击高亮泳道：{{ lane.name }}</title>
                    <rect
                      class="lane-hit"
                      :x="scene.table.x"
                      :y="lane.y"
                      :width="lane.headerW"
                      :height="lane.h"
                      rx="0"
                      fill="transparent"
                      stroke="none"
                    />
                    <text
                      v-for="(line, lineIndex) in lane.lines"
                      :key="`${lane.id}-line-${lineIndex}`"
                      :x="lane.textX"
                      :y="lane.firstLineY + lineIndex * lane.lineHeight"
                      :font-size="lane.fontSize"
                      font-weight="700"
                      :fill="FLOW_TOKENS.headerText"
                      text-anchor="middle"
                      class="lane-text"
                    >{{ line }}</text>
                  </g>
                </g>

                <g class="flow-edges">
                  <path
                    v-for="edge in scene.edges"
                    :key="edge.id"
                    :d="edge.d"
                    :data-edge-id="edge.id"
                    fill="none"
                    :stroke="FLOW_TOKENS.edge"
                    :stroke-width="FLOW_TOKENS.edgeWidth"
                    stroke-linejoin="round"
                    stroke-linecap="round"
                    :class="{
                      'is-dim': edgeDim(edge),
                      'is-selected': edgeSelected(edge) || editEdgeSelected(edge),
                      'is-hover': editing && hoverEdgeId === edge.id,
                      'is-seg-dragging': segDraggingEdgeId === edge.id,
                    }"
                    :marker-start="edge.arrowStart ? `url(#${markerId}-start)` : undefined"
                    :marker-end="edge.arrowEnd ? `url(#${markerId}-end)` : undefined"
                  />
                  <path
                    v-if="segPreview"
                    class="flow-seg-preview"
                    :d="segPreview"
                    fill="none"
                    stroke="#a8071a"
                    stroke-width="2"
                    stroke-linejoin="round"
                    stroke-linecap="round"
                  />
                </g>

                <g v-if="editing" class="flow-edge-hits flow-edit-only">
                  <path
                    v-for="edge in scene.edges"
                    :key="`hit-${edge.id}`"
                    :d="edge.d"
                    fill="none"
                    stroke="transparent"
                    stroke-width="14"
                    :data-edge-hit="edge.id"
                    @pointerdown="onEdgeHitDown(edge, $event)"
                    @pointerup.stop
                  />
                </g>

                <g class="flow-pills">
                  <g
                    v-for="pill in scene.pills"
                    :key="`pill-${pill.edgeId}`"
                    class="flow-pill"
                    :class="{ 'is-dim': pillDim(pill) }"
                    :data-pill-edge="pill.edgeId"
                  >
                    <rect
                      :x="pill.x"
                      :y="pill.y"
                      :width="pill.w"
                      :height="pill.h"
                      :rx="Math.min(9, pill.h / 2)"
                      :fill="FLOW_TOKENS.pillFill"
                      :stroke="FLOW_TOKENS.pillStroke"
                      stroke-width="1"
                    />
                    <text
                      v-for="(line, lineIndex) in pill.lines"
                      :key="`${pill.edgeId}-p-${lineIndex}`"
                      :x="pill.cx"
                      :y="pill.firstLineY + lineIndex * pill.lineHeight"
                      :font-size="pill.fontSize"
                      font-weight="700"
                      :fill="FLOW_TOKENS.pillText"
                      text-anchor="middle"
                    >{{ line }}</text>
                  </g>
                </g>

                <g v-show="showAnnotations" class="flow-notes">
                  <template v-if="scene.notesBox">
                    <rect
                      :x="scene.notesBox.x"
                      :y="scene.notesBox.y"
                      :width="scene.notesBox.w"
                      :height="scene.notesBox.h"
                      rx="8"
                      :fill="FLOW_TOKENS.noteFill"
                      :stroke="FLOW_TOKENS.noteStroke"
                      stroke-width="1"
                    />
                    <text
                      v-if="scene.notesTitle"
                      :x="scene.notesTitle.x"
                      :y="scene.notesTitle.y"
                      font-size="13"
                      font-weight="700"
                      :fill="FLOW_TOKENS.noteTitle"
                    >{{ scene.notesTitle.text }}</text>
                    <g v-for="note in scene.notes" :key="`note-${note.id}`">
                      <rect
                        :x="note.x"
                        :y="note.y"
                        :width="note.w"
                        :height="note.h"
                        rx="6"
                        fill="#ffffff"
                        :stroke="FLOW_TOKENS.noteStroke"
                        stroke-width="1"
                      />
                      <text
                        v-for="(line, lineIndex) in note.lines"
                        :key="`${note.id}-n-${lineIndex}`"
                        :x="note.textX"
                        :y="note.firstLineY + lineIndex * note.lineHeight"
                        :font-size="note.fontSize"
                        :fill="FLOW_TOKENS.noteText"
                      >{{ line }}</text>
                    </g>
                  </template>
                </g>

                <g class="flow-legend">
                  <template v-for="item in scene.legend.items" :key="`legend-${item.key}`">
                    <circle
                      v-if="item.key === 'start'"
                      :cx="item.x + 11"
                      :cy="legendCy"
                      r="9"
                      :fill="FLOW_TOKENS.eventFill"
                      :stroke="FLOW_TOKENS.startStroke"
                      :stroke-width="FLOW_TOKENS.startStrokeWidth"
                    />
                    <circle
                      v-else-if="item.key === 'end'"
                      :cx="item.x + 11"
                      :cy="legendCy"
                      r="9"
                      :fill="FLOW_TOKENS.eventFill"
                      :stroke="FLOW_TOKENS.endStroke"
                      :stroke-width="FLOW_TOKENS.endStrokeWidth"
                    />
                    <rect
                      v-else-if="item.key === 'task'"
                      :x="item.x + 1"
                      :y="legendCy - 8"
                      width="22"
                      height="16"
                      rx="4"
                      :fill="FLOW_TOKENS.taskFill"
                      :stroke="FLOW_TOKENS.taskStroke"
                      :stroke-width="FLOW_TOKENS.taskStrokeWidth"
                    />
                    <polygon
                      v-else-if="item.key === 'gateway'"
                      :points="legendGatewayPoints(item)"
                      :fill="FLOW_TOKENS.gatewayFill"
                      :stroke="FLOW_TOKENS.gatewayStroke"
                      :stroke-width="FLOW_TOKENS.gatewayStrokeWidth"
                    />
                    <line
                      v-else
                      :x1="item.x + 2"
                      :y1="legendCy"
                      :x2="item.x + 24"
                      :y2="legendCy"
                      :stroke="FLOW_TOKENS.edge"
                      :stroke-width="FLOW_TOKENS.edgeWidth"
                      :marker-end="`url(#${markerId}-end)`"
                    />
                    <text
                      :x="item.textX"
                      :y="legendTextY"
                      :font-size="FLOW_SIZES.legendFont"
                      :fill="FLOW_TOKENS.legendText"
                    >{{ item.label }}</text>
                  </template>
                </g>

                <g class="flow-nodes">
                  <g
                    v-for="node in scene.nodes"
                    :key="node.id"
                    class="flow-node"
                    :class="[node.kind, node.type, {
                      'is-selected': selectedNodeId === node.id || (editing && editSel?.kind === 'node' && editSel.id === node.id),
                      'is-dim': Boolean(activeLaneId) && node.laneId !== activeLaneId,
                      'is-lane': Boolean(activeLaneId) && node.laneId === activeLaneId,
                      'is-edit': editing,
                      'is-dragging': nodeDragging(node),
                      'is-link-target': linkTargetId === node.id,
                      'is-label-drag': labelDragging(node),
                    }]"
                    :data-node-id="node.id"
                    :data-node-kind="node.kind"
                    :transform="nodeDragTransform(node)"
                    role="button"
                    tabindex="0"
                    :aria-label="`查看流程节点 ${node.displayName}`"
                    :aria-pressed="selectedNodeId === node.id"
                    @keydown="onNodeKey(node, $event)"
                    @pointerdown="onFlowNodeDown(node, $event)"
                  >
                    <title>{{ node.name }}</title>
                    <polygon
                      v-if="node.kindShape === 'gateway'"
                      :points="node.shapePoints"
                      :fill="node.fill"
                      :stroke="node.stroke"
                      :stroke-width="node.strokeWidth"
                      stroke-linejoin="round"
                    />
                    <ellipse
                      v-else-if="node.kindShape === 'ellipse'"
                      :cx="node.cx"
                      :cy="node.cy"
                      :rx="node.radius"
                      :ry="node.radius"
                      :fill="node.fill"
                      :stroke="node.stroke"
                      :stroke-width="node.strokeWidth"
                    />
                    <rect
                      v-else
                      :x="node.x"
                      :y="node.y"
                      :width="node.w"
                      :height="node.h"
                      :rx="FLOW_TOKENS.taskRadius"
                      :fill="node.fill"
                      :stroke="node.stroke"
                      :stroke-width="node.strokeWidth"
                    />
                    <text
                      v-for="(line, lineIndex) in node.lines"
                      :key="`${node.id}-line-${lineIndex}`"
                      :x="node.textX"
                      :y="node.textFirstY + lineIndex * node.lineHeight"
                      :font-size="node.fontSize"
                      :font-weight="node.fontWeight"
                      :fill="node.textFill"
                      text-anchor="middle"
                      class="node-text"
                    >{{ line }}</text>
                  </g>
                </g>

                <g v-if="editing" class="flow-edit-layer flow-edit-only">
                  <!-- 连线创建预览：虚线曲线 + 两端锚点 + 预测槽位（实心点为新增锚点） -->
                  <g v-if="linkPreview" class="flow-link-preview">
                    <path
                      class="link-curve"
                      :d="linkPreview.path"
                      fill="none"
                      stroke="#a8071a"
                      stroke-width="1.8"
                      stroke-dasharray="6 4"
                      stroke-linecap="round"
                      :marker-end="linkPreview.valid ? `url(#${markerId}-accent)` : undefined"
                    />
                    <circle
                      v-for="slot in linkPreview.fromSlots"
                      :key="`fs-${slot.edgeId || 'new'}`"
                      class="slot-dot"
                      :class="{ 'is-new': !slot.edgeId }"
                      :cx="slot.point.x"
                      :cy="slot.point.y"
                      :r="slot.edgeId ? 3 : 4.2"
                    />
                    <circle
                      v-for="slot in linkPreview.toSlots"
                      :key="`ts-${slot.edgeId || 'new'}`"
                      class="slot-dot"
                      :class="{ 'is-new': !slot.edgeId }"
                      :cx="slot.point.x"
                      :cy="slot.point.y"
                      :r="slot.edgeId ? 3 : 4.2"
                    />
                    <circle class="anchor-ring" :cx="linkPreview.a.x" :cy="linkPreview.a.y" r="7.5" />
                    <circle v-if="linkPreview.valid" class="anchor-ring" :cx="linkPreview.b.x" :cy="linkPreview.b.y" r="7.5" />
                  </g>
                  <!-- 起点/终点文字拖拽幽灵 -->
                  <g v-if="labelGhost" class="flow-label-ghost" :class="{ 'is-snapped': labelGhost.snapped }">
                    <rect :x="labelGhost.x" :y="labelGhost.y" :width="labelGhost.w" :height="labelGhost.h" rx="4" />
                    <text
                      v-for="(line, lineIndex) in labelGhost.lines"
                      :key="`lg-${lineIndex}`"
                      :x="labelGhost.cx"
                      :y="labelGhost.firstLineY + lineIndex * labelGhost.lineHeight"
                      :font-size="labelGhost.fontSize"
                      :font-weight="labelGhost.fontWeight"
                      text-anchor="middle"
                    >{{ line }}</text>
                  </g>
                  <!-- 起点/终点名称拖拽热区 -->
                  <template v-if="!flowDrag">
                    <rect
                      v-for="hit in labelHitNodes"
                      :key="`lh-${hit.node.id}`"
                      class="flow-label-hit"
                      :x="hit.x"
                      :y="hit.y"
                      :width="hit.w"
                      :height="hit.h"
                      rx="5"
                      :data-node-id="hit.node.id"
                      :data-label-node="hit.node.id"
                      @pointerdown="onLabelDown(hit.node, $event)"
                    >
                      <title>拖拽移动「{{ hit.node.displayName }}」文字位置</title>
                    </rect>
                  </template>
                  <!-- 端口手柄：悬停或选中节点时在四边中点外侧显示，拖出即创建连线 -->
                  <g
                    v-for="handle in portHandles"
                    :key="handle.key"
                    class="flow-port-handle"
                    :data-node-id="handle.nodeId"
                    :data-port-side="handle.side"
                    :transform="`translate(${handle.x} ${handle.y})`"
                    @pointerdown="onPortDown(handle.nodeId, handle.side, $event)"
                  >
                    <title>拖到目标节点创建连线（{{ handle.side === 'right' ? '右' : handle.side === 'left' ? '左' : handle.side === 'top' ? '上' : '下' }}侧）</title>
                    <circle class="port-disc" r="7.5" />
                    <path d="M -3.2 0 H 3.2 M 0 -3.2 V 3.2" />
                  </g>
                  <!-- 折线段拖动锚点：选中或悬停连线后，在中间段（不直接连接节点的段）显示 -->
                  <g
                    v-for="handle in segHandles"
                    :key="handle.key"
                    class="flow-seg-handle"
                    :class="[
                      handle.horizontal ? 'is-horizontal' : 'is-vertical',
                      { 'is-active': flowDrag?.kind === 'seg' && flowDrag.segIndex === handle.segIndex && flowDrag.edgeId === handle.edgeId },
                    ]"
                    :data-seg-edge="handle.edgeId"
                    :data-seg-index="handle.segIndex"
                    :transform="`translate(${handle.x} ${handle.y})`"
                    @pointerdown="onSegHandleDown(handle, $event)"
                  >
                    <title>{{ handle.horizontal ? '上下拖动调整横线段' : '左右拖动调整竖线段' }}</title>
                    <circle class="seg-disc" r="7.5" />
                    <path v-if="handle.horizontal" class="seg-glyph" d="M 0 -3.4 V 3.4 M -2.4 -1.4 L 0 -3.8 L 2.4 -1.4 M -2.4 1.4 L 0 3.8 L 2.4 1.4" />
                    <path v-else class="seg-glyph" d="M -3.4 0 H 3.4 M -1.4 -2.4 L -3.8 0 L -1.4 2.4 M 1.4 -2.4 L 3.8 0 L 1.4 2.4" />
                  </g>
                </g>
              </g>
            </g>
          </svg>

          <Transition name="flow-fade">
            <div v-if="editing && editSel" class="flow-edit-panel" aria-label="编辑属性" @pointerdown.stop>
              <template v-if="editSel.kind === 'node'">
                <div class="edit-panel-head">
                  <span class="edit-panel-kind">节点</span>
                  <button type="button" class="edit-icon-btn" title="删除节点（Delete）" aria-label="删除节点" @click="deleteEditSelection">
                    <Trash2 :size="13" />
                  </button>
                </div>
                <label class="edit-field">
                  <span>名称</span>
                  <input type="text" :value="editNodeName" placeholder="节点名称" @change="onNodeNameInput" @keydown.enter="blurTarget" />
                </label>
                <label class="edit-field">
                  <span>类型</span>
                  <select :value="editNodeType" @change="onNodeTypeChange">
                    <option v-for="opt in NODE_TYPE_OPTIONS" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
                  </select>
                </label>
                <label v-if="scene.lanes.length" class="edit-field">
                  <span>泳道</span>
                  <select :value="editNodeLaneId" @change="onNodeLaneChange">
                    <option v-for="lane in scene.lanes" :key="`panel-lane-${lane.id}`" :value="lane.id">{{ lane.name }}</option>
                  </select>
                </label>
              </template>
              <template v-else>
                <div class="edit-panel-head">
                  <span class="edit-panel-kind">连线</span>
                  <button type="button" class="edit-icon-btn" title="删除连线（Delete）" aria-label="删除连线" @click="deleteEditSelection">
                    <Trash2 :size="13" />
                  </button>
                </div>
                <div class="edit-route" :title="editEdgeRouteText">{{ editEdgeRouteText }}</div>
                <label class="edit-field">
                  <span>标签</span>
                  <input type="text" :value="editEdgeLabel" placeholder="分支 / 条件文字（可留空）" @change="onEdgeLabelInput" @keydown.enter="blurTarget" />
                </label>
                <button v-if="editEdgeHasManual" type="button" class="edit-link-btn" @click="resetEdgeRoute(editSel?.id || '')">恢复自动走线</button>
              </template>
            </div>
          </Transition>

          <Transition name="flow-fade">
            <div v-if="activeLaneId" class="flow-lane-chip">
              <span>已高亮泳道：<b>{{ activeLaneName || activeLaneId }}</b></span>
              <button type="button" @click="activeLaneId = ''">显示全部</button>
            </div>
          </Transition>

          <Transition name="flow-fade">
            <div v-if="sparseMessage && !editing" class="flow-sparse">
              <Info :size="14" />
              <span>{{ sparseMessage }}</span>
            </div>
          </Transition>

          <div
            v-if="showMinimap && (scene.nodes.length || scene.lanes.length)"
            ref="minimapBoxRef"
            class="flow-minimap"
            aria-label="迷你地图，可拖拽定位视口"
            @pointerdown="onMinimapDown"
            @pointermove="onMinimapMove"
            @pointerup="onMinimapUp"
            @pointercancel="onMinimapUp"
            @wheel.stop
          >
            <svg :viewBox="`0 0 ${viewW} ${viewH}`" preserveAspectRatio="xMidYMid meet" aria-hidden="true">
              <rect :x="0" :y="0" :width="viewW" :height="viewH" fill="#ffffff" />
              <g :transform="scene.sceneOffset">
                <rect
                  :x="scene.table.x"
                  :y="scene.table.y"
                  :width="scene.table.w"
                  :height="scene.table.h"
                  :rx="FLOW_TOKENS.tableRadius"
                  fill="#f7f9fc"
                  :stroke="FLOW_TOKENS.laneLine"
                  stroke-width="4"
                />
                <rect
                  v-for="lane in scene.lanes"
                  :key="`mini-lane-${lane.id}`"
                  :x="scene.table.x"
                  :y="lane.y"
                  :width="scene.table.w"
                  :height="lane.h"
                  :fill="lane.fill"
                />
                <template v-for="node in scene.nodes" :key="`mini-node-${node.id}`">
                  <rect
                    v-if="node.kindShape === 'rect'"
                    :x="node.x"
                    :y="node.y"
                    :width="node.w"
                    :height="node.h"
                    rx="10"
                    :fill="miniNodeFill(node)"
                  />
                  <ellipse
                    v-else-if="node.kindShape === 'ellipse'"
                    :cx="node.cx"
                    :cy="node.cy"
                    :rx="node.radius"
                    :ry="node.radius"
                    :fill="miniNodeFill(node)"
                  />
                  <polygon
                    v-else
                    :points="node.shapePoints"
                    :fill="miniNodeFill(node)"
                  />
                </template>
              </g>
              <rect
                v-if="minimapView.w > 0 && minimapView.h > 0"
                :x="minimapView.x"
                :y="minimapView.y"
                :width="minimapView.w"
                :height="minimapView.h"
                fill="rgba(176, 58, 58, 0.1)"
                stroke="#b04a4a"
                :stroke-width="Math.max(4, viewW / 220)"
              />
            </svg>
            <span class="flow-minimap-tag">MAP</span>
          </div>
        </div>
        <div class="flow-foot">
          <span>共 {{ scene.diagnostics.nodeCount }} 个流程节点 · {{ scene.edges.length }} 条连线 · {{ scene.lanes.length }} 条泳道</span>
          <span v-if="hasEdits" class="flow-foot-edited" title="手动编辑仅保存在本机浏览器，不修改模型数据">已应用本机手动编辑</span>
          <span class="flow-foot-hint">{{ editing
            ? '拖节点换泳道 · 悬停节点拖 + 连线 · 选中连线拖段锚点 · Delete 删除 · Esc 取消'
            : '滚轮缩放 · 拖拽平移 · 点击节点查看浅层详情 · 点击泳道标签高亮' }}</span>
          <span v-if="exportError" class="flow-export-error" role="alert">{{ exportError }}</span>
        </div>
      </section>
    </Teleport>
  </div>
  <p v-else class="muted">{{ emptyText }}</p>
</template>

<style scoped>
.process-flow-root {
  width: 100%;
  min-width: 0;
}

.flow-frame {
  display: flex;
  flex-direction: column;
  height: 580px;
  max-height: 74vh;
  min-height: 320px;
  background: #fff;
  border: 1px solid var(--line, #e3e7ee);
  border-radius: 10px;
  overflow: hidden;
  box-shadow: 0 1px 2px rgba(20, 30, 50, 0.04);
}

.flow-frame.expanded {
  position: fixed;
  inset: 20px;
  z-index: 131;
  height: auto;
  max-height: none;
  min-height: 0;
  border-radius: 12px;
  box-shadow: 0 24px 70px rgba(24, 34, 48, 0.34);
  animation: flow-frame-in 0.2s cubic-bezier(0.2, 0.75, 0.25, 1) both;
}

.flow-backdrop {
  position: fixed;
  inset: 0;
  z-index: 130;
  background: rgba(32, 42, 50, 0.42);
  animation: flow-backdrop-in 0.18s ease both;
}

.flow-tools {
  flex: none;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 9px 12px;
  border-bottom: 1px solid #eef0f4;
  background: #fbfcfd;
}

.flow-title {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
  flex: 1 1 180px;
}

.flow-title strong {
  font-size: 13.5px;
  font-weight: 700;
  color: #28303b;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.flow-title small {
  font-size: 11.5px;
  color: #8d97a7;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.flow-tools select {
  height: 30px;
  max-width: 190px;
  padding: 0 8px;
  border: 1px solid #d9dee6;
  border-radius: 6px;
  background: #fff;
  color: #333b47;
  font-size: 12.5px;
}

.flow-actions {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
  margin-left: auto;
}

.flow-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 3px;
  min-width: 28px;
  height: 28px;
  padding: 0 7px;
  border: 1px solid #d9dee6;
  border-radius: 6px;
  background: #fff;
  color: #4a5361;
  font-size: 12px;
  line-height: 1;
  cursor: pointer;
  transition: border-color 0.16s ease, color 0.16s ease, background-color 0.16s ease, transform 0.12s ease;
}

.flow-btn:hover {
  border-color: #c3b2b2;
  color: #8f2020;
  background: #fff9f9;
}

.flow-btn:active {
  transform: scale(0.94);
}

.flow-btn:disabled {
  opacity: 0.5;
  cursor: default;
}

.flow-btn.is-on {
  border-color: #e0a3a3;
  background: #fff2f2;
  color: #a00000;
}

.flow-btn:focus-visible,
.flow-lane-label:focus-visible,
.flow-node:focus-visible {
  outline: none;
}

.flow-btn:focus-visible {
  box-shadow: 0 0 0 2px rgba(160, 36, 36, 0.22);
}

.flow-zoom {
  min-width: 42px;
  text-align: center;
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  color: #6b7585;
}

.flow-notice {
  flex: none;
  display: flex;
  align-items: flex-start;
  gap: 7px;
  margin: 0;
  padding: 8px 12px;
  border-bottom: 1px solid #dbe8f5;
  background: #f2f8ff;
  color: #36587a;
  font-size: 12px;
  line-height: 1.6;
  animation: flow-notice-in 0.2s ease both;
}

.flow-notice svg {
  flex: none;
  margin-top: 2px;
}

.flow-canvas-wrap {
  position: relative;
  flex: 1 1 auto;
  min-height: 0;
  background: radial-gradient(circle, #dde3ec 1px, transparent 1px), #f8fafc;
  background-size: 16px 16px;
  overflow: hidden;
}

.flow-canvas-wrap > svg {
  display: block;
  width: 100%;
  height: 100%;
  cursor: grab;
  touch-action: none;
  user-select: none;
}

.flow-canvas-wrap > svg.dragging {
  cursor: grabbing;
}

.flow-canvas-wrap > svg.is-linking {
  cursor: crosshair;
}

.flow-scene {
  transition: none;
}

.flow-scene-inner {
  animation: flow-scene-in 0.26s ease both;
}

.flow-lanes rect,
.flow-lanes line {
  pointer-events: none;
  transition: opacity 0.18s ease, fill 0.18s ease;
}

.flow-lanes .lane-bg.is-lane-dim {
  opacity: 0.45;
}

.flow-lanes .lane-bg.is-lane-active {
  fill: #fdf4f3;
}

.flow-lanes .lane-bg.is-lane-drop {
  fill: #fbecea;
}

.flow-lanes .lane-head.is-lane-dim {
  opacity: 0.6;
}

.flow-lane-label {
  cursor: pointer;
  transition: opacity 0.18s ease;
}

.flow-lane-label .lane-hit {
  fill: transparent;
  stroke: transparent;
  stroke-width: 1.5;
  pointer-events: all;
  transition: fill 0.16s ease, stroke 0.16s ease;
}

.flow-lane-label:hover .lane-hit {
  fill: rgba(176, 58, 58, 0.06);
}

.flow-lane-label.is-active .lane-hit {
  fill: rgba(176, 58, 58, 0.12);
  stroke: #c06060;
}

.flow-lane-label.is-dim {
  opacity: 0.45;
}

.flow-lane-label:focus-visible .lane-hit {
  stroke: #a00000;
  stroke-width: 2;
}

.flow-lane-label text {
  pointer-events: none;
  user-select: none;
}

.flow-edges path {
  pointer-events: none;
  transition: opacity 0.18s ease, stroke 0.16s ease, stroke-width 0.16s ease;
}

.flow-edges path.is-dim {
  opacity: 0.15;
}

.flow-edges path.is-selected {
  stroke: #b04a4a;
  stroke-width: 2.1;
}

.flow-edges path.is-hover {
  stroke: #b04a4a;
  stroke-width: 2;
}

.flow-edges path.is-seg-dragging {
  opacity: 0.22;
}

.flow-edges path.flow-seg-preview {
  pointer-events: none;
}

.flow-pills,
.flow-notes,
.flow-legend {
  pointer-events: none;
}

.flow-pill {
  transition: opacity 0.18s ease;
}

.flow-pill.is-dim {
  opacity: 0.2;
}

.flow-pills text,
.flow-notes text,
.flow-legend text {
  user-select: none;
}

.flow-nodes .flow-node {
  cursor: pointer;
  outline: none;
  transition: opacity 0.18s ease;
}

.flow-nodes .flow-node.is-dim {
  opacity: 0.2;
}

.flow-nodes .flow-node > rect,
.flow-nodes .flow-node > polygon,
.flow-nodes .flow-node > ellipse {
  transition: filter 0.16s ease, stroke 0.16s ease, stroke-width 0.16s ease;
}

.flow-nodes .flow-node:hover > rect,
.flow-nodes .flow-node:hover > polygon,
.flow-nodes .flow-node:hover > ellipse {
  filter: drop-shadow(0 2px 4px rgba(40, 60, 90, 0.22));
}

.flow-nodes .flow-node.is-selected > rect,
.flow-nodes .flow-node.is-selected > polygon,
.flow-nodes .flow-node.is-selected > ellipse {
  filter: drop-shadow(0 2px 5px rgba(192, 0, 0, 0.28));
}

.flow-nodes .flow-node.is-selected > rect,
.flow-nodes .flow-node.is-selected > polygon {
  stroke-width: 2.6;
}

.flow-nodes .flow-node.is-selected > ellipse {
  stroke-width: 3;
}

.flow-nodes .flow-node:focus-visible > rect,
.flow-nodes .flow-node:focus-visible > polygon {
  stroke: #11685f;
  stroke-width: 2.4;
}

.flow-nodes .flow-node:focus-visible > ellipse {
  stroke: #11685f;
}

.flow-nodes .flow-node.is-edit {
  cursor: move;
}

.flow-nodes .flow-node.is-dragging {
  cursor: grabbing;
}

.flow-nodes .flow-node.is-dragging > rect,
.flow-nodes .flow-node.is-dragging > polygon,
.flow-nodes .flow-node.is-dragging > ellipse {
  stroke: #a8071a;
  stroke-width: 2.2;
  filter: drop-shadow(0 6px 10px rgba(60, 30, 30, 0.28));
}

.flow-nodes .flow-node.is-link-target > rect,
.flow-nodes .flow-node.is-link-target > polygon,
.flow-nodes .flow-node.is-link-target > ellipse {
  stroke: #a8071a;
  stroke-width: 2.2;
  stroke-dasharray: 5 3;
  filter: drop-shadow(0 0 6px rgba(168, 7, 26, 0.28));
}

.flow-nodes .flow-node .node-text {
  transition: opacity 0.12s ease;
}

.flow-nodes .flow-node.is-label-drag .node-text {
  opacity: 0;
}

.flow-nodes text {
  user-select: none;
}

/* ---------- 编辑模式：工具条 / 属性面板 ---------- */
.flow-editbar {
  flex: none;
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
  padding: 6px 12px;
  border-bottom: 1px solid #f1e2e2;
  background: #fffafa;
  animation: flow-notice-in 0.2s ease both;
}

.flow-edit-modes {
  display: inline-flex;
  border: 1px solid #d9dee6;
  border-radius: 7px;
  overflow: hidden;
  background: #fff;
}

.flow-edit-modes button {
  height: 26px;
  padding: 0 10px;
  border: 0;
  background: transparent;
  color: #5a6472;
  font-size: 12px;
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.flow-edit-modes button + button {
  border-left: 1px solid #e4e8ee;
}

.flow-edit-modes button:not(.is-on):hover {
  background: #f4f6f9;
  color: #333c4a;
}

.flow-edit-modes button.is-on {
  background: #a8071a;
  color: #fff;
}

.flow-edit-modes button:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 2px rgba(168, 7, 26, 0.35);
}

.editbar-sep {
  width: 1px;
  height: 18px;
  margin: 0 2px;
  background: #e4e8ee;
}

.flow-editbar .flow-btn {
  height: 26px;
  padding: 0 7px;
}

.flow-editbar .flow-btn.has-edits {
  border-color: #e0a3a3;
  color: #a00000;
}

.editbar-hint {
  flex: 1 1 240px;
  min-width: 140px;
  text-align: right;
  font-size: 11.5px;
  color: #8a94a4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.editbar-local {
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 999px;
  background: #f3f5f8;
  color: #7c8797;
  font-style: normal;
  font-size: 10.5px;
}

.flow-edit-panel {
  position: absolute;
  top: 10px;
  left: 12px;
  z-index: 4;
  display: flex;
  flex-direction: column;
  gap: 7px;
  width: 252px;
  max-width: calc(100% - 24px);
  padding: 10px 11px 11px;
  border: 1px solid #ecd2d2;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.97);
  box-shadow: 0 8px 22px rgba(40, 20, 20, 0.14);
  font-size: 12px;
  color: #333c4a;
  backdrop-filter: blur(3px);
}

.edit-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.edit-panel-kind {
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.06em;
  color: #a8071a;
}

.edit-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border: 1px solid #ecd2d2;
  border-radius: 6px;
  background: #fff;
  color: #a03a3a;
  cursor: pointer;
  transition: background-color 0.16s ease, border-color 0.16s ease, transform 0.12s ease;
}

.edit-icon-btn:hover {
  background: #fff1f0;
  border-color: #e0a3a3;
  color: #c00000;
}

.edit-icon-btn:active {
  transform: scale(0.92);
}

.edit-field {
  display: flex;
  align-items: center;
  gap: 8px;
}

.edit-field > span {
  flex: none;
  width: 32px;
  color: #7a8595;
}

.edit-field input,
.edit-field select {
  flex: 1 1 auto;
  min-width: 0;
  height: 26px;
  padding: 0 7px;
  border: 1px solid #d9dee6;
  border-radius: 6px;
  background: #fff;
  color: #2d3644;
  font-size: 12px;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.edit-field input:focus,
.edit-field select:focus {
  outline: none;
  border-color: #c06060;
  box-shadow: 0 0 0 2px rgba(168, 7, 26, 0.12);
}

.edit-route {
  font-size: 11.5px;
  line-height: 1.5;
  color: #6b7585;
  word-break: break-all;
}

.edit-link-btn {
  align-self: flex-start;
  padding: 0;
  border: 0;
  background: none;
  color: #a8071a;
  font-size: 11.5px;
  cursor: pointer;
  text-decoration: underline dotted;
  text-underline-offset: 2px;
}

.edit-link-btn:hover {
  color: #c00000;
}

/* ---------- 编辑层：SVG 交互手柄 ---------- */
.flow-edit-layer {
  pointer-events: none;
}

.flow-edge-hits path {
  pointer-events: stroke;
  cursor: pointer;
  transition: stroke 0.14s ease;
}

.flow-edge-hits path:hover {
  stroke: rgba(168, 7, 26, 0.1);
}

.flow-label-hit {
  fill: rgba(168, 7, 26, 0.001);
  stroke: transparent;
  stroke-width: 1;
  pointer-events: all;
  cursor: move;
  transition: fill 0.14s ease, stroke 0.14s ease;
}

.flow-label-hit:hover {
  fill: rgba(168, 7, 26, 0.07);
  stroke: #d98a92;
  stroke-dasharray: 4 3;
}

.flow-port-handle,
.flow-seg-handle {
  pointer-events: all;
  animation: flow-handle-in 0.16s ease both;
}

.flow-port-handle {
  cursor: crosshair;
}

.flow-port-handle .port-disc {
  fill: #fff;
  stroke: #c26a72;
  stroke-width: 1.2;
  transition: fill 0.14s ease, stroke 0.14s ease;
}

.flow-port-handle path {
  fill: none;
  stroke: #a8071a;
  stroke-width: 1.5;
  stroke-linecap: round;
  pointer-events: none;
  transition: stroke 0.14s ease;
}

.flow-port-handle:hover .port-disc {
  fill: #a8071a;
  stroke: #a8071a;
}

.flow-port-handle:hover path {
  stroke: #fff;
}

.flow-seg-handle.is-horizontal {
  cursor: ns-resize;
}

.flow-seg-handle.is-vertical {
  cursor: ew-resize;
}

.flow-seg-handle .seg-disc {
  fill: #fff;
  stroke: #a8071a;
  stroke-width: 1.3;
  transition: fill 0.14s ease;
}

.flow-seg-handle .seg-glyph {
  fill: none;
  stroke: #a8071a;
  stroke-width: 1.35;
  stroke-linecap: round;
  stroke-linejoin: round;
  pointer-events: none;
  transition: stroke 0.14s ease;
}

.flow-seg-handle:hover .seg-disc,
.flow-seg-handle.is-active .seg-disc {
  fill: #a8071a;
}

.flow-seg-handle:hover .seg-glyph,
.flow-seg-handle.is-active .seg-glyph {
  stroke: #fff;
}

.flow-link-preview path.link-curve {
  animation: flow-dash 0.9s linear infinite;
}

.flow-link-preview .anchor-ring {
  fill: rgba(168, 7, 26, 0.14);
  stroke: #a8071a;
  stroke-width: 2;
}

.flow-link-preview .slot-dot {
  fill: #fff;
  stroke: #c26a72;
  stroke-width: 1.2;
  opacity: 0.85;
}

.flow-link-preview .slot-dot.is-new {
  fill: #a8071a;
  stroke: #a8071a;
  opacity: 1;
}

.flow-label-ghost rect {
  fill: rgba(255, 244, 244, 0.92);
  stroke: #a8071a;
  stroke-width: 1.2;
  stroke-dasharray: 4 3;
  transition: fill 0.14s ease;
}

.flow-label-ghost.is-snapped rect {
  fill: rgba(255, 236, 236, 0.96);
  stroke-width: 1.6;
  stroke-dasharray: none;
}

.flow-label-ghost text {
  fill: #2a3648;
}

@keyframes flow-dash {
  to {
    stroke-dashoffset: -20;
  }
}

@keyframes flow-handle-in {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}

.flow-sparse {
  position: absolute;
  top: 10px;
  left: 12px;
  z-index: 2;
  display: flex;
  align-items: flex-start;
  gap: 6px;
  max-width: min(460px, calc(100% - 170px));
  padding: 7px 10px;
  border: 1px solid #f0d9a8;
  border-radius: 8px;
  background: rgba(255, 251, 240, 0.94);
  color: #7a5a1a;
  font-size: 11.5px;
  line-height: 1.55;
  box-shadow: 0 2px 6px rgba(60, 45, 10, 0.06);
  pointer-events: none;
  backdrop-filter: blur(3px);
}

.flow-sparse svg {
  flex: none;
  width: 14px;
  height: 14px;
  margin-top: 2px;
}

.flow-lane-chip {
  position: absolute;
  top: 10px;
  right: 12px;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  max-width: min(380px, 60%);
  padding: 5px 8px 5px 10px;
  border: 1px solid #eccaca;
  border-radius: 999px;
  background: rgba(255, 247, 247, 0.95);
  color: #7d2b2b;
  font-size: 11.5px;
  box-shadow: 0 2px 6px rgba(80, 30, 30, 0.08);
}

.flow-lane-chip span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.flow-lane-chip button {
  flex: none;
  border: 0;
  border-radius: 999px;
  padding: 2px 7px;
  background: #fff;
  color: #a00000;
  font-size: 11px;
  cursor: pointer;
  transition: background-color 0.16s ease;
}

.flow-lane-chip button:hover {
  background: #ffecec;
}

.flow-minimap {
  position: absolute;
  right: 12px;
  bottom: 12px;
  z-index: 3;
  width: 176px;
  height: 104px;
  padding: 4px;
  border: 1px solid #d7dde6;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.94);
  box-shadow: 0 4px 14px rgba(26, 38, 56, 0.14);
  cursor: crosshair;
  touch-action: none;
  user-select: none;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.flow-minimap:hover {
  border-color: #c0a8a8;
  box-shadow: 0 5px 16px rgba(60, 30, 30, 0.16);
}

.flow-minimap svg {
  display: block;
  width: 100%;
  height: 100%;
  cursor: crosshair;
}

.flow-minimap-tag {
  position: absolute;
  left: 8px;
  top: 6px;
  font-size: 8.5px;
  font-weight: 700;
  letter-spacing: 0.08em;
  color: #9aa3b1;
  pointer-events: none;
}

.flow-foot {
  flex: none;
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding: 6px 12px;
  border-top: 1px solid #eef0f4;
  background: #fbfcfd;
  color: #7c8797;
  font-size: 11.5px;
  line-height: 1.5;
}

.flow-foot-edited {
  padding: 1px 7px;
  border: 1px solid #f0c9c9;
  border-radius: 999px;
  background: #fff1f0;
  color: #a03a3a;
  font-size: 10.5px;
  white-space: nowrap;
}

.flow-foot-hint {
  margin-left: auto;
}

.flow-export-error {
  color: #b42318;
  font-weight: 600;
}

.flow-fade-enter-active,
.flow-fade-leave-active {
  transition: opacity 0.18s ease;
}

.flow-fade-enter-from,
.flow-fade-leave-to {
  opacity: 0;
}

@keyframes flow-frame-in {
  from {
    opacity: 0;
    transform: scale(0.985);
  }
  to {
    opacity: 1;
    transform: none;
  }
}

@keyframes flow-backdrop-in {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}

@keyframes flow-notice-in {
  from {
    opacity: 0;
    transform: translateY(-3px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}

@keyframes flow-scene-in {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}

@media (max-width: 760px) {
  .flow-frame {
    height: 500px;
  }

  .flow-frame.expanded {
    inset: 8px;
  }

  .flow-minimap {
    width: 124px;
    height: 78px;
  }

  .flow-foot-hint {
    display: none;
  }

  .flow-sparse {
    max-width: calc(100% - 24px);
    top: 8px;
    left: 8px;
  }

  .flow-text span {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .flow-frame.expanded,
  .flow-backdrop,
  .flow-notice,
  .flow-scene-inner,
  .flow-editbar,
  .flow-port-handle,
  .flow-seg-handle,
  .flow-link-preview path.link-curve {
    animation: none;
  }

  .flow-btn,
  .flow-lane-label,
  .flow-lane-label .lane-hit,
  .flow-edges path,
  .flow-pill,
  .flow-nodes .flow-node,
  .flow-nodes .flow-node > rect,
  .flow-nodes .flow-node > polygon,
  .flow-nodes .flow-node > ellipse,
  .flow-nodes .flow-node .node-text,
  .flow-lanes rect,
  .flow-lanes line,
  .flow-minimap,
  .flow-fade-enter-active,
  .flow-fade-leave-active,
  .flow-edit-modes button,
  .edit-icon-btn,
  .edit-field input,
  .edit-field select,
  .flow-edge-hits path,
  .flow-label-hit,
  .flow-label-ghost rect,
  .flow-port-handle .port-disc,
  .flow-port-handle path,
  .flow-seg-handle .seg-disc,
  .flow-seg-handle .seg-glyph {
    transition: none !important;
  }
}
</style>
