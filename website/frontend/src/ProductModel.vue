<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch, type CSSProperties } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  ArrowRight,
  BookOpen,
  FileText,
  GitBranch,
  Layers,
  ListTree,
  Network,
  Plus,
  Search,
  X,
} from 'lucide-vue-next'
import {
  api,
  errorText,
  sameId,
  segment,
  type Asset,
  type Data,
  type Draft,
  type GraphData,
} from './api'
import { businessTabs, businessTarget, draft, indexGraph, saveJson } from './businessModel'
import { label, matches, text, time, tone } from './ui'
import { assetFields, type Field } from './fields'
import BusinessLibrary from './BusinessLibrary.vue'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import FieldEditor from './FieldEditor.vue'
import ModelBar from './ModelBar.vue'
import ModelAddDrawer, { type ModelAddOption } from './ModelAddDrawer.vue'
import ModelImportDrawer from './ModelImportDrawer.vue'
import ModelEditDrawer from './ModelEditDrawer.vue'
import ModelPdsList, { type PdsListRow } from './ModelPdsList.vue'
import ModelSelect from './ModelSelect.vue'
import ModelSearchWindow from './ModelSearchWindow.vue'
import ModelRowPreview from './ModelRowPreview.vue'
import ModelStandbyDrawer from './ModelStandbyDrawer.vue'
import { PDS_SEARCH_FIELDS, matchesModelSearch, type SearchCondition } from './modelSearch'
import Operations from './Operations.vue'
import Pagination from './Pagination.vue'
import ProductDetail from './ProductDetail.vue'
import ProductAssembly from './ProductAssembly.vue'
import ProductCompositionDrawer from './ProductCompositionDrawer.vue'
import ProductStructureDetailDrawer from './ProductStructureDetailDrawer.vue'
import RecordData from './RecordData.vue'
import {
  conditionByName,
  loadProductStructure,
  productStructureExtension,
  productGroupInfo,
  productLineInfo,
  type ProductStructureSelection,
} from './productStructureModel'
import type { AssemblyTabKey } from './productStructureTypes'

const props = defineProps<{
  graph: GraphData
  types: string[]
  editor: boolean
  historical: boolean
}>()
const route = useRoute()
const router = useRouter()
const kind = computed(() => props.types[0] || 'PRODUCT')
const canEdit = computed(() => props.editor && !props.historical)
const structureBaseline = computed(() => props.graph.baselineId || undefined)
watch(
  () => [props.graph.baselineId, props.graph.nodes.length],
  () => { void loadProductStructure(structureBaseline.value, true).catch(() => {}) },
  { immediate: true },
)

/* ---------- 产品目录口径 ---------- */
const LINE_ORDER = ['存款', '贷款', '中间业务及金融服务', '投资', '资金与同业']
const GROUP_ORDER: Record<string, string[]> = {
  存款: ['对公存款'],
  贷款: ['自营贷款', '买方信贷', '票据贴现'],
  中间业务及金融服务: [
    '票据承兑',
    '债券承销',
    '非融资性保函',
    '委托贷款',
    '融智咨询',
    '信用鉴证',
    '账户管理',
    '结算管理',
    '票据交易',
    '外汇交易',
  ],
  投资: ['债券投资', '基金投资'],
  资金与同业: ['存放同业', '同业存单', '同业拆借', '债券质押式回购'],
}
const compareText = (a: string, b: string) => a.localeCompare(b, 'zh', { numeric: true })
// 产品线改名后仍沿用原产品线的排布位置、产品组顺序与主题色
const LINE_ALIASES: { test: RegExp; line: string }[] = [
  { test: /存款/, line: '存款' },
  { test: /贷款/, line: '贷款' },
  { test: /中间/, line: '中间业务及金融服务' },
  { test: /投资/, line: '投资' },
  { test: /同业|资金/, line: '资金与同业' },
]
const canonicalLine = (line: string) =>
  LINE_ORDER.includes(line) ? line : LINE_ALIASES.find((r) => r.test.test(line))?.line || line
const lineOrderIndex = (line: string) => {
  const i = LINE_ORDER.indexOf(canonicalLine(line))
  return i < 0 ? LINE_ORDER.length : i
}
const groupOrderIndex = (line: string, group: string) => {
  const list = GROUP_ORDER[canonicalLine(line)]
  if (!list) return 999
  const i = list.indexOf(group)
  return i < 0 ? list.length : i
}
const rawLine = (a: Asset) =>
  String(a.attributes?.productLine || a.attributes?.productGroup || a.attributes?.parentName || '未归类').trim() || '未归类'
const rawGroup = (a: Asset) =>
  String(a.attributes?.productGroup || a.attributes?.parentName || a.attributes?.productLine || '未归类').trim() || '未归类'

function categoryDefinitionAttributes(tier: string, name: string): Data {
  const info = tier === '产品线' ? productLineInfo(name) : tier === '产品组' ? productGroupInfo(name) : undefined
  if (!info) return {}
  return { purpose: info.purpose, definition: info.definition, scope: info.scope, remarks: info.remarks }
}

// 当前基线只加载 PRODUCT 资产，目录分类由属性合成；历史基线保留服务端分类节点并裁剪到产品域
const catalogGraph = computed<GraphData>(() => {
  const source = props.graph
  const serverCategories = source.nodes.filter((a) => a.type === 'PRODUCT_CATEGORY')
  const productNodes = source.nodes.filter((a) => a.type === 'PRODUCT')
  if (serverCategories.length) {
    const categories = serverCategories.map((asset) => {
      const extra = categoryDefinitionAttributes(String(asset.attributes?.productTier || ''), asset.name)
      return Object.keys(extra).length ? { ...asset, attributes: { ...asset.attributes, ...extra } } : asset
    })
    const keep = [...categories, ...productNodes]
    const keepIds = new Set(keep.map((a) => String(a.id)))
    return {
      nodes: keep,
      edges: source.edges.filter((e) => keepIds.has(String(e.sourceId)) && keepIds.has(String(e.targetId))),
    }
  }
  const lines = new Map<string, Map<string, Asset[]>>()
  for (const p of productNodes.slice().sort((a, b) => compareText(a.code, b.code))) {
    const line = rawLine(p)
    const group = rawGroup(p)
    if (!lines.has(line)) lines.set(line, new Map())
    const groups = lines.get(line)!
    if (!groups.has(group)) groups.set(group, [])
    groups.get(group)!.push(p)
  }
  const nodes: Asset[] = []
  const edges: GraphData['edges'] = []
  let seq = 0
  const lineNames = [...lines.keys()].sort((a, b) => lineOrderIndex(a) - lineOrderIndex(b) || compareText(a, b))
  for (const line of lineNames) {
    const lineId = `category:line:${line}`
    nodes.push({
      id: lineId,
      code: lineId,
      name: line,
      domain: 'BUSINESS',
      type: 'PRODUCT_CATEGORY',
      status: 'READ_ONLY',
      version: 0,
      orgId: '',
      updatedAt: null,
      attributes: {
        productTier: '产品线',
        productLine: line,
        synthetic: true,
        ...categoryDefinitionAttributes('产品线', line),
      },
    })
    const groups = lines.get(line)!
    const groupNames = [...groups.keys()].sort(
      (a, b) => groupOrderIndex(line, a) - groupOrderIndex(line, b) || compareText(a, b),
    )
    for (const group of groupNames) {
      const groupId = `category:group:${line}:${group}`
      nodes.push({
        id: groupId,
        code: groupId,
        name: group,
        domain: 'BUSINESS',
        type: 'PRODUCT_CATEGORY',
        status: 'READ_ONLY',
        version: 0,
        orgId: '',
        updatedAt: null,
        attributes: {
          productTier: '产品组',
          productLine: line,
          productGroup: group,
          synthetic: true,
          ...categoryDefinitionAttributes('产品组', group),
        },
      })
      edges.push({ id: `tree:${seq++}`, sourceId: groupId, targetId: lineId, type: 'TREE_PARENT' })
      for (const p of groups.get(group)!) {
        nodes.push(p)
        edges.push({ id: `tree:${seq++}`, sourceId: String(p.id), targetId: groupId, type: 'TREE_PARENT' })
      }
    }
  }
  return { nodes, edges }
})

const index = computed(() => indexGraph(catalogGraph.value))
const all = computed(() => catalogGraph.value.nodes)
const allSet = computed(() => new Set(all.value))
const products = computed(() => all.value.filter((a) => a.type === 'PRODUCT'))
const isCategory = (a?: Asset) => a?.type === 'PRODUCT_CATEGORY'

function tierOf(a: Asset): string {
  if (!isCategory(a)) return '基础产品'
  const tier = String(a.attributes?.productTier || '')
  if (tier) return tier
  return index.value.parent.get(a)?.type === 'PRODUCT_CATEGORY' ? '产品组' : '产品线'
}
const lineCategoryNodes = computed(() =>
  all.value
    .filter((a) => isCategory(a) && tierOf(a) === '产品线')
    .sort((a, b) => lineOrderIndex(a.name) - lineOrderIndex(b.name) || compareText(a.name, b.name)),
)
const groupCategoryNodes = computed(() => all.value.filter((a) => isCategory(a) && tierOf(a) === '产品组'))

function parentOf(a: Asset): Asset | undefined {
  const p = index.value.parent.get(a)
  if (p && p !== a && allSet.value.has(p)) return p
  if (a.type === 'PRODUCT') {
    const group = String(a.attributes?.productGroup || a.attributes?.parentName || '').trim()
    if (group) return groupCategoryNodes.value.find((n) => n.name === group)
  }
  return undefined
}
function compareNodes(a: Asset, b: Asset): number {
  const ac = isCategory(a)
  const bc = isCategory(b)
  if (ac !== bc) return ac ? -1 : 1
  if (ac && bc) {
    const at = tierOf(a)
    const bt = tierOf(b)
    if (at !== bt) return at === '产品线' ? -1 : 1
    if (at === '产品线') return lineOrderIndex(a.name) - lineOrderIndex(b.name) || compareText(a.name, b.name)
    const parent = parentOf(a)
    const line = parent?.name || String(a.attributes?.productLine || rawLine(a))
    return groupOrderIndex(line, a.name) - groupOrderIndex(line, b.name) || compareText(a.name, b.name)
  }
  return compareText(a.code, b.code)
}
const childrenMap = computed(() => {
  const map = new Map<Asset, Asset[]>()
  for (const a of all.value) map.set(a, [])
  for (const a of all.value) {
    const p = parentOf(a)
    if (p && p !== a) map.get(p)?.push(a)
  }
  for (const list of map.values()) list.sort(compareNodes)
  return map
})
const childrenOf = (a?: Asset): Asset[] => (a ? childrenMap.value.get(a) || [] : [])
const roots = computed(() => all.value.filter((a) => !parentOf(a)).sort(compareNodes))

const productCounts = computed(() => {
  const map = new Map<string, number>()
  const visiting = new Set<string>()
  const count = (a: Asset): number => {
    const key = String(a.id)
    const cached = map.get(key)
    if (cached !== undefined) return cached
    if (a.type === 'PRODUCT') {
      map.set(key, 1)
      return 1
    }
    if (visiting.has(key)) return 0
    visiting.add(key)
    let total = 0
    for (const child of childrenOf(a)) total += count(child)
    visiting.delete(key)
    map.set(key, total)
    return total
  }
  for (const a of all.value) count(a)
  return map
})
const countOf = (a: Asset) => productCounts.value.get(String(a.id)) ?? 0
const lineCount = computed(() => lineCategoryNodes.value.length)
const groupCount = computed(() => groupCategoryNodes.value.length)
const productMetrics = computed(() => [
  { value: lineCount.value, label: '条产品线' },
  { value: groupCount.value, label: '个产品组' },
  { value: products.value.length, label: '项基础产品' },
])

function lineOfCategory(a: Asset): string {
  if (!isCategory(a)) return rawLine(a)
  if (tierOf(a) === '产品线') return a.name
  const attrLine = String(a.attributes?.productLine || '').trim()
  if (attrLine) return attrLine
  const p = index.value.parent.get(a)
  if (p && p.type === 'PRODUCT_CATEGORY' && tierOf(p) === '产品线') return p.name
  return lineCategoryNodes.value.find((line) => childrenOf(line).some((k) => sameId(k.id, a.id)))?.name || ''
}
function productLineOf(a: Asset): string {
  const direct = String(a.attributes?.productLine || '').trim()
  if (direct) return direct
  const p = parentOf(a)
  if (p) return lineOfCategory(p) || p.name
  return rawLine(a)
}
function productGroupOf(a: Asset): string {
  const direct = String(a.attributes?.productGroup || '').trim()
  if (direct) return direct
  const p = parentOf(a)
  if (p && tierOf(p) === '产品组') return p.name
  return rawGroup(a)
}
function siblingsOf(a?: Asset): Asset[] {
  if (!a) return []
  const p = parentOf(a)
  if (!p) return []
  return childrenOf(p).filter((x) => x.type === 'PRODUCT' && !sameId(x.id, a.id))
}

const productLineFilter = ref('')
const productGroupFilter = ref('')
const lineOptions = computed(() => [...new Set(lineCategoryNodes.value.map((a) => a.name))])
const productLineFilterOptions = computed(() => [...new Set(products.value
  .map((a) => String(a.attributes.productLine || '')).filter(Boolean))].sort(compareText))
const productGroupFilterOptions = computed(() => [...new Set(products.value
  .filter((a) => !productLineFilter.value || String(a.attributes.productLine || '') === productLineFilter.value)
  .map((a) => String(a.attributes.productGroup || '')).filter(Boolean))].sort(compareText))
const productLineFilterSelectOptions = computed(() => [
  { value: '', label: '全部产品线' },
  ...productLineFilterOptions.value.map((name) => ({ value: name, label: name })),
])
const productGroupFilterSelectOptions = computed(() => [
  { value: '', label: '全部产品组' },
  ...productGroupFilterOptions.value.map((name) => ({ value: name, label: name })),
])
watch(productLineFilter, () => {
  if (productGroupFilter.value && !productGroupFilterOptions.value.includes(productGroupFilter.value)) productGroupFilter.value = ''
})
function groupsForLine(line: string): string[] {
  if (!line) return []
  const names = groupCategoryNodes.value.filter((g) => lineOfCategory(g) === line).map((g) => g.name)
  return [...new Set(names)].sort(
    (a, b) => groupOrderIndex(line, a) - groupOrderIndex(line, b) || compareText(a, b),
  )
}

/* ---------- 基础状态 ---------- */
const filter = ref('')
const searchConditions = ref<SearchCondition[]>([])
const previewRow = ref<PdsListRow | null>(null)
const sort = ref('code')
const reverse = ref(false)
const page = ref(1)
const size = ref(50)
const selected = shallowRef<Asset>()
const dirTree = ref<InstanceType<typeof DirectoryTree>>()
watch(dirTree, async (tree) => {
  if (!tree) return
  await nextTick()
  tree.collapseAll()
})
const flashKey = ref('')
let flashTimer: ReturnType<typeof setTimeout> | undefined
const relatedTicket = ref(0)

function chainOf(a?: Asset): Asset[] {
  const chain: Asset[] = []
  const seen = new Set<Asset>()
  let cur = a
  while (cur && !seen.has(cur)) {
    seen.add(cur)
    chain.unshift(cur)
    cur = parentOf(cur)
  }
  return chain
}
const selectedKey = computed(() => (selected.value ? String(selected.value.id) : ''))
const productMainStateKey = computed(() => (selected.value ? `detail:${selected.value.id}` : 'list'))
const selectedChain = computed(() => chainOf(selected.value))

const columnLabels: Record<string, string> = {
  productGroup: '产品组',
  purpose: '目的',
  definition: '定义',
  scope: '范围（包括/不包括）',
  remarks: '备注',
}
const tableColumns = computed(() => {
  const fields = assetFields('BUSINESS', 'PRODUCT')
  return ['purpose', 'definition', 'scope', 'productGroup', 'remarks']
    .map((key) => fields.find((f) => f.key === key))
    .filter((f): f is Field => !!f)
    .map((f) => ({ ...f, label: columnLabels[f.key] || f.label }))
})
const sortColumns = computed(() => [{ key: 'code', label: '编码' }, { key: 'name', label: '名称' }, ...tableColumns.value])
const FIELD_ORDER = [
  'legacyProductText',
  'productTier',
  'parentName',
  'purpose',
  'definition',
  'scope',
  'remarks',
]
const fields = computed<Field[]>(() => {
  const merged = new Map<string, Field>()
  for (const f of assetFields('BUSINESS', 'PRODUCT')) merged.set(f.key, f)
  const labels: Record<string, string> = {
    purpose: '目的',
    definition: '定义',
    scope: '范围（包括/不包括）',
    remarks: '备注',
  }
  const longKeys = ['purpose', 'definition', 'scope', 'remarks']
  const order = (key: string) => {
    const i = FIELD_ORDER.indexOf(key)
    return i < 0 ? FIELD_ORDER.length : i
  }
  return [...merged.values()]
    .filter((f) => !['productLine', 'productGroup'].includes(f.key))
    .sort((a, b) => order(a.key) - order(b.key))
    .map((f) => ({
      ...f,
      label: labels[f.key] || f.label,
      kind: longKeys.includes(f.key) ? 'textarea' : f.kind,
      readonly: ['parentName', 'productTier', 'level', 'marketClass', 'processKind'].includes(f.key),
    }))
})

/* ---------- 树形目录 ---------- */
const dirRows = computed<DirRow[]>(() => {
  const rows: DirRow[] = []
  const seen = new Set<string>()
  const visit = (a: Asset, d: number) => {
    const key = String(a.id)
    if (seen.has(key)) return
    seen.add(key)
    const at = rows.length
    rows.push({ a, depth: d, count: 0, end: 0 })
    let count = 0
    for (const kid of childrenOf(a)) {
      if (seen.has(String(kid.id))) continue
      count++
      visit(kid, d + 1)
    }
    rows[at].count = count
    rows[at].end = rows.length
  }
  for (const r of roots.value) visit(r, 0)
  for (const a of all.value) visit(a, 0)
  return rows
})
const dirMeta = (a: Asset): DirMeta => {
  if (isCategory(a)) {
    const tier = tierOf(a)
    return { level: tier === '产品线' ? 'L1' : 'L2', tag: tier }
  }
  return { level: 'L3', tag: '基础产品', code: a.code }
}
const dirCanAdd = (a: Asset) => canEdit.value && isCategory(a) && tierOf(a) === '产品组'
const dirCanDrag = (a: Asset) => canEdit.value && a.type === 'PRODUCT'
const dirReadonly = (a: Asset) => isCategory(a)

/* ---------- 条件实例化谱系 ---------- */
type ViewKey = 'tree' | 'lineage' | 'assembly'
const view = ref<ViewKey>('tree')
const assemblyRef = ref<InstanceType<typeof ProductAssembly> | null>(null)
const pendingAssemblyFocus = ref<{ tab: AssemblyTabKey; selection?: ProductStructureSelection } | null>(null)
const structureSelection = ref<ProductStructureSelection | null>(null)
const structureDrawerOpen = ref(false)
const compositionOpen = ref(false)
const compositionProduct = ref<Asset | null>(null)
const pendingProductDrawerId = ref<string | null>(null)
function setView(next: ViewKey) {
  if (view.value === next) return
  pendingAssemblyFocus.value = null
  pendingProductDrawerId.value = null
  view.value = next
}
function applyAssemblyFocus() {
  const pending = pendingAssemblyFocus.value
  if (!pending || !assemblyRef.value) return
  pendingAssemblyFocus.value = null
  assemblyRef.value.focus(pending.tab, pending.selection)
}
watch(assemblyRef, () => {
  void nextTick(applyAssemblyFocus)
})
async function openAssembly(tab: AssemblyTabKey, selection?: ProductStructureSelection) {
  pendingAssemblyFocus.value = { tab, selection }
  if (view.value !== 'assembly') view.value = 'assembly'
  await nextTick()
  applyAssemblyFocus()
}
function openStructureDetail(selection: ProductStructureSelection) {
  structureSelection.value = selection
  structureDrawerOpen.value = true
}
function openComposition(product?: Asset | null) {
  if (!product || !canEdit.value) return
  compositionProduct.value = product
  compositionOpen.value = true
}
function updateStructureSelection(selection: ProductStructureSelection) {
  structureSelection.value = selection
}
function openProductDrawerFromStructure(code: string) {
  structureDrawerOpen.value = false
  const product = products.value.find((item) => item.code === code)
  if (!product) return
  openDrawer(product)
}
async function jumpStructureToDirectory(tab: AssemblyTabKey, _name?: string, productCode?: string) {
  const current = structureSelection.value
  if (!current) return
  const target: ProductStructureSelection = {
    ...current,
    ...(productCode ? { productCode } : {}),
  }
  structureDrawerOpen.value = false
  await openAssembly(tab, target)
}
function openProductFromStructureDirectory(code: string) {
  const product = products.value.find((item) => item.code === code)
  if (!product) return
  structureDrawerOpen.value = false
  pendingAssemblyFocus.value = null
  view.value = 'tree'
  if (!isSelected(product)) selectNode(product)
}
function jumpProductToDirectory() {
  const product = editing.value
  if (!product) return
  const target = products.value.find((item) => sameId(item.id, product.id)) || product
  pendingAssemblyFocus.value = null
  if (view.value === 'tree') {
    if (!isSelected(target)) selectNode(target)
    return
  }
  dialog.value = false
  pendingProductDrawerId.value = String(target.id)
  view.value = 'tree'
  selectNode(target)
}
function afterViewEnter() {
  if (pendingProductDrawerId.value) {
    const assetId = pendingProductDrawerId.value
    pendingProductDrawerId.value = null
    const product = products.value.find((item) => sameId(item.id, assetId))
    if (product) openDrawer(product)
  }
}
function openConditionFromLineage(tag: ConditionTag) {
  if (!tag.conditionName) return
  const condition = conditionByName(tag.conditionName)
  if (!condition) return
  const productCode = previewCard.value?.asset.code
  previewOpen.value = false
  openStructureDetail({ kind: 'condition', id: condition.id, ...(productCode ? { productCode } : {}) })
}
async function locateFromLineage(a: Asset) {
  view.value = 'tree'
  if (!isSelected(a)) selectNode(a)
  await nextTick()
  await locateInList(a)
  await nextTick()
  dirTree.value?.reveal(a)
}

type ConditionTag = { text: string; rule: boolean; conditionName?: string }
type LineageCard = {
  asset: Asset
  conditions: ConditionTag[]
  legacy: string[]
  conditional: boolean
  mapped: boolean
  depends: boolean
}
type LineageGroup = { name: string; cards: LineageCard[] }
type LineageColumn = { line: string; groups: LineageGroup[]; subColumns: LineageGroup[][]; total: number }

function legacyOf(a: Asset): string[] {
  const raw = String(a.attributes?.legacyProductText || '').trim()
  return raw
    ? raw
        .split(/[\n、,，;；]+/)
        .map((s) => s.trim())
        .filter(Boolean)
    : []
}
// 规则型条件不体现在「」枚举标签中，需从备注提炼简短规则标签
function ruleCondition(remarks: string): string {
  if (/准入/.test(remarks)) {
    const ratings = [...new Set(remarks.match(/(?<![A-Za-z])(?:AAA|AA|BBB|A)(?:[+-])?(?![A-Za-z])/g) || [])]
    return `准入规则${ratings.length ? ' ' + ratings.join(' / ') : ''}（规则型）`
  }
  const clause = (remarks.split(/[，。；;\n]/)[0] || remarks).trim()
  const equation = clause.match(/^([^，。：:为]{2,10})为(.{1,14})$/)
  if (equation) return `${equation[1]} = ${equation[2]}（规则型）`
  return `${clause.length > 14 ? clause.slice(0, 13) + '…' : clause}（规则型）`
}
function conditionsOf(a: Asset): ConditionTag[] {
  const configured = productStructureExtension(a).instantiationConditions
  if (configured.length) {
    return configured.map((item) => ({
      text: String(item.configuration?.remark || item.condition?.name || item.token),
      rule: false,
      ...(item.condition ? { conditionName: item.condition.name } : {}),
    }))
  }
  const remarks = String(a.attributes?.remarks || '').trim()
  if (!remarks) return []
  // 仅描述依赖关系的句子不是实例化条件；与条件说明混写时只剔除依赖句
  const rest = remarks.replace(/[^。；;\n]*依赖关系[^。；;\n]*[。；;\n]?/g, '').trim()
  if (!rest) return []
  return [{ text: ruleCondition(rest), rule: true }]
}
function dependencyNames(remarks: string): string[] {
  const names: string[] = []
  for (const m of remarks.matchAll(/[与和]([^。；;\n]+?)(?:建立|存在|形成|构成|有)?依赖关系/g))
    names.push(...m[1].split(/[、，,/]/).map((s) => s.trim()).filter(Boolean))
  if (!names.length)
    for (const m of remarks.matchAll(/依赖于?([^。；;\n]+)/g))
      names.push(...m[1].split(/[、，,/]/).map((s) => s.trim()).filter(Boolean))
  return [...new Set(names)]
}
function lineageCard(a: Asset, byName: Map<string, Asset>): LineageCard {
  const conditions = conditionsOf(a)
  const legacy = legacyOf(a)
  const remarks = String(a.attributes?.remarks || '')
  return {
    asset: a,
    conditions,
    legacy,
    conditional: conditions.length > 0,
    mapped: legacy.length > 0,
    depends: dependencyNames(remarks).some((name) => byName.has(name)),
  }
}
function lineageCardSummary(card: LineageCard): string {
  const source = card.conditional ? `条件实例化（${card.conditions.length} 个条件）` : '直接映射'
  return `${source} → ${card.mapped ? `${card.legacy.length} 项可售` : '待映射'}`
}
function lineageCardAria(card: LineageCard): string {
  const dependency = card.depends ? '，存在跨产品依赖' : ''
  return `${card.asset.name}，${lineageCardSummary(card)}${dependency}，点击查看实例化速览`
}
// 产品组较多时拆为多个子列：每子列不超过 6 组，按原顺序均分。
const GROUPS_PER_SUBCOL = 6
function splitGroups(groups: LineageGroup[]): LineageGroup[][] {
  const parts = Math.min(groups.length, Math.max(1, Math.ceil(groups.length / GROUPS_PER_SUBCOL)))
  if (parts === 1) return [groups]
  const size = Math.ceil(groups.length / parts)
  const result: LineageGroup[][] = []
  for (let start = 0; start < groups.length; start += size) result.push(groups.slice(start, start + size))
  return result
}
const lineage = computed<LineageColumn[]>(() => {
  const byLine = new Map<string, Map<string, Asset[]>>()
  for (const p of products.value) {
    const line = productLineOf(p)
    const group = productGroupOf(p)
    if (!byLine.has(line)) byLine.set(line, new Map())
    const groups = byLine.get(line)!
    if (!groups.has(group)) groups.set(group, [])
    groups.get(group)!.push(p)
  }
  const byName = new Map(products.value.map((p) => [p.name, p]))
  return [...byLine.keys()]
    .sort((a, b) => lineOrderIndex(a) - lineOrderIndex(b) || compareText(a, b))
    .map((line) => {
      const groups: LineageGroup[] = [...byLine.get(line)!.keys()]
        .sort((a, b) => groupOrderIndex(line, a) - groupOrderIndex(line, b) || compareText(a, b))
        .map((name) => ({
          name,
          cards: [...byLine.get(line)!.get(name)!]
            .sort((a, b) => compareText(a.code, b.code))
            .map((p) => lineageCard(p, byName)),
        }))
      const total = groups.reduce((n, g) => n + g.cards.length, 0)
      return { line, groups, subColumns: splitGroups(groups), total }
    })
})
const lineageCards = computed(() => lineage.value.flatMap((col) => col.groups.flatMap((g) => g.cards)))
// 轨道数随产品线及其子列数动态变化，每个子列一条最小 170px 的轨道，列宽不足时容器内横向滚动
const lineageGrid = computed(() => {
  const tracks = lineage.value.reduce((n, col) => n + col.subColumns.length, 0)
  return tracks ? `repeat(${tracks}, minmax(170px, 1fr))` : ''
})
const dependencyEdges = computed<{ a: Asset; b: Asset }[]>(() => {
  const byName = new Map(products.value.map((p) => [p.name, p]))
  const seen = new Set<string>()
  const edges: { a: Asset; b: Asset }[] = []
  for (const p of products.value) {
    for (const name of dependencyNames(String(p.attributes?.remarks || ''))) {
      const other = byName.get(name)
      if (!other || sameId(other.id, p.id)) continue
      const key = [String(p.id), String(other.id)].sort().join('|')
      if (seen.has(key)) continue
      seen.add(key)
      edges.push({ a: p, b: other })
    }
  }
  return edges
})
/* ---------- 谱系节点实例化速览（缓冲页） ---------- */
const previewOpen = ref(false)
const previewCard = shallowRef<LineageCard>()
type LineageScope = { kind: 'line'; line: string } | { kind: 'group'; line: string; group: string }
const previewScope = shallowRef<LineageScope>()
const previewSeq = ref(0)
const cardByName = computed(() => new Map(lineageCards.value.map((c) => [c.asset.name, c])))
const preview = computed(() => {
  const card = previewCard.value
  if (!card) return null
  const a = card.asset
  const attrs = a.attributes || {}
  const remarks = String(attrs.remarks ?? '').trim()
  const dependsOn = dependencyNames(remarks)
    .filter((name) => name !== a.name)
    .map((name) => ({ name, card: cardByName.value.get(name) }))
  const ownDeps = new Set(dependsOn.map((item) => item.name))
  const dependedBy = dependencyEdges.value
    .filter((edge) => sameId(edge.b.id, a.id) && !ownDeps.has(edge.a.name))
    .map((edge) => ({ name: edge.a.name, card: cardByName.value.get(edge.a.name)! }))
  return {
    card,
    asset: a,
    line: productLineOf(a),
    group: productGroupOf(a),
    remarks,
    dependsOn,
    dependedBy,
    summary: [
      { key: 'legacyProductText', label: '对应客户现状表三级产品', value: text(attrs.legacyProductText) },
      { key: 'purpose', label: '目的', value: text(attrs.purpose) },
      { key: 'definition', label: '定义', value: text(attrs.definition) },
      { key: 'scope', label: '范围（包括/不包括）', value: text(attrs.scope) },
      { key: 'remarks', label: '备注', value: text(attrs.remarks) },
    ].filter((row) => row.value !== '—'),
    statusText: label(a.status),
    updated: time(a.updatedAt),
    standard: String(attrs.standardCode ?? '').trim(),
  }
})
const scopePreview = computed(() => {
  const scope = previewScope.value
  if (!scope) return null
  const col = lineage.value.find((item) => item.line === scope.line)
  if (!col) return null
  const group = scope.kind === 'group' ? col.groups.find((item) => item.name === scope.group) : undefined
  if (scope.kind === 'group' && !group) return null
  const cards = scope.kind === 'line' ? col.groups.flatMap((item) => item.cards) : group!.cards
  const conditional = cards.filter((card) => card.conditional).length
  const mapped = cards.filter((card) => card.mapped).length
  const stats = [
    ...(scope.kind === 'line' ? [{ label: '产品组', value: `${col.groups.length} 个` }] : []),
    { label: '基础产品', value: `${cards.length} 项` },
    { label: '条件实例化', value: `${conditional} 项` },
    ...(scope.kind === 'line' ? [{ label: '直接映射', value: `${cards.length - conditional} 项` }] : []),
    { label: '已映射', value: `${mapped} 项` },
    { label: '待映射', value: `${cards.length - mapped} 项` },
  ]
  const children = scope.kind === 'line'
    ? col.groups.map((item) => ({
        key: `g:${item.name}`,
        kind: 'group' as const,
        name: item.name,
        meta: `${item.cards.length} 项基础产品`,
        group: item,
      }))
    : group!.cards.map((card) => ({
        key: `p:${card.asset.id}`,
        kind: 'product' as const,
        name: card.asset.name,
        meta: `${card.conditional ? '条件实例化' : '直接映射'} · ${card.mapped ? `${card.legacy.length} 项可售` : '待映射'}`,
        card,
      }))
  const target = scope.kind === 'line'
    ? lineCategoryNodes.value.find((node) => node.name === col.line)
    : groupCategoryNodes.value.find((node) => node.name === scope.group && lineOfCategory(node) === col.line)
  return {
    kind: scope.kind,
    levelLabel: scope.kind === 'line' ? '产品线' : '产品组',
    name: scope.kind === 'line' ? col.line : scope.group,
    line: col.line,
    stats,
    childrenLabel: scope.kind === 'line' ? '下辖产品组' : '基础产品',
    children,
    target,
    actionLabel: scope.kind === 'line' ? '查看产品线详情' : '查看产品组详情',
  }
})
const previewStyle = computed<CSSProperties>(() => ({
  '--lc': '#a30000',
  '--lc2': '#870000',
  '--ls': '#fdeeee',
  '--ls-tint': '#fdeeee55',
  '--lc44': '#a3000044',
}) as CSSProperties)
const previewTitle = computed(() => {
  if (preview.value) return `${preview.value.asset.name} · 实例化速览`
  if (scopePreview.value) return `${scopePreview.value.name} · ${scopePreview.value.levelLabel}速览`
  return '实例化速览'
})
function openLineagePreview(card: LineageCard) {
  previewScope.value = undefined
  previewCard.value = card
  previewSeq.value++
  previewOpen.value = true
}
function openLinePreview(col: LineageColumn) {
  previewCard.value = undefined
  previewScope.value = { kind: 'line', line: col.line }
  previewSeq.value++
  previewOpen.value = true
}
function openGroupPreview(col: LineageColumn, group: LineageGroup) {
  previewCard.value = undefined
  previewScope.value = { kind: 'group', line: col.line, group: group.name }
  previewSeq.value++
  previewOpen.value = true
}
function openScopeChild(child: { kind: 'group' | 'product'; group?: LineageGroup; card?: LineageCard }) {
  if (child.kind === 'group' && child.group && previewScope.value?.kind === 'line') {
    previewScope.value = { kind: 'group', line: previewScope.value.line, group: child.group.name }
    previewSeq.value++
  } else if (child.card) {
    openLineagePreview(child.card)
  }
}
function previewRelated(card?: LineageCard) {
  if (!card || card === previewCard.value) return
  previewScope.value = undefined
  previewCard.value = card
  previewSeq.value++
}
function closePreview() {
  previewOpen.value = false
}
async function goFromPreview() {
  const target = previewCard.value?.asset
  if (!target) return
  previewOpen.value = false
  await locateFromLineage(target)
}
async function goFromScopePreview() {
  const target = scopePreview.value?.target
  if (!target) return
  previewOpen.value = false
  await locateFromLineage(target)
}
watch(lineageCards, (cards) => {
  const current = previewCard.value
  if (!current) return
  const fresh = cards.find((c) => sameId(c.asset.id, current.asset.id))
  if (fresh) previewCard.value = fresh
  else if (previewOpen.value) previewOpen.value = false
})

/* ---------- 选中 ---------- */
function isSelected(a: Asset) {
  return !!selected.value && sameId(selected.value.id, a.id)
}
function selectNode(a: Asset) {
  selected.value = a
  if (String(route.query.asset || '') !== String(a.id)) {
    void router.replace({ query: { ...route.query, asset: String(a.id) } })
  }
  page.value = 1
}
function defaultSelection(): Asset | undefined {
  return roots.value[0] || all.value[0]
}
function selectRoot() {
  const target = defaultSelection()
  if (target) selectNode(target)
}
function clearSelection() {
  selected.value = undefined
  filter.value = ''
  searchConditions.value = []
  productLineFilter.value = ''
  productGroupFilter.value = ''
  page.value = 1
  dirTree.value?.clearSearch()
  if (typeof route.query.asset === 'string') {
    const next = { ...route.query }
    delete next.asset
    void router.replace({ query: next })
  }
}
function reloadSelected() {
  const current = selected.value
  const fresh = current ? all.value.find((a) => sameId(a.id, current.id)) : undefined
  selected.value = fresh
  if (editing.value) {
    const target = editing.value
    editing.value = all.value.find((a) => sameId(a.id, target.id)) || target
  }
  inlineAsset.value = undefined
}
watch(all, reloadSelected)

/* ---------- 清单 ---------- */
function subtree(a: Asset) {
  const set = new Set<Asset>([a])
  for (const item of set) for (const child of childrenOf(item)) if (!set.has(child)) set.add(child)
  return set
}
const listScoped = computed(() => !!selected.value)
const listScopeLabel = computed(() => {
  const current = selected.value
  if (!current) return ''
  if (!isCategory(current)) return `仅显示当前基础产品「${current.name}」`
  return childrenOf(current).length
    ? `已限定「${current.name}」及其下级`
    : `仅显示末级分类「${current.name}」`
})
const list = computed(() => {
  const set = listScoped.value && selected.value ? subtree(selected.value) : null
  const val = (a: Asset) => String(a[sort.value] ?? a.attributes[sort.value] ?? '')
  return products.value
    .filter((a) => (!set || set.has(a)) && matchesModelSearch(productSearchValues(a), filter.value, searchConditions.value)
      && (!productLineFilter.value || String(a.attributes.productLine || '') === productLineFilter.value)
      && (!productGroupFilter.value || String(a.attributes.productGroup || '') === productGroupFilter.value))
    .sort((a, b) => compareText(val(a), val(b)) * (reverse.value ? -1 : 1))
})
const pageRows = computed(() => list.value.slice((page.value - 1) * size.value, page.value * size.value))
function productSearchValues(a: Asset) {
  return { ...a.attributes, code: a.code, name: a.name, levelLabel: 'L3' }
}
function productListRow(a: Asset): PdsListRow {
  return {
    id: String(a.id), code: a.code, name: a.name, level: 'L3',
    purpose: text(a.attributes.purpose), definition: text(a.attributes.definition),
    scope: text(a.attributes.scope),
  }
}
const productListRows = computed<PdsListRow[]>(() => pageRows.value.map(productListRow))
const productMeasureRows = computed<PdsListRow[]>(() => list.value.map(productListRow))
function selectProductRow(row: PdsListRow) {
  previewRow.value = row
}
function goProductPreview() {
  const row = previewRow.value
  if (!row) return
  previewRow.value = null
  const asset = products.value.find((a) => String(a.id) === row.id)
  if (asset) selectNode(asset)
}
const exportRows = computed(() => list.value)
watch([filter, sort, selected, productLineFilter, productGroupFilter, searchConditions], () => {
  page.value = 1
})

function toggleSort(key: string) {
  reverse.value = sort.value === key && !reverse.value
  sort.value = key
}

function flashRow(id: string) {
  flashKey.value = id
  if (flashTimer) clearTimeout(flashTimer)
  flashTimer = setTimeout(() => {
    flashKey.value = ''
    flashTimer = undefined
  }, 1200)
}

async function locateInList(a: Asset, edit = false) {
  if (!isSelected(a)) selectNode(a)
  filter.value = ''
  await nextTick()
  const idx = list.value.findIndex((x) => sameId(x.id, a.id))
  if (idx >= 0) page.value = Math.floor(idx / size.value) + 1
  if (edit && canEdit.value && a.type === 'PRODUCT') openInline(a)
  await nextTick()
  const rows = Array.from(document.querySelectorAll<HTMLElement>('.list-panel tr[data-row]'))
  const row = rows.find((el) => el.dataset.row === String(a.id))
  if (!row) return
  const behavior: ScrollBehavior = window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth'
  row.scrollIntoView({ block: 'nearest', behavior })
  flashRow(String(a.id))
  if (edit) row.querySelector<HTMLInputElement>('input.cell-input')?.focus({ preventScroll: true })
}
function locateFromTree(a: Asset) {
  void locateInList(a)
}
function inlineFromTree(a: Asset) {
  void locateInList(a, true)
}
function retireFromTree(a: Asset) {
  openDrawer(a)
  retire.value = true
}
function onTreeDrop(payload: { item: Asset; parent?: Asset }) {
  move(payload.item, payload.parent)
}

/* ---------- 抽屉 / 行内编辑 ---------- */
const editing = shallowRef<Asset>()
const rawEditingAttributes = computed<Data>(() =>
  Object.fromEntries(Object.entries(editing.value?.attributes || {}).filter(([key]) => key !== 'legacyProductText')),
)
const inlineAsset = shallowRef<Asset>()
const form = ref<Data>({})
const name = ref('')
const code = ref('')
const busy = ref(false)
const failure = ref('')
const dialog = ref(false)
const retire = ref(false)
const templates = ref(false)
const addOpen = ref(false)
const importOpen = ref(false)
const partial = ref('')
const manualOpen = ref(false)
const manualAsset = shallowRef<Asset>()
const manualLine = ref('')
const manualGroup = ref('')
const standbyOpen = ref(false)
const currentLine = computed(() => String(form.value.productLine || '').trim())
const currentGroup = computed(() => String(form.value.productGroup || '').trim())
const groupOptions = computed(() => groupsForLine(currentLine.value))
const lineSelectOptions = computed(() => [
  { value: '', label: '请选择产品线', disabled: true },
  ...(currentLine.value && !lineOptions.value.includes(currentLine.value)
    ? [{ value: currentLine.value, label: currentLine.value }] : []),
  ...lineOptions.value.map((name) => ({ value: name, label: name })),
])
const groupSelectOptions = computed(() => [
  { value: '', label: '请选择产品组', disabled: true },
  ...(currentGroup.value && !groupOptions.value.includes(currentGroup.value)
    ? [{ value: currentGroup.value, label: currentGroup.value }] : []),
  ...groupOptions.value.map((name) => ({ value: name, label: name })),
])

type RelatedLink = { id: string | number; name: string; type: string }
const extraRelated = shallowRef<RelatedLink[]>([])
const related = computed<RelatedLink[]>(() => {
  if (!editing.value) return []
  const local: RelatedLink[] = [...(index.value.links.get(editing.value) || [])]
    .filter((x) => !['PRODUCT_CATEGORY', 'LEGACY_PRODUCT'].includes(x.type))
    .map((x) => ({ id: String(x.id), name: x.name, type: x.type }))
  const seen = new Set(local.map((x) => String(x.id)))
  return [...local, ...extraRelated.value.filter((x) => !seen.has(String(x.id)))]
})

function productValues(a: Asset): Data {
  const values: Data = JSON.parse(JSON.stringify(a.attributes || {}))
  const line = productLineOf(a)
  const group = productGroupOf(a)
  values.productTier = '基础产品'
  values.productLine = String(values.productLine || line)
  values.productGroup = String(values.productGroup || group)
  values.parentName = String(values.parentName || values.productGroup)
  values.parentCode = ''
  return values
}
function newProductDefaults(target?: Asset): Data {
  const source = target || selected.value
  let line = ''
  let group = ''
  if (source) {
    if (source.type === 'PRODUCT') {
      line = productLineOf(source)
      group = productGroupOf(source)
    } else if (source.type === 'PRODUCT_CATEGORY') {
      if (tierOf(source) === '产品组') {
        line = lineOfCategory(source)
        group = source.name
      } else {
        line = source.name
      }
    }
  }
  if (!line) line = lineOptions.value[0] || ''
  if (!group) group = groupsForLine(line)[0] || ''
  return { productTier: '基础产品', productLine: line, productGroup: group, parentName: group, parentCode: '' }
}
function loadRelated(a: Asset) {
  const ticket = ++relatedTicket.value
  extraRelated.value = []
  if (props.historical) return
  type RelationRow = {
    sourceId: string
    sourceCode: string
    sourceName: string
    sourceType: string
    targetId: string
    targetCode: string
    targetName: string
    targetType: string
  }
  void api<RelationRow[]>(`/modeling/relations?assetId=${segment(a.id)}`)
    .then((rows) => {
      if (ticket !== relatedTicket.value || !editing.value || !sameId(editing.value.id, a.id)) return
      const seen = new Set<string>()
      const localLinks = index.value.links.get(a)
      if (localLinks) for (const x of localLinks) seen.add(String(x.id))
      const out: RelatedLink[] = []
      for (const row of rows) {
        const other = sameId(row.sourceId, a.id)
          ? { id: String(row.targetId), name: row.targetName, type: row.targetType }
          : { id: String(row.sourceId), name: row.sourceName, type: row.sourceType }
        if (['PRODUCT_CATEGORY', 'LEGACY_PRODUCT'].includes(other.type) || seen.has(other.id)) continue
        seen.add(other.id)
        out.push(other)
      }
      extraRelated.value = out
    })
    .catch(() => {
      /* 关联关系加载失败时保留本地父子关联 */
    })
}
function openDrawer(a?: Asset) {
  if (a && a.type !== 'PRODUCT') return
  failure.value = ''
  partial.value = ''
  retire.value = false
  inlineAsset.value = undefined
  dialog.value = true
  editing.value = a
  relatedTicket.value++
  extraRelated.value = []
  if (a) {
    loadRelated(a)
    name.value = a.name
    code.value = a.code
    form.value = productValues(a)
  } else {
    name.value = ''
    code.value = ''
    form.value = {}
  }
}
function create(target?: Asset) {
  if (!canEdit.value) return
  const defaults = newProductDefaults(target)
  manualAsset.value = undefined
  manualLine.value = String(defaults.productLine || '')
  manualGroup.value = String(defaults.productGroup || '')
  manualOpen.value = true
}

const createOptions: ModelAddOption[] = [
      { key: 'blank', title: '新增基础产品', description: '新建基础产品并维护产品线与产品组', icon: Plus },
  { key: 'template', title: '从模板新建', description: '选择已发布模板快速创建', icon: ListTree },
]

async function chooseCreate(key: string) {
  addOpen.value = false
  await nextTick()
  if (key === 'template') templates.value = true
  else create()
}
function editManual(a: Asset) {
  if (!canEdit.value || !a || a.type !== 'PRODUCT') return
  manualAsset.value = a
  manualLine.value = productLineOf(a)
  manualGroup.value = productGroupOf(a)
  manualOpen.value = true
}
function openInline(a: Asset) {
  if (!canEdit.value || a.type !== 'PRODUCT') return
  inlineAsset.value = a
  name.value = a.name
  code.value = a.code
  form.value = productValues(a)
  failure.value = ''
  partial.value = ''
}
function cancelInline() {
  inlineAsset.value = undefined
  failure.value = ''
  partial.value = ''
}
function editingInline(a: Asset) {
  return !!inlineAsset.value && sameId(inlineAsset.value.id, a.id)
}
function editableColumn(key: string) {
  return !['parentName', 'parentCode', 'productTier', 'productLine', 'productGroup', 'level', 'marketClass', 'processKind'].includes(key)
}
function onRowClick(a: Asset) {
  if (inlineAsset.value) return
  openDrawer(a)
}
function onLineChange(value: string) {
  const next = groupsForLine(value)[0] || ''
  form.value = { ...form.value, productLine: value, productGroup: next, parentName: next, parentCode: '' }
}
function onGroupChange(value: string) {
  form.value = { ...form.value, productGroup: value, parentName: value, parentCode: '' }
}
function move(item: Asset | undefined, p?: Asset) {
  if (!canEdit.value || !item || item.type !== 'PRODUCT') return
  if (!p) {
    failure.value = '基础产品需归属到产品组，请拖拽到产品组节点。'
    return
  }
  if (!isCategory(p) || tierOf(p) !== '产品组') {
    failure.value = '只能将基础产品调整到产品组节点。'
    return
  }
  const current = parentOf(item)
  if (current && sameId(current.id, p.id)) return
  manualAsset.value = item
  manualLine.value = lineOfCategory(p) || productLineOf(item)
  manualGroup.value = p.name
  manualOpen.value = true
}
function outgoing(row: Draft) {
  return (row.relations || []).map((r) => ({ ...r }))
}

async function save() {
  if (!canEdit.value || busy.value || !name.value.trim() || !code.value.trim()) return
  busy.value = true
  failure.value = ''
  partial.value = ''
  const base = editing.value || inlineAsset.value
  const values: Data = JSON.parse(JSON.stringify(form.value))
  const title = name.value.trim()
  const line = String(values.productLine || '').trim()
  const group = String(values.productGroup || '').trim()
  if (!line || !group) {
    failure.value = '请选择产品线与产品组。'
    busy.value = false
    return
  }
  values.productTier = '基础产品'
  values.productLine = line
  values.productGroup = group
  values.parentName = group
  values.parentCode = ''
  try {
    const row = base
      ? await api<Draft>('/modeling/drafts', { method: 'POST', body: { assetId: base.id } })
      : await draft(kind.value, code.value.trim(), title, values)
    partial.value = String(row.id)
    if (base && String(row.baseVersion) !== String(base.version)) throw new Error('生效版本已变化，请刷新后核对。')
    const relations = outgoing(row)
    if (base || relations.length)
      await api(`/modeling/drafts/${segment(row.id)}`, {
        method: 'PATCH',
        revision: row.revision,
        body: { revision: row.revision, name: title, attributes: values, relations },
      })
    partial.value = ''
    await router.push({ path: '/modeling', query: { draft: String(row.id) } })
  } catch (e) {
    failure.value = errorText(e)
  } finally {
    busy.value = false
  }
}

/* ---------- 路由定位 ---------- */
watch(
  [() => route.query.asset, all],
  ([raw]) => {
    if (!raw) { selected.value = undefined; return }
    const key = String(raw)
    const target = all.value.find((a) => String(a.id) === key || a.code === key)
    if (!target) return
    selected.value = target
    page.value = 1
    void nextTick(() => dirTree.value?.reveal(target))
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  if (flashTimer) clearTimeout(flashTimer)
  relatedTicket.value++
})
</script>

<template>
  <div class="product-model">
    <ModelBar class="product-toolbar" :metrics="productMetrics" :readonly="historical">
      <template #controls>
      <div class="segmented" role="group" aria-label="展示方式">
        <button type="button" :aria-pressed="view === 'tree'" @click="setView('tree')">
          <ListTree :size="15" aria-hidden="true" />树形目录
        </button>
        <button type="button" :aria-pressed="view === 'assembly'" @click="setView('assembly')">
          <Layers :size="15" aria-hidden="true" />产品结构
        </button>
      </div>
      </template>
      <template #actions>
      <template v-if="view === 'tree'">
        <template v-if="canEdit">
          <button type="button" class="button primary" @click="addOpen = true"><Plus :size="14" aria-hidden="true" />新增</button>
          <button type="button" class="button" @click="standbyOpen = true">备用与待发布</button>
          <button type="button" class="button" @click="importOpen = true">导入清单</button>
        </template>
        <button type="button" class="button" :disabled="!exportRows.length" @click="saveJson('产品清单', exportRows)">
          导出筛选清单 · {{ exportRows.length }}
        </button>
      </template>
      </template>
    </ModelBar>

    <p v-if="failure && !dialog" class="inline-error" role="alert">{{ failure }}</p>
    <RouterLink v-if="partial && !busy" class="link" :to="{ path: '/modeling', query: { draft: partial } }">
      草稿已创建，更新未确认，请核对草稿
    </RouterLink>

    <Transition name="model-view-swap" mode="out-in" @after-enter="afterViewEnter">
    <div v-if="view === 'tree'" class="product-layout">
      <DirectoryTree
        ref="dirTree"
        class="tree-panel"
        title="产品目录"
        :rows="dirRows"
        :total="all.length"
        :selected-id="selectedKey"
        :editor="canEdit"
        :historical="historical"
        :meta="dirMeta"
        :can-add="dirCanAdd"
        :can-drag="dirCanDrag"
        :readonly="dirReadonly"
        empty-text="暂无产品目录数据。"
        search-placeholder="搜索产品或产品组"
        add-label="新增基础产品"
        @select="selectNode"
        @open-detail="openDrawer"
        @add-child="create"
        @inline-edit="inlineFromTree"
        @retire="retireFromTree"
        @locate="locateFromTree"
        @drop="onTreeDrop"
      />

      <div class="product-main">
        <Transition name="model-view-swap" mode="out-in">
          <div :key="productMainStateKey" class="product-main-state">
        <div v-if="selected" class="model-detail-back">
          <button type="button" @click="clearSelection"><ArrowLeft :size="14" aria-hidden="true" />返回列表</button>
        </div>
        <section v-if="selected" class="panel detail-panel">
          <ProductDetail
            v-if="selected"
            :key="selected.id"
            :node="selected"
            :chain="selectedChain"
            :parent="parentOf(selected)"
            :children="childrenOf(selected)"
            :siblings="siblingsOf(selected)"
            :counts="productCounts"
            :product-count="countOf(selected)"
            @select="selectNode"
            @open-structure-detail="openStructureDetail"
          >
            <template #actions>
              <template v-if="!isCategory(selected)">
                <button type="button" class="button" @click="openDrawer(selected)">完整属性与关联</button>
                <button v-if="canEdit" type="button" class="button" @click="editManual(selected)">编辑基础产品</button>
                <button v-if="canEdit" type="button" class="button" @click="openComposition(selected)">配置产品结构</button>
                <RouterLink class="button" :to="{ path: '/governance', query: { tab: 'baselines', asset: selected.id } }">
                  追溯基线
                </RouterLink>
              </template>
              <button
                v-else-if="canEdit && tierOf(selected) === '产品组'"
                type="button"
                class="button"
                @click="create(selected)"
              >
                新增基础产品
              </button>
            </template>
          </ProductDetail>
          <div v-else class="detail-empty">
            <b>{{ products.length ? '未选择产品节点' : '暂无产品目录数据' }}</b>
            <button v-if="products.length" type="button" class="link" @click="selectRoot">选中根节点</button>
          </div>
        </section>

        <section v-else class="panel list-panel product-list-panel" aria-label="产品清单">
          <div class="list-panel-head">
            <div class="list-head">
              <h4>产品清单</h4>
              <span class="list-head-sub">{{ list.length }} 项</span>
            </div>
          </div>
          <ModelSearchWindow v-model="filter" v-model:conditions="searchConditions" :fields="PDS_SEARCH_FIELDS" placeholder="搜索名称或编号" />
          <div class="filter list-filter product-list-filters">
            <ModelSelect v-model="productLineFilter" class="model-filter-select" :options="productLineFilterSelectOptions" aria-label="按产品线筛选" />
            <ModelSelect v-model="productGroupFilter" class="model-filter-select" :options="productGroupFilterSelectOptions" aria-label="按产品组筛选" />
            <span class="list-count">{{ list.length }} 项</span>
          </div>
          <div class="simple-list-scroll">
            <ModelPdsList :rows="productListRows" :measure-rows="productMeasureRows" resize-key="product" empty-text="当前条件下没有基础产品。" @select="selectProductRow" />
          </div>
          <Pagination
            :page="page"
            :page-size="size"
            :total="list.length"
            @update:page="page = $event"
            @update:page-size="size = $event; page = 1"
          />
        </section>
          </div>
        </Transition>
      </div>
    </div>

    <ProductAssembly
      v-else
      ref="assemblyRef"
      :products="products"
      :editable="canEdit"
      :baseline-id="structureBaseline || ''"
      @open-product="openProductFromStructureDirectory"
    />
    </Transition>
    <ProductStructureDetailDrawer
      v-model:open="structureDrawerOpen"
      :selection="structureSelection"
      :products="products"
      @update:selection="updateStructureSelection"
      @open-product="openProductDrawerFromStructure"
      @jump-directory="jumpStructureToDirectory"
    />
    <ProductCompositionDrawer v-model="compositionOpen" :product="compositionProduct" :baseline-id="structureBaseline || ''" />
    <el-drawer v-model="dialog" :title="(editing ? '查看与变更' : '新增') + '基础产品'" size="min(680px,95vw)">
      <div class="drawer-form">
        <div v-if="editing" class="drawer-jump-row">
          <button type="button" class="button" @click="jumpProductToDirectory">跳转到产品目录</button>
        </div>
        <div class="form-grid">
          <label class="field">产品编码<input v-model.trim="code" disabled /></label>
          <label class="field">基础产品<input v-model="name" disabled /></label>
          <label class="field"
            >产品线
            <ModelSelect
              :model-value="currentLine"
              :options="lineSelectOptions"
              :disabled="true"
              aria-label="产品线"
              @change="onLineChange(String($event))"
            />
          </label>
          <label class="field"
            >产品组
            <ModelSelect
              :model-value="currentGroup"
              :options="groupSelectOptions"
              :disabled="true"
              aria-label="产品组"
              @change="onGroupChange(String($event))"
            />
          </label>
        </div>
        <FieldEditor v-model="form" :fields="fields" :disabled="true" />
        <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
        <div v-if="canEdit" class="button-row">
          <button v-if="editing" type="button" class="button" @click="retire = !retire">申请退役</button>
          <button v-if="editing" type="button" class="button primary" @click="openComposition(editing)">配置产品结构</button>
        </div>
        <Transition name="fade-slide">
          <div v-if="retire && editing && canEdit" class="retire-wrap">
            <Operations collection="retirements" :context="{ assetId: editing.id }" />
          </div>
        </Transition>
        <template v-if="editing">
          <h3>关联与变更影响 · {{ related.length }}</h3>
          <div v-for="a in related" :key="a.id">
            <RouterLink
              v-if="businessTabs[a.type] && !historical"
              class="link"
              :to="businessTarget(a)"
            >
              {{ label(a.type) }} · {{ a.name }}
            </RouterLink>
            <span v-else>{{ label(a.type) }} · {{ a.name }}</span>
          </div>
          <details>
            <summary>基线原始属性</summary>
            <RecordData :value="rawEditingAttributes" />
          </details>
        </template>
      </div>
    </el-drawer>
    <el-dialog v-model="templates" title="选择已发布模板" width="min(960px,95vw)">
      <BusinessLibrary v-if="templates" :graph="graph" :editor="editor" :scenario="false" :picker="types" />
    </el-dialog>
    <ModelAddDrawer v-model="addOpen" :options="createOptions" @select="chooseCreate" />
    <ModelImportDrawer v-model="importOpen" model-label="产品" model-type="PRODUCT" />
    <ModelEditDrawer
      v-model="manualOpen"
      model="PRODUCT"
      :asset="manualAsset"
      :product-line="manualLine"
      :product-group="manualGroup"
      :historical="historical"
    />
    <ModelStandbyDrawer v-model="standbyOpen" title="产品模型 · 备用与待发布" :types="['PRODUCT']" :editor="editor" />
    <ModelRowPreview v-if="previewRow" :row="previewRow" @close="previewRow = null" @go="goProductPreview" />
  </div>
</template>

<style scoped>
.product-model {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  align-content: start;
  min-width: 0;
}
.product-toolbar .segmented button {
  white-space: nowrap;
  transition: background-color 0.18s ease, color 0.18s ease;
}
/* ---------- 树形目录 ---------- */
.product-layout {
  display: grid;
  grid-template-columns: clamp(260px, 23%, 340px) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
  min-width: 0;
  animation: view-in 0.2s ease both;
}
.tree-panel {
  position: sticky;
  top: 72px;
  max-height: calc(100dvh - 84px);
}
.product-main {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 14px;
  align-items: start;
  min-width: 0;
}
.product-main-state { display: grid; grid-template-columns: minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
.detail-panel {
  padding: 0;
  overflow: hidden;
  min-width: 0;
}
.detail-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 36px 18px;
  color: var(--muted);
  font-size: 13px;
  text-align: center;
  line-height: 1.7;
}
.detail-empty b {
  color: var(--ink);
  font-size: 14px;
}
.list-panel {
  overflow: hidden;
}
.list-panel-head {
  padding: 15px 7px 0;
}
.list-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding-bottom: 10px;
  border-bottom: 1px solid #edf1f6;
}
.list-head h4 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: #23272e;
  position: relative;
  padding-left: 10px;
  line-height: 22px;
}
.list-head h4::before {
  content: '';
  position: absolute;
  left: 0;
  top: 4px;
  bottom: 4px;
  width: 3px;
  border-radius: 2px;
  background: var(--action);
}
.list-head-sub {
  font-size: 11.5px;
  color: #8d97a7;
}
.list-filter {
  padding: 10px 12px;
  border-bottom: 1px solid var(--line);
}
.list-search {
  flex: 1 1 240px;
  max-width: 360px;
}
.list-count {
  font-size: 12px;
  color: var(--muted);
  font-variant-numeric: tabular-nums;
}
.list-scope {
  font-size: 12px;
  color: var(--muted);
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.list-panel .table-scroll {
  max-height: 60vh;
  overflow: auto;
}
.list-panel td {
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.list-panel th:first-child,
.list-panel td:first-child {
  position: sticky;
  left: 0;
  background: var(--surface);
  z-index: 1;
}
.list-panel tr:hover td:first-child {
  background: #fff7f7;
}
.list-panel tr.selected td {
  background: var(--selected-surface);
}
.cell-code {
  font-family: var(--font-mono);
  font-size: 12px;
  color: #6b7686;
  white-space: nowrap;
}
.ops {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.row-name {
  font-size: 14px;
  font-weight: 500;
  text-align: left;
}
.cell-input {
  width: 145px;
}
.list-empty {
  padding: 26px 16px;
  text-align: center;
  color: var(--muted);
  font-size: 13px;
}

/* ---------- 条件实例化谱系 ---------- */
.lineage {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px;
  min-width: 0;
  animation: view-in 0.2s ease both;
}
.lg-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-bottom: 8px;
  border-bottom: 2px solid #e3e8ef;
  min-width: 0;
}
.lg-head h3 {
  display: flex;
  align-items: center;
  gap: 9px;
  font-size: 17px;
  line-height: 24px;
  font-weight: 700;
  color: var(--ink);
}
.lg-head h3::before {
  content: '';
  flex: 0 0 auto;
  width: 4px;
  height: 18px;
  border-radius: 2px;
  background: #c00000;
}
.lg-head p {
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--muted);
}
.lg-legend {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 18px;
  padding: 7px 12px;
  border: 1px solid #e3e8ef;
  border-radius: 8px;
  background: var(--surface);
  font-size: 11.5px;
  line-height: 1.5;
  color: #5b6577;
}
.lg-lg-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.lg-lg-item b {
  color: var(--ink);
  font-weight: 700;
}
.lg-lg-item .lg-kind { font-size: 10px; padding: 3px 6px; }
.lg-bar {
  flex: 0 0 auto;
  display: inline-block;
  width: 18px;
  height: 15px;
  border-radius: 3px;
  background: #f7f9fc;
  border: 1px solid #e3e8ef;
}
.lg-bar.is-cond {
  border-left: 4px solid #c00000;
  background: #fdecec;
}
.lg-bar.is-plain {
  border: 1px dashed #b9c2cf;
  background: #fff;
}
.lg-cols {
  display: grid;
  /* 实际轨道数由数据动态生成（见 lineageGrid），此处为无脚本兜底 */
  grid-template-columns: repeat(5, minmax(170px, 1fr));
  gap: 10px;
  align-items: start;
  overflow-x: auto;
  padding: 2px 2px 6px;
  min-width: 0;
}
.lg-empty {
  margin: 0;
  padding: 30px 12px;
  text-align: center;
  color: #8d97a7;
  font-size: 12.5px;
  background: var(--surface);
  border: 1px dashed #d5dce6;
  border-radius: 10px;
}
.lg-col {
  min-width: 0;
  background: var(--surface);
  border: 1px solid #e3e8ef;
  border-top: 4px solid var(--lc, #546371);
  border-radius: 10px;
  overflow: hidden;
  box-shadow: 0 1px 3px rgba(20, 30, 50, 0.05);
}
.lg-col-head {
  padding: 9px 12px 10px;
  color: #fff;
  background: linear-gradient(135deg, var(--lc, #546371), var(--lc2, #546371cc));
}
.lg-col-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.lg-col-top b {
  font-size: 14.5px;
  font-weight: 700;
  line-height: 1.25;
}
.lg-ratio {
  flex: 0 0 auto;
  font-size: 12px;
  font-weight: 700;
  background: rgba(255, 255, 255, 0.22);
  border: 1px solid rgba(255, 255, 255, 0.45);
  border-radius: 999px;
  padding: 2px 8px;
  white-space: nowrap;
}
.lg-col-sub {
  font-size: 10.5px;
  opacity: 0.94;
  margin-top: 4px;
}
.lg-col-sub b {
  font-weight: 700;
}
.lg-col-body {
  padding: 9px 10px 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.lg-col-body.is-split {
  flex-direction: row;
  gap: 10px;
  align-items: flex-start;
}
.lg-subcol {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.lg-group {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.lg-group-name {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  font-weight: 700;
  color: #5b6577;
  padding-left: 2px;
  min-width: 0;
}
.lg-group-name span {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.lg-group-name em {
  flex: 0 0 auto;
  font-style: normal;
  font-size: 9.5px;
  font-weight: 700;
  color: #8d97a7;
  background: #f1f4f8;
  border-radius: 999px;
  padding: 1px 5px;
}
.lg-cards {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.lg-card {
  display: block;
  width: 100%;
  min-width: 0;
  text-align: left;
  border: 1px solid #e3e8ef;
  border-radius: 8px;
  padding: 5px 8px 6px;
  background: #fbfcfd;
  color: inherit;
  transition:
    box-shadow 0.18s ease,
    border-color 0.18s ease,
    transform 0.18s ease,
    background-color 0.18s ease;
}
.lg-card:hover {
  border-color: #c9d3de;
  background: #fff;
  box-shadow: 0 2px 8px rgba(20, 30, 50, 0.09);
  transform: translateY(-1px);
}
.lg-card:active {
  transform: none;
}
.lg-card:focus-visible {
  box-shadow: var(--focus);
}
.lg-card.is-cond {
  border-left: 3px solid var(--lc, #546371);
  background: var(--ls-tint, #fbfcfd);
  padding-left: 7px;
}
.lg-card.is-cond:hover {
  background: var(--ls, #f3f5f8);
}
.lg-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  min-width: 0;
}
.lg-name {
  font-size: 13px;
  font-weight: 700;
  color: #23272e;
  line-height: 1.35;
  min-width: 0;
  overflow-wrap: anywhere;
}
.lg-kind {
  flex: 0 0 auto;
  font-size: 9px;
  font-weight: 700;
  line-height: 1;
  padding: 2.5px 5px;
  border-radius: 4px;
  white-space: nowrap;
}
.lg-kind.is-cond {
  color: var(--lc, #546371);
  background: var(--ls, #eef1f5);
  border: 1px solid var(--lc44, #cfd6e0);
}
.lg-kind.is-plain {
  color: #8d97a7;
  background: #fff;
  border: 1px dashed #cfd6e0;
}
.lg-brief {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 1px 4px;
  margin-top: 4px;
  min-width: 0;
  font-size: 11px;
  line-height: 1.4;
  color: #617188;
}
.lg-brief-source { white-space: nowrap; }
.lg-brief-arrow { color: var(--lc, #546371); font-weight: 700; }
.lg-brief-result { color: #37558a; font-weight: 700; white-space: nowrap; }
.lg-brief-result.is-pending { color: #b4690e; }
.lg-dep-dot {
  display: inline-block;
  flex: 0 0 auto;
  width: 6px;
  height: 6px;
  margin-left: 5px;
  border-radius: 50%;
  background: #6b46c1;
  vertical-align: 1px;
}
.lg-lg-item .lg-dep-dot { margin-left: 0; }
.lg-flow {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  margin-top: 4px;
  min-width: 0;
}
.lg-conds {
  display: flex;
  flex-wrap: wrap;
  gap: 3px;
  min-width: 0;
}
.lg-cond {
  font-size: 9.5px;
  font-weight: 700;
  line-height: 1.3;
  padding: 2.5px 5px;
  border-radius: 4px;
  white-space: normal;
  overflow-wrap: anywhere;
  max-width: 100%;
  color: var(--lc, #546371);
  background: var(--ls, #eef1f5);
  border: 1px solid var(--lc44, transparent);
}
.lg-arrow {
  font-size: 11px;
  font-weight: 700;
  color: var(--lc, #546371);
}
.lg-plain-note {
  font-size: 9.5px;
  color: #8d97a7;
}
.lg-grow {
  flex: 1;
}
.lg-inst {
  font-size: 9.5px;
  font-weight: 700;
  line-height: 1;
  padding: 3px 6px;
  border-radius: 4px;
  background: #e8eef9;
  color: #37558a;
  white-space: nowrap;
}
.lg-inst.is-none {
  background: #fff1e0;
  color: #b4690e;
}
.lg-dep-tag {
  font-size: 9.5px;
  font-weight: 700;
  line-height: 1;
  padding: 3px 5px;
  border-radius: 4px;
  background: #efe7fb;
  color: #6b46c1;
  white-space: nowrap;
}
.lg-ex {
  display: block;
  font-size: 9.5px;
  color: #8d97a7;
  margin-top: 3px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.lg-bands {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}
.lg-band {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 6px 10px;
  border-radius: 8px;
  padding: 7px 14px;
  font-size: 11.5px;
  line-height: 1.55;
  min-width: 0;
}
.lg-band.rule {
  background: var(--surface);
  border: 1px solid #e3e8ef;
  color: #5b6577;
}
.lg-band.rule b {
  flex: 0 0 auto;
  font-size: 12px;
  font-weight: 700;
  color: #b4690e;
  white-space: nowrap;
}
.lg-band.rule span {
  flex: 1 1 480px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.lg-band.dep {
  align-items: center;
  background: linear-gradient(90deg, #fff5f5, #fff);
  border: 1px solid #f3c9c9;
}
.lg-band-title {
  flex: 0 0 auto;
  font-size: 12.5px;
  font-weight: 700;
  color: #c00000;
  white-space: nowrap;
}
.lg-dep-nodes {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
}
.lg-dep-node {
  background: #fff;
  border: 1.5px solid #c00000;
  color: #7a1010;
  font-size: 12px;
  font-weight: 700;
  font-family: inherit;
  padding: 4px 12px;
  border-radius: 999px;
  white-space: nowrap;
}
.lg-dep-node.is-clickable {
  cursor: pointer;
  transition: background-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease;
}
.lg-dep-node.is-clickable:hover {
  background: #fff5f5;
  box-shadow: 0 2px 8px rgba(192, 0, 0, 0.16);
  transform: translateY(-1px);
}
.lg-dep-node.is-clickable:active {
  transform: none;
}
.lg-dep-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: #c00000;
  font-size: 10.5px;
  font-weight: 700;
  white-space: nowrap;
}
.lg-dep-link i {
  display: block;
  width: 34px;
  height: 0;
  border-top: 2px dashed #e08a8a;
}
.lg-dep-more {
  color: #c00000;
  font-size: 12px;
  font-weight: 700;
}
.lg-dep-note {
  flex: 1 1 320px;
  min-width: 0;
  font-size: 10.5px;
  color: #5b6577;
  line-height: 1.5;
}
.lg-foot {
  display: flex;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 12px;
  font-size: 11px;
  line-height: 1.6;
  color: #8d97a7;
}

/* ---------- 谱系节点实例化速览（缓冲页） ---------- */
:global(.el-drawer__body.lp-host) {
  padding: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}
.lp {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: #f5f7fb;
  color: #2b313b;
}
.lp-head {
  position: relative;
  flex: none;
  padding: 14px 18px 15px;
  color: #fff;
  background: linear-gradient(135deg, var(--lc, #546371), var(--lc2, #546371cc));
  overflow: hidden;
}
.lp-head::after {
  content: '';
  position: absolute;
  right: -36px;
  top: -48px;
  width: 160px;
  height: 160px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.1);
  pointer-events: none;
}
.lp-head-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.lp-crumbs {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 2px 6px;
  min-width: 0;
  font-size: 12px;
  line-height: 18px;
  color: rgba(255, 255, 255, 0.86);
}
.lp-crumb {
  overflow-wrap: anywhere;
}
.lp-crumb.is-cur {
  color: #fff;
  font-weight: 600;
}
.lp-crumb-sep {
  color: rgba(255, 255, 255, 0.6);
}
.lp-close {
  flex: none;
  width: 28px;
  height: 28px;
  padding: 0;
  border-radius: 8px;
  border: 1px solid rgba(255, 255, 255, 0.35);
  background: rgba(255, 255, 255, 0.14);
  color: #fff;
  display: grid;
  place-items: center;
  transition: background-color 0.16s ease, transform 0.16s ease;
}
.lp-close:hover {
  background: rgba(255, 255, 255, 0.28);
}
.lp-close:active {
  transform: scale(0.94);
}
.lp-title-row {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  margin-top: 8px;
}
.lp-title {
  margin: 0;
  font-size: 21px;
  line-height: 28px;
  font-weight: 700;
  color: #fff;
  letter-spacing: 0.2px;
  overflow-wrap: anywhere;
}
.lp-badge {
  display: inline-flex;
  align-items: center;
  height: 21px;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  white-space: nowrap;
  background: rgba(255, 255, 255, 0.94);
  color: var(--lc, #546371);
}
.lp-badge.is-plain {
  background: rgba(255, 255, 255, 0.8);
  color: #4a5563;
}
.lp-badge.is-dep {
  background: rgba(255, 255, 255, 0.2);
  color: #fff;
  border: 1px solid rgba(255, 255, 255, 0.35);
}
.lp-meta {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  margin-top: 8px;
  font-size: 12px;
  line-height: 18px;
  color: rgba(255, 255, 255, 0.88);
}
.lp-meta b {
  font-weight: 600;
  color: #fff;
}
.lp-meta > span + span::before {
  content: '·';
  margin-right: 6px;
  color: rgba(255, 255, 255, 0.55);
}
.lp-code {
  font-family: var(--font-mono);
  letter-spacing: 0.2px;
}
.lp-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 14px 16px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.lp-sec {
  min-width: 0;
  padding: 11px 13px 12px;
  background: #fff;
  border: 1px solid #e3e8ef;
  border-radius: 10px;
  box-shadow: 0 1px 2px rgba(20, 30, 50, 0.04);
  animation: lp-in 0.26s cubic-bezier(0.2, 0.75, 0.25, 1) both;
}
.lp-scroll > .lp-sec:nth-child(1) {
  animation-delay: 0.04s;
}
.lp-scroll > .lp-sec:nth-child(2) {
  animation-delay: 0.09s;
}
.lp-scroll > .lp-sec:nth-child(3) {
  animation-delay: 0.14s;
}
.lp-scroll > .lp-sec:nth-child(4) {
  animation-delay: 0.19s;
}
.lp-scroll > .lp-sec:nth-child(5) {
  animation-delay: 0.24s;
}
@keyframes lp-in {
  from {
    opacity: 0;
    transform: translateY(6px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}
.lp-sec-head {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 9px;
  min-width: 0;
}
.lp-ico {
  flex: none;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  display: grid;
  place-items: center;
  background: var(--ls, #eef1f5);
  color: var(--lc, #546371);
}
.lp-sec-head h4 {
  margin: 0;
  min-width: 0;
  font-size: 13px;
  line-height: 20px;
  font-weight: 700;
  color: #23272e;
  overflow-wrap: anywhere;
}
.lp-sec-en {
  margin-left: 1px;
  font-size: 9.5px;
  font-weight: 700;
  letter-spacing: 0.7px;
  color: #a6afbd;
  font-family: var(--font-mono);
}
.lp-kind-tag {
  flex: none;
  margin-left: auto;
  padding: 3px 7px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 700;
  line-height: 1;
  white-space: nowrap;
}
.lp-kind-tag.is-enum {
  color: var(--lc, #546371);
  background: var(--ls, #eef1f5);
  border: 1px solid var(--lc44, #cfd6e0);
}
.lp-kind-tag.is-rule {
  color: #b4690e;
  background: #fff4e3;
  border: 1px solid #f2d9b3;
}
.lp-cnt {
  flex: none;
  margin-left: auto;
  font-style: normal;
  font-size: 10.5px;
  font-weight: 700;
  min-width: 19px;
  height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  background: #f1f4f8;
  color: #6b7686;
  display: inline-grid;
  place-items: center;
  font-variant-numeric: tabular-nums;
}
.lp-flow {
  display: flex;
  align-items: stretch;
  flex-wrap: wrap;
  gap: 8px;
}
.lp-flow-step {
  flex: 1 1 140px;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 8px 10px;
  border-radius: 8px;
  background: #fafbfd;
  border: 1px solid #e7ecf2;
}
.lp-flow-cap {
  font-size: 10.5px;
  line-height: 1.4;
  font-weight: 600;
  color: #8d97a7;
}
.lp-flow-arrow {
  flex: none;
  align-self: center;
  display: grid;
  place-items: center;
  color: var(--lc, #546371);
}
.lp-conds {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  min-width: 0;
}
.lp-cond {
  max-width: 100%;
  padding: 3px 7px;
  border-radius: 5px;
  font-size: 11.5px;
  font-weight: 700;
  line-height: 1.35;
  overflow-wrap: anywhere;
  color: var(--lc, #546371);
  background: var(--ls, #eef1f5);
  border: 1px solid var(--lc44, transparent);
}
.lp-cond.is-rule {
  color: #b4690e;
  background: #fff4e3;
  border-color: #f2d9b3;
}
button.lp-cond {
  font-family: inherit;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}
button.lp-cond.is-modeled {
  border-style: solid;
  border-color: rgba(176, 0, 0, 0.24);
}
button.lp-cond.is-modeled:hover {
  border-color: rgba(176, 0, 0, 0.62);
  background: #fff0ee;
}
.lp-none-chip {
  align-self: flex-start;
  padding: 3px 7px;
  border-radius: 5px;
  font-size: 11.5px;
  line-height: 1.35;
  color: #7b8696;
  background: #fff;
  border: 1px dashed #cfd6e0;
}
.lp-mapped {
  align-self: flex-start;
  display: inline-flex;
  align-items: baseline;
  gap: 3px;
  padding: 3px 8px;
  border-radius: 5px;
  font-size: 11.5px;
  font-weight: 700;
  line-height: 1.35;
  color: #37558a;
  background: #e8eef9;
}
.lp-mapped b {
  font-size: 13px;
}
.lp-mapped.is-pending {
  color: #b4690e;
  background: #fff1e0;
}
.lp-remark {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 8px;
  background: #fffbf5;
  border: 1px solid #f2e3c8;
  min-width: 0;
}
.lp-remark:first-child {
  margin-top: 0;
}
.lp-remark-cap {
  display: block;
  margin-bottom: 3px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.3px;
  color: #a07a3c;
}
.lp-remark p {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.8;
  color: #4a4234;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.lp-map-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.lp-map-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 9px;
  border-radius: 999px;
  background: #f6f8fa;
  border: 1px solid #e4e9ef;
  color: #45505f;
  font-size: 12px;
  line-height: 18px;
  overflow-wrap: anywhere;
}
.lp-map-tag i {
  flex: none;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--lc, #546371);
}
.lp-pending {
  margin: 0;
  padding: 9px 11px;
  border-radius: 8px;
  background: #fff7ec;
  border: 1px dashed #ecc994;
  color: #7a5a24;
  font-size: 12.5px;
  line-height: 1.7;
}
.lp-pending b {
  color: #b4690e;
  margin-right: 2px;
}
.lp-dep-group + .lp-dep-group {
  margin-top: 10px;
}
.lp-dep-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 5px;
}
.lp-dep-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  padding: 3px 9px;
  border-radius: 999px;
  border: 1px solid #e3d5f7;
  background: #f6f1fd;
  color: #5a3aa0;
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
  text-align: left;
  overflow-wrap: anywhere;
  transition: background-color 0.16s ease, border-color 0.16s ease, transform 0.16s ease;
}
.lp-dep-chip.is-link:hover {
  background: #efe7fb;
  border-color: #c9b2ec;
  transform: translateY(-1px);
}
.lp-dep-chip.is-plain {
  border-style: dashed;
  background: #fafbfc;
  color: #7b8696;
  font-weight: 500;
}
.lp-summary {
  margin: 0;
  display: grid;
  gap: 8px;
}
.lp-summary > div {
  display: grid;
  grid-template-columns: 62px minmax(0, 1fr);
  gap: 8px;
  align-items: start;
}
.lp-summary dt {
  font-size: 11.5px;
  line-height: 1.75;
  font-weight: 600;
  color: #8d97a7;
}
.lp-summary dd {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.75;
  color: #3c4453;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  text-align: justify;
}
.lp-assembly {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 9px 0 0;
  padding-top: 9px;
  border-top: 1px dashed #e8ebf0;
}
.lp-assembly:first-child {
  margin-top: 0;
  padding-top: 0;
  border-top: 0;
}
.lp-assembly span {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 6px;
  background: #f5f7fa;
  color: #5b6577;
  font-size: 11.5px;
  line-height: 18px;
}
.lp-assembly b {
  color: var(--lc, #546371);
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
}
.lp-muted {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: #8d97a7;
}
.lp-foot {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 11px 16px 13px;
  background: #fff;
  border-top: 1px solid #e3e8ef;
  box-shadow: 0 -4px 14px rgba(20, 30, 50, 0.05);
  animation: lp-foot-in 0.26s ease 0.1s both;
}
@keyframes lp-foot-in {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}
.lp-foot-note {
  font-size: 11px;
  line-height: 1.55;
  color: #8d97a7;
}
.lp-foot-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.lp-foot-actions .button {
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease,
    color 0.16s ease,
    transform 0.16s ease,
    box-shadow 0.16s ease;
}
.lp-foot-actions .button:active {
  transform: translateY(1px);
}
.lp-cancel {
  min-width: 72px;
}
.lp-go {
  padding-left: 15px;
  padding-right: 15px;
  box-shadow: 0 3px 10px rgba(192, 0, 0, 0.22);
}
.lp-go:hover {
  box-shadow: 0 4px 12px rgba(192, 0, 0, 0.28);
}

/* ---------- 抽屉 ---------- */
.drawer-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  min-width: 0;
}
.drawer-form :deep(.model-select-host) { width: 100%; }
.drawer-form :deep(.model-select-trigger) { width: 100%; min-height: 34px; padding: 6px 28px 6px 10px; border: 1px solid var(--line); border-radius: var(--radius-controls); background: var(--surface); color: var(--ink); }
.drawer-form > * {
  min-width: 0;
}
.drawer-jump-row {
  display: flex;
  justify-content: flex-end;
}
.drawer-form h3 {
  margin: 0;
}
.drawer-assembly {
  border-top: 1px solid var(--line);
  padding-top: 12px;
  min-width: 0;
  overflow: hidden;
}
.drawer-sub-title {
  font-size: 14px;
}
.assembly-tip {
  margin: 0;
  font-size: 12.5px;
}

/* ---------- 条件实例化谱系：系统红色层级列表 ---------- */
.lg-cols { gap: 12px; padding: 0 0 4px; }
.lg-col {
  border: 1px solid #e5e8ee;
  border-top: 1px solid #e5e8ee;
  border-radius: 7px;
  background: #fff;
  box-shadow: none;
}
.lg-line-head {
  display: flex;
  align-items: center;
  width: 100%;
  min-height: 42px;
  padding: 8px 12px;
  border: 0;
  background: #b00000;
  color: #fff;
  font: inherit;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.4;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.16s ease;
}
.lg-line-head:hover { background: #9a0000; }
.lg-line-head:focus-visible { outline: 2px solid rgba(0, 0, 0, 0.28); outline-offset: -3px; }
.lg-col-body { gap: 18px; padding: 12px 10px 15px; }
.lg-col-body.is-split { gap: 12px; }
.lg-subcol { gap: 18px; }
.lg-group { gap: 0; }
.lg-group-head {
  display: flex;
  align-items: center;
  width: 100%;
  min-height: 29px;
  padding: 5px 9px;
  border: 1px solid #e7c1c1;
  border-radius: 4px;
  background: #fff1f1;
  color: #a00000;
  font: inherit;
  font-size: 12.5px;
  font-weight: 700;
  line-height: 1.45;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}
.lg-group-head:hover { border-color: #d99a9a; background: #fee9e9; }
.lg-group-head:focus-visible { outline: 2px solid rgba(176, 0, 0, 0.3); outline-offset: 1px; }
.lg-products {
  width: 100%;
  margin-top: 4px;
  border-collapse: collapse;
  border-spacing: 0;
  cursor: pointer;
}
.lg-products td { height: auto; padding: 0; border-bottom: 0; vertical-align: middle; }
.lg-product {
  display: block;
  width: 100%;
  min-height: 26px;
  padding: 3px 10px 3px 12px;
  border: 0;
  border-radius: 3px;
  background: transparent;
  color: #3a4656;
  font: inherit;
  font-size: 12.5px;
  font-weight: 500;
  line-height: 1.55;
  text-align: left;
  cursor: pointer;
  transform-origin: left center;
  transition: transform 0.18s ease, color 0.18s ease, background-color 0.18s ease;
}
.lg-products:hover .lg-product { transform: scale(1.035); }
.lg-products tr:hover .lg-product { color: #a00000; background: #fff8f8; }
.lg-product:focus-visible { outline: 2px solid rgba(176, 0, 0, 0.3); outline-offset: -2px; color: #a00000; background: #fff8f8; }

/* ---------- 产品线 / 产品组缓冲抽屉 ---------- */
.lp-scope-stats {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
  margin: 0;
}
.lp-scope-stats > div {
  min-width: 0;
  padding: 8px 9px;
  border: 1px solid #e4e9f0;
  border-radius: 8px;
  background: #fff;
}
.lp-scope-stats dt { color: #8997a8; font-size: 10.5px; line-height: 1.4; }
.lp-scope-stats dd { margin: 2px 0 0; color: #30445a; font-size: 12.5px; font-weight: 700; line-height: 1.45; overflow-wrap: anywhere; }
.lp-scope-list { display: flex; flex-direction: column; gap: 4px; }
.lp-scope-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-width: 0;
  padding: 7px 8px;
  border: 1px solid #e3e8ef;
  border-radius: 7px;
  background: #fbfcfd;
  color: #7b8a9b;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}
.lp-scope-item:hover { border-color: #ecc0c0; background: #fff7f7; }
.lp-scope-item:focus-visible { outline: 2px solid rgba(192, 0, 0, 0.28); outline-offset: 1px; }
.lp-scope-main { display: flex; flex: 1; flex-direction: column; gap: 2px; min-width: 0; }
.lp-scope-main b { color: #2c3c4f; font-size: 12px; font-weight: 600; line-height: 1.45; overflow-wrap: anywhere; }
.lp-scope-main small { color: #8897a8; font-size: 10.5px; line-height: 1.4; overflow-wrap: anywhere; }
@media (prefers-reduced-motion: reduce) {
  .lg-product,
  .lg-line-head,
  .lg-group-head,
  .lp-scope-item { transition: none; }
  .lg-products:hover .lg-product { transform: none; }
}

/* ---------- 动效 ---------- */
@keyframes view-in {
  from {
    opacity: 0;
  }
}
.detail-panel > * {
  animation: detail-in 0.2s cubic-bezier(0.2, 0.75, 0.25, 1) both;
}
@keyframes detail-in {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}
.list-panel td {
  transition: background-color 0.16s ease;
}
.list-panel tr.is-editing td {
  background: #fff8ee;
}
.list-panel tr.is-flash td {
  animation: row-flash 1.15s ease;
}
@keyframes row-flash {
  0% {
    background-color: #ffe1e1;
  }
  100% {
    background-color: transparent;
  }
}
.row-in-move {
  transition: transform 0.22s cubic-bezier(0.2, 0.75, 0.25, 1);
}
.row-in-enter-active {
  animation: row-in 0.2s ease both;
}
@keyframes row-in {
  from {
    opacity: 0;
    transform: translateY(3px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}
.list-empty {
  animation: detail-in 0.2s ease both;
}
.fade-slide-enter-active,
.fade-slide-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}
.fade-slide-enter-from,
.fade-slide-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

@media (prefers-reduced-motion: reduce) {
  .product-layout,
  .lineage,
  .detail-panel > *,
  .list-panel tr.is-flash td,
  .list-empty,
  .lp-sec,
  .lp-foot {
    animation: none;
  }
  .lg-card,
  .product-toolbar .segmented button,
  .row-in-move,
  .fade-slide-enter-active,
  .fade-slide-leave-active,
  .list-panel td,
  .lg-dep-node,
  .lp-close,
  .lp-dep-chip,
  .lp-foot-actions .button {
    transition: none;
  }
  :global(.el-overlay.lp-overlay.el-drawer-fade-enter-active),
  :global(.el-overlay.lp-overlay.el-drawer-fade-leave-active) {
    transition: none;
  }
}
@media (max-width: 900px) {
  .product-layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .tree-panel {
    position: static;
    max-height: 300px;
  }
}
</style>
