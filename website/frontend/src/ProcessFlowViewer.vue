<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { Maximize2, Minimize2, RefreshCw } from 'lucide-vue-next'

interface FlowNode { id: string; type: string; name: string; x: number; y: number; w: number; h: number; shape?: string; fill?: string | null; stroke?: string | null; fontSize?: number; bold?: boolean; laneId?: string }
interface FlowEdge { id: string; from: string; to: string; fromSide?: number; toSide?: number; arrowStart?: boolean; arrowEnd?: boolean; type?: string }
interface FlowLane { id: string; name: string; x: number; y: number; w: number; h: number; labelX?: number; labelW?: number }
interface FlowAnnotation { id: string; text: string; x: number; y: number; w: number; h: number; fontSize?: number; bold?: boolean }
interface FlowDoc { title?: string; width: number; height: number; lanes?: FlowLane[]; nodes?: FlowNode[]; edges?: FlowEdge[]; annotations?: FlowAnnotation[] }
interface ProcessDiagram { id: string; title?: string; topic?: string; sourceFileName?: string; relativePath?: string; slideNo?: number; flow: FlowDoc }

const props = defineProps<{ diagrams: ProcessDiagram[]; title?: string }>()
const selectedId = ref('')
const expanded = ref(false)
const zoom = ref(1), panX = ref(0), panY = ref(0), dragging = ref(false)
const svgRef = ref<SVGSVGElement | null>(null)
const markerId = useId()
let dragStart: { x: number; y: number; panX: number; panY: number } | null = null

watch(() => props.diagrams, list => {
  if (!list?.length) { selectedId.value = ''; return }
  if (!selectedId.value || !list.some(item => item.id === selectedId.value)) selectedId.value = list[0].id
  resetView()
}, { immediate: true })
const diagram = computed<ProcessDiagram | null>(() => props.diagrams?.find(item => item.id === selectedId.value) || props.diagrams?.[0] || null)
const flow = computed<FlowDoc>(() => diagram.value?.flow || { width: 1280, height: 720, nodes: [], edges: [], lanes: [], annotations: [] })
const selectedDiagramTitle = computed(() => diagram.value?.title || flow.value.title || props.title || '流程画布')
const laneList = computed(() => flow.value.lanes || [])
const annotationList = computed(() => flow.value.annotations || [])
const nodeMap = computed(() => new Map((flow.value.nodes || []).map(node => [node.id, node])))

function cleanText(value: string | undefined) { return (value || '').replace(/\r/g, '').trim() }
function fontFor(node: FlowNode) {
  const base = Number(node.fontSize || 11) * 1.15
  return Math.max(9, Math.min(16, base))
}
function charWidth(fontSize: number) { return fontSize * 0.95 }
function wrap(value: string, maxWidth: number, fontSize: number, maxLines = 4) {
  const text = cleanText(value)
  if (!text) return []
  const capacity = Math.max(2, Math.floor(maxWidth / charWidth(fontSize)))
  const lines: string[] = []
  for (const raw of text.split('\n')) {
    const part = raw.trim()
    if (!part) continue
    for (let i = 0; i < part.length; i += capacity) lines.push(part.slice(i, i + capacity))
  }
  if (lines.length > maxLines) { const clipped = lines.slice(0, maxLines); clipped[maxLines - 1] = clipped[maxLines - 1].slice(0, Math.max(1, capacity - 1)) + '…'; return clipped }
  return lines
}
const nodeViews = computed(() => (flow.value.nodes || []).map(node => {
  const type = node.type || 'task'
  const fontSize = fontFor(node)
  const smallEvent = (type === 'event' || type === 'start' || type === 'end') && (node.w < 56 || node.h < 46)
  const longEvent = (type === 'event' || type === 'start' || type === 'end') && cleanText(node.name).length > 6
  const outside = smallEvent || longEvent
  const innerWidth = type === 'gateway' ? Math.max(28, node.w * 0.62) : Math.max(20, node.w - 12)
  const maxLines = Math.max(1, Math.floor((node.h - 4) / (fontSize * 1.18)))
  return {
    ...node, type, fontSize, outside,
    lines: outside ? wrap(node.name, 190, Math.max(10, fontSize), 2) : wrap(node.name, innerWidth, fontSize, Math.min(5, maxLines)),
  }
}))
function anchor(node: FlowNode, side: number | undefined, toward: FlowNode) {
  const cx = node.x + node.w / 2, cy = node.y + node.h / 2
  const tx = toward.x + toward.w / 2, ty = toward.y + toward.h / 2
  let resolved = side
  if (resolved == null) {
    const dx = tx - cx, dy = ty - cy
    resolved = Math.abs(dx) >= Math.abs(dy) ? (dx >= 0 ? 3 : 1) : (dy >= 0 ? 2 : 0)
  }
  if (resolved === 0) return { x: cx, y: node.y, side: 0 }
  if (resolved === 1) return { x: node.x, y: cy, side: 1 }
  if (resolved === 2) return { x: cx, y: node.y + node.h, side: 2 }
  return { x: node.x + node.w, y: cy, side: 3 }
}
const edgeViews = computed(() => (flow.value.edges || []).flatMap(edge => {
  const from = nodeMap.value.get(edge.from), to = nodeMap.value.get(edge.to)
  if (!from || !to) return []
  const start = anchor(from, edge.fromSide, to), end = anchor(to, edge.toSide, from)
  let d: string
  if (start.side === 1 || start.side === 3) {
    const midX = Math.abs(end.x - start.x) < 4 ? end.x : (start.x + end.x) / 2
    d = `M ${start.x} ${start.y} L ${midX} ${start.y} L ${midX} ${end.y} L ${end.x} ${end.y}`
  } else {
    const midY = Math.abs(end.y - start.y) < 4 ? end.y : (start.y + end.y) / 2
    d = `M ${start.x} ${start.y} L ${start.x} ${midY} L ${end.x} ${midY} L ${end.x} ${end.y}`
  }
  return [{ ...edge, d, arrowStart: !!edge.arrowStart, arrowEnd: edge.arrowEnd !== false }]
}))
const transform = computed(() => {
  const width = Number(flow.value.width || 1280), height = Number(flow.value.height || 720)
  return `translate(${width / 2 + panX.value} ${height / 2 + panY.value}) scale(${zoom.value}) translate(${-width / 2} ${-height / 2})`
})
function resetView() { zoom.value = 1; panX.value = 0; panY.value = 0 }
function zoomBy(factor: number) { zoom.value = Math.min(3, Math.max(0.4, zoom.value * factor)) }
function unitsPerPixel() {
  const rect = svgRef.value?.getBoundingClientRect()
  if (!rect?.width || !rect?.height) return 1
  const scale = Math.min(rect.width / Math.max(1, flow.value.width), rect.height / Math.max(1, flow.value.height))
  return scale > 0 ? 1 / scale : 1
}
function onPointerDown(event: PointerEvent) {
  if (event.button !== 0 || (event.target as Element).closest('.flow-tools')) return
  dragging.value = true
  dragStart = { x: event.clientX, y: event.clientY, panX: panX.value, panY: panY.value }
  svgRef.value?.setPointerCapture?.(event.pointerId)
}
function onPointerMove(event: PointerEvent) {
  if (!dragging.value || !dragStart) return
  const unit = unitsPerPixel()
  panX.value = dragStart.panX + (event.clientX - dragStart.x) * unit
  panY.value = dragStart.panY + (event.clientY - dragStart.y) * unit
}
function onPointerUp(event: PointerEvent) { dragging.value = false; dragStart = null; svgRef.value?.releasePointerCapture?.(event.pointerId) }
function onWheel(event: WheelEvent) { event.preventDefault(); zoomBy(event.deltaY < 0 ? 1.12 : 0.9) }
function nodeFill(node: FlowNode) { return node.fill || (node.type === 'gateway' ? '#ffd391' : node.type === 'start' || node.type === 'end' ? '#e9f8ef' : '#fff8f8') }
function nodeStroke(node: FlowNode) { return node.stroke || (node.type === 'gateway' ? '#b96612' : node.type === 'start' || node.type === 'end' ? '#1f9d55' : '#dc9696') }
function laneHeight(lane: FlowLane, index: number) { return Math.max(8, Number(lane.h || 60)) }
function laneColor(index: number) { return index % 2 === 0 ? '#fff7f7' : '#f7fafc' }
</script>

<template>
  <div v-if="diagram" class="process-flow-root">
    <Teleport to="body" :disabled="!expanded">
      <div v-if="expanded" class="flow-backdrop" @click="expanded = false"></div>
      <section class="flow-frame" :class="{ expanded }" aria-label="流程图画布">
        <div class="flow-tools">
          <div class="flow-title">
            <strong>{{ selectedDiagramTitle || title || '流程画布' }}</strong>
            <small v-if="diagram.sourceFileName">第 {{ diagram.slideNo || 1 }} 页 · {{ diagram.sourceFileName }}</small>
          </div>
          <select v-if="diagrams.length > 1" v-model="selectedId" aria-label="选择流程图" @change="resetView">
            <option v-for="item in diagrams" :key="item.id" :value="item.id">{{ item.title || `流程图 ${item.slideNo}` }}（第 {{ item.slideNo }} 页）</option>
          </select>
          <div class="flow-actions">
            <button class="flow-btn" type="button" aria-label="缩小流程图" @click="zoomBy(0.85)">−</button>
            <span class="flow-zoom">{{ Math.round(zoom * 100) }}%</span>
            <button class="flow-btn" type="button" aria-label="放大流程图" @click="zoomBy(1.15)">＋</button>
            <button class="flow-btn" type="button" title="重置视图" aria-label="重置视图" @click="resetView"><RefreshCw :size="14" /></button>
            <button class="flow-btn flow-expand" type="button" :aria-label="expanded ? '关闭放大流程图' : '放大流程图'" @click="expanded = !expanded">
              <Minimize2 v-if="expanded" :size="15" /><Maximize2 v-else :size="15" /><span>{{ expanded ? '关闭' : '放大' }}</span>
            </button>
          </div>
        </div>
        <div class="flow-canvas-wrap">
          <svg ref="svgRef" :viewBox="`0 0 ${flow.width} ${flow.height}`" preserveAspectRatio="xMidYMid meet" role="img" aria-label="流程图" @pointerdown="onPointerDown" @pointermove="onPointerMove" @pointerup="onPointerUp" @pointercancel="onPointerUp" @wheel.prevent="onWheel">
            <defs>
              <marker :id="`${markerId}-end`" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0 0L10 5L0 10Z" fill="#8b6f5e"/></marker>
              <marker :id="`${markerId}-start`" viewBox="0 0 10 10" refX="1" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M10 0L0 5L10 10Z" fill="#8b6f5e"/></marker>
            </defs>
            <g :transform="transform">
              <g class="flow-lanes">
                <template v-for="(lane, index) in laneList" :key="lane.id">
                  <rect :x="0" :y="lane.y" :width="flow.width" :height="laneHeight(lane, index)" :fill="laneColor(index)" />
                  <line x1="0" :y1="lane.y" :x2="flow.width" :y2="lane.y" stroke="#edbaba" stroke-width="1" />
                  <rect :x="lane.labelX ?? lane.x" :y="lane.y" :width="lane.labelW ?? 130" :height="laneHeight(lane, index)" fill="#ffeaea" stroke="#e3baba" stroke-width="1" />
                  <text v-for="(line, lineIndex) in wrap(lane.name, Math.max(30, Number(lane.labelW ?? 130) - 10), 11, 4)" :key="`${lane.id}-${lineIndex}`" :x="(lane.labelX ?? lane.x) + (lane.labelW ?? 130) / 2" :y="lane.y + laneHeight(lane, index) / 2 - (wrap(lane.name, Math.max(30, Number(lane.labelW ?? 130) - 10), 11, 4).length - 1) * 6 + lineIndex * 12 + 4" text-anchor="middle" class="lane-text">{{ line }}</text>
                </template>
              </g>
              <g class="flow-edges">
                <path v-for="edge in edgeViews" :key="edge.id" :d="edge.d" fill="none" stroke="#8b6f5e" stroke-width="1.5" :marker-start="edge.arrowStart ? `url(#${markerId}-start)` : undefined" :marker-end="edge.arrowEnd ? `url(#${markerId}-end)` : undefined" />
              </g>
              <g class="flow-annotations">
                <text v-for="note in annotationList" :key="note.id" :x="note.x + 2" :y="note.y + Math.max(12, (note.fontSize || 11) * 1.1)" :font-size="Math.max(10, Math.min(14, (note.fontSize || 11) * 1.15))" :font-weight="note.bold ? 700 : 400">{{ note.text }}</text>
              </g>
              <g class="flow-nodes">
                <g v-for="node in nodeViews" :key="node.id" :class="['flow-node', node.type]">
                  <title>{{ node.name }}</title>
                  <template v-if="node.type === 'gateway'">
                    <polygon :points="`${node.x + node.w / 2},${node.y} ${node.x + node.w},${node.y + node.h / 2} ${node.x + node.w / 2},${node.y + node.h} ${node.x},${node.y + node.h / 2}`" :fill="nodeFill(node)" :stroke="nodeStroke(node)" stroke-width="1.4" />
                  </template>
                  <template v-else-if="node.type === 'start' || node.type === 'end' || node.type === 'event'">
                    <ellipse :cx="node.x + node.w / 2" :cy="node.y + node.h / 2" :rx="node.w / 2" :ry="node.h / 2" :fill="nodeFill(node)" :stroke="nodeStroke(node)" :stroke-width="node.type === 'end' ? 2.4 : 1.5" />
                    <ellipse v-if="node.type === 'end'" :cx="node.x + node.w / 2" :cy="node.y + node.h / 2" :rx="Math.max(2, node.w / 2 - 3)" :ry="Math.max(2, node.h / 2 - 3)" fill="none" :stroke="nodeStroke(node)" stroke-width="1" />
                  </template>
                  <template v-else>
                    <rect :x="node.x" :y="node.y" :width="node.w" :height="node.h" :rx="String(node.shape || '').toLowerCase().includes('round') ? 8 : 2" :fill="nodeFill(node)" :stroke="nodeStroke(node)" stroke-width="1.3" />
                  </template>
                  <template v-if="!node.outside">
                    <text v-for="(line, lineIndex) in node.lines" :key="lineIndex" :x="node.x + node.w / 2" :y="node.y + node.h / 2 - (node.lines.length - 1) * (node.fontSize * 0.58) + lineIndex * (node.fontSize * 1.16) + node.fontSize * 0.35" text-anchor="middle" :font-size="node.fontSize" :font-weight="node.bold ? 700 : 400">{{ line }}</text>
                  </template>
                  <template v-else>
                    <text v-for="(line, lineIndex) in node.lines" :key="lineIndex" :x="node.x + node.w + 6" :y="node.y + node.h / 2 - (node.lines.length - 1) * 6 + lineIndex * 12 + 4" :font-size="Math.max(10, Math.min(13, node.fontSize))" class="event-label">{{ line }}</text>
                  </template>
                </g>
              </g>
            </g>
          </svg>
        </div>
        <div class="flow-foot">共 {{ (flow.nodes || []).length }} 个流程节点 · {{ (flow.edges || []).length }} 条连线 · {{ laneList.length }} 条泳道 · 滚轮缩放 · 拖拽画布平移</div>
      </section>
    </Teleport>
  </div>
  <p v-else class="muted">当前流程尚无可展示的源资料流程图。</p>
</template>



<style scoped>
.process-flow-root { min-width: 0; }
.flow-frame { border: 1px solid var(--line); border-radius: 9px; background: #fff; overflow: hidden; display: flex; flex-direction: column; height: 560px; max-height: 72vh; }
.flow-frame.expanded { position: fixed; inset: 20px; z-index: 131; height: auto; max-height: none; border-radius: 12px; box-shadow: var(--overlay); }
.flow-backdrop { position: fixed; inset: 0; z-index: 130; background: rgba(32, 42, 50, .42); }
.flow-tools { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 8px 12px; border-bottom: 1px solid var(--line); background: #fff; flex-wrap: wrap; }
.flow-title { display: flex; flex-direction: column; min-width: 160px; gap: 2px; }
.flow-title strong { font-size: 13px; }
.flow-title small { color: var(--muted); font-size: 11px; }
.flow-tools select { width: auto; max-width: 340px; min-height: 30px; padding: 3px 8px; }
.flow-actions { display: flex; align-items: center; gap: 5px; margin-left: auto; }
.flow-btn { border: 1px solid var(--line); background: #fff; border-radius: 6px; min-width: 28px; height: 28px; padding: 0 6px; display: inline-flex; align-items: center; justify-content: center; gap: 4px; color: var(--ink); cursor: pointer; font-size: 13px; }
.flow-btn:hover { border-color: #ecb3b3; color: var(--action); background: #fff7f7; }
.flow-expand { padding: 0 8px; font-size: 12px; }
.flow-zoom { min-width: 42px; text-align: center; font-size: 11px; color: var(--muted); }
.flow-canvas-wrap { flex: 1; min-height: 0; overflow: hidden; background: radial-gradient(#e3e8ee 1px, transparent 1px) 0 0/18px 18px #fbfcfd; }
.flow-canvas-wrap svg { width: 100%; height: 100%; display: block; cursor: grab; touch-action: none; user-select: none; }
.flow-canvas-wrap svg:active { cursor: grabbing; }
.flow-foot { padding: 6px 12px; border-top: 1px solid var(--line); color: var(--muted); font-size: 11px; text-align: center; }
.flow-nodes text { fill: #303133; pointer-events: none; }
.flow-nodes .event-label { fill: #4a3f39; }
.lane-text { fill: #852323; font-weight: 700; pointer-events: none; }
.flow-annotations text { fill: #684444; pointer-events: none; }
@media (max-width: 760px) { .flow-frame { height: 440px; } .flow-frame.expanded { inset: 8px; } }
</style>
