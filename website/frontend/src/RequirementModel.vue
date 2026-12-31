<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Download, Plus, Search, Upload, X, Pencil } from 'lucide-vue-next'
import { ApiError, errorText, segment, type Asset } from './api'
import {
  fetchCapabilityWorkspace, fetchCapabilityWorkspaceFallback,
  type CapabilityRecord, type CapabilityRequirement, type CapabilityWorkspace,
} from './capabilityModel'
import { saveJson } from './businessModel'
import { domainRoute } from './modelReference'
import ModelBar from './ModelBar.vue'
import ModelImportDrawer from './ModelImportDrawer.vue'
import Pagination from './Pagination.vue'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import ModelPdsList, { type PdsListRow } from './ModelPdsList.vue'
import ModelSelect from './ModelSelect.vue'
import ModelRowPreview from './ModelRowPreview.vue'
import ModelSearchWindow from './ModelSearchWindow.vue'
import { matchesModelSearch, type SearchCondition, type SearchField } from './modelSearch'

const props = withDefaults(defineProps<{
  editor?: boolean
  historical?: boolean
  baseline?: string
  refreshKey?: number
  embedded?: boolean
}>(), { editor: false, historical: false, baseline: '', refreshKey: 0, embedded: false })
const route = useRoute(), router = useRouter()

const workspace = ref<CapabilityWorkspace>({ capabilities: [], requirements: [], domains: [] })
const loading = ref(true), error = ref('')
const priorityFilter = ref<'ALL' | '高' | '中' | '低'>('ALL')
const directionFilter = ref('')
const domainFilter = ref('')
const query = ref('')
const searchConditions = ref<SearchCondition[]>([])
const page = ref(1), pageSize = ref(24)
const selectedId = ref('')
const requirementTree = ref<InstanceType<typeof DirectoryTree> | null>(null)
const previewRow = ref<PdsListRow | null>(null)
const importOpen = ref(false)
let ticket = 0
let request: AbortController | undefined

const requirements = computed(() => workspace.value.requirements)
const capabilities = computed(() => workspace.value.capabilities)
const canEdit = computed(() => props.editor && !props.historical)
const splitNames = (value?: string) => Array.from(new Set(String(value || '')
  .split(/[、,，;；\n]+/).map((part) => part.trim()).filter(Boolean)))
const capabilityByName = computed(() => new Map(capabilities.value.map((cap) => [cap.name, cap])))
const priorityRank = (priority: string) => priority === '高' ? 0 : priority === '中' ? 1 : priority === '低' ? 2 : 3
const linkedCapabilityCount = computed(() => new Set(requirements.value.flatMap((req) => splitNames(req.relatedCapabilities))
  .filter((name) => capabilityByName.value.has(name))).size)
const priorityCountsAll = computed(() => {
  const counts = { '高': 0, '中': 0, '低': 0 }
  for (const req of requirements.value) if (req.priority in counts) counts[req.priority as keyof typeof counts] += 1
  return counts
})
const requirementMetrics = computed(() => {
  const empty = loading.value && !requirements.value.length
  return [
    { value: empty ? '…' : requirements.value.length, label: '项高阶需求' },
    { value: empty ? '…' : priorityCountsAll.value['高'], label: '项高优先级' },
    { value: empty ? '…' : priorityCountsAll.value['中'], label: '项中优先级' },
    { value: empty ? '…' : priorityCountsAll.value['低'], label: '项低优先级' },
    { value: empty ? '…' : linkedCapabilityCount.value, label: '项关联能力' },
  ]
})
const directionOptions = computed(() => {
  const counts = new Map<string, number>()
  for (const req of requirements.value) {
    const name = req.digitalDirection || '未标注'
    counts.set(name, (counts.get(name) || 0) + 1)
  }
  return [...counts.entries()].map(([name, count]) => ({ name, count }))
    .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'))
})
const domainOptions = computed(() => {
  const counts = new Map<string, number>()
  for (const req of requirements.value) {
    for (const name of splitNames(req.domain)) counts.set(name, (counts.get(name) || 0) + 1)
  }
  return [...counts.entries()].map(([name, count]) => ({ name, count }))
    .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'))
})
const requirementDirectionFilterOptions = computed(() => [
  { value: '', label: `全部方向（${requirements.value.length}）` },
  ...directionOptions.value.map((option) => ({ value: option.name, label: `${option.name}（${option.count}）` })),
])
const requirementDomainFilterOptions = computed(() => [
  { value: '', label: '全部领域' },
  ...domainOptions.value.map((option) => ({ value: option.name, label: `${option.name}（${option.count}）` })),
])

const scopedRequirements = computed(() => {
  return requirements.value.filter((req) => {
    if (directionFilter.value && (req.digitalDirection || '未标注') !== directionFilter.value) return false
    if (domainFilter.value && !splitNames(req.domain).includes(domainFilter.value)) return false
    return matchesModelSearch(requirementSearchValues(req), query.value, searchConditions.value)
  })
})
const requirementSearchFields: SearchField[] = [
  { key: 'code', label: '编号' },
  { key: 'name', label: '名称' },
  { key: 'purpose', label: 'P（现状痛点）' },
  { key: 'definition', label: 'D（需求描述）' },
  { key: 'scope', label: 'S（期望目标）' },
  { key: 'levelLabel', label: '优先级' },
  { key: 'digitalDirection', label: '数智方向' },
  { key: 'domain', label: '业务领域' },
  { key: 'proposingDepartment', label: '提出部门' },
]
function requirementSearchValues(req: CapabilityRequirement) {
  return {
    ...req,
    code: req.code || req.number || '',
    name: req.name,
    purpose: req.painPoint || '',
    definition: req.description || '',
    scope: req.expectedOutcome || '',
    levelLabel: req.priority ? `${req.priority}优先级` : '未分级',
  }
}
function requirementListRow(req: CapabilityRequirement): PdsListRow {
  return {
    id: String(req.id),
    code: req.code || req.number || '',
    name: req.name,
    level: req.priority ? `${req.priority}优先级` : '未分级',
    purpose: req.painPoint || '',
    definition: req.description || '',
    scope: req.expectedOutcome || '',
  }
}
const requirementListRows = computed<PdsListRow[]>(() => pagedRequirements.value.map(requirementListRow))
const requirementMeasureRows = computed<PdsListRow[]>(() => filteredRequirements.value.map(requirementListRow))
const requirementPriorityGroups = ['高', '中', '低', '未分级'] as const
type RequirementPriorityGroup = typeof requirementPriorityGroups[number]
function requirementPriorityKey(req: CapabilityRequirement): RequirementPriorityGroup {
  return requirementPriorityGroups.includes(req.priority as RequirementPriorityGroup)
    ? req.priority as RequirementPriorityGroup : '未分级'
}
const requirementDirRows = computed<DirRow[]>(() => {
  const rows: DirRow[] = []
  for (const priority of requirementPriorityGroups) {
    const items = requirements.value
      .filter((req) => requirementPriorityKey(req) === priority)
      .sort((a, b) => priorityRank(a.priority) - priorityRank(b.priority)
        || Number(a.number || 0) - Number(b.number || 0)
        || a.name.localeCompare(b.name, 'zh-CN'))
    if (!items.length) continue
    const start = rows.length
    const group = {
      id: `requirement-group:${priority}`,
      code: '',
      name: priority === '未分级' ? '未分级' : `${priority}优先级`,
      domain: 'BUSINESS',
      type: 'HIGH_REQUIREMENT_GROUP',
      status: 'ACTIVE',
      version: 0,
      orgId: '',
      attributes: { priority },
    } as Asset
    rows.push({ a: group, depth: 0, count: items.length, end: 0 })
    for (const req of items) {
      const asset = {
        id: req.id,
        code: req.code || req.number || '',
        name: req.name,
        domain: 'BUSINESS',
        type: 'HIGH_REQUIREMENT',
        status: 'ACTIVE',
        version: req.version,
        orgId: '',
        attributes: { priority: req.priority || '未分级' },
      } as Asset
      rows.push({ a: asset, depth: 1, count: 0, end: rows.length + 1 })
    }
    rows[start].end = rows.length
  }
  return rows
})
function requirementDirMeta(a: Asset): DirMeta {
  if (a.type === 'HIGH_REQUIREMENT_GROUP') return { level: '优先级', tag: '高阶需求分组' }
  return { level: String(a.attributes?.priority || '未分级'), tag: '高阶需求', code: a.code }
}
function requirementDirExpandOnly(a: Asset) { return a.type === 'HIGH_REQUIREMENT_GROUP' }
function selectRequirementDirNode(a: Asset) {
  const req = requirements.value.find((item) => String(item.id) === String(a.id))
  if (req) selectRequirement(req)
}
function selectRequirementRow(row: PdsListRow) {
  previewRow.value = row
}
function goRequirementPreview() {
  const row = previewRow.value
  if (!row) return
  previewRow.value = null
  const req = requirements.value.find((item) => String(item.id) === row.id)
  if (req) selectRequirement(req)
}
watch(requirementTree, async (tree) => {
  if (!tree) return
  await nextTick()
  tree.collapseAll()
})
const scopedPriorityCounts = computed(() => {
  const counts = { 'ALL': scopedRequirements.value.length, '高': 0, '中': 0, '低': 0 }
  for (const req of scopedRequirements.value) if (req.priority in counts) counts[req.priority as '高' | '中' | '低'] += 1
  return counts
})
const filteredRequirements = computed(() => {
  const matchesPriority = (req: CapabilityRequirement) => priorityFilter.value === 'ALL'
    || (priorityFilter.value === '低' ? !['高', '中'].includes(req.priority) : req.priority === priorityFilter.value)
  return scopedRequirements.value.filter(matchesPriority).sort((a, b) =>
    priorityRank(a.priority) - priorityRank(b.priority)
    || Number(a.number || 0) - Number(b.number || 0)
    || a.name.localeCompare(b.name, 'zh-CN'))
})
const pagedRequirements = computed(() => filteredRequirements.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch([priorityFilter, directionFilter, domainFilter, query, searchConditions], () => { page.value = 1 })

const selectedRequirement = computed(() => requirements.value.find((req) => String(req.id) === selectedId.value) || null)
const requirementMainStateKey = computed(() => (selectedRequirement.value ? `detail:${selectedRequirement.value.id}` : 'list'))
const selectedCapabilityRefs = computed(() => selectedRequirement.value
  ? splitNames(selectedRequirement.value.relatedCapabilities).map((name) => ({ name, cap: capabilityByName.value.get(name) }))
  : [])
const selectedDomains = computed(() => splitNames(selectedRequirement.value?.domain))
const selectedDepartments = computed(() => splitNames(selectedRequirement.value?.proposingDepartment))
const newRequirementLink = { path: '/modeling', query: { new: '1', domain: 'BUSINESS', type: 'HIGH_REQUIREMENT' } }
function relatedCapabilityCount(req: CapabilityRequirement) {
  return splitNames(req.relatedCapabilities).filter((name) => capabilityByName.value.has(name)).length
}
function priorityClass(priority?: string) { return priority === '高' ? 'is-high' : priority === '中' ? 'is-mid' : 'is-low' }
function exportRequirements() { saveJson('高阶需求清单', requirements.value) }

const routeAsset = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
watch(routeAsset, (id) => {
  if (!id) { selectedId.value = ''; return }
  if (requirements.value.some((req) => String(req.id) === id)) selectedId.value = id
}, { immediate: true })
function selectRequirement(req: CapabilityRequirement) {
  selectedId.value = String(req.id)
  void router.replace({ query: { ...route.query, asset: String(req.id) } })
}
function clearAssetQuery() {
  const next = { ...route.query }
  delete next.asset
  return next
}
function backToList() {
  selectedId.value = ''
  void router.replace({ query: clearAssetQuery() })
}
function clearFilters() {
  priorityFilter.value = 'ALL'
  directionFilter.value = ''
  domainFilter.value = ''
  query.value = ''
  searchConditions.value = []
  page.value = 1
}

async function loadWorkspace(force = false) {
  const id = ++ticket
  request?.abort()
  request = new AbortController()
  loading.value = true
  error.value = ''
  try {
    let data: CapabilityWorkspace
    try {
      data = await fetchCapabilityWorkspace(request.signal, props.baseline)
    } catch (failure) {
      if (!(failure instanceof ApiError) || ![404, 405].includes(failure.status)) throw failure
      data = await fetchCapabilityWorkspaceFallback(request.signal, props.baseline, force)
    }
    if (id !== ticket) return
    workspace.value = {
      baselineId: data.baselineId,
      capabilities: data.capabilities || [],
      requirements: data.requirements || [],
      domains: data.domains || [],
    }
    const requested = routeAsset.value
    selectedId.value = requested && workspace.value.requirements.some((req) => String(req.id) === requested) ? requested : ''
  } catch (failure) {
    if (id === ticket) error.value = errorText(failure)
  } finally {
    if (id === ticket) loading.value = false
  }
}
watch(() => props.baseline, () => {
  clearFilters()
  void loadWorkspace(false)
}, { immediate: true })
watch(() => props.refreshKey, () => { void loadWorkspace(true) })
onBeforeUnmount(() => { ticket += 1; request?.abort() })
defineExpose({ exportRequirements })
</script>

<template>
  <div class="requirement-model" :class="{ 'is-embedded': embedded }">
    <ModelBar v-if="!embedded" :metrics="requirementMetrics" :readonly="historical">
      <template #actions>
        <RouterLink v-if="canEdit" class="button primary" :to="newRequirementLink"><Plus :size="14" aria-hidden="true" />新增</RouterLink>
        <button v-else type="button" class="button primary" disabled><Plus :size="14" aria-hidden="true" />新增</button>
        <button v-if="canEdit" type="button" class="button" @click="importOpen = true"><Upload :size="14" aria-hidden="true" />导入清单</button>
        <button v-else type="button" class="button" disabled><Upload :size="14" aria-hidden="true" />导入清单</button>
        <button type="button" class="button" @click="exportRequirements"><Download :size="14" aria-hidden="true" />导出清单</button>
      </template>
    </ModelBar>

    <p v-if="error" class="inline-error rp-load-error" role="alert">
      高阶需求加载失败：{{ error }}
      <button type="button" class="link" @click="loadWorkspace(false)">重试</button>
    </p>
    <div v-if="loading && !requirements.length" class="panel rp-loading" role="status" aria-live="polite">
      <div class="rp-loading-title"><span class="rp-spinner" aria-hidden="true"></span>正在读取高阶需求…</div>
      <div class="rp-loading-grid" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
    </div>
    <section v-else-if="!requirements.length && !error" class="panel rp-empty"><p>暂无高阶需求数据</p></section>

    <template v-else-if="requirements.length">
      <div class="requirement-dir-shell" :class="{ 'is-directory': embedded }">
      <DirectoryTree
        v-if="embedded"
        ref="requirementTree"
        class="requirement-dir-tree"
        title="高阶需求目录"
        :rows="requirementDirRows"
        :total="requirements.length"
        :selected-id="selectedId"
        :meta="requirementDirMeta"
        :editor="false"
        :context-menu="false"
        :readonly="requirementDirExpandOnly"
        :expand-only="requirementDirExpandOnly"
        empty-text="暂无高阶需求目录数据。"
        search-placeholder="搜索名称或编码"
        @select="selectRequirementDirNode"
      />
      <main class="requirement-dir-main">
      <Transition name="model-view-swap" mode="out-in">
        <div :key="requirementMainStateKey" class="requirement-dir-main-state">
      <template v-if="selectedRequirement">
        <div class="rp-backrow">
          <button type="button" class="rp-back" @click="backToList"><ArrowLeft :size="14" aria-hidden="true" />返回列表</button>
        </div>
        <article class="panel rp-detail">
          <header class="rp-detail-head">
            <div class="rp-detail-topline">
              <div class="rp-tags">
                <span class="rp-number">需求编号：{{ selectedRequirement.number || selectedRequirement.code }}</span>
                <code>{{ selectedRequirement.code }}</code>
              </div>
              <div class="rp-detail-actions">
                <RouterLink v-if="canEdit" class="button" :to="{ path: '/modeling', query: { new: '1', asset: selectedRequirement.id, domain: 'BUSINESS' } }"><Pencil :size="14" aria-hidden="true" />发起变更</RouterLink>
                <RouterLink class="button" :to="{ path: '/governance', query: { tab: 'baselines', asset: selectedRequirement.id } }">追溯基线</RouterLink>
              </div>
            </div>
            <h2>{{ selectedRequirement.name }}</h2>
          </header>
          <dl class="rp-facts rp-source-facts">
            <div class="rp-fact-wide"><dt>需求描述</dt><dd>{{ selectedRequirement.description || '—' }}</dd></div>
            <div>
              <dt>业务领域</dt>
              <dd>
                <div v-if="selectedDomains.length" class="rp-inline-tags">
                  <RouterLink v-for="name in selectedDomains" :key="name" :to="domainRoute(name)" :title="`查看业务领域：${name}`">{{ name }}</RouterLink>
                </div>
                <template v-else>—</template>
              </dd>
            </div>
          </dl>
          <section class="rp-capabilities">
            <header class="rp-section-head"><h3>关联业务能力 <small>{{ selectedCapabilityRefs.length }} 项</small></h3></header>
            <div v-if="selectedCapabilityRefs.length" class="rp-cap-list">
              <template v-for="item in selectedCapabilityRefs" :key="item.name">
                <RouterLink v-if="item.cap" class="rp-cap" :to="{ path: '/business', query: { tab: 'capability', asset: item.cap.id } }">
                  <span class="rp-cap-top"><i class="rp-dot" :class="item.cap.implementationStatus === '已实现' ? 'is-done' : 'is-todo'" aria-hidden="true"></i><strong>{{ item.cap.name }}</strong><span class="rp-cap-status" :class="item.cap.implementationStatus === '已实现' ? 'is-done' : 'is-todo'">{{ item.cap.implementationStatus || '未标注' }}</span></span>
                  <small>{{ item.cap.l1 }} / {{ item.cap.l2 }}</small>
                  <span class="rp-cap-purpose">{{ item.cap.purpose || '—' }}</span>
                </RouterLink>
                <span v-else class="rp-cap is-unmatched"><strong>{{ item.name }}</strong><small>未匹配到能力资产</small></span>
              </template>
            </div>
            <p v-else class="rp-muted">暂无关联业务能力</p>
          </section>
          <dl class="rp-facts rp-source-facts">
            <div><dt>优先级</dt><dd><span class="rp-priority" :class="priorityClass(selectedRequirement.priority)">{{ selectedRequirement.priority || '未分级' }}优先级</span></dd></div>
            <div class="rp-fact-wide"><dt>现状痛点</dt><dd>{{ selectedRequirement.painPoint || '—' }}</dd></div>
            <div><dt>提出部门</dt><dd><div v-if="selectedDepartments.length" class="rp-inline-tags"><span v-for="name in selectedDepartments" :key="name">{{ name }}</span></div><template v-else>—</template></dd></div>
            <div class="rp-fact-wide"><dt>期望目标</dt><dd>{{ selectedRequirement.expectedOutcome || '—' }}</dd></div>
            <div><dt>数智化方向</dt><dd>{{ selectedRequirement.digitalDirection || '—' }}</dd></div>
          </dl>
        </article>
      </template>

      <template v-else>
        <section class="panel rp-list" aria-label="高阶需求列表">
          <header class="rp-list-head">
            <div><h2>{{ embedded ? '高阶需求清单' : '需求清单' }}</h2><span>{{ filteredRequirements.length }} 项高阶需求</span></div>
          </header>
          <ModelSearchWindow v-if="embedded" v-model="query" v-model:conditions="searchConditions" :fields="requirementSearchFields" placeholder="搜索需求名称或编号" />
          <div class="rp-toolbar">
            <div class="segmented rp-priority-filter" role="group" aria-label="按优先级筛选">
              <button type="button" :aria-pressed="priorityFilter === 'ALL'" @click="priorityFilter = 'ALL'">全部 <b>{{ scopedPriorityCounts.ALL }}</b></button>
              <button type="button" :aria-pressed="priorityFilter === '高'" @click="priorityFilter = '高'"><i class="rp-dot is-high" aria-hidden="true"></i>高 <b>{{ scopedPriorityCounts['高'] }}</b></button>
              <button type="button" :aria-pressed="priorityFilter === '中'" @click="priorityFilter = '中'"><i class="rp-dot is-mid" aria-hidden="true"></i>中 <b>{{ scopedPriorityCounts['中'] }}</b></button>
              <button type="button" :aria-pressed="priorityFilter === '低'" @click="priorityFilter = '低'"><i class="rp-dot is-low" aria-hidden="true"></i>低 <b>{{ scopedPriorityCounts['低'] }}</b></button>
            </div>
            <label class="rp-select"><span>数智方向</span><ModelSelect v-model="directionFilter" :options="requirementDirectionFilterOptions" aria-label="按数智方向筛选" /></label>
            <label class="rp-select"><span>业务领域</span><ModelSelect v-model="domainFilter" :options="requirementDomainFilterOptions" aria-label="按业务领域筛选" /></label>
            <label v-if="!embedded" class="rp-search"><Search :size="14" aria-hidden="true" /><input v-model="query" type="search" placeholder="搜索需求或痛点" aria-label="搜索高阶需求" /><button v-if="query" type="button" aria-label="清空搜索" @click="query = ''"><X :size="12" aria-hidden="true" /></button></label>
          </div>
          <ModelPdsList
            v-if="embedded"
            :rows="requirementListRows"
            :measure-rows="requirementMeasureRows"
            resize-key="requirement"
            level-label="优先级"
            empty-text="未找到匹配的高阶需求"
            @select="selectRequirementRow"
          />
          <div v-else-if="pagedRequirements.length" class="rp-grid">
            <button v-for="req in pagedRequirements" :key="req.id" type="button" class="rp-card" :class="`is-${priorityClass(req.priority)}`" @click="selectRequirement(req)">
              <span class="rp-card-top">
                <span class="rp-priority" :class="priorityClass(req.priority)">{{ req.priority || '未分级' }}优先级</span>
                <span class="rp-number">需求 {{ req.number || req.code }}</span>
                <span class="rp-direction-tag">{{ req.digitalDirection || '未标注数智方向' }}</span>
              </span>
              <strong>{{ req.name }}</strong>
              <p>{{ req.description || req.painPoint || '—' }}</p>
              <span class="rp-card-domain">{{ req.domain || '未归领域' }}</span>
              <span class="rp-card-foot">
                <span class="rp-related">关联能力 {{ relatedCapabilityCount(req) }} 项</span>
              </span>
            </button>
          </div>
          <div v-else class="rp-empty-list"><p>没有符合条件的高阶需求</p><button type="button" class="link" @click="clearFilters">清除筛选</button></div>
          <div v-if="filteredRequirements.length > pageSize" class="rp-pagination"><Pagination v-model:page="page" v-model:page-size="pageSize" :total="filteredRequirements.length" :sizes="[12, 24, 36, 48]" /></div>
        </section>
      </template>
        </div>
      </Transition>
      </main>
      </div>
    </template>
    <ModelImportDrawer v-model="importOpen" model-label="高阶需求" model-type="HIGH_REQUIREMENT" />
    <ModelRowPreview v-if="previewRow" :row="previewRow" @close="previewRow = null" @go="goRequirementPreview" />
  </div>
</template>

<style scoped>
.requirement-model { display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr); min-width: 0; }
.requirement-dir-shell { display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr); min-width: 0; }
.requirement-dir-shell.is-directory { grid-template-columns: clamp(260px, 23%, 340px) minmax(0, 1fr); gap: 14px; align-items: start; }
.requirement-dir-main { display: grid; gap: 10px; min-width: 0; }
.requirement-dir-main-state { display: grid; gap: 10px; min-width: 0; }
.requirement-dir-tree { position: sticky; top: 72px; max-height: calc(100dvh - 84px); min-height: 0; }
.rp-load-error { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rp-loading { padding: 25px 20px; }
.rp-loading-title { display: flex; align-items: center; gap: 8px; color: #71849a; font-size: 13px; }
.rp-spinner { width: 14px; height: 14px; border: 1.5px solid #d7e1eb; border-top-color: #6a8ca8; border-radius: 50%; animation: rp-spin 0.8s linear infinite; }
@keyframes rp-spin { to { transform: rotate(360deg); } }
.rp-loading-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-top: 18px; }
.rp-loading-grid i { display: block; height: 112px; border-radius: 10px; background: linear-gradient(90deg, #f4f7fb 25%, #fbfcfe 37%, #f4f7fb 63%); background-size: 400% 100%; animation: rp-shimmer 1.3s ease infinite; }
@keyframes rp-shimmer { 0% { background-position: 100% 50%; } 100% { background-position: 0 50%; } }
.rp-empty { padding: 44px 20px; text-align: center; color: #7b8da1; font-size: 13px; }
.rp-backrow { display: flex; align-items: center; }
.rp-back { display: inline-flex; align-items: center; gap: 5px; padding: 2px 0; border: 0; background: none; color: #607b96; font: inherit; font-size: 12px; cursor: pointer; }
.rp-back:hover { color: #b04a36; }
.rp-list { overflow: hidden; }
.rp-list-head { padding: 15px 17px 11px; border-bottom: 1px solid #edf1f6; }
.rp-list-head > div { display: flex; align-items: baseline; gap: 8px; }
.rp-list-head h2 { margin: 0; color: #20364c; font-size: 16px; font-weight: 600; line-height: 1.4; }
.rp-list-head span { color: #8a99aa; font-size: 11.5px; }
.rp-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 10px; padding: 0 16px 12px; border-bottom: 1px solid #edf1f6; }
.rp-priority-filter button { display: inline-flex; align-items: center; gap: 4px; min-height: 29px; padding: 4px 8px; font-size: 11.5px; }
.rp-priority-filter b { color: #7e91a5; font-size: 10.5px; font-weight: 600; font-variant-numeric: tabular-nums; }
.rp-priority-filter button[aria-pressed='true'] b { color: #2b5d88; }
.rp-dot { flex: none; width: 6px; height: 6px; border-radius: 50%; }
.rp-dot.is-done { background: #4f9a72; }
.rp-dot.is-todo { background: #c4914c; }
.rp-dot.is-high { background: #c45c45; }
.rp-dot.is-mid { background: #c29647; }
.rp-dot.is-low { background: #8ca0b5; }
.rp-select { display: inline-flex; align-items: center; gap: 5px; flex: none; color: #7a8da1; font-size: 11.5px; white-space: nowrap; }
.rp-select :deep(.model-select-trigger) { width: auto; min-width: 108px; max-width: 150px; height: 30px; padding: 0 24px 0 7px; border: 1px solid #dde6ef; border-radius: 8px; background: #fff; color: #405b75; font: inherit; font-size: 11px; }
.rp-select :deep(.model-select-trigger):focus-visible { outline: 2px solid rgba(75, 123, 181, 0.22); outline-offset: 1px; }
.rp-search { display: flex; align-items: center; gap: 5px; flex: 1 1 190px; max-width: 310px; min-height: 30px; padding: 0 8px; border: 1px solid #dde6ef; border-radius: 8px; background: #fff; }
.rp-search:focus-within { border-color: #adc3da; box-shadow: 0 0 0 2px rgba(75, 123, 181, 0.1); }
.rp-search > svg { flex: none; color: #8d9aa9; }
.rp-search input { min-width: 0; flex: 1; height: 27px; border: 0; outline: 0; background: transparent; color: #365169; font-size: 11.5px; }
.rp-search input::placeholder { color: #99a8b8; }
.rp-search button { display: inline-grid; place-items: center; width: 18px; height: 18px; padding: 0; border: 0; border-radius: 50%; background: none; color: #8b9aad; cursor: pointer; }
.rp-search button:hover { background: #eef4fa; color: #4e6b86; }
.rp-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; padding: 13px 16px 15px; }
.rp-card { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; min-width: 0; padding: 12px 13px 11px; border: 1px solid #e1e8f0; border-radius: 9px; background: #fff; color: inherit; text-align: left; font: inherit; cursor: pointer; transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease; }
.rp-card:hover { border-color: #b7cddd; box-shadow: 0 3px 10px rgba(47, 82, 112, 0.08); transform: translateY(-1px); }
.rp-card:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.rp-card.is-high { border-left: 3px solid #d28a74; }
.rp-card-top { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; width: 100%; min-width: 0; }
.rp-priority { display: inline-flex; align-items: center; flex: none; padding: 1px 6px; border-radius: 999px; font-size: 10.5px; font-weight: 600; line-height: 1.65; white-space: nowrap; }
.rp-priority.is-high { background: #fff0ea; color: #a64930; }
.rp-priority.is-mid { background: #fff5df; color: #916222; }
.rp-priority.is-low { background: #eef4fa; color: #57748f; }
.rp-number { color: #8495a8; font-size: 10.5px; white-space: nowrap; }
.rp-direction-tag { margin-left: auto; max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #738ca5; font-size: 10px; }
.rp-card strong { color: #213a53; font-size: 13.5px; font-weight: 650; line-height: 1.45; }
.rp-card > p { display: -webkit-box; margin: 0; overflow: hidden; color: #60758b; font-size: 11.5px; line-height: 1.7; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.rp-card-domain { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #8293a6; font-size: 10.5px; line-height: 1.5; }
.rp-card-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; width: 100%; margin-top: 1px; }
.rp-related { color: #6e8da7; font-size: 10.5px; }
.rp-card-link { color: #6485a5; font-size: 10.5px; white-space: nowrap; }
.rp-empty-list { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; min-height: 230px; color: #8b9bae; font-size: 12px; }
.rp-pagination { padding: 0 16px 14px; }
.rp-detail { overflow: hidden; }
.rp-detail-head { padding: 16px 18px 14px; border-bottom: 1px solid #edf1f6; background: linear-gradient(120deg, #f7f9fc, #fff); }
.rp-detail-topline { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px 12px; flex-wrap: wrap; }
.rp-tags { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; min-width: 0; }
.rp-tags code { color: #8191a4; font-family: var(--font-mono); font-size: 10.5px; }
.rp-detail-actions { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-left: auto; }
.rp-detail-actions .button { min-height: 30px; padding: 4px 10px; font-size: 12px; }
.rp-detail-head h2 { margin: 10px 0 8px; color: #20364c; font-size: 24px; line-height: 1.35; }
.rp-purpose { display: flex; align-items: flex-start; gap: 8px; }
.rp-purpose > span { flex: none; padding: 1px 7px; border-radius: 4px; background: #edf4fb; color: #3e6a98; font-size: 10.5px; font-weight: 600; line-height: 17px; white-space: nowrap; }
.rp-purpose p { margin: 0; color: #4e6278; font-size: 12.5px; line-height: 1.8; }
.rp-facts { display: grid; grid-template-columns: 0.8fr 1.1fr 0.95fr 1.15fr; margin: 0; border-bottom: 1px solid #edf1f6; }
.rp-facts > div { padding: 11px 16px; border-right: 1px solid #edf1f6; min-width: 0; }
.rp-facts > div:last-child { border-right: 0; }
.rp-facts dt { color: #8b99aa; font-size: 10.5px; line-height: 1.5; }
.rp-facts dd { margin: 4px 0 0; color: #2e445a; font-size: 12.5px; line-height: 1.6; }
.rp-source-facts { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.rp-source-facts > div { border-bottom: 1px solid #edf1f6; }
.rp-source-facts .rp-fact-wide { grid-column: span 2; }
.rp-source-facts dd { white-space: pre-wrap; overflow-wrap: anywhere; }
.rp-inline-tags { display: flex; flex-wrap: wrap; gap: 4px; }
.rp-inline-tags span { padding: 1px 6px; border: 1px solid #e1e8f0; border-radius: 4px; background: #f8fafc; color: #48647d; font-size: 11px; line-height: 1.6; }
.rp-inline-tags a { padding: 1px 6px; border: 1px solid #e1e8f0; border-radius: 4px; background: #f8fafc; color: #365f85; font-size: 11px; line-height: 1.6; text-decoration: none; transition: color 0.14s ease, border-color 0.14s ease, background-color 0.14s ease; }
.rp-inline-tags a:hover { border-color: #b7cddd; background: #f3f9fe; color: #9b3d30; }
.rp-inline-tags a:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; }
.rp-detail-body { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); border-bottom: 1px solid #edf1f6; }
.rp-prose { padding: 15px 17px 16px; min-width: 0; }
.rp-prose + .rp-prose { border-left: 1px solid #edf1f6; }
.rp-prose h3, .rp-section-head h3 { display: flex; align-items: center; gap: 6px; margin: 0 0 7px; color: #273d54; font-size: 13px; }
.rp-mark { width: 3px; height: 13px; border-radius: 2px; background: #b2543b; }
.rp-mark.is-warm { background: #a47b4e; }
.rp-prose p { margin: 0; color: #52677d; font-size: 12px; line-height: 1.85; white-space: pre-wrap; overflow-wrap: anywhere; }
.rp-capabilities { padding: 14px 17px 16px; }
.rp-section-head { display: flex; align-items: baseline; gap: 8px; flex-wrap: wrap; margin-bottom: 8px; }
.rp-section-head h3 { margin: 0; }
.rp-section-head small { margin-left: 3px; color: #8c99aa; font-size: 10.5px; font-weight: 500; }
.rp-section-head > span { color: #8b9aab; font-size: 11px; }
.rp-cap-list { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.rp-cap { display: flex; flex-direction: column; gap: 4px; min-width: 0; padding: 10px 12px 9px; border: 1px solid #e1e8f0; border-radius: 8px; background: #fff; color: inherit; text-decoration: none; transition: border-color 0.16s ease, background-color 0.16s ease; }
a.rp-cap:hover { border-color: #b7cddd; background: #fafdff; }
a.rp-cap:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.rp-cap-top { display: flex; align-items: center; gap: 6px; min-width: 0; }
.rp-cap-top strong { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #2c465f; font-size: 12.5px; font-weight: 600; line-height: 1.5; }
.rp-cap-status { flex: none; margin-left: auto; padding: 1px 5px; border-radius: 999px; font-size: 9.5px; font-weight: 600; line-height: 1.65; }
.rp-cap-status.is-done { background: #eaf6ef; color: #2d7c53; }
.rp-cap-status.is-todo { background: #fff3df; color: #976321; }
.rp-cap small { color: #8a99aa; font-size: 10px; line-height: 1.45; }
.rp-cap-purpose { display: -webkit-box; overflow: hidden; color: #62788e; font-size: 11px; line-height: 1.65; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.rp-cap.is-unmatched { border-style: dashed; }
.rp-muted { margin: 0; color: #8b9aab; font-size: 11.5px; }
@media (max-width: 900px) { .rp-grid, .rp-cap-list { grid-template-columns: minmax(0, 1fr); } .rp-facts { grid-template-columns: repeat(2, minmax(0, 1fr)); } .rp-facts > div:nth-child(2) { border-right: 0; } .rp-facts > div:nth-child(-n + 2) { border-bottom: 1px solid #edf1f6; } .rp-detail-body { grid-template-columns: minmax(0, 1fr); } .rp-prose + .rp-prose { border-left: 0; border-top: 1px solid #edf1f6; } }
</style>
