<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { ArrowRight, Plus, Trash2 } from 'lucide-vue-next'
import { download, newId, type Asset, type Data } from './api'
import { escapeHtml, flowSvg, saveReport } from './businessModel'

interface FlowNode extends Data {
  id: string
  type: 'start' | 'task' | 'gateway' | 'event' | 'end'
  name: string
  x: number
  y: number
  laneId?: string
}
interface FlowEdge {
  id: string
  from: string
  to: string
  label?: string
}
interface Lane {
  id: string
  name: string
}
interface Flow {
  nodes: FlowNode[]
  edges: FlowEdge[]
  lanes?: Lane[]
}
const props = defineProps<{
  modelValue: Data
  disabled?: boolean
  readonly?: boolean
  hot?: string[]
  catalog?: Asset[]
}>()
const viewport = ref<HTMLElement>()
const manualZoom = ref<number>()
const available = ref({ width: 0, height: 0 })
const checked = ref(false)
watch(viewport, (el, _, cleanup) => {
  if (!el) return
  const observer = new ResizeObserver(([entry]) => {
    const { width, height } = entry.contentRect
    available.value = { width, height }
  })
  observer.observe(el)
  cleanup(() => observer.disconnect())
}, { flush: 'post' })
const info = {
  code: '编号',
  purpose: '目的',
  definition: '定义',
  scope: '范围',
  inputEntities: '输入实体',
  outputEntities: '输出实体',
  capability: '所属能力',
  businessRole: '执行角色',
  owner: '责任人',
  system: '关联系统',
  trigger: '事件触发条件',
  rule: '业务规则',
}
const choices = computed(() => ({
  entity: props.catalog?.filter((a) => a.type === 'ENTITY'),
  capability: props.catalog?.filter((a) => a.type === 'CAPABILITY'),
}))
function exportFlow(documentMode: boolean) {
  const svg = flowSvg(props.modelValue, props.hot)
  if (documentMode) saveReport('业务流程', svg + `<pre>${escapeHtml(JSON.stringify(flow.value, null, 2))}</pre>`)
  else download(new Blob([svg], { type: 'image/svg+xml' }), '业务流程.svg')
}
const pan = ref<{ x: number; y: number }>()
function startPan(e: PointerEvent) {
  if (e.button !== 0 || (e.target as Element).closest('button')) return
  const el = e.currentTarget as HTMLElement
  pan.value = { x: e.clientX + el.scrollLeft, y: e.clientY + el.scrollTop }
  el.setPointerCapture(e.pointerId)
}
function movePan(e: PointerEvent) {
  if (pan.value) (e.currentTarget as HTMLElement).scrollTo(pan.value.x - e.clientX, pan.value.y - e.clientY)
}
const emit = defineEmits<{ 'update:modelValue': [value: Data] }>()
const selected = ref(''),
  linkFrom = ref(''),
  linkTo = ref('')
const marker = useId()
const names = { start: '开始', task: '任务', gateway: '网关', event: '事件', end: '结束' }
import { connector, nodeHeight, nodeWidth, laneHeight } from './bpmnLayout'
const initial: Flow = { nodes: [], edges: [] }
const palette = { ...names, gateway: '排他网关', parallel: '并行网关' }
function drop(e: DragEvent) {
  const kind = e.dataTransfer?.getData('application/x-bpmn') as keyof typeof palette
  if (!Object.hasOwn(palette, kind)) return
  const r = (e.currentTarget as HTMLElement).getBoundingClientRect()
  addNode(kind, { x: snap((e.clientX - r.left) / zoom.value - 62), y: snap((e.clientY - r.top) / zoom.value - 22) })
}
const snap = (v: number) => Math.max(0, Math.round(v / 10) * 10)
function route(id: string) {
  const n = nodeById.value.get(id)
  return n?.type === 'gateway' ? (n.gatewayType === 'parallel' ? '并行' : '排他') : '顺序'
}
const flow = computed<Flow>(() => {
  const raw = props.modelValue.flow as Flow | undefined
  if (!raw) return initial
  return Array.isArray(raw.nodes) && Array.isArray(raw.edges) && (!raw.lanes || Array.isArray(raw.lanes))
    ? raw
    : { nodes: [], edges: [] }
})
const unsupported = computed(() => props.modelValue.flow != null && props.modelValue.flow !== flow.value)
const missing = computed(() => props.readonly && props.modelValue.flow == null)
const lanes = computed(() => flow.value.lanes || [])
const nodeById = computed(() => new Map(flow.value.nodes.map((node) => [node.id, node])))
const current = computed(() => nodeById.value.get(selected.value))
const width = computed(() => drag.value?.width ?? Math.max(flow.value.nodes.length ? 320 : 760, ...flow.value.nodes.map(n => n.x + nodeWidth + 42)))
const height = computed(() => drag.value?.height ?? Math.max(lanes.value.length * laneHeight, flow.value.nodes.length ? 174 : 340, ...flow.value.nodes.map(n => n.y + nodeHeight + 46)))
const zoom = computed(() => {
  if (manualZoom.value != null) return manualZoom.value
  const size = available.value
  if (!size.width || !size.height || !flow.value.nodes.length) return 1
  return Math.min(1.5, size.width / width.value, size.height / height.value)
})
function fit() {
  manualZoom.value = undefined
  viewport.value?.scrollTo(0, 0)
}
watch(flow, () => {
  if (props.readonly) fit()
})
const paths = computed(() =>
  flow.value.edges.flatMap((edge) => {
    const a = nodeById.value.get(edge.from),
      b = nodeById.value.get(edge.to)
    if (!a || !b) return []
    return [{ edge, ...connector(a, b, flow.value.nodes) }]
  }),
)
function update(patch: Partial<Flow>) {
  if (!props.disabled && !props.readonly && !unsupported.value)
    emit('update:modelValue', { ...props.modelValue, flow: { ...flow.value, ...patch } })
}
function edit(node: FlowNode, patch: Partial<FlowNode>) {
  update({ nodes: flow.value.nodes.map((n) => (n === node ? { ...n, ...patch } : n)) })
}
function addNode(kind: keyof typeof palette, point?: { x: number; y: number }) {
  // The model validator accepts intermediate events as tasks with trigger metadata.
  const type = kind === 'parallel' ? 'gateway' : kind === 'event' ? 'task' : kind
  const id = newId(),
    lane = point
      ? lanes.value[Math.min(lanes.value.length - 1, Math.floor(point.y / laneHeight))]
      : lanes.value.find((l) => l.id === current.value?.laneId) || lanes.value[0]
  const y = lane ? lanes.value.indexOf(lane) * laneHeight + 56 : (point?.y ?? 40)
  let x = point?.x ?? 20
  while (flow.value.nodes.some((n) => Math.abs(n.x - x) < 145 && Math.abs(n.y - y) < 60)) x += 170
  update({
    nodes: [
      ...flow.value.nodes,
      {
        id,
        type,
        name: palette[kind],
        ...(kind === 'event' && { eventTask: true }),
        ...(type === 'gateway' && { gatewayType: kind === 'parallel' ? 'parallel' : 'exclusive' }),
        x,
        y,
        ...(lane && { laneId: lane.id }),
      },
    ],
  })
  selected.value = id
}
function removeNode() {
  const id = selected.value
  update({
    nodes: flow.value.nodes.filter((n) => n.id !== id),
    edges: flow.value.edges.filter((e) => e.from !== id && e.to !== id),
  })
  if (linkFrom.value === id) linkFrom.value = ''
  if (linkTo.value === id) linkTo.value = ''
  selected.value = ''
}
function addLane() {
  const lane = { id: newId(), name: `角色${lanes.value.length + 1}` }
  if (lanes.value.length) update({ lanes: [...lanes.value, lane] })
  else {
    const first = { id: newId(), name: String(props.modelValue.businessRole || '角色1') }
    update({
      lanes: [first, { ...lane, name: '角色2' }],
      nodes: flow.value.nodes.map((n, i) => ({ ...n, laneId: first.id, x: 24 + i * 176, y: 64 })),
    })
  }
}
function removeLane(lane: Lane) {
  const rest = lanes.value.filter((l) => l !== lane)
  const nodes = flow.value.nodes.map((n) => {
    const index = lanes.value.findIndex((l) => l.id === n.laneId)
    if (!rest.length) {
      const { laneId, ...plain } = n
      return plain
    }
    return index > lanes.value.indexOf(lane) ? { ...n, y: n.y - laneHeight } : n
  })
  update({ lanes: rest, nodes })
}
function assignLane(node: FlowNode, id: string) {
  const index = lanes.value.findIndex((l) => l.id === id)
  let x = node.x
  while (flow.value.nodes.some((n) => n !== node && n.laneId === id && Math.abs(n.x - x) < 145)) x += 170
  edit(node, { laneId: id, x, y: index * laneHeight + 64 })
}
const canConnect = computed(
  () =>
    nodeById.value.has(linkFrom.value) &&
    nodeById.value.has(linkTo.value) &&
    linkFrom.value !== linkTo.value &&
    !flow.value.edges.some((e) => e.from === linkFrom.value && e.to === linkTo.value),
)
function connect() {
  if (!canConnect.value) return
  update({ edges: [...flow.value.edges, { id: newId(), from: linkFrom.value, to: linkTo.value }] })
  linkFrom.value = linkTo.value = ''
}
const drag = ref<{ id: string; dx: number; dy: number; width: number; height: number }>()
function startDrag(event: PointerEvent, node: FlowNode) {
  if (props.disabled || props.readonly || event.button !== 0) return
  selected.value = node.id
  drag.value = {
    id: node.id, dx: event.clientX / zoom.value - node.x, dy: event.clientY / zoom.value - node.y,
    width: width.value, height: height.value,
  }
  ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
}
function moveDrag(event: PointerEvent) {
  const d = drag.value,
    node = d && nodeById.value.get(d.id)
  if (!d || !node) return
  const x = snap(event.clientX / zoom.value - d.dx),
    y = snap(event.clientY / zoom.value - d.dy)
  const index = Math.min(Math.floor((y + nodeHeight / 2) / laneHeight), lanes.value.length - 1)
  const lane = lanes.value[index]
  edit(
    node,
    lane
      ? {
          x,
          laneId: lane.id,
          y: Math.max(index * laneHeight + 32, Math.min(y, (index + 1) * laneHeight - nodeHeight - 6)),
        }
      : { x, y },
  )
}
function reachable(roots: FlowNode[], links: Map<string, string[]>) {
  const seen = new Set(roots.map((n) => n.id))
  for (const id of seen) for (const next of links.get(id) || []) seen.add(next)
  return seen
}
function validate() {
  if (unsupported.value) return ''
  const { nodes, edges } = flow.value
  const starts = nodes.filter((n) => n.type === 'start'),
    ends = nodes.filter((n) => n.type === 'end')
  if (!starts.length || !ends.length) return '流程需要开始和结束事件。'
  if (nodes.some((n) => typeof n.id !== 'string' || !n.id.trim()) || nodeById.value.size !== nodes.length)
    return '节点 ID 缺失或重复。'
  if (
    edges.some((e) => typeof e.id !== 'string' || !e.id.trim()) ||
    new Set(edges.map((e) => e.id)).size !== edges.length
  )
    return '连线 ID 缺失或重复。'
  if (nodes.some((n) => !Object.hasOwn(names, n.type))) return '节点类型无效。'
  if (nodes.some((n) => !n.name?.trim())) return '请填写节点名称。'
  if (lanes.value.some((l) => !l.name?.trim())) return '请填写泳道角色。'
  const forward = new Map<string, string[]>(),
    reverse = new Map<string, string[]>()
  for (const n of nodes) {
    forward.set(n.id, [])
    reverse.set(n.id, [])
  }
  for (const e of edges) {
    const from = nodeById.value.get(e.from),
      to = nodeById.value.get(e.to)
    if (!from || !to) return '连线引用了不存在的节点。'
    if (from.type === 'end' || to.type === 'start') return '开始事件不能有入线，结束事件不能有出线。'
    if (from === to || forward.get(e.from)?.includes(e.to)) return '存在自连接或重复连线。'
    forward.get(e.from)!.push(e.to)
    reverse.get(e.to)!.push(e.from)
  }
  const visited = reachable(starts, forward),
    finish = reachable(ends, reverse)
  const missing = nodes.filter((n) => !visited.has(n.id)),
    stuck = nodes.filter((n) => !finish.has(n.id))
  if (missing.length) return `从开始事件无法到达 ${missing.map((n) => n.name).join('、')}。`
  if (stuck.length) return `${stuck.map((n) => n.name).join('、')} 无法到达结束事件。`
  return ''
}
const error = computed(validate)
defineExpose({ validate: () => (props.modelValue.flow == null ? '' : validate()) })
</script>

<template>
  <p v-if="unsupported" class="feedback warning">无法识别历史流程图，已保留原数据。</p>
  <p v-else-if="missing" class="muted">暂无人工维护的 BPMN 流程节点。</p>
  <fieldset v-else class="bpmn" :disabled="disabled">
    <div class="tools">
      <label
        >缩放 {{ Math.round(zoom * 100) }}% <input type="range" min="0.01" max="2" step="0.01" :value="zoom" @input="manualZoom = ($event.target as HTMLInputElement).valueAsNumber"
      /></label>
      <button type="button" class="button" @click="fit">适应全图</button>
      <button type="button" class="button" @click="checked = true">流程校验</button>
      <button
        v-for="(t, i) in ['导出 SVG', '导出文档']"
        :key="t"
        type="button"
        class="button"
        :disabled="!flow.nodes.length"
        @click="exportFlow(!!i)"
      >
        {{ t }}
      </button>
      <span v-if="checked && !error" role="status">连通性校验通过</span>
    </div>
    <div v-if="!readonly" class="tools">
      <button
        v-for="(name, type) in palette"
        :key="type"
        type="button"
        class="button"
        draggable="true"
        @dragstart="$event.dataTransfer?.setData('application/x-bpmn', type)"
        @click="addNode(type)"
      >
        <Plus :size="14" />{{ name }}
      </button>
      <button type="button" class="button" @click="addLane"><Plus :size="14" />角色泳道</button>
      <select v-model="linkFrom" aria-label="连线起点">
        <option value="">起点</option>
        <option v-for="n in flow.nodes" :key="n.id" :value="n.id" :disabled="n.type === 'end'">{{ n.name }}</option>
      </select>
      <ArrowRight :size="14" />
      <select v-model="linkTo" aria-label="连线终点">
        <option value="">终点</option>
        <option v-for="n in flow.nodes" :key="n.id" :value="n.id" :disabled="n.type === 'start'">{{ n.name }}</option>
      </select>
      <button type="button" class="button primary" :disabled="!canConnect" @click="connect">连线</button>
    </div>
    <div class="board">
      <div ref="viewport" class="viewport" :style="{ '--diagram-height': `${height}px` }" @pointerdown="startPan" @pointermove="movePan" @lostpointercapture="pan = undefined">
        <div
          class="canvas"
          :style="{ width: `${width}px`, height: `${height}px`, zoom }"
          @drop.prevent="drop"
          @dragover.prevent
          @pointermove="moveDrag"
          @pointerup="drag = undefined"
          @pointercancel="drag = undefined"
          @lostpointercapture="drag = undefined"
        >
          <div
            v-for="(lane, i) in lanes"
            :key="lane.id"
            class="lane"
            :style="{ top: `${i * laneHeight}px`, height: `${laneHeight}px` }"
          >
            <strong>{{ lane.name }}</strong>
          </div>
          <svg :width="width" :height="height" aria-hidden="true">
            <defs>
              <marker :id="marker" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                <path d="M0 0L10 5L0 10Z" fill="#a33535" />
              </marker>
            </defs>
            <g v-for="p in paths" :key="p.edge.id">
              <path
                :d="p.path" fill="none"
                :marker-end="`url(#${marker})`"
                :stroke="hot?.includes(p.edge.id) ? '#e00000' : '#a33535'"
                :stroke-width="hot?.includes(p.edge.id) ? 4 : 1.8"
              />
              <text :x="p.x" :y="p.y - 6" text-anchor="middle">{{ p.edge.label }}</text>
            </g>
          </svg>
          <button
            v-for="node in flow.nodes"
            :key="node.id"
            type="button"
            class="bpmn-node"
            :class="[node.eventTask ? 'event' : node.type, { selected: selected === node.id }]"
            :title="node.name"
            :style="{ left: `${node.x}px`, top: `${node.y}px`, width: `${nodeWidth}px`, height: `${nodeHeight}px` }"
            @pointerdown="startDrag($event, node)"
            @click="selected = node.id"
          >
            <span
              >{{ node.type === 'gateway' ? (node.gatewayType === 'parallel' ? '+ ' : '× ') : '' }}{{ node.name }}</span
            >
          </button>
          <i
            v-for="n in flow.nodes.filter((n) => hot?.includes(n.id))"
            :key="'hot' + n.id"
            :style="{ left: n.x - 4 + 'px', top: n.y - 4 + 'px' }"
          />
        </div>
      </div>
      <div v-if="catalog || current" class="properties">
        <template v-if="current"
          ><b>{{ names[current.type] }} · {{ current.name }}</b>
          <label
            >名称<input
              :readonly="readonly"
              :value="current.name"
              @input="edit(current, { name: ($event.target as HTMLInputElement).value })"
          /></label>
          <label v-for="(title, k) in info" :key="k"
            >{{ title
            }}<input
              :readonly="readonly"
              :list="
                k === 'capability' ? marker + 'capability' : k.endsWith('Entities') ? marker + 'entity' : undefined
              "
              :value="current[k]"
              @input="edit(current, { [k]: ($event.target as HTMLInputElement).value })"
          /></label>
          <datalist v-for="(list, key) in choices" :key="key" :id="marker + key">
            <option v-for="a in list" :key="a.id" :value="a.code">{{ a.name }}</option>
          </datalist> </template
        ><span v-else class="muted">选择节点查看属性</span>
      </div>
    </div>
    <template v-if="!readonly">
      <div v-if="current" class="tools">
        <span>{{ names[current.type] }}</span
        ><input
          aria-label="节点名称"
          maxlength="40"
          :value="current.name"
          @input="edit(current, { name: ($event.target as HTMLInputElement).value })"
        />
        <select
          v-if="lanes.length"
          aria-label="所属角色"
          :value="current.laneId"
          @change="assignLane(current, ($event.target as HTMLSelectElement).value)"
        >
          <option v-for="l in lanes" :key="l.id" :value="l.id">{{ l.name }}</option>
        </select>
        <button type="button" class="button danger" @click="removeNode">删除节点</button>
      </div>
      <div v-if="lanes.length" class="tools">
        <span class="muted">角色泳道 · 移空后可删除</span>
        <template v-for="l in lanes" :key="l.id">
          <input
            aria-label="泳道角色"
            :value="l.name"
            @input="
              update({
                lanes: lanes.map((item) =>
                  item === l ? { ...l, name: ($event.target as HTMLInputElement).value } : item,
                ),
              })
            "
          />
          <button
            type="button"
            class="icon-button"
            aria-label="删除泳道"
            :disabled="lanes.length > 1 && flow.nodes.some((n) => n.laneId === l.id)"
            @click="removeLane(l)"
          >
            <Trash2 :size="15" />
          </button>
        </template>
      </div>
      <div v-for="e in flow.edges" :key="e.id" class="tools">
        <span
          >{{ route(e.from) }} · {{ nodeById.get(e.from)?.name || e.from }} →
          {{ nodeById.get(e.to)?.name || e.to }}</span
        >
        <input
          aria-label="连线条件"
          placeholder="连线条件（可选）"
          :value="e.label"
          @input="
            update({
              edges: flow.edges.map((item) =>
                item === e ? { ...e, label: ($event.target as HTMLInputElement).value } : item,
              ),
            })
          "
        />
        <button
          type="button"
          class="icon-button"
          aria-label="删除连线"
          @click="update({ edges: flow.edges.filter((item) => item !== e) })"
        >
          <Trash2 :size="15" />
        </button>
      </div>
    </template>
    <p v-if="error" class="feedback danger" role="alert">{{ error }}</p>
  </fieldset>
</template>

<style scoped>
.properties {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 200px), 1fr));
  gap: 8px;
  padding: 12px;
  border-top: 1px solid var(--line);
  font-size: 12px;
}
.properties b { grid-column: 1 / -1; }
.properties input {
  width: 100%;
}
.canvas i {
  position: absolute;
  width: 132px;
  height: 52px;
  border: 3px solid #d00;
  pointer-events: none;
}
.viewport {
  cursor: move;
  touch-action: none;
}
.bpmn {
  min-width: 0;
  padding: 0;
  margin: 0;
  border: 1px solid var(--line);
  border-radius: 9px;
  overflow: hidden;
  background: #fff;
}
.tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-top: 1px solid var(--line);
  overflow-wrap: anywhere;
}
.tools select,
.tools input {
  width: auto;
  max-width: 100%;
}
.viewport {
  overflow: auto;
  display: flex;
  padding: 12px;
  height: clamp(48dvh, calc(var(--diagram-height) + 24px), 82dvh);
  background: radial-gradient(#e3e8ee 1px, transparent 1px) 0 0/18px 18px #fbfcfd;
}
.canvas {
  position: relative;
  margin: auto;
  flex: none;
}
.lane {
  position: absolute;
  width: 100%;
  border-top: 1px solid #e3baba;
}
.lane:nth-child(even) {
  background: #fff3f380;
}
.lane strong {
  display: inline-block;
  padding: 4px 12px;
  color: #a00000;
  background: #ffeaea;
}
svg {
  position: relative;
  pointer-events: none;
}
text {
  fill: #980000;
  font-size: 12px;
  stroke: white;
  stroke-width: 4px;
  paint-order: stroke;
}
.bpmn-node {
  position: absolute;
  border: 1.5px solid #dc9696;
  background: #fff8f8;
  color: #303133;
  border-radius: 6px;
  font-size: 12px;
  cursor: grab;
  padding: 4px 8px;
  touch-action: none;
  opacity: 1;
}
.bpmn-node span {
  display: block;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.start,
.end {
  border-radius: 50%;
  background: #e9f8ef;
  border-color: #1f9d55;
}
.event {
  border-radius: 50%;
  background: #fff2cc;
  border-color: #d48806;
}
.end {
  border: 3px double #1f9d55;
}
.gateway {
  background: #ffd391;
  clip-path: polygon(50% 0, 100% 50%, 50% 100%, 0 50%);
  padding-inline: 28px;
}
.selected,
.bpmn-node:focus-visible {
  box-shadow: 0 0 0 3px #c0000040;
  border-color: #c00000;
  background: #ffd6d6;
}
.gateway.selected,
.gateway:focus-visible {
  background: #e76767;
}
</style>
