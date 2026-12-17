<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Download, RefreshCw, Search } from 'lucide-vue-next'
import { api, download, sameId, user, type Asset, type Domain, type GraphData } from '../api'
import { domainLabels, label, matches, time, useResource } from '../ui'
import ResourceState from '../ResourceState.vue'
import Topology from '../Topology.vue'
import Pagination from '../Pagination.vue'
import ModelingCsv from './ModelingCsv.vue'
import AssetFreshness from './AssetFreshness.vue'

const props = defineProps<{ tab: string }>()
const route = useRoute(), router = useRouter()
const graph = useResource<GraphData>({ nodes: [], edges: [] })
const overview = useResource<{ counts?: { changesByStatus?: Record<string, number> } }>({})
const loadOverview = () => overview.load(() => api('/workbench/overview'))
function load() {
  if (props.tab === '745') void loadOverview()
  return graph.load(() => api('/modeling/graph'))
}
const topology = ['738', '777', '792'].includes(props.tab)
const checks = ['772', '808'].includes(props.tab)
const scope: Record<string, Domain[]> = {
  767: ['APPLICATION'], 772: ['APPLICATION'], 777: ['APPLICATION', 'INTEGRATION'],
  782: ['TECHNOLOGY'], 792: ['TECHNOLOGY', 'APPLICATION'],
}
const domains = scope[props.tab] || Object.keys(domainLabels) as Domain[]
const domain = ref(domains.find(key => key === route.query.domain) || '')
const search = ref(''), type = ref(''), level = ref(''), category = ref(''), since = ref(''), edgeType = ref('')
const page = ref(1), pageSize = ref(20), hit = ref(''), adjacent = ref(false)
const canEdit = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const assets = computed(() => graph.data.value.nodes.filter(node => domains.includes(node.domain) && (props.tab !== '772' || ['SYSTEM', 'SERVICE', 'COMPONENT'].includes(node.type))))
const types = computed(() => [...new Set(assets.value.map(a => a.type))])
const categories = computed(() => [...new Set(assets.value.map(a => String(a.attributes?.category || '')).filter(Boolean))])
const levels = computed(() => [...new Set(assets.value.map(a => String(a.attributes?.level || '')).filter(Boolean))].sort())
const filtered = computed(() => assets.value.filter(a =>
  (!domain.value || a.domain === domain.value) && (!type.value || a.type === type.value) &&
  (!level.value || String(a.attributes?.level) === level.value) && (!category.value || a.attributes?.category === category.value) &&
  (!since.value || new Date(String(a.updatedAt)).getTime() >= new Date(`${since.value}T00:00:00`).getTime()) &&
  matches([a.name, a.code, a.type, label(a.type), a.attributes?.tags, a.attributes?.owner, a.attributes?.vendor, a.attributes?.location], search.value)))
const selected = computed(() => filtered.value.find(a => sameId(a.id, route.query.asset)))
const links = computed(() => {
  const ids = new Set(filtered.value.map(a => String(a.id)))
  return graph.data.value.edges.filter(e => ids.has(String(e.sourceId)) && ids.has(String(e.targetId)))
})
const relations = computed(() => [...new Set(links.value.map(e => e.type))])
const edges = computed(() => links.value.filter(e => !edgeType.value || e.type === edgeType.value))
const related = computed(() => {
  const id = selected.value?.id
  const index = new Map(filtered.value.map(a => [String(a.id), a]))
  return edges.value.filter(e => sameId(e.sourceId, id) || sameId(e.targetId, id)).map(e => {
    const outgoing = sameId(e.sourceId, id)
    return { edge: e, outgoing, asset: index.get(String(outgoing ? e.targetId : e.sourceId))! }
  })
})
const largeGraph = computed(() => filtered.value.length > 300 || edges.value.length > 800)
const nodes = computed(() => {
  if (!selected.value || (!adjacent.value && !largeGraph.value)) return filtered.value
  const ids = new Set(related.value.map(r => r.asset.id))
  ids.add(selected.value.id)
  return filtered.value.filter(a => ids.has(a.id))
})
const visibleEdges = computed(() => (adjacent.value || largeGraph.value) && selected.value ? related.value.map(r => r.edge) : edges.value)
const counts = computed(() => domains.map(key => ({ key, count: filtered.value.filter(a => a.domain === key).length })))
const warnings = computed(() => {
  const names = new Map<string, number>(), connected = new Set<string>(), supports = new Set<string>(), mapped = new Set<string>()
  for (const a of assets.value) names.set(a.name, (names.get(a.name) || 0) + 1)
  for (const e of graph.data.value.edges) {
    connected.add(String(e.sourceId)).add(String(e.targetId))
    if (e.type === 'SUPPORTS') supports.add(String(e.sourceId))
    if (['PART_OF', 'MAPS_TO'].includes(e.type)) mapped.add(String(e.sourceId))
  }
  const result = new Map<Asset, string[]>()
  for (const a of filtered.value) {
    const tips = [], id = String(a.id)
    if (!connected.has(id)) tips.push('孤立资产，请补充关联')
    if ((names.get(a.name) || 0) > 1) tips.push('存在同名资产，请核对职责范围')
    if (a.domain === 'APPLICATION' && ['SYSTEM', 'SERVICE'].includes(a.type) && !supports.has(id)) tips.push('缺少 SUPPORTS，请核对承载能力')
    if (props.tab === '808') {
      if (!a.attributes?.owner) tips.push('请补充责任人')
      if (a.domain === 'DATA' && a.type === 'TABLE' && !mapped.has(id)) tips.push('请核对表与模型的 PART_OF 或 MAPS_TO 关系')
    }
    if (tips.length) result.set(a, tips)
  }
  return result
})
const rows = computed(() => checks ? [...warnings.value.keys()] : filtered.value)
const paged = computed(() => rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch(rows, () => { page.value = 1 })
watch(selected, asset => { if (!asset) adjacent.value = false })
watch([graph.busy, selected], ([busy, asset]) => {
  if (!busy && topology && asset) requestAnimationFrame(() => requestAnimationFrame(() => { hit.value = `${asset.id}-${Date.now()}` }))
}, { flush: 'post' })
function locate(asset: Asset) { void router.push({ path: '/modeling', query: { tab: '738', asset: String(asset.id) } }) }
function select(asset: Asset) { void router.replace({ query: { ...route.query, asset: String(asset.id) } }) }
function change(asset: Asset) { return { path: '/modeling', query: { new: '1', asset: String(asset.id), domain: asset.domain } } }
function exportJson() {
  const data = checks ? rows.value.map(a => ({ code: a.code, name: a.name, suggestions: warnings.value.get(a) })) : { nodes: nodes.value, edges: visibleEdges.value }
  download(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }), checks ? 'eam-modeling-health.json' : 'eam-topology.json')
}
void load()
</script>

<template>
  <section class="panel">
    <div v-if="tab === '803'" class="panel-heading">
      <div class="button-row"><RouterLink class="button" to="/imports">咨询成果导入</RouterLink><RouterLink class="button" to="/er?tab=batches">ER 导入批次</RouterLink></div>
      <RouterLink class="link" to="/modeling?tab=813">查看生成的草稿</RouterLink>
    </div>
    <ResourceState :busy="graph.busy.value" :error="graph.error.value" @retry="load">
      <div v-if="tab === '803'" class="panel-heading"><h2>资产 CSV</h2><div class="button-row"><ModelingCsv :graph="graph.data.value" :disabled="graph.busy.value" /></div></div>
      <template v-else-if="tab === 'freshness'">
        <AssetFreshness v-if="assets.length" :assets="assets" @locate="locate" @refresh="load" />
        <ResourceState v-else empty message="暂无已发布资产" />
      </template>
      <template v-else>
        <div class="filter">
          <div class="search"><Search :size="16" /><input v-model="search" aria-label="检索资产" placeholder="名称、编码、标签、责任人"></div>
          <select v-if="domains.length > 1" v-model="domain" aria-label="架构域"><option value="">全部架构域</option><option v-for="key in domains" :key="key" :value="key">{{ domainLabels[key] }}</option></select>
          <select v-model="type" aria-label="资产类型"><option value="">全部类型</option><option v-for="key in types" :key="key" :value="key">{{ label(key) }}</option></select>
          <select v-if="levels.length" v-model="level" aria-label="层级"><option value="">全部层级</option><option v-for="key in levels" :key="key">{{ key }}</option></select>
          <select v-if="tab === '767'" v-model="category" aria-label="系统分类"><option value="">全部分类</option><option v-for="key in categories" :key="key">{{ key }}</option></select>
          <label v-if="tab === '745' || tab === '755'">更新起日 <input v-model="since" type="date"></label>
          <select v-if="topology" v-model="edgeType" aria-label="关系类型"><option value="">全部关系</option><option v-for="key in relations" :key="key" :value="key">{{ label(key) }}</option></select>
          <label v-if="topology && selected && !largeGraph"><input v-model="adjacent" type="checkbox"> 仅相邻节点</label>
          <button class="button icon-button" aria-label="刷新资产" @click="load"><RefreshCw :size="16" /></button>
          <button v-if="topology || checks" class="button" :disabled="!rows.length" @click="exportJson"><Download :size="16" />导出 JSON</button>
          <RouterLink v-if="checks" class="link" to="/governance?tab=compliance-runs">合规检查</RouterLink>
          <RouterLink v-if="tab === '782' && canEdit" class="button" to="/modeling?new=1&domain=TECHNOLOGY&type=COMPONENT">新建组件</RouterLink>
          <RouterLink v-if="tab === '767'" class="link" to="/it?domain=APPLICATION&tab=422">应用拓扑</RouterLink>
          <RouterLink v-if="tab === '792'" class="link" to="/it?domain=TECHNOLOGY&tab=530">组件与部署</RouterLink>
          <RouterLink v-if="tab === '777'" class="link" to="/it?domain=INTEGRATION&tab=577">接口管理</RouterLink>
          <RouterLink v-if="tab === '782'" class="link" to="/it?domain=TECHNOLOGY&tab=523">组件详情</RouterLink>
        </div>
        <ResourceState :empty="!filtered.length" :message="assets.length ? '没有符合条件的资产' : '暂无已发布资产'">
          <template v-if="tab === '745'">
            <div class="panel-heading"><h2>{{ filtered.length }} 项资产 · {{ links.length }} 条域内及跨域关系</h2><RouterLink class="link" to="/reports">统计报表</RouterLink></div>
            <div class="domain-counts"><div v-for="item in counts" :key="item.key"><span>{{ domainLabels[item.key] }}</span><progress :value="item.count" :max="filtered.length" :aria-label="domainLabels[item.key]" /><strong>{{ item.count }}</strong></div></div>
          </template>
          <template v-else-if="topology">
            <div class="panel-heading"><h2>{{ nodes.length }} 项资产 · {{ visibleEdges.length }} 条关系</h2><span v-if="largeGraph && selected">当前仅显示所选资产及相邻节点</span><span v-else-if="!largeGraph && !selected">选择节点查看详情</span></div>
            <p v-if="largeGraph && !selected" class="padded muted">当前范围较大，请筛选或从下方选择资产查看相邻关系。</p>
            <Topology v-else :nodes="nodes" :edges="visibleEdges" :selected="selected?.id" :hit="hit" @select="select" />
            <template v-if="largeGraph && !selected">
              <div class="table-scroll"><table><thead><tr><th>资产</th><th>架构域</th><th>类型</th></tr></thead>
                <tbody><tr v-for="a in paged" :key="a.id"><td><button class="link" @click="select(a)">{{ a.name }}</button><small>{{ a.code }}</small></td><td>{{ domainLabels[a.domain] }}</td><td>{{ label(a.type) }}</td></tr></tbody>
              </table></div>
              <Pagination v-model:page="page" v-model:page-size="pageSize" :total="rows.length" />
            </template>
            <template v-if="selected">
              <button v-if="largeGraph" class="button" @click="router.replace({ query: { ...route.query, asset: undefined } })">返回资产列表</button>
              <div class="panel-heading"><div><h2>{{ selected.name }}</h2><p>{{ selected.code }} · {{ label(selected.type) }} · {{ selected.attributes?.level || '未标层级' }} · {{ selected.attributes?.protocol || selected.attributes?.location || '—' }}</p></div><RouterLink v-if="canEdit" :to="change(selected)" class="button">发起变更</RouterLink></div>
              <div class="filter"><span v-if="!related.length">当前筛选下无关联资产</span><button v-for="item in related" :key="item.edge.id" class="button" @click="select(item.asset)">{{ item.outgoing ? '出向' : '入向' }} · {{ label(item.edge.type) }} · {{ item.asset.name }}</button></div>
            </template>
          </template>
          <ResourceState v-else :empty="!rows.length" message="当前筛选下未发现上述问题">
            <div class="table-scroll"><table><thead><tr><th>资产 / 编码</th><th>架构域 / 类型</th><th v-if="checks">核对建议</th><th v-else-if="tab === '782'">厂商 / 版本</th><th v-else>层级 / 分类</th><th>最近更新</th><th>操作</th></tr></thead>
              <tbody><tr v-for="a in paged" :key="a.id" @dblclick="locate(a)"><td>{{ a.name }}<small>{{ a.code }}</small></td><td>{{ domainLabels[a.domain] }} · {{ label(a.type) }}</td>
                <td v-if="checks">{{ warnings.get(a)?.join('；') }}</td><td v-else-if="tab === '782'">{{ a.attributes?.vendor || '—' }} / {{ a.attributes?.productVersion || '—' }}</td><td v-else>{{ a.attributes?.level || '—' }} / {{ a.attributes?.category || '—' }}</td>
                <td>{{ time(a.updatedAt) }}</td><td><div class="button-row"><button class="link" @click="locate(a)">全景定位</button><RouterLink v-if="canEdit" class="link" :to="change(a)">发起变更</RouterLink></div></td>
              </tr></tbody></table></div>
            <Pagination v-model:page="page" v-model:page-size="pageSize" :total="rows.length" />
          </ResourceState>
        </ResourceState>
      </template>
    </ResourceState>
    <template v-if="tab === '745'">
      <div class="panel-heading"><div><h2>变更工单</h2><p>当前机构全量统计，不随资产筛选变化。</p></div><RouterLink class="link" to="/governance?tab=changes">查看工单</RouterLink></div>
      <ResourceState :busy="overview.busy.value" :error="overview.error.value" :empty="!Object.keys(overview.data.value.counts?.changesByStatus || {}).length" message="暂无变更统计" @retry="loadOverview">
        <div class="filter"><span v-for="(count, status) in overview.data.value.counts?.changesByStatus" :key="status">{{ label(String(status)) }} · {{ count }}</span></div>
      </ResourceState>
    </template>
  </section>
</template>

<style scoped>
.domain-counts { display: grid; gap: 16px; padding: 16px; }
.domain-counts div { display: grid; grid-template-columns: 6em 1fr 4em; gap: 12px; align-items: center; }
.domain-counts progress { width: 100%; accent-color: var(--action); }
.domain-counts strong { text-align: right; }
</style>
