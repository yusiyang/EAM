<script setup lang="ts">
import { computed, ref } from 'vue'
import { download, isData, newId, type Asset, type Data, type GraphData } from './api'
import { indexGraph } from './businessModel'
import RecordData from './RecordData.vue'
import ErEditor from './ErEditor.vue'
const props = defineProps<{ graph: GraphData; current?: Asset; editor: boolean }>()
const emit = defineEmits<{ select: [a: Asset] }>()
const model = defineModel<Data>({ required: true })
const idx = computed(() => indexGraph(props.graph))
const assets = computed(() => props.graph.nodes.filter((a) => ['ENTITY', 'BUSINESS_OBJECT'].includes(a.type)))
const diagram = ref<SVGSVGElement>(),
  target = ref('')
const cards = ['1:1', '1:N', 'N:M'],
  colors = ['#a81010', '#276897', '#8a5299', '#737373']
const fields = {
  name: '关系名称',
  pk: '主键',
  fk: '外键',
  description: '关系描述',
  constraint: '约束条件',
  rule: '业务规则',
}
function relations(a: Asset) {
  const values = (a === props.current ? model.value : a.attributes).entityRelations
  return Array.isArray(values) ? values.filter(isData) : []
}
function update(list: Data[]) {
  model.value = { ...model.value, entityRelations: list }
}
const edges = computed(() => {
  const selected = props.current
  if (!selected) return []
  const lines: { a: Asset; b: Asset; type: string; name: string; keys: string; detail?: Data }[] = []
  const allowed = new Set(assets.value)
  for (const a of assets.value) {
    const p = idx.value.parent.get(a)
    if (p && allowed.has(p) && (a === selected || p === selected))
      lines.push({
        a: p,
        b: a,
        type: String(a.attributes.cardinality || ''),
        name: '归属',
        keys: [p.attributes.primaryKey, a.attributes.foreignKey].filter(Boolean).join(' → '),
      })
    for (const r of relations(a)) {
      const b = idx.value.ids.get(String(r.target))
      if (b && allowed.has(b) && (a === selected || b === selected))
        lines.push({
          a,
          b,
          type: String(r.type),
          name: String(r.name || ''),
          keys: [r.pk, r.fk].filter(Boolean).join(' → '),
          detail: r,
        })
    }
  }
  for (const e of props.graph.edges) {
    const a = idx.value.ids.get(String(e.sourceId)),
      b = idx.value.ids.get(String(e.targetId))
    if (a && b && e.type === 'BELONGS_TO_OBJECT' && idx.value.parent.get(a) === b) continue
    if (a && b && e.type === 'RELATES_TO' && Array.isArray(a.attributes.entityRelations) &&
      a.attributes.entityRelations.some(r => isData(r) && String(r.target) === String(b.id))) continue
    if (a && b && allowed.has(a) && allowed.has(b) && (a === selected || b === selected))
      lines.push({
        a,
        b,
        type: String(b.attributes.cardinality || ''),
        name: e.type,
        keys: [a.attributes.primaryKey, b.attributes.foreignKey].filter(Boolean).join(' → '),
      })
  }
  return lines.map((l) => ({
    ...l,
    other: l.a === selected ? l.b : l.a,
    i: cards.indexOf(({ 一对一: '1:1', 一对多: '1:N', 多对多: 'N:M' } as Record<string, string>)[l.type] || l.type),
  }))
})
const height = computed(() => Math.max(200, edges.value.length * 105 + 60))
function exportDiagram(pdf: boolean) {
  if (!diagram.value) return
  const svg = diagram.value.cloneNode(true) as SVGSVGElement
  svg.setAttribute('xmlns', 'http://www.w3.org/2000/svg')
  if (!pdf) {
    download(new Blob([svg.outerHTML], { type: 'image/svg+xml' }), '实体关系.svg')
    return
  }
  const w = window.open('', '_blank')
  if (!w) {
    window.alert('请允许弹窗后再打印')
    return
  }
  svg.style.width = '100%'
  svg.style.height = 'auto'
  w.document.body.append(svg)
  w.print()
}
</script>
<template>
  <section v-if="current" class="panel padded">
    <div class="button-row">
      <b>直接关系 · {{ edges.length }}</b
      ><button class="button" @click="exportDiagram(false)">导出 SVG</button
      ><button class="button" @click="exportDiagram(true)">打印 / 保存 PDF</button>
    </div>
    <div class="table-scroll">
      <svg
        ref="diagram"
        width="840"
        :height="height"
        :viewBox="`0 0 840 ${height}`"
        font-size="13"
        text-anchor="middle"
      >
        <g v-for="(l, i) in edges" :key="i" :stroke="colors[l.i] || colors[3]" fill="white">
          <path
            :d="`M195 ${height / 2} L330 ${60 + i * 105} H630`"
            fill="none"
            :stroke-dasharray="['', '8 4', '3 3'][l.i]"
            stroke-width="2"
          />
          <text x="480" :y="49 + i * 105" stroke="none" fill="#333">
            {{ l.a === current ? '→' : '←' }} {{ l.name }} {{ l.type }}
          </text>
          <text x="480" :y="81 + i * 105" stroke="none" fill="#555">{{ l.keys }}</text>
          <g
            role="button"
            tabindex="0"
            cursor="pointer"
            @click="emit('select', l.other)"
            @keydown.enter="emit('select', l.other)"
          >
            <rect x="630" :y="30 + i * 105" width="200" height="60" rx="6" />
            <text x="730" :y="65 + i * 105" fill="#222" stroke="none">{{ l.other.name }}</text>
          </g>
        </g>
        <rect x="5" :y="height / 2 - 30" width="190" height="60" fill="#fff1f1" stroke="#a00" rx="6" />
        <text x="100" :y="height / 2 + 5">{{ current.name }}</text>
      </svg>
    </div>
    <details>
      <summary>节点属性与关系详情</summary>
      <RecordData :value="model" :omit="['er']" />
      <div v-for="(l, i) in edges" :key="i">
        {{ l.a.name }} → {{ l.b.name }} · {{ l.name }} {{ l.keys }}<RecordData v-if="l.detail" :value="l.detail" />
      </div>
    </details>
    <div v-if="editor" class="button-row">
      <select v-model="target" aria-label="目标实体">
        <option value="">选择关联对象或实体</option>
        <option v-for="a in assets.filter((a) => a !== current)" :key="a.id" :value="a.id">
          {{ a.name }} · {{ a.code }}
        </option></select
      ><button
        class="button"
        :disabled="!target"
        @click="update([...relations(current), { id: newId(), target, type: '1:N' }])"
      >
        添加关系
      </button>
    </div>
    <fieldset v-for="(r, i) in relations(current)" :key="String(r.id)" :disabled="!editor">
      <legend>{{ idx.ids.get(String(r.target))?.name }} · {{ r.id }}</legend>
      <select v-model="r.type" aria-label="基数">
        <option v-for="c in cards" :key="c">{{ c }}</option></select
      ><label v-for="(v, k) in fields" :key="k">{{ v }}<input v-model="r[k]" /></label
      ><button class="link" @click="update(relations(current).filter((_, j) => i !== j))">移除</button>
    </fieldset>
    <details v-if="current.type === 'ENTITY'">
      <summary>字段级 ER 图</summary>
      <ErEditor v-model="model" :readonly="!editor" />
    </details>
  </section>
  <p v-else class="muted">从目录选择业务对象或实体，查看并维护关联。</p>
</template>
<style scoped>
fieldset {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  border: 1px solid var(--line);
  margin: 10px 0;
}
select {
  width: auto;
}
summary {
  padding: 12px 0;
  cursor: pointer;
}
.table-scroll {
  max-height: 500px;
  overflow: auto;
}
</style>
