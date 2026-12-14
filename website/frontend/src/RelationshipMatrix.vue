<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowLeftRight, Download } from 'lucide-vue-next'
import type { Asset, Edge, GraphData, Id } from './api'
import { label, matches } from './ui'

const props = defineProps<GraphData>()
const presets = [
  ['CAPABILITY', 'APPLICATION'], ['PROCESS', 'ENTITY'], ['APPLICATION', 'TECHNOLOGY'],
  ['PROCESS', 'APPLICATION'], ['APPLICATION', 'DATA'], ['APPLICATION', 'INTEGRATION'],
  ['DATA', 'TECHNOLOGY'], ['BUSINESS', 'TECHNOLOGY'], ['BUSINESS', 'DATA'],
]
const preset = ref(0), reversed = ref(false), relation = ref(''), direction = ref('both')
const rowQuery = ref(''), colQuery = ref(''), mode = ref('matrix'), isolatedQuery = ref('')
const rowPage = ref(0), colPage = ref(0), pageSize = 15
const detail = ref<{ row: Asset; col: Asset }>()
const dimensions = computed(() => reversed.value ? [...presets[preset.value]].reverse() : presets[preset.value])
const types = computed(() => [...new Set(props.edges.map(edge => edge.type))].sort())
const destination = (id: Id) => ({ path: '/modeling', query: { asset: String(id) } })
const match = (node: Asset, query: string) => matches([node.name, node.code, label(node.type), label(node.domain)], query)
function axis(key: string, query: string) {
  return props.nodes.filter(node => (key === 'PROCESS' || key === 'CAPABILITY' || key === 'ENTITY'
    ? node.type === key : node.domain === key) && match(node, query))
}
const rows = computed(() => axis(dimensions.value[0], rowQuery.value))
const cols = computed(() => axis(dimensions.value[1], colQuery.value))
const isolated = computed(() => {
  const connected = new Set(props.edges.flatMap(edge => [String(edge.sourceId), String(edge.targetId)]))
  return props.nodes.filter(node => !connected.has(String(node.id)) && match(node, isolatedQuery.value))
})
const matrix = computed(() => {
  const rowIds = new Set(rows.value.map(node => String(node.id)))
  const colIds = new Set(cols.value.map(node => String(node.id)))
  const linkedCols = new Set<string>()
  const cells = new Map<string, Map<string, Edge[]>>()
  let count = 0
  for (const edge of props.edges) {
    if (relation.value && edge.type !== relation.value) continue
    const source = String(edge.sourceId), target = String(edge.targetId)
    const forward = rowIds.has(source) && colIds.has(target)
    const backward = rowIds.has(target) && colIds.has(source)
    if (!forward && !backward) continue
    if ((forward && direction.value === 'in') || (backward && direction.value === 'out')) continue
    const row = forward ? source : target, col = forward ? target : source
    const line = cells.get(row) ?? new Map<string, Edge[]>()
    const links = line.get(col) ?? []
    links.push(edge); line.set(col, links); cells.set(row, line); linkedCols.add(col); count++
  }
  const missing = [
    ...rows.value.filter(node => !cells.has(String(node.id))).map(node => ({ node, side: '行', other: dimensions.value[1] })),
    ...cols.value.filter(node => !linkedCols.has(String(node.id))).map(node => ({ node, side: '列', other: dimensions.value[0] })),
  ]
  return { cells, count, missing }
})
const issues = computed(() => mode.value === 'isolated' ? isolated.value.map(node => ({ node, side: '全图', other: '' })) : matrix.value.missing)
const total = computed(() => mode.value === 'matrix' ? rows.value.length : issues.value.length)
const slicePage = <T,>(items: T[], page: number) => items.slice(page * pageSize, (page + 1) * pageSize)
function links(row: Asset, col: Asset) { return matrix.value.cells.get(String(row.id))?.get(String(col.id)) ?? [] }
function describe(row: Asset, edge: Edge) {
  return `${String(edge.sourceId) === String(row.id) ? '→' : '←'} ${label(edge.type)}`
}
function swap() {
  reversed.value = !reversed.value
  const query = rowQuery.value
  rowQuery.value = colQuery.value; colQuery.value = query
  direction.value = direction.value === 'both' ? 'both' : direction.value === 'in' ? 'out' : 'in'
}
function reset() {
  reversed.value = false; direction.value = 'both'; relation.value = ''; rowQuery.value = ''; colQuery.value = ''; isolatedQuery.value = ''
}
watch([rows, cols, mode, direction, relation, isolatedQuery, () => props.edges], () => {
  rowPage.value = 0; colPage.value = 0; detail.value = undefined
})
watch(types, values => { if (!values.includes(relation.value)) relation.value = '' })
const exportable = computed(() => mode.value === 'matrix' ? rows.value.length && cols.value.length : issues.value.length)
const tooLarge = computed(() => mode.value === 'matrix' && (rows.value.length * cols.value.length > 500000 || cols.value.length > 16382))
function csv(value: string) {
  const clean = String(value).replace(/[\u0000-\u001f\u007f]/g, ' ')
  const safe = /^[\s\u200b-\u200f]*[=+@\-＝＋＠－]/u.test(clean) ? `'${clean}` : clean
  return `"${safe.replaceAll('"', '""')}"`
}
function download() {
  if (!exportable.value || tooLarge.value) return
  const lines: string[] = []
  const add = (values: string[]) => lines.push(values.map(csv).join(','))
  if (mode.value === 'matrix') {
    add([`${label(dimensions.value[0])}编码`, '名称', ...cols.value.map(node => `${node.code} · ${node.name}`)])
    for (const row of rows.value) add([row.code, row.name, ...cols.value.map(col => links(row, col).map(edge => describe(row, edge)).join(' | '))])
  } else {
    add(['范围', '编码', '名称', '架构域', '类型', '分析结果'])
    for (const { node, side, other } of issues.value) add([side, node.code, node.name, label(node.domain), label(node.type), other ? `筛选范围内无${label(other)}关联` : '全图孤立'])
  }
  const url = URL.createObjectURL(new Blob(['\ufeff', lines.join('\r\n')], { type: 'text/csv;charset=utf-8' }))
  const a = document.createElement('a')
  a.href = url; a.download = `架构关系-${mode.value}.csv`
  try { a.click() } finally { setTimeout(() => URL.revokeObjectURL(url), 1000) }
}
</script>

<template>
  <div class="panel-heading">
    <div><h2>双向关系矩阵</h2><p>当前基线 · 只统计直接关系，箭头表示实际方向。点击资产查看详情。</p></div>
    <button class="button primary" :disabled="!exportable || tooLarge" @click="download"><Download :size="16" />导出筛选结果 CSV</button>
  </div>
  <div class="tabs">
    <button :aria-pressed="mode === 'matrix'" @click="mode = 'matrix'">关系矩阵 · {{ matrix.count }} 条关系</button>
    <button :aria-pressed="mode === 'missing'" @click="mode = 'missing'">关联缺失 · {{ matrix.missing.length }}</button>
    <button :aria-pressed="mode === 'isolated'" @click="mode = 'isolated'">全图孤立 · {{ isolated.length }}</button>
  </div>
  <div class="filters-row">
    <template v-if="mode !== 'isolated'">
      <select v-model="preset" aria-label="分析维度" @change="reset"><option v-for="(pair, i) in presets" :key="i" :value="i">{{ pair.map(label).join(' × ') }}</option></select>
      <button class="button" @click="swap"><ArrowLeftRight :size="15" />交换行列</button>
      <input v-model="rowQuery" type="search" :aria-label="`行筛选 ${label(dimensions[0])}`" :placeholder="`行 · ${label(dimensions[0])}名称或编码`">
      <input v-model="colQuery" type="search" :aria-label="`列筛选 ${label(dimensions[1])}`" :placeholder="`列 · ${label(dimensions[1])}名称或编码`">
      <select v-model="relation" aria-label="关系类型"><option value="">全部关系类型</option><option v-for="type in types" :key="type" :value="type">{{ label(type) }}</option></select>
      <select v-model="direction" aria-label="关系方向"><option value="both">双向</option><option value="out">行 → 列</option><option value="in">行 ← 列</option></select>
    </template>
    <input v-else v-model="isolatedQuery" type="search" aria-label="搜索孤立资产" placeholder="名称、编码、类型或架构域">
    <button class="link" @click="reset">重置筛选</button>
  </div>
  <p v-if="tooLarge" class="padded inline-error">矩阵较大，请缩小筛选范围后导出。</p>
  <template v-if="mode === 'matrix'">
    <div v-if="detail" class="filters-row detail" role="status">
      <RouterLink class="link" :to="destination(detail.row.id)">{{ detail.row.name }}</RouterLink>
      <span v-for="edge in links(detail.row, detail.col)" :key="edge.id">{{ describe(detail.row, edge) }}</span>
      <span v-if="!links(detail.row, detail.col).length">筛选范围内无直接关系</span>
      <RouterLink class="link" :to="destination(detail.col.id)">{{ detail.col.name }}</RouterLink>
      <button class="link" @click="detail = undefined">关闭</button>
    </div>
    <div v-if="rows.length && cols.length" class="table-scroll grid-scroll">
      <table><thead><tr><th>{{ label(dimensions[0]) }} / {{ label(dimensions[1]) }}</th>
        <th v-for="col in slicePage(cols, colPage)" :key="col.id"><RouterLink class="link" :to="destination(col.id)">{{ col.name }}</RouterLink><small>{{ col.code }}</small></th>
      </tr></thead><tbody>
        <tr v-for="row in slicePage(rows, rowPage)" :key="row.id">
          <th scope="row"><RouterLink class="link" :to="destination(row.id)">{{ row.name }}</RouterLink><small>{{ row.code }}</small></th>
          <td v-for="col in slicePage(cols, colPage)" :key="col.id">
            <button class="cell" :class="{ linked: links(row,col).length }" :aria-label="`${row.name} 与 ${col.name} 的关系`" @click="detail = {row, col}">
              {{ links(row,col).map(edge => describe(row,edge)).join(' · ') || '—' }}
            </button>
          </td>
        </tr>
      </tbody></table>
    </div>
    <p v-else class="empty-mini">行或列没有匹配资产，可查看关联缺失清单。</p>
  </template>
  <template v-else>
    <p class="padded muted">{{ mode === 'isolated' ? '在全图中没有任何可见入边或出边的资产，独立于矩阵筛选。' : '当前行列、类型和方向筛选下，未与对侧资产建立直接关系。' }}</p>
    <div class="table-scroll"><table><thead><tr><th>资产</th><th>架构域</th><th>类型</th><th>分析结果</th></tr></thead><tbody>
      <tr v-for="item in slicePage(issues, rowPage)" :key="item.node.id">
        <td><RouterLink class="link" :to="destination(item.node.id)">{{ item.node.name }}</RouterLink><small>{{ item.node.code }}</small></td>
        <td>{{ label(item.node.domain) }}</td><td>{{ label(item.node.type) }}</td><td>{{ item.other ? `${item.side} · 缺少${label(item.other)}关联` : '全图孤立' }}</td>
      </tr>
      <tr v-if="!issues.length"><td colspan="4">当前范围未发现此类资产。</td></tr>
    </tbody></table></div>
  </template>
  <div class="filters-row muted">
    共 {{ total }} 行 <template v-if="total > pageSize"><button class="link" :disabled="!rowPage" @click="rowPage--">上一页</button>{{ rowPage + 1 }} / {{ Math.ceil(total/pageSize) }}<button class="link" :disabled="(rowPage+1)*pageSize >= total" @click="rowPage++">下一页</button></template>
    <template v-if="mode === 'matrix'">共 {{ cols.length }} 列 <template v-if="cols.length > pageSize"><button class="link" :disabled="!colPage" @click="colPage--">上一组列</button>{{ colPage + 1 }} / {{ Math.ceil(cols.length/pageSize) }}<button class="link" :disabled="(colPage+1)*pageSize >= cols.length" @click="colPage++">下一组列</button></template></template>
  </div>
</template>

<style scoped>
.filters-row { display:flex; align-items:center; flex-wrap:wrap; gap:10px; padding:14px 16px; }
.filters-row :is(select,input) { width:auto; max-width:100%; }
.grid-scroll { max-height: 56vh; overflow:auto; }
.grid-scroll :is(th,td) { min-width:138px; max-width:220px; white-space:normal; overflow-wrap:anywhere; }
.grid-scroll th { position:sticky; left:0; background:#fff; z-index:1; }
.grid-scroll thead th { top:0; left:auto; background:#fafafa; z-index:2; }
.grid-scroll thead th:first-child { left:0; z-index:3; }
.cell { border:0; width:100%; background:transparent; color:var(--muted); padding:8px; border-radius:6px; cursor:pointer; }
.linked,.cell:hover,.detail { background:var(--el-color-primary-light-9, #fff5eb); color:var(--action); }
</style>
