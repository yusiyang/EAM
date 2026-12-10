<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, ArrowUpRight, Boxes, ClipboardCheck, Layers3, RefreshCw, ShieldAlert, FilePenLine, Network, Plus } from 'lucide-vue-next'
import { api, getList, user, type Domain, type Draft, type Overview, type RecordRow } from '../api'
import { domainLabels, label, time, useResource } from '../ui'
import ResourceState from '../ResourceState.vue'
import Operations from '../Operations.vue'
import Status from '../Status.vue'

const route = useRoute(), router = useRouter()
const overview = useResource<Overview | null>(null)
const drafts = useResource<Draft[]>([])
const changes = useResource<RecordRow[]>([])
const tabs = [{ key: 'pending', name: '评审待办' }, { key: 'drafts', name: '我的草稿' }, { key: 'returned', name: '退回与发布' }, { key: 'risks', name: '风险预警' }]
const tab = computed(() => tabs.some(item => item.key === route.query.tab) ? String(route.query.tab) : 'pending')
const showDraft = (id: Draft['id']) => `/modeling?tab=drafts&draft=${encodeURIComponent(String(id))}`
const showChange = (id: RecordRow['id']) => `/governance?change=${encodeURIComponent(String(id))}`
const metrics = computed(() => [
  { label: '架构资产', value: overview.data.value?.assetCount, to: '/modeling', icon: Boxes, color: 'teal' },
  { label: '待评审工单', value: overview.data.value?.pendingCount, to: '/governance?status=PENDING_REVIEW', icon: ClipboardCheck, color: 'amber' },
  { label: '发布基线', value: overview.data.value?.baselineCount, to: '/governance?tab=baselines', icon: Layers3, color: 'blue' },
  { label: '登记风险', value: overview.data.value?.riskCount, to: '/workbench?tab=risks', icon: ShieldAlert, color: 'red' },
])
const domains = computed(() => (Object.keys(domainLabels) as Domain[]).map(key => {
  const counts = overview.data.value?.counts
  const byDomain = counts?.assetsByDomain ?? counts?.byDomain ?? counts?.domains
  const raw = counts?.[key] ?? (byDomain && typeof byDomain === 'object' ? (byDomain as Record<string, unknown>)[key] : undefined)
  return { key, name: domainLabels[key], value: typeof raw === 'number' ? raw : undefined, to: key === 'BUSINESS' ? '/business' : `/it?domain=${key}` }
}))
const max = computed(() => Math.max(1, ...domains.value.map(row => row.value ?? 0)))
const items = computed(() => changes.data.value.filter(row => tab.value === 'pending' ? ['PENDING_REVIEW', 'IN_REVIEW'].includes(String(row.status)) : ['RETURNED', 'RELEASED', 'RELEASE_FAILED', 'RESUBMISSION_REQUIRED', 'PUBLISHED', 'REBASE_REQUIRED'].includes(String(row.status))))
const loadOverview = () => overview.load(() => api('/workbench/overview'))
const loadDrafts = () => drafts.load(() => getList('/modeling/drafts'))
const loadChanges = () => changes.load(() => getList('/governance/changes'))
const reloadTab = () => tab.value === 'drafts' ? loadDrafts() : tab.value === 'risks' ? undefined : loadChanges()
watch(tab, reloadTab, { immediate: true })
void loadOverview()
</script>

<template>
  <header class="page-heading"><div><h1>工作台</h1><p>{{ user?.displayName || user?.username }}，欢迎回来。查看架构资产概况和待处理事项。</p></div><div class="button-row"><button class="button" :disabled="overview.busy.value" @click="loadOverview(); reloadTab()"><RefreshCw :size="16" />刷新</button><RouterLink to="/modeling?new=1" class="button primary"><Plus :size="17" />新建草稿</RouterLink></div></header>
  <ResourceState :busy="overview.busy.value && !overview.data.value" :error="overview.error.value" @retry="loadOverview">
    <section class="metrics" aria-label="架构概况"><RouterLink v-for="item in metrics" :key="item.label" :to="item.to" class="metric"><div class="metric-top"><span class="metric-icon" :class="item.color"><component :is="item.icon" :size="19" /></span><ArrowUpRight :size="15" class="muted" /></div><span>{{ item.label }}</span><strong>{{ item.value ?? '—' }}</strong></RouterLink></section>
  </ResourceState>
  <div class="workbench-grid">
    <section class="panel">
      <div class="panel-heading"><div><h2>待处理与跟踪</h2><p>评审任务、草稿及发布结果</p></div><RouterLink to="/governance" class="link heading-link">进入管控<ArrowRight :size="15" /></RouterLink></div>
      <div class="tabs" aria-label="工作台任务"><button v-for="item in tabs" :key="item.key" :aria-pressed="tab === item.key" @click="router.replace({ query: { tab: item.key } })">{{ item.name }}</button></div>
      <div v-if="tab === 'risks'" class="embedded"><Operations collection="risks" /></div>
      <ResourceState v-else-if="tab === 'drafts'" :busy="drafts.busy.value" :error="drafts.error.value" :empty="!drafts.data.value.length" message="暂无草稿" @retry="loadDrafts"><template #empty><RouterLink class="link" to="/modeling?new=1">创建草稿</RouterLink></template><ul class="activity-list"><li v-for="row in drafts.data.value" :key="row.id"><RouterLink :to="showDraft(row.id)"><FilePenLine :size="17" /><span><strong>{{ row.name }}</strong><small>{{ row.code }} · {{ domainLabels[row.domain] }} · 修订 {{ row.revision }}</small></span><Status :value="row.status" /><ArrowRight class="row-arrow" :size="15" /></RouterLink></li></ul></ResourceState>
      <ResourceState v-else :busy="changes.busy.value" :error="changes.error.value" :empty="!items.length" :message="tab === 'pending' ? '暂无待评审工单' : '暂无退回或发布记录'" @retry="loadChanges"><ul class="activity-list"><li v-for="row in items.slice(0, 8)" :key="row.id"><RouterLink :to="showChange(row.id)"><ClipboardCheck :size="17" /><span><strong>{{ row.name || row.title || row.code || row.id }}</strong><small>第 {{ row.round ?? 1 }} 轮 · {{ time(row.createdAt) }}</small></span><Status :value="row.status" /><ArrowRight class="row-arrow" :size="15" /></RouterLink></li></ul></ResourceState>
    </section>
    <section class="panel distribution"><div class="panel-heading"><div><h2>架构域分布</h2><p>{{ overview.data.value?.asOf ? `统计时间 ${time(overview.data.value.asOf)}` : '当前授权范围' }}</p></div><Network :size="19" class="muted" /></div>
      <div class="domain-bars"><RouterLink v-for="row in domains" :key="row.key" :to="row.to"><span>{{ row.name }}</span><strong>{{ row.value ?? '—' }}</strong><span v-if="row.value !== undefined" class="bar-track"><i :style="{ width: `${row.value / max * 100}%` }"></i></span></RouterLink></div>
    </section>
  </div>
  <section class="panel recent"><div class="panel-heading"><h2>近期变更</h2><RouterLink class="link heading-link" to="/governance">全部工单<ArrowRight :size="15" /></RouterLink></div><ResourceState :busy="overview.busy.value" :error="overview.error.value" :empty="!overview.data.value?.recent?.length" message="暂无近期变更" @retry="loadOverview"><ul class="activity-list"><li v-for="row in overview.data.value?.recent" :key="row.id"><RouterLink :to="showChange(row.id)"><Layers3 :size="17" /><span><strong>{{ row.name || row.title || row.code || row.id }}</strong><small>{{ time(row.createdAt || row.updatedAt) }} · {{ label(row.action || row.status) }}</small></span><Status :value="row.status" /><ArrowRight class="row-arrow" :size="15" /></RouterLink></li></ul></ResourceState></section>
</template>
