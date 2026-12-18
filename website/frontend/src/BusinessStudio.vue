<script setup lang="ts">
import { computed, onUnmounted, ref, shallowRef, watch } from 'vue'
import { api, errorText, list, loadGraph, user, type GraphData, type RecordRow } from './api'
import BusinessMap from './BusinessMap.vue'
import MarketModel from './MarketModel.vue'
import BusinessLibrary from './BusinessLibrary.vue'
import BusinessCompare from './BusinessCompare.vue'
import BusinessMaturity from './BusinessMaturity.vue'
import GovernanceAnalysis from './pages/GovernanceAnalysis.vue'
import RiskWorkbench from './pages/RiskWorkbench.vue'
import FeatureView from './FeatureView.vue'
import Operations from './Operations.vue'
const props = defineProps<{ tab: string; title: string; types: string[]; relations: boolean }>()
const graph = shallowRef<GraphData>({ nodes: [], edges: [] })
const busy = ref(false),
  error = ref(''),
  baseline = ref(''),
  history = ref<RecordRow[]>([]),
  risks = ref<RecordRow[]>([])
const editor = computed(() => !baseline.value && ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const ledger = ref(false)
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
async function load(refresh = true) {
  const id = ++ticket
  pending?.abort()
  pending = new AbortController()
  busy.value = true
  error.value = ''
  try {
    const params = new URLSearchParams({ businessView: props.tab })
    if (baseline.value) params.set('baselineId', baseline.value)
    if (props.tab === 'product') params.set('productTree', 'true')
    if (props.tab === 'process' && !baseline.value) params.set('processTree', 'true')
    const { signal } = pending
    const [data, all] = await Promise.all([
      loadGraph(params.toString(), { signal, refresh }),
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
    <div class="button-row">
      <h1 v-if="tab !== 'entity'">{{ title }}</h1>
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
    <MarketModel
      v-else-if="tab === 'market'"
      :graph="graph"
      :types="types"
      :editor="editor"
      :historical="!!baseline"
    />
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
