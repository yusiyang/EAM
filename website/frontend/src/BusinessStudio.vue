<script setup lang="ts">
import { computed, onUnmounted, ref, shallowRef, watch } from 'vue'
import { api, errorText, list, loadGraph, user, type Asset, type GraphData, type RecordRow } from './api'
import BusinessMap from './BusinessMap.vue'
import CapabilityModel from './CapabilityModel.vue'
import BusinessObjectModel from './BusinessObjectModel.vue'
import DomainModel from './DomainModel.vue'
import EntityModel from './EntityModel.vue'
import MarketModel from './MarketModel.vue'
import ProductModel from './ProductModel.vue'
import ProcessModel from './ProcessModel.vue'
import RequirementModel from './RequirementModel.vue'
import BusinessLibrary from './BusinessLibrary.vue'
import BusinessCompare from './BusinessCompare.vue'
import BusinessMaturity from './BusinessMaturity.vue'
import CrudMatrix from './CrudMatrix.vue'
import GovernanceAnalysis from './pages/GovernanceAnalysis.vue'
import RiskWorkbench from './pages/RiskWorkbench.vue'
import FeatureView from './FeatureView.vue'
import Operations from './Operations.vue'
const props = defineProps<{ tab: string; title: string; types: string[]; relations: boolean; view?: string }>()
const graph = shallowRef<GraphData>({ nodes: [], edges: [] })
const busy = ref(false),
  error = ref(''),
  baseline = ref(''),
  history = ref<RecordRow[]>([]),
  risks = ref<RecordRow[]>([])
const editor = computed(() => !baseline.value && ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const ledger = ref(false)
const processRefresh = ref(0)
const objectRefresh = ref(0)
const entityRefresh = ref(0)
const capabilityRefresh = ref(0)
const requirementRefresh = ref(0)
let ticket = 0
let pending: AbortController | undefined
const historyRequest = new AbortController()
const openedLedger = ref(false)
onUnmounted(() => {
  ticket++
  pending?.abort()
  historyRequest.abort()
})
async function readRisks(signal: AbortSignal) {
  const rows: RecordRow[] = []
  for (;;) {
    const page = list(await api<RecordRow[]>(`/operations/risks?limit=500&offset=${rows.length}`, { signal }))
    rows.push(...page)
    if (page.length < 500) return rows
  }
}
// 市场 / 产品页签仅需本类型资产，避免为整张业务架构图传输全量节点
async function loadAssetGraph(signal: AbortSignal): Promise<GraphData> {
  const nodes: Asset[] = []
  for (let page = 1; ; page++) {
    const result = await api<{ items: Asset[]; total: number }>(
      `/modeling/assets?domain=BUSINESS&types=${encodeURIComponent(props.types.join(','))}&page=${page}&pageSize=200`,
      { signal, timeout: 90000 },
    )
    nodes.push(...result.items)
    if (!result.items.length || nodes.length >= result.total) break
  }
  return { nodes, edges: [] }
}
async function load(refresh = true) {
  if (props.tab === 'capability') {
    // 能力模型自行读取能力/需求专用空间，不再为 166 条能力装载整个业务图谱。
    busy.value = false
    error.value = ''
    if (refresh) capabilityRefresh.value += 1
    return
  }
  if (props.tab === 'requirements') {
    // 高阶需求使用能力规划专用读取空间（需求 + 关联能力 + 领域），不再走通用资产表。
    busy.value = false
    error.value = ''
    if (refresh) requirementRefresh.value += 1
    return
  }
  // 流程模型按领域/资产按需加载，不再请求全量业务图谱（曾约 20MB）
  if (props.tab === 'process') {
    busy.value = false
    error.value = ''
    if (refresh) processRefresh.value++
    return
  }
  if (props.tab === 'object') {
    // 业务对象模块自行分阶段加载：先读取对象清单渲染页面，再补充实体关联，避免进入时整页等待。
    busy.value = false
    error.value = ''
    if (refresh) objectRefresh.value += 1
    return
  }
  if (props.tab === 'entity') {
    // 实体模型自行按页签分阶段加载：实体清单 → 实体关系；CRUD 页签使用单独的轻量任务空间。
    busy.value = false
    error.value = ''
    if (refresh) entityRefresh.value += 1
    return
  }
  const id = ++ticket
  pending?.abort()
  pending = new AbortController()
  busy.value = true
  error.value = ''
  try {
    const params = new URLSearchParams({ businessView: props.tab })
    if (baseline.value) params.set('baselineId', baseline.value)
    if (props.tab === 'product') params.set('productTree', 'true')
    const { signal } = pending
    const assetGraph = (props.tab === 'market' || props.tab === 'product') && !baseline.value
    const [data, all] = await Promise.all([
      assetGraph ? loadAssetGraph(signal) : loadGraph(params.toString(), { signal, refresh }),
      props.tab === 'issues' ? readRisks(signal) : undefined,
    ])
    if (ticket !== id) return
    graph.value = data
    if (all) {
      const ids = new Set(data.nodes.map(a => String(a.id)))
      risks.value = all.filter((r) => ids.has(String(r.data?.assetId)) || r.data?.domain === 'BUSINESS')
    }
  } catch (e) {
    if (ticket === id) error.value = errorText(e)
  } finally {
    if (ticket === id) busy.value = false
  }
}
const historyError = ref('')
if (props.types.length || props.tab === 'maturity')
  api<RecordRow[]>('/governance/baselines', { signal: historyRequest.signal })
    .then((rows) => (history.value = list(rows)))
    .catch((e) => (historyError.value = errorText(e)))
watch([baseline, () => props.tab], () => {
  ledger.value = false
  void load(false)
}, { immediate: true })
</script>
<template>
  <section class="studio">
    <div class="button-row studio-top">
      <h1>{{ title }}</h1>
      <slot name="actions" />
      <select v-if="history.length && !ledger" v-model="baseline" aria-label="切换基线">
        <option value="">当前生效基线</option>
        <option v-for="b in history" :key="b.id" :value="String(b.id)">
          {{ b.code || b.id }} · {{ b.name }}（只读）
        </option>
      </select>
      <button v-if="types.length && !baseline" class="button" @click="ledger = !ledger">
        {{ ledger ? `返回${title}` : '资产分页与版本历史' }}
      </button>
      <button v-if="!ledger" class="button" :disabled="busy" @click="load()">刷新</button>
    </div>
    <small v-if="historyError" class="muted">历史基线不可用 · {{ historyError }}</small>
    <FeatureView v-if="ledger" title="资产分页与版本历史" domain="BUSINESS" :types="types" :new-type="types[0]" graph diff />
    <p v-else-if="busy" role="status">正在读取业务架构…</p>
    <p v-else-if="error" role="alert" class="inline-error">{{ error }}</p>
    <template v-else-if="tab === 'issues'">
      <!-- GovernanceAnalysis treats exactly 100 records as an unfiltered first page. -->
      <RiskWorkbench v-if="risks.length === 100" :records="risks" :assets="graph.nodes" @changed="load" />
      <GovernanceAnalysis v-else mode="risks" :records="risks" :changes="[]" :assets="graph.nodes" @changed="load" />
      <details @toggle="openedLedger = true">
        <summary>风险登记与原始台账（全部架构域）</summary>
        <Operations v-if="openedLedger" collection="risks" @changed="load()" />
      </details>
    </template>
    <BusinessLibrary
      v-else-if="tab === 'templates' || tab === 'scenarios'"
      :graph="graph"
      :scenario="tab === 'scenarios'"
      :editor="editor"
    />
    <BusinessCompare
      v-else-if="tab === 'compare'"
      :assets="graph.nodes.filter((a) => a.type === 'PROCESS')"
      :historical="!!baseline"
      :editor="editor"
    />
    <template v-else-if="tab === 'maturity'"
      ><BusinessMaturity :graph="graph" />
      <details v-if="!baseline" @toggle="openedLedger = true">
        <summary>评估记录与执行</summary>
        <Operations v-if="openedLedger" collection="business-assessments" /></details
    ></template>
    <CapabilityModel
      v-else-if="tab === 'capability'"
      :editor="editor"
      :historical="!!baseline"
      :baseline="baseline"
      :refresh-key="capabilityRefresh"
    />
    <RequirementModel
      v-else-if="tab === 'requirements'"
      :editor="editor"
      :historical="!!baseline"
      :baseline="baseline"
      :refresh-key="requirementRefresh"
    />
    <MarketModel
      v-else-if="tab === 'market'"
      :graph="graph"
      :types="types"
      :editor="editor"
      :historical="!!baseline"
    />
    <ProductModel
      v-else-if="tab === 'product'"
      :graph="graph"
      :types="types"
      :editor="editor"
      :historical="!!baseline"
    />
    <ProcessModel
      v-else-if="tab === 'process' && view === 'workbench'"
      :baseline="baseline"
      :editor="editor"
      :historical="!!baseline"
      :refresh-key="processRefresh"
    />
    <DomainModel
      v-else-if="tab === 'process'"
      :baseline="baseline"
      :editor="editor"
      :historical="!!baseline"
      :refresh-key="processRefresh"
    />
    <BusinessObjectModel
      v-else-if="tab === 'object'"
      :key="tab"
      :types="types"
      :editor="editor"
      :historical="!!baseline"
      :baseline="baseline"
      :refresh-key="objectRefresh"
    />
    <CrudMatrix
      v-else-if="tab === 'entity' && view === 'crud'"
      :baseline="baseline"
      :historical="!!baseline"
      :refresh-key="entityRefresh"
    >
      <template #subnav><slot name="subnav" /></template>
    </CrudMatrix>
    <EntityModel
      v-else-if="tab === 'entity'"
      :key="tab"
      :view="view === 'relations' ? 'relations' : 'ledger'"
      :types="types"
      :editor="editor"
      :historical="!!baseline"
      :baseline="baseline"
      :refresh-key="entityRefresh"
    >
      <template #subnav><slot name="subnav" /></template>
    </EntityModel>
    <BusinessMap
      v-else
      :key="tab"
      :graph="graph"
      :types="types"
      :editor="editor"
      :historical="!!baseline"
      :relations="relations"
    />
  </section>
</template>
<style scoped>
.studio {
  display: grid;
  gap: 14px;
  grid-template-columns: minmax(0, 1fr);
}
h1 { margin-right: auto; }
.studio-top { align-items: center; }
.studio > .button-row { justify-content: flex-end; }
select {
  width: auto;
  max-width: 320px;
}
summary {
  cursor: pointer;
  color: var(--action);
  padding: 12px;
}
</style>
