<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowUpRight, Boxes, ChevronRight, CircleHelp, Columns3, GitFork, History, List, Network, Plus, RefreshCw, Search, X } from 'lucide-vue-next'
import { api, getList, sameId, segment, type Asset, type Domain, type GraphData } from '../api'
import { assetFields, domainOperations, domainTypes, fieldLabels, operations, type Collection } from '../fields'
import { domainLabels, label, matches, time, useResource } from '../ui'
import Operations from '../Operations.vue'
import RecordData from '../RecordData.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'

const route = useRoute(), router = useRouter()
const business = computed(() => route.path === '/business')
const itDomains: Domain[] = ['APPLICATION', 'DATA', 'TECHNOLOGY', 'INTEGRATION']
const domain = computed<Domain>(() => business.value ? 'BUSINESS' : itDomains.find(value => value === route.query.domain) ?? 'APPLICATION')
const tabs = computed(() => domainOperations[domain.value])
const collection = computed(() => tabs.value.find(value => value === route.query.tab))
const search = ref(''), type = ref(''), level = ref(''), status = ref(''), display = ref<'list' | 'cards'>('list')
const assets = useResource<Asset[]>([])
const detail = useResource<Asset | null>(null)
const graph = useResource<GraphData>({ nodes: [], edges: [] })
const selected = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
const statusOptions = computed(() => [...new Set(assets.data.value.map(row => row.status).filter(Boolean))])
const types = computed(() => [...new Set([...domainTypes[domain.value], ...assets.data.value.map(row => row.type)])])
const filtered = computed(() => assets.data.value.filter(row => (!type.value || row.type === type.value) && (!status.value || row.status === status.value) && (!level.value || row.attributes?.level === level.value) && matches([row.name, row.code, row.attributes?.owner, row.attributes?.parentCode], search.value)))
const model = computed(() => detail.data.value)
const fields = computed(() => fieldLabels(assetFields(domain.value, model.value?.type ?? '')))
const neighbors = computed(() => graph.data.value.edges.filter(edge => sameId(edge.sourceId, selected.value) || sameId(edge.targetId, selected.value)).map(edge => {
  const outgoing = sameId(edge.sourceId, selected.value)
  const asset = graph.data.value.nodes.find(node => sameId(node.id, outgoing ? edge.targetId : edge.sourceId))
  return { edge, outgoing, asset }
}))
const hints: Record<Domain, string> = { BUSINESS: '浏览领域、流程、实体、产品、市场和能力，沿用统一的变更发布流程。', APPLICATION: '查看系统、服务与组件，追溯业务承载和应用依赖。', DATA: '查看业务概念、逻辑模型和物理对象，追溯关系与标准。', TECHNOLOGY: '管理基础设施和技术组件，查看部署关系与维保属性。', INTEGRATION: '查看接口、报文及集成流程，追溯调用方与提供方。' }
const reload = () => assets.load(() => getList(`/modeling/assets?domain=${domain.value}`))
const loadGraph = () => graph.load(() => api('/modeling/graph'))
function loadAsset() {
  detail.clear()
  if (selected.value) { void detail.load(() => api(`/modeling/assets/${segment(selected.value)}`)); void loadGraph() }
}
watch(domain, () => { search.value = ''; type.value = ''; status.value = ''; level.value = ''; assets.clear(); void reload() }, { immediate: true })
watch(selected, loadAsset, { immediate: true })
function setDomain(newDomain: Domain) { void router.push({ query: { domain: newDomain } }) }
function setTab(tab?: Collection) { void router.replace({ query: { ...(business.value ? {} : { domain: domain.value }), ...(tab ? { tab } : {}) } }) }
function select(asset?: Asset) { void router.replace({ query: { ...route.query, asset: asset ? String(asset.id) : undefined } }) }
function reset() { search.value = ''; type.value = ''; status.value = ''; level.value = '' }
const newDraft = computed(() => ({ path: '/modeling', query: { new: '1', domain: domain.value, ...(type.value ? { type: type.value } : {}) } }))
</script>

<template>
  <header class="page-heading"><div><h1>{{ business ? '业务架构' : 'IT 架构' }}</h1><p>{{ business ? hints.BUSINESS : '统一查看应用、数据、技术和集成资产。' }}</p></div><RouterLink v-if="!collection" :to="newDraft" class="button primary"><Plus :size="17" />新建资产草稿</RouterLink></header>
  <div v-if="!business" class="segmented domain-switch" aria-label="IT 架构域"><button v-for="value in itDomains" :key="value" :aria-pressed="domain === value" @click="setDomain(value)">{{ domainLabels[value] }}</button></div>
  <div class="tabs module-tabs" aria-label="资产功能"><button :aria-pressed="!collection" @click="setTab()">资产台账</button><button v-for="item in tabs" :key="item" :aria-pressed="collection === item" @click="setTab(item)">{{ operations[item].title }}</button></div>
  <Operations v-if="collection" :key="collection" :collection="collection" />
  <div v-else class="asset-grid" :class="{ 'has-detail': selected }">
    <section class="panel asset-ledger">
      <div class="panel-heading"><div><h2>{{ domainLabels[domain] }}台账</h2><p v-if="!business">{{ hints[domain] }}</p><p v-else>仅显示当前已生效资产</p></div><RouterLink :to="{ path: '/modeling', query: { domain } }" class="button"><Network :size="16" />查看拓扑</RouterLink></div>
      <div v-if="business" class="type-filter" aria-label="业务分类"><button :aria-pressed="!type" @click="type = ''; level = ''">全部</button><button v-for="value in domainTypes.BUSINESS" :key="value" :aria-pressed="type === value" @click="type = value; level = ''">{{ label(value) }}</button></div>
      <div class="filter">
        <div class="search"><Search :size="16" /><input v-model="search" aria-label="搜索资产" placeholder="搜索资产编码、名称或责任人"></div>
        <select v-if="!business || types.length > domainTypes.BUSINESS.length" v-model="type" aria-label="资产类型" @change="level = ''"><option value="">全部类型</option><option v-for="value in types" :key="value" :value="value">{{ label(value) }}</option></select>
        <select v-if="type === 'PROCESS' || type === 'CAPABILITY'" v-model="level" aria-label="模型层级"><option value="">全部层级</option><option v-for="value in ['L1', 'L2', 'L3', 'L4']" :key="value">{{ value }}</option></select>
        <select v-model="status" aria-label="资产状态"><option value="">全部状态</option><option v-for="value in statusOptions" :key="value" :value="value">{{ label(value) }}</option></select>
        <button class="button icon-button" aria-label="刷新台账" :disabled="assets.busy.value" @click="reload"><RefreshCw :size="16" /></button>
        <div class="segmented filter-end" aria-label="浏览方式"><button aria-label="列表" :aria-pressed="display === 'list'" @click="display = 'list'"><List :size="17" /></button><button aria-label="卡片" :aria-pressed="display === 'cards'" @click="display = 'cards'"><Columns3 :size="17" /></button></div>
      </div>
      <ResourceState :busy="assets.busy.value" :error="assets.error.value" :empty="!filtered.length" :message="search || type || status || level ? '没有符合筛选条件的资产' : '暂无已生效资产'" @retry="reload">
        <template #empty><button v-if="search || type || status || level" class="button" @click="reset">清除筛选</button><RouterLink v-else class="button" :to="newDraft">创建第一份资产草稿</RouterLink></template>
        <div v-if="display === 'list'" class="table-scroll"><table><thead><tr><th>资产名称 / 编码</th><th>类型</th><th>状态</th><th>版本</th><th><span class="sr-only">操作</span></th></tr></thead><tbody><tr v-for="asset in filtered" :key="asset.id" :class="{ selected: sameId(asset.id, selected) }"><td><button class="link row-name" :aria-current="sameId(asset.id, selected) ? 'true' : undefined" @click="select(asset)">{{ asset.name }}</button><small>{{ asset.code }}<span v-if="asset.attributes?.level"> · {{ asset.attributes.level }}</span></small></td><td>{{ label(asset.type) }}</td><td><Status :value="asset.status" /></td><td>{{ asset.version }}</td><td><button class="icon-button" :aria-label="`查看 ${asset.name}`" @click="select(asset)"><ChevronRight :size="17" /></button></td></tr></tbody></table></div>
        <div v-else class="asset-cards"><button v-for="asset in filtered" :key="asset.id" class="asset-card" :aria-pressed="sameId(asset.id, selected)" @click="select(asset)"><Boxes :size="20" /><strong>{{ asset.name }}</strong><small>{{ asset.code }} · {{ label(asset.type) }}</small><Status :value="asset.status" /></button></div>
        <div class="table-foot">共 {{ filtered.length }} 项资产</div>
      </ResourceState>
    </section>
    <aside v-if="selected" class="panel asset-detail" aria-label="资产详情"><div class="panel-heading"><h2>资产详情</h2><button class="icon-button" aria-label="关闭资产详情" @click="select()"><X :size="19" /></button></div>
      <ResourceState :busy="detail.busy.value" :error="detail.error.value" @retry="loadAsset">
        <div v-if="model" class="detail-body"><div class="detail-meta"><Status :value="model.status" /><span>{{ label(model.type) }}</span></div><h3>{{ model.name }}</h3><p class="muted">{{ model.code }} · 版本 {{ model.version }}</p>
        <div class="button-row detail-buttons"><RouterLink class="button primary" :to="{ path: '/modeling', query: { new: '1', asset: model.id, domain } }">发起变更</RouterLink><RouterLink class="button" :to="{ path: '/modeling', query: { asset: model.id } }"><Network :size="16" />定位拓扑</RouterLink></div>
        <h4>基本属性</h4><RecordData :value="model.attributes" :fields="fields"/><p class="muted" v-if="model.updatedAt">更新于 {{ time(model.updatedAt) }}</p>
        <h4><GitFork :size="16" />关联资产</h4><ResourceState :busy="graph.busy.value" :error="graph.error.value" :empty="!neighbors.length" message="暂无已发布关系" @retry="loadGraph"><ul class="compact-list"><li v-for="item in neighbors" :key="item.edge.id"><RouterLink v-if="item.asset" class="link" :to="{ path: item.asset.domain === 'BUSINESS' ? '/business' : '/it', query: { domain: item.asset.domain, asset: item.asset.id } }">{{ item.asset.name }}<ArrowUpRight :size="13" /></RouterLink><span>{{ item.outgoing ? '出向' : '入向' }} · {{ label(item.edge.type) }}</span></li></ul></ResourceState>
        <div class="button-row detail-buttons"><RouterLink class="button" :to="{ path: '/governance', query: { tab: 'baselines', asset: model.id } }"><History :size="16" />历史基线</RouterLink><RouterLink class="button" :to="{ path: '/simulation', query: { asset: model.id } }"><CircleHelp :size="16" />分析影响</RouterLink></div></div>
      </ResourceState>
    </aside>
  </div>
</template>
