<script setup lang="ts">
import { computed, ref } from 'vue'
import { Plus, Trash2 } from 'lucide-vue-next'
import { newId, type Data } from './api'

type Field = { id: string; name: string; type: string; pk: boolean }
type Entity = { id: string; name: string; x: number; y: number; fields: Field[] }
const options = ['1:1', '1:N', 'N:M'] as const
type Edge = { id: string; source: string; target: string; sourceField: string; targetField: string; cardinality: typeof options[number] }
type Diagram = { nodes: Entity[]; edges: Edge[] }
const props = defineProps<{ modelValue: Data; disabled?: boolean; readonly?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: Data] }>()
const graph = computed<Diagram>(() => {
  const raw = props.modelValue.er as Diagram | undefined
  return Array.isArray(raw?.nodes) && Array.isArray(raw.edges) && raw.nodes.every(n => Array.isArray(n?.fields) && n.fields.every(Boolean)) && raw.edges.every(Boolean) ? raw : { nodes: [], edges: [] }
})
const unsupported = computed(() => props.modelValue.er != null && graph.value !== props.modelValue.er)
const entities = computed(() => new Map(graph.value.nodes.map(n => [n.id, n])))
const active = ref('')
const current = computed(() => entities.value.get(active.value) ?? graph.value.nodes[0])
const source = ref(''), target = ref(''), cardinality = ref<Edge['cardinality']>('1:N')
const key = (node: string, field: string) => JSON.stringify([node, field])
const fields = computed(() => new Map(graph.value.nodes.flatMap(node => node.fields.map(field => [key(node.id, field.id), { node, field }] as const))))
const foreign = computed(() => new Set(graph.value.edges.filter(e => e.cardinality !== 'N:M').map(e => key(e.target, e.targetField))))
const width = 212, row = 30, header = 36
const bottom = (n: Entity) => n.y + header + row * n.fields.length
const board = computed(() => ({ width: `${Math.max(620, ...graph.value.nodes.map(n => n.x + width + 100))}px`, height: `${Math.max(270, ...graph.value.nodes.map(n => bottom(n) + 60))}px` }))
const lines = computed(() => graph.value.edges.flatMap(e => {
  const a = entities.value.get(e.source), b = entities.value.get(e.target)
  if (!a || !b) return []
  const i = a.fields.findIndex(f => f.id === e.sourceField), j = b.fields.findIndex(f => f.id === e.targetField)
  if (i < 0 || j < 0) return []
  const side = Math.abs(a.x - b.x) < width + 36
  const x = a.x + (side || a.x < b.x ? width : 0), u = b.x + (side || b.x < a.x ? width : 0)
  const y = a.y + header + row * (i + .5), v = b.y + header + row * (j + .5)
  const mid = side ? Math.max(x, u) + 52 : (x + u) / 2
  return [{ e, x, y, u, v, mid, path: `M${x} ${y} H${mid} V${v} H${u}` }]
}))
function update(patch: Partial<Diagram>) {
  if (props.disabled || props.readonly || unsupported.value) return
  const attributes = { ...props.modelValue }
  if (patch.nodes?.length === 0) delete attributes.er
  else attributes.er = { ...graph.value, ...patch }
  emit('update:modelValue', attributes)
}
function edit(n: Entity, patch: Partial<Entity>, edges = graph.value.edges) {
  update({ nodes: graph.value.nodes.map(item => item === n ? { ...item, ...patch } : item), edges })
}
function addNode() {
  const nodes = graph.value.nodes, id = newId()
  let index = nodes.length + 1
  while (nodes.some(n => n.name === `实体${index}`)) index++
  const x = 24 + nodes.length % 2 * 330
  const y = Math.max(24, ...nodes.filter(n => Math.abs(n.x - x) < width + 20).map(n => bottom(n) + 46))
  update({ nodes: [...nodes, { id, name: `实体${index}`, x, y, fields: [{ id: newId(), name: 'id', type: 'BIGINT', pk: true }] }] })
  active.value = id
}
function remove(n: Entity, field?: Field) {
  const edges = graph.value.edges.filter(e => !(e.source === n.id && (!field || e.sourceField === field.id) || e.target === n.id && (!field || e.targetField === field.id)))
  const count = graph.value.edges.length - edges.length
  if (count && !window.confirm(`删除时将一并移除 ${count} 条关系，确定继续？`)) return
  if (field) edit(n, { fields: n.fields.filter(f => f !== field) }, edges)
  else update({ nodes: graph.value.nodes.filter(item => item !== n), edges })
  source.value = target.value = ''
}
function addField(n: Entity) {
  edit(n, { fields: [...n.fields, { id: newId(), name: '', type: 'VARCHAR(255)', pk: false }] })
}
function editField(n: Entity, f: Field, patch: Partial<Field>) {
  edit(n, { fields: n.fields.map(item => item === f ? { ...item, ...patch } : item) })
}
function choose(n: Entity, f: Field) {
  active.value = n.id
  if (!source.value || target.value) { source.value = key(n.id, f.id); target.value = '' }
  else target.value = key(n.id, f.id)
}
const pending = computed<Edge | null>(() => {
  const a = fields.value.get(source.value), b = fields.value.get(target.value)
  return a && b ? { id: '', source: a.node.id, sourceField: a.field.id, target: b.node.id, targetField: b.field.id, cardinality: cardinality.value } : null
})
function edgeError(e: Edge) {
  const a = key(e.source, e.sourceField), b = key(e.target, e.targetField)
  const from = fields.value.get(a), to = fields.value.get(b)
  if (!from || !to) return '关系引用的实体或字段不存在。'
  if (e.source === e.target) return '请选择不同实体的字段。'
  if (!options.includes(e.cardinality)) return '请选择有效基数。'
  if (!from.field.pk || (e.cardinality === 'N:M' && !to.field.pk)) return '起点须为主键，多对多关系两端均须为主键。'
  if (e.cardinality !== 'N:M' && from.field.type?.trim().toLowerCase() !== to.field.type?.trim().toLowerCase()) return '主外键类型须一致。'
  if (graph.value.edges.some(other => {
    const left = key(other.source, other.sourceField), right = key(other.target, other.targetField)
    return other !== e && ((left === a && right === b) || (left === b && right === a))
  })) return '字段关系重复。'
  return ''
}
function connect() {
  if (!pending.value || edgeError(pending.value)) return
  update({ edges: [...graph.value.edges, { ...pending.value, id: newId() }] })
  source.value = target.value = ''
}
function validIds(items: { id: string }[]) {
  return items.every(item => typeof item.id === 'string' && item.id.trim()) && new Set(items.map(item => item.id)).size === items.length
}
function validate() {
  if (unsupported.value || props.modelValue.er == null) return ''
  if (!graph.value.nodes.length) return '请至少添加一个实体。'
  if (!validIds(graph.value.nodes) || !validIds(graph.value.edges)) return '实体或关系 ID 缺失或重复。'
  const names = new Set<string>()
  for (const n of graph.value.nodes) {
    const name = n.name?.trim().toLowerCase()
    if (!name || names.has(name)) return '实体名称不能为空或重复。'
    names.add(name)
    if (!validIds(n.fields) || n.fields.some(f => typeof f.pk !== 'boolean')) return `${n.name} 的字段 ID 或主键标记无效。`
    if (!n.fields.some(f => f.pk)) return `${n.name} 至少需要一个主键。`
    const seen = new Set<string>()
    for (const f of n.fields) {
      const field = f.name?.trim().toLowerCase()
      if (!field || !f.type?.trim() || seen.has(field)) return `${n.name} 的字段名称和类型须填写，字段名不能重复。`
      seen.add(field)
    }
  }
  for (const e of graph.value.edges) { const error = edgeError(e); if (error) return error }
  return ''
}
defineExpose({ validate })
const error = computed(validate)
const drag = ref<{ id: string; dx: number; dy: number }>()
function start(event: PointerEvent, n: Entity) {
  if (props.disabled || props.readonly || event.button !== 0) return
  active.value = n.id
  drag.value = { id: n.id, dx: event.clientX - n.x, dy: event.clientY - n.y }
  ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
}
function move(event: PointerEvent) {
  const d = drag.value, n = d && entities.value.get(d.id)
  if (d && n) edit(n, { x: Math.max(0, event.clientX - d.dx), y: Math.max(0, event.clientY - d.dy) })
}
function caption(node: string, field: string) {
  const entry = fields.value.get(key(node, field))
  return entry ? `${entry.node.name}.${entry.field.name}` : '引用失效'
}
</script>

<template>
  <p v-if="unsupported" class="feedback warning">无法识别历史 ER 图，已保留原数据。</p>
  <fieldset v-else class="er" :disabled="disabled || readonly" @keydown.enter.stop>
    <div v-if="!readonly" class="tools">
      <button type="button" class="button primary" @click="addNode"><Plus :size="15" />新增实体</button>
      <span class="muted">拖动标题移动实体，依次点击字段选择起点和终点</span>
    </div>
    <div v-if="graph.nodes.length" class="viewport">
      <div class="board" :style="board" @pointermove="move" @pointerup="drag = undefined" @pointercancel="drag = undefined" @lostpointercapture="drag = undefined">
        <svg width="100%" height="100%" aria-hidden="true">
          <g v-for="l in lines" :key="l.e.id">
            <path :d="l.path" stroke="#b0080d" stroke-width="2" fill="none" />
            <circle :cx="l.x" :cy="l.y" r="4" fill="#b0080d"/><circle :cx="l.u" :cy="l.v" r="4" fill="#b0080d"/>
            <text :x="l.mid" :y="(l.y+l.v)/2+4" text-anchor="middle">{{ l.e.cardinality }}</text>
          </g>
        </svg>
        <div v-for="n in graph.nodes" :key="n.id" class="entity" :class="{ active: !readonly && current === n }" :style="{ left: `${n.x}px`, top: `${n.y}px`, width: `${width}px` }">
          <button type="button" class="title" :title="n.name" @pointerdown="start($event,n)" @click="active = n.id">{{ n.name || '未命名' }}</button>
          <button v-for="f in n.fields" :key="f.id" type="button" class="column" :class="{ chosen: [source,target].includes(key(n.id,f.id)) }" :title="`${n.name}.${f.name} · ${f.type}`" @click="choose(n,f)">
            <b>{{ f.pk ? 'PK ' : '' }}{{ foreign.has(key(n.id,f.id)) ? 'FK' : '' }}</b><span>{{ f.name }}</span><small>{{ f.type }}</small>
          </button>
        </div>
      </div>
    </div>
    <p v-else class="muted">暂无 ER 图{{ readonly ? '' : '，新增实体后可编辑主键与字段。' }}</p>
    <template v-if="current && !readonly">
      <div class="tools">
        <select :value="current.id" aria-label="选择实体" @change="active = ($event.target as HTMLSelectElement).value"><option value="" disabled>选择实体</option><option v-for="n in graph.nodes" :key="n.id" :value="n.id">{{ n.name }}</option></select>
        <input aria-label="实体名称" placeholder="实体名称" :value="current.name" @input="edit(current, { name: ($event.target as HTMLInputElement).value })">
        <button type="button" class="button" @click="addField(current)">新增字段</button>
        <button type="button" class="button danger" @click="remove(current)">删除实体</button>
      </div>
      <div v-for="f in current.fields" :key="f.id" class="field-row">
        <input aria-label="字段名称" placeholder="字段名" :value="f.name" @input="editField(current,f,{ name: ($event.target as HTMLInputElement).value })">
        <input aria-label="字段类型" placeholder="字段类型" :value="f.type" @input="editField(current,f,{ type: ($event.target as HTMLInputElement).value })">
        <label class="checkbox"><input type="checkbox" :checked="f.pk" @change="editField(current,f,{ pk: ($event.target as HTMLInputElement).checked })">主键</label>
        <button type="button" class="icon-button" aria-label="删除字段" @click="remove(current,f)"><Trash2 :size="15"/></button>
      </div>
      <div class="tools">
        <select v-model="source" aria-label="起点主键"><option value="">起点主键</option><option v-for="[id,item] in fields" :key="id" :value="id" :disabled="!item.field.pk">{{ item.node.name }}.{{ item.field.name }}</option></select>
        <select v-model="cardinality" aria-label="关系基数"><option v-for="c in options" :key="c">{{ c }}</option></select>
        <select v-model="target" aria-label="终点字段"><option value="">{{ cardinality === 'N:M' ? '终点主键' : '终点外键' }}</option><option v-for="[id,item] in fields" :key="id" :value="id">{{ item.node.name }}.{{ item.field.name }}</option></select>
        <button type="button" class="button" :disabled="!pending || !!edgeError(pending)" @click="connect">建立字段关系</button>
        <span v-if="pending && edgeError(pending)" class="muted">{{ edgeError(pending) }}</span>
      </div>
    </template>
    <div v-for="e in graph.edges" :key="e.id" class="tools">
      <span>{{ caption(e.source,e.sourceField) }} → {{ caption(e.target,e.targetField) }}</span>
      <strong v-if="readonly">{{ e.cardinality }}</strong>
      <template v-else>
        <select :value="e.cardinality" aria-label="修改基数" @change="update({ edges: graph.edges.map(item => item === e ? { ...item, cardinality: ($event.target as HTMLSelectElement).value as Edge['cardinality'] } : item) })"><option v-for="c in options" :key="c">{{ c }}</option></select>
        <button type="button" class="icon-button" aria-label="删除关系" @click="update({ edges: graph.edges.filter(item => item !== e) })"><Trash2 :size="15"/></button>
      </template>
    </div>
    <p v-if="error" class="feedback danger" role="alert">{{ error }}</p>
  </fieldset>
</template>

<style scoped>
.er { min-width: 0; margin: 0; padding: 0; border: 1px solid var(--line); border-radius: 9px; overflow: hidden; }
.tools,.field-row { display: flex; flex-wrap: wrap; align-items: center; padding: 8px 12px; gap: 8px; }
.tools { border-top: 1px solid var(--line); overflow-wrap: anywhere; }
.tools select,.tools input { width: auto; max-width: 100%; }
.field-row { display: grid; grid-template-columns: minmax(0,1fr) minmax(0,1fr) auto auto; padding-top: 0; }
.viewport { overflow: auto; max-height: 510px; background: radial-gradient(#e3e8ee 1px, transparent 1px) 0 0/18px 18px #fbfcfd; }
.board { position: relative; }
.entity { position: absolute; background: white; border-radius: 7px; box-shadow: 0 0 0 1px #dc9696; overflow: hidden; }
.active { box-shadow: 0 0 0 2px #c00000; z-index: 1; }
.entity button { width: 100%; text-align: left; padding: 0 10px; border: 0; opacity: 1; color: inherit; }
.title { height: 36px; background: #ffeded; font-weight: 600; touch-action: none; cursor: grab; }
.column { height: 30px; display: grid; align-items: center; grid-template-columns: 40px 1fr auto; background: white; font-size: 12px; }
.title,.column span,.column small { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.column small { max-width: 78px; color: #697586; }
.column b { color: var(--action); font-size: 10px; }
.column:enabled:hover,.column.chosen { background: #ffe6e6; }
.entity button:focus-visible { outline: 2px solid #b0080d; outline-offset: -2px; }
text { font-size: 12px; fill: var(--action-hover); stroke: white; stroke-width: 5px; paint-order: stroke; }
p { margin: 12px; }
</style>
