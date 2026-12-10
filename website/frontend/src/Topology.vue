<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import { Crosshair, Maximize, Minus, Plus } from 'lucide-vue-next'
import { sameId, type Asset, type Edge, type Id } from './api'
import { domainLabels, label } from './ui'

const props = defineProps<{ nodes: Asset[]; edges: Edge[]; selected?: Id; hit?: string }>()
const emit = defineEmits<{ select: [asset: Asset] }>()
const canvas = ref<HTMLElement>()
const arrow = `arrow-${useId()}`
const scale = ref(1), pan = ref({ x: 0, y: 0 })
const moved = ref<Record<string, { x: number; y: number }>>({})
const width = 168, height = 61
const groups = computed(() => Object.keys(domainLabels).map(domain => ({ domain, nodes: props.nodes.filter(node => node.domain === domain) })).filter(group => group.nodes.length))
const positions = computed(() => Object.fromEntries(groups.value.flatMap((group, col) => group.nodes.map((node, row) => [String(node.id), moved.value[String(node.id)] ?? { x: 30 + col * 226, y: 62 + row * 98 }]))))
const links = computed(() => props.edges.flatMap(edge => {
  const start = positions.value[String(edge.sourceId)], end = positions.value[String(edge.targetId)]
  if (!start || !end) return []
  const flip = start.x > end.x
  const vertical = Math.abs(start.x - end.x) < width
  const down = start.y < end.y
  const x1 = start.x + (vertical ? width / 2 : flip ? 0 : width), y1 = start.y + (vertical ? down ? height : 0 : height / 2)
  const x2 = end.x + (vertical ? width / 2 : flip ? width : 0), y2 = end.y + (vertical ? down ? 0 : height : height / 2)
  const midX = (x1 + x2) / 2, midY = (y1 + y2) / 2
  const path = vertical ? `M ${x1} ${y1} C ${x1 + 46} ${midY}, ${x2 + 46} ${midY}, ${x2} ${y2}` : `M ${x1} ${y1} C ${midX} ${y1}, ${midX} ${y2}, ${x2} ${y2}`
  return [{ edge, path, x: midX + (vertical ? 31 : 0), y: midY - 7, active: sameId(props.selected, edge.sourceId) || sameId(props.selected, edge.targetId) }]
}))
function bounds() {
  const points = Object.values(positions.value)
  return {
    left: Math.min(0, ...points.map(p => p.x)), top: Math.min(0, ...points.map(p => p.y)),
    right: Math.max(0, ...points.map(p => p.x + width + 30)), bottom: Math.max(0, ...points.map(p => p.y + height + 30)),
  }
}
function fit(reset = false) {
  if (reset) moved.value = {}
  if (!canvas.value || !props.nodes.length) return
  const box = bounds(), w = canvas.value.clientWidth, h = canvas.value.clientHeight
  if (!w || !h) return
  scale.value = Math.max(0.15, Math.min(1, w / (box.right - box.left + 32), h / (box.bottom - box.top + 26)))
  pan.value = { x: (w - (box.right + box.left) * scale.value) / 2, y: Math.max(10, (h - (box.bottom + box.top) * scale.value) / 2) }
}
function zoom(multiplier: number, x = (canvas.value?.clientWidth ?? 0) / 2, y = (canvas.value?.clientHeight ?? 0) / 2) {
  const next = Math.max(0.15, Math.min(2.5, scale.value * multiplier))
  const ratio = next / scale.value
  pan.value = { x: x + (pan.value.x - x) * ratio, y: y + (pan.value.y - y) * ratio }
  scale.value = next
}
function locate() {
  const point = positions.value[String(props.selected)]
  if (!point || !canvas.value) return
  scale.value = Math.max(scale.value, 0.85)
  pan.value = { x: canvas.value.clientWidth / 2 - (point.x + width / 2) * scale.value, y: canvas.value.clientHeight / 2 - (point.y + height / 2) * scale.value }
}
let drag: { pointer: number; startX: number; startY: number; x: number; y: number; node?: string; moved: boolean } | undefined
let suppressClick = false
function dragStart(event: PointerEvent, node?: Asset) {
  if (event.button !== 0 || !canvas.value || (event.target instanceof Element && event.target.closest('.graph-tools'))) return
  const id = node ? String(node.id) : undefined
  const origin = id ? positions.value[id] : pan.value
  suppressClick = false
  drag = { pointer: event.pointerId, startX: event.clientX, startY: event.clientY, x: origin.x, y: origin.y, node: id, moved: false }
}
function dragMove(event: PointerEvent) {
  if (!drag || drag.pointer !== event.pointerId) return
  const dx = event.clientX - drag.startX, dy = event.clientY - drag.startY
  if (!drag.moved && Math.hypot(dx, dy) < 4) return
  drag.moved = true
  if (drag.node) moved.value = { ...moved.value, [drag.node]: { x: drag.x + dx / scale.value, y: drag.y + dy / scale.value } }
  else pan.value = { x: drag.x + dx, y: drag.y + dy }
}
function dragEnd(event: PointerEvent) {
  if (drag?.pointer === event.pointerId) { suppressClick = drag.moved; drag = undefined }
}
function select(node: Asset, event: MouseEvent) { if (event.detail === 0 || !suppressClick) emit('select', node) }
function keyDown(event: KeyboardEvent) {
  if (event.target !== canvas.value) return
  const deltas: Record<string, [number, number]> = { ArrowUp: [0, 36], ArrowDown: [0, -36], ArrowLeft: [36, 0], ArrowRight: [-36, 0] }
  const delta = deltas[event.key]
  if (delta) { event.preventDefault(); pan.value = { x: pan.value.x + delta[0], y: pan.value.y + delta[1] } }
  if (event.key === '+' || event.key === '=') zoom(1.2)
  if (event.key === '-') zoom(0.83)
  if (event.key === '0') fit()
}
function wheel(event: WheelEvent) {
  if (!event.ctrlKey || !canvas.value) return
  event.preventDefault()
  const box = canvas.value.getBoundingClientRect()
  zoom(event.deltaY < 0 ? 1.13 : 0.885, event.clientX - box.left, event.clientY - box.top)
}
let observer: ResizeObserver | undefined
onMounted(() => { if (canvas.value) { observer = new ResizeObserver(() => fit()); observer.observe(canvas.value); canvas.value.addEventListener('wheel', wheel, { passive: false }) }; window.addEventListener('pointermove', dragMove); window.addEventListener('pointerup', dragEnd); window.addEventListener('pointercancel', dragEnd) })
onBeforeUnmount(() => { observer?.disconnect(); canvas.value?.removeEventListener('wheel', wheel); window.removeEventListener('pointermove', dragMove); window.removeEventListener('pointerup', dragEnd); window.removeEventListener('pointercancel', dragEnd) })
watch(() => props.nodes.map(node => node.id).join(','), async () => { await nextTick(); fit() })
watch(() => props.hit, async () => { await nextTick(); locate() })
</script>

<template>
  <div ref="canvas" class="graph" role="region" aria-label="架构拓扑。方向键平移，加减键缩放，零键适应画布。" tabindex="0" @pointerdown="dragStart($event)" @keydown="keyDown">
    <div class="graph-layer" :style="{ transform: `translate(${pan.x}px, ${pan.y}px) scale(${scale})` }">
      <div v-for="(group, col) in groups" :key="group.domain" class="graph-group" :style="{ left: `${30 + col * 226}px` }">{{ label(group.domain) }} <span>{{ group.nodes.length }}</span></div>
      <svg class="graph-lines" width="1" height="1" aria-hidden="true"><defs><marker :id="arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M 0 0 L 10 5 L 0 10 z" fill="context-stroke" /></marker></defs><g v-for="link in links" :key="link.edge.id" :class="{ 'edge-active': link.active }"><title>{{ label(link.edge.type) }}</title><path :d="link.path" :marker-end="`url(#${arrow})`" /><text v-if="link.active" :x="link.x" :y="link.y">{{ label(link.edge.type) }}</text></g></svg>
      <button v-for="node in nodes" :key="node.id" class="graph-node" :data-domain="node.domain" :aria-pressed="sameId(node.id, selected)" :title="`${node.name} · ${node.code}`" :style="{ left: `${positions[String(node.id)]?.x ?? 0}px`, top: `${positions[String(node.id)]?.y ?? 0}px`, width: `${width}px`, height: `${height}px` }" @pointerdown.stop="dragStart($event, node)" @click="select(node, $event)" @focus="($event.target as HTMLElement).matches(':focus-visible') && !drag && emit('select', node)"><strong>{{ node.name }}</strong><small>{{ node.code }} · {{ label(node.type) }}</small></button>
    </div>
    <div class="graph-tools" aria-label="画布工具"><button aria-label="缩小" class="icon-button" @click="zoom(0.83)"><Minus :size="16" /></button><output>{{ Math.round(scale * 100) }}%</output><button aria-label="放大" class="icon-button" @click="zoom(1.2)"><Plus :size="16" /></button><button aria-label="定位所选资产" class="icon-button" :disabled="selected == null" @click="locate"><Crosshair :size="16" /></button><button aria-label="重置布局并适应画布" class="icon-button" @click="fit(true)"><Maximize :size="15" /></button></div>
  </div>
</template>
