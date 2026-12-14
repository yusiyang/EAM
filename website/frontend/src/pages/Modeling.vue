<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { AlertTriangle, ArrowRight, Download, FilePenLine, Network, Plus, RefreshCw, Search } from 'lucide-vue-next'
import { api, download, getList, sameId, type Asset, type Domain, type GraphData, type Draft } from '../api'
import ModelingCsv from './ModelingCsv.vue'
import AssetFreshness from './AssetFreshness.vue'
import { domainLabels, label, matches, time, useResource } from '../ui'
import DraftEditor from '../DraftEditor.vue'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'
import Topology from '../Topology.vue'

const route = useRoute(), router = useRouter()
const tabs = [{ id: 'graph', label: '全域拓扑' }, { id: 'drafts', label: '我的草稿' }, { id: 'freshness', label: '资产保鲜' }, { id: 'metamodels', label: '元模型' }]
const graph = useResource<GraphData>({ nodes: [], edges: [] })
const drafts = useResource<Draft[]>([])
const search = ref(''), draftSearch = ref(''), viewDomain = ref(''), edgeType = ref(''), neighborOnly = ref(false), hit = ref('')
const editing = computed(() => route.query.new === '1' || typeof route.query.draft === 'string')
const active = computed(() => editing.value ? 'drafts' : typeof route.query.tab === 'string' ? route.query.tab : 'graph')
const selected = computed(() => graph.data.value.nodes.find(node => sameId(node.id, route.query.asset)))
const domainKeys = Object.keys(domainLabels) as Domain[]
const edgeTypes = computed(() => [...new Set(graph.data.value.edges.map(edge => edge.type))])
const matchingNodes = computed(() => graph.data.value.nodes.filter(node => (!viewDomain.value || node.domain === viewDomain.value) && matches([node.name, node.code, node.type, label(node.type), node.attributes?.level], search.value)))
const nodes = computed(() => {
  if (!neighborOnly.value || !selected.value) return matchingNodes.value
  const id = selected.value.id
  const nearby = graph.data.value.edges.filter(edge => sameId(edge.sourceId, id) || sameId(edge.targetId, id)).flatMap(edge => [String(edge.sourceId), String(edge.targetId)])
  return matchingNodes.value.filter(node => sameId(node.id, id) || nearby.includes(String(node.id)))
})
const edges = computed(() => {
  const ids = new Set(nodes.value.map(node => String(node.id)))
  return graph.data.value.edges.filter(edge => (!edgeType.value || edge.type === edgeType.value) && ids.has(String(edge.sourceId)) && ids.has(String(edge.targetId)))
})
const visibleDrafts = computed(() => drafts.data.value.filter(draft => matches([draft.name, draft.code, domainLabels[draft.domain], label(draft.status)], draftSearch.value)))
const related = computed(() => graph.data.value.edges.filter(edge => sameId(edge.sourceId, selected.value?.id) || sameId(edge.targetId, selected.value?.id)).map(edge => ({ ...edge, asset: graph.data.value.nodes.find(node => sameId(node.id, sameId(edge.sourceId, selected.value?.id) ? edge.targetId : edge.sourceId)) })))
function locate(asset: Asset) {
  search.value = viewDomain.value = edgeType.value = ''
  neighborOnly.value = false
  void router.push({ query: { asset: String(asset.id) } })
}
// Let the newly mounted canvas run its initial fit before centering the asset.
watch(graph.busy, busy => {
  if (!busy && active.value === 'graph' && selected.value) {
    requestAnimationFrame(() => requestAnimationFrame(() => { hit.value = `${selected.value?.id}-${Date.now()}` }))
  }
}, { flush: 'post' })
const healthIssues = computed(() => {
  const all = graph.data.value.nodes, links = graph.data.value.edges
  const connected = (asset: Asset) => links.some(edge => sameId(edge.sourceId, asset.id) || sameId(edge.targetId, asset.id))
  const outgoing = (asset: Asset, types: string[]) => links.some(edge => sameId(edge.sourceId, asset.id) && types.includes(edge.type))
  const names = new Map<string, Asset[]>()
  for (const asset of all) names.set(asset.name, [...(names.get(asset.name) ?? []), asset])
  const duplicates = [...names.values()].filter(group => group.length > 1).flat()
  const issues = [
    { key: 'orphan', label: '孤立资产', hint: '没有任何已发布关系', items: all.filter(asset => !connected(asset)) },
    { key: 'owner', label: '缺少责任人', hint: '未填写 owner 属性', items: all.filter(asset => !asset.attributes?.owner) },
    { key: 'duplicate', label: '重复名称', hint: '同名资产需要区分', items: duplicates },
    { key: 'capability', label: '应用未关联能力', hint: '系统/服务未通过 SUPPORTS 关联业务能力', items: all.filter(asset => asset.domain === 'APPLICATION' && ['SYSTEM', 'SERVICE'].includes(asset.type) && !outgoing(asset, ['SUPPORTS'])) },
    { key: 'table', label: '数据表未关联模型', hint: '物理表未通过 PART_OF / MAPS_TO 关联模型', items: all.filter(asset => asset.domain === 'DATA' && asset.type === 'TABLE' && !outgoing(asset, ['PART_OF', 'MAPS_TO'])) },
  ]
  return issues
})
const healthTotal = computed(() => healthIssues.value.reduce((sum, issue) => sum + issue.items.length, 0))
function exportHealth() {
  download(new Blob([JSON.stringify({ generatedAt: new Date().toISOString(), total: healthTotal.value, issues: healthIssues.value.map(issue => ({ key: issue.key, label: issue.label, count: issue.items.length, assets: issue.items.map(asset => ({ code: asset.code, name: asset.name, domain: asset.domain })) })) }, null, 2)], { type: 'application/json' }), 'eam-modeling-health.json')
}
const loadGraph = () => graph.load(() => api('/modeling/graph'))
const loadDrafts = () => drafts.load(() => getList('/modeling/drafts'))
watch(active, current => { if (current === 'graph' || current === 'freshness') void loadGraph(); else if (current === 'drafts' && !editing.value) void loadDrafts() }, { immediate: true })
watch(editing, value => { if (!value && active.value === 'drafts') void loadDrafts() })
watch(() => route.query.domain, value => { viewDomain.value = typeof value === 'string' ? value : '' }, { immediate: true })
function navigate(tab: string) { void router.push({ query: tab === 'graph' ? {} : { tab } }) }
function select(node: Asset, locate = false) { void router.replace({ query: { ...route.query, asset: String(node.id) } }); if (locate) hit.value = `${node.id}-${Date.now()}` }
function exportGraph() { download(new Blob([JSON.stringify({ nodes: nodes.value, edges: edges.value }, null, 2)], { type: 'application/json' }), 'eam-topology.json') }
</script>

<template>
  <DraftEditor v-if="editing" :key="String(route.query.draft || 'new')" />
  <template v-else>
    <header class="page-heading"><div><h1>智能建模</h1><p>查看全域资产关系、管理模型草稿和元模型。</p></div><RouterLink to="/modeling?new=1" class="button primary"><Plus :size="17" />新建草稿</RouterLink></header>
    <div class="tabs module-tabs" aria-label="建模功能"><button v-for="tab in tabs" :key="tab.id" :aria-pressed="active === tab.id" @click="navigate(tab.id)">{{ tab.label }}</button></div>
    <Operations v-if="active === 'metamodels'" collection="metamodels" />
    <section v-else-if="active === 'drafts'" class="panel"><div class="panel-heading"><div><h2>我的草稿</h2><p>继续编辑或查看已提交的修订。</p></div><button class="button icon-button" aria-label="刷新草稿" :disabled="drafts.busy.value" @click="loadDrafts"><RefreshCw :size="16" /></button></div><div class="filter"><div class="search"><Search :size="16" /><input v-model="draftSearch" aria-label="搜索草稿" placeholder="搜索草稿名称、编码或状态"></div></div>
      <ResourceState :busy="drafts.busy.value" :error="drafts.error.value" :empty="!visibleDrafts.length" :message="draftSearch ? '没有符合筛选条件的草稿' : '暂无草稿'" @retry="loadDrafts"><template #empty><RouterLink class="button" to="/modeling?new=1"><Plus :size="16" />新建草稿</RouterLink></template><div class="table-scroll"><table><thead><tr><th>草稿 / 编码</th><th>架构域</th><th>状态</th><th>修订</th><th>最近保存</th><th>操作</th></tr></thead><tbody><tr v-for="draft in visibleDrafts" :key="draft.id"><td><RouterLink :to="{ query: { tab: 'drafts', draft: draft.id } }" class="link row-name">{{ draft.name }}</RouterLink><small>{{ draft.code }}</small></td><td>{{ domainLabels[draft.domain] }}</td><td><Status :value="draft.status" /></td><td>{{ draft.revision }}</td><td>{{ time(draft.updatedAt) }}</td><td><RouterLink class="link" :to="{ query: { tab: 'drafts', draft: draft.id } }">打开<ArrowRight :size="14" /></RouterLink></td></tr></tbody></table></div></ResourceState>
    </section>
    <section v-else-if="active === 'freshness'" class="panel">
      <ResourceState :busy="graph.busy.value" :error="graph.error.value" :empty="!graph.data.value.nodes.length" message="暂无已发布资产" @retry="loadGraph">
        <AssetFreshness :assets="graph.data.value.nodes" @locate="locate" @refresh="loadGraph" />
      </ResourceState>
    </section>
    <section v-else class="panel">
      <div class="panel-heading"><div><h2>全域拓扑</h2><p>当前生效版本 · {{ nodes.length }} 项资产 · {{ edges.length }} 条关系</p></div><div class="button-row"><ModelingCsv :graph="graph.data.value" :disabled="graph.busy.value || !!graph.error.value" /><button class="button" :disabled="!nodes.length || graph.busy.value" @click="exportGraph"><Download :size="16" />导出视图</button><button class="button icon-button" aria-label="刷新拓扑" :disabled="graph.busy.value" @click="loadGraph"><RefreshCw :size="16" /></button></div></div>
      <div class="filter"><div class="search"><Search :size="16"/><input v-model="search" placeholder="搜索资产、类型或 L1–L4" aria-label="搜索拓扑资产"></div><select v-model="viewDomain" aria-label="架构域"><option value="">全部架构域</option><option v-for="domain in domainKeys" :key="domain" :value="domain">{{ domainLabels[domain] }}</option></select><select v-model="edgeType" aria-label="关系类型"><option value="">全部关系</option><option v-for="type in edgeTypes" :key="type" :value="type">{{ label(type) }}</option></select><label class="checkbox"><input v-model="neighborOnly" :disabled="!selected" type="checkbox">仅显示相邻资产</label></div>
      <ResourceState :busy="graph.busy.value" :error="graph.error.value" :empty="!nodes.length" :message="search || viewDomain ? '没有符合筛选条件的节点' : '暂无已发布的拓扑节点'" @retry="loadGraph">
        <div class="model-grid"><div class="graph-area"><Topology :nodes="nodes" :edges="edges" :selected="selected?.id" :hit="hit" @select="select" /></div><aside class="graph-details" aria-label="节点详情"><template v-if="selected"><div class="detail-meta"><Status :value="selected.status" /><span>{{ domainLabels[selected.domain] }}</span></div><h3>{{ selected.name }}</h3><p class="muted">{{ selected.code }} · {{ label(selected.type) }} · v{{ selected.version }}</p><div class="button-row"><RouterLink class="button" :to="{ query: { new: '1', asset: selected.id } }"><FilePenLine :size="15" />发起变更</RouterLink></div><h4>已发布关系</h4><ul v-if="related.length" class="compact-list"><li v-for="edge in related" :key="edge.id"><button v-if="edge.asset" class="link" @click="select(edge.asset, true)">{{ edge.asset.name }}</button><span>{{ sameId(edge.sourceId, selected.id) ? '出向' : '入向' }} · {{ label(edge.type) }}</span></li></ul><p v-else class="muted">暂无关联</p></template><template v-else><Network :size="21" class="muted" /><h3>节点详情</h3><p class="muted">选择画布中的资产，查看属性和关系。</p></template></aside></div>
      </ResourceState>
      <div class="health-block">
        <div class="card-head"><h2><AlertTriangle :size="16" />建模体检</h2><div class="button-row"><span class="chip" :class="healthTotal ? 'chip-warning' : 'chip-success'">共 {{ healthTotal }} 项待优化</span><button class="button" @click="exportHealth">导出报告</button></div></div>
        <div class="health-grid">
          <button v-for="issue in healthIssues" :key="issue.key" class="health-card" :disabled="!issue.items.length" @click="issue.items[0] && select(issue.items[0], true)">
            <strong>{{ issue.items.length }}</strong><span>{{ issue.label }}</span><small>{{ issue.hint }}</small>
          </button>
        </div>
      </div>
    </section>
  </template>
</template>

<style scoped>
.health-block { border-top: 1px solid var(--line); padding: 10px 16px 16px; }
.health-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 10px; padding: 8px 0 0; }
.health-card { text-align: left; border: 1px solid var(--line); background: #fff; border-radius: 9px; padding: 12px; display: grid; gap: 2px; color: var(--ink); }
.health-card:hover:not(:disabled) { border-color: #f5c896; background: #fffaf4; }
.health-card strong { font-size: 24px; line-height: 28px; color: var(--action); }
.health-card span { font-size: 13px; font-weight: 600; }
.health-card small { color: var(--muted); }
.health-card:disabled { opacity: 0.55; }
</style>
