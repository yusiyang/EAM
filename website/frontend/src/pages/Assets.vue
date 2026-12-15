<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowUpRight, Boxes, ChevronRight, CircleHelp, Columns3, GitFork, History, List, Network, Plus, RefreshCw, Search, Star, X } from 'lucide-vue-next'
import { api, errorText, getList, sameId, segment, type Asset, type Data, type Domain, type GraphData } from '../api'
import { assetFields, domainOperations, domainTypes, fieldLabels, operations, type Collection } from '../fields'
import { isFavorite, toggleFavorite } from '../favorites'
import { remember } from '../recents'
import { differences, domainLabels, label, matches, text, time, useResource } from '../ui'
import Operations from '../Operations.vue'
import RecordData from '../RecordData.vue'
import ResourceState from '../ResourceState.vue'
import Pagination from '../Pagination.vue'
import RelationPanel from '../RelationPanel.vue'
import Status from '../Status.vue'
import Topology from '../Topology.vue'

interface VersionRow { version: number; name: string; status: string; createdAt: string }
interface VersionDetail { asset: Asset; relations: { targetId: string; type: string }[] }

const route = useRoute(), router = useRouter()
const business = computed(() => route.path === '/business')
const itDomains: Domain[] = ['APPLICATION', 'DATA', 'TECHNOLOGY', 'INTEGRATION']
const domain = computed<Domain>(() => business.value ? 'BUSINESS' : itDomains.find(value => value === route.query.domain) ?? 'APPLICATION')
const tabs = computed(() => domainOperations[domain.value])
const collection = computed(() => tabs.value.find(value => value === route.query.tab))
const search = ref(''), type = ref(''), level = ref(''), status = ref(''), display = ref<'list' | 'cards' | 'graph'>('list')
const assets = useResource<{ items: Asset[]; total: number }>({ items: [], total: 0 })
const page = ref(1), pageSize = ref(50), total = ref(0), searchTimer = ref<number | undefined>()
const availableTypes = ref<string[]>([])
const detail = useResource<Asset | null>(null)
const graph = useResource<GraphData>({ nodes: [], edges: [] })
const versions = useResource<VersionRow[]>([])
const versionDetail = useResource<VersionDetail | null>(null)
const versionOpen = ref(false), versionMode = ref<'view' | 'diff'>('view'), versionRow = ref<VersionRow | null>(null), versionError = ref('')
const selected = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
const rows = computed(() => assets.data.value.items || [])
const statusOptions = computed(() => [...new Set(rows.value.map(row => row.status).filter(Boolean))])
const types = computed(() => availableTypes.value.length ? availableTypes.value : domainTypes[domain.value])
const bizTypes = computed(() => availableTypes.value.length ? availableTypes.value : domainTypes.BUSINESS)
const filtered = computed(() => rows.value)
const model = computed(() => detail.data.value)
const fields = computed(() => fieldLabels(assetFields(domain.value, model.value?.type ?? '')))
const neighbors = computed(() => graph.data.value.edges.filter(edge => sameId(edge.sourceId, selected.value) || sameId(edge.targetId, selected.value)).map(edge => {
  const outgoing = sameId(edge.sourceId, selected.value)
  const asset = graph.data.value.nodes.find(node => sameId(node.id, outgoing ? edge.targetId : edge.sourceId))
  return { edge, outgoing, asset }
}))
const domainNodes = computed(() => graph.data.value.nodes.filter(node => node.domain === domain.value
  && (!type.value || node.type === type.value)
  && (!status.value || node.status === status.value)
  && matches([node.name, node.code, node.type, label(node.type), node.attributes?.level], search.value)))
const domainEdges = computed(() => {
  const ids = new Set(domainNodes.value.map(node => String(node.id)))
  return graph.data.value.edges.filter(edge => ids.has(String(edge.sourceId)) && ids.has(String(edge.targetId)))
})
const versionDiff = computed(() => {
  const before = versionDetail.data.value
  if (!before || !model.value) return []
  const rows = differences(before.asset.attributes ?? {}, model.value.attributes ?? {}).map(row => ({ ...row, kind: '字段' }))
  const key = (relation: { targetId: string; type: string }) => `${relation.type}→${relation.targetId}`
  const oldRelations = new Map((before.relations ?? []).map(relation => [key(relation), relation]))
  const newRelations = new Map((neighbors.value.filter(item => item.outgoing).map(item => ({ targetId: String(item.edge.targetId), type: item.edge.type }))).map(relation => [key(relation), relation]))
  for (const [id, relation] of oldRelations) if (!newRelations.has(id)) rows.push({ key: `关系 ${relation.type}`, before: id, after: '（已移除）', kind: '关系' })
  for (const [id, relation] of newRelations) if (!oldRelations.has(id)) rows.push({ key: `关系 ${relation.type}`, before: '（新增）', after: id, kind: '关系' })
  return rows
})
const hints: Record<Domain, string> = { BUSINESS: '浏览领域、流程、实体、产品、市场和能力，沿用统一的变更发布流程。', APPLICATION: '查看系统、服务与组件，追溯业务承载和应用依赖。', DATA: '查看业务概念、逻辑模型和物理对象，追溯关系与标准。', TECHNOLOGY: '管理基础设施和技术组件，查看部署关系与维保属性。', INTEGRATION: '查看接口、报文及集成流程，追溯调用方与提供方。' }
const reload = () => assets.load(async () => {
  const params = new URLSearchParams({ domain: domain.value, page: String(page.value), pageSize: String(pageSize.value) })
  if (search.value.trim()) params.set('keyword', search.value.trim())
  if (type.value) params.set('type', type.value)
  if (status.value) params.set('status', status.value)
  if (level.value) params.set('level', level.value)
  const result = await api<{ items: Asset[]; total: number; types?: string[] }>(`/modeling/assets?${params}`)
  total.value = result.total
  availableTypes.value = result.types || []
  return result
})
const loadGraph = () => graph.load(() => api('/modeling/graph'))
function loadAsset() {
  detail.clear(); versions.clear()
  if (selected.value) {
    void detail.load(() => api(`/modeling/assets/${segment(selected.value)}`))
    void versions.load(() => getList(`/modeling/assets/${segment(selected.value)}/versions`))
    void loadGraph()
  }
}
watch(domain, () => { search.value = ''; type.value = ''; status.value = ''; level.value = ''; page.value = 1; availableTypes.value = []; assets.clear(); void reload() }, { immediate: true })
watch([type, status], () => { page.value = 1; void reload() })
watch(search, () => { window.clearTimeout(searchTimer.value); searchTimer.value = window.setTimeout(() => { page.value = 1; void reload() }, 250) })
watch(level, () => { page.value = 1; void reload() })
watch(selected, loadAsset, { immediate: true })
watch(display, value => { if (value === 'graph') void loadGraph() })
function setDomain(newDomain: Domain) { void router.push({ query: { domain: newDomain } }) }
function setTab(tab?: Collection) { void router.replace({ query: { ...(business.value ? {} : { domain: domain.value }), ...(tab ? { tab } : {}) } }) }
function select(asset?: Asset) {
  if (asset) remember(asset)
  void router.replace({ query: { ...route.query, asset: asset ? String(asset.id) : undefined } })
}
function reset() { search.value = ''; type.value = ''; status.value = ''; level.value = '' }
function retry() { reload(); if (display.value === 'graph') void loadGraph() }
const newDraft = computed(() => ({ path: '/modeling', query: { new: '1', domain: domain.value, ...(type.value ? { type: type.value } : {}) } }))
const starred = computed(() => !!model.value && isFavorite(model.value.id))
function star() { if (model.value) toggleFavorite(model.value) }
async function openVersion(row: VersionRow, mode: 'view' | 'diff') {
  versionRow.value = row; versionMode.value = mode; versionError.value = ''; versionOpen.value = true
  if (mode === 'diff' && !graph.data.value.nodes.length) await loadGraph()
  await versionDetail.load(() => api(`/modeling/assets/${segment(selected.value)}/versions/${row.version}`))
  if (versionDetail.error.value) versionError.value = versionDetail.error.value
}
async function restore(row: VersionRow) {
  if (!model.value) return
  versionError.value = ''
  try {
    const draft = await api<{ id: string }>('/modeling/drafts', { method: 'POST', body: { assetId: model.value.id, restoreVersion: row.version } })
    await router.push({ path: '/modeling', query: { tab: 'drafts', draft: draft.id } })
  } catch (failure) { versionError.value = errorText(failure); versionOpen.value = true; versionRow.value = row; versionMode.value = 'view' }
}
</script>

<template>
  <header class="page-heading"><div><h1>{{ business ? '业务架构' : 'IT 架构' }}</h1><p>{{ business ? hints.BUSINESS : '统一查看应用、数据、技术和集成资产。' }}</p></div><RouterLink v-if="!collection" :to="newDraft" class="button primary"><Plus :size="17" />新建资产草稿</RouterLink></header>
  <div v-if="!business" class="segmented domain-switch" aria-label="IT 架构域"><button v-for="value in itDomains" :key="value" :aria-pressed="domain === value" @click="setDomain(value)">{{ domainLabels[value] }}</button></div>
  <div class="tabs module-tabs" aria-label="资产功能"><button :aria-pressed="!collection" @click="setTab()">资产台账</button><button v-for="item in tabs" :key="item" :aria-pressed="collection === item" @click="setTab(item)">{{ operations[item].title }}</button></div>
  <Operations v-if="collection" :key="collection" :collection="collection" />
  <div v-else class="asset-grid" :class="{ 'has-detail': selected && display !== 'graph' }">
    <section class="panel asset-ledger">
      <div class="panel-heading"><div><h2>{{ domainLabels[domain] }}台账</h2><p v-if="!business">{{ hints[domain] }}</p><p v-else>仅显示当前已生效资产</p></div><RouterLink :to="{ path: '/modeling', query: { domain } }" class="button"><Network :size="16" />查看拓扑</RouterLink></div>
      <div v-if="business" class="type-filter" aria-label="业务分类"><button :aria-pressed="!type" @click="type = ''; level = ''">全部</button><button v-for="value in bizTypes" :key="value" :aria-pressed="type === value" @click="type = value; level = ''">{{ label(value) }}</button></div>
      <div class="filter">
        <div class="search"><Search :size="16" /><input v-model="search" aria-label="搜索资产" placeholder="搜索资产编码、名称或责任人"></div>
        <select v-if="types.length" v-model="type" aria-label="资产类型" @change="level = ''"><option value="">全部类型</option><option v-for="value in types" :key="value" :value="value">{{ label(value) }}</option></select>
        <select v-if="type === 'PROCESS' || type === 'CAPABILITY'" v-model="level" aria-label="模型层级"><option value="">全部层级</option><option v-for="value in ['L1', 'L2', 'L3', 'L4']" :key="value">{{ value }}</option></select>
        <select v-model="status" aria-label="资产状态"><option value="">全部状态</option><option v-for="value in statusOptions" :key="value" :value="value">{{ label(value) }}</option></select>
        <button class="button icon-button" aria-label="刷新台账" :disabled="assets.busy.value" @click="reload"><RefreshCw :size="16" /></button>
        <div class="segmented filter-end" aria-label="浏览方式"><button aria-label="列表" :aria-pressed="display === 'list'" @click="display = 'list'"><List :size="17" /></button><button aria-label="卡片" :aria-pressed="display === 'cards'" @click="display = 'cards'"><Columns3 :size="17" /></button><button aria-label="关系图" :aria-pressed="display === 'graph'" @click="display = 'graph'"><Network :size="17" /></button></div>
      </div>
      <ResourceState :busy="assets.busy.value || (display === 'graph' && graph.busy.value)" :error="assets.error.value || (display === 'graph' ? graph.error.value : '')" :empty="display === 'graph' ? !domainNodes.length : !filtered.length" :message="search || type || status || level ? '没有符合筛选条件的资产' : '暂无已生效资产'" @retry="retry">
        <template #empty><button v-if="search || type || status || level" class="button" @click="reset">清除筛选</button><RouterLink v-else class="button" :to="newDraft">创建第一份资产草稿</RouterLink></template>
        <div v-if="display === 'graph'" class="asset-graph"><Topology :nodes="domainNodes" :edges="domainEdges" :selected="selected" @select="select" /></div>
        <div v-else-if="display === 'list'" class="table-scroll"><table><thead><tr><th>资产名称 / 编码</th><th>类型</th><th>状态</th><th>版本</th><th><span class="sr-only">操作</span></th></tr></thead><tbody><tr v-for="asset in filtered" :key="asset.id" class="clickable-row" :class="{ selected: sameId(asset.id, selected) }" @click="select(asset)"><td><button class="link row-name" :aria-current="sameId(asset.id, selected) ? 'true' : undefined" @click="select(asset)">{{ asset.name }}</button><small>{{ asset.code }}<span v-if="asset.attributes?.level"> · {{ asset.attributes.level }}</span></small></td><td>{{ label(asset.type) }}</td><td><Status :value="asset.status" /></td><td>{{ asset.version }}</td><td><button class="icon-button" :aria-label="`查看 ${asset.name}`" @click="select(asset)"><ChevronRight :size="17" /></button></td></tr></tbody></table></div>
        <div v-else class="asset-cards"><button v-for="asset in filtered" :key="asset.id" class="asset-card" :aria-pressed="sameId(asset.id, selected)" @click="select(asset)"><Boxes :size="20" /><strong>{{ asset.name }}</strong><small>{{ asset.code }} · {{ label(asset.type) }}</small><Status :value="asset.status" /></button></div>
        <div class="table-foot">共 {{ display === 'graph' ? domainNodes.length : total }} 项资产</div>
      </ResourceState>
      <Pagination v-if="display !== 'graph'" :page="page" :page-size="pageSize" :total="total" @update:page="value => { page = value; reload() }" @update:page-size="value => { pageSize = value; page = 1; reload() }" />
    </section>
    <aside v-if="selected && display !== 'graph'" class="panel asset-detail" aria-label="资产详情"><div class="panel-heading"><h2>资产详情</h2><div class="button-row"><button class="icon-button" :class="{ starred }" :aria-label="starred ? '取消收藏' : '收藏资产'" :aria-pressed="starred" @click="star"><Star :size="18" :fill="starred ? 'currentColor' : 'none'" /></button><button class="icon-button" aria-label="关闭资产详情" @click="select()"><X :size="19" /></button></div></div>
      <ResourceState :busy="detail.busy.value" :error="detail.error.value" @retry="loadAsset">
        <div v-if="model" class="detail-body"><div class="detail-meta"><Status :value="model.status" /><span>{{ label(model.type) }}</span></div><h3>{{ model.name }}</h3><p class="muted">{{ model.code }} · 版本 {{ model.version }}</p>
        <div class="button-row detail-buttons"><RouterLink class="button primary" :to="{ path: '/modeling', query: { new: '1', asset: model.id, domain } }">发起变更</RouterLink><RouterLink class="button" :to="{ path: '/modeling', query: { asset: model.id } }"><Network :size="16" />定位拓扑</RouterLink></div>
        <h4>基本属性</h4><RecordData :value="model.attributes" :fields="fields"/><p class="muted" v-if="model.updatedAt">更新于 {{ time(model.updatedAt) }}</p>
        <RelationPanel :asset-id="String(model.id)" :asset-name="model.name" @select="select" />
        <h4><History :size="16" />版本历史</h4><ResourceState :busy="versions.busy.value" :error="versions.error.value" :empty="!versions.data.value.length" message="暂无历史版本" @retry="loadAsset"><ul class="compact-list version-list"><li v-for="row in versions.data.value" :key="row.version"><div><strong>v{{ row.version }} · {{ row.name }}</strong><small>{{ time(row.createdAt) }} · {{ label(row.status) }}</small></div><div class="button-row"><button class="link" @click="openVersion(row, 'view')">查看</button><button class="link" @click="openVersion(row, 'diff')">对比当前</button><button v-if="row.version !== model.version" class="link" @click="restore(row)">恢复</button></div></li></ul></ResourceState>
        <div class="button-row detail-buttons"><RouterLink class="button" :to="{ path: '/governance', query: { tab: 'baselines', asset: model.id } }"><History :size="16" />历史基线</RouterLink><RouterLink class="button" :to="{ path: '/simulation', query: { asset: model.id } }"><CircleHelp :size="16" />分析影响</RouterLink></div></div>
      </ResourceState>
    </aside>
  </div>
  <el-dialog v-model="versionOpen" :title="versionMode === 'diff' ? `版本对比 v${versionRow?.version} → v${model?.version}` : `版本 v${versionRow?.version}`" class="workspace-dialog">
    <p v-if="versionError" class="inline-error" role="alert">{{ versionError }}</p>
    <ResourceState :busy="versionDetail.busy.value" :error="versionDetail.error.value">
      <template v-if="versionMode === 'diff'">
        <div v-if="versionDiff.length" class="table-scroll diff-table"><table><thead><tr><th>类型</th><th>字段 / 关系</th><th>历史版本</th><th>当前版本</th></tr></thead><tbody><tr v-for="row in versionDiff" :key="`${row.kind}-${row.key}`"><td>{{ row.kind }}</td><td>{{ row.key }}</td><td>{{ text(row.before) }}</td><td>{{ text(row.after) }}</td></tr></tbody></table></div>
        <p v-else class="muted">历史版本与当前版本一致。</p>
      </template>
      <template v-else-if="versionDetail.data.value"><RecordData :value="versionDetail.data.value.asset.attributes" /><h4>出向关系</h4><ul v-if="versionDetail.data.value.relations.length" class="compact-list"><li v-for="relation in versionDetail.data.value.relations" :key="`${relation.type}-${relation.targetId}`"><span>{{ relation.targetId }}</span><span>{{ label(relation.type) }}</span></li></ul><p v-else class="muted">该版本没有出向关系。</p></template>
    </ResourceState>
    <div class="dialog-actions"><button class="button" @click="versionOpen = false">关闭</button><button v-if="versionRow && versionRow.version !== model?.version" class="button primary" @click="versionRow && restore(versionRow)">恢复此版本</button></div>
  </el-dialog>
</template>

<style scoped>
.starred { color: #f5a623; }
.asset-graph { height: 540px; }
.asset-graph :deep(.graph) { height: 540px; }
.version-list li { align-items: flex-start; }
</style>
