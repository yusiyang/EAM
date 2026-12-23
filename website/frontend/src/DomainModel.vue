<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Download, ListTree, Plus, Search, X, Pencil, Trash2, Upload, Workflow } from 'lucide-vue-next'
import { ApiError, api, errorText, segment, type Asset } from './api'
import {
  domainWorkspaceFromGraph, fetchDomainWorkspace, fetchDomainWorkspaceFallback,
  type DomainRecord, type DomainWorkspace,
} from './domainModel'
import { fetchCapabilityWorkspace, fetchCapabilityWorkspaceFallback, type CapabilityRecord, type CapabilityWorkspace } from './capabilityModel'
import type { ProcessScenarioSummary, ProcessScenariosPayload } from './processModel'
import { saveJson } from './businessModel'
import BusinessMap from './BusinessMap.vue'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import ModelBar from './ModelBar.vue'
import Pagination from './Pagination.vue'
import ProcessViewSwitch from './ProcessViewSwitch.vue'

const props = withDefaults(defineProps<{
  editor?: boolean
  historical?: boolean
  baseline?: string
  refreshKey?: number
}>(), { editor: false, historical: false, baseline: '', refreshKey: 0 })
const route = useRoute(), router = useRouter()

const workspace = ref<DomainWorkspace>({ domains: [] })
const capabilities = ref<CapabilityRecord[]>([])
const scenarios = ref<ProcessScenarioSummary[]>([])
const loading = ref(true), error = ref('')
const groupFilter = ref('')
const query = ref('')
const page = ref(1), pageSize = ref(24)
const selectedId = ref('')
const dirTree = ref<InstanceType<typeof DirectoryTree> | null>(null)
const toolsRef = ref<InstanceType<typeof BusinessMap> | null>(null)
const detailBusy = ref(false), detailError = ref('')
let ticket = 0
let request: AbortController | undefined

const domains = computed(() => workspace.value.domains)
const canEdit = computed(() => props.editor && !props.historical)
const splitTags = (value?: string) => Array.from(new Set(String(value || '')
  .split(/[、；;，,\n]+/).map((part) => part.trim()).filter(Boolean)))
const domainsByLevel = computed(() => {
  const map = new Map<string, DomainRecord[]>()
  for (const domain of domains.value) {
    const name = domain.domainLevelName || '未分层领域'
    const list = map.get(name) || []
    list.push(domain)
    map.set(name, list)
  }
  return [...map.entries()].map(([name, items]) => ({ name, items, total: items.length }))
    .sort((a, b) => b.total - a.total || a.name.localeCompare(b.name, 'zh-CN'))
})
const levelOrder = computed(() => new Map(domainsByLevel.value.map((group, index) => [group.name, index])))
function domainAsset(domain: DomainRecord): Asset {
  return {
    id: domain.id, code: domain.code, name: domain.name, domain: 'BUSINESS', type: 'DOMAIN', status: 'ACTIVE',
    version: domain.version, orgId: '',
    attributes: {
      domainLevelName: domain.domainLevelName, serviceClass: domain.serviceClass, purpose: domain.purpose,
      definition: domain.definition, scope: domain.scope, scopeInclude: domain.scopeInclude,
      scopeExclude: domain.scopeExclude, capabilityText: domain.capabilityText, executiveRole: domain.executiveRole,
      systems: domain.systems, departments: domain.departments, standardCode: domain.standardCode || '',
      sourceCode: domain.sourceCode || '',
    },
  }
}
const toolGraph = computed(() => ({ nodes: domains.value.map(domainAsset), edges: [] }))
const groupId = (name: string) => `domain-group:${name}`
function groupAsset(name: string, total: number): Asset {
  return {
    id: groupId(name), code: '', name, domain: 'BUSINESS', type: 'DOMAIN_GROUP', status: 'ACTIVE',
    version: 0, orgId: '', attributes: { total },
  }
}
const dirRows = computed<DirRow[]>(() => {
  const rows: DirRow[] = []
  for (const group of domainsByLevel.value) {
    const start = rows.length
    rows.push({ a: groupAsset(group.name, group.total), depth: 0, count: group.items.length, end: 0 })
    for (const domain of [...group.items].sort((a, b) => a.code.localeCompare(b.code, 'zh-CN', { numeric: true }) || a.name.localeCompare(b.name, 'zh-CN'))) {
      rows.push({ a: domainAsset(domain), depth: 1, count: 0, end: 0 })
    }
    rows[start].end = rows.length
  }
  return rows
})
function dirMeta(a: Asset): DirMeta {
  if (a.type === 'DOMAIN_GROUP') return { tag: '领域层级', extra: `${a.attributes?.total ?? 0} 个领域` }
  return { tag: String(a.attributes?.serviceClass || '未分类'), code: a.code }
}
const dirSelectedId = computed(() => selectedId.value || (groupFilter.value ? groupId(groupFilter.value) : ''))
watch(dirTree, async (tree) => {
  if (!tree) return
  await nextTick()
  tree.collapseAll()
})
function selectDirNode(a: Asset) {
  if (a.type === 'DOMAIN_GROUP') {
    groupFilter.value = a.name
    query.value = ''
    page.value = 1
    if (selectedId.value) backToList()
    return
  }
  const domain = domains.value.find((item) => String(item.id) === String(a.id))
  if (domain) selectDomain(domain)
}
async function locateDirNode(a: Asset) {
  if (a.type === 'DOMAIN_GROUP') {
    groupFilter.value = a.name
    query.value = ''
    page.value = 1
    if (selectedId.value) backToList()
    return
  }
  const domain = domains.value.find((item) => String(item.id) === String(a.id))
  if (!domain) return
  groupFilter.value = domain.domainLevelName || '未分层领域'
  query.value = ''
  page.value = 1
  if (selectedId.value) backToList()
  await nextTick()
  const index = filteredDomains.value.findIndex((item) => String(item.id) === String(domain.id))
  if (index >= 0) page.value = Math.floor(index / pageSize.value) + 1
}

const capabilityByName = computed(() => new Map(capabilities.value.map((cap) => [cap.name, cap])))
const scenarioByTopic = computed(() => new Map(scenarios.value.map((scenario) => [scenario.topic, scenario])))
function capabilityCount(domain: DomainRecord) { return capabilities.value.filter((cap) => cap.domain === domain.name).length }
function scenarioOf(domain: DomainRecord) { return scenarioByTopic.value.get(domain.name) }
const metrics = computed(() => {
  const empty = loading.value && !domains.value.length
  const countLevel = (name: string) => domains.value.filter((domain) => domain.domainLevelName === name).length
  return [
    { value: empty ? '…' : domains.value.length, label: '个领域资产' },
    { value: empty ? '…' : countLevel('管理领域'), label: '个管理领域' },
    { value: empty ? '…' : countLevel('产品领域'), label: '个产品领域' },
    { value: empty ? '…' : countLevel('业务领域'), label: '个业务领域' },
    { value: empty ? '…' : countLevel('客户领域'), label: '个客户领域' },
  ]
})

const filteredDomains = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  return domains.value.filter((domain) => {
    if (groupFilter.value && (domain.domainLevelName || '未分层领域') !== groupFilter.value) return false
    if (!keyword) return true
    return [domain.name, domain.code, domain.purpose, domain.definition, domain.scope, domain.capabilityText,
      domain.executiveRole, domain.systems, domain.departments, domain.serviceClass, domain.domainLevelName]
      .some((value) => String(value || '').toLowerCase().includes(keyword))
  }).sort((a, b) => (levelOrder.value.get(a.domainLevelName || '未分层领域') ?? 999) - (levelOrder.value.get(b.domainLevelName || '未分层领域') ?? 999)
    || a.code.localeCompare(b.code, 'zh-CN', { numeric: true }) || a.name.localeCompare(b.name, 'zh-CN'))
})
const pagedDomains = computed(() => filteredDomains.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch([groupFilter, query], () => { page.value = 1 })

const selectedDomain = computed(() => domains.value.find((domain) => String(domain.id) === selectedId.value) || null)
const selectedProcess = computed(() => selectedDomain.value ? scenarioOf(selectedDomain.value) : undefined)
const selectedCapabilities = computed(() => selectedDomain.value
  ? capabilities.value.filter((cap) => cap.domain === selectedDomain.value?.name).sort((a, b) => a.order - b.order)
  : [])
const selectedRoles = computed(() => splitTags(selectedDomain.value?.executiveRole))
const selectedSystems = computed(() => splitTags(selectedDomain.value?.systems))
const selectedDepartments = computed(() => splitTags(selectedDomain.value?.departments))
const selectedAdjacentDomains = computed(() => {
  const names = new Set<string>()
  for (const match of String(selectedDomain.value?.scopeExclude || '').matchAll(/[（(]([^（）()]+)[）)]/g)) {
    for (const name of splitTags(match[1])) names.add(name)
  }
  return [...names].map((name) => ({ name, domain: domains.value.find((domain) => domain.name === name) }))
    .filter((item): item is { name: string; domain: DomainRecord } => Boolean(item.domain))
})
function dirReadonly(a: Asset) { return a.type === 'DOMAIN_GROUP' }
function findDomain(a: Asset) { return domains.value.find((domain) => String(domain.id) === String(a.id)) }
function findDomainRecord(domain: DomainRecord) { return domains.value.find((item) => String(item.id) === String(domain.id)) }
function selectDomain(domain: DomainRecord) {
  selectedId.value = String(domain.id)
  void router.replace({ query: { ...route.query, domainAsset: String(domain.id) } })
}
function clearDomainAssetQuery() {
  const next = { ...route.query }
  delete next.domainAsset
  return next
}
function backToList() {
  selectedId.value = ''
  void router.replace({ query: clearDomainAssetQuery() })
}
function exportDomains() { saveJson('业务领域清单', domains.value) }

async function waitForTools(): Promise<InstanceType<typeof BusinessMap> | null> {
  for (let attempt = 0; attempt < 30 && !toolsRef.value; attempt += 1) {
    await nextTick()
    if (!toolsRef.value) await new Promise((resolve) => window.setTimeout(resolve, 25))
  }
  return toolsRef.value
}
async function runTools(action: (tools: InstanceType<typeof BusinessMap>) => void) {
  if (!canEdit.value) return
  const tools = await waitForTools()
  if (tools) action(tools)
}
function createDomain() { void runTools((tools) => tools.createBusinessObject()) }
function createDomainFromTemplate() { void runTools((tools) => tools.openTemplates()) }
async function fullDomainAsset(domain: DomainRecord): Promise<Asset> {
  return api<Asset>(`/modeling/assets/${segment(domain.id)}?version=${segment(String(domain.version))}`, { timeout: 60000 })
}
async function openEditDomain(domain: DomainRecord) {
  if (!domain || !canEdit.value || detailBusy.value) return
  detailBusy.value = true
  detailError.value = ''
  try {
    const asset = await fullDomainAsset(findDomainRecord(domain) || domain)
    await runTools((tools) => tools.editBusinessObject(asset))
  } catch (failure) { detailError.value = errorText(failure) }
  finally { detailBusy.value = false }
}
async function openRetireDomain(domain: DomainRecord) {
  if (!domain || !canEdit.value || detailBusy.value) return
  detailBusy.value = true
  detailError.value = ''
  try {
    const asset = await fullDomainAsset(findDomainRecord(domain) || domain)
    await runTools((tools) => tools.retireBusinessObject(asset))
  } catch (failure) { detailError.value = errorText(failure) }
  finally { detailBusy.value = false }
}
async function editDirNode(a: Asset) {
  const domain = findDomain(a)
  if (domain) await openEditDomain(domain)
}
async function retireDirNode(a: Asset) {
  const domain = findDomain(a)
  if (domain) await openRetireDomain(domain)
}

const routeAsset = computed(() => typeof route.query.domainAsset === 'string' ? route.query.domainAsset : '')
watch(routeAsset, (id) => {
  if (!id) { selectedId.value = ''; return }
  if (domains.value.some((domain) => String(domain.id) === id)) selectedId.value = id
}, { immediate: true })

async function loadWorkspace(force = false) {
  const id = ++ticket
  request?.abort()
  request = new AbortController()
  loading.value = true
  error.value = ''
  try {
    let data: DomainWorkspace
    try {
      data = await fetchDomainWorkspace(request.signal, props.baseline)
    } catch (failure) {
      if (!(failure instanceof ApiError) || ![404, 405].includes(failure.status)) throw failure
      data = await fetchDomainWorkspaceFallback(request.signal, props.baseline, force)
    }
    if (id !== ticket) return
    workspace.value = { baselineId: data.baselineId, domains: data.domains || [] }
    const [capResult, processResult] = await Promise.allSettled([
      (async () => {
        try { return await fetchCapabilityWorkspace(request.signal, props.baseline) }
        catch (failure) {
          if (failure instanceof ApiError && [404, 405].includes(failure.status)) return fetchCapabilityWorkspaceFallback(request.signal, props.baseline, force)
          throw failure
        }
      })(),
      api<ProcessScenariosPayload>(`/modeling/process/scenarios${props.baseline ? `?baselineId=${segment(props.baseline)}` : ''}`, { signal: request.signal }),
    ])
    if (id !== ticket) return
    capabilities.value = capResult.status === 'fulfilled' ? (capResult.value as CapabilityWorkspace).capabilities || [] : []
    scenarios.value = processResult.status === 'fulfilled' ? processResult.value.scenarios || [] : []
    const requested = routeAsset.value
    selectedId.value = requested && domains.value.some((domain) => String(domain.id) === requested) ? requested : ''
  } catch (failure) {
    if (id === ticket) error.value = errorText(failure)
  } finally {
    if (id === ticket) loading.value = false
  }
}
watch(() => props.baseline, () => {
  groupFilter.value = ''
  query.value = ''
  page.value = 1
  void loadWorkspace(false)
}, { immediate: true })
watch(() => props.refreshKey, () => { void loadWorkspace(true) })
onBeforeUnmount(() => { ticket += 1; request?.abort() })
</script>

<template>
  <div class="domain-model">
    <ModelBar :metrics="metrics" :readonly="historical">
      <template #controls><ProcessViewSwitch /></template>
      <template #actions>
        <button type="button" class="button primary" :disabled="!canEdit" @click="createDomain"><Plus :size="14" aria-hidden="true" />新增领域</button>
        <button type="button" class="button" :disabled="!canEdit" @click="createDomainFromTemplate"><ListTree :size="14" aria-hidden="true" />从模板新建</button>
        <RouterLink v-if="canEdit" class="button" to="/imports"><Upload :size="14" aria-hidden="true" />导入清单</RouterLink>
        <button v-else type="button" class="button" disabled><Upload :size="14" aria-hidden="true" />导入清单</button>
        <button type="button" class="button" @click="exportDomains"><Download :size="14" aria-hidden="true" />导出清单</button>
      </template>
    </ModelBar>

    <p v-if="error" class="inline-error dm-load-error" role="alert">
      领域模型加载失败：{{ error }}
      <button type="button" class="link" @click="loadWorkspace(false)">重试</button>
    </p>
    <div v-if="loading && !domains.length" class="panel dm-loading" role="status" aria-live="polite">
      <div class="dm-loading-title"><span class="dm-spinner" aria-hidden="true"></span>正在读取领域模型…</div>
      <div class="dm-loading-grid" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
    </div>
    <section v-else-if="!domains.length && !error" class="panel dm-empty"><p>暂无领域数据</p></section>

    <div v-else-if="domains.length" class="domain-layout">
      <DirectoryTree
        ref="dirTree"
        class="dm-tree-panel"
        title="领域目录"
        :rows="dirRows"
        :total="dirRows.length"
        :selected-id="dirSelectedId"
        :meta="dirMeta"
        :editor="canEdit"
        :historical="historical"
        :readonly="dirReadonly"
        hint="点击节点筛选或查看详情 · 方向键浏览目录 · 右键查看操作"
        empty-text="暂无领域目录数据。"
        search-placeholder="查找领域名称或编码"
        @select="selectDirNode"
        @open-detail="selectDirNode"
        @locate="locateDirNode"
        @inline-edit="editDirNode"
        @retire="retireDirNode"
      />
      <main class="dm-main">
        <template v-if="selectedDomain">
          <div class="dm-backrow">
            <button type="button" class="dm-back" @click="backToList"><ArrowLeft :size="14" aria-hidden="true" />返回领域列表</button>
          </div>
          <article class="panel dm-detail">
            <header class="dm-detail-head">
              <div class="dm-detail-topline">
                <div class="dm-tags">
                  <span class="dm-level-chip">{{ selectedDomain.domainLevelName || '未分层领域' }}</span>
                  <span class="dm-class-chip">{{ selectedDomain.serviceClass || '未分类' }}</span>
                  <code>{{ selectedDomain.code }}</code>
                </div>
                <div class="dm-detail-actions">
                  <button type="button" class="button" :disabled="!canEdit || detailBusy" @click="openEditDomain(selectedDomain)"><Pencil :size="14" aria-hidden="true" />编辑领域</button>
                  <button type="button" class="button dm-retire-btn" :disabled="!canEdit || detailBusy" @click="openRetireDomain(selectedDomain)"><Trash2 :size="14" aria-hidden="true" />申请退役</button>
                  <RouterLink v-if="selectedProcess" class="button" :to="{ path: '/business', query: { tab: 'process', domain: selectedDomain.name } }"><Workflow :size="14" aria-hidden="true" />进入流程专题</RouterLink>
                </div>
              </div>
              <h2>{{ selectedDomain.name }}</h2>
              <div class="dm-purpose"><span>目的</span><p>{{ selectedDomain.purpose || '—' }}</p></div>
              <p v-if="detailError" class="inline-error dm-detail-error" role="alert">{{ detailError }}</p>
            </header>
            <dl class="dm-facts">
              <div><dt>领域层级</dt><dd>{{ selectedDomain.domainLevelName || '—' }}</dd></div>
              <div><dt>服务分类</dt><dd>{{ selectedDomain.serviceClass || '—' }}</dd></div>
              <div><dt>流程专题</dt><dd>{{ selectedProcess ? `${selectedProcess.valueStreams} 条价值流 · ${selectedProcess.activities} 个活动` : '暂无对应专题' }}</dd></div>
              <div><dt>关联能力</dt><dd>{{ selectedCapabilities.length }} 项</dd></div>
            </dl>
            <div class="dm-detail-body">
              <section class="dm-prose">
                <h3><span class="dm-mark" aria-hidden="true"></span>定义</h3>
                <p>{{ selectedDomain.definition || '—' }}</p>
              </section>
              <section class="dm-prose">
                <h3><span class="dm-mark is-warm" aria-hidden="true"></span>范围</h3>
                <p>{{ selectedDomain.scope || '—' }}</p>
              </section>
            </div>
            <div class="dm-scope-body">
              <section class="dm-prose">
                <h3>范围包括</h3>
                <p>{{ selectedDomain.scopeInclude || '—' }}</p>
              </section>
              <section class="dm-prose">
                <h3>范围不包括</h3>
                <p>{{ selectedDomain.scopeExclude || '—' }}</p>
              </section>
            </div>
            <section class="dm-capability-text">
              <h3>能力描述</h3>
              <p>{{ selectedDomain.capabilityText || '暂无能力描述' }}</p>
            </section>
            <section class="dm-ownership">
              <div class="dm-owner-col">
                <h3>执行角色</h3>
                <div v-if="selectedRoles.length" class="dm-tag-list"><span v-for="name in selectedRoles" :key="name">{{ name }}</span></div>
                <p v-else class="dm-muted">—</p>
              </div>
              <div class="dm-owner-col">
                <h3>相关部门</h3>
                <div v-if="selectedDepartments.length" class="dm-tag-list"><span v-for="name in selectedDepartments" :key="name">{{ name }}</span></div>
                <p v-else class="dm-muted">—</p>
                <h3 class="dm-second-title">关联系统</h3>
                <div v-if="selectedSystems.length" class="dm-tag-list is-soft"><span v-for="name in selectedSystems" :key="name">{{ name }}</span></div>
                <p v-else class="dm-muted">—</p>
              </div>
            </section>
            <section v-if="selectedAdjacentDomains.length" class="dm-adjacent">
              <h3>边界关联领域</h3>
              <div class="dm-adjacent-list">
                <button v-for="item in selectedAdjacentDomains" :key="item.name" type="button" class="dm-adjacent-link" @click="selectDomain(item.domain)">
                  <strong>{{ item.name }}</strong><span>查看领域 →</span>
                </button>
              </div>
            </section>
            <section class="dm-capabilities">
              <header class="dm-section-head"><h3>关联业务能力 <small>{{ selectedCapabilities.length }} 项</small></h3><span v-if="selectedCapabilities.length">点击进入能力详情</span></header>
              <div v-if="selectedCapabilities.length" class="dm-cap-list">
                <RouterLink v-for="cap in selectedCapabilities" :key="cap.id" class="dm-cap" :to="{ path: '/business', query: { tab: 'capability', asset: cap.id } }">
                  <span class="dm-cap-top"><i class="dm-dot" :class="cap.implementationStatus === '已实现' ? 'is-done' : 'is-todo'" aria-hidden="true"></i><strong>{{ cap.name }}</strong><span class="dm-cap-status" :class="cap.implementationStatus === '已实现' ? 'is-done' : 'is-todo'">{{ cap.implementationStatus || '未标注' }}</span></span>
                  <small>{{ cap.l1 }} / {{ cap.l2 }}</small>
                  <span class="dm-cap-purpose">{{ cap.purpose || '—' }}</span>
                </RouterLink>
              </div>
              <p v-else class="dm-muted">当前未直接关联能力资产，可参考上方能力描述。</p>
            </section>
            <section v-if="selectedProcess" class="dm-process">
              <header class="dm-section-head"><h3>流程专题</h3><RouterLink class="link" :to="{ path: '/business', query: { tab: 'process', domain: selectedDomain.name } }">进入流程专题 →</RouterLink></header>
              <div class="dm-process-stats">
                <span><b>{{ selectedProcess.valueStreams }}</b> 价值流</span><span><b>{{ selectedProcess.activities }}</b> 活动</span><span><b>{{ selectedProcess.tasks }}</b> 任务</span><span><b>{{ selectedProcess.roles }}</b> 角色</span>
              </div>
            </section>
          </article>
        </template>

        <section v-else class="panel dm-list" aria-label="领域列表">
          <header class="dm-list-head">
            <div><h2>{{ groupFilter || '全部领域' }}</h2><span>{{ filteredDomains.length }} 个领域</span></div>
          </header>
          <div class="dm-toolbar">
            <label class="dm-search"><Search :size="14" aria-hidden="true" /><input v-model="query" type="search" placeholder="搜索领域名称、编码、定义、角色、系统或部门" aria-label="搜索领域" /><button v-if="query" type="button" aria-label="清空搜索" @click="query = ''"><X :size="12" aria-hidden="true" /></button></label>
          </div>
          <div v-if="pagedDomains.length" class="dm-grid">
            <button v-for="domain in pagedDomains" :key="domain.id" type="button" class="dm-card" @click="selectDomain(domain)">
              <span class="dm-card-top">
                <span class="dm-level-chip">{{ domain.domainLevelName || '未分层领域' }}</span>
                <span class="dm-class-chip">{{ domain.serviceClass || '未分类' }}</span>
                <span class="dm-card-code">{{ domain.code }}</span>
              </span>
              <strong>{{ domain.name }}</strong>
              <p>{{ domain.purpose || '—' }}</p>
              <span class="dm-card-foot">
                <span class="dm-card-meta">
                  <span v-if="scenarioOf(domain)">流程 {{ scenarioOf(domain)!.activities }} 活动</span>
                  <span v-if="capabilityCount(domain)">能力 {{ capabilityCount(domain) }} 项</span>
                </span>
                <span class="dm-card-link">查看 →</span>
              </span>
            </button>
          </div>
          <div v-else class="dm-empty-list"><p>没有符合条件的领域</p><button type="button" class="link" @click="groupFilter = ''; query = ''">清除筛选</button></div>
          <div v-if="filteredDomains.length > pageSize" class="dm-pagination"><Pagination v-model:page="page" v-model:page-size="pageSize" :total="filteredDomains.length" :sizes="[12, 24, 36, 48]" /></div>
        </section>
      </main>
    </div>

    <BusinessMap
      v-if="domains.length"
      ref="toolsRef"
      :graph="toolGraph"
      :types="['DOMAIN']"
      :editor="editor"
      :historical="historical"
      :relations="false"
      tools-only
    />
  </div>
</template>

<style scoped>
.domain-model { display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr); min-width: 0; }
.dm-load-error { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.dm-loading { padding: 25px 20px; }
.dm-loading-title { display: flex; align-items: center; gap: 8px; color: #71849a; font-size: 13px; }
.dm-spinner { width: 14px; height: 14px; border: 1.5px solid #d7e1eb; border-top-color: #6a8ca8; border-radius: 50%; animation: dm-spin 0.8s linear infinite; }
@keyframes dm-spin { to { transform: rotate(360deg); } }
.dm-loading-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-top: 18px; }
.dm-loading-grid i { display: block; height: 112px; border-radius: 10px; background: linear-gradient(90deg, #f4f7fb 25%, #fbfcfe 37%, #f4f7fb 63%); background-size: 400% 100%; animation: dm-shimmer 1.3s ease infinite; }
@keyframes dm-shimmer { 0% { background-position: 100% 50%; } 100% { background-position: 0 50%; } }
.dm-empty { padding: 44px 20px; text-align: center; color: #7b8da1; font-size: 13px; }
.domain-layout { display: grid; grid-template-columns: clamp(300px, 28%, 400px) minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
.dm-tree-panel { position: sticky; top: 72px; max-height: calc(100dvh - 84px); min-height: 0; }
.dm-main { min-width: 0; display: grid; gap: 10px; }
.dm-backrow { display: flex; align-items: center; }
.dm-back { display: inline-flex; align-items: center; gap: 5px; padding: 2px 0; border: 0; background: none; color: #607b96; font: inherit; font-size: 12px; cursor: pointer; }
.dm-back:hover { color: #b04a36; }
.dm-list { overflow: hidden; }
.dm-list-head { padding: 15px 17px 10px; }
.dm-list-head > div { display: flex; align-items: baseline; gap: 8px; }
.dm-list-head h2 { margin: 0; color: #20364c; font-size: 16px; }
.dm-list-head span { color: #8a99aa; font-size: 11.5px; }
.dm-toolbar { display: flex; padding: 0 16px 12px; border-bottom: 1px solid #edf1f6; }
.dm-search { display: flex; align-items: center; gap: 5px; flex: 1 1 240px; max-width: 420px; min-height: 30px; padding: 0 8px; border: 1px solid #dde6ef; border-radius: 8px; background: #fff; }
.dm-search:focus-within { border-color: #adc3da; box-shadow: 0 0 0 2px rgba(75, 123, 181, 0.1); }
.dm-search > svg { flex: none; color: #8d9aa9; }
.dm-search input { min-width: 0; flex: 1; height: 27px; border: 0; outline: 0; background: transparent; color: #365169; font-size: 11.5px; }
.dm-search input::placeholder { color: #99a8b8; }
.dm-search button { display: inline-grid; place-items: center; width: 18px; height: 18px; padding: 0; border: 0; border-radius: 50%; background: none; color: #8b9aad; cursor: pointer; }
.dm-search button:hover { background: #eef4fa; color: #4e6b86; }
.dm-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; padding: 13px 16px 15px; }
.dm-card { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; min-width: 0; padding: 12px 13px 11px; border: 1px solid #e1e8f0; border-radius: 9px; background: #fff; color: inherit; text-align: left; font: inherit; cursor: pointer; transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease; }
.dm-card:hover { border-color: #b7cddd; box-shadow: 0 3px 10px rgba(47, 82, 112, 0.08); transform: translateY(-1px); }
.dm-card:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.dm-card-top { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; width: 100%; min-width: 0; }
.dm-level-chip { display: inline-flex; align-items: center; flex: none; padding: 1px 6px; border-radius: 999px; background: #eef3fa; color: #4f6e8b; font-size: 10px; font-weight: 600; line-height: 1.65; }
.dm-class-chip { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #7e91a5; font-size: 10px; line-height: 1.65; }
.dm-card-code { margin-left: auto; color: #8a99aa; font-family: var(--font-mono); font-size: 9.5px; }
.dm-card strong { color: #213a53; font-size: 13.5px; font-weight: 650; line-height: 1.45; }
.dm-card p { display: -webkit-box; margin: 0; overflow: hidden; color: #60758b; font-size: 11.5px; line-height: 1.7; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.dm-card-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; width: 100%; margin-top: 2px; }
.dm-card-meta { display: inline-flex; align-items: center; gap: 8px; color: #6e8da7; font-size: 10px; }
.dm-card-link { color: #6485a5; font-size: 10.5px; white-space: nowrap; }
.dm-empty-list { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; min-height: 230px; color: #8b9bae; font-size: 12px; }
.dm-pagination { padding: 0 16px 14px; }
.dm-detail { overflow: hidden; }
.dm-detail-head { padding: 16px 18px 14px; border-bottom: 1px solid #edf1f6; background: linear-gradient(120deg, #f7f9fc, #fff); }
.dm-detail-topline { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px 12px; flex-wrap: wrap; }
.dm-tags { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; min-width: 0; }
.dm-tags code { color: #8191a4; font-family: var(--font-mono); font-size: 10.5px; }
.dm-detail-actions { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-left: auto; }
.dm-detail-actions .button { min-height: 30px; padding: 4px 10px; font-size: 12px; }
.dm-retire-btn { color: #a24a39; }
.dm-retire-btn:hover:not(:disabled) { border-color: #d8aaa0; background: #fff7f5; }
.dm-detail-error { margin-top: 8px; }
.dm-detail-head h2 { margin: 10px 0 8px; color: #20364c; font-size: 24px; line-height: 1.35; }
.dm-purpose { display: flex; align-items: flex-start; gap: 8px; }
.dm-purpose > span { flex: none; padding: 1px 7px; border-radius: 4px; background: #edf4fb; color: #3e6a98; font-size: 10.5px; font-weight: 600; line-height: 17px; white-space: nowrap; }
.dm-purpose p { margin: 0; color: #4e6278; font-size: 12.5px; line-height: 1.8; }
.dm-facts { display: grid; grid-template-columns: 0.8fr 1fr 1.35fr 0.8fr; margin: 0; border-bottom: 1px solid #edf1f6; }
.dm-facts > div { padding: 11px 16px; border-right: 1px solid #edf1f6; min-width: 0; }
.dm-facts > div:last-child { border-right: 0; }
.dm-facts dt { color: #8b99aa; font-size: 10.5px; line-height: 1.5; }
.dm-facts dd { margin: 4px 0 0; color: #2e445a; font-size: 12.5px; line-height: 1.6; }
.dm-detail-body, .dm-scope-body { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); border-bottom: 1px solid #edf1f6; }
.dm-prose { padding: 14px 17px 15px; min-width: 0; }
.dm-prose + .dm-prose { border-left: 1px solid #edf1f6; }
.dm-prose h3, .dm-capability-text h3, .dm-ownership h3, .dm-section-head h3 { display: flex; align-items: center; gap: 6px; margin: 0 0 7px; color: #273d54; font-size: 13px; }
.dm-prose h3 { font-size: 12.5px; }
.dm-mark { width: 3px; height: 13px; border-radius: 2px; background: #b2543b; }
.dm-mark.is-warm { background: #a47b4e; }
.dm-prose p, .dm-capability-text p { margin: 0; color: #52677d; font-size: 12px; line-height: 1.85; white-space: pre-wrap; overflow-wrap: anywhere; }
.dm-capability-text { padding: 14px 17px 15px; border-bottom: 1px solid #edf1f6; background: #fbfdff; }
.dm-ownership { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); border-bottom: 1px solid #edf1f6; }
.dm-owner-col { padding: 14px 17px 15px; min-width: 0; }
.dm-owner-col + .dm-owner-col { border-left: 1px solid #edf1f6; }
.dm-second-title { margin-top: 13px !important; }
.dm-tag-list { display: flex; flex-wrap: wrap; gap: 5px; }
.dm-tag-list span { padding: 2px 7px; border: 1px solid #e0e9f1; border-radius: 5px; background: #f7fafc; color: #48647d; font-size: 11px; line-height: 1.6; }
.dm-tag-list.is-soft span { border-color: #e8e4db; background: #fcfaf6; color: #716858; }
.dm-muted { margin: 0; color: #8b9aab; font-size: 11.5px; }
.dm-capabilities, .dm-process { padding: 14px 17px 16px; }
.dm-adjacent { padding: 14px 17px 2px; }
.dm-adjacent h3 { margin: 0 0 8px; color: #273d54; font-size: 13px; }
.dm-adjacent-list { display: flex; flex-wrap: wrap; gap: 6px; }
.dm-adjacent-link { display: inline-flex; align-items: center; gap: 7px; padding: 5px 9px; border: 1px solid #d9e5ef; border-radius: 7px; background: #f9fcff; color: #315a7b; font: inherit; font-size: 11.5px; cursor: pointer; }
.dm-adjacent-link:hover { border-color: #aac4da; background: #f1f8fd; }
.dm-adjacent-link span { color: #748fa8; font-size: 10px; }
.dm-section-head { display: flex; align-items: baseline; justify-content: space-between; gap: 8px; flex-wrap: wrap; margin-bottom: 8px; }
.dm-section-head h3 { margin: 0; }
.dm-section-head small { margin-left: 3px; color: #8c99aa; font-size: 10.5px; font-weight: 500; }
.dm-section-head > span { color: #8b9aab; font-size: 11px; }
.dm-cap-list { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.dm-cap { display: flex; flex-direction: column; gap: 4px; min-width: 0; padding: 10px 12px 9px; border: 1px solid #e1e8f0; border-radius: 8px; background: #fff; color: inherit; text-decoration: none; transition: border-color 0.16s ease, background-color 0.16s ease; }
.dm-cap:hover { border-color: #b7cddd; background: #fafdff; }
.dm-cap:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.dm-cap-top { display: flex; align-items: center; gap: 6px; min-width: 0; }
.dm-dot { flex: none; width: 6px; height: 6px; border-radius: 50%; }
.dm-dot.is-done { background: #4f9a72; }
.dm-dot.is-todo { background: #c4914c; }
.dm-cap-top strong { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #2c465f; font-size: 12.5px; font-weight: 600; line-height: 1.5; }
.dm-cap-status { flex: none; margin-left: auto; padding: 1px 5px; border-radius: 999px; font-size: 9.5px; font-weight: 600; line-height: 1.65; }
.dm-cap-status.is-done { background: #eaf6ef; color: #2d7c53; }
.dm-cap-status.is-todo { background: #fff3df; color: #976321; }
.dm-cap small { color: #8a99aa; font-size: 10px; line-height: 1.45; }
.dm-cap-purpose { display: -webkit-box; overflow: hidden; color: #62788e; font-size: 11px; line-height: 1.65; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.dm-process { border-top: 1px solid #edf1f6; }
.dm-process-stats { display: flex; flex-wrap: wrap; gap: 8px; }
.dm-process-stats span { padding: 5px 9px; border: 1px solid #e1e8f0; border-radius: 7px; background: #fbfdff; color: #6e8399; font-size: 11px; }
.dm-process-stats b { color: #2d4f6e; font-size: 13px; font-variant-numeric: tabular-nums; }
@media (max-width: 900px) { .domain-layout { grid-template-columns: minmax(0, 1fr); } .dm-tree-panel { position: static; max-height: 360px; } .dm-grid, .dm-cap-list { grid-template-columns: minmax(0, 1fr); } .dm-facts { grid-template-columns: repeat(2, minmax(0, 1fr)); } .dm-facts > div:nth-child(2) { border-right: 0; } .dm-facts > div:nth-child(-n + 2) { border-bottom: 1px solid #edf1f6; } .dm-detail-body, .dm-scope-body, .dm-ownership { grid-template-columns: minmax(0, 1fr); } .dm-prose + .dm-prose, .dm-owner-col + .dm-owner-col { border-left: 0; border-top: 1px solid #edf1f6; } }
</style>
