<script setup lang="ts">
import { computed, onUnmounted, ref, shallowRef, watch } from 'vue'
import { Check, ChevronDown } from 'lucide-vue-next'
import { api, errorText, list, loadGraph, user, type Asset, type GraphData, type RecordRow } from './api'
import BusinessMap from './BusinessMap.vue'
import CapabilityModel from './CapabilityModel.vue'
import BusinessObjectModel from './BusinessObjectModel.vue'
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
import ModelSelect from './ModelSelect.vue'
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
const marketCategory = ref('')
const marketCategoryOpen = ref(false)
const marketCategoryOptions = [
  { value: '客户', color: '#4f7fb2', ring: 'rgba(79, 127, 178, 0.15)' },
  { value: '渠道', color: '#b58546', ring: 'rgba(181, 133, 70, 0.15)' },
  { value: '合作方', color: '#4d8b7e', ring: 'rgba(77, 139, 126, 0.15)' },
  { value: '', color: '#94a5b7', ring: 'rgba(148, 165, 183, 0.16)' },
]
const baselineSelectOptions = computed(() => [
  { value: '', label: '当前生效基线' },
  ...history.value.map((b) => ({ value: String(b.id), label: `${b.code || b.id} · ${b.name}（只读）` })),
])
function chooseMarketCategory(value: string) {
  marketCategory.value = value
  marketCategoryOpen.value = false
}
function onMarketCategoryFocusout(event: FocusEvent) {
  const host = event.currentTarget as HTMLElement
  if (!host.contains(event.relatedTarget as Node | null)) marketCategoryOpen.value = false
}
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
    <div class="button-row studio-top" :class="{ 'is-market': tab === 'market' }">
      <h1>{{ title }}</h1>
      <div v-if="tab === 'market'" class="market-category-picker" @focusout="onMarketCategoryFocusout" @keydown.esc.stop="marketCategoryOpen = false">
        <div class="market-category-control" :data-category="marketCategory || 'all'">
          <button
            type="button"
            class="market-category-select"
            :class="{ 'is-open': marketCategoryOpen }"
            aria-haspopup="listbox"
            :aria-expanded="marketCategoryOpen"
            aria-label="按市场分类筛选目录和CPC树形图"
            @click="marketCategoryOpen = !marketCategoryOpen"
          >
            <i class="market-category-dot" aria-hidden="true"></i>
            <span>{{ marketCategory || '全选' }}</span>
          </button>
          <ChevronDown class="market-category-chevron" :class="{ 'is-open': marketCategoryOpen }" :size="15" aria-hidden="true" />
          <Transition name="market-category-menu">
            <div v-if="marketCategoryOpen" class="market-category-menu" role="listbox" aria-label="选择市场分类">
              <button
                v-for="option in marketCategoryOptions"
                :key="option.value || 'all'"
                type="button"
                class="market-category-option"
                :class="{ 'is-selected': marketCategory === option.value }"
                role="option"
                :aria-selected="marketCategory === option.value"
                @click="chooseMarketCategory(option.value)"
              >
                <i class="market-category-option-dot" :style="{ background: option.color, boxShadow: `0 0 0 3px ${option.ring}` }" aria-hidden="true"></i>
                <span>{{ option.value || '全选' }}</span>
                <Check v-if="marketCategory === option.value" class="market-category-option-check" :size="14" aria-hidden="true" />
              </button>
            </div>
          </Transition>
        </div>
      </div>
      <slot name="actions" />
      <ModelSelect v-if="history.length && !ledger" v-model="baseline" class="baseline-select" :options="baselineSelectOptions" aria-label="切换基线" />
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
      :market-category="marketCategory"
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
    <template v-else-if="tab === 'entity'">
      <Transition name="model-view-swap" mode="out-in">
        <KeepAlive include="CrudMatrix">
          <CrudMatrix
            v-if="view === 'crud'"
            :baseline="baseline"
            :historical="!!baseline"
            :refresh-key="entityRefresh"
          >
            <template #subnav><slot name="subnav" /></template>
          </CrudMatrix>
          <EntityModel
            v-else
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
        </KeepAlive>
      </Transition>
    </template>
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
.studio-top.is-market h1 { margin-right: 0; }
.market-category-picker { display: inline-flex; align-items: center; margin: 0 auto 0 6px; }
.market-category-control { position: relative; display: inline-flex; align-items: center; }
.market-category-dot { position: absolute; left: 11px; z-index: 1; width: 6px; height: 6px; border-radius: 50%; pointer-events: none; background: #94a5b7; box-shadow: 0 0 0 3px rgba(148, 165, 183, 0.14); }
.market-category-control[data-category='客户'] .market-category-dot { background: #4f7fb2; box-shadow: 0 0 0 3px rgba(79, 127, 178, 0.14); }
.market-category-control[data-category='渠道'] .market-category-dot { background: #b58546; box-shadow: 0 0 0 3px rgba(181, 133, 70, 0.14); }
.market-category-control[data-category='合作方'] .market-category-dot { background: #4d8b7e; box-shadow: 0 0 0 3px rgba(77, 139, 126, 0.14); }
.market-category-chevron { position: absolute; right: 10px; color: #7b91a7; pointer-events: none; transition: color 0.16s ease, transform 0.18s cubic-bezier(0.2, 0.75, 0.25, 1); }
.market-category-control:hover .market-category-chevron { color: #375f89; }
.market-category-chevron.is-open { color: #315d89; transform: rotate(180deg); }
.market-category-select {
  width: 116px;
  max-width: 180px;
  display: inline-flex;
  align-items: center;
  height: 36px;
  padding: 0 31px 0 27px;
  appearance: none;
  -webkit-appearance: none;
  border: 1px solid #d3dfeb;
  border-radius: 10px;
  background: linear-gradient(180deg, #ffffff 0%, #f5f8fc 100%);
  box-shadow: 0 1px 2px rgba(34, 58, 86, 0.06), 0 3px 10px rgba(34, 58, 86, 0.05), inset 0 1px 0 rgba(255, 255, 255, 0.95);
  color: #294560;
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.01em;
  text-align: left;
  white-space: nowrap;
  cursor: pointer;
  transition: border-color 0.16s ease, box-shadow 0.16s ease, background 0.16s ease;
}
.market-category-select:hover { border-color: #b9cddf; background: #fff; box-shadow: 0 2px 5px rgba(34, 58, 86, 0.07), 0 5px 14px rgba(34, 58, 86, 0.07), inset 0 1px 0 rgba(255, 255, 255, 0.95); }
.market-category-select:focus-visible { outline: 0; border-color: #94b4d3; background: #fff; box-shadow: 0 0 0 3px rgba(79, 123, 181, 0.13), 0 4px 12px rgba(34, 58, 86, 0.07); }
.market-category-select.is-open { border-color: #9ebbd8; background: linear-gradient(180deg, #ffffff 0%, #f1f7fd 100%); box-shadow: 0 0 0 3px rgba(79, 123, 181, 0.1), 0 4px 12px rgba(34, 58, 86, 0.08); }
.market-category-menu {
  position: absolute;
  top: calc(100% + 7px);
  left: 0;
  z-index: 40;
  width: 100%;
  min-width: 0;
  box-sizing: border-box;
  display: grid;
  gap: 2px;
  padding: 6px;
  border: 1px solid #dbe6f0;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.98);
  box-shadow: 0 14px 34px rgba(31, 55, 82, 0.16), 0 3px 9px rgba(31, 55, 82, 0.08);
  backdrop-filter: blur(10px);
}
.market-category-option { width: 100%; display: flex; align-items: center; gap: 9px; min-height: 33px; padding: 0 8px 0 11px; border: 0; border-radius: 8px; background: transparent; color: #38526d; font: inherit; font-size: 12.5px; text-align: left; cursor: pointer; transition: background-color 0.14s ease, color 0.14s ease; }
.market-category-option > span { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.market-category-option:hover, .market-category-option:focus-visible { background: #f1f6fb; color: #214964; outline: none; }
.market-category-option.is-selected { background: linear-gradient(90deg, #e9f3fb, #f4f9fe); color: #214c73; font-weight: 600; }
.market-category-option-dot { flex: none; width: 7px; height: 7px; border-radius: 50%; }
.market-category-option-check { margin-left: auto; color: #3c74a6; }
.market-category-menu-enter-active, .market-category-menu-leave-active { transition: opacity 0.15s ease, transform 0.15s cubic-bezier(0.2, 0.75, 0.25, 1); }
.market-category-menu-enter-from, .market-category-menu-leave-to { opacity: 0; transform: translateY(-4px) scale(0.985); }
.studio-top { align-items: center; }
.studio-top :deep(.baseline-select) { width: auto; min-width: 150px; max-width: 320px; height: 34px; min-height: 34px; padding: 6px 28px 6px 10px; border: 1px solid var(--line); border-radius: var(--radius-controls); background: var(--surface); color: var(--ink); font: inherit; font-size: 13px; }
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
