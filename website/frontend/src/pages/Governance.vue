<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ArrowRight, Check, GitCompareArrows, History, RefreshCw, RotateCcw, Search } from 'lucide-vue-next'
import { api, errorText, getList, isData, sameId, segment, user, type Asset, type Data, type Draft, type Edge, type Id, type RecordRow } from '../api'
import { modules } from '../navigation'
import type { Collection } from '../fields'
import { label, matches, time, useResource } from '../ui'
import GovernanceDiff from './GovernanceDiff.vue'
import GovernanceReview from './GovernanceReview.vue'
import GovernanceMonitor from './GovernanceMonitor.vue'
import Audit from '../Audit.vue'
import BpmnEditor from '../BpmnEditor.vue'
import ErEditor from '../ErEditor.vue'
import Operations from '../Operations.vue'
import RecordData from '../RecordData.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'

interface Baseline extends RecordRow { assetVersion?:number; assets?: Asset[]; edges?: Edge[]; previousId?: Id; predecessorId?: Id; changeId?: Id; version?: number }
const route = useRoute(), router = useRouter()
const collections: Collection[] = ['compliance-runs', 'risks', 'remediations', 'retirements']
const functions = modules.find(module => module.key === 'governance')!.children.flatMap(item => item.children || [])
const mode = computed(() => String(route.query.tab || 'changes'))
const title = computed(() => functions.find(item => item.to === `/governance?tab=${mode.value}`)?.label || '风险预警')
const tab = computed(() => {
  if (['baselines', 'compare', 'restore'].includes(mode.value)) return 'baselines'
  if (['version-audit', 'audit'].includes(mode.value)) return 'audit'
  return collections.find(item => item === mode.value) || 'changes'
})
const guide = computed(() => {
  switch (mode.value) {
    case 'restore': return '打开历史基线，选择资产生成恢复草稿。通过评审后生效，保留已有版本。'
    case 'compare': return '打开一份基线，再选择对照基线，查看资产版本与关系差异。'
    case 'create': return '新建资产草稿并提交评审，在下方跟踪工单进度。'
    case 'published': return '查看已发布工单，进入详情可追溯生效基线。'
    default: return '跟踪变更评审、正式发布和资产治理。'
  }
})
const collection = computed(() => collections.find(item => item === tab.value))
const openedLedger = ref(false)
watch(collection, () => { openedLedger.value = false })
const changeId = computed(() => typeof route.query.change === 'string' ? route.query.change : '')
const baselineId = computed(() => typeof route.query.baseline === 'string' ? route.query.baseline : '')
const assetFilter = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
const changes = useResource<RecordRow[]>([])
const baselines = useResource<Baseline[]>([])
const change = useResource<RecordRow | null>(null)
const baseline = useResource<Baseline | null>(null)
interface Compared { baseline:Baseline; before:Record<string,Data[]>; after:Record<string,Data[]> }
const comparison = useResource<(Baseline & Compared) | null>(null)
const assetHistory = useResource<Baseline[]>([])
const search = ref(''), status = ref(''), other = ref(''), round = ref(''), detailTab = ref('diff')
const decision = ref<'APPROVE' | 'RETURN' | ''>(''), comment = ref(''), actionBusy = ref(false), actionError = ref(''), actionMessage = ref('')
const detailTabs = [{ key: 'diff', name: '变更差异' }, { key: 'validation', name: '合规检查' }, { key: 'impact', name: '影响仿真' }, { key: 'review', name: '评审记录' }]
const current = computed(() => change.data.value)
const currentBaseline = computed(() => baseline.data.value)
const shownRound = computed(() => {
  const item = current.value
  return item && Array.isArray(item.rounds) && round.value ? item.rounds.find(value => isData(value) && String(value.round) === round.value) as Data | undefined ?? item : item
})
const oldSnapshot = computed(() => isData(shownRound.value?.previousVersion) ? shownRound.value.previousVersion : {})
const newSnapshot = computed(() => { const value = shownRound.value?.snapshot ?? shownRound.value?.draft; return isData(value) ? value : {} })
const reviewer = computed(() => user.value?.role === 'REVIEWER' && !isAuthor.value)
const isAuthor = computed(() => sameId(user.value?.id, current.value?.authorId) || (!!user.value && [user.value.username, user.value.displayName].includes(String(current.value?.author || ''))))
const eligible = ref(false)
const canDecide = computed(() => eligible.value && reviewer.value && ['PENDING_REVIEW', 'IN_REVIEW'].includes(String(current.value?.status)) && (!round.value || String(current.value?.round) === round.value))
const canRestore = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role.toUpperCase() || ''))
const displayed = computed(() => changes.data.value.filter(row => (!status.value || row.status === status.value || (status.value === 'PENDING_REVIEW' && row.status === 'IN_REVIEW')) && matches([row.name, row.author, row.reason, row.id, row.projectId], search.value)))
const statuses = computed(() => [...new Set([status.value, ...changes.data.value.map(row => row.status)].filter(Boolean))])
const baselineRows = computed(() => (assetFilter.value ? assetHistory.data.value : baselines.data.value).filter(row => matches([row.code, row.name, row.id, label(row.status)], search.value)))
const baselineAssets = computed(() => (currentBaseline.value?.assets ?? []).filter(asset => !assetFilter.value || sameId(asset.id, assetFilter.value)))
const versions = useResource<{asset:Asset;relations:Data[]} | null>(null)
const preview = ref(false)
function inspect(asset:Pick<Asset,'id'|'version'>) {
  preview.value=true
  versions.clear()
  void versions.load(()=>api(`/modeling/assets/${segment(asset.id)}/versions/${segment(asset.version)}`))
}
const sources = computed(()=>new Map(changes.data.value.filter(c=>c.baselineId).map(c=>[String(c.baselineId),c])))
const published = useResource<Baseline | null>(null)
watch(current,c=>{
  published.clear()
  if (c?.baselineId) void published.load(()=>api(`/governance/baselines/${segment(String(c.baselineId))}`))
})
const baselineDiff = computed(() => {
  if (!comparison.data.value || !currentBaseline.value) return []
  const from = new Map((comparison.data.value.assets || []).map(asset => [String(asset.id), asset]))
  const to = new Map((currentBaseline.value.assets || []).map(asset => [String(asset.id), asset]))
  return [...new Set([...from.keys(), ...to.keys()])].filter(id => !assetFilter.value || sameId(assetFilter.value, id)).flatMap(id => {
    const before = from.get(id), after = to.get(id)
    return before?.version === after?.version && before?.name === after?.name ? [] : [{ id, before, after }]
  })
})
const edgeDiff = computed(() => {
  if (!comparison.data.value || !currentBaseline.value) return []
  const eligible = (edge: Edge) => !assetFilter.value || sameId(edge.sourceId, assetFilter.value) || sameId(edge.targetId, assetFilter.value)
  const key = (edge: Edge) => JSON.stringify([edge.sourceId, edge.targetId, edge.type])
  const before = new Map((comparison.data.value.edges || []).filter(eligible).map(edge => [key(edge), edge]))
  const after = new Map((currentBaseline.value.edges || []).filter(eligible).map(edge => [key(edge), edge]))
  return [...new Set([...before.keys(), ...after.keys()])].flatMap(id => before.has(id) === after.has(id) ? [] : [{ id, edge: (before.get(id) || after.get(id))!, addition: after.has(id) }])
})
function baselineAssetName(id: Id) { return [...(currentBaseline.value?.assets || []), ...(comparison.data.value?.assets || [])].find(item => sameId(item.id, id))?.name || id }
const loadChanges = () => changes.load(() => getList('/governance/changes'))
const loadBaselines = async () => {
  await baselines.load(() => getList('/governance/baselines'))
  if (assetFilter.value && !baselines.error.value) await assetHistory.load(() => getList(`/governance/desk/assets/${segment(assetFilter.value)}/history`))
}
const loadChange = () => change.load(() => api(`/governance/changes/${segment(changeId.value)}`))
const loadBaseline = () => baseline.load(() => api(`/governance/baselines/${segment(baselineId.value)}`))
const loadComparison = () => comparison.load(async () => {
  const result=await api<Compared>('/governance/desk/compare',{method:'POST',body:{from:other.value,to:baselineId.value}})
  return {...result.baseline,...result}
})
watch([mode, () => route.query.status], ([view, value]) => { search.value = ''; status.value = view === 'published' ? 'RELEASED' : typeof value === 'string' ? value : '' }, { immediate: true })
watch([tab, changeId, baselineId, assetFilter, mode], ([active, changeKey, baselineKey]) => {
  if (active === 'changes') { if (changeKey) { change.clear(); round.value = ''; detailTab.value = 'diff'; void loadChange() } else void loadChanges() }
  if (active === 'baselines') { void loadChanges(); if (baselineKey) { baseline.clear(); other.value = ''; comparison.clear(); void loadBaseline() }; void loadBaselines() }
  actionError.value = ''; actionMessage.value = ''; decision.value = ''; comment.value = ''
}, { immediate: true })
watch(other, value => { if (value) { comparison.clear(); void loadComparison() } else comparison.clear() })
function openBaseline(id: Id) { void router.push({ query: { tab: mode.value, baseline: String(id), asset: assetFilter.value || undefined } }) }
async function decide() {
  if (!current.value || !decision.value || actionBusy.value) return
  if (!canDecide.value || !comment.value.trim()) { actionError.value = '请确认当前审批节点并填写意见。'; return }
  actionBusy.value = true; actionError.value = ''; actionMessage.value = ''
  try {
    await api(`/governance/changes/${segment(current.value.id)}/decisions`, { method: 'POST', body: { decision: decision.value, comment: comment.value.trim(), round: current.value.round } })
    actionMessage.value = decision.value === 'APPROVE' ? '已记录通过意见，发布进度以当前工单为准。' : '工单已退回申请人。'
    decision.value = ''; comment.value = ''; await loadChange()
  } catch (err) { actionError.value = errorText(err) }
  finally { actionBusy.value = false }
}
async function retryPublish() {
  if (!current.value || actionBusy.value) return
  actionBusy.value = true; actionError.value = ''; actionMessage.value = ''
  try { await api(`/governance/changes/${segment(current.value.id)}/retry`, { method: 'POST' }); actionMessage.value = '已请求重试发布。'; await loadChange() }
  catch (err) { actionError.value = errorText(err) }
  finally { actionBusy.value = false }
}
async function restore(asset: Asset) {
  if (actionBusy.value) return
  const reason=window.prompt(`将 ${asset.name} v${asset.version} 复制为待审批草稿。请填写回滚原因（正式基线保持不变）` )?.trim()
  if (!reason) return
  actionBusy.value = true; actionError.value = ''
  try {
    const draft = await api<Draft>('/governance/desk/restore', { method: 'POST', body: { assetId: asset.id, version: asset.version, reason } })
    await router.push({ path: '/modeling', query: { tab: 'drafts', draft: draft.id } })
  } catch (err) { actionError.value = errorText(err) }
  finally { actionBusy.value = false }
}
</script>

<template>
  <header class="page-heading"><div><h1>{{ title }}</h1><p>{{ guide }}</p></div>
    <div class="button-row">
      <RouterLink v-if="mode === 'create' && canRestore" to="/modeling?new=1" class="button primary">新建资产</RouterLink>
      <RouterLink v-if="mode === 'compliance-runs'" to="/governance?tab=risks" class="button">风险预警</RouterLink>
      <RouterLink v-if="tab === 'changes'" to="/workbench?tab=pending" class="button">我的审批</RouterLink>
      <RouterLink to="/modeling?tab=drafts" class="button">我的草稿<ArrowRight :size="16" /></RouterLink>
    </div>
  </header>
  <template v-if="collection === 'compliance-runs' || collection === 'remediations'">
    <GovernanceMonitor :key="collection" :tasks="collection==='remediations'" />
    <details :key="collection" class="expand-record" @toggle="openedLedger = true"><summary>手工登记与历史台账</summary><Operations v-if="openedLedger" :collection="collection" /></details>
  </template>
  <template v-else-if="collection">
    <Operations :key="collection" :collection="collection" />
    <GovernanceReview v-if="collection==='retirements' && user?.role!=='VIEWER'" retirement />
  </template>
  <Audit v-else-if="tab === 'audit'" :key="mode" :versions-only="mode === 'version-audit'" endpoint="/governance/desk/audit" />
  <template v-else-if="tab === 'changes'">
    <GovernanceReview v-if="!changeId && canRestore && mode !== 'published'" :key="mode" :create="mode==='create'" :exclude="changes.data.value.map(c=>String(c.draftId))" />
    <section v-if="!changeId" class="panel"><div class="panel-heading"><div><h2>{{ mode === 'published' ? '已发布工单' : '变更工单' }}</h2><p>查询提交轮次、评审结果及关联基线。</p></div><button class="button icon-button" aria-label="刷新工单" :disabled="changes.busy.value" @click="loadChanges"><RefreshCw :size="16" /></button></div><div class="filter"><div class="search"><Search :size="16" /><input v-model="search" aria-label="搜索变更工单" placeholder="搜索资产、申请人或工单号"></div><select v-if="mode !== 'published'" v-model="status" aria-label="工单状态"><option value="">全部状态</option><option v-for="item in statuses" :key="item" :value="item">{{ label(item) }}</option></select></div><ResourceState :busy="changes.busy.value" :error="changes.error.value" :empty="!displayed.length" message="暂无符合条件的变更工单" @retry="loadChanges"><div class="table-scroll"><table><thead><tr><th>变更资产</th><th>状态</th><th>轮次</th><th>申请人</th><th>提交时间</th><th>操作</th></tr></thead><tbody><tr v-for="row in displayed" :key="row.id"><td><RouterLink class="link row-name" :to="{ query: { tab: mode, change: row.id } }">{{ row.name || row.id }}</RouterLink><small>{{ row.reason }}</small></td><td><Status :value="row.status" /></td><td>{{ row.round ?? '—' }}</td><td>{{ row.author || '—' }}</td><td>{{ time(row.createdAt) }}</td><td><RouterLink class="link" :to="{ query: { tab: mode, change: row.id } }">查看</RouterLink></td></tr></tbody></table></div></ResourceState></section>
    <section v-else class="panel">
      <div class="panel-heading"><RouterLink :to="{ query: { tab: mode } }" class="link"><ArrowLeft :size="15" />返回工单列表</RouterLink><button class="button icon-button" aria-label="刷新工单详情" :disabled="change.busy.value || actionBusy" @click="loadChange"><RefreshCw :size="16" /></button></div>
      <ResourceState :busy="change.busy.value" :error="change.error.value" @retry="loadChange"><div v-if="current">
        <div class="detail-body change-summary"><div class="detail-meta"><Status :value="current.status" /><span>第 {{ current.round ?? 1 }} 轮</span><span>{{ current.author || '—' }} · {{ time(current.createdAt) }}</span></div><h2>{{ current.name || current.id }}</h2><p>{{ current.reason }}</p><div class="button-row"><RouterLink v-if="current.projectId" class="link" :to="{ path: '/projects', query: { project: String(current.projectId) } }">关联项目<ArrowRight :size="14" /></RouterLink><RouterLink v-if="current.baselineId" class="button" :to="{ query: { tab: 'baselines', baseline: String(current.baselineId) } }"><History :size="15" />已发布基线</RouterLink><RouterLink v-if="isAuthor && current.draftId && ['RETURNED', 'RESUBMISSION_REQUIRED'].includes(String(current.status))" class="button primary" :to="{ path: '/modeling', query: { tab: 'drafts', draft: String(current.draftId) } }">修改草稿并重提</RouterLink><button v-if="current.status === 'RELEASE_FAILED' && (reviewer || user?.role === 'ADMIN')" class="button" :disabled="actionBusy" @click="retryPublish"><RotateCcw :size="16" />重试发布</button></div></div>
        <div v-if="published.data.value" class="detail-body">生效于 {{ time(published.data.value.publishedAt) }} · v{{ newSnapshot.version }} <RouterLink class="link" :to="{query:{tab:'baselines',asset:String(current.assetId)}}">资产版本历史</RouterLink></div>
        <GovernanceReview v-if="shownRound" :change="current" :round="shownRound" @eligible="eligible=$event" />
        <div class="tabs" aria-label="工单材料"><button v-for="item in detailTabs" :key="item.key" :aria-pressed="detailTab === item.key" @click="detailTab = item.key">{{ item.name }}</button><select v-if="Array.isArray(current.rounds) && current.rounds.length > 1" v-model="round" class="filter-end" aria-label="历史评审轮次"><option value="">当前轮次</option><option v-for="item in current.rounds" :key="item.round" :value="String(item.round)">第 {{ item.round }} 轮</option></select></div>
        <div class="detail-body"><template v-if="detailTab === 'diff'">
          <template v-if="isData(newSnapshot.attributes)">
            <ErEditor v-if="newSnapshot.attributes.er" :key="round" :model-value="newSnapshot.attributes" readonly />
            <BpmnEditor v-if="newSnapshot.attributes.flow" :key="round" :model-value="newSnapshot.attributes" readonly />
          </template>
          <GovernanceDiff :before="oldSnapshot" :after="newSnapshot" /><details v-if="Object.keys(newSnapshot).length" class="expand-record"><summary>冻结快照</summary><RecordData :value="newSnapshot" /></details></template>
        <template v-else-if="detailTab === 'validation'"><RecordData v-if="shownRound?.validation" :value="shownRound.validation" /><p v-else class="muted">暂无合规报告。</p></template>
        <template v-else-if="detailTab === 'impact'"><RecordData v-if="shownRound?.impact" :value="shownRound.impact" /><p v-else class="muted">暂无影响报告。</p></template>
        <template v-else><RecordData v-if="shownRound?.review" :value="shownRound.review" /><p v-else class="muted">此轮暂无评审决定。</p></template>
        <p v-if="actionError && !decision" class="feedback danger" role="alert">{{ actionError }}</p><p v-if="actionMessage" class="feedback success" role="status">{{ actionMessage }}</p>
        <div v-if="canDecide" class="button-row detail-buttons"><button class="button" @click="decision = 'RETURN'; actionError = ''">退回修改</button><button class="button primary" @click="decision = 'APPROVE'; actionError = ''"><Check :size="17" />通过评审</button></div></div>
      </div></ResourceState>
    </section>
  </template>
  <template v-else>
    <section v-if="!baselineId" class="panel"><div class="panel-heading"><div><h2>{{ assetFilter ? '资产历史基线' : '历史基线' }}</h2><p>查看当前生效与历史快照，追溯版本及来源工单。</p></div><button class="button icon-button" aria-label="刷新基线" :disabled="baselines.busy.value || assetHistory.busy.value" @click="loadBaselines"><RefreshCw :size="16" /></button></div><div class="filter"><div class="search"><Search :size="16"/><input v-model="search" aria-label="搜索历史基线" placeholder="搜索基线编号、名称或状态"></div><RouterLink v-if="assetFilter" class="button" to="/governance?tab=baselines">查看全部基线</RouterLink></div><ResourceState :busy="baselines.busy.value || assetHistory.busy.value" :error="baselines.error.value || assetHistory.error.value" :empty="!baselineRows.length" message="暂无符合条件的基线" @retry="loadBaselines"><div class="table-scroll"><table><thead><tr><th>基线名称 / 编号</th><th>状态</th><th>{{ assetFilter?'资产版本':'资产版本数' }}</th><th>发布时间</th><th>操作</th></tr></thead><tbody><tr v-for="row in baselineRows" :key="row.id"><td><button class="link row-name" @click="openBaseline(row.id)">{{ row.name || row.code || row.id }}</button><small>{{ row.code }} · {{ sources.get(String(row.id))?.author || '—' }} · {{ sources.get(String(row.id))?.reason || '无关联变更说明' }}</small><button v-if="assetFilter && row.assetVersion" class="link" @click="inspect({id:assetFilter,version:row.assetVersion})">预览 v{{ row.assetVersion }}</button></td><td><Status :value="row.status || row.state" /></td><td>{{ row.assetVersion ?? row.assetCount ?? row.assets?.length ?? '—' }}</td><td>{{ time(row.publishedAt || row.effectiveAt || row.createdAt) }}</td><td><button class="link" @click="openBaseline(row.id)">查看</button></td></tr></tbody></table></div></ResourceState></section>
    <section v-else class="panel"><div class="panel-heading"><RouterLink :to="{ query: { tab: mode, asset: assetFilter || undefined } }" class="link"><ArrowLeft :size="15" />返回历史基线</RouterLink><button class="button icon-button" aria-label="刷新基线详情" :disabled="baseline.busy.value" @click="loadBaseline"><RefreshCw :size="16" /></button></div><ResourceState :busy="baseline.busy.value" :error="baseline.error.value" @retry="loadBaseline"><div v-if="currentBaseline">
      <div class="detail-body change-summary"><div class="detail-meta"><Status :value="currentBaseline.status || currentBaseline.state" /><span>{{ currentBaseline.code }}</span><span>生效于 {{ time(currentBaseline.publishedAt || currentBaseline.effectiveAt || currentBaseline.createdAt) }}</span></div><h2>{{ currentBaseline.name || currentBaseline.code || currentBaseline.id }}</h2><div class="button-row"><RouterLink v-if="currentBaseline.changeId" class="link" :to="{ query: { change: String(currentBaseline.changeId) } }">来源工单<ArrowRight :size="14" /></RouterLink><button v-if="currentBaseline.previousId || currentBaseline.predecessorId" class="button" @click="other = String(currentBaseline.previousId || currentBaseline.predecessorId)"><GitCompareArrows :size="16" />与前序基线比较</button></div></div>
      <div class="detail-body"><p v-if="actionError" class="feedback danger" role="alert">{{ actionError }}</p><h3 v-if="mode !== 'compare'">资产版本清单</h3><template v-if="mode !== 'compare'"><div v-if="baselineAssets.length" class="table-scroll"><table><thead><tr><th>资产 / 编码</th><th>架构域</th><th>版本</th><th v-if="canRestore">操作</th></tr></thead><tbody><tr v-for="asset in baselineAssets" :key="asset.id"><td>{{ asset.name }}<small>{{ asset.code }}</small></td><td>{{ label(asset.domain) }}</td><td><button class="link" @click="inspect(asset)">预览 v{{ asset.version }}</button><small><RouterLink class="link" :to="{query:{tab:'baselines',asset:asset.id}}">版本历史</RouterLink></small></td><td v-if="canRestore"><button v-if="currentBaseline.status!=='ACTIVE'" class="link" :disabled="actionBusy" @click="restore(asset)">申请回滚至此版本</button></td></tr></tbody></table></div><p v-else class="muted">暂无可展示的资产版本。</p></template>
      <div v-if="mode !== 'restore'" class="compare-control"><label class="field"><span>选择对照基线</span><select v-model="other"><option value="">请选择</option><option v-for="item in baselines.data.value.filter(row => !sameId(row.id, baselineId))" :key="item.id" :value="String(item.id)">{{ item.code || item.id }} · {{ item.name }}</option></select></label></div>
      <ResourceState v-if="other" :busy="comparison.busy.value" :error="comparison.error.value" :empty="!baselineDiff.length && !edgeDiff.length" message="两份快照中没有可见差异" @retry="loadComparison"><h3>快照差异 · {{ comparison.data.value?.code }} → {{ currentBaseline.code }}</h3>
      <GovernanceDiff v-for="row in baselineDiff" :key="row.id" :title="row.after?.name || row.before?.name" :before="{...row.before,relations:comparison.data.value?.before[row.id] || []}" :after="{...row.after,relations:comparison.data.value?.after[row.id] || []}" /><div v-if="baselineDiff.length" class="table-scroll"><table><thead><tr><th>资产</th><th>对照版本</th><th>所选版本</th><th>变动</th></tr></thead><tbody><tr v-for="row in baselineDiff" :key="row.id"><td>{{ row.after?.name || row.before?.name }}</td><td>{{ row.before?.version ?? '—' }}</td><td>{{ row.after?.version ?? '—' }}</td><td>{{ row.before && row.after ? '更新' : row.after ? '新增' : '移除' }}</td></tr></tbody></table></div><ul v-if="edgeDiff.length" class="compact-list"><li v-for="row in edgeDiff" :key="row.id"><span>{{ baselineAssetName(row.edge.sourceId) }} → {{ baselineAssetName(row.edge.targetId) }} · {{ label(row.edge.type) }}</span><strong>{{ row.addition ? '新增关系' : '移除关系' }}</strong></li></ul></ResourceState>
      </div></div></ResourceState></section>
  </template>
  <el-dialog v-model="preview" title="历史版本快照" class="workspace-dialog"><p v-if="versions.error.value" role="alert">{{ versions.error.value }}</p><p v-else-if="versions.busy.value">正在读取快照…</p><RecordData v-else :value="versions.data.value" /></el-dialog>
  <el-dialog :model-value="!!decision" :title="decision === 'RETURN' ? '退回变更' : '通过评审'" class="workspace-dialog" :close-on-click-modal="false" :close-on-press-escape="!actionBusy" :show-close="!actionBusy" @update:model-value="!$event && (decision = '')"><form @submit.prevent="decide"><p v-if="actionError" class="feedback danger" role="alert">{{ actionError }}</p><label class="field"><span>{{ decision === 'RETURN' ? '退回意见（必填）' : '评审意见（必填）' }}</span><textarea v-model="comment" rows="4" maxlength="2000" required></textarea></label><div class="dialog-actions"><button type="button" class="button" :disabled="actionBusy" @click="decision = ''">取消</button><button class="button primary" :disabled="actionBusy">{{ actionBusy ? '正在保存…' : '确认决定' }}</button></div></form></el-dialog>
</template>
