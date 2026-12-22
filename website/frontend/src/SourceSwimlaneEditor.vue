<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, Download, Plus, RotateCcw, Trash2 } from 'lucide-vue-next'
import type { FlowDoc, FlowEdge, FlowLane, FlowNode } from './processModel'

const props = defineProps<{
  initialFlow?: FlowDoc | null
  starterFlow?: FlowDoc | null
  title?: string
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
}

const NODE_W = 168
const NODE_H = 52
const NODE_GAP = 44
const LANE_H = 104
const TOP = 18
const BOTTOM = 18
const LABEL_W = 128
const LEFT = LABEL_W + 28

const lanes = ref<EditorLane[]>([])
const nodes = ref<EditorNode[]>([])
const selectedId = ref('')
const svgRef = ref<SVGSVGElement>()
const dragId = ref('')
const dragPreview = ref<{ x: number; y: number; laneIndex: number; target: number } | null>(null)
let sequence = 0

function uid(prefix: string): string {
  sequence += 1
  return `${prefix}-${Date.now().toString(36)}-${sequence}`
}

function loadFrom(flow: FlowDoc | null | undefined) {
  const inputLanes = Array.isArray(flow?.lanes) && flow.lanes.length
    ? flow.lanes.map((lane, index) => ({
        id: String(lane.id || uid('lane')),
        name: String(lane.name || `泳道${index + 1}`),
      }))
    : [{ id: uid('lane'), name: '主责角色' }]
  const laneIds = new Set(inputLanes.map((lane) => lane.id))
  const seen = new Set<string>()
  const inputNodes = (Array.isArray(flow?.nodes) ? flow.nodes : []).map((node, index) => {
    let id = String(node.id || uid('node'))
    while (seen.has(id)) id = uid('node')
    seen.add(id)
    return {
      id,
      name: String(node.name || ''),
      laneId: laneIds.has(String(node.laneId)) ? String(node.laneId) : inputLanes[index % inputLanes.length].id,
    }
  })
  lanes.value = inputLanes
  nodes.value = inputNodes
  selectedId.value = inputNodes[0]?.id || ''
  dragId.value = ''
  dragPreview.value = null
}

loadFrom(props.initialFlow)

const nodeLayouts = computed(() =>
  nodes.value.map((node, index) => {
    const laneIndex = Math.max(0, lanes.value.findIndex((lane) => lane.id === node.laneId))
    const text = node.name.trim() || `步骤${index + 1}`
    const rows: string[] = []
    for (let i = 0; i < text.length && rows.length < 2; i += 10) rows.push(text.slice(i, i + 10))
    if (text.length > 20 && rows.length === 2) rows[1] = `${rows[1].slice(0, 9)}…`
    return {
      id: node.id,
      index,
      laneIndex,
      text,
      rows: rows.length ? rows : ['未命名步骤'],
      x: LEFT + index * (NODE_W + NODE_GAP),
      y: TOP + laneIndex * LANE_H + (LANE_H - NODE_H) / 2,
    }
  }),
)

const flow = computed<FlowDoc>(() => {
  const count = Math.max(1, nodeLayouts.value.length)
  const width = Math.max(920, LEFT + count * (NODE_W + NODE_GAP) - NODE_GAP + 32)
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
    type: 'task',
    name: item.text,
    x: item.x,
    y: item.y,
    w: NODE_W,
    h: NODE_H,
    shape: 'round',
    laneId: lanes.value[item.laneIndex]?.id || lanes.value[0]?.id,
  }))
  const edgeOut: FlowEdge[] = nodeOut.slice(1).map((node, index) => ({
    id: `draw-edge-${index + 1}`,
    from: nodeOut[index].id,
    to: node.id,
    arrowEnd: true,
    type: 'sequence',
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
  const items = nodeLayouts.value
  return items.slice(1).map((to, index) => {
    const from = items[index]
    const x1 = from.x + NODE_W
    const y1 = from.y + NODE_H / 2
    const x2 = to.x
    const y2 = to.y + NODE_H / 2
    const midX = x1 + (x2 - x1) / 2
    return { id: `${from.id}-${to.id}`, d: `M ${x1} ${y1} H ${midX} V ${y2} H ${x2}` }
  })
})

const selectedNode = computed(() => nodes.value.find((node) => node.id === selectedId.value) || null)
const selectedIndex = computed(() => nodes.value.findIndex((node) => node.id === selectedId.value))

function selectNode(id: string) {
  selectedId.value = id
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

function addNode() {
  const laneId = selectedNode.value?.laneId || lanes.value[0]?.id
  if (!laneId) return
  const node: EditorNode = { id: uid('node'), name: `步骤${nodes.value.length + 1}`, laneId }
  nodes.value.push(node)
  selectedId.value = node.id
}

function removeNode(id: string) {
  const index = nodes.value.findIndex((node) => node.id === id)
  if (index < 0) return
  nodes.value = nodes.value.filter((node) => node.id !== id)
  if (selectedId.value === id) selectedId.value = nodes.value[Math.min(index, nodes.value.length - 1)]?.id || ''
}

function moveSelected(offset: number) {
  const index = selectedIndex.value
  const target = index + offset
  if (index < 0 || target < 0 || target >= nodes.value.length) return
  const next = [...nodes.value]
  ;[next[index], next[target]] = [next[target], next[index]]
  nodes.value = next
}

function loadStarter() {
  if (props.starterFlow) loadFrom(props.starterFlow)
}

function clearAll() {
  loadFrom(null)
}

function nodeTransform(id: string): string {
  const item = nodeLayouts.value.find((node) => node.id === id)
  if (!item) return ''
  if (dragId.value === id && dragPreview.value) {
    return `translate(${dragPreview.value.x - NODE_W / 2} ${dragPreview.value.y - NODE_H / 2})`
  }
  return `translate(${item.x} ${item.y})`
}

function startDrag(id: string, event: PointerEvent) {
  if (event.button !== 0 && event.pointerType === 'mouse') return
  selectNode(id)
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
  const rect = svgRef.value.getBoundingClientRect()
  const x = event.clientX - rect.left
  const y = event.clientY - rect.top
  dragPreview.value = {
    x,
    y,
    laneIndex: Math.max(0, Math.min(lanes.value.length - 1, Math.floor((y - TOP) / LANE_H))),
    target: Math.max(0, Math.min(nodes.value.length - 1, Math.floor((x - LEFT + NODE_GAP / 2) / (NODE_W + NODE_GAP)))),
  }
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
  const laneChanged = moved.laneId !== nodes.value[fromIndex].laneId
  if (laneChanged || preview.target !== fromIndex) nodes.value = next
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

watch([lanes, nodes], () => emit('change', flow.value), { deep: true })
</script>

<template>
  <div class="swe">
    <div class="swe-toolbar">
      <button type="button" class="button" @click="addNode"><Plus :size="14" />添加步骤</button>
      <button type="button" class="button" @click="addLane"><Plus :size="14" />添加泳道</button>
      <button type="button" class="button" :disabled="!starterFlow" @click="loadStarter"><RotateCcw :size="14" />载入结构泳道图</button>
      <button type="button" class="button" @click="clearAll">清空</button>
      <button type="button" class="button" @click="exportJson"><Download :size="14" />导出 JSON</button>
      <span class="swe-count">{{ lanes.length }} 条泳道 · {{ nodes.length }} 个步骤</span>
    </div>
    <div class="swe-body">
      <div class="swe-canvas-wrap">
        <svg
          ref="svgRef"
          class="swe-canvas"
          :width="flow.width"
          :height="flow.height"
          :viewBox="`0 0 ${flow.width} ${flow.height}`"
          role="img"
          aria-label="直接绘制源泳道图"
          @pointermove="onPointerMove"
          @pointerup="onPointerUp"
          @pointercancel="onPointerUp"
        >
          <defs>
            <marker id="swe-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
              <path d="M0 0 L10 5 L0 10 Z" fill="#65758b" />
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
          <path
            v-for="edge in edgePaths"
            :key="edge.id"
            :d="edge.d"
            fill="none"
            stroke="#65758b"
            stroke-width="1.5"
            marker-end="url(#swe-arrow)"
          />
          <g
            v-for="item in nodeLayouts"
            :key="item.id"
            class="swe-node"
            :class="{ 'is-selected': item.id === selectedId, 'is-dragging': item.id === dragId }"
            :transform="nodeTransform(item.id)"
            @pointerdown.stop="startDrag(item.id, $event)"
          >
            <rect :width="NODE_W" :height="NODE_H" rx="9" :fill="item.id === selectedId ? '#fff4ed' : '#ffffff'" :stroke="item.id === selectedId ? '#c95a16' : '#b9c6d8'" stroke-width="1.5" />
            <text
              v-for="(row, i) in item.rows"
              :key="i"
              :x="NODE_W / 2"
              :y="NODE_H / 2 + (i - (item.rows.length - 1) / 2) * 16 + 4"
              text-anchor="middle"
              font-size="12.5"
              :font-weight="item.id === selectedId ? 700 : 500"
              fill="#243142"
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
          <div class="swe-side-head"><strong>步骤（{{ nodes.length }}）</strong><button type="button" class="link" @click="addNode">＋添加</button></div>
          <div class="swe-step-list">
            <button
              v-for="(node, index) in nodes"
              :key="node.id"
              type="button"
              class="swe-step-item"
              :class="{ 'is-selected': node.id === selectedId }"
              @click="selectNode(node.id)"
            >
              <em>{{ index + 1 }}</em><span>{{ node.name.trim() || `步骤${index + 1}` }}</span>
            </button>
            <p v-if="!nodes.length" class="swe-empty">暂无步骤。点击「添加步骤」开始；也可先载入结构泳道图作为底稿。</p>
          </div>
        </div>
        <div v-if="selectedNode" class="swe-side-block">
          <div class="swe-side-head"><strong>选中步骤</strong><span class="swe-muted">#{{ selectedIndex + 1 }}</span></div>
          <label class="swe-field">
            <span>步骤名称</span>
            <input v-model="selectedNode.name" maxlength="40" placeholder="输入步骤名称" />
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
            <button type="button" class="button swe-danger" @click="removeNode(selectedNode.id)"><Trash2 :size="13" />删除</button>
          </div>
        </div>
        <p class="swe-tip">在画布上拖动节点可调整所属泳道和步骤顺序；步骤按从左到右自动顺序连线。保存前至少需要 2 个步骤。</p>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.swe { display: grid; gap: 10px; min-width: 0; }
.swe-toolbar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.swe-toolbar .button { min-height: 30px; padding: 4px 10px; font-size: 12.5px; }
.swe-count { margin-left: auto; color: var(--muted); font-size: 12px; }
.swe-body { display: grid; grid-template-columns: minmax(0, 1fr) 248px; gap: 12px; min-width: 0; align-items: start; }
.swe-canvas-wrap { border: 1px solid var(--line); border-radius: 10px; overflow: auto; max-height: 54vh; background: #fff; min-width: 0; }
.swe-canvas { display: block; touch-action: none; user-select: none; font-family: var(--font-sans); }
.swe-node { cursor: grab; }
.swe-node.is-dragging { cursor: grabbing; opacity: .85; }
.swe-side { display: grid; gap: 10px; align-content: start; min-width: 0; max-height: 58vh; overflow: auto; padding-right: 2px; }
.swe-side-block { display: grid; gap: 7px; padding: 9px; border: 1px solid var(--line); border-radius: 9px; background: #fbfcfe; min-width: 0; }
.swe-side-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: 12.5px; }
.swe-side-head .link { font-size: 12px; }
.swe-lane-list, .swe-step-list { display: grid; gap: 5px; max-height: 170px; overflow: auto; }
.swe-lane-row { display: flex; align-items: center; gap: 5px; min-width: 0; }
.swe-lane-dot { flex: none; width: 8px; height: 8px; border-radius: 50%; }
.swe-lane-row input { flex: 1; min-width: 0; height: 27px; padding: 2px 6px; border: 1px solid #dbe2eb; border-radius: 5px; font-size: 12.5px; }
.swe-icon-btn { flex: none; display: inline-grid; place-items: center; width: 24px; height: 24px; border: 0; border-radius: 4px; background: none; color: #8a95a5; cursor: pointer; padding: 0; }
.swe-icon-btn:hover:not(:disabled) { background: #fdeaea; color: #b00000; }
.swe-icon-btn:disabled { opacity: .3; cursor: default; }
.swe-step-list { max-height: 190px; }
.swe-step-item { display: flex; align-items: center; gap: 7px; width: 100%; min-height: 28px; padding: 3px 6px; border: 1px solid transparent; border-radius: 5px; background: none; font: inherit; font-size: 12.5px; text-align: left; color: #39485a; cursor: pointer; }
.swe-step-item:hover { background: #f1f5fa; }
.swe-step-item.is-selected { background: #fff3e8; border-color: #efc4a3; color: #a53f08; font-weight: 600; }
.swe-step-item em { flex: none; display: inline-grid; place-items: center; width: 19px; height: 19px; border-radius: 50%; background: #e8eef6; font-style: normal; font-size: 11px; color: #52657d; }
.swe-step-item span { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.swe-empty { margin: 0; padding: 4px 2px; color: var(--muted); font-size: 12px; line-height: 1.7; }
.swe-field { display: grid; gap: 3px; font-size: 12px; color: #667487; }
.swe-field input, .swe-field select { width: 100%; min-height: 29px; padding: 3px 7px; border: 1px solid #dbe2eb; border-radius: 5px; background: #fff; font-size: 12.5px; color: #2e3a49; }
.swe-move-row { display: flex; flex-wrap: wrap; gap: 5px; }
.swe-move-row .button { min-height: 27px; padding: 3px 7px; font-size: 12px; }
.swe-danger { color: #a42a2a; }
.swe-muted { color: var(--muted); font-size: 11.5px; }
.swe-tip { margin: 0; color: #7f8b9d; font-size: 11.5px; line-height: 1.7; }
@media (max-width: 960px) {
  .swe-body { grid-template-columns: minmax(0, 1fr); }
  .swe-side { max-height: none; }
}
</style>
