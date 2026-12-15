<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { GitFork } from 'lucide-vue-next'
import { api, errorText, segment, type Asset, type Data } from './api'
import { label, text } from './ui'

interface ModelRelation { id: string; sourceId: string; sourceCode: string; sourceName: string; sourceType: string; targetId: string; targetCode: string; targetName: string; targetType: string; type: string; relationKey?: string; sourceRelationId?: string; name?: string; rawType?: string; metadata?: Data }
interface ErRelation { id: string; sourceId: string; targetId: string; sourceName?: string; targetName?: string; cardinality?: string; rawCardinality?: string; relationType?: string; sourceRelationId?: string; relationName?: string; description?: string; constraintText?: string; ruleText?: string; confirmationState?: string }
interface Attribute { id: string; name: string; pk?: boolean; fk?: boolean; type?: string; definition?: string; valueScope?: string; sourceOccurrences?: unknown[] }
interface KeyRow { id: string; keyKind: string; name: string; attributes?: string[]; targetAttributes?: string[]; confirmationState?: string }
interface Occurrence { diagramId: string; diagramName: string; diagramVersion: number; topic?: string; pageNo: number; title?: string; occurrenceKey?: string }

const props = withDefaults(defineProps<{ assetId: string; assetName?: string; baselineId?: string }>(), { assetName: '', baselineId: '' })
const emit = defineEmits<{ select: [Asset] }>()
const relations = ref<ModelRelation[]>([]), erRelations = ref<ErRelation[]>([]), attributes = ref<Attribute[]>([]), keys = ref<KeyRow[]>([]), occurrences = ref<Occurrence[]>([])
const busy = ref(false), error = ref('')
const relationLimit = ref(12)
const erLimit = ref(20)

function query(extra = '') { return `${props.baselineId ? `baselineId=${segment(props.baselineId)}` : ''}${extra ? `&${extra}` : ''}` }
async function load() {
  if (!props.assetId) return
  busy.value = true; error.value = ''
  try {
    const q = query()
    const [rel, erRel, attr, key, occ] = await Promise.all([
      api<ModelRelation[]>(`/modeling/relations?assetId=${segment(props.assetId)}${props.baselineId ? `&baselineId=${segment(props.baselineId)}` : ''}`, { timeout: 60000 }),
      api<{ items: ErRelation[] }>(`/er/relations?entityId=${segment(props.assetId)}&pageSize=200${q ? `&${q}` : ''}`, { timeout: 60000 }),
      api<{ items: Attribute[] }>(`/er/attributes?entityId=${segment(props.assetId)}&pageSize=200${q ? `&${q}` : ''}`, { timeout: 60000 }),
      api<{ items: KeyRow[] }>(`/er/keys?entityId=${segment(props.assetId)}&pageSize=200${q ? `&${q}` : ''}`, { timeout: 60000 }),
      api<Occurrence[]>(`/er/assets/${segment(props.assetId)}/occurrences${props.baselineId ? `?baselineId=${segment(props.baselineId)}` : ''}`, { timeout: 60000 }),
    ])
    relations.value = rel
    erRelations.value = erRel.items || []
    attributes.value = attr.items || []
    keys.value = key.items || []
    occurrences.value = occ
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = false }
}
watch(() => [props.assetId, props.baselineId], load, { immediate: true })

const endpoint = (rel: ModelRelation) => {
  const outgoing = String(rel.sourceId) === String(props.assetId)
  return { outgoing, id: outgoing ? rel.targetId : rel.sourceId, name: outgoing ? rel.targetName : rel.sourceName, code: outgoing ? rel.targetCode : rel.sourceCode, type: outgoing ? rel.targetType : rel.sourceType }
}
function metadata(rel: ModelRelation) { return (rel.metadata || {}) as Data }
const relationsWithConstraint = computed(() => relations.value.map(rel => ({
  relation: rel,
  endpoint: endpoint(rel),
  constraint: String(metadata(rel).constraint || metadata(rel).constraintText || ''),
  rule: String(metadata(rel).businessRule || metadata(rel).ruleText || ''),
  description: String(metadata(rel).description || ''),
  er: erRelations.value.find(er => (String(er.sourceId) === String(rel.sourceId) && String(er.targetId) === String(rel.targetId))
    || (String(er.sourceId) === String(rel.targetId) && String(er.targetId) === String(rel.sourceId))
    || (er.sourceRelationId && rel.sourceRelationId && er.sourceRelationId === rel.sourceRelationId)),
})))
const displayedRelations = computed(() => relationsWithConstraint.value.slice(0, relationLimit.value))
const displayedErRelations = computed(() => erRelations.value.slice(0, erLimit.value))
const chartNodes = computed(() => {
  const map = new Map<string, { id: string; name: string; code: string; type: string; edge: string }>()
  map.set(String(props.assetId), { id: String(props.assetId), name: props.assetName || '当前资产', code: '当前资产', type: 'SELF', edge: '' })
  for (const item of relationsWithConstraint.value) {
    if (!item.endpoint.id || map.has(String(item.endpoint.id))) continue
    if (map.size >= 13) break
    map.set(String(item.endpoint.id), { id: String(item.endpoint.id), name: item.endpoint.name, code: item.endpoint.code, type: item.endpoint.type, edge: label(item.relation.type) })
  }
  for (const er of erRelations.value) {
    const otherId = String(er.sourceId) === String(props.assetId) ? String(er.targetId) : String(er.sourceId)
    const otherName = String(er.sourceId) === String(props.assetId) ? er.targetName : er.sourceName
    if (!map.has(otherId)) map.set(otherId, { id: otherId, name: otherName || otherId, code: 'ER关系', type: 'ENTITY', edge: er.cardinality || '关联' })
  }
  return [...map.values()]
})
const chartNodesPositioned = computed(() => {
  const nodes = chartNodes.value, radius = 136, center = 180
  return nodes.map((node, index) => {
    if (index === 0) return { ...node, x: center, y: center }
    const angle = ((index - 1) / Math.max(1, nodes.length - 1)) * Math.PI * 2 - Math.PI / 2
    return { ...node, x: center + Math.cos(angle) * radius, y: center + Math.sin(angle) * radius }
  })
})
function selectNeighbor(node: { id: string; name: string; type: string; code: string }) {
  if (node.id === String(props.assetId)) return
  const domain = node.type === 'ENTITY' || node.type === 'BUSINESS_OBJECT' || node.type === 'PROCESS' || node.type === 'DOMAIN' ? 'BUSINESS' : 'BUSINESS'
  emit('select', { id: node.id, name: node.name, code: node.code, type: node.type === 'SELF' ? 'ENTITY' : node.type, domain, status: 'ACTIVE', version: 0, orgId: '', attributes: {} } as unknown as Asset)
}
function fieldText(field: Attribute) { return [field.type || '类型未知', field.definition || ''].filter(Boolean).join(' · ') }
function clip(value: string, max = 10) { return value.length > max ? value.slice(0, max) + '…' : value }
</script>
<template>
  <section class="relation-panel">
    <div class="relation-heading"><h4><GitFork :size="16" />关联关系与约束</h4><span v-if="busy" class="muted">加载中…</span></div>
    <p v-if="error" class="inline-error">{{ error }}</p>
    <template v-if="!busy || relations.length || erRelations.length">
      <div v-if="chartNodes.length > 1" class="relation-chart" aria-label="关联关系图">
        <svg viewBox="0 0 360 360" role="img">
          <line v-for="node in chartNodesPositioned.slice(1)" :key="`line-${node.id}`" :x1="180" :y1="180" :x2="node.x" :y2="node.y" stroke="#a9b7c1" stroke-width="1.4" />
          <g v-for="node in chartNodesPositioned" :key="node.id" class="chart-node" :class="{ center: node.id === String(assetId) }" @click="selectNeighbor(node)">
            <circle :cx="node.x" :cy="node.y" :r="node.id === String(assetId) ? 31 : 24" :fill="node.id === String(assetId) ? '#11685f' : '#ffffff'" stroke="#11685f" stroke-width="1.6" />
            <text :x="node.x" :y="node.y + 4" text-anchor="middle" :fill="node.id === String(assetId) ? '#fff' : '#23343f'">{{ clip(node.name, node.id === String(assetId) ? 5 : 4) }}</text>
            <title>{{ node.name }} · {{ node.code }} {{ node.edge ? `· ${node.edge}` : '' }}</title>
          </g>
        </svg>
      </div>
      <p v-else-if="!busy" class="muted relation-empty">暂无已发布关联关系</p>
      <div v-if="relationsWithConstraint.length" class="relation-cards">
        <article v-for="item in displayedRelations" :key="item.relation.id" class="relation-card">
          <header>
            <button class="link relation-target" @click="selectNeighbor(item.endpoint)">{{ item.endpoint.name }}</button>
            <span class="relation-type">{{ item.endpoint.outgoing ? '出向 →' : '入向 ←' }} {{ label(item.relation.type) }}</span>
            <span v-if="item.er?.cardinality" class="chip chip-info">基数 {{ item.er.cardinality }}</span>
            <span v-if="item.relation.sourceRelationId" class="muted">{{ item.relation.sourceRelationId }}</span>
          </header>
          <strong v-if="item.relation.name" class="relation-name">{{ item.relation.name }}</strong>
          <p v-if="item.description">{{ item.description }}</p>
          <dl v-if="item.constraint || item.rule" class="constraint-list">
            <template v-if="item.constraint"><dt>约束条件</dt><dd>{{ item.constraint }}</dd></template>
            <template v-if="item.rule"><dt>业务规则</dt><dd>{{ item.rule }}</dd></template>
          </dl>
        </article>
      </div>
      <button v-if="relationsWithConstraint.length > relationLimit" class="button load-more" @click="relationLimit += Math.min(80, relationsWithConstraint.length - relationLimit)">已显示 {{ Math.min(relationLimit, relationsWithConstraint.length) }} / {{ relationsWithConstraint.length }} 条，加载更多</button>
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
            <RouterLink class="link" :to="{ path: `/er/diagrams/${item.diagramId}`, query: { page: item.pageNo, occurrence: item.occurrenceKey } }">{{ item.diagramName }} · 第 {{ item.pageNo }} 页</RouterLink>
            <span>v{{ item.diagramVersion }}</span>
          </li>
        </ul>
      </div>
    </template>
  </section>
</template>
<style scoped>
.relation-panel { display: flex; flex-direction: column; gap: 10px; }
.relation-heading { display: flex; align-items: center; gap: 10px; justify-content: space-between; }
.relation-chart { border: 1px solid var(--line); border-radius: var(--radius-panel); background: #fbfcfd; padding: 4px; }
.relation-chart svg { width: 100%; height: 260px; display: block; }
.chart-node { cursor: pointer; }
.chart-node text { font-size: 9px; pointer-events: none; }
.chart-node:hover circle { stroke-width: 3; }
.relation-cards { display: flex; flex-direction: column; gap: 8px; }
.relation-card { border: 1px solid var(--line); border-radius: var(--radius-controls); padding: 10px; background: #fff; display: flex; flex-direction: column; gap: 5px; }
.relation-card header { display: flex; gap: 7px; align-items: center; flex-wrap: wrap; }
.relation-target { font-weight: 600; }
.relation-type { color: var(--muted); font-size: 12px; }
.relation-name { font-size: 13px; font-weight: 600; }
.relation-card p { font-size: 12px; color: var(--muted); margin: 0; }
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
