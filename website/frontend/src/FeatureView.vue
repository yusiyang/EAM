<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import ErEditor from './ErEditor.vue'
import { user } from './api'
import { Download, History, Plus, RefreshCw, Search } from 'lucide-vue-next'
import { api, errorText, exportReport, getList, sameId, segment, type Asset, type Domain } from './api'
import { assetFields, fieldLabels, type Collection } from './fields'
import { domainLabels, differences, label, matches, text, time, useResource } from './ui'
import Operations from './Operations.vue'
import RecordData from './RecordData.vue'
import ResourceState from './ResourceState.vue'
import Status from './Status.vue'
import BpmnEditor from './BpmnEditor.vue'
import Pagination from './Pagination.vue'
import PdsSection from './PdsSection.vue'
import RelationPanel from './RelationPanel.vue'
import ProcessFlowViewer from './ProcessFlowViewer.vue'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'

interface VersionRow { version: number; name: string; status: string; createdAt: string }

const props = withDefaults(defineProps<{
  title: string
  pageTitle?: boolean
  description?: string
  domain: Domain
  types?: string[]
  collections?: Collection[]
  graph?: boolean
  diff?: boolean
  newType?: string
}>(), { description: '', types: () => [], collections: () => [], graph: false, diff: false, newType: '' })

const route = useRoute()
const canEdit = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const diffDone = ref(false)
const assets = useResource<{ items: Asset[]; total: number }>({ items: [], total: 0 })
const page = ref(1), pageSize = ref(50), total = ref(0), searchTimer = ref<number | undefined>()
const availableTypes = ref<string[]>([])
const detail = useResource<Asset | null>(null)
const versions = useResource<VersionRow[]>([])
const processDiagrams = useResource<any[]>([])
const manualProcessExpanded = ref(false)
const showSourceFlow = ref(false)
import { hasFlow } from './businessModel'
import { importedFlow } from './bpmnLayout'
const processBpmnFlow = computed(() => importedFlow(processDiagrams.data.value))
const processFlowModel = computed(() => {
  const attrs = model.value?.attributes || {}
  const flow = hasFlow(attrs.flow) ? attrs.flow : processBpmnFlow.value
  return flow ? { ...attrs, flow } : attrs
})
const search = ref(typeof route.query.keyword === 'string' ? route.query.keyword : ''), type = ref(''), selected = ref('')
const diffAsset = ref(''), diffA = ref(''), diffB = ref(''), diffRows = ref<{ key: string; before: unknown; after: unknown }[]>([])
const diffBusy = ref(false), diffError = ref('')
const ddlOpen = ref(false), ddlSql = ref(''), ddlDialect = ref('postgresql'), ddlBusy = ref(false), ddlError = ref('')
const activeCollection = ref(0)
const versionsForDiff = ref<VersionRow[]>([])

const filtered = computed(() => assets.data.value.items || [])
const types = computed(() => availableTypes.value.length ? availableTypes.value : props.types)
const typeSelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '全部类型' },
  ...types.value.map((item) => ({ value: item, label: label(item) })),
])
const diffAssetOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '选择资产' },
  ...filtered.value.map((asset) => ({ value: String(asset.id), label: asset.name })),
])
const diffVersionOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '选择版本' },
  ...versionsForDiff.value.map((row) => ({ value: String(row.version), label: `v${row.version}` })),
])
const ddlDialectOptions: ModelSelectOption[] = [
  { value: 'postgresql', label: 'PostgreSQL' },
  { value: 'mysql', label: 'MySQL' },
]
function pickDdlDialect(value: string | number | boolean) {
  ddlDialect.value = String(value)
  openDdl()
}
const model = computed(() => detail.data.value)
const fields = computed(() => fieldLabels(assetFields(model.value?.domain ?? props.domain, model.value?.type ?? '', model.value?.attributes)))
const pds = computed(() => {
  const asset = model.value
  if (!asset) return null
  const labels = fields.value
  const keys = ['purpose', 'pds', 'definition', 'scope']
  if (!keys.some((key) => key in labels)) return null
  const attributes = asset.attributes || {}
  const purposeKey = 'purpose' in labels ? 'purpose' : 'pds'
  return {
    purpose: text(attributes.purpose ?? attributes.pds),
    definition: text(attributes.definition),
    scope: text(attributes.scope),
    purposeLabel: labels[purposeKey] || '目的',
    definitionLabel: labels.definition || '定义',
    scopeLabel: labels.scope || '范围',
  }
})
const newLink = computed(() => ({ path: '/modeling', query: { new: '1', domain: props.domain, ...(props.newType ? { type: props.newType } : {}) } }))

async function load() {
  selected.value = ''; diffAsset.value = ''
  detail.clear(); versions.clear()
  if (props.types.length) await loadPaged()
  if (typeof route.query.asset === 'string' && route.query.asset) {
    try { const asset = await api<Asset>(`/modeling/assets/${segment(route.query.asset)}`); await select(asset) } catch { /* keep list visible for inaccessible deep links */ }
  }
}
async function loadPaged() {
  await assets.load(async () => {
    const params = new URLSearchParams({ domain: props.domain, page: String(page.value), pageSize: String(pageSize.value) })
    if (props.types.length) params.set('types', props.types.join(','))
    if (search.value.trim()) params.set('keyword', search.value.trim())
    if (type.value) params.set('type', type.value)
    const result = await api<{ items: Asset[]; total: number; types?: string[] }>(`/modeling/assets?${params}`)
    total.value = result.total
    availableTypes.value = result.types || []
    return result
  })
}
watch([search, type], () => {
  window.clearTimeout(searchTimer.value)
  searchTimer.value = window.setTimeout(() => { page.value = 1; void loadPaged() }, 250)
})
watch(() => route.query.keyword, (value) => {
  if (typeof value === 'string' && value !== search.value) search.value = value
})
void load()
watch([diffA, diffB], () => { diffRows.value = []; diffDone.value = false; diffError.value = '' })
watch(diffAsset, async value => {
  diffA.value = ''; diffB.value = ''; versionsForDiff.value = []; diffError.value = ''
  if (!value) return
  try {
    const rows = await getList<VersionRow>(`/modeling/assets/${segment(value)}/versions`)
    if (value === diffAsset.value) versionsForDiff.value = rows
  } catch (error) { if (value === diffAsset.value) diffError.value = errorText(error) }
})
const operationsTitle = (collection: string) => ({ 'business-templates': '业务模板', 'business-scenarios': '场景架构包', 'business-assessments': '成熟度评估', 'app-migrations': '应用迁移', 'app-assessments': '应用评级', 'data-standards': '数据标准', 'data-quality': '数据质量', 'tech-compatibility': '兼容预检', 'tech-costs': '成本台账', 'tech-roadmaps': '技术路线', 'interface-incidents': '接口异常', 'integration-templates': '集成模板', 'cross-border': '跨区域治理' } as Record<string, string>)[collection] || collection
async function select(asset: Asset) {
  selected.value = String(asset.id)
  manualProcessExpanded.value = false
  showSourceFlow.value = false
  if (asset.type === 'PROCESS') void processDiagrams.load(() => api<any[]>(`/modeling/assets/${segment(asset.id)}/process-diagrams`))
  else processDiagrams.clear()
  await Promise.all([
    detail.load(() => api(`/modeling/assets/${segment(asset.id)}`)),
    versions.load(() => getList(`/modeling/assets/${segment(asset.id)}/versions`)),
  ])
}
async function exportAssets() { try { await exportReport('assets') } catch { /* handled by the export panel */ } }
async function openDdl() {
  if (!selected.value) return
  ddlOpen.value = true; ddlBusy.value = true; ddlError.value = ''; ddlSql.value = ''
  try {
    const response = await fetch(`/api/v1/data/assets/${segment(selected.value)}/ddl?dialect=${ddlDialect.value}`, { headers: { Authorization: `Bearer ${sessionStorage.getItem('eam.session')}` } })
    if (!response.ok) throw new Error(`生成失败（${response.status}）`)
    ddlSql.value = await response.text()
  } catch (failure) { ddlError.value = failure instanceof Error ? failure.message : '生成失败' } finally { ddlBusy.value = false }
}
function downloadDdl() {
  const blob = new Blob([ddlSql.value], { type: 'text/plain;charset=utf-8' })
  const url = URL.createObjectURL(blob); const link = document.createElement('a'); link.href = url; link.download = `${model.value?.code || 'model'}-${ddlDialect.value}.sql`; link.click(); URL.revokeObjectURL(url)
}
async function runDiff() {
  diffBusy.value = true; diffError.value = ''; diffRows.value = []
  try {
    const [a, b] = await Promise.all([
      api<{ asset: Asset; relations: { targetId: string; type: string }[] }>(`/modeling/assets/${segment(diffAsset.value)}/versions/${diffA.value}`),
      api<{ asset: Asset; relations: { targetId: string; type: string }[] }>(`/modeling/assets/${segment(diffAsset.value)}/versions/${diffB.value}`),
    ])
    diffRows.value = differences(a.asset.attributes ?? {}, b.asset.attributes ?? {})
    if (a.asset.name !== b.asset.name) diffRows.value.unshift({ key: '资产名称', before: a.asset.name, after: b.asset.name })
    diffDone.value = true
    const key = (relation: { targetId: string; type: string }) => `${relation.type}→${relation.targetId}`
    const before = new Map<string, { targetId: string; type: string }>((a.relations ?? []).map((relation: { targetId: string; type: string }) => [key(relation), relation] as [string, { targetId: string; type: string }]))
    const after = new Map<string, { targetId: string; type: string }>((b.relations ?? []).map((relation: { targetId: string; type: string }) => [key(relation), relation] as [string, { targetId: string; type: string }]))
    for (const [id, relation] of before) if (!after.has(id)) diffRows.value.push({ key: `关系 ${relation.type}`, before: id, after: '（已移除）' })
    for (const [id, relation] of after) if (!before.has(id)) diffRows.value.push({ key: `关系 ${relation.type}`, before: '（新增）', after: id })
  } catch (failure) { diffError.value = errorText(failure) } finally { diffBusy.value = false }
}
</script>

<template>
  <section class="feature-view">
    <header class="feature-head"><div><h1 v-if="pageTitle">{{ title }}</h1><h2 v-else>{{ title }}</h2><p v-if="description">{{ description }}</p></div><div class="button-row">
      <slot name="actions" />
      <button v-if="types.length" class="button" @click="exportAssets"><Download :size="16" />导出资产</button>
      <button class="button icon-button" aria-label="刷新" :disabled="assets.busy.value" @click="load"><RefreshCw :size="16" /></button>
    </div></header>

    <div v-if="types.length || selected" :class="{ 'asset-grid': types.length, 'has-detail': selected && types.length }">
      <section v-if="types.length" class="panel asset-ledger">
        <div class="filter">
          <div class="search"><Search :size="16" /><input v-model="search" aria-label="搜索资产" placeholder="搜索名称或编号"></div>
          <span class="fv-type-select"><ModelSelect variant="field" :model-value="type" :options="typeSelectOptions" aria-label="资产类型" @update:model-value="type = String($event)" /></span>
          <RouterLink v-if="types.length && canEdit" :to="newLink" class="button primary"><Plus :size="15" />新建{{ newType ? label(newType) : '资产' }}</RouterLink>
        </div>
        <ResourceState :busy="assets.busy.value" :error="assets.error.value" :empty="!filtered.length" message="暂无已生效资产" @retry="load">
          <div class="table-scroll"><table><thead><tr><th>资产名称 / 编码</th><th>类型</th><th>状态</th><th>版本</th><th></th></tr></thead><tbody><tr v-for="asset in filtered" :key="asset.id" class="clickable-row" :class="{ selected: sameId(asset.id, selected) }" @click="select(asset)"><td><button class="link row-name">{{ asset.name }}</button><small>{{ asset.code }}</small></td><td>{{ label(asset.type) }}</td><td><Status :value="asset.status" /></td><td>{{ asset.version }}</td><td><span class="muted">›</span></td></tr></tbody></table></div>
          <div class="table-foot">共 {{ total }} 项资产</div>
        </ResourceState>
        <Pagination v-if="types.length" :page="page" :page-size="pageSize" :total="total" @update:page="value => { page = value; loadPaged() }" @update:page-size="value => { pageSize = value; page = 1; loadPaged() }" />
      </section>
      <aside v-if="selected" class="panel asset-detail" aria-label="资产详情">
        <div class="panel-heading"><h2>资产详情</h2><button class="icon-button" aria-label="关闭" @click="selected = ''; detail.clear(); versions.clear(); processDiagrams.clear(); manualProcessExpanded = false; showSourceFlow = false">×</button></div>
        <ResourceState :busy="detail.busy.value" :error="detail.error.value" @retry="model && select(model)">
          <div v-if="model" class="detail-body">
            <div class="detail-meta"><Status :value="model.status" /><span>{{ label(model.type) }}</span></div>
            <h3>{{ model.name }}</h3><p class="muted">{{ model.code }} · 版本 {{ model.version }}</p>
            <PdsSection v-if="pds" v-bind="pds" compact />
            <RecordData :value="model.attributes" :fields="fields" :omit="['er','flow','purpose','pds','definition','scope']" />
            <template v-if="model.type === 'ENTITY' && model.attributes.er"><h4>实体关系图</h4><ErEditor :key="String(model.id)" :model-value="model.attributes" readonly /></template>
            <template v-if="model.type === 'PROCESS'">
              <h4>流程画布</h4>
              <ResourceState :busy="processDiagrams.busy.value" :error="processDiagrams.error.value" @retry="select(model)">
                <template v-if="processBpmnFlow || hasFlow(model.attributes.flow)">
                  <div class="process-manual">
                    <div class="process-manual-tools">
                      <span class="muted">{{ processBpmnFlow && !hasFlow(model.attributes.flow) ? '系统 BPMN 流程（由源资料自动解析转换）' : 'BPMN 流程画布' }}</span>
                      <div class="button-row">
                        <button class="button" @click="manualProcessExpanded = true">放大查看</button>
                        <button v-if="processDiagrams.data.value.length" class="button" @click="showSourceFlow = !showSourceFlow">{{ showSourceFlow ? '隐藏源图对照' : '查看源图对照' }}</button>
                      </div>
                    </div>
                    <BpmnEditor :model-value="processFlowModel" readonly />
                    <Teleport to="body" :disabled="!manualProcessExpanded">
                      <div v-if="manualProcessExpanded" class="manual-process-backdrop" @click="manualProcessExpanded = false"></div>
                      <div v-if="manualProcessExpanded" class="manual-process-layer">
                        <div class="manual-process-head"><strong>{{ model.name }} · BPMN 流程</strong><button class="button" @click="manualProcessExpanded = false">关闭</button></div>
                        <div class="manual-process-body"><BpmnEditor :model-value="processFlowModel" readonly /></div>
                      </div>
                    </Teleport>
                    <div v-if="showSourceFlow && processDiagrams.data.value.length" class="process-source-compare">
                      <h5>源资料流程图对照</h5>
                      <ProcessFlowViewer :diagrams="processDiagrams.data.value" :title="model.name" />
                    </div>
                  </div>
                </template>
                <p v-else class="muted">当前流程尚无源资料 BPMN 流程或人工 BPMN 节点。</p>
              </ResourceState>
            </template>
            <RelationPanel :asset-id="String(model.id)" :asset-name="model.name" @select="select" />
            <h4><History :size="16" />版本历史</h4>
            <ResourceState :busy="versions.busy.value" :error="versions.error.value" :empty="!versions.data.value.length" message="暂无历史版本" @retry="versions.load(() => getList(`/modeling/assets/${segment(selected)}/versions`))">
              <ul class="compact-list"><li v-for="row in versions.data.value" :key="row.version"><div><strong>v{{ row.version }} · {{ row.name }}</strong><small>{{ time(row.createdAt) }}</small></div><span>{{ label(row.status) }}</span></li></ul>
            </ResourceState>
            <div class="button-row">
              <RouterLink v-if="canEdit" class="button primary" :to="{ path: '/modeling', query: { new: '1', asset: model.id, domain: model.domain } }">发起变更</RouterLink>
              <button v-if="model.domain === 'DATA'" class="button" @click="openDdl">生成 DDL</button>
              <RouterLink class="button" :to="{ path: '/modeling', query: { asset: model.id } }">全景定位</RouterLink>
              <RouterLink class="button" :to="{ path: '/governance', query: { tab: 'baselines', asset: model.id } }">追溯基线</RouterLink>
            </div>
          </div>
        </ResourceState>
      </aside>
    </div>

    <section v-if="collections.length" class="panel">
      <div v-if="collections.length > 1" class="tabs" aria-label="专项功能"><button v-for="(item, index) in collections" :key="item" :aria-pressed="activeCollection === index" @click="activeCollection = index">{{ operationsTitle(item) }}</button></div>
      <Operations :collection="collections[activeCollection]" :key="collections[activeCollection]" />
    </section>

    <section v-if="diff || types.length" class="panel">
      <div class="panel-heading"><div><h2>版本对比</h2><p>选择同一资产的两个版本，比较字段与关系差异。</p></div></div>
      <div class="padded diff-controls">
        <label class="field"><span>资产</span><ModelSelect variant="field" :model-value="diffAsset" :options="diffAssetOptions" aria-label="资产" @update:model-value="diffAsset = String($event)" /></label>
        <label class="field"><span>基准版本</span><ModelSelect variant="field" :model-value="diffA" :options="diffVersionOptions" aria-label="基准版本" @update:model-value="diffA = String($event)" /></label>
        <label class="field"><span>对比版本</span><ModelSelect variant="field" :model-value="diffB" :options="diffVersionOptions" aria-label="对比版本" @update:model-value="diffB = String($event)" /></label>
        <button class="button primary" :disabled="!diffAsset || !diffA || !diffB || diffBusy" @click="runDiff">{{ diffBusy ? '对比中…' : '开始对比' }}</button>
      </div>
      <p v-if="diffError" class="padded inline-error" role="alert">{{ diffError }}</p>
      <div v-if="diffRows.length" class="table-scroll"><table><thead><tr><th>字段 / 关系</th><th>基准版本</th><th>对比版本</th></tr></thead><tbody><tr v-for="row in diffRows" :key="row.key"><td>{{ row.key }}</td><td>{{ text(row.before) }}</td><td>{{ text(row.after) }}</td></tr></tbody></table></div>
      <p v-else-if="diffDone && !diffBusy && !diffError" class="padded muted">两个版本内容一致。</p>
    </section>
  </section>
  <el-dialog v-model="ddlOpen" title="生成数据库 DDL" class="workspace-dialog">
    <div class="dialog-actions ddl-head"><span class="fv-dialect-select"><ModelSelect variant="field" :model-value="ddlDialect" :options="ddlDialectOptions" aria-label="数据库方言" @update:model-value="pickDdlDialect($event)" /></span><button class="button" :disabled="!ddlSql" @click="downloadDdl">下载 SQL</button></div>
    <p v-if="ddlError" class="inline-error" role="alert">{{ ddlError }}</p>
    <pre v-if="ddlBusy" class="muted">正在生成…</pre><pre v-else-if="ddlSql" class="ddl-sql">{{ ddlSql }}</pre>
  </el-dialog>
</template>

<style scoped>
.ddl-head { justify-content: flex-start; padding-bottom: 8px; }
.ddl-sql { background: #fafbfc; border: 1px solid var(--line); border-radius: 8px; padding: 12px; overflow: auto; font-family: var(--font-mono); font-size: 12px; line-height: 18px; max-height: 360px; }
</style>



<style scoped>
.feature-view { display: grid; gap: 16px; }
.process-manual { display: grid; gap: 8px; }
.process-manual-tools { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
.process-source-compare { display: grid; gap: 6px; padding-top: 6px; border-top: 1px dashed var(--line); }
.process-source-compare h5 { margin: 0; font-size: 12px; color: var(--muted); }
.manual-process-backdrop { position: fixed; inset: 0; z-index: 130; background: rgba(32, 42, 50, .42); }
.manual-process-layer { position: fixed; inset: 20px; z-index: 131; background: #fff; border: 1px solid var(--line); border-radius: 12px; box-shadow: var(--overlay); display: flex; flex-direction: column; overflow: hidden; }
.manual-process-head { display: flex; align-items: center; justify-content: space-between; padding: 10px 14px; border-bottom: 1px solid var(--line); }
.manual-process-body { flex: 1; min-height: 0; overflow: auto; padding: 12px; }
.manual-process-body :deep(.bpmn) { border: 1px solid var(--line); }
.manual-process-body :deep(.viewport) { max-height: none; min-height: 60vh; }
.feature-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; flex-wrap: wrap; }
.feature-head h2 { font-size: 17px; }
.feature-head p { color: var(--muted); font-size: 13px; margin-top: 2px; }
.diff-controls { display: flex; gap: 12px; align-items: flex-end; flex-wrap: wrap; }
.diff-controls .field { min-width: 170px; }
.fv-type-select { display: inline-flex; width: 190px; max-width: 100%; }
.fv-dialect-select { display: inline-flex; width: 150px; max-width: 100%; }
</style>
