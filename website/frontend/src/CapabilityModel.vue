<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Download, ListTree, Plus, Search, Upload, X, Pencil, Trash2 } from 'lucide-vue-next'
import { ApiError, api, errorText, segment, type Asset } from './api'
import {
  capabilityToolGraph, fetchCapabilityWorkspace, fetchCapabilityWorkspaceFallback,
  type CapabilityRecord, type CapabilityRequirement, type CapabilityWorkspace,
} from './capabilityModel'
import { saveJson } from './businessModel'
import BusinessMap from './BusinessMap.vue'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import CapabilityCpc from './CapabilityCpc.vue'
import ModelBar from './ModelBar.vue'
import ModelAddDrawer, { type ModelAddOption } from './ModelAddDrawer.vue'
import ModelImportDrawer from './ModelImportDrawer.vue'
import ModelEditDrawer from './ModelEditDrawer.vue'
import ModelPdsList, { type PdsListRow } from './ModelPdsList.vue'
import ModelSelect from './ModelSelect.vue'
import ModelSearchWindow from './ModelSearchWindow.vue'
import ModelRowPreview from './ModelRowPreview.vue'
import ModelStandbyDrawer from './ModelStandbyDrawer.vue'
import PdsSection from './PdsSection.vue'
import { PDS_SEARCH_FIELDS, matchesModelSearch, type SearchCondition, type SearchField } from './modelSearch'
import { domainRoute, resolveReferenceAsset } from './modelReference'
import Pagination from './Pagination.vue'
import RequirementModel from './RequirementModel.vue'
import { BUSINESS_COMPONENTS, businessComponentByName } from './businessComponents'

const props = withDefaults(defineProps<{
  editor?: boolean
  historical?: boolean
  baseline?: string
  refreshKey?: number
}>(), { editor: false, historical: false, baseline: '', refreshKey: 0 })
const route = useRoute(), router = useRouter()

const workspace = ref<CapabilityWorkspace>({ capabilities: [], requirements: [], domains: [] })
const loading = ref(true), error = ref('')
const manualOpen = ref(false)
const manualAsset = shallowRef<Asset>()
const standbyOpen = ref(false)
const addOpen = ref(false)
const importOpen = ref(false)
type CapabilityViewMode = 'overview' | 'directory' | 'requirements'
const viewMode = ref<CapabilityViewMode>('overview')
const l1Filter = ref(''), l2Filter = ref('')
const domainFilter = ref('')
const statusFilter = ref<'ALL' | 'DONE' | 'TODO'>('ALL')
const query = ref('')
const searchConditions = ref<SearchCondition[]>([])
const capabilityLevelFilter = ref('')
type CapabilityDimension = 'hierarchy' | 'component'
const dimension = ref<CapabilityDimension>('hierarchy')
const selectedComponentName = ref('')
const componentQuery = ref('')
const componentSearchConditions = ref<SearchCondition[]>([])
const componentCategoryFilter = ref('')
const componentGroupFilter = ref('')
const componentPage = ref(1)
const componentPageSize = ref(24)
const previewRow = ref<PdsListRow | null>(null)
const page = ref(1), pageSize = ref(24)
const selectedId = ref('')
const dirTree = ref<InstanceType<typeof DirectoryTree> | null>(null)
const toolsRef = ref<InstanceType<typeof BusinessMap> | null>(null)
const requirementViewRef = ref<InstanceType<typeof RequirementModel> | null>(null)
const detailBusy = ref(false), detailError = ref('')
const jumpBusy = ref(''), jumpNotice = ref('')
let activityJumpTicket = 0
let ticket = 0
let request: AbortController | undefined

const capabilities = computed(() => workspace.value.capabilities)
const requirements = computed(() => workspace.value.requirements)
const canEdit = computed(() => props.editor && !props.historical)
const isDone = (cap: CapabilityRecord) => cap.implementationStatus === '已实现'
const implementedCount = computed(() => capabilities.value.filter(isDone).length)
const todoCount = computed(() => capabilities.value.length - implementedCount.value)

const splitNames = (value?: string) => Array.from(new Set(String(value || '')
  .split(/[、,，;；\n]+/).map((part) => part.trim()).filter(Boolean)))
const requirementsByCapability = computed(() => {
  const names = new Map(capabilities.value.map((cap) => [cap.name, cap]))
  const map = new Map<string, CapabilityRequirement[]>()
  for (const requirement of requirements.value) {
    for (const name of splitNames(requirement.relatedCapabilities)) {
      if (!names.has(name)) continue
      const list = map.get(name) || []
      list.push(requirement)
      map.set(name, list)
    }
  }
  return map
})
const reqCount = (cap: CapabilityRecord) => requirementsByCapability.value.get(cap.name)?.length || 0

interface CapabilityL2Group { name: string; order: number; total: number; done: number; percent: number; items: CapabilityRecord[] }
interface CapabilityL1Group { name: string; order: number; total: number; done: number; percent: number; groups: CapabilityL2Group[] }
const hierarchy = computed<CapabilityL1Group[]>(() => {
  const map = new Map<string, { name: string; order: number; total: number; done: number; groups: Map<string, { name: string; order: number; total: number; done: number; items: CapabilityRecord[] }> }>()
  for (const cap of [...capabilities.value].sort((a, b) => a.order - b.order)) {
    const l1Name = cap.l1 || '未归类', l2Name = cap.l2 || '未归类', order = Number(cap.order) || 9999
    let l1 = map.get(l1Name)
    if (!l1) {
      l1 = { name: l1Name, order, total: 0, done: 0, groups: new Map() }
      map.set(l1Name, l1)
    }
    let l2 = l1.groups.get(l2Name)
    if (!l2) {
      l2 = { name: l2Name, order, total: 0, done: 0, items: [] }
      l1.groups.set(l2Name, l2)
    }
    l1.total += 1
    l2.total += 1
    l2.items.push(cap)
    if (isDone(cap)) { l1.done += 1; l2.done += 1 }
  }
  return [...map.values()].sort((a, b) => a.order - b.order).map((l1) => ({
    name: l1.name, order: l1.order, total: l1.total, done: l1.done,
    percent: l1.total ? Math.round((l1.done / l1.total) * 100) : 0,
    groups: [...l1.groups.values()].sort((a, b) => a.order - b.order).map((l2) => ({
      name: l2.name, order: l2.order, total: l2.total, done: l2.done, items: l2.items,
      percent: l2.total ? Math.round((l2.done / l2.total) * 100) : 0,
    })),
  }))
})
const l2Count = computed(() => hierarchy.value.reduce((total, group) => total + group.groups.length, 0))
const allPercent = computed(() => capabilities.value.length ? Math.round((implementedCount.value / capabilities.value.length) * 100) : 0)
const l1GroupId = (name: string) => `capability-l1:${name}`
const l2GroupId = (l1: string, l2: string) => `capability-l2:${l1}:${l2}`
function groupAsset(id: string, name: string, level: 'L1' | 'L2', l1: string, l2 = ''): Asset {
  return { id, code: '', name, domain: 'BUSINESS', type: 'CAPABILITY_GROUP', status: 'ACTIVE', version: 0, orgId: '', attributes: { level, l1, l2 } }
}
function directoryAsset(cap: CapabilityRecord): Asset {
  return {
    id: cap.id, code: cap.code, name: cap.name, domain: 'BUSINESS', type: 'CAPABILITY', status: 'ACTIVE',
    version: cap.version, orgId: '', attributes: { level: cap.level || 'L3' },
  }
}
const dirRows = computed<DirRow[]>(() => {
  const rows: DirRow[] = []
  for (const group of hierarchy.value) {
    const l1Start = rows.length
    const l1Id = l1GroupId(group.name)
    rows.push({ a: groupAsset(l1Id, group.name, 'L1', group.name), depth: 0, count: 0, end: 0 })
    let l2Count = 0
    for (const sub of group.groups) {
      l2Count += 1
      const l2Id = l2GroupId(group.name, sub.name)
      const l2Start = rows.length
      rows.push({ a: groupAsset(l2Id, sub.name, 'L2', group.name, sub.name), depth: 1, count: sub.items.length, end: 0 })
      for (const cap of sub.items) rows.push({ a: directoryAsset(cap), depth: 2, count: 0, end: rows.length + 1 })
      rows[l2Start].end = rows.length
    }
    rows[l1Start].count = l2Count
    rows[l1Start].end = rows.length
  }
  return rows
})
function dirMeta(a: Asset): DirMeta {
  if (a.type === 'CAPABILITY_GROUP') {
    const level = String(a.attributes?.level || 'L1')
    return { level, tag: level === 'L1' ? '一级业务能力' : '二级业务能力' }
  }
  return { level: String(a.attributes?.level || 'L3'), tag: '三级业务能力', code: a.code }
}
const dirSelectedId = computed(() => selectedId.value
  || (l2Filter.value ? l2GroupId(l1Filter.value, l2Filter.value) : l1Filter.value ? l1GroupId(l1Filter.value) : ''))
const capabilityMetrics = computed(() => {
  const empty = loading.value && !capabilities.value.length
  return [
    { value: empty ? '…' : hierarchy.value.length, label: '个一级能力' },
    { value: empty ? '…' : l2Count.value, label: '个二级能力' },
    { value: empty ? '…' : capabilities.value.length, label: '项三级能力' },
    { value: empty ? '…' : implementedCount.value, label: '项已实现' },
    { value: empty ? '…' : todoCount.value, label: '项未实现' },
  ]
})
const requirementViewMetrics = computed(() => {
  const empty = loading.value && !requirements.value.length
  const counts = { '高': 0, '中': 0, '低': 0 }
  for (const req of requirements.value) if (req.priority in counts) counts[req.priority as keyof typeof counts] += 1
  const capNames = new Set(capabilities.value.map((cap) => cap.name))
  const linked = new Set(requirements.value.flatMap((req) => splitNames(req.relatedCapabilities))
    .filter((name) => capNames.has(name))).size
  return [
    { value: empty ? '…' : requirements.value.length, label: '项高阶需求' },
    { value: empty ? '…' : counts['高'], label: '项高优先级' },
    { value: empty ? '…' : counts['中'], label: '项中优先级' },
    { value: empty ? '…' : counts['低'], label: '项低优先级' },
    { value: empty ? '…' : linked, label: '项关联能力' },
  ]
})
const modelBarMetrics = computed(() => viewMode.value === 'requirements' ? requirementViewMetrics.value : capabilityMetrics.value)
const newRequirementLink = { path: '/modeling', query: { new: '1', domain: 'BUSINESS', type: 'HIGH_REQUIREMENT' } }
const domainOptions = computed(() => {
  const counts = new Map<string, number>()
  for (const cap of capabilities.value) {
    const name = cap.domain || '未归领域'
    counts.set(name, (counts.get(name) || 0) + 1)
  }
  return [...counts.entries()].map(([name, count]) => ({ name, count }))
    .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'))
})
const domainFilterOptions = computed(() => [
  { value: '', label: `全部领域（${capabilities.value.length}）` },
  ...domainOptions.value.map((option) => ({ value: option.name, label: `${option.name}（${option.count}）` })),
])

const selectedCapability = computed(() => capabilities.value.find((cap) => String(cap.id) === selectedId.value) || null)
const selectedRequirements = computed(() => selectedCapability.value ? requirementsByCapability.value.get(selectedCapability.value.name) || [] : [])
const selectedSiblings = computed(() => selectedCapability.value
  ? capabilities.value.filter((cap) => cap.l1 === selectedCapability.value!.l1 && cap.l2 === selectedCapability.value!.l2 && String(cap.id) !== selectedId.value).sort((a, b) => a.order - b.order)
  : [])
const selectedOwners = computed(() => splitNames(selectedCapability.value?.ownerDepartment))
const selectedComponents = computed(() => splitNames(selectedCapability.value?.responsibleComponentText))
const selectedActivities = computed(() => splitNames(selectedCapability.value?.responsibleActivityText))

// 现有能力的「责任组件」中，部分是业务组件清单的简称或旧称；仅保留语义明确的对应关系。
const componentAliases: Record<string, string[]> = {
  '存款': ['存款管理'],
  '账户': ['账户管理'],
  '结算账户': ['账户管理'],
  '资金集中管理': ['资金池管理'],
  '现金管理': ['资金池管理'],
  '产品定价': ['定价管理'],
  '利率定价': ['定价管理'],
  '投资组合': ['投资管理'],
  '数据资产管理': ['数智管理'],
  '票据': ['票据承兑', '贴现'],
}
function resolvedComponentNames(token: string): string[] {
  if (businessComponentByName.has(token)) return [token]
  return componentAliases[token] || []
}
function capabilityComponentNames(cap: CapabilityRecord): string[] {
  const names = new Set<string>()
  for (const token of splitNames(cap.responsibleComponentText)) {
    for (const name of resolvedComponentNames(token)) names.add(name)
  }
  return [...names]
}
const capabilityComponents = computed(() => {
  const map = new Map<string, string[]>()
  for (const cap of capabilities.value) map.set(String(cap.id), capabilityComponentNames(cap))
  return map
})
const capabilitiesByComponent = computed(() => {
  const map = new Map<string, CapabilityRecord[]>()
  for (const cap of capabilities.value) {
    for (const name of capabilityComponents.value.get(String(cap.id)) || []) {
      const list = map.get(name) || []
      list.push(cap)
      map.set(name, list)
    }
  }
  return map
})
const selectedComponent = computed(() => BUSINESS_COMPONENTS.find((component) => component.name === selectedComponentName.value) || null)
const capabilityMainStateKey = computed(() => {
  if (dimension.value === 'component') {
    return selectedComponentName.value ? `component:${selectedComponentName.value}` : 'component-list'
  }
  if (selectedId.value) return `capability:${selectedId.value}`
  if (viewMode.value === 'overview') return 'capability-overview'
  return 'capability-list'
})
const componentCategories = [...new Set(BUSINESS_COMPONENTS.map((component) => component.category))]
const componentCategoryFilterOptions = computed(() => [
  { value: '', label: '全部一级分类' },
  ...componentCategories.map((category) => ({ value: category, label: category })),
])
const componentGroupFilterOptions = computed(() => {
  const groups = [...new Set(BUSINESS_COMPONENTS
    .filter((component) => !componentCategoryFilter.value || component.category === componentCategoryFilter.value)
    .map((component) => component.group))]
  return [{ value: '', label: '全部二级分组' }, ...groups.map((group) => ({ value: group, label: group }))]
})
const businessComponentSearchFields: SearchField[] = [
  { key: 'seqText', label: '序号' },
  { key: 'category', label: '一级分类' },
  { key: 'group', label: '二级分组' },
  { key: 'name', label: '业务组件' },
  { key: 'description', label: '财务公司视角说明' },
  { key: 'relatedCapabilityNames', label: '关联能力' },
]
function businessComponentSearchValues(component: (typeof BUSINESS_COMPONENTS)[number]) {
  const related = capabilitiesByComponent.value.get(component.name) || []
  return {
    ...component,
    seqText: String(component.seq),
    relatedCapabilityNames: related.map((cap) => `${cap.name} ${cap.code}`).join(' '),
  }
}
const filteredBusinessComponents = computed(() => BUSINESS_COMPONENTS.filter((component) => {
  if (componentCategoryFilter.value && component.category !== componentCategoryFilter.value) return false
  if (componentGroupFilter.value && component.group !== componentGroupFilter.value) return false
  return matchesModelSearch(businessComponentSearchValues(component), componentQuery.value, componentSearchConditions.value)
}))
const pagedBusinessComponents = computed(() =>
  filteredBusinessComponents.value.slice((componentPage.value - 1) * componentPageSize.value, componentPage.value * componentPageSize.value))
function clearBusinessComponentFilters() {
  componentCategoryFilter.value = ''
  componentGroupFilter.value = ''
  componentQuery.value = ''
  componentSearchConditions.value = []
  componentPage.value = 1
}

function businessComponentCategoryAsset(category: string): Asset {
  return { id: `business-component-category:${category}`, code: '', name: category, domain: 'BUSINESS', type: 'BUSINESS_COMPONENT_CATEGORY', status: 'ACTIVE', version: 0, orgId: '', attributes: {} }
}
function businessComponentGroupAsset(category: string, group: string): Asset {
  return { id: `business-component-group:${category}:${group}`, code: '', name: group, domain: 'BUSINESS', type: 'BUSINESS_COMPONENT_GROUP', status: 'ACTIVE', version: 0, orgId: '', attributes: { category } }
}
const businessComponentDirectoryId = (name: string) => `business-component:${name}`
function businessComponentDirectoryAsset(component: (typeof BUSINESS_COMPONENTS)[number]): Asset {
  return { id: businessComponentDirectoryId(component.name), code: '', name: component.name, domain: 'BUSINESS', type: 'BUSINESS_COMPONENT', status: 'ACTIVE', version: 0, orgId: '', attributes: { seq: component.seq, category: component.category, group: component.group } }
}
const businessComponentDirRows = computed<DirRow[]>(() => {
  const rows: DirRow[] = []
  for (const category of componentCategories) {
    const categoryItems = BUSINESS_COMPONENTS.filter((component) => component.category === category)
    const groups = [...new Set(categoryItems.map((component) => component.group))]
    const categoryStart = rows.length
    rows.push({ a: businessComponentCategoryAsset(category), depth: 0, count: groups.length, end: 0 })
    for (const group of groups) {
      const groupItems = categoryItems.filter((component) => component.group === group)
      const groupStart = rows.length
      rows.push({ a: businessComponentGroupAsset(category, group), depth: 1, count: groupItems.length, end: 0 })
      for (const component of groupItems) {
        rows.push({ a: businessComponentDirectoryAsset(component), depth: 2, count: 0, end: rows.length + 1 })
      }
      rows[groupStart].end = rows.length
    }
    rows[categoryStart].end = rows.length
  }
  return rows
})
function businessComponentDirMeta(a: Asset): DirMeta {
  if (a.type === 'BUSINESS_COMPONENT_CATEGORY') return { tag: '一级分类' }
  if (a.type === 'BUSINESS_COMPONENT_GROUP') return { tag: '二级分组' }
  return { tag: '业务组件' }
}
function businessComponentDirReadonly(a: Asset) { return a.type !== 'BUSINESS_COMPONENT' }
function businessComponentDirExpandOnly(a: Asset) { return a.type !== 'BUSINESS_COMPONENT' }
const businessComponentDirSelectedId = computed(() => selectedComponentName.value
  ? businessComponentDirectoryId(selectedComponentName.value) : '')
const displayDirRows = computed(() => dimension.value === 'hierarchy' ? dirRows.value : businessComponentDirRows.value)
const displayDirSelectedId = computed(() => dimension.value === 'hierarchy' ? dirSelectedId.value : businessComponentDirSelectedId.value)
function selectComponentDirectoryNode(a: Asset) {
  if (a.type !== 'BUSINESS_COMPONENT') return
  if (BUSINESS_COMPONENTS.some((component) => component.name === a.name)) openBusinessComponent(a.name)
}
function openBusinessComponent(name: string) {
  if (!businessComponentByName.has(name)) return
  selectedComponentName.value = name
  viewMode.value = 'directory'
  dimension.value = 'component'
  const nextQuery: Record<string, any> = { ...route.query, dimension: 'component', component: name }
  delete nextQuery.asset
  void router.replace({ query: nextQuery })
}
function openCapabilityComponent(name: string) {
  jumpNotice.value = ''
  const names = resolvedComponentNames(name)
  if (!names.length) {
    jumpNotice.value = `未找到业务组件：${name}`
    return
  }
  if (names.length > 1) {
    jumpNotice.value = `“${name}”对应多个业务组件：${names.join('、')}`
    return
  }
  openBusinessComponent(names[0])
}
async function openCapabilityActivity(name: string) {
  if (jumpBusy.value) return
  const ticket = ++activityJumpTicket
  jumpNotice.value = ''
  jumpBusy.value = `activity:${name}`
  try {
    const asset = await resolveReferenceAsset(name, { type: 'PROCESS', level: 'L3' }, {
      topic: selectedCapability.value?.domain || '',
    })
    if (ticket !== activityJumpTicket) return
    if (!asset) {
      jumpNotice.value = `未找到与当前领域匹配的流程活动：${name}`
      return
    }
    await router.push({ path: '/business', query: { tab: 'process', asset: String(asset.id) } })
  } catch (failure) {
    if (ticket === activityJumpTicket) jumpNotice.value = errorText(failure)
  } finally {
    if (ticket === activityJumpTicket) jumpBusy.value = ''
  }
}
watch(componentCategoryFilter, () => {
  if (componentGroupFilter.value && !componentGroupFilterOptions.value.some((option) => option.value === componentGroupFilter.value)) {
    componentGroupFilter.value = ''
  }
  componentPage.value = 1
})
watch([componentGroupFilter, componentQuery, componentSearchConditions], () => { componentPage.value = 1 })

const scopedCapabilities = computed(() => capabilities.value.filter((cap) =>
  (!l1Filter.value || cap.l1 === l1Filter.value)
  && (!l2Filter.value || cap.l2 === l2Filter.value)
  && (!domainFilter.value || (cap.domain || '未归领域') === domainFilter.value)))
const scopeTitle = computed(() => l2Filter.value ? `${l1Filter.value} / ${l2Filter.value}` : l1Filter.value || domainFilter.value || '全部能力')
const scopedCounts = computed(() => {
  const done = scopedCapabilities.value.filter(isDone).length
  return { all: scopedCapabilities.value.length, done, todo: scopedCapabilities.value.length - done }
})
const capabilityLevelOptions = computed(() => [...new Set(capabilities.value.map((cap) => cap.level || 'L3'))].sort())
const capabilityLevelFilterOptions = computed(() => [
  { value: '', label: '全部层级' },
  ...capabilityLevelOptions.value.map((name) => ({ value: name, label: name })),
])
const filteredCapabilities = computed(() => {
  return scopedCapabilities.value.filter((cap) => {
    if (statusFilter.value === 'DONE' && !isDone(cap)) return false
    if (statusFilter.value === 'TODO' && isDone(cap)) return false
    if (capabilityLevelFilter.value && (cap.level || 'L3') !== capabilityLevelFilter.value) return false
    return matchesModelSearch({
      code: cap.code, name: cap.name, purpose: cap.purpose, definition: cap.definition, scope: cap.scope,
      levelLabel: cap.level || 'L3', domain: cap.domain, l1: cap.l1, l2: cap.l2, owner: cap.ownerDepartment,
      component: cap.responsibleComponentText, activity: cap.responsibleActivityText, source: cap.sourceBasis,
    }, query.value, searchConditions.value)
  }).sort((a, b) => a.order - b.order)
})
const pagedCapabilities = computed(() => filteredCapabilities.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
function capabilityListRow(cap: CapabilityRecord): PdsListRow {
  return {
    id: String(cap.id), code: cap.code, name: cap.name, level: cap.level || 'L3',
    purpose: cap.purpose, definition: cap.definition, scope: cap.scope,
  }
}
const capabilityListRows = computed<PdsListRow[]>(() => pagedCapabilities.value.map(capabilityListRow))
const capabilityMeasureRows = computed<PdsListRow[]>(() => filteredCapabilities.value.map(capabilityListRow))
function selectCapabilityRow(row: PdsListRow) {
  previewRow.value = row
}
function goCapabilityPreview() {
  const row = previewRow.value
  if (!row) return
  previewRow.value = null
  const cap = capabilities.value.find((item) => String(item.id) === row.id)
  if (cap) selectCapability(cap)
}
watch([l1Filter, l2Filter, domainFilter, statusFilter, capabilityLevelFilter, query, searchConditions], () => { page.value = 1 })

const toolGraph = computed(() => capabilityToolGraph(workspace.value))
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
function createCapability() {
  if (!canEdit.value) return
  manualAsset.value = undefined
  manualOpen.value = true
}
function createCapabilityFromTemplate() { void runTools((tools) => tools.openTemplates()) }

const createOptions = computed<ModelAddOption[]>(() => [
      { key: 'blank', title: '新增能力', description: '新建业务能力并维护责任组件与责任活动', icon: Plus },
  {
    key: 'template',
    title: '从模板新建',
    description: loading.value ? '正在读取能力数据，请稍候' : capabilities.value.length ? '选择已发布模板快速创建' : '暂无可用于模板新建的能力',
    icon: ListTree,
    disabled: loading.value || !capabilities.value.length,
  },
])

async function chooseCreate(key: string) {
  addOpen.value = false
  await nextTick()
  if (key === 'template') createCapabilityFromTemplate()
  else createCapability()
}

async function fullCapabilityAsset(cap: CapabilityRecord): Promise<Asset> {
  return api<Asset>(`/modeling/assets/${segment(cap.id)}?version=${segment(String(cap.version))}`, { timeout: 60000 })
}
async function openEditCapability(cap: CapabilityRecord) {
  if (!cap || !canEdit.value || detailBusy.value) return
  detailBusy.value = true
  detailError.value = ''
  try {
    const asset = await fullCapabilityAsset(cap)
    manualAsset.value = asset
    manualOpen.value = true
  } catch (failure) { detailError.value = errorText(failure) }
  finally { detailBusy.value = false }
}
async function editSelectedCapability() {
  if (selectedCapability.value) await openEditCapability(selectedCapability.value)
}
async function openRetireCapability(cap: CapabilityRecord) {
  if (!cap || !canEdit.value || detailBusy.value) return
  detailBusy.value = true
  detailError.value = ''
  try {
    const asset = await fullCapabilityAsset(cap)
    await runTools((tools) => tools.retireBusinessObject(asset))
  } catch (failure) { detailError.value = errorText(failure) }
  finally { detailBusy.value = false }
}
async function retireSelectedCapability() {
  if (selectedCapability.value) await openRetireCapability(selectedCapability.value)
}
function exportCapabilities() { saveJson('能力清单', capabilities.value) }

const routeAsset = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
watch(routeAsset, (id) => {
  if (!id) { selectedId.value = ''; return }
  if (capabilities.value.some((cap) => String(cap.id) === id)) selectedId.value = id
}, { immediate: true })
function selectCapability(cap: CapabilityRecord) {
  selectedId.value = String(cap.id)
  detailError.value = ''
  const nextQuery: Record<string, any> = { ...route.query, asset: String(cap.id) }
  delete nextQuery.dimension
  delete nextQuery.component
  void router.replace({ query: nextQuery })
}
function clearAssetQuery() {
  const next = { ...route.query }
  delete next.asset
  return next
}
function backToList() {
  selectedId.value = ''
  detailError.value = ''
  void router.replace({ query: clearAssetQuery() })
}
function backToComponentList() {
  selectedComponentName.value = ''
  const nextQuery: Record<string, any> = { ...route.query, dimension: 'component' }
  delete nextQuery.component
  delete nextQuery.asset
  void router.replace({ query: nextQuery })
}
function resetListFilters() {
  domainFilter.value = ''
  statusFilter.value = 'ALL'
  query.value = ''
  searchConditions.value = []
  capabilityLevelFilter.value = ''
  page.value = 1
  if (selectedId.value) backToList()
}
function chooseAll() {
  dirTree.value?.clearSearch()
  l1Filter.value = ''
  l2Filter.value = ''
  viewMode.value = 'directory'
  resetListFilters()
}
function chooseL1(name: string) {
  l1Filter.value = name
  l2Filter.value = ''
  viewMode.value = 'directory'
  resetListFilters()
}
function chooseL2(l1: string, l2: string) {
  l1Filter.value = l1
  l2Filter.value = l2
  viewMode.value = 'directory'
  resetListFilters()
}
function selectDirNode(a: Asset) {
  if (dimension.value === 'component') {
    selectComponentDirectoryNode(a)
    return
  }
  if (a.type === 'CAPABILITY_GROUP') {
    const level = String(a.attributes?.level || 'L1')
    if (level === 'L1') chooseL1(a.name)
    else chooseL2(String(a.attributes?.l1 || ''), a.name)
    return
  }
  const cap = capabilities.value.find((item) => String(item.id) === String(a.id))
  if (cap) selectCapability(cap)
}
function dirCapability(a: Asset) {
  return capabilities.value.find((item) => String(item.id) === String(a.id))
}
function dirReadonly(a: Asset) { return a.type === 'CAPABILITY_GROUP' }
function dirExpandOnly(a: Asset) { return a.type === 'CAPABILITY_GROUP' }
async function locateDirNode(a: Asset) {
  if (dimension.value === 'component') {
    selectComponentDirectoryNode(a)
    return
  }
  if (a.type === 'CAPABILITY_GROUP') {
    const level = String(a.attributes?.level || 'L1')
    if (level === 'L1') chooseL1(a.name)
    else chooseL2(String(a.attributes?.l1 || ''), a.name)
    return
  }
  const cap = dirCapability(a)
  if (!cap) return
  l1Filter.value = cap.l1
  l2Filter.value = cap.l2
  domainFilter.value = ''
  statusFilter.value = 'ALL'
  query.value = ''
  viewMode.value = 'directory'
  if (selectedId.value) backToList()
  await nextTick()
  const index = filteredCapabilities.value.findIndex((item) => String(item.id) === String(cap.id))
  if (index >= 0) page.value = Math.floor(index / pageSize.value) + 1
}
async function editDirNode(a: Asset) {
  const cap = dirCapability(a)
  if (cap) await openEditCapability(cap)
}
async function retireDirNode(a: Asset) {
  const cap = dirCapability(a)
  if (cap) await openRetireCapability(cap)
}
watch(dirTree, async (tree) => {
  if (!tree) return
  await nextTick()
  tree.collapseAll()
})
function setViewMode(mode: CapabilityViewMode) {
  if (viewMode.value === mode && !selectedId.value) return
  const previous = viewMode.value
  viewMode.value = mode
  const nextQuery: Record<string, any> = { ...route.query }
  let queryChanged = false
  if (mode !== 'directory' && dimension.value === 'component') {
    dimension.value = 'hierarchy'
    selectedComponentName.value = ''
    delete nextQuery.dimension
    delete nextQuery.component
    queryChanged = true
  }
  if (selectedId.value) {
    selectedId.value = ''
    detailError.value = ''
    if (Object.hasOwn(nextQuery, 'asset')) {
      delete nextQuery.asset
      queryChanged = true
    }
  }
  if (previous === 'requirements' && mode !== 'requirements'
    && requirements.value.some((req) => String(req.id) === routeAsset.value)) {
    if (Object.hasOwn(nextQuery, 'asset')) {
      delete nextQuery.asset
      queryChanged = true
    }
  }
  if (queryChanged) void router.replace({ query: nextQuery })
}
async function setDimension(next: CapabilityDimension) {
  if (dimension.value === next) return
  dimension.value = next
  selectedId.value = ''
  selectedComponentName.value = ''
  detailError.value = ''
  viewMode.value = 'directory'
  const nextQuery = { ...route.query }
  if (next === 'component') {
    nextQuery.dimension = 'component'
  } else {
    delete nextQuery.dimension
    delete nextQuery.component
  }
  delete nextQuery.component
  delete nextQuery.asset
  void router.replace({ query: nextQuery })
  await nextTick()
  dirTree.value?.clearSearch()
  dirTree.value?.collapseAll()
}
async function openCapabilityFromComponent(cap: CapabilityRecord) {
  dimension.value = 'hierarchy'
  selectedComponentName.value = ''
  viewMode.value = 'directory'
  await nextTick()
  selectCapability(cap)
  await nextTick()
  dirTree.value?.reveal(directoryAsset(cap))
}
function openOverviewL1(name: string) { chooseL1(name) }
function openOverviewL2(l1: string, l2: string) { chooseL2(l1, l2) }
function openOverviewGroup(l1: string, l2?: string) {
  if (l2) chooseL2(l1, l2)
  else chooseL1(l1)
}
function statusClass(cap: CapabilityRecord) { return isDone(cap) ? 'is-done' : 'is-todo' }
function priorityClass(priority: string) {
  return priority === '高' ? 'is-high' : priority === '中' ? 'is-mid' : 'is-low'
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
    const selected = requested ? capabilities.value.find((cap) => String(cap.id) === requested) : undefined
    selectedId.value = selected ? requested : ''
  } catch (failure) {
    if (id === ticket) error.value = errorText(failure)
  } finally {
    if (id === ticket) loading.value = false
  }
}
watch(() => props.baseline, () => {
  l1Filter.value = ''
  l2Filter.value = ''
  domainFilter.value = ''
  statusFilter.value = 'ALL'
  query.value = ''
  page.value = 1
  detailError.value = ''
  void loadWorkspace(false)
}, { immediate: true })
watch(() => props.refreshKey, () => { void loadWorkspace(true) })
watch(() => [route.query.dimension, route.query.component], () => {
  if (route.query.dimension !== 'component') return
  viewMode.value = 'directory'
  dimension.value = 'component'
  const component = typeof route.query.component === 'string' ? route.query.component : ''
  selectedComponentName.value = component && businessComponentByName.has(component) ? component : ''
  detailError.value = ''
}, { immediate: true })
watch([selectedId, dimension], () => {
  activityJumpTicket += 1
  jumpBusy.value = ''
  jumpNotice.value = ''
})
onBeforeUnmount(() => { ticket += 1; request?.abort() })
</script>

<template>
  <div class="capability-model">
    <ModelBar :metrics="modelBarMetrics" :readonly="historical">
      <template #controls>
        <div class="segmented cp-view-switch" role="group" aria-label="能力模型展示方式">
          <button type="button" :aria-pressed="viewMode === 'overview'" @click="setViewMode('overview')">能力全景</button>
          <button type="button" :aria-pressed="viewMode === 'directory'" @click="setViewMode('directory')">能力目录</button>
          <button type="button" :aria-pressed="viewMode === 'requirements'" @click="setViewMode('requirements')">高阶需求目录</button>
        </div>
      </template>
      <template #actions>
        <template v-if="viewMode === 'requirements'">
          <RouterLink v-if="canEdit" class="button primary" :to="newRequirementLink"><Plus :size="14" aria-hidden="true" />新增</RouterLink>
          <button v-else type="button" class="button primary" disabled><Plus :size="14" aria-hidden="true" />新增</button>
          <button v-if="canEdit" type="button" class="button" @click="importOpen = true"><Upload :size="14" aria-hidden="true" />导入清单</button>
          <button v-else type="button" class="button" disabled><Upload :size="14" aria-hidden="true" />导入清单</button>
          <button type="button" class="button" @click="requirementViewRef?.exportRequirements()">
            <Download :size="14" aria-hidden="true" />导出需求清单
          </button>
        </template>
        <template v-else>
          <button type="button" class="button primary" :disabled="!canEdit" @click="addOpen = true">
            <Plus :size="14" aria-hidden="true" />新增
          </button>
          <button v-if="canEdit" type="button" class="button" @click="standbyOpen = true">备用与待发布</button>
          <button v-if="canEdit" type="button" class="button" @click="importOpen = true"><Upload :size="14" aria-hidden="true" />导入清单</button>
          <button v-else type="button" class="button" disabled><Upload :size="14" aria-hidden="true" />导入清单</button>
          <button type="button" class="button" @click="exportCapabilities">
            <Download :size="14" aria-hidden="true" />导出清单
          </button>
        </template>
      </template>
    </ModelBar>

    <p v-if="error" class="inline-error cp-load-error" role="alert">
      能力模型加载失败：{{ error }}
      <button type="button" class="link" @click="loadWorkspace(false)">重试</button>
    </p>
    <div v-if="loading && !capabilities.length" class="panel cp-loading" role="status" aria-live="polite">
      <div class="cp-loading-title"><span class="cp-spinner" aria-hidden="true"></span>正在读取能力模型…</div>
      <div class="cp-loading-grid" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
    </div>
    <Transition name="model-view-swap" mode="out-in">
    <RequirementModel
      v-if="viewMode === 'requirements'"
      key="requirements"
      ref="requirementViewRef"
      embedded
      :editor="props.editor"
      :historical="historical"
      :baseline="baseline"
      :refresh-key="refreshKey"
    />
    <section v-else-if="!capabilities.length && !error" key="empty" class="panel cp-empty">
      <p>暂无能力数据</p>
    </section>
    <div v-else key="workspace" class="capability-layout" :class="{ 'is-overview': viewMode === 'overview' && !selectedCapability }">
      <DirectoryTree
        v-if="selectedCapability || viewMode === 'directory'"
        ref="dirTree"
        class="cp-tree-panel"
        :title="dimension === 'hierarchy' ? '能力目录' : '业务组件目录'"
        :rows="displayDirRows"
        :total="displayDirRows.length"
        :selected-id="displayDirSelectedId"
        :meta="dimension === 'hierarchy' ? dirMeta : businessComponentDirMeta"
        :editor="dimension === 'hierarchy' ? canEdit : false"
        :historical="dimension === 'hierarchy' ? historical : false"
        :readonly="dimension === 'hierarchy' ? dirReadonly : businessComponentDirReadonly"
        :expand-only="dimension === 'hierarchy' ? dirExpandOnly : businessComponentDirExpandOnly"
        :swap-key="dimension"
        :context-menu="dimension === 'hierarchy'"
        :empty-text="dimension === 'hierarchy' ? '暂无能力目录数据。' : '暂无业务组件目录数据。'"
        :search-placeholder="dimension === 'hierarchy' ? '搜索能力或分组' : '搜索组件或分类'"
        @select="selectDirNode"
        @open-detail="selectDirNode"
        @locate="locateDirNode"
        @inline-edit="editDirNode"
        @retire="retireDirNode"
      >
        <template #after-head>
          <div v-if="viewMode === 'directory'" class="cp-dimension-toggle-wrap">
            <div class="segmented cp-dimension-toggle" role="group" aria-label="目录维度">
              <button type="button" :aria-pressed="dimension === 'hierarchy'" @click="setDimension('hierarchy')">层级维度</button>
              <button type="button" :aria-pressed="dimension === 'component'" @click="setDimension('component')">组件维度</button>
            </div>
          </div>
        </template>
      </DirectoryTree>

      <main class="cp-main">
        <Transition name="model-view-swap" mode="out-in">
          <div :key="capabilityMainStateKey" class="cp-main-state">
        <template v-if="dimension === 'hierarchy' && selectedCapability">
          <div class="cp-backrow">
            <button type="button" class="cp-back" @click="backToList"><ArrowLeft :size="14" aria-hidden="true" />返回列表</button>
          </div>
          <article class="panel cp-detail">
            <header class="cp-detail-head">
              <div class="cp-detail-topline">
                <div class="cp-tags">
                  <span class="cp-level">{{ selectedCapability.level || 'L3' }} 业务能力</span>
                  <span class="cp-status" :class="statusClass(selectedCapability)">{{ selectedCapability.implementationStatus || '未标注' }}</span>
                  <code>{{ selectedCapability.code }}</code>
                </div>
                <div class="cp-detail-actions">
                  <button type="button" class="button" :disabled="!canEdit || detailBusy" @click="editSelectedCapability"><Pencil :size="14" aria-hidden="true" />编辑能力</button>
                  <button type="button" class="button cp-retire-btn" :disabled="!canEdit || detailBusy" @click="retireSelectedCapability"><Trash2 :size="14" aria-hidden="true" />申请退役</button>
                </div>
              </div>
              <h2>{{ selectedCapability.name }}</h2>
              <p v-if="detailError" class="inline-error cp-detail-error" role="alert">{{ detailError }}</p>
            </header>
            <div class="cp-pds-wrap">
              <PdsSection
                :purpose="selectedCapability.purpose"
                :definition="selectedCapability.definition"
                :scope="selectedCapability.scope"
              />
            </div>
            <dl class="cp-facts cp-source-facts">
              <div><dt>一级业务能力</dt><dd>{{ selectedCapability.l1 || '—' }}</dd></div>
              <div><dt>二级业务能力</dt><dd>{{ selectedCapability.l2 || '—' }}</dd></div>
              <div><dt>是否实现</dt><dd><span class="cp-status" :class="statusClass(selectedCapability)">{{ selectedCapability.implementationStatus || '未标注' }}</span></dd></div>
              <div><dt>对应专题</dt><dd>{{ selectedCapability.topicText || '—' }}</dd></div>
              <div>
                <dt>主责部门</dt>
                <dd>
                  <div v-if="selectedOwners.length" class="cp-tag-list"><span v-for="owner in selectedOwners" :key="owner">{{ owner }}</span></div>
                  <template v-else>—</template>
                </dd>
              </div>
              <div><dt>来源</dt><dd>{{ selectedCapability.sourceBasis || '—' }}</dd></div>
              <div>
                <dt>责任组件</dt>
                <dd>
                  <div v-if="selectedComponents.length" class="cp-tag-list is-soft">
                    <button
                      v-for="name in selectedComponents"
                      :key="name"
                      type="button"
                      class="cp-ref-tag"
                      :title="`查看业务组件：${name}`"
                      @click="openCapabilityComponent(name)"
                    >{{ name }}</button>
                  </div>
                  <template v-else>—</template>
                </dd>
              </div>
              <div>
                <dt>责任活动</dt>
                <dd>
                  <div v-if="selectedActivities.length" class="cp-tag-list is-soft">
                    <button
                      v-for="name in selectedActivities"
                      :key="name"
                      type="button"
                      class="cp-ref-tag"
                      :disabled="jumpBusy === `activity:${name}`"
                      :title="`查看流程活动：${name}`"
                      @click="openCapabilityActivity(name)"
                    >{{ name }}</button>
                  </div>
                  <template v-else>—</template>
                </dd>
              </div>
              <div>
                <dt>所属领域</dt>
                <dd>
                  <RouterLink
                    v-if="selectedCapability.domain"
                    class="cp-domain-fact-link"
                    :to="domainRoute(selectedCapability.domain)"
                    :title="`查看业务领域：${selectedCapability.domain}`"
                  >{{ selectedCapability.domain }}</RouterLink>
                  <template v-else>未归领域</template>
                </dd>
              </div>
            </dl>
            <p v-if="jumpNotice" class="inline-error cp-jump-notice" role="alert">{{ jumpNotice }}</p>
            <section v-if="selectedSiblings.length" class="cp-siblings">
              <header class="cp-section-head">
                <h3>同组能力 <small>{{ selectedSiblings.length }} 项</small></h3>
              </header>
              <div class="cp-sibling-list">
                <button v-for="sibling in selectedSiblings" :key="sibling.id" type="button" class="cp-sibling" @click="selectCapability(sibling)">
                  <i class="cp-dot" :class="isDone(sibling) ? 'is-done' : 'is-todo'" aria-hidden="true"></i>
                  <span>{{ sibling.name }}</span>
                </button>
              </div>
            </section>
            <section class="cp-requirements">
              <header class="cp-section-head">
                <h3>关联高阶需求 <small>{{ selectedRequirements.length }} 项</small></h3>
                <span v-if="!selectedRequirements.length">暂无直接关联需求</span>
              </header>
              <div v-if="selectedRequirements.length" class="cp-req-list">
                <RouterLink v-for="requirement in selectedRequirements" :key="requirement.id" class="cp-req" :to="{ path: '/business', query: { tab: 'requirements', asset: requirement.id } }">
                  <div class="cp-req-top">
                    <span v-if="requirement.priority" class="cp-priority" :class="priorityClass(requirement.priority)">{{ requirement.priority }}优先级</span>
                    <span v-if="requirement.number" class="cp-req-number">需求 {{ requirement.number }}</span>
                    <span v-if="requirement.domain" class="cp-req-domain">{{ requirement.domain }}</span>
                  </div>
                  <strong>{{ requirement.name }}</strong>
                  <p>{{ requirement.description || requirement.painPoint || '—' }}</p>
                </RouterLink>
              </div>
            </section>
          </article>
        </template>

        <template v-else-if="dimension === 'component' && selectedComponent">
          <div class="cp-backrow">
            <button type="button" class="cp-back" @click="backToComponentList"><ArrowLeft :size="14" aria-hidden="true" />返回列表</button>
          </div>
          <article class="panel cp-detail cp-component-detail">
            <header class="cp-detail-head">
              <div class="cp-detail-topline">
                <div class="cp-tags">
                  <span class="cp-domain-chip"><i aria-hidden="true"></i>{{ selectedComponent.category }}</span>
                  <span class="cp-level">{{ selectedComponent.group }}</span>
                  <span class="cp-level">业务组件 #{{ selectedComponent.seq }}</span>
                </div>
              </div>
              <div class="cp-hierarchy-path">{{ selectedComponent.category }}<i>/</i>{{ selectedComponent.group }}</div>
              <h2>{{ selectedComponent.name }}</h2>
            </header>
            <dl class="cp-facts">
              <div><dt>序号</dt><dd>{{ selectedComponent.seq }}</dd></div>
              <div><dt>一级分类</dt><dd>{{ selectedComponent.category }}</dd></div>
              <div><dt>二级分组</dt><dd>{{ selectedComponent.group }}</dd></div>
              <div><dt>关联业务能力</dt><dd>{{ (capabilitiesByComponent.get(selectedComponent.name) || []).length }} 项</dd></div>
            </dl>
            <section class="cp-component-note">
              <h3>财务公司视角说明</h3>
              <p>{{ selectedComponent.description || '—' }}</p>
            </section>
            <section class="cp-component-capabilities">
              <header class="cp-section-head">
                <h3>关联业务能力 <small>{{ (capabilitiesByComponent.get(selectedComponent.name) || []).length }} 项</small></h3>
                <span v-if="!(capabilitiesByComponent.get(selectedComponent.name) || []).length">暂无关联能力</span>
              </header>
              <div v-if="(capabilitiesByComponent.get(selectedComponent.name) || []).length" class="cp-component-cap-list">
                <button
                  v-for="cap in capabilitiesByComponent.get(selectedComponent.name) || []"
                  :key="cap.id"
                  type="button"
                  class="cp-component-cap"
                  @click="openCapabilityFromComponent(cap)"
                >
                  <span class="cp-component-cap-top">
                    <i class="cp-dot" :class="isDone(cap) ? 'is-done' : 'is-todo'" aria-hidden="true"></i>
                    <strong>{{ cap.name }}</strong>
                    <small>{{ cap.code }}</small>
                  </span>
                  <span class="cp-component-cap-path">{{ cap.l1 }} / {{ cap.l2 }}</span>
                  <span class="cp-component-cap-purpose">{{ cap.purpose || '—' }}</span>
                </button>
              </div>
            </section>
          </article>
        </template>

        <template v-else>
          <CapabilityCpc
            v-if="viewMode === 'overview'"
            :hierarchy="hierarchy"
            @select="selectCapability"
            @open-group="openOverviewGroup"
          />
          <section v-else-if="dimension === 'component'" class="panel cp-list cp-component-list" aria-label="业务组件清单">
            <header class="cp-list-head">
              <div><h2>业务组件清单</h2><span>{{ filteredBusinessComponents.length }} 个业务组件</span></div>
            </header>
            <ModelSearchWindow
              v-model="componentQuery"
              v-model:conditions="componentSearchConditions"
              :fields="businessComponentSearchFields"
              placeholder="搜索名称或分类"
            />
            <div class="cp-toolbar cp-component-toolbar">
              <label class="cp-domain-filter">
                <span>一级分类</span>
                <ModelSelect v-model="componentCategoryFilter" :options="componentCategoryFilterOptions" aria-label="按一级分类筛选" />
              </label>
              <label class="cp-domain-filter">
                <span>二级分组</span>
                <ModelSelect v-model="componentGroupFilter" :options="componentGroupFilterOptions" aria-label="按二级分组筛选" />
              </label>
              <button
                v-if="componentCategoryFilter || componentGroupFilter || componentQuery || componentSearchConditions.length"
                type="button"
                class="link cp-component-clear"
                @click="clearBusinessComponentFilters"
              >清除筛选</button>
            </div>
            <div class="cp-business-component-scroll">
              <table v-if="pagedBusinessComponents.length" class="cp-business-component-table" aria-label="业务组件清单">
                <thead>
                  <tr>
                    <th class="cp-bc-seq">序号</th>
                    <th class="cp-bc-category">一级分类</th>
                    <th class="cp-bc-group">二级分组</th>
                    <th class="cp-bc-name">业务组件</th>
                    <th class="cp-bc-desc">财务公司视角说明</th>
                    <th class="cp-bc-caps">关联能力</th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="component in pagedBusinessComponents"
                    :key="component.seq"
                    tabindex="0"
                    class="cp-business-component-row"
                    :aria-label="`查看组件详情 ${component.name}`"
                    @click="openBusinessComponent(component.name)"
                    @keydown.enter.prevent="openBusinessComponent(component.name)"
                    @keydown.space.prevent="openBusinessComponent(component.name)"
                  >
                    <td class="cp-bc-seq">{{ component.seq }}</td>
                    <td>{{ component.category }}</td>
                    <td><span class="cp-bc-group-tag">{{ component.group }}</span></td>
                    <td class="cp-bc-name"><strong>{{ component.name }}</strong></td>
                    <td class="cp-bc-desc">{{ component.description }}</td>
                    <td class="cp-bc-caps"><span :class="{ 'is-empty': !(capabilitiesByComponent.get(component.name) || []).length }">{{ (capabilitiesByComponent.get(component.name) || []).length }} 项</span></td>
                  </tr>
                </tbody>
              </table>
              <div v-else class="cp-empty-list">
                <p>没有符合条件的业务组件</p>
                <button type="button" class="link" @click="clearBusinessComponentFilters">清除筛选</button>
              </div>
            </div>
            <div v-if="filteredBusinessComponents.length > componentPageSize" class="cp-pagination">
              <Pagination v-model:page="componentPage" v-model:page-size="componentPageSize" :total="filteredBusinessComponents.length" :sizes="[12, 24, 36, 48]" />
            </div>
          </section>
          <section v-else class="panel cp-list" aria-label="能力列表">
            <header class="cp-list-head">
              <div><h2>{{ scopeTitle }}</h2><span>{{ filteredCapabilities.length }} 项三级能力</span></div>
            </header>
            <ModelSearchWindow v-model="query" v-model:conditions="searchConditions" :fields="PDS_SEARCH_FIELDS" placeholder="搜索名称或编号" />
            <div class="cp-toolbar">
            <div class="segmented cp-status-filter" role="group" aria-label="按是否实现筛选">
                <button type="button" :aria-pressed="statusFilter === 'ALL'" @click="statusFilter = 'ALL'">全部 <b>{{ scopedCounts.all }}</b></button>
                <button type="button" :aria-pressed="statusFilter === 'DONE'" @click="statusFilter = 'DONE'"><i class="cp-dot is-done" aria-hidden="true"></i>已实现 <b>{{ scopedCounts.done }}</b></button>
                <button type="button" :aria-pressed="statusFilter === 'TODO'" @click="statusFilter = 'TODO'"><i class="cp-dot is-todo" aria-hidden="true"></i>未实现 <b>{{ scopedCounts.todo }}</b></button>
              </div>
              <label class="cp-domain-filter">
                <span>业务领域</span>
                <ModelSelect v-model="domainFilter" :options="domainFilterOptions" aria-label="按业务领域筛选" />
              </label>
              <label class="cp-domain-filter">
                <span>层级</span>
                <ModelSelect v-model="capabilityLevelFilter" :options="capabilityLevelFilterOptions" aria-label="按能力层级筛选" />
              </label>
            </div>
            <ModelPdsList v-if="pagedCapabilities.length" :rows="capabilityListRows" :measure-rows="capabilityMeasureRows" resize-key="capability" @select="selectCapabilityRow" />
            <div v-else class="cp-empty-list">
              <p>没有符合条件的能力</p>
              <button type="button" class="link" @click="chooseAll">清除筛选</button>
            </div>
            <div v-if="filteredCapabilities.length > pageSize" class="cp-pagination">
              <Pagination v-model:page="page" v-model:page-size="pageSize" :total="filteredCapabilities.length" :sizes="[12, 24, 36, 48]" />
            </div>
          </section>
        </template>
          </div>
        </Transition>
      </main>
    </div>
    </Transition>

    <BusinessMap
      v-if="capabilities.length"
      ref="toolsRef"
      :graph="toolGraph"
      :types="['CAPABILITY']"
      :editor="editor"
      :historical="historical"
      :relations="false"
      tools-only
    />
    <ModelRowPreview v-if="previewRow" :row="previewRow" @close="previewRow = null" @go="goCapabilityPreview" />
    <ModelAddDrawer v-model="addOpen" :options="createOptions" @select="chooseCreate" />
    <ModelImportDrawer
      v-model="importOpen"
      :model-label="viewMode === 'requirements' ? '高阶需求' : '能力'"
      :model-type="viewMode === 'requirements' ? 'HIGH_REQUIREMENT' : 'CAPABILITY'"
    />
    <ModelEditDrawer v-model="manualOpen" model="CAPABILITY" :asset="manualAsset" :historical="historical" />
    <ModelStandbyDrawer v-model="standbyOpen" title="能力模型 · 备用与待发布" :types="['CAPABILITY']" :editor="editor" />
  </div>
</template>

<style scoped>
.capability-model { display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr); min-width: 0; }
.cp-load-error { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.cp-loading { padding: 25px 20px; }
.cp-loading-title { display: flex; align-items: center; gap: 8px; color: #71849a; font-size: 13px; }
.cp-spinner { width: 14px; height: 14px; border: 1.5px solid #d7e1eb; border-top-color: #6a8ca8; border-radius: 50%; animation: cp-spin 0.8s linear infinite; }
@keyframes cp-spin { to { transform: rotate(360deg); } }
.cp-loading-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-top: 18px; }
.cp-loading-grid i { display: block; height: 112px; border-radius: 10px; background: linear-gradient(90deg, #f4f7fb 25%, #fbfcfe 37%, #f4f7fb 63%); background-size: 400% 100%; animation: cp-shimmer 1.3s ease infinite; }
@keyframes cp-shimmer { 0% { background-position: 100% 50%; } 100% { background-position: 0 50%; } }
.cp-empty { padding: 44px 20px; text-align: center; color: #7b8da1; font-size: 13px; }
.capability-layout { display: grid; grid-template-columns: clamp(260px, 23%, 340px) minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
.capability-layout.is-overview { grid-template-columns: minmax(0, 1fr); }
.cp-tree-panel { position: sticky; top: 72px; max-height: calc(100dvh - 84px); min-height: 0; }
.cp-side { position: sticky; top: 72px; max-height: calc(100dvh - 84px); overflow: hidden; display: flex; flex-direction: column; }
.cp-side-head { padding: 14px 16px 10px; border-bottom: 1px solid #edf1f6; }
.cp-side-head > div { display: flex; align-items: baseline; justify-content: space-between; gap: 6px; }
.cp-side-head h2 { margin: 0; color: #20364c; font-size: 14px; }
.cp-side-head span { color: #8a99aa; font-size: 11px; }
.cp-side-scroll { overflow: auto; padding: 8px; display: flex; flex-direction: column; gap: 4px; }
.cp-domain { display: flex; flex-direction: column; gap: 4px; width: 100%; padding: 9px 9px 8px; border: 1px solid transparent; border-radius: 8px; background: transparent; color: #425a72; text-align: left; font: inherit; cursor: pointer; transition: background-color 0.16s ease, border-color 0.16s ease; }
.cp-domain:hover { background: #f5f9fd; border-color: #e1eaf3; }
.cp-domain:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.cp-domain[aria-pressed='true'] { background: #fff3f2; border-color: #f0d5d1; }
.cp-domain.is-all { margin-bottom: 3px; border-bottom: 1px solid #edf1f6; border-radius: 8px; }
.cp-domain-line { display: flex; align-items: baseline; justify-content: space-between; gap: 8px; min-width: 0; }
.cp-domain-line strong { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #2d445b; font-size: 12px; font-weight: 600; }
.cp-domain[aria-pressed='true'] .cp-domain-line strong { color: #9c3e31; }
.cp-l1-row { display: flex; align-items: stretch; gap: 2px; min-width: 0; }
.cp-l1-row .cp-domain { flex: 1; min-width: 0; }
.cp-tree-toggle { display: inline-grid; place-items: center; flex: none; width: 22px; padding: 0; border: 0; border-radius: 6px; background: transparent; color: #8b9daf; cursor: pointer; }
.cp-tree-toggle:hover { background: #f2f7fb; color: #496b88; }
.cp-tree-toggle:focus-visible { outline: 2px solid #9cbad5; outline-offset: -1px; }
.cp-tree-toggle svg { transition: transform 0.16s ease; }
.cp-tree-toggle[aria-expanded='true'] svg { transform: rotate(90deg); }
.cp-l2-list { display: flex; flex-direction: column; gap: 2px; margin: 1px 0 6px 21px; padding-left: 7px; border-left: 1px solid #e6edf4; }
.cp-l2 { display: flex; flex-direction: column; gap: 3px; width: 100%; padding: 6px 7px 5px; border: 1px solid transparent; border-radius: 7px; background: transparent; color: #536b82; text-align: left; font: inherit; cursor: pointer; }
.cp-l2:hover { background: #f5f9fd; border-color: #e4edf5; }
.cp-l2:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.cp-l2[aria-pressed='true'] { background: #f3f8fd; border-color: #c8dceb; color: #24557e; }
.cp-l2-top { display: flex; align-items: baseline; justify-content: space-between; gap: 6px; min-width: 0; }
.cp-l2-top span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 11px; line-height: 1.5; }
.cp-l2-top b { flex: none; color: #6e859c; font-size: 10.5px; font-weight: 600; font-variant-numeric: tabular-nums; }
.cp-l2-meta { color: #99a7b6; font-size: 9.5px; line-height: 1.3; }
.cp-l2-track { display: block; width: 100%; height: 2px; border-radius: 99px; background: #f0e6dd; overflow: hidden; }
.cp-l2-track i { display: block; height: 100%; border-radius: inherit; background: #6ba586; }
.cp-domain-count { flex: none; color: #5d7590; font-size: 12px; font-variant-numeric: tabular-nums; }
.cp-domain-meta { color: #8a99aa; font-size: 10px; line-height: 1.4; }
.cp-domain-track { display: block; height: 3px; width: 100%; border-radius: 99px; background: #f1e6dc; overflow: hidden; }
.cp-domain-track i { display: block; height: 100%; border-radius: inherit; background: #4f9a72; }
.cp-domain-track.is-empty { background: #f1e6dc; }
.cp-domain-track.is-empty i { min-width: 0; }
.cp-main { min-width: 0; display: grid; gap: 10px; }
.cp-main-state { display: grid; gap: 10px; min-width: 0; }
.cp-backrow { display: flex; align-items: center; }
.cp-back { display: inline-flex; align-items: center; gap: 5px; padding: 2px 0; border: 0; background: none; color: #607b96; font: inherit; font-size: 12px; cursor: pointer; }
.cp-back:hover { color: #b04a36; }
.cp-overview { overflow: hidden; }
.cp-overview-head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; padding: 15px 17px 13px; border-bottom: 1px solid #edf1f6; }
.cp-overview-head > div:first-child { display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px; }
.cp-overview-head h2 { margin: 0; color: #20364c; font-size: 16px; }
.cp-overview-head > div:first-child > span { color: #8a99aa; font-size: 11.5px; }
.cp-overview-legend { display: flex; align-items: center; gap: 11px; color: #7d8fa2; font-size: 11px; }
.cp-overview-legend span { display: inline-flex; align-items: center; gap: 4px; }
.cp-map { display: flex; flex-direction: column; }
.cp-map-row { display: grid; grid-template-columns: 205px minmax(0, 1fr); gap: 16px; padding: 15px 17px 16px; border-bottom: 1px solid #edf1f6; }
.cp-map-row:last-child { border-bottom: 0; }
.cp-map-row:nth-child(even) { background: #fcfdff; }
.cp-map-axis { display: flex; flex-direction: column; align-items: flex-start; min-width: 0; }
.cp-map-level { color: #91a0b1; font-size: 10px; letter-spacing: 0.06em; }
.cp-map-axis h3 { margin: 3px 0 9px; color: #213a53; font-size: 15px; line-height: 1.45; }
.cp-map-stat { display: flex; align-items: baseline; gap: 3px; width: 100%; color: #8797a8; font-size: 10.5px; }
.cp-map-stat strong { color: #2d6b4f; font-size: 19px; font-weight: 650; font-variant-numeric: tabular-nums; }
.cp-map-stat em { margin-left: auto; color: #4f8b6d; font-size: 11px; font-style: normal; font-weight: 600; }
.cp-progress-track { display: block; width: 100%; height: 4px; margin-top: 6px; border-radius: 99px; background: #f0e6dc; overflow: hidden; }
.cp-progress-track i { display: block; height: 100%; border-radius: inherit; background: #4f9a72; }
.cp-map-more { display: inline-flex; align-items: center; gap: 3px; margin-top: 10px; padding: 0; border: 0; background: none; color: #5d7e9b; font: inherit; font-size: 11px; cursor: pointer; }
.cp-map-more:hover { color: #9c3e31; }
.cp-map-more:focus-visible { outline: 2px solid #9cbad5; outline-offset: 2px; }
.cp-map-groups { display: grid; grid-template-columns: repeat(auto-fill, minmax(176px, 1fr)); gap: 7px; align-content: start; min-width: 0; }
.cp-map-group { display: flex; flex-direction: column; align-items: stretch; gap: 5px; min-width: 0; padding: 8px 9px 7px; border: 1px solid #e1e8f0; border-radius: 8px; background: #fff; text-align: left; font: inherit; cursor: pointer; transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease; }
.cp-map-group:hover { border-color: #b7cddd; box-shadow: 0 2px 8px rgba(47, 82, 112, 0.08); transform: translateY(-1px); }
.cp-map-group:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.cp-map-group-top { display: flex; align-items: baseline; justify-content: space-between; gap: 5px; min-width: 0; }
.cp-map-group-top strong { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #2d465f; font-size: 11.5px; font-weight: 600; }
.cp-map-group-top em { flex: none; color: #7d90a4; font-size: 10px; font-style: normal; font-variant-numeric: tabular-nums; }
.cp-dot-strip { display: flex; flex-wrap: wrap; gap: 3px; min-height: 7px; }
.cp-dot-strip i { width: 7px; height: 7px; border-radius: 50%; cursor: help; }
.cp-dot-strip i.is-done { background: #57a17a; }
.cp-dot-strip i.is-todo { background: #d19b55; }
.cp-map-group-note { color: #8b9caf; font-size: 9.5px; line-height: 1.35; }
.cp-map-group-note.is-todo { color: #aa7535; }
.cp-list { overflow: hidden; }
.cp-list-head { padding: 15px 17px 11px; border-bottom: 1px solid #edf1f6; }
.cp-list-head > div { display: flex; align-items: baseline; gap: 8px; }
.cp-list-head h2 { margin: 0; color: #20364c; font-size: 16px; font-weight: 600; line-height: 1.4; }
.cp-list-head span { color: #8a99aa; font-size: 11.5px; }
.cp-toolbar { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; padding: 0 16px 12px; border-bottom: 1px solid #edf1f6; }
.cp-domain-filter { display: inline-flex; align-items: center; gap: 5px; flex: none; color: #7a8da1; font-size: 11.5px; white-space: nowrap; }
.cp-domain-filter :deep(.model-select-trigger) { width: auto; min-width: 108px; max-width: 170px; height: 30px; padding: 0 24px 0 7px; border: 1px solid #dde6ef; border-radius: 8px; background: #fff; color: #405b75; font: inherit; font-size: 11px; }
.cp-domain-filter :deep(.model-select-trigger):focus-visible { outline: 2px solid rgba(75, 123, 181, 0.22); outline-offset: 1px; }
.cp-status-filter button { display: inline-flex; align-items: center; gap: 5px; min-height: 29px; padding: 4px 9px; font-size: 11.5px; }
.cp-status-filter b { color: #7e91a5; font-size: 10.5px; font-weight: 600; font-variant-numeric: tabular-nums; }
.cp-status-filter button[aria-pressed='true'] b { color: #2b5d88; }
.cp-dot { width: 6px; height: 6px; border-radius: 50%; }
.cp-dot.is-done { background: #4f9a72; }
.cp-dot.is-todo { background: #c4914c; }
.cp-search { display: flex; align-items: center; gap: 5px; flex: 1 1 170px; max-width: 270px; min-height: 30px; padding: 0 8px; border: 1px solid #dde6ef; border-radius: 8px; background: #fff; }
.cp-search:focus-within { border-color: #adc3da; box-shadow: 0 0 0 2px rgba(75, 123, 181, 0.1); }
.cp-search > svg { flex: none; color: #8d9aa9; }
.cp-search input { min-width: 0; flex: 1; height: 27px; border: 0; outline: 0; background: transparent; color: #365169; font-size: 11.5px; }
.cp-search input::placeholder { color: #99a8b8; }
.cp-search button { display: inline-grid; place-items: center; width: 18px; height: 18px; padding: 0; border: 0; border-radius: 50%; background: none; color: #8b9aad; cursor: pointer; }
.cp-search button:hover { background: #eef4fa; color: #4e6b86; }
.cp-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; padding: 13px 16px 15px; }
.cp-card { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; min-width: 0; padding: 12px 13px 11px; border: 1px solid #e1e8f0; border-radius: 9px; background: #fff; color: inherit; text-align: left; font: inherit; cursor: pointer; transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease; }
.cp-card:hover { border-color: #b7cddd; box-shadow: 0 3px 10px rgba(47, 82, 112, 0.08); transform: translateY(-1px); }
.cp-card:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.cp-card-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; width: 100%; }
.cp-domain-chip { display: inline-flex; align-items: center; gap: 5px; min-width: 0; max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #687e94; font-size: 10.5px; }
.cp-domain-chip i { flex: none; width: 6px; height: 6px; border-radius: 50%; background: #829fbb; }
.cp-status { display: inline-flex; align-items: center; flex: none; padding: 1px 6px; border-radius: 999px; font-size: 10.5px; font-weight: 600; line-height: 1.65; }
.cp-status.is-done { background: #eaf6ef; color: #2d7c53; }
.cp-status.is-todo { background: #fff3df; color: #976321; }
.cp-card strong { color: #213a53; font-size: 13.5px; font-weight: 650; line-height: 1.45; }
.cp-card p { display: -webkit-box; margin: 0; overflow: hidden; color: #60758b; font-size: 11.5px; line-height: 1.7; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.cp-card-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; width: 100%; margin-top: 3px; }
.cp-card-foot code { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #91a0b1; font-family: var(--font-mono); font-size: 9.5px; }
.cp-card-meta { display: inline-flex; align-items: center; gap: 8px; flex: none; }
.cp-req-count { color: #6e8da7; font-size: 10px; }
.cp-card-link { color: #6485a5; font-size: 10.5px; white-space: nowrap; }
.cp-empty-list { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; min-height: 230px; color: #8b9bae; font-size: 12px; }
.cp-pagination { padding: 0 16px 14px; }
.cp-detail { overflow: hidden; }
.cp-detail-head { padding: 16px 18px 14px; border-bottom: 1px solid #edf1f6; background: linear-gradient(120deg, #f7f9fc, #fff); }
.cp-detail-topline { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px 12px; flex-wrap: wrap; }
.cp-tags { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; min-width: 0; }
.cp-tags code { color: #8191a4; font-family: var(--font-mono); font-size: 10.5px; }
.cp-level { padding: 1px 6px; border-radius: 4px; background: #eef3fa; color: #557591; font-size: 10.5px; line-height: 1.7; }
.cp-detail-actions { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-left: auto; }
.cp-detail-actions .button { min-height: 30px; padding: 4px 10px; font-size: 12px; }
.cp-retire-btn { color: #a13b3b; }
.cp-retire-btn:hover:not(:disabled) { border-color: #e4b7b7; background: #fff5f5; color: #a22323; }
.cp-hierarchy-path { display: flex; align-items: center; flex-wrap: wrap; gap: 5px; margin-top: 11px; color: #7d91a5; font-size: 11px; line-height: 1.5; }
.cp-hierarchy-path i { font-style: normal; color: #b7c3ce; }
.cp-detail-head h2 { margin: 5px 0 8px; color: #20364c; font-size: 24px; line-height: 1.35; }
.cp-purpose { display: flex; align-items: flex-start; gap: 8px; }
.cp-purpose > span { flex: none; padding: 1px 7px; border-radius: 4px; background: #edf4fb; color: #3e6a98; font-size: 10.5px; font-weight: 600; line-height: 17px; }
.cp-purpose p { margin: 0; color: #4e6278; font-size: 12.5px; line-height: 1.8; }
.cp-detail-error { margin-top: 9px; }
.cp-pds-wrap { padding: 14px 18px 16px; border-bottom: 1px solid #edf1f6; }
.cp-facts { display: grid; grid-template-columns: 1.1fr 0.75fr 0.85fr 0.8fr; margin: 0; border-bottom: 1px solid #edf1f6; }
.cp-facts > div { padding: 11px 16px; border-right: 1px solid #edf1f6; min-width: 0; }
.cp-facts > div:last-child { border-right: 0; }
.cp-facts dt { color: #8b99aa; font-size: 10.5px; line-height: 1.5; }
.cp-facts dd { margin: 4px 0 0; color: #2e445a; font-size: 12.5px; line-height: 1.6; }
.cp-source-facts { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.cp-source-facts > div { border-bottom: 1px solid #edf1f6; }
.cp-source-facts .cp-fact-wide { grid-column: span 2; }
.cp-source-facts dd { white-space: pre-wrap; overflow-wrap: anywhere; }
.cp-component-note { padding: 14px 17px 15px; border-bottom: 1px solid #edf1f6; }
.cp-component-note h3 { margin: 0 0 7px; color: #273d54; font-size: 13px; }
.cp-component-note p { margin: 0; color: #52677d; font-size: 12px; line-height: 1.85; white-space: pre-wrap; overflow-wrap: anywhere; }
.cp-detail-body { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); border-bottom: 1px solid #edf1f6; }
.cp-prose { padding: 15px 17px 16px; min-width: 0; }
.cp-prose + .cp-prose { border-left: 1px solid #edf1f6; }
.cp-prose h3, .cp-ownership h3, .cp-section-head h3 { display: flex; align-items: center; gap: 6px; margin: 0 0 7px; color: #273d54; font-size: 13px; }
.cp-mark { width: 3px; height: 13px; border-radius: 2px; background: #b2543b; }
.cp-mark.is-warm { background: #a47b4e; }
.cp-prose p { margin: 0; color: #52677d; font-size: 12px; line-height: 1.85; white-space: pre-wrap; overflow-wrap: anywhere; }
.cp-ownership { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0; border-bottom: 1px solid #edf1f6; }
.cp-owner-col { padding: 14px 17px 15px; min-width: 0; }
.cp-owner-col + .cp-owner-col { border-left: 1px solid #edf1f6; }
.cp-owner-col h3 { margin-bottom: 7px; }
.cp-owner-second { margin-top: 13px !important; }
.cp-tag-list { display: flex; flex-wrap: wrap; gap: 5px; }
.cp-tag-list span { padding: 2px 7px; border: 1px solid #e0e9f1; border-radius: 5px; background: #f7fafc; color: #48647d; font-size: 11px; line-height: 1.6; }
.cp-tag-list.is-soft span { border-color: #e8e4db; background: #fcfaf6; color: #716858; }
.cp-tag-list .cp-ref-tag { padding: 2px 7px; border: 1px solid #e0e9f1; border-radius: 5px; background: #f7fafc; color: #365f85; font: inherit; font-size: 11px; line-height: 1.6; cursor: pointer; transition: color 0.14s ease, border-color 0.14s ease, background-color 0.14s ease; }
.cp-tag-list.is-soft .cp-ref-tag { border-color: #e8e4db; background: #fcfaf6; color: #6b5b45; }
.cp-tag-list .cp-ref-tag:hover { border-color: #b7cddd; background: #f3f9fe; color: #9b3d30; }
.cp-tag-list .cp-ref-tag:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; }
.cp-tag-list .cp-ref-tag:disabled { opacity: 0.55; cursor: wait; }
.cp-domain-link { color: #365f85; text-decoration: none; }
.cp-domain-link:hover { color: #9b3d30; }
.cp-domain-link:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; border-radius: 2px; }
.cp-domain-fact-link { color: #2f5f88; text-decoration: none; border-bottom: 1px dashed #9bb6cf; }
.cp-domain-fact-link:hover { color: #9b3d30; border-bottom-color: #b44b3d; }
.cp-domain-fact-link:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; border-radius: 2px; }
.cp-jump-notice { margin: 0 17px 14px; }
.cp-muted { margin: 0; color: #8b9aab; font-size: 11.5px; }
.cp-dimension-toggle-wrap { flex: 0 0 100%; padding: 5px 12px 2px; box-sizing: border-box; }
.cp-dimension-toggle { display: flex; width: 100%; }
.cp-dimension-toggle button { flex: 1 1 50%; justify-content: center; padding: 6px 8px; font-size: 11.5px; }
.cp-component-list { overflow: hidden; }
.cp-component-toolbar { justify-content: flex-start; padding-top: 9px; padding-bottom: 9px; }
.cp-component-clear { margin-left: auto; font-size: 11.5px; }
.cp-business-component-scroll { min-height: 240px; max-height: calc(100dvh - 325px); overflow: auto; border-top: 1px solid #edf1f6; }
.cp-business-component-table { width: 100%; min-width: 760px; border-collapse: collapse; table-layout: fixed; }
.cp-business-component-table th { position: sticky; top: 0; z-index: 2; padding: 9px 11px; border-bottom: 1px solid #e5edf4; background: #f7fafc; color: #71849a; font-size: 11px; font-weight: 600; text-align: left; white-space: nowrap; }
.cp-business-component-table td { padding: 10px 11px; border-bottom: 1px solid #eef2f6; color: #425d76; font-size: 11.5px; line-height: 1.55; vertical-align: top; overflow-wrap: anywhere; }
.cp-business-component-row { cursor: pointer; transition: background-color 0.14s ease; }
.cp-business-component-row:hover td { background: #f7fbff; }
.cp-business-component-row:focus-visible { outline: 2px solid #9cbad5; outline-offset: -2px; }
.cp-business-component-table .cp-bc-seq { width: 46px; color: #8a9aab; font-variant-numeric: tabular-nums; }
.cp-business-component-table .cp-bc-name { width: 136px; }
.cp-bc-name strong { color: #2f4e6b; font-size: 12.5px; font-weight: 600; }
.cp-business-component-table .cp-bc-category { width: 86px; }
.cp-business-component-table .cp-bc-group { width: 102px; }
.cp-business-component-table .cp-bc-caps { width: 76px; text-align: center; }
.cp-bc-group-tag { display: inline-block; padding: 1px 6px; border-radius: 4px; background: #f0f5fa; color: #5d7a95; font-size: 10.5px; white-space: nowrap; }
.cp-bc-caps span { display: inline-block; padding: 1px 7px; border-radius: 999px; background: #edf5fc; color: #4e7396; font-size: 10.5px; font-variant-numeric: tabular-nums; }
.cp-bc-caps span.is-empty { background: #f2f4f6; color: #93a1b0; }
.cp-component-capabilities { padding: 14px 17px 17px; }
.cp-component-capabilities .cp-section-head { margin-bottom: 8px; }
.cp-component-cap-list { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.cp-component-cap { min-width: 0; display: flex; flex-direction: column; align-items: flex-start; gap: 4px; padding: 10px 12px; border: 1px solid #e2eaf2; border-radius: 9px; background: #fbfdff; color: inherit; font: inherit; text-align: left; cursor: pointer; transition: border-color 0.15s ease, background-color 0.15s ease, box-shadow 0.15s ease; }
.cp-component-cap:hover { border-color: #b5ccdf; background: #f5faff; box-shadow: 0 2px 8px rgba(37, 69, 99, 0.07); }
.cp-component-cap:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.cp-component-cap-top { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.cp-component-cap-top strong { color: #274861; font-size: 13px; }
.cp-component-cap-top small { color: #8b9cae; font-family: var(--font-mono); font-size: 10.5px; }
.cp-component-cap-path { color: #8194a8; font-size: 11px; }
.cp-component-cap-purpose { color: #5b738a; font-size: 11.5px; line-height: 1.65; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
@media (max-width: 760px) { .cp-component-cap-list { grid-template-columns: minmax(0, 1fr); } }
.cp-siblings { padding: 12px 17px 14px; border-bottom: 1px solid #edf1f6; }
.cp-siblings .cp-section-head { margin-bottom: 7px; }
.cp-sibling-list { display: flex; flex-wrap: wrap; gap: 5px; }
.cp-sibling { display: inline-flex; align-items: center; gap: 5px; padding: 3px 7px; border: 1px solid #e1e8f0; border-radius: 6px; background: #fbfdff; color: #48647d; font: inherit; font-size: 11px; line-height: 1.55; cursor: pointer; }
.cp-sibling:hover { border-color: #b7cddd; background: #f2f8fd; color: #24557e; }
.cp-sibling:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.cp-requirements { padding: 14px 17px 16px; }
.cp-section-head { display: flex; align-items: baseline; gap: 8px; flex-wrap: wrap; margin-bottom: 8px; }
.cp-section-head h3 { margin: 0; }
.cp-section-head small { margin-left: 3px; color: #8c99aa; font-size: 10.5px; font-weight: 500; }
.cp-section-head > span { color: #8b9aab; font-size: 11px; }
.cp-req-list { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.cp-req { display: flex; flex-direction: column; gap: 4px; min-width: 0; padding: 10px 12px 9px; border: 1px solid #e1e8f0; border-radius: 8px; background: #fff; color: inherit; text-decoration: none; transition: border-color 0.16s ease, background-color 0.16s ease; }
.cp-req:hover { border-color: #b7cddd; background: #fafdff; }
.cp-req:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.cp-req-top { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; min-height: 18px; }
.cp-priority { padding: 0 5px; border-radius: 4px; font-size: 9.5px; font-weight: 600; line-height: 1.65; }
.cp-priority.is-high { background: #fff0ea; color: #a64930; }
.cp-priority.is-mid { background: #fff5df; color: #916222; }
.cp-priority.is-low { background: #eef4fa; color: #57748f; }
.cp-req-number { color: #8b9aab; font-size: 10px; }
.cp-req-domain { margin-left: auto; color: #8b9aab; font-size: 10px; }
.cp-req strong { color: #2c465f; font-size: 12.5px; font-weight: 600; line-height: 1.5; }
.cp-req p { display: -webkit-box; margin: 0; overflow: hidden; color: #62788e; font-size: 11px; line-height: 1.65; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.cp-req-more { align-self: flex-end; margin-top: 1px; color: #6485a5; font-size: 10.5px; }
@media (max-width: 1080px) { .cp-detail-body, .cp-ownership { grid-template-columns: minmax(0, 1fr); } .cp-prose + .cp-prose, .cp-owner-col + .cp-owner-col { border-left: 0; border-top: 1px solid #edf1f6; } }
@media (max-width: 860px) { .capability-layout { grid-template-columns: minmax(0, 1fr); } .cp-tree-panel { position: static; max-height: 360px; } .cp-grid, .cp-req-list { grid-template-columns: minmax(0, 1fr); } .cp-facts { grid-template-columns: repeat(2, minmax(0, 1fr)); } .cp-facts > div:nth-child(2) { border-right: 0; } .cp-facts > div:nth-child(-n + 2) { border-bottom: 1px solid #edf1f6; } .cp-map-row { grid-template-columns: minmax(0, 1fr); gap: 10px; } .cp-map-axis { display: grid; grid-template-columns: auto minmax(0, 1fr) auto; align-items: center; column-gap: 8px; } .cp-map-level { grid-column: 1 / -1; } .cp-map-axis h3 { margin: 0; } .cp-map-stat { width: auto; } .cp-map-axis .cp-progress-track { grid-column: 1 / -1; } .cp-map-more { grid-column: 1 / -1; margin-top: 2px; } }
</style>
