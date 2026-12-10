<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowRight, Plus, Trash2 } from 'lucide-vue-next'
import type { Data } from './api'

interface FlowNode { id: string; type: 'start' | 'task' | 'gateway' | 'end'; name: string; x: number; y: number }
interface FlowEdge { id: string; from: string; to: string; label?: string }
interface Flow { nodes: FlowNode[]; edges: FlowEdge[] }

const props = withDefaults(defineProps<{ modelValue: Data; disabled?: boolean; readonly?: boolean }>(), { disabled: false, readonly: false })
const emit = defineEmits<{ 'update:modelValue': [value: Data] }>()
const selected = ref('')
const drag = ref<{ id: string; startX: number; startY: number; x: number; y: number } | null>(null)
const linkFrom = ref(''), linkTo = ref('')
const width = 660, height = 380, nodeWidth = 124, nodeHeight = 44

const flow = computed<Flow>(() => {
  const value = props.modelValue?.flow
  if (value && typeof value === 'object' && Array.isArray((value as Flow).nodes)) return value as Flow
  return {
    nodes: [
      { id: 'start', type: 'start', name: '开始', x: 30, y: 160 },
      { id: 'task-1', type: 'task', name: '业务任务', x: 210, y: 150 },
      { id: 'end', type: 'end', name: '结束', x: 520, y: 160 },
    ],
    edges: [
      { id: 'e-1', from: 'start', to: 'task-1' },
      { id: 'e-2', from: 'task-1', to: 'end' },
    ],
  }
})
const nodeById = computed(() => new Map(flow.value.nodes.map(node => [node.id, node])))
const selectedNode = computed(() => nodeById.value.get(selected.value) || null)
const edgePaths = computed(() => flow.value.edges.flatMap(edge => {
  const from = nodeById.value.get(edge.from), to = nodeById.value.get(edge.to)
  if (!from || !to) return []
  const x1 = from.x + nodeWidth / 2, y1 = from.y + nodeHeight / 2
  const x2 = to.x + nodeWidth / 2, y2 = to.y + nodeHeight / 2
  return [{ edge, path: `M ${x1} ${y1} L ${x2} ${y2}`, midX: (x1 + x2) / 2, midY: (y1 + y2) / 2 }]
}))

function update(next: Flow) {
  emit('update:modelValue', { ...props.modelValue, flow: next })
}
function addNode(type: FlowNode['type']) {
  const names = { start: '开始', task: '业务任务', gateway: '判断', end: '结束' }
  const id = `${type}-${Date.now()}`
  update({ ...flow.value, nodes: [...flow.value.nodes, { id, type, name: names[type], x: 40 + flow.value.nodes.length % 4 * 140, y: 40 + Math.floor(flow.value.nodes.length / 4) * 90 }] })
  selected.value = id
}
function removeNode() {
  if (!selected.value) return
  update({ nodes: flow.value.nodes.filter(node => node.id !== selected.value), edges: flow.value.edges.filter(edge => edge.from !== selected.value && edge.to !== selected.value) })
  selected.value = ''
}
function rename(event: Event) {
  if (!selectedNode.value) return
  const name = (event.target as HTMLInputElement).value
  update({ ...flow.value, nodes: flow.value.nodes.map(node => node.id === selected.value ? { ...node, name } : node) })
}
function connect() {
  if (!linkFrom.value || !linkTo.value || linkFrom.value === linkTo.value) return
  if (flow.value.edges.some(edge => edge.from === linkFrom.value && edge.to === linkTo.value)) return
  update({ ...flow.value, edges: [...flow.value.edges, { id: `edge-${Date.now()}`, from: linkFrom.value, to: linkTo.value }] })
  linkFrom.value = ''; linkTo.value = ''
}
function startDrag(event: PointerEvent, node: FlowNode) {
  if (props.disabled || props.readonly || event.button !== 0) return
  selected.value = node.id
  drag.value = { id: node.id, startX: event.clientX, startY: event.clientY, x: node.x, y: node.y }
  ;(event.target as HTMLElement).setPointerCapture?.(event.pointerId)
}
function moveDrag(event: PointerEvent) {
  if (!drag.value) return
  const dx = event.clientX - drag.value.startX, dy = event.clientY - drag.value.startY
  const x = Math.max(0, Math.min(width - nodeWidth, drag.value.x + dx))
  const y = Math.max(0, Math.min(height - nodeHeight, drag.value.y + dy))
  update({ ...flow.value, nodes: flow.value.nodes.map(node => node.id === drag.value?.id ? { ...node, x, y } : node) })
}
function endDrag() { drag.value = null }
</script>

<template>
  <div class="bpmn" :class="{ readonly }">
    <div v-if="!readonly" class="bpmn-tools">
      <button class="button" :disabled="disabled" @click="addNode('start')"><Plus :size="14" />开始</button>
      <button class="button" :disabled="disabled" @click="addNode('task')"><Plus :size="14" />任务</button>
      <button class="button" :disabled="disabled" @click="addNode('gateway')"><Plus :size="14" />网关</button>
      <button class="button" :disabled="disabled" @click="addNode('end')"><Plus :size="14" />结束</button>
      <span class="bpmn-sep"></span>
      <select v-model="linkFrom" :disabled="disabled" aria-label="连线起点"><option value="">起点</option><option v-for="node in flow.nodes" :key="node.id" :value="node.id">{{ node.name }}</option></select>
      <ArrowRight :size="14" class="muted" />
      <select v-model="linkTo" :disabled="disabled" aria-label="连线终点"><option value="">终点</option><option v-for="node in flow.nodes" :key="node.id" :value="node.id">{{ node.name }}</option></select>
      <button class="button" :disabled="disabled || !linkFrom || !linkTo" @click="connect">连线</button>
      <button class="button danger" :disabled="disabled || !selected" @click="removeNode"><Trash2 :size="14" />删除</button>
    </div>
    <div class="bpmn-canvas" :style="{ height: `${height}px` }" @pointermove="moveDrag" @pointerup="endDrag" @pointerleave="endDrag">
      <svg :width="width" :height="height" class="bpmn-lines" aria-hidden="true">
        <defs><marker id="bpmn-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto"><path d="M 0 0 L 10 5 L 0 10 z" fill="#9aa5b1" /></marker></defs>
        <g v-for="item in edgePaths" :key="item.edge.id"><path :d="item.path" marker-end="url(#bpmn-arrow)" /><text v-if="item.edge.label" :x="item.midX" :y="item.midY - 6">{{ item.edge.label }}</text></g>
      </svg>
      <button v-for="node in flow.nodes" :key="node.id" class="bpmn-node" :class="[`type-${node.type}`, { selected: selected === node.id }]" :style="{ left: `${node.x}px`, top: `${node.y}px`, width: `${nodeWidth}px`, height: `${nodeHeight}px` }" :aria-label="node.name" @pointerdown="startDrag($event, node)"><span>{{ node.name }}</span></button>
    </div>
    <div v-if="!readonly && selectedNode" class="bpmn-props"><label class="field"><span>节点名称</span><input :value="selectedNode.name" :disabled="disabled" maxlength="40" @input="rename"></label><span class="muted">类型：{{ selectedNode.type === 'start' ? '开始事件' : selectedNode.type === 'gateway' ? '网关' : selectedNode.type === 'end' ? '结束事件' : '任务' }}</span></div>
  </div>
</template>

<style scoped>
.bpmn { border: 1px solid var(--line); border-radius: 9px; overflow: hidden; background: #fff; }
.bpmn-tools { display: flex; align-items: center; gap: 8px; padding: 8px 10px; border-bottom: 1px solid var(--line); flex-wrap: wrap; }
.bpmn-tools select { width: auto; min-width: 100px; }
.bpmn-sep { flex: 1; }
.bpmn-canvas { position: relative; background: #fbfcfd; background-image: radial-gradient(#e3e8ee 1px, transparent 1px); background-size: 18px 18px; touch-action: none; overflow: hidden; }
.bpmn-lines { position: absolute; inset: 0; pointer-events: none; }
.bpmn-lines path { fill: none; stroke: #9aa5b1; stroke-width: 1.6; }
.bpmn-lines text { font-size: 11px; fill: #7a8699; }
.bpmn-node { position: absolute; border: 1.5px solid #f0b37a; background: #fff7ef; color: #303133; border-radius: 6px; display: grid; place-items: center; font-size: 12px; cursor: grab; padding: 4px 8px; text-align: center; }
.bpmn-node.type-start, .bpmn-node.type-end { border-radius: 50%; background: #e9f8ef; border-color: #1f9d55; }
.bpmn-node.type-gateway { transform: rotate(45deg); border-color: #d48806; background: #fff7e6; }
.bpmn-node.type-gateway span { transform: rotate(-45deg); }
.bpmn-node.selected { box-shadow: 0 0 0 3px rgba(245, 130, 32, 0.22); border-color: #f58220; }
.bpmn-node:active { cursor: grabbing; }
.bpmn-props { display: flex; gap: 14px; align-items: flex-end; padding: 8px 10px; border-top: 1px solid var(--line); }
.bpmn-props .field { min-width: 220px; }
</style>
