<script setup lang="ts">
import Pagination from '../Pagination.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { api, loadGraph, type Asset, type Domain, type GraphData } from '../api'
import { label, useResource } from '../ui'
import ResourceState from '../ResourceState.vue'
import Topology from '../Topology.vue'
import LineageExplorer from '../LineageExplorer.vue'

const props = defineProps<{ domain: Domain; tab: number; types: string[]; mode: 'graph' | 'review' | 'lineage' }>()
const route = useRoute()
const { data, busy, error, load } = useResource<GraphData>({ nodes: [], edges: [] })
const request = new AbortController()
onBeforeUnmount(() => request.abort())
function read(refresh: boolean) {
  const signal = request.signal
  return load(async () => {
    if (props.mode === 'review' && ![410, 457, 462].includes(props.tab)) {
      const nodes = await api<Asset[]>(`/modeling/assets?domain=${props.domain}`, { signal })
      return { nodes, edges: [] }
    }
    return loadGraph('', { signal, refresh })
  })
}
const reload = () => read(true)
void read(false)
const assets = computed(() => new Map(data.value.nodes.map(a => [String(a.id), a])))
const focus = ref(String(route.query.asset || ''))
const direction = ref('both'), depth = ref([437, 447, 582].includes(props.tab) ? 2 : 1)
const keyword = ref(''), filter = ref(''), target = ref<number | ''>('')
const roots = computed(() => data.value.nodes.filter(a => {
  if ([410, 457].includes(props.tab)) return a.domain === 'BUSINESS' && a.type === 'CAPABILITY'
  if (props.tab === 447 && ['CAPABILITY', 'HIGH_REQUIREMENT'].includes(a.type)) return true
  if (a.domain !== props.domain) return false
  if (props.tab === 462) return a.type === 'SYSTEM'
  if ([592, 597, 612].includes(props.tab)) return a.type === 'INTERFACE'
  return props.types.includes(a.type)
}))
const selected = computed(() => assets.value.get(focus.value))
const graph = computed(() => {
  const ids = new Set(selected.value ? [focus.value] : roots.value.map(a => String(a.id)))
  const edges = new Set<GraphData['edges'][number]>()
  for (let level = 0; level < depth.value; level++) {
    const next = new Set<string>()
    for (const edge of data.value.edges) {
      const from = String(edge.sourceId), to = String(edge.targetId)
      if ((direction.value !== 'in' && ids.has(from)) || (direction.value !== 'out' && ids.has(to))) {
        edges.add(edge)
        next.add(from); next.add(to)
      }
    }
    for (const id of next) ids.add(id)
  }
  return { nodes: data.value.nodes.filter(a => ids.has(String(a.id))), edges: Array.from(edges) }
})
const columns: Record<number, string[]> = {
  410: ['领域', '层级', '上级编码', '承载应用'], 457: ['领域', '层级', '上级编码', '共同承载系统'],
  462: ['责任人', '直接关系数', '信创状态'], 486: ['所属系统', 'Schema', '物理表名'],
  501: ['所属系统', '类型', '责任人'], 535: ['厂商', '产品版本', '维保到期'],
  560: ['类型', '责任人', '维保到期'], 565: ['机房／机柜', '机柜编号', '容量（U）'],
  592: ['协议', '调用方式', '地址'], 597: ['提供方', '调用方', '超时（毫秒）'], 612: ['协议', '地址', '超时（毫秒）'],
}
function field(asset: Asset, key: string) { return String(asset.attributes?.[key] ?? '').trim() }
function signature(asset: Asset) {
  const keys = props.tab === 486 ? ['tableName'] : ['protocol', 'method', 'endpoint']
  const values = keys.map(k => field(asset, k))
  return values.every(Boolean) ? JSON.stringify(values) : ''
}
const rows = computed(() => {
  const supports = new Map<string, Set<Asset>>(), counts = new Map<string, number>()
  if ([410, 457, 462].includes(props.tab)) {
    for (const e of data.value.edges) {
      const source = String(e.sourceId), dest = String(e.targetId), app = assets.value.get(source)
      for (const id of new Set([source, dest])) counts.set(id, (counts.get(id) || 0) + 1)
      if (e.type !== 'SUPPORTS' || app?.domain !== 'APPLICATION' || !(props.tab === 457 ? ['SYSTEM'] : ['SYSTEM', 'SERVICE']).includes(app.type)) continue
      if (!supports.has(dest)) supports.set(dest, new Set())
      supports.get(dest)!.add(app)
    }
  }
  if ([486, 592].includes(props.tab)) {
    for (const a of roots.value) {
      const key = signature(a)
      if (key) counts.set(key, (counts.get(key) || 0) + 1)
    }
  }
  const now = new Date()
  const today = new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 10)
  return roots.value.map(asset => {
    const id = String(asset.id), get = (k: string) => field(asset, k)
    const row = (status: string, ...cells: string[]) => ({ asset, status, cells })
    switch (props.tab) {
      case 410: case 457: {
        const apps = Array.from(supports.get(id) || [])
        return row(apps.length > 1 ? '多项承载' : apps.length ? '单项承载' : '未登记承载', get('domainName'), get('level'), get('parentCode'), apps.map(a => `${a.name} (${a.code})`).join('、'))
      }
      case 462: return row(get('owner') && counts.has(id) && get('adaptation') ? '三项已登记' : '有缺项', get('owner'), String(counts.get(id) || 0), get('adaptation'))
      case 486: case 592: {
        const key = signature(asset)
        const status = !key ? '信息不足' : (counts.get(key) || 0) > 1 ? '重复候选' : '未发现重复'
        return props.tab === 486 ? row(status, get('system'), get('schema'), get('tableName')) : row(status, get('protocol'), get('method'), get('endpoint'))
      }
      case 501: return row(get('classification') || '未标密级', get('system'), label(asset.type), get('owner'))
      case 535: {
        const end = get('supportEnd')
        return row(!/^\d{4}-\d{2}-\d{2}$/.test(end) || !Number.isFinite(Date.parse(end)) ? '日期待核实' : end < today ? '已过期' : end === today ? '今日到期' : '未到期', get('vendor'), get('productVersion'), end)
      }
      case 560: return row(label(asset.status), label(asset.type), get('owner'), get('supportEnd'))
      case 565: return row(get('capacityU') ? '已登记容量' : '未登记容量', get('location'), get('rackCode'), get('capacityU'))
      case 597: return row(Number(get('timeout')) > 0 ? '已配置超时' : '超时待核实', get('provider'), get('consumer'), get('timeout'))
      default: {
        const timeout = Number(get('timeout'))
        return row(!(timeout > 0) ? '超时待核实' : !target.value || target.value <= 0 ? '待输入目标' : timeout < target.value ? '超时短于目标' : '超时不短于目标', get('protocol'), get('endpoint'), get('timeout'))
      }
    }
  }).filter(r => props.tab !== 457 || r.status === '多项承载')
})
const statuses = computed(() => Array.from(new Set(rows.value.map(r => r.status))))
const results = computed(() => rows.value.filter(r => (!filter.value || r.status === filter.value) && [r.asset.code, r.asset.name, ...r.cells].join(' ').toLowerCase().includes(keyword.value.trim().toLowerCase())))
const page = ref(1), pageSize = ref(50)
const paged = computed(() => results.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch(results, () => { page.value = 1 })
</script>

<template>
  <section class="panel">
    <div class="panel-heading"><h2>当前基线 · {{ mode === 'graph' ? '关联拓扑' : mode === 'lineage' ? '数据链路' : '资产核查' }}</h2><button class="button" :disabled="busy" @click="reload">刷新</button></div>
    <ResourceState :busy="busy" :error="error" :empty="mode !== 'lineage' && !roots.length" message="当前基线暂无对应资产" @retry="reload">
      <LineageExplorer v-if="mode === 'lineage'" :nodes="data.nodes" :edges="data.edges" />
      <template v-else-if="mode === 'graph'">
        <div class="filter">
          <select v-model="focus" aria-label="中心资产"><option value="">全部起点</option><option v-if="selected && !roots.includes(selected)" :value="focus">{{ selected.name }}</option><option v-for="a in roots" :key="a.id" :value="String(a.id)">{{ a.name }} · {{ a.code }}</option></select>
          <select v-model="direction" aria-label="关联方向"><option value="both">双向</option><option value="in">入向</option><option value="out">出向</option></select>
          <select v-model="depth" aria-label="关联层数"><option v-for="n in 5" :key="n" :value="n">{{ n }} 层</option></select>
          <span class="muted">{{ graph.nodes.length }} 项资产 · {{ graph.edges.length }} 条关系</span>
          <RouterLink v-if="selected" class="button" :to="{ path: '/modeling', query: { asset: focus } }">查看中心资产</RouterLink>
        </div>
        <Topology :nodes="graph.nodes" :edges="graph.edges" :selected="focus" @select="a => focus = String(a.id)" />
        <div class="table-scroll"><table><thead><tr><th>来源</th><th>关系</th><th>目标</th></tr></thead><tbody><tr v-for="e in graph.edges" :key="e.id"><td>{{ assets.get(String(e.sourceId))?.name }}</td><td>{{ label(e.type) }}</td><td>{{ assets.get(String(e.targetId))?.name }}</td></tr></tbody></table></div>
      </template>
      <template v-else>
        <div class="filter">
          <label v-if="tab === 612">目标响应时间（毫秒） <input v-model.number="target" type="number" min="1" @input="filter = ''"></label>
          <input v-model="keyword" type="search" aria-label="检索核查结果" placeholder="名称、编码或属性">
          <select v-model="filter" aria-label="核查状态"><option value="">全部状态</option><option v-for="s in statuses" :key="s">{{ s }}</option></select>
          <span class="muted">{{ results.length }} / {{ rows.length }} 项</span>
        </div>
        <div v-if="results.length" class="table-scroll"><table><thead><tr><th>资产 / 编码</th><th v-for="c in columns[tab]" :key="c">{{ c }}</th><th>核查结果</th></tr></thead>
          <tbody><tr v-for="r in paged" :key="r.asset.id"><td><RouterLink class="link" :to="{ path: '/modeling', query: { asset: r.asset.id } }">{{ r.asset.name }}</RouterLink><small>{{ r.asset.code }}</small></td><td v-for="(cell, i) in r.cells" :key="i">{{ cell || '—' }}</td><td>{{ r.status }}</td></tr></tbody>
        </table></div>
        <p v-else class="empty-mini">当前条件下没有匹配记录。</p>
        <Pagination v-if="results.length" v-model:page="page" v-model:page-size="pageSize" :total="results.length" />
      </template>
    </ResourceState>
  </section>
</template>

<style scoped>
.table-scroll { max-height: 420px; overflow: auto; }
.filter { flex-wrap: wrap; }
.filter select { max-width: 100%; }
</style>
