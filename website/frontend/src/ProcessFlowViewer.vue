<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import {
  Download,
  Info,
  Map as MapIcon,
  Maximize2,
  MessageSquareText,
  Minimize2,
  RefreshCw,
  Scan,
} from 'lucide-vue-next'
import { download } from './api'
import type { FlowAnnotation, FlowDoc, FlowEdge, FlowLane, FlowNode, ProcessDiagram } from './processModel'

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
const fitMode = ref<'width' | 'free'>('width')
const showAnnotations = ref(true)
const showMinimap = ref(true)
const size = ref({ width: 0, height: 0 })
const wrapRef = ref<HTMLElement | null>(null)
const minimapBoxRef = ref<HTMLElement | null>(null)
const svgRef = ref<SVGSVGElement | null>(null)
const markerId = useId()
const exportBusy = ref('')
const exportError = ref('')

let dragStart: { x: number; y: number; panX: number; panY: number } | null = null
let pressedNodeId = ''
let pressedLaneId = ''
let movedDuringPress = false
let minimapDragging = false
let previousOverflow = ''

const diagram = computed<ProcessDiagram | null>(() => {
  const list = props.diagrams || []
  if (!list.length) return null
  return list.find((item) => item.id === selectedId.value) || list[0]
})

const flow = computed<FlowDoc>(() => diagram.value?.flow || { width: 1280, height: 720, nodes: [], edges: [], lanes: [], annotations: [] })
const flowWidth = computed(() => Math.max(1, Number(flow.value.width) || 1280))
const flowHeight = computed(() => Math.max(1, Number(flow.value.height) || 720))
const nodeList = computed<FlowNode[]>(() => (Array.isArray(flow.value.nodes) ? flow.value.nodes : []))
const edgeList = computed<FlowEdge[]>(() => (Array.isArray(flow.value.edges) ? flow.value.edges : []))
const laneList = computed<FlowLane[]>(() => (Array.isArray(flow.value.lanes) ? flow.value.lanes : []))
const annotationList = computed<FlowAnnotation[]>(() => (Array.isArray(flow.value.annotations) ? flow.value.annotations : []).filter((item) => item && String(item.text ?? '').trim() !== ''))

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

function charWidth(char: string, fontSize: number): number {
  const code = char.codePointAt(0) || 0
  if (code > 0x2e80) return fontSize
  if (/[A-Z0-9]/.test(char)) return fontSize * 0.62
  if (/[a-z]/.test(char)) return fontSize * 0.52
  if (/\s/.test(char)) return fontSize * 0.32
  return fontSize * 0.5
}

function measureWidth(text: string, fontSize: number): number {
  let width = 0
  for (const char of Array.from(text)) width += charWidth(char, fontSize)
  return width
}

function wrapText(raw: unknown, maxWidth: number, fontSize: number, maxLines = 4): string[] {
  const text = String(raw ?? '').replace(/\r/g, '').trim()
  if (!text) return []
  const limit = Math.max(12, maxWidth)
  const lines: string[] = []
  for (const paragraph of text.split('\n')) {
    let line = ''
    let width = 0
    for (const char of Array.from(paragraph)) {
      const w = charWidth(char, fontSize)
      if (line && width + w > limit) {
        lines.push(line)
        line = char
        width = w
      } else {
        line += char
        width += w
      }
    }
    if (line) lines.push(line)
  }
  if (lines.length > maxLines) {
    const kept = lines.slice(0, maxLines)
    let last = kept[maxLines - 1] || ''
    while (last.length > 1 && measureWidth(`${last}…`, fontSize) > limit) last = last.slice(0, -1)
    kept[maxLines - 1] = `${last}…`
    return kept
  }
  return lines
}

function laneHeight(lane: FlowLane): number {
  return Math.max(24, Number(lane.h) || 60)
}

function laneLabelWidth(lane: FlowLane): number {
  const laneW = Number(lane.w) || 0
  const raw = Number(lane.labelW)
  const fallback = laneW > 0 ? Math.max(48, Math.min(130, laneW)) : 130
  if (!Number.isFinite(raw) || raw <= 0) return fallback
  const cap = laneW > 0 ? Math.min(260, Math.max(64, laneW)) : 260
  // 后端个别来源把整条泳道宽度写入 labelW，这里需要收敛为泳道标题框宽度。
  if (raw > cap || (laneW > 260 && raw > laneW * 0.5)) return fallback
  return Math.max(48, Math.min(raw, cap))
}

function laneColor(index: number): string {
  return index % 2 === 0 ? '#fffafa' : '#fdf5f3'
}

interface LaneView extends FlowLane {
  order: number
  h: number
  labelX: number
  labelW: number
  lines: string[]
  fill: string
}

const laneViews = computed<LaneView[]>(() => laneList.value.map((lane, index) => {
  const h = laneHeight(lane)
  const w = laneLabelWidth(lane)
  const x = Number(lane.labelX ?? lane.x ?? 0) || 0
  return {
    ...lane,
    y: Number(lane.y) || 0,
    order: index,
    h,
    labelX: x,
    labelW: w,
    lines: wrapText(lane.name, Math.max(28, w - 10), 11, 4),
    fill: laneColor(index),
  }
}))

function laneForNode(node: FlowNode): FlowLane | null {
  const lanes = laneList.value
  if (!lanes.length) return null
  if (node.laneId) {
    const matched = lanes.find((lane) => lane.id === node.laneId)
    if (matched) return matched
  }
  const centerY = (Number(node.y) || 0) + (Number(node.h) || 0) / 2
  return lanes.find((lane) => {
    const top = Number(lane.y) || 0
    return centerY >= top && centerY <= top + laneHeight(lane)
  }) || null
}

type NodeShape = 'gateway' | 'ellipse' | 'rect'
type NodeView = Omit<FlowNode, 'fontSize' | 'bold' | 'shape'> & {
  fontSize: number
  bold: boolean
  kindShape: NodeShape
  rounded: boolean
  lines: string[]
  outside: boolean
  radius: number
  resolvedLane: FlowLane | null
}

const EVENT_TYPES = new Set(['start', 'end', 'event'])

function nodeFill(node: FlowNode): string {
  if (node.fill) return String(node.fill)
  if (EVENT_TYPES.has(node.type)) return '#fff5f4'
  if (node.type === 'gateway') return '#fff7e8'
  return '#f4f8ff'
}

function nodeStroke(node: FlowNode): string {
  if (node.stroke) return String(node.stroke)
  if (EVENT_TYPES.has(node.type)) return '#b25a5a'
  if (node.type === 'gateway') return '#c49a4a'
  return '#6b8fb8'
}

const nodeViews = computed<NodeView[]>(() => nodeList.value.map((node) => {
  const type = String(node.type || 'task')
  const isEvent = EVENT_TYPES.has(type)
  const isGateway = type === 'gateway'
  const shapeHint = String(node.shape || '').toLowerCase()
  const kindShape: NodeShape = isGateway ? 'gateway' : (isEvent || shapeHint.includes('ellipse') || shapeHint.includes('circle')) ? 'ellipse' : 'rect'
  const rounded = shapeHint === 'round' || shapeHint === 'rounded' || shapeHint === 'stadium'
  const w = Math.max(8, Number(node.w) || 100)
  const h = Math.max(8, Number(node.h) || 40)
  const x = Number(node.x) || 0
  const y = Number(node.y) || 0
  const outside = isEvent
  const fontSize = Math.max(9, Math.min(20, Number(node.fontSize) || 12))
  const radius = Math.max(8, Math.min(24, Math.min(w, h) / 2))
  const maxLines = kindShape === 'gateway' ? 2 : Math.max(1, Math.min(4, Math.floor((h - 6) / (fontSize * 1.25))))
  const maxWidth = kindShape === 'gateway'
    ? w * 0.58
    : outside
      ? Math.max(120, w)
      : Math.max(24, w - 14)
  return {
    ...node,
    x,
    y,
    w,
    h,
    fontSize,
    bold: Boolean(node.bold),
    kindShape,
    rounded,
    outside,
    radius,
    lines: wrapText(node.name, maxWidth, fontSize, outside ? 4 : maxLines),
    resolvedLane: laneForNode(node),
  }
}))

const nodeMap = computed(() => new Map(nodeViews.value.map((node) => [node.id, node])))

const nodeLaneMap = computed(() => {
  const map = new Map<string, string>()
  for (const node of nodeViews.value) map.set(node.id, node.resolvedLane?.id || '')
  return map
})

const highlightedNodeIds = computed<Set<string> | null>(() => {
  if (!activeLaneId.value) return null
  const set = new Set<string>()
  for (const node of nodeViews.value) {
    if (node.resolvedLane?.id === activeLaneId.value) set.add(node.id)
  }
  return set
})

const activeLaneName = computed(() => laneViews.value.find((lane) => lane.id === activeLaneId.value)?.name || '')

function nodeTextX(node: NodeView): number {
  return node.x + node.w / 2
}

function nodeTextY(node: NodeView, index: number): number {
  const lineHeight = node.fontSize * 1.24
  if (node.outside) {
    const centerY = node.y + node.h / 2
    return centerY + node.radius + 5 + node.fontSize * 0.9 + index * lineHeight
  }
  const count = Math.max(1, node.lines.length)
  const blockHeight = (count - 1) * lineHeight
  const centerY = node.y + node.h / 2
  return centerY - blockHeight / 2 + node.fontSize * 0.36 + index * lineHeight
}

function normalizeSide(side: unknown): 'top' | 'left' | 'bottom' | 'right' | undefined {
  if (side == null) return undefined
  const raw = String(side).trim().toLowerCase()
  if (raw === '0' || raw === 'top' || raw === 't' || raw === 'up') return 'top'
  if (raw === '1' || raw === 'left' || raw === 'l') return 'left'
  if (raw === '2' || raw === 'bottom' || raw === 'b' || raw === 'down') return 'bottom'
  if (raw === '3' || raw === 'right' || raw === 'r') return 'right'
  return undefined
}

function anchorPoint(node: NodeView, side: string | undefined, towardX: number, towardY: number): { x: number; y: number } {
  const cx = node.x + node.w / 2
  const cy = node.y + node.h / 2
  const hw = node.kindShape === 'ellipse' ? node.radius : node.w / 2
  const hh = node.kindShape === 'ellipse' ? node.radius : node.h / 2
  if (side === 'top') return { x: cx, y: cy - hh }
  if (side === 'bottom') return { x: cx, y: cy + hh }
  if (side === 'left') return { x: cx - hw, y: cy }
  if (side === 'right') return { x: cx + hw, y: cy }
  const dx = towardX - cx
  const dy = towardY - cy
  if (Math.abs(dx) * hh > Math.abs(dy) * hw) return dx >= 0 ? { x: cx + hw, y: cy } : { x: cx - hw, y: cy }
  return dy >= 0 ? { x: cx, y: cy + hh } : { x: cx, y: cy - hh }
}

function edgeGeometry(edge: FlowEdge, from: NodeView, to: NodeView): { d: string } {
  const fromCx = from.x + from.w / 2
  const fromCy = from.y + from.h / 2
  const toCx = to.x + to.w / 2
  const toCy = to.y + to.h / 2
  const fromSide = normalizeSide(edge.fromSide)
  const toSide = normalizeSide(edge.toSide)
  const start = anchorPoint(from, fromSide, toCx, toCy)
  const end = anchorPoint(to, toSide, fromCx, fromCy)
  const dx = end.x - start.x
  const dy = end.y - start.y
  if (Math.abs(dx) < 4 || Math.abs(dy) < 4) return { d: `M ${start.x} ${start.y} L ${end.x} ${end.y}` }
  const horizontalFirst = fromSide ? (fromSide === 'left' || fromSide === 'right') : Math.abs(dx) >= Math.abs(dy)
  if (horizontalFirst) {
    if (toSide === 'top' || toSide === 'bottom') {
      const midX = (start.x + end.x) / 2
      return { d: `M ${start.x} ${start.y} L ${midX} ${start.y} L ${midX} ${end.y} L ${end.x} ${end.y}` }
    }
    const midX = (start.x + end.x) / 2
    return { d: `M ${start.x} ${start.y} L ${midX} ${start.y} L ${midX} ${end.y} L ${end.x} ${end.y}` }
  }
  const midY = (start.y + end.y) / 2
  return { d: `M ${start.x} ${start.y} L ${start.x} ${midY} L ${end.x} ${midY} L ${end.x} ${end.y}` }
}

interface EdgeView {
  id: string
  d: string
  arrowStart: boolean
  arrowEnd: boolean
  dim: boolean
  selected: boolean
}

const edgeViews = computed<EdgeView[]>(() => {
  const map = nodeMap.value
  const highlight = highlightedNodeIds.value
  const views: EdgeView[] = []
  for (const edge of edgeList.value) {
    const from = map.get(edge.from)
    const to = map.get(edge.to)
    if (!from || !to) continue
    const dim = Boolean(highlight && !highlight.has(from.id) && !highlight.has(to.id))
    const selected = Boolean(selectedNodeId.value && (edge.from === selectedNodeId.value || edge.to === selectedNodeId.value))
    views.push({
      id: edge.id,
      d: edgeGeometry(edge, from, to).d,
      arrowStart: Boolean(edge.arrowStart),
      arrowEnd: edge.arrowEnd !== false,
      dim,
      selected,
    })
  }
  return views
})

const sparseMessage = computed(() => {
  const nodes = nodeViews.value.length
  const edges = edgeViews.value.length
  if (!nodes) return '未识别到流程节点：该页可能是版式说明或标题页，可结合流程属性与任务清单查看完整上下文。'
  if (nodes < 4 || (nodes < 8 && edges === 0)) {
    return `图形较稀疏（${nodes} 个节点 / ${edges} 条连线），可能为简化示意页，可结合流程属性与任务清单查看完整上下文。`
  }
  return ''
})

const viewTransform = computed(() => {
  const w = flowWidth.value
  const h = flowHeight.value
  return `translate(${w / 2 + panX.value} ${h / 2 + panY.value}) scale(${zoom.value}) translate(${-w / 2} ${-h / 2})`
})

const containScale = computed(() => {
  const { width, height } = size.value
  if (!width || !height) return 1
  return Math.min(width / flowWidth.value, height / flowHeight.value)
})

const fitWidthZoom = computed(() => {
  const { width, height } = size.value
  if (!width || !height) return 1
  const page = Math.min(width / flowWidth.value, height / flowHeight.value)
  if (!page) return 1
  return Math.max(1, (width / flowWidth.value) / page)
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
  panY.value = (flowHeight.value * (z - 1)) / 2
  fitMode.value = 'width'
}

function zoomBy(factor: number) {
  fitMode.value = 'free'
  zoom.value = Math.min(6, Math.max(0.2, zoom.value * factor))
}

function resetView() {
  fitWidth()
}

function resetTransient() {
  selectedNodeId.value = ''
  activeLaneId.value = ''
  exportError.value = ''
}

function toggleLane(laneId: string) {
  activeLaneId.value = activeLaneId.value === laneId ? '' : laneId
  if (activeLaneId.value) selectedNodeId.value = ''
}

function selectNodeFromCanvas(node: NodeView) {
  const raw = nodeMap.value.get(node.id) || node
  selectedNodeId.value = raw.id
  const lane = raw.resolvedLane || laneForNode(raw)
  emit('node-click', { node: raw, diagram: diagram.value, lane })
}

function onNodeKey(node: NodeView, event: KeyboardEvent) {
  if (event.key !== 'Enter' && event.key !== ' ') return
  event.preventDefault()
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

watch(wrapRef, (el, _prev, onCleanup) => {
  if (!el) return
  measure()
  if (fitMode.value === 'width') fitWidth()
  if (typeof ResizeObserver === 'undefined') return
  const observer = new ResizeObserver(() => {
    measure()
    if (fitMode.value === 'width') fitWidth()
  })
  observer.observe(el)
  onCleanup(() => observer.disconnect())
}, { flush: 'post' })

function unitsPerPixel(): number {
  const rect = svgRef.value?.getBoundingClientRect()
  if (!rect || !rect.width || !rect.height) return 1
  const scale = Math.min(rect.width / flowWidth.value, rect.height / flowHeight.value)
  return scale > 0 ? 1 / scale : 1
}

function onPointerDown(event: PointerEvent) {
  if (event.button !== 0) return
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
}

function onPointerCancel(event: PointerEvent) {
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

function onWheel(event: WheelEvent) {
  fitMode.value = 'free'
  const factor = event.deltaY < 0 ? 1.12 : 0.9
  zoom.value = Math.min(6, Math.max(0.2, zoom.value * factor))
}

const minimapView = computed(() => {
  const z = zoom.value
  const w = flowWidth.value
  const h = flowHeight.value
  const cx = w / 2 - panX.value / z
  const cy = h / 2 - panY.value / z
  const viewW = w / z
  const viewH = h / z
  const x1 = Math.max(0, cx - viewW / 2)
  const y1 = Math.max(0, cy - viewH / 2)
  const x2 = Math.min(w, cx + viewW / 2)
  const y2 = Math.min(h, cy + viewH / 2)
  return { x: x1, y: y1, w: Math.max(0, x2 - x1), h: Math.max(0, y2 - y1) }
})

function panFromMinimap(event: PointerEvent) {
  const box = minimapBoxRef.value
  if (!box) return
  const rect = box.getBoundingClientRect()
  if (!rect.width || !rect.height) return
  const aspect = flowWidth.value / flowHeight.value
  const boxW = Math.min(rect.width, rect.height * aspect)
  const boxH = boxW / aspect
  const offsetX = (rect.width - boxW) / 2
  const offsetY = (rect.height - boxH) / 2
  const rx = Math.min(1, Math.max(0, (event.clientX - rect.left - offsetX) / boxW))
  const ry = Math.min(1, Math.max(0, (event.clientY - rect.top - offsetY) / boxH))
  fitMode.value = 'free'
  panX.value = zoom.value * flowWidth.value * (0.5 - rx)
  panY.value = zoom.value * flowHeight.value * (0.5 - ry)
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

const EXPORT_STYLE = [
  "text{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Hiragino Sans GB','Microsoft YaHei',sans-serif}",
  '.flow-nodes text{fill:#303133}',
  '.flow-nodes text.event-label{fill:#4a3f39}',
  '.flow-lanes text.lane-text{fill:#852323;font-weight:700}',
  '.flow-annotations text{fill:#684444}',
].join('\n')

function exportBaseName(): string {
  const raw = selectedDiagramTitle.value || '流程图'
  return raw.replace(/[\\/:*?"<>|\r\n]+/g, '_').replace(/\s+/g, ' ').trim().slice(0, 80) || '流程图'
}

function buildExportSvg(): string {
  const source = svgRef.value
  if (!source) return ''
  const clone = source.cloneNode(true) as SVGSVGElement
  clone.setAttribute('xmlns', 'http://www.w3.org/2000/svg')
  clone.setAttribute('width', String(flowWidth.value))
  clone.setAttribute('height', String(flowHeight.value))
  clone.setAttribute('viewBox', `0 0 ${flowWidth.value} ${flowHeight.value}`)
  clone.removeAttribute('style')
  clone.removeAttribute('class')
  const scene = clone.querySelector('.flow-scene')
  if (scene) {
    scene.setAttribute('transform', '')
    scene.classList.remove('has-lane')
  }
  clone.querySelectorAll('.is-dim, .is-selected, .has-lane').forEach((el) => el.classList.remove('is-dim', 'is-selected', 'has-lane'))
  clone.querySelectorAll('.flow-annotations').forEach((el) => el.removeAttribute('style'))
  const ns = 'http://www.w3.org/2000/svg'
  const background = document.createElementNS(ns, 'rect')
  background.setAttribute('width', String(flowWidth.value))
  background.setAttribute('height', String(flowHeight.value))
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
      const scale = Math.max(0.2, Math.min(2, maxSide / Math.max(flowWidth.value, flowHeight.value)))
      const canvas = document.createElement('canvas')
      canvas.width = Math.max(1, Math.round(flowWidth.value * scale))
      canvas.height = Math.max(1, Math.round(flowHeight.value * scale))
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

function onKeydown(event: KeyboardEvent) {
  if (expanded.value && event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    expanded.value = false
  }
}

watch(expanded, async (open) => {
  if (typeof document === 'undefined') return
  if (open) {
    previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
  } else {
    document.body.style.overflow = previousOverflow
  }
  await nextTick()
  measure()
  if (fitMode.value === 'width') fitWidth()
})

onMounted(() => {
  window.addEventListener('keydown', onKeydown, true)
  measure()
  if (fitMode.value === 'width') fitWidth()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown, true)
  if (expanded.value && typeof document !== 'undefined') document.body.style.overflow = previousOverflow
})
</script>

<template>
  <div v-if="diagram" class="process-flow-root">
    <Teleport to="body" :disabled="!expanded">
      <Transition name="flow-fade">
        <div v-if="expanded" class="flow-backdrop" @click="expanded = false"></div>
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
              v-if="annotationList.length"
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
              v-if="nodeViews.length || laneViews.length"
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
            <button type="button" class="flow-btn flow-text" title="导出 SVG 矢量图" :disabled="exportBusy === 'png'" @click="exportSvg">
              <Download :size="13" /><span>SVG</span>
            </button>
            <button type="button" class="flow-btn flow-text" title="导出 PNG 图片" :disabled="exportBusy === 'png'" @click="exportPng">
              <Download :size="13" /><span>{{ exportBusy === 'png' ? '…' : 'PNG' }}</span>
            </button>
            <button
              type="button"
              class="flow-btn flow-expand"
              :title="expanded ? '退出全屏（Esc）' : '全屏查看'"
              :aria-label="expanded ? '退出全屏' : '全屏查看'"
              @click="expanded = !expanded"
            >
              <Minimize2 v-if="expanded" :size="14" /><Maximize2 v-else :size="14" />
              <span>{{ expanded ? '关闭' : '全屏' }}</span>
            </button>
          </div>
        </div>
        <p v-if="notice" class="flow-notice">
          <Info :size="14" />
          <span>{{ notice }}</span>
        </p>
        <div ref="wrapRef" class="flow-canvas-wrap">
          <svg
            ref="svgRef"
            :viewBox="`0 0 ${flowWidth} ${flowHeight}`"
            preserveAspectRatio="xMidYMid meet"
            role="img"
            :aria-label="selectedDiagramTitle"
            :class="{ dragging }"
            @pointerdown="onPointerDown"
            @pointermove="onPointerMove"
            @pointerup="onPointerUp"
            @pointercancel="onPointerCancel"
            @wheel.prevent="onWheel"
          >
            <defs>
              <marker :id="`${markerId}-end`" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
                <path d="M 0 0 L 10 5 L 0 10 z" fill="#8b6f5e" />
              </marker>
              <marker :id="`${markerId}-start`" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
                <path d="M 0 0 L 10 5 L 0 10 z" fill="#8b6f5e" />
              </marker>
            </defs>
            <g class="flow-scene" :class="{ 'has-lane': Boolean(activeLaneId) }" :transform="viewTransform">
              <g class="flow-lanes">
                <template v-for="lane in laneViews" :key="lane.id">
                  <rect
                    :x="0"
                    :y="lane.y"
                    :width="flowWidth"
                    :height="lane.h"
                    :fill="lane.fill"
                    :class="{ 'is-lane-active': activeLaneId === lane.id, 'is-lane-dim': Boolean(activeLaneId) && activeLaneId !== lane.id }"
                  />
                  <line x1="0" :y1="lane.y" :x2="flowWidth" :y2="lane.y" stroke="#edbaba" stroke-width="1" />
                  <g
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
                      :x="lane.labelX"
                      :y="lane.y"
                      :width="lane.labelW"
                      :height="lane.h"
                      fill="#ffeaea"
                      stroke="#e3baba"
                      stroke-width="1"
                    />
                    <text
                      v-for="(line, lineIndex) in lane.lines"
                      :key="`${lane.id}-line-${lineIndex}`"
                      :x="lane.labelX + lane.labelW / 2"
                      :y="lane.y + lane.h / 2 - (lane.lines.length - 1) * 6 + lineIndex * 12 + 4"
                      text-anchor="middle"
                      class="lane-text"
                    >{{ line }}</text>
                  </g>
                </template>
              </g>

              <g class="flow-edges">
                <path
                  v-for="edge in edgeViews"
                  :key="edge.id"
                  :d="edge.d"
                  fill="none"
                  stroke="#8b6f5e"
                  stroke-width="1.5"
                  :class="{ 'is-dim': edge.dim, 'is-selected': edge.selected }"
                  :marker-start="edge.arrowStart ? `url(#${markerId}-start)` : undefined"
                  :marker-end="edge.arrowEnd ? `url(#${markerId}-end)` : undefined"
                />
              </g>

              <g v-show="showAnnotations" class="flow-annotations">
                <text
                  v-for="note in annotationList"
                  :key="note.id"
                  :x="Number(note.x) || 0"
                  :y="Number(note.y) || 0"
                  :font-size="Math.max(9, Math.min(18, Number(note.fontSize) || 12))"
                  :font-weight="note.bold ? 700 : 400"
                >{{ note.text }}</text>
              </g>

              <g class="flow-nodes">
                <g
                  v-for="node in nodeViews"
                  :key="node.id"
                  class="flow-node"
                  :class="[node.type, {
                    'is-selected': selectedNodeId === node.id,
                    'is-dim': Boolean(activeLaneId) && node.resolvedLane?.id !== activeLaneId,
                    'is-lane': Boolean(activeLaneId) && node.resolvedLane?.id === activeLaneId,
                  }]"
                  :data-node-id="node.id"
                  role="button"
                  tabindex="0"
                  :aria-label="`查看流程节点 ${node.name}`"
                  :aria-pressed="selectedNodeId === node.id"
                  @keydown="onNodeKey(node, $event)"
                >
                  <title>{{ node.name }}</title>
                  <template v-if="node.kindShape === 'gateway'">
                    <polygon
                      :points="`${node.x + node.w / 2},${node.y} ${node.x + node.w},${node.y + node.h / 2} ${node.x + node.w / 2},${node.y + node.h} ${node.x},${node.y + node.h / 2}`"
                      :fill="nodeFill(node)"
                      :stroke="nodeStroke(node)"
                      stroke-width="1.5"
                    />
                  </template>
                  <template v-else-if="node.kindShape === 'ellipse'">
                    <ellipse
                      :cx="node.x + node.w / 2"
                      :cy="node.y + node.h / 2"
                      :rx="node.radius"
                      :ry="node.radius"
                      :fill="nodeFill(node)"
                      :stroke="nodeStroke(node)"
                      stroke-width="1.5"
                    />
                  </template>
                  <template v-else>
                    <rect
                      :x="node.x"
                      :y="node.y"
                      :width="node.w"
                      :height="node.h"
                      :rx="node.rounded ? 10 : 4"
                      :fill="nodeFill(node)"
                      :stroke="nodeStroke(node)"
                      stroke-width="1.5"
                    />
                  </template>
                  <text
                    v-for="(line, lineIndex) in node.lines"
                    :key="`${node.id}-line-${lineIndex}`"
                    :x="nodeTextX(node)"
                    :y="nodeTextY(node, lineIndex)"
                    :font-size="node.fontSize"
                    :font-weight="node.bold ? 700 : (node.outside ? 500 : 600)"
                    :class="{ 'event-label': node.outside }"
                    text-anchor="middle"
                  >{{ line }}</text>
                </g>
              </g>
            </g>
          </svg>

          <Transition name="flow-fade">
            <div v-if="activeLaneId" class="flow-lane-chip">
              <span>已高亮泳道：<b>{{ activeLaneName || activeLaneId }}</b></span>
              <button type="button" @click="activeLaneId = ''">显示全部</button>
            </div>
          </Transition>

          <Transition name="flow-fade">
            <div v-if="sparseMessage" class="flow-sparse">
              <Info :size="14" />
              <span>{{ sparseMessage }}</span>
            </div>
          </Transition>

          <div
            v-if="showMinimap && (nodeViews.length || laneViews.length)"
            class="flow-minimap"
            aria-label="迷你地图，可拖拽定位视口"
            @pointerdown="onMinimapDown"
            @pointermove="onMinimapMove"
            @pointerup="onMinimapUp"
            @pointercancel="onMinimapUp"
            @wheel.stop
          >
            <svg :viewBox="`0 0 ${flowWidth} ${flowHeight}`" preserveAspectRatio="xMidYMid meet" aria-hidden="true">
              <rect :x="0" :y="0" :width="flowWidth" :height="flowHeight" fill="#ffffff" />
              <rect
                v-for="lane in laneViews"
                :key="`mini-${lane.id}`"
                :x="0"
                :y="lane.y"
                :width="flowWidth"
                :height="lane.h"
                :fill="lane.fill"
                stroke="#edbaba"
                stroke-width="6"
              />
              <rect
                v-for="node in nodeViews"
                :key="`mini-node-${node.id}`"
                :x="node.x"
                :y="node.y"
                :width="node.w"
                :height="node.h"
                rx="8"
                :fill="node.kindShape === 'ellipse' ? '#e6b0b0' : '#bfd0e6'"
              />
              <rect
                v-if="minimapView.w > 0 && minimapView.h > 0"
                :x="minimapView.x"
                :y="minimapView.y"
                :width="minimapView.w"
                :height="minimapView.h"
                fill="rgba(160, 36, 36, 0.1)"
                stroke="#b04a4a"
                :stroke-width="Math.max(4, flowWidth / 220)"
              />
            </svg>
            <span class="flow-minimap-tag">MAP</span>
          </div>
        </div>
        <div class="flow-foot">
          <span>共 {{ nodeViews.length }} 个流程节点 · {{ edgeViews.length }} 条连线 · {{ laneViews.length }} 条泳道</span>
          <span class="flow-foot-hint">滚轮缩放 · 拖拽平移 · 点击节点查看浅层详情 · 点击泳道标签高亮</span>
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
  background: radial-gradient(circle, #d9dee6 1px, transparent 1px), #fbfcfd;
  background-size: 16px 16px;
  overflow: hidden;
}

.flow-canvas-wrap svg {
  display: block;
  width: 100%;
  height: 100%;
  cursor: grab;
  touch-action: none;
  user-select: none;
}

.flow-canvas-wrap svg.dragging {
  cursor: grabbing;
}

.flow-scene {
  transition: none;
}

.flow-lanes rect,
.flow-lanes line {
  pointer-events: none;
  transition: opacity 0.18s ease;
}

.flow-lanes rect.is-lane-dim {
  opacity: 0.42;
}

.flow-lanes rect.is-lane-active {
  opacity: 1;
}

.flow-lane-label {
  cursor: pointer;
  transition: opacity 0.18s ease;
}

.flow-lane-label rect {
  pointer-events: all;
  transition: fill 0.16s ease, stroke 0.16s ease;
}

.flow-lane-label:hover rect {
  fill: #ffe0e0;
}

.flow-lane-label.is-active rect {
  fill: #fbd4d4;
  stroke: #c06060;
  stroke-width: 1.6;
}

.flow-lane-label.is-dim {
  opacity: 0.45;
}

.flow-lane-label:focus-visible rect {
  stroke: #a00000;
  stroke-width: 2;
}

.lane-text {
  fill: #852323;
  font-size: 11px;
  font-weight: 700;
  pointer-events: none;
  user-select: none;
}

.flow-edges path {
  transition: opacity 0.18s ease, stroke 0.16s ease;
}

.flow-edges path.is-dim {
  opacity: 0.13;
}

.flow-edges path.is-selected {
  stroke: #b04a4a;
  stroke-width: 1.9;
}

.flow-annotations text {
  fill: #684444;
  pointer-events: none;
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
  stroke: #c00000;
  stroke-width: 2.6;
  filter: drop-shadow(0 2px 5px rgba(192, 0, 0, 0.28));
}

.flow-nodes .flow-node:focus-visible > rect,
.flow-nodes .flow-node:focus-visible > polygon,
.flow-nodes .flow-node:focus-visible > ellipse {
  stroke: #11685f;
  stroke-width: 2.4;
}

.flow-nodes text {
  fill: #303133;
  pointer-events: none;
  user-select: none;
}

.flow-nodes .event-label {
  fill: #4a3f39;
  pointer-events: auto;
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
  .flow-notice {
    animation: none;
  }

  .flow-btn,
  .flow-lane-label,
  .flow-lane-label rect,
  .flow-edges path,
  .flow-nodes .flow-node,
  .flow-nodes .flow-node > rect,
  .flow-nodes .flow-node > polygon,
  .flow-nodes .flow-node > ellipse,
  .flow-lanes rect,
  .flow-minimap,
  .flow-fade-enter-active,
  .flow-fade-leave-active {
    transition: none !important;
  }
}
</style>
