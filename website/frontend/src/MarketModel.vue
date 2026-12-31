<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  ChevronDown,
  ChevronUp,
  Expand,
  FileCode2,
  Image as ImageIcon,
  Info,
  ListTree,
  Maximize2,
  Minus,
  Network,
  Plus,
  RotateCcw,
  Search,
  Shrink,
  SlidersHorizontal,
  X,
} from 'lucide-vue-next'
import {
  api,
  download,
  errorText,
  sameId,
  segment,
  type Asset,
  type Data,
  type Draft,
  type GraphData,
} from './api'
import { businessTabs, businessTarget, draft, indexGraph, markets, saveJson } from './businessModel'
import { label, matches, text, time } from './ui'
import { assetFields, type Field } from './fields'
import {
  boxPaint,
  boxTextItems,
  buildCpc,
  cpcSvg,
  CPC_ROOTS_KEY,
  layoutCpc,
  marketLevelName,
  orderChildren,
  parseMarketLevel,
  svgToPng,
  type CpcBox,
  type CpcBoxRing,
  type CpcBoxView,
  type CpcEditMode,
  type CpcLayoutOverrides,
  type CpcLayoutSpacing,
  type CpcNode,
  type CpcNodeLayoutOverride,
} from './marketCpc'
import BusinessLibrary from './BusinessLibrary.vue'
import DirectoryTree, { type DirGroup, type DirMeta, type DirRow } from './DirectoryTree.vue'
import FieldEditor from './FieldEditor.vue'
import MarketCpcSvg from './MarketCpcSvg.vue'
import MarketDetail from './MarketDetail.vue'
import ModelEditDrawer from './ModelEditDrawer.vue'
import ModelBar from './ModelBar.vue'
import ModelAddDrawer, { type ModelAddOption } from './ModelAddDrawer.vue'
import ModelImportDrawer from './ModelImportDrawer.vue'
import ModelPdsList, { type PdsListRow } from './ModelPdsList.vue'
import ModelSelect from './ModelSelect.vue'
import ModelSearchWindow from './ModelSearchWindow.vue'
import ModelRowPreview from './ModelRowPreview.vue'
import ModelStandbyDrawer from './ModelStandbyDrawer.vue'
import { PDS_SEARCH_FIELDS, matchesModelSearch, type SearchCondition } from './modelSearch'
import Operations from './Operations.vue'
import Pagination from './Pagination.vue'
import RecordData from './RecordData.vue'

const props = defineProps<{
  graph: GraphData
  types: string[]
  editor: boolean
  historical: boolean
  marketCategory?: string
}>()
const route = useRoute()
const router = useRouter()
const kind = computed(() => props.types[0] || 'MARKET')
const index = computed(() => indexGraph(props.graph))

type ViewKey = 'tree' | 'cpc'

/* ---------- 基础状态 ---------- */
const view = ref<ViewKey>('cpc')
const MARKET_CPC_KEY = '市场'
const filter = ref('')
const searchConditions = ref<SearchCondition[]>([])
const previewRow = ref<PdsListRow | null>(null)
const marketClassFilter = ref('')
const marketLevelFilter = ref('')
const sort = ref('code')
const reverse = ref(false)
const page = ref(1)
const size = ref(50)
const selected = shallowRef<Asset>()
const checked = ref<string[]>([])
const dirTree = ref<InstanceType<typeof DirectoryTree>>()
const flashKey = ref('')
let flashTimer: ReturnType<typeof setTimeout> | undefined

/* ---------- 数据模型 ---------- */
const all = computed(() => props.graph.nodes.filter((a) => props.types.includes(a.type)))
const classOf = (a: Asset) => (markets.includes(String(a.attributes.marketClass)) ? String(a.attributes.marketClass) : '未分类')
const activeCategory = computed(() => (markets.includes(String(props.marketCategory || '')) ? String(props.marketCategory) : ''))
const tabs = computed(() => (all.value.some((a) => !markets.includes(String(a.attributes.marketClass))) ? [...markets, '未分类'] : markets))
const marketOverview = computed(() =>
  tabs.value.map((m) => ({
    label: m === '未分类' ? m : `${m}分类`,
    count: all.value.filter((a) => classOf(a) === m).length,
  })),
)
const marketMetrics = computed(() => marketOverview.value.map((item) => ({ value: item.count, label: item.label })))
const scope = computed(() => (activeCategory.value ? all.value.filter((a) => classOf(a) === activeCategory.value) : all.value))
const scopeSet = computed(() => new Set(scope.value))

function parentOf(a: Asset): Asset | undefined {
  const p = index.value.parent.get(a)
  return p && p !== a && p.type === a.type && scopeSet.value.has(p) && classOf(p) === classOf(a) ? p : undefined
}

const childrenMap = computed(() => {
  const map = new Map<Asset, Asset[]>()
  for (const a of scope.value) map.set(a, [])
  for (const a of scope.value) {
    const p = parentOf(a)
    if (p) map.get(p)!.push(a)
  }
  return map
})
const childrenOf = (a?: Asset): Asset[] => (a ? childrenMap.value.get(a) || [] : [])
const roots = computed(() => {
  const order: readonly string[] = markets
  const rank = (a: Asset) => {
    const idx = order.indexOf(classOf(a))
    return idx < 0 ? order.length : idx
  }
  return scope.value
    .filter((a) => !parentOf(a))
    .sort((a, b) => rank(a) - rank(b) || a.code.localeCompare(b.code, 'zh', { numeric: true }))
})
const hasHierarchy = computed(() => scope.value.some((a) => !!parentOf(a)))
const legacy = computed(() => scope.value.length > 0 && !hasHierarchy.value)

const depthMap = computed(() => {
  const map = new Map<Asset, number>()
  const visiting = new Set<Asset>()
  const resolve = (a: Asset): number => {
    const cached = map.get(a)
    if (cached !== undefined) return cached
    if (visiting.has(a)) return 0
    visiting.add(a)
    const p = parentOf(a)
    const depth = p ? resolve(p) + 1 : 0
    visiting.delete(a)
    map.set(a, depth)
    return depth
  }
  for (const a of scope.value) resolve(a)
  return map
})
const effectiveLevel = (a: Asset) => parseMarketLevel(a.attributes.marketLevel) ?? depthMap.value.get(a) ?? 0
const marketLevelOptions = computed(() => [...new Set(scope.value.map((a) => effectiveLevel(a)))].sort((a, b) => a - b))
const marketClassFilterOptions = computed(() => [
  { value: '', label: '全部市场分类' },
  ...tabs.value.map((name) => ({ value: name, label: name })),
])
const marketLevelFilterOptions = computed(() => [
  { value: '', label: '全部层级' },
  ...marketLevelOptions.value.map((level) => ({ value: String(level), label: `L${level} · ${marketLevelName(level)}` })),
])
const cpcRootOptions = computed(() => [
  ...(!activeCategory.value ? [{ value: '', label: '全部分类' }] : []),
  ...roots.value.map((root) => ({ value: String(root.id), label: root.name })),
])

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
const marketMainStateKey = computed(() => (selected.value ? `detail:${selected.value.id}` : 'list'))
const selectedChain = computed(() => chainOf(selected.value))

const tableColumns = computed(() => {
  const fields = assetFields('BUSINESS', 'MARKET')
  return ['purpose', 'definition', 'scope', 'parentName', 'parentCode']
    .map((key) => fields.find((f) => f.key === key))
    .filter((f): f is Field => !!f)
})
const sortColumns = computed(() => [{ key: 'code', label: '编码' }, { key: 'name', label: '名称' }, ...tableColumns.value])
const fields = computed<Field[]>(() =>
  assetFields('BUSINESS', 'MARKET', form.value).map((f) => ({
    ...f,
    readonly: ['parentCode', 'parentName', 'productTier', 'level', 'marketClass', 'processKind'].includes(f.key),
  })),
)

/* ---------- 树形目录 ---------- */
// 顶部的市场分类切换已经承担三分类入口；目录直接展开各分类内部节点，不再重复展示根节点。
function isMarketDirectoryRoot(a: Asset): boolean {
  return markets.includes(a.name) && !parentOf(a)
}
const hiddenRootIds = computed(() => new Set(
  scope.value.filter(isMarketDirectoryRoot).map((a) => String(a.id)),
))
const dirTotal = computed(() => scope.value.length - hiddenRootIds.value.size)

const dirRows = computed<DirRow[]>(() => {
  if (legacy.value) return []
  const rows: DirRow[] = []
  const seen = new Set<Asset>()
  const visit = (a: Asset, depth: number) => {
    if (seen.has(a)) return
    seen.add(a)
    const at = rows.length
    rows.push({ a, depth, count: 0, end: 0 })
    let count = 0
    for (const kid of childrenOf(a)) {
      if (seen.has(kid)) continue
      count++
      visit(kid, depth + 1)
    }
    rows[at].count = count
    rows[at].end = rows.length
  }
  const promoted: Asset[] = []
  for (const root of roots.value) {
    if (hiddenRootIds.value.has(String(root.id))) {
      seen.add(root)
      for (const child of childrenOf(root)) {
        if (!seen.has(child)) promoted.push(child)
      }
    } else {
      promoted.push(root)
    }
  }
  for (const r of promoted) visit(r, 0)
  for (const a of scope.value) {
    if (hiddenRootIds.value.has(String(a.id))) seen.add(a)
    else visit(a, 0)
  }
  return rows
})

const dirGroups = computed<DirGroup[]>(() => {
  if (!legacy.value) return []
  const map = new Map<number, Asset[]>()
  for (const a of scope.value.filter((item) => !hiddenRootIds.value.has(String(item.id)))) {
    const lv = effectiveLevel(a)
    if (!map.has(lv)) map.set(lv, [])
    map.get(lv)!.push(a)
  }
  return [...map.entries()]
    .sort((a, b) => a[0] - b[0])
    .map(([lv, items]) => ({
      key: `lv${lv}`,
      label: `L${lv} · ${marketLevelName(lv)}`,
      items: items.sort((x, y) => x.code.localeCompare(y.code, 'zh', { numeric: true })),
    }))
})

const dirMeta = (a: Asset): DirMeta => {
  const level = effectiveLevel(a)
  return { level: `L${level}`, tag: marketLevelName(level), code: a.code }
}
const dirCanAdd = (a: Asset) => props.editor && !props.historical && classOf(a) !== '未分类'
const dirCanDrag = () => props.editor && !props.historical
/* ---------- 选中 / 分类切换 ---------- */
function isSelected(a: Asset) {
  return !!selected.value && sameId(selected.value.id, a.id)
}

function selectNode(a: Asset, opts: { reveal?: boolean; openAside?: boolean; center?: boolean } = {}) {
  selected.value = a
  if (String(route.query.asset || '') !== String(a.id)) {
    void router.replace({ query: { ...route.query, asset: String(a.id) } })
  }
  if (view.value === 'tree') {
    page.value = 1
    return
  }
  if (opts.openAside && !cpcAsideOpen.value) {
    cpcAsideOpen.value = true
    settleAside()
  }
  void nextTick(() => {
    if (!selected.value || !sameId(selected.value.id, a.id)) return
    if (cpcAuto.value) applyFit()
    ensureCpcVisible(!!opts.center)
    if (cpcAsideOpen.value) scrollAsideTop()
  })
}
function defaultSelection(): Asset | undefined {
  return roots.value.find((r) => effectiveLevel(r) === 0) || roots.value[0] || scope.value[0]
}
function selectRoot() {
  const target = defaultSelection()
  if (target) selectNode(target)
}
function clearSelection() {
  selected.value = undefined
  filter.value = ''
  searchConditions.value = []
  marketClassFilter.value = ''
  marketLevelFilter.value = ''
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

/* ---------- 表格 ---------- */
function subtree(a: Asset) {
  const set = new Set<Asset>([a])
  for (const item of set) for (const child of childrenOf(item)) if (!set.has(child)) set.add(child)
  return set
}
const listScoped = computed(() => !!selected.value)
const listScopeLabel = computed(() => {
  const current = selected.value
  if (!current) return ''
  return childrenOf(current).length
    ? `已限定「${current.name}」及其下级`
    : `仅显示末级分类「${current.name}」`
})
const list = computed(() => {
  const set = listScoped.value && selected.value ? subtree(selected.value) : null
  const val = (a: Asset) => String(a[sort.value] ?? a.attributes[sort.value] ?? '')
  return scope.value
    .filter((a) => (!set || set.has(a)) && matchesModelSearch(marketSearchValues(a), filter.value, searchConditions.value)
      && (!marketClassFilter.value || classOf(a) === marketClassFilter.value)
      && (!marketLevelFilter.value || String(effectiveLevel(a)) === marketLevelFilter.value))
    .sort((a, b) => val(a).localeCompare(val(b), 'zh', { numeric: true }) * (reverse.value ? -1 : 1))
})
const pageRows = computed(() => list.value.slice((page.value - 1) * size.value, page.value * size.value))
function marketSearchValues(a: Asset) {
  const values: Record<string, unknown> = { ...a.attributes, code: a.code, name: a.name }
  values.levelLabel = `L${effectiveLevel(a)} ${marketLevelName(effectiveLevel(a))}`
  return values
}
function marketListRow(a: Asset): PdsListRow {
  return {
    id: String(a.id), code: a.code, name: a.name, level: `L${effectiveLevel(a)}`,
    purpose: text(a.attributes.purpose), definition: text(a.attributes.definition),
    scope: text(a.attributes.scope),
  }
}
const marketListRows = computed<PdsListRow[]>(() => pageRows.value.map(marketListRow))
const marketMeasureRows = computed<PdsListRow[]>(() => list.value.map(marketListRow))
function selectMarketRow(row: PdsListRow) {
  previewRow.value = row
}
function goMarketPreview() {
  const row = previewRow.value
  if (!row) return
  previewRow.value = null
  const asset = all.value.find((a) => String(a.id) === row.id)
  if (asset) selectNode(asset)
}
const exportRows = computed(() =>
  checked.value.length ? scope.value.filter((a) => checked.value.includes(a.code)) : list.value,
)
watch([filter, sort, selected, marketClassFilter, marketLevelFilter, searchConditions], () => {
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
  if (edit && props.editor) openInline(a)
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
const inlineAsset = shallowRef<Asset>()
const form = ref<Data>({})
const name = ref('')
const code = ref('')
const busy = ref(false)
const failure = ref('')
const dialog = ref(false)
const retire = ref(false)
const templates = ref(false)
const partial = ref('')
const batchScope = ref('')
const batchOpen = ref(false)
const batchResults = ref<{ code: string; id?: string; error?: string }[]>([])
const manualOpen = ref(false)
const manualAsset = shallowRef<Asset>()
const manualParentCode = ref('')
const manualParentOverride = ref(false)
const manualMarketClass = ref('')
const standbyOpen = ref(false)
const addOpen = ref(false)
const importOpen = ref(false)

type RelatedLink = { id: string | number; name: string; type: string }
const extraRelated = shallowRef<RelatedLink[]>([])
let relatedTicket = 0
const related = computed<RelatedLink[]>(() => {
  if (!editing.value) return []
  const local: RelatedLink[] = [...(index.value.links.get(editing.value) || [])]
  const seen = new Set(local.map((x) => String(x.id)))
  return [...local, ...extraRelated.value.filter((x) => !seen.has(String(x.id)))]
})

function hierarchy(p?: Asset, marketClass = p ? classOf(p) : selected.value ? classOf(selected.value) : markets[0]): Data {
  return {
    parentCode: p?.code || '',
    parentName: p?.name || '',
    marketClass,
    marketLevel: String(p ? Math.min(9, effectiveLevel(p) + 1) : 0),
  }
}
function loadRelated(a: Asset) {
  const ticket = ++relatedTicket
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
      if (ticket !== relatedTicket || !editing.value || !sameId(editing.value.id, a.id)) return
      const seen = new Set<string>()
      const localLinks = index.value.links.get(a)
      if (localLinks) for (const x of localLinks) seen.add(String(x.id))
      const out: RelatedLink[] = []
      for (const row of rows) {
        const other = sameId(row.sourceId, a.id)
          ? { id: String(row.targetId), name: row.targetName, type: row.targetType }
          : { id: String(row.sourceId), name: row.sourceName, type: row.sourceType }
        if (seen.has(other.id)) continue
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
  failure.value = ''
  partial.value = ''
  retire.value = false
  inlineAsset.value = undefined
  dialog.value = true
  editing.value = a
  relatedTicket++
  extraRelated.value = []
  if (a) loadRelated(a)
  if (a) {
    name.value = a.name
    code.value = a.code
    form.value = JSON.parse(JSON.stringify(a.attributes))
  } else {
    name.value = ''
    code.value = ''
    form.value = hierarchy()
  }
}
function create(p?: Asset) {
  if (!props.editor) return
  manualAsset.value = undefined
  manualParentCode.value = p?.code || ''
  manualParentOverride.value = false
  manualMarketClass.value = p ? classOf(p) : selected.value ? classOf(selected.value) : props.marketCategory || markets[0]
  manualOpen.value = true
}

const createOptions: ModelAddOption[] = [
      { key: 'blank', title: '新增市场', description: '新建市场分类并维护上级分类、目的、定义与范围', icon: Plus },
  { key: 'template', title: '从模板新建', description: '选择已发布模板快速创建', icon: ListTree },
]

async function chooseCreate(key: string) {
  addOpen.value = false
  await nextTick()
  if (key === 'template') templates.value = true
  else create()
}
function editManual(a: Asset) {
  if (!props.editor || !a || !props.types.includes(a.type)) return
  manualAsset.value = a
  manualParentCode.value = ''
  manualParentOverride.value = false
  manualMarketClass.value = classOf(a)
  manualOpen.value = true
}
function openInline(a: Asset) {
  inlineAsset.value = a
  name.value = a.name
  code.value = a.code
  form.value = JSON.parse(JSON.stringify(a.attributes))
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
  return !['parentName', 'parentCode', 'productTier', 'level'].includes(key)
}
function onRowClick(a: Asset) {
  if (inlineAsset.value) return
  openDrawer(a)
}

function move(item: Asset | undefined, p?: Asset) {
  if (!props.editor || !item || !props.types.includes(item.type)) return
  if (p && subtree(item).has(p)) {
    failure.value = '不能移入自身或下级分类。'
    return
  }
  if (p && classOf(p) !== classOf(item)) {
    failure.value = '不能将分类节点移动到其他分类类型下。'
    return
  }
  if (childrenOf(item).length && parseMarketLevel(item.attributes.marketLevel) !== null && effectiveLevel(item) !== (p ? effectiveLevel(p) + 1 : 0)) {
    failure.value = '该分类带有下级节点，移动会改变下级层次，请先调整下级节点后再移动。'
    return
  }
  manualAsset.value = item
  manualParentCode.value = p?.code || ''
  manualParentOverride.value = true
  manualMarketClass.value = classOf(item)
  manualOpen.value = true
}

function outgoing(row: Draft, base: Asset | undefined, values: Data) {
  let links: Data[] = (row.relations || []).map((r) => ({ ...r }))
  const before = base?.attributes || {}
  const attach = (a: Asset, key: string, relation = 'RELATES_TO') => {
    if (!links.some((l) => l.relationKey === key && String(l.targetId) === String(a.id)))
      links.push({ targetId: a.id, type: relation, relationKey: key })
  }
  if (values.parentCode !== before.parentCode) {
    const old = base && index.value.parent.get(base)
    const next = index.value.codes.get(String(values.parentCode))
    links = links.filter(
      (r) =>
        !(
          old &&
          String(r.targetId) === String(old.id) &&
          ['PART_OF', 'BELONGS_TO_OBJECT'].includes(String(r.type)) &&
          ['parent', 'part_of', 'belongs_to_object', 'in_domain'].includes(String(r.relationKey))
        ),
    )
    if (next) attach(next, 'parent', 'PART_OF')
  }
  return links
}

async function save() {
  if (!props.editor || busy.value || !name.value.trim() || !code.value.trim()) return
  busy.value = true
  failure.value = ''
  partial.value = ''
  const base = editing.value || inlineAsset.value
  const values: Data = JSON.parse(JSON.stringify(form.value))
  const title = name.value.trim()
  try {
    const row = base
      ? await api<Draft>('/modeling/drafts', { method: 'POST', body: { assetId: base.id } })
      : await draft(kind.value, code.value.trim(), title, values)
    partial.value = String(row.id)
    if (base && String(row.baseVersion) !== String(base.version)) throw new Error('生效版本已变化，请刷新后核对。')
    const relations = outgoing(row, base, values)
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

async function batchEdit() {
  if (!props.editor || busy.value || !batchScope.value.trim()) return
  busy.value = true
  const selection = exportRows.value.slice()
  const value = batchScope.value.trim()
  try {
    for (const a of selection) {
      try {
        const created = await draft(a.type, a.code, a.name, { ...a.attributes, scope: value }, a)
        batchResults.value.push({ code: a.code, id: String(created.id) })
      } catch (e) {
        batchResults.value.push({ code: a.code, error: errorText(e) })
        break
      }
    }
  } finally {
    busy.value = false
  }
}

/* ---------- CPC 树形图 ---------- */
const LAYOUT_STORE_KEY = 'eam.market.cpc.layout'
function sanitizeSpacing(src?: CpcLayoutSpacing): CpcLayoutSpacing | undefined {
  if (!src) return undefined
  const out: CpcLayoutSpacing = {}
  for (const f of ['row', 'col'] as const) {
    const v = src[f]
    if (typeof v === 'number' && Number.isFinite(v)) {
      const n = Math.min(200, Math.max(50, Math.round(v)))
      if (n !== 100) out[f] = n
    }
  }
  return out.row != null || out.col != null ? out : undefined
}
function readLayoutStore(): Record<string, CpcLayoutOverrides> {
  try {
    const raw = localStorage.getItem(LAYOUT_STORE_KEY)
    if (!raw) return {}
    const parsed: unknown = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {}
    const out: Record<string, CpcLayoutOverrides> = {}
    for (const [cat, value] of Object.entries(parsed as Record<string, unknown>)) {
      if (!value || typeof value !== 'object' || Array.isArray(value)) continue
      const src = value as { order?: unknown; nodes?: unknown; spacing?: unknown; mode?: unknown }
      const next: CpcLayoutOverrides = {}
      if (src.mode === 'free' || src.mode === 'structured') next.mode = src.mode
      if (src.order && typeof src.order === 'object' && !Array.isArray(src.order)) {
        const order: Record<string, string[]> = {}
        for (const [k, v] of Object.entries(src.order as Record<string, unknown>)) {
          if (Array.isArray(v) && v.every((x) => typeof x === 'string')) order[k] = v as string[]
        }
        if (Object.keys(order).length) next.order = order
      }
      if (src.nodes && typeof src.nodes === 'object' && !Array.isArray(src.nodes)) {
        const nodes: Record<string, CpcNodeLayoutOverride> = {}
        for (const [k, v] of Object.entries(src.nodes as Record<string, unknown>)) {
          if (!v || typeof v !== 'object' || Array.isArray(v)) continue
          const o = v as Record<string, unknown>
          const item: CpcNodeLayoutOverride = {}
          for (const f of ['dx', 'dy', 'w', 'h'] as const) {
            const n = o[f]
            if (typeof n === 'number' && Number.isFinite(n) && Math.round(n) !== 0) item[f] = Math.round(n)
          }
          if (typeof o.fill === 'string' && /^#[0-9a-f]{3,8}$/i.test(o.fill)) item.fill = o.fill
          if (Object.keys(item).length) nodes[k] = item
        }
        if (Object.keys(nodes).length) next.nodes = nodes
      }
      if (src.spacing && typeof src.spacing === 'object' && !Array.isArray(src.spacing)) {
        const sp = sanitizeSpacing(src.spacing as CpcLayoutSpacing)
        if (sp) next.spacing = sp
      }
      if (next.order || next.nodes || next.spacing || next.mode) out[cat] = next
    }
    return out
  } catch {
    return {}
  }
}
const layoutStore = ref<Record<string, CpcLayoutOverrides>>(readLayoutStore())
const cpcOverrides = computed<CpcLayoutOverrides>(() => layoutStore.value[MARKET_CPC_KEY] || {})
function hasOverrideContent(o: CpcLayoutOverrides) {
  return (
    !!(o.order && Object.keys(o.order).length) ||
    !!(o.nodes && Object.keys(o.nodes).length) ||
    !!(o.spacing && (o.spacing.row != null || o.spacing.col != null))
  )
}
function hasFreeTransform(o: CpcLayoutOverrides) {
  return Object.values(o.nodes || {}).some((n) => n.dx != null || n.dy != null || n.w != null || n.h != null)
}
const hasCpcOverrides = computed(() => hasOverrideContent(cpcOverrides.value))
const hasFreeTransformOverrides = computed(() => hasFreeTransform(cpcOverrides.value))
const editMode = computed<CpcEditMode>(() => cpcOverrides.value.mode || (hasFreeTransformOverrides.value ? 'free' : 'structured'))
watch(
  layoutStore,
  (value) => {
    try {
      localStorage.setItem(LAYOUT_STORE_KEY, JSON.stringify(value))
    } catch {
      /* 本地存储不可用时忽略持久化 */
    }
  },
  { deep: true },
)

const cpcRoot = computed(() => {
  let current = selected.value
  const seen = new Set<Asset>()
  while (current && !seen.has(current)) {
    seen.add(current)
    const parent = parentOf(current)
    if (!parent) return current
    current = parent
  }
  return activeCategory.value ? roots.value[0] : undefined
})
const cpcScope = computed(() => (cpcRoot.value ? [...subtree(cpcRoot.value)] : scope.value))
const cpcRootKey = computed(() => (cpcRoot.value ? String(cpcRoot.value.id) : ''))
function selectCpcRoot(value: string | number | boolean) {
  const targetValue = String(value ?? '')
  if (!targetValue) {
    selected.value = undefined
    cpcError.value = ''
    void nextTick(() => {
      if (cpcFull.value) fsFit()
      else if (view.value === 'cpc' && cpcAuto.value) applyFit()
      if (cpcAsideOpen.value) scrollAsideTop()
    })
    return
  }
  const root = roots.value.find((item) => String(item.id) === targetValue)
  if (!root || (cpcRoot.value && sameId(cpcRoot.value.id, root.id))) return
  selected.value = root
  cpcError.value = ''
  void nextTick(() => {
    if (cpcFull.value) fsFit()
    else if (view.value === 'cpc' && cpcAuto.value) applyFit()
    if (cpcAsideOpen.value) scrollAsideTop()
  })
}

const cpcInput = computed(() => ({
  category: cpcRoot.value ? classOf(cpcRoot.value) : MARKET_CPC_KEY,
  nodes: cpcScope.value.map((a) => ({
    key: String(a.id),
    name: a.name || a.code || String(a.id),
    code: a.code,
    level: effectiveLevel(a),
    definition: typeof a.attributes.definition === 'string' ? a.attributes.definition : '',
  })),
  parents: Object.fromEntries(cpcScope.value.map((a) => [String(a.id), parentOf(a) ? String(parentOf(a)!.id) : undefined])),
}))
const cpcModel = computed(() => buildCpc(cpcInput.value))
/** 结构化编辑下锁定对齐、统一尺寸与自由偏移，仅保留顺序、颜色与行/列间距 */
const cpcLayoutOverrides = computed<CpcLayoutOverrides>(() => {
  const cur = cpcOverrides.value
  if (editMode.value === 'free') return cur
  const nodes: Record<string, CpcNodeLayoutOverride> = {}
  for (const [k, v] of Object.entries(cur.nodes || {})) if (v.fill) nodes[k] = { fill: v.fill }
  return { order: cur.order, nodes, spacing: cur.spacing }
})
/** 结构化拖拽排序过程中的临时顺序预览（松手后写入 store） */
const reorderPreview = ref<{ parentKey: string; keys: string[] } | null>(null)
const cpcLayout = computed(() => {
  const base = cpcLayoutOverrides.value
  const pv = reorderPreview.value
  const overrides = pv ? { ...base, order: { ...(base.order || {}), [pv.parentKey]: pv.keys } } : base
  return layoutCpc(cpcModel.value, { overrides })
})
const cpcDrawable = computed(() => cpcModel.value.mode !== 'none')
const cpcNoneText = computed(() =>
  scope.value.length
    ? '当前暂无上下级归属关系，无法绘制 CPC 分层视图；请先在树形目录中维护上级分类，或使用含「上级」列的清单模板重新导入。'
    : '当前暂无节点数据。',
)

const cpcQuery = ref('')
const cpcMatch = computed(() => {
  const q = cpcQuery.value.trim().toLowerCase()
  if (!q) return null
  const matched = new Set<string>()
  for (const a of cpcScope.value) {
    if (a.name.toLowerCase().includes(q) || a.code.toLowerCase().includes(q)) matched.add(String(a.id))
  }
  return { q, matched }
})

const cpcBoxes = computed<CpcBoxView[]>(() => {
  const key = selectedKey.value
  const match = cpcMatch.value
  return cpcLayout.value.boxes.map((b) => {
    const sel = !!key && b.nodeKey === key
    const matched = !!match && match.matched.has(b.nodeKey)
    const state = { selected: sel, matched }
    const paint = boxPaint(b, state)
    const big = b.kind === 'root' || b.kind === 'group'
    let ring: CpcBoxRing | null = null
    let white = false
    if (sel) {
      if (big) {
        white = true
        ring = { x: -4, y: -4, w: b.w + 8, h: b.h + 8, rx: paint.radius + 4, stroke: '#c00000', sw: 2 }
      } else {
        ring = { x: -3, y: -3, w: b.w + 6, h: b.h + 6, rx: paint.radius + 3, stroke: 'rgba(192,0,0,.22)', sw: 3 }
      }
    } else if (matched) {
      if (big) ring = { x: -4, y: -4, w: b.w + 8, h: b.h + 8, rx: paint.radius + 4, stroke: '#f5a623', sw: 3 }
      else ring = { x: -3, y: -3, w: b.w + 6, h: b.h + 6, rx: paint.radius + 3, stroke: 'rgba(245,166,35,.55)', sw: 3 }
    }
    const texts = boxTextItems(b, state).map((t) => ({
      x: Math.round((t.x - b.x) * 10) / 10,
      y: Math.round((t.y - b.y) * 10) / 10,
      text: t.text,
      size: t.size,
      weight: t.weight,
      fill: t.fill,
    }))
    return { box: b, paint, sel, matched, dim: !!match && !matched && !sel, white, ring, texts }
  })
})

function pickBox(box: CpcBox) {
  const target = scope.value.find((a) => String(a.id) === box.nodeKey)
  if (!target) return
  if (cpcEdit.value || cpcFull.value) selectNode(target)
  else selectNode(target, { openAside: true })
}

const ZOOM_MIN = 0.5
const ZOOM_MAX = 1.8
const cpcScroll = ref<HTMLElement | null>(null)
const cpcAsideBody = ref<HTMLElement | null>(null)
const cpcZoom = ref(1)
const cpcAuto = ref(true)
const cpcAsideOpen = ref(false)
const cpcEdit = ref(false)
const cpcFull = ref(false)
const cpcPanelOpen = computed(() => cpcEdit.value || cpcAsideOpen.value)
const cpcExporting = ref('')
const cpcError = ref('')
const panning = ref(false)
const zoomPercent = computed(() => Math.round(cpcZoom.value * 100))
const cpcSvgW = computed(() => Math.max(1, Math.round(cpcLayout.value.width * cpcZoom.value)))
const cpcSvgH = computed(() => Math.max(1, Math.round(cpcLayout.value.height * cpcZoom.value)))

function clampZoom(value: number) {
  return Math.min(ZOOM_MAX, Math.max(ZOOM_MIN, Math.round(value * 10000) / 10000))
}
type ZoomAnchor = { fx: number; fy: number; x: number; y: number }
const ZOOM_EASE_TAU = 48
let cpcZoomTarget = 1
let cpcZoomRaf = 0
let cpcZoomLast = 0
let cpcZoomAnchor: ZoomAnchor | null = null
function stopCpcZoomAnim() {
  if (cpcZoomRaf) cancelAnimationFrame(cpcZoomRaf)
  cpcZoomRaf = 0
  cpcZoomAnchor = null
}
function cpcAnchorAt(clientX: number, clientY: number): ZoomAnchor | null {
  const sizer = cpcScroll.value?.querySelector<HTMLElement>('.cpc-sizer')
  if (!sizer) return null
  const r = sizer.getBoundingClientRect()
  if (r.width <= 0 || r.height <= 0) return null
  return { fx: (clientX - r.left) / r.width, fy: (clientY - r.top) / r.height, x: clientX, y: clientY }
}
function cpcCenterAnchor(): ZoomAnchor | null {
  const el = cpcScroll.value
  if (!el) return null
  const r = el.getBoundingClientRect()
  const top = Math.max(r.top, 0)
  const bottom = Math.min(r.bottom, window.innerHeight)
  return cpcAnchorAt(r.left + r.width / 2, top < bottom ? (top + bottom) / 2 : r.top + r.height / 2)
}
function applyCpcZoomAnchor(anchor: ZoomAnchor) {
  if (view.value !== 'cpc' || cpcFull.value) return
  const el = cpcScroll.value
  const sizer = el?.querySelector<HTMLElement>('.cpc-sizer')
  if (!el || !sizer) return
  const r = sizer.getBoundingClientRect()
  el.scrollLeft += r.left + anchor.fx * r.width - anchor.x
  const dy = r.top + anchor.fy * r.height - anchor.y
  if (Math.abs(dy) > 0.5) window.scrollBy(0, dy)
}
function stepCpcZoom(now: number) {
  cpcZoomRaf = 0
  const dt = Math.min(48, Math.max(0, now - cpcZoomLast))
  cpcZoomLast = now
  const diff = cpcZoomTarget - cpcZoom.value
  const anchor = cpcZoomAnchor
  if (Math.abs(diff) <= 0.0005) {
    cpcZoom.value = cpcZoomTarget
    if (anchor) void nextTick(() => applyCpcZoomAnchor(anchor))
    cpcZoomAnchor = null
    return
  }
  cpcZoom.value = clampZoom(cpcZoom.value + diff * (1 - Math.exp(-dt / ZOOM_EASE_TAU)))
  if (anchor) void nextTick(() => applyCpcZoomAnchor(anchor))
  cpcZoomRaf = requestAnimationFrame(stepCpcZoom)
}
function prefersReducedMotion() {
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches
}
function setCpcZoom(target: number, anchor: ZoomAnchor | null, animate: boolean) {
  cpcZoomTarget = clampZoom(target)
  if (anchor) cpcZoomAnchor = anchor
  if (!animate || prefersReducedMotion()) {
    stopCpcZoomAnim()
    cpcZoom.value = cpcZoomTarget
    if (anchor) void nextTick(() => applyCpcZoomAnchor(anchor))
    return
  }
  if (!cpcZoomRaf) {
    cpcZoomLast = performance.now()
    cpcZoomRaf = requestAnimationFrame(stepCpcZoom)
  }
}
function wheelZoomFactor(event: WheelEvent) {
  const scale = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? 320 : 1
  const delta = Math.max(-180, Math.min(180, event.deltaY * scale))
  return Math.exp(-delta * 0.0015)
}
function onCpcWheel(event: WheelEvent) {
  if (!cpcDrawable.value || cpcFull.value) return
  event.preventDefault()
  if (!event.deltaY) return
  cpcAuto.value = false
  setCpcZoom(cpcZoomTarget * wheelZoomFactor(event), cpcAnchorAt(event.clientX, event.clientY), true)
}
function applyFit() {
  const el = cpcScroll.value
  const width = cpcLayout.value.width
  if (!el || !width) return
  const avail = el.clientWidth - 20
  if (avail <= 0) return
  setCpcZoom(Math.floor((avail / width) * 100) / 100, null, false)
}
function scrollAsideTop() {
  if (cpcAsideBody.value) cpcAsideBody.value.scrollTop = 0
}
function scrollToBox(key: string, center: boolean) {
  void nextTick(() => {
    const sc = cpcScroll.value
    if (!sc || view.value !== 'cpc') return
    const idx = cpcLayout.value.boxes.findIndex((b) => b.nodeKey === key)
    if (idx < 0) return
    const node = sc.querySelectorAll<SVGGElement>('.cpc-box')[idx]
    if (!node) return
    const pad = 28
    const r = node.getBoundingClientRect()
    const scRect = sc.getBoundingClientRect()
    const left = r.left - scRect.left + sc.scrollLeft
    const right = left + r.width
    if (center) {
      sc.scrollLeft = Math.max(0, (left + right) / 2 - sc.clientWidth / 2)
    } else if (left < sc.scrollLeft + pad) {
      sc.scrollLeft = Math.max(0, left - pad)
    } else if (right > sc.scrollLeft + sc.clientWidth - pad) {
      sc.scrollLeft = right - sc.clientWidth + pad
    }
    const topSafe = 84
    const bottomSafe = 24
    const viewH = window.innerHeight
    if (center) {
      window.scrollTo(0, Math.max(0, window.scrollY + (r.top + r.bottom) / 2 - viewH / 2))
    } else if (r.top < topSafe) {
      window.scrollBy(0, r.top - topSafe - pad)
    } else if (r.bottom > viewH - bottomSafe) {
      window.scrollBy(0, r.bottom - (viewH - bottomSafe) + pad)
    }
  })
}
function ensureCpcVisible(center: boolean) {
  const key = selectedKey.value
  if (key) scrollToBox(key, center)
}
function jumpToMatch() {
  const f = cpcMatch.value
  if (!f || !f.matched.size) return
  const first = [...f.matched][0]
  scrollToBox(first, true)
}
function fitCpc() {
  cpcAuto.value = true
  applyFit()
  void nextTick(() => ensureCpcVisible(false))
}
function zoomBy(delta: number) {
  cpcAuto.value = false
  setCpcZoom(cpcZoomTarget + delta, cpcCenterAnchor(), true)
}
function resetZoom() {
  cpcAuto.value = false
  setCpcZoom(1, cpcCenterAnchor(), true)
}
const ASIDE_ANIM_MS = 340
let asideSettle: ReturnType<typeof setTimeout> | undefined
function settleAside() {
  if (asideSettle) clearTimeout(asideSettle)
  asideSettle = setTimeout(() => {
    asideSettle = undefined
    if (!cpcPanelOpen.value || view.value !== 'cpc') return
    if (cpcAuto.value) applyFit()
    ensureCpcVisible(false)
  }, ASIDE_ANIM_MS + 40)
}
function toggleAside(force?: boolean) {
  if (cpcEdit.value) {
    cpcEdit.value = false
    endBoxDrag()
    cpcAsideOpen.value = true
    scrollAsideTop()
    settleAside()
    return
  }
  const next = typeof force === 'boolean' ? force : !cpcAsideOpen.value
  if (next === cpcAsideOpen.value) return
  cpcAsideOpen.value = next
  if (next) {
    scrollAsideTop()
    settleAside()
  } else if (asideSettle) {
    clearTimeout(asideSettle)
    asideSettle = undefined
  }
}
function toggleEdit() {
  if (cpcEdit.value) {
    cpcEdit.value = false
    endBoxDrag()
    return
  }
  cpcEdit.value = true
  cpcAsideOpen.value = false
  if (asideSettle) {
    clearTimeout(asideSettle)
    asideSettle = undefined
  }
  settleAside()
}
function closePanel() {
  if (cpcEdit.value) {
    cpcEdit.value = false
    endBoxDrag()
  } else {
    toggleAside(false)
  }
}

/* ---------- CPC 布局编辑（仅展示层，不改动模型数据） ---------- */
const CPC_PALETTE = ['#a8071a', '#d4380d', '#d48806', '#237804', '#007a7a', '#096dd9', '#531dab', '#c41d7f', '#5b6573', '#f2f4f7']

const cpcIndex = computed(() => {
  const byKey = new Map<string, CpcNode>()
  const parent = new Map<string, string | undefined>()
  const rootsList: CpcNode[] = []
  const visit = (n: CpcNode, p?: string) => {
    if (byKey.has(n.key)) return
    byKey.set(n.key, n)
    parent.set(n.key, p)
    for (const c of n.children) visit(c, n.key)
  }
  for (const g of cpcModel.value.groups) {
    if (!g.root) continue
    rootsList.push(g.root)
    visit(g.root)
  }
  return { byKey, parent, roots: rootsList }
})

function updateCpcOverrides(mutate: (cur: CpcLayoutOverrides) => CpcLayoutOverrides) {
  const cat = MARKET_CPC_KEY
  const store = { ...layoutStore.value }
  const next = mutate(store[cat] || {})
  const clean: CpcLayoutOverrides = {}
  if (next.mode) clean.mode = next.mode
  if (next.order && Object.keys(next.order).length) clean.order = next.order
  if (next.nodes && Object.keys(next.nodes).length) clean.nodes = next.nodes
  const spacing = sanitizeSpacing(next.spacing)
  if (spacing) clean.spacing = spacing
  if (hasOverrideContent(clean) || clean.mode) store[cat] = clean
  else delete store[cat]
  layoutStore.value = store
}
function setEditMode(mode: CpcEditMode) {
  if (editMode.value === mode) return
  endBoxDrag()
  updateCpcOverrides((cur) => ({ ...cur, mode }))
}
function saveCpcOrder(parentKey: string, keys: string[], baseKeys: string[]) {
  updateCpcOverrides((cur) => {
    const order = { ...(cur.order || {}) }
    if (keys.length === baseKeys.length && keys.every((k, i) => k === baseKeys[i])) delete order[parentKey]
    else order[parentKey] = keys
    return { ...cur, order }
  })
}
function nodeOverride(key: string): CpcNodeLayoutOverride {
  return cpcOverrides.value.nodes?.[key] || {}
}
function sanitizeNodeOverride(src: CpcNodeLayoutOverride): CpcNodeLayoutOverride {
  const out: CpcNodeLayoutOverride = {}
  for (const f of ['dx', 'dy', 'w', 'h'] as const) {
    const v = src[f]
    if (typeof v === 'number' && Number.isFinite(v) && Math.round(v) !== 0) out[f] = Math.round(v)
  }
  if (typeof src.fill === 'string' && src.fill) out.fill = src.fill
  return out
}
function patchNodeOverride(key: string, patch: Partial<CpcNodeLayoutOverride>, remove: (keyof CpcNodeLayoutOverride)[] = []) {
  updateCpcOverrides((cur) => {
    const nodes = { ...(cur.nodes || {}) }
    const merged: CpcNodeLayoutOverride = { ...(nodes[key] || {}), ...patch }
    for (const r of remove) delete merged[r]
    const clean = sanitizeNodeOverride(merged)
    if (Object.keys(clean).length) nodes[key] = clean
    else delete nodes[key]
    return { ...cur, nodes }
  })
}
function cpcSiblingInfo(key: string) {
  const idx = cpcIndex.value
  const node = idx.byKey.get(key)
  if (!node) return null
  const parent = idx.parent.get(key)
  const base = parent ? idx.byKey.get(parent)?.children || [] : idx.roots
  const parentKey = parent ?? CPC_ROOTS_KEY
  const list = orderChildren(base, (n) => n.key, parentKey, cpcOverrides.value.order)
  return { parentKey, base, list, index: list.findIndex((n) => n.key === key) }
}
function moveCpcNode(key: string, dir: -1 | 1) {
  const info = cpcSiblingInfo(key)
  if (!info || info.index < 0) return
  const j = info.index + dir
  if (j < 0 || j >= info.list.length) return
  const keys = info.list.map((n) => n.key)
  const moved = keys[info.index]
  keys[info.index] = keys[j]
  keys[j] = moved
  saveCpcOrder(info.parentKey, keys, info.base.map((n) => n.key))
}
function resetCpcLayout() {
  updateCpcOverrides((cur) => ({ mode: cur.mode }))
}
const spacingRow = computed(() => cpcOverrides.value.spacing?.row ?? 100)
const spacingCol = computed(() => cpcOverrides.value.spacing?.col ?? 100)
const hasSpacing = computed(() => !!(cpcOverrides.value.spacing && (cpcOverrides.value.spacing.row != null || cpcOverrides.value.spacing.col != null)))
function patchSpacing(key: 'row' | 'col', value: number) {
  updateCpcOverrides((cur) => {
    const next: CpcLayoutSpacing = { ...(cur.spacing || {}) }
    if (value === 100) delete next[key]
    else next[key] = value
    return { ...cur, spacing: next }
  })
  if (cpcAuto.value) void nextTick(() => applyFit())
}
function onEditSpacing(key: 'row' | 'col', event: Event) {
  const v = Number((event.target as HTMLInputElement).value)
  if (!Number.isFinite(v)) return
  patchSpacing(key, Math.min(200, Math.max(50, Math.round(v))))
}
function resetSpacing() {
  updateCpcOverrides((cur) => ({ ...cur, spacing: undefined }))
  if (cpcAuto.value) void nextTick(() => applyFit())
}

const editKey = computed(() => (selected.value ? String(selected.value.id) : ''))
const editBox = computed(() => (editKey.value && cpcEdit.value ? cpcLayout.value.boxes.find((b) => b.nodeKey === editKey.value) : undefined))
const editOverride = computed<CpcNodeLayoutOverride>(() => (editKey.value ? nodeOverride(editKey.value) : {}))
const editSiblings = computed(() => (editKey.value && cpcEdit.value ? cpcSiblingInfo(editKey.value) : null))

function onEditSize(dim: 'w' | 'h', event: Event) {
  const key = editKey.value
  if (!key) return
  const v = Number((event.target as HTMLInputElement).value)
  if (!Number.isFinite(v) || v <= 0) return
  if (dim === 'w') patchNodeOverride(key, { w: Math.max(60, Math.min(720, Math.round(v))) })
  else patchNodeOverride(key, { h: Math.max(20, Math.min(480, Math.round(v))) })
}
function onEditColor(event: Event) {
  const key = editKey.value
  if (!key) return
  const value = (event.target as HTMLInputElement).value
  if (/^#[0-9a-f]{6}$/i.test(value)) patchNodeOverride(key, { fill: value })
}

/* ---------- 节点拖拽：自由编辑移动节点；结构化编辑拖拽调整同级顺序并自动落位 ---------- */
const cpcDragging = ref('')
const cpcSorting = ref(false)
let boxDrag: { key: string; pointerId: number; startX: number; startY: number; baseDx: number; baseDy: number; moved: boolean } | null = null
let sortDrag: {
  key: string
  parentKey: string
  baseKeys: string[]
  siblings: string[]
  others: string[]
  centers: [string, number][]
  axis: 'x' | 'y'
  pointerId: number
  startX: number
  startY: number
} | null = null
const cpcSortAxis = computed<Record<string, 'x' | 'y'>>(() => {
  if (!cpcEdit.value || editMode.value !== 'structured') return {}
  const out: Record<string, 'x' | 'y'> = {}
  for (const b of cpcLayout.value.boxes) {
    const info = cpcSiblingInfo(b.nodeKey)
    if (info && info.list.length > 1) out[b.nodeKey] = b.kind === 'group' || b.kind === 'root' ? 'x' : 'y'
  }
  return out
})
function onBoxPress(box: CpcBox, event: PointerEvent) {
  if (!cpcEdit.value || event.button !== 0) return
  const el = cpcScroll.value
  if (!el) return
  const target = scope.value.find((a) => String(a.id) === box.nodeKey)
  if (target) selectNode(target)
  event.preventDefault()
  event.stopPropagation()
  boxDrag = null
  sortDrag = null
  if (editMode.value === 'structured') {
    const info = cpcSiblingInfo(box.nodeKey)
    if (info && info.index >= 0 && info.list.length > 1) {
      const axis: 'x' | 'y' = box.kind === 'group' || box.kind === 'root' ? 'x' : 'y'
      const boxOf = new Map(cpcLayout.value.boxes.map((b) => [b.nodeKey, b]))
      const centers: [string, number][] = []
      for (const n of info.list) {
        if (n.key === box.nodeKey) continue
        const b = boxOf.get(n.key)
        if (b) centers.push([n.key, axis === 'x' ? b.x + b.w / 2 : b.y + b.h / 2])
      }
      const siblings = info.list.map((n) => n.key)
      sortDrag = {
        key: box.nodeKey,
        parentKey: info.parentKey,
        baseKeys: info.base.map((n) => n.key),
        siblings,
        others: siblings.filter((k) => k !== box.nodeKey),
        centers,
        axis,
        pointerId: event.pointerId,
        startX: event.clientX,
        startY: event.clientY,
      }
      cpcSorting.value = true
    }
  } else {
    const ov = nodeOverride(box.nodeKey)
    boxDrag = {
      key: box.nodeKey,
      pointerId: event.pointerId,
      startX: event.clientX,
      startY: event.clientY,
      baseDx: ov.dx ?? 0,
      baseDy: ov.dy ?? 0,
      moved: false,
    }
  }
  cpcDragging.value = boxDrag || sortDrag ? box.nodeKey : ''
  try {
    el.setPointerCapture(event.pointerId)
  } catch {
    /* 部分环境不支持指针捕获 */
  }
  el.addEventListener('pointermove', onBoxDragMove)
  el.addEventListener('pointerup', onBoxDragEnd)
  el.addEventListener('pointercancel', onBoxDragCancel)
}
function onBoxDragMove(event: PointerEvent) {
  if (boxDrag) {
    if (event.pointerId !== boxDrag.pointerId) return
    const px = event.clientX - boxDrag.startX
    const py = event.clientY - boxDrag.startY
    if (!boxDrag.moved && Math.hypot(px, py) < 3) return
    boxDrag.moved = true
    const z = cpcZoom.value || 1
    patchNodeOverride(boxDrag.key, { dx: boxDrag.baseDx + px / z, dy: boxDrag.baseDy + py / z })
    return
  }
  const drag = sortDrag
  if (!drag || event.pointerId !== drag.pointerId) return
  const svg = cpcScroll.value?.querySelector('.cpc-svg')
  if (!svg) return
  const r = svg.getBoundingClientRect()
  const z = cpcZoom.value || 1
  const pointer = drag.axis === 'x' ? (event.clientX - r.left) / z : (event.clientY - r.top) / z
  let slot = 0
  for (const [, c] of drag.centers) if (c < pointer) slot += 1
  const next = drag.others.slice()
  next.splice(slot, 0, drag.key)
  if (next.every((k, i) => k === drag.siblings[i])) {
    reorderPreview.value = null
    return
  }
  const cur = reorderPreview.value
  if (cur && cur.parentKey === drag.parentKey && cur.keys.length === next.length && cur.keys.every((k, i) => k === next[i])) return
  reorderPreview.value = { parentKey: drag.parentKey, keys: next }
}
function onBoxDragEnd(event: PointerEvent) {
  endBoxDrag(event.pointerId, true)
}
function onBoxDragCancel(event: PointerEvent) {
  endBoxDrag(event.pointerId, false)
}
function finishSortDrag(commit: boolean) {
  const d = sortDrag
  const preview = reorderPreview.value
  if (d && commit && preview && preview.parentKey === d.parentKey) saveCpcOrder(d.parentKey, preview.keys, d.baseKeys)
  reorderPreview.value = null
  sortDrag = null
  cpcSorting.value = false
}
function endBoxDrag(pointerId?: number, commit = false) {
  if (pointerId != null && boxDrag && boxDrag.pointerId !== pointerId && (!sortDrag || sortDrag.pointerId !== pointerId)) return
  const activeId = pointerId ?? boxDrag?.pointerId ?? sortDrag?.pointerId
  if (sortDrag) finishSortDrag(commit)
  const el = cpcScroll.value
  if (el) {
    el.removeEventListener('pointermove', onBoxDragMove)
    el.removeEventListener('pointerup', onBoxDragEnd)
    el.removeEventListener('pointercancel', onBoxDragCancel)
    if (activeId != null) {
      try {
        el.releasePointerCapture(activeId)
      } catch {
        /* 忽略已释放的指针 */
      }
    }
  }
  boxDrag = null
  cpcDragging.value = ''
}

/* ---------- CPC 全屏展示 ---------- */
const fsScroll = ref<HTMLElement | null>(null)
const fsZoom = ref(1)
const fsAuto = ref(true)
const fsPanning = ref(false)
const fsZoomPercent = computed(() => Math.round(fsZoom.value * 100))
const fsSvgW = computed(() => Math.max(1, Math.round(cpcLayout.value.width * fsZoom.value)))
const fsSvgH = computed(() => Math.max(1, Math.round(cpcLayout.value.height * fsZoom.value)))
let fullPrevOverflow = ''
function fsClamp(value: number) {
  return Math.min(2.6, Math.max(0.4, Math.round(value * 10000) / 10000))
}
let fsZoomTarget = 1
let fsZoomRaf = 0
let fsZoomLast = 0
let fsZoomAnchor: ZoomAnchor | null = null
function stopFsZoomAnim() {
  if (fsZoomRaf) cancelAnimationFrame(fsZoomRaf)
  fsZoomRaf = 0
  fsZoomAnchor = null
}
function fsAnchorAt(clientX: number, clientY: number): ZoomAnchor | null {
  const sizer = fsScroll.value?.querySelector<HTMLElement>('.full-sizer')
  if (!sizer) return null
  const r = sizer.getBoundingClientRect()
  if (r.width <= 0 || r.height <= 0) return null
  return { fx: (clientX - r.left) / r.width, fy: (clientY - r.top) / r.height, x: clientX, y: clientY }
}
function fsCenterAnchor(): ZoomAnchor | null {
  const el = fsScroll.value
  if (!el) return null
  const r = el.getBoundingClientRect()
  return fsAnchorAt(r.left + r.width / 2, r.top + r.height / 2)
}
function applyFsZoomAnchor(anchor: ZoomAnchor) {
  if (!cpcFull.value) return
  const el = fsScroll.value
  const sizer = el?.querySelector<HTMLElement>('.full-sizer')
  if (!el || !sizer) return
  const r = sizer.getBoundingClientRect()
  el.scrollLeft += r.left + anchor.fx * r.width - anchor.x
  el.scrollTop += r.top + anchor.fy * r.height - anchor.y
}
function stepFsZoom(now: number) {
  fsZoomRaf = 0
  const dt = Math.min(48, Math.max(0, now - fsZoomLast))
  fsZoomLast = now
  const diff = fsZoomTarget - fsZoom.value
  const anchor = fsZoomAnchor
  if (Math.abs(diff) <= 0.0005) {
    fsZoom.value = fsZoomTarget
    if (anchor) void nextTick(() => applyFsZoomAnchor(anchor))
    fsZoomAnchor = null
    return
  }
  fsZoom.value = fsClamp(fsZoom.value + diff * (1 - Math.exp(-dt / ZOOM_EASE_TAU)))
  if (anchor) void nextTick(() => applyFsZoomAnchor(anchor))
  fsZoomRaf = requestAnimationFrame(stepFsZoom)
}
function setFsZoom(target: number, anchor: ZoomAnchor | null, animate: boolean) {
  fsZoomTarget = fsClamp(target)
  if (anchor) fsZoomAnchor = anchor
  if (!animate || prefersReducedMotion()) {
    stopFsZoomAnim()
    fsZoom.value = fsZoomTarget
    if (anchor) void nextTick(() => applyFsZoomAnchor(anchor))
    return
  }
  if (!fsZoomRaf) {
    fsZoomLast = performance.now()
    fsZoomRaf = requestAnimationFrame(stepFsZoom)
  }
}
function onFsWheel(event: WheelEvent) {
  if (!cpcFull.value || !cpcDrawable.value) return
  event.preventDefault()
  if (!event.deltaY) return
  fsAuto.value = false
  setFsZoom(fsZoomTarget * wheelZoomFactor(event), fsAnchorAt(event.clientX, event.clientY), true)
}
function applyFsFit() {
  const el = fsScroll.value
  const width = cpcLayout.value.width
  const height = cpcLayout.value.height
  if (!el || !width || !height) return
  const availW = el.clientWidth - 36
  const availH = el.clientHeight - 36
  if (availW <= 0 || availH <= 0) return
  const fit = Math.floor(Math.min(availW / width, availH / height) * 100) / 100
  setFsZoom(fit, null, false)
}
function fsZoomBy(delta: number) {
  fsAuto.value = false
  setFsZoom(fsZoomTarget + delta, fsCenterAnchor(), true)
}
function fsResetZoom() {
  fsAuto.value = false
  setFsZoom(1, fsCenterAnchor(), true)
}
function fsFit() {
  fsAuto.value = true
  applyFsFit()
}
function onFullKey(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.preventDefault()
    closeFull()
  }
}
function openFull() {
  if (!cpcDrawable.value || cpcFull.value) return
  cpcFull.value = true
  fsAuto.value = true
  stopFsZoomAnim()
  fullPrevOverflow = document.body.style.overflow
  document.body.style.overflow = 'hidden'
  window.addEventListener('keydown', onFullKey)
  void nextTick(() => {
    applyFsFit()
    const el = fsScroll.value
    if (el) {
      el.scrollLeft = 0
      el.scrollTop = 0
    }
  })
}
function closeFull() {
  if (!cpcFull.value) return
  endFsPan()
  stopFsZoomAnim()
  cpcFull.value = false
  document.body.style.overflow = fullPrevOverflow
  window.removeEventListener('keydown', onFullKey)
}
let fsPan: { x: number; y: number; left: number; top: number; pointerId: number } | null = null
function onFsPanStart(event: PointerEvent) {
  if (event.button !== 0) return
  const el = fsScroll.value
  if (!el) return
  const target = event.target as Element | null
  if (target && typeof target.closest === 'function' && target.closest('.cpc-box')) return
  fsPan = { x: event.clientX, y: event.clientY, left: el.scrollLeft, top: el.scrollTop, pointerId: event.pointerId }
  try {
    el.setPointerCapture(event.pointerId)
  } catch {
    /* 部分环境不支持指针捕获 */
  }
  el.addEventListener('pointermove', onFsPanMove)
  el.addEventListener('pointerup', onFsPanEnd)
  el.addEventListener('pointercancel', onFsPanEnd)
}
function onFsPanMove(event: PointerEvent) {
  const el = fsScroll.value
  if (!el || !fsPan || event.pointerId !== fsPan.pointerId) return
  const dx = event.clientX - fsPan.x
  const dy = event.clientY - fsPan.y
  if (!fsPanning.value && Math.hypot(dx, dy) < 4) return
  fsPanning.value = true
  el.scrollLeft = fsPan.left - dx
  el.scrollTop = fsPan.top - dy
}
function onFsPanEnd(event: PointerEvent) {
  const clicked = event.type === 'pointerup' && !fsPanning.value
  endFsPan(event.pointerId)
  if (clicked) deselectOnCanvas()
}
function endFsPan(pointerId?: number) {
  const el = fsScroll.value
  if (el) {
    el.removeEventListener('pointermove', onFsPanMove)
    el.removeEventListener('pointerup', onFsPanEnd)
    el.removeEventListener('pointercancel', onFsPanEnd)
    if (pointerId != null) {
      try {
        el.releasePointerCapture(pointerId)
      } catch {
        /* 忽略已释放的指针 */
      }
    }
  }
  fsPan = null
  fsPanning.value = false
}

let scrollObserver: ResizeObserver | undefined
function disconnectObserver() {
  scrollObserver?.disconnect()
  scrollObserver = undefined
}
function bindScrollObserver() {
  disconnectObserver()
  const el = cpcScroll.value
  if (!el || typeof ResizeObserver === 'undefined') return
  scrollObserver = new ResizeObserver(() => {
    if (view.value === 'cpc' && cpcAuto.value) applyFit()
  })
  scrollObserver.observe(el)
}

async function activateCpc() {
  await nextTick()
  bindScrollObserver()
  cpcAuto.value = true
  applyFit()
  ensureCpcVisible(false)
  if (cpcAsideOpen.value) scrollAsideTop()
}
function setView(next: ViewKey) {
  if (view.value === next) return
  view.value = next
  cpcError.value = ''
  if (next === 'cpc') {
    void activateCpc()
  } else {
    disconnectObserver()
    stopCpcZoomAnim()
    stopFsZoomAnim()
    panning.value = false
    cpcEdit.value = false
    endBoxDrag()
  }
}
async function showInCpc() {
  if (view.value !== 'cpc') {
    view.value = 'cpc'
    cpcError.value = ''
    await activateCpc()
  }
  void nextTick(() => {
    if (selected.value) scrollToBox(String(selected.value.id), true)
  })
}
function exportBaseName() {
  return `市场分类-${cpcRoot.value?.name || 'CPC'}树形图`
}
function exportDoc() {
  return cpcSvg(cpcModel.value, {
    note: props.historical ? '历史基线（只读）' : undefined,
    exportTime: time(new Date().toISOString()),
    overrides: cpcLayoutOverrides.value,
  })
}
function exportSvg() {
  cpcError.value = ''
  try {
    const doc = exportDoc()
    download(new Blob([doc.svg], { type: 'image/svg+xml;charset=utf-8' }), `${exportBaseName()}.svg`)
  } catch (e) {
    cpcError.value = errorText(e)
  }
}
async function exportPng() {
  if (cpcExporting.value) return
  cpcError.value = ''
  cpcExporting.value = 'png'
  try {
    const doc = exportDoc()
    const blob = await svgToPng(doc.svg, doc.width, doc.height, 2)
    download(blob, `${exportBaseName()}.png`)
  } catch (e) {
    cpcError.value = errorText(e)
  } finally {
    cpcExporting.value = ''
  }
}

/* ---------- 画布平移 ---------- */
let panStart: { x: number; y: number; left: number; winTop: number } | null = null
function onPanStart(event: PointerEvent) {
  if (event.button !== 0) return
  const el = cpcScroll.value
  if (!el || !cpcDrawable.value) return
  const target = event.target as Element | null
  if (target && typeof target.closest === 'function' && target.closest('.cpc-box')) return
  panStart = { x: event.clientX, y: event.clientY, left: el.scrollLeft, winTop: window.scrollY }
  try {
    el.setPointerCapture(event.pointerId)
  } catch {
    /* 部分环境不支持指针捕获 */
  }
  el.addEventListener('pointermove', onPanMove)
  el.addEventListener('pointerup', onPanEnd)
  el.addEventListener('pointercancel', onPanEnd)
}
function onPanMove(event: PointerEvent) {
  const el = cpcScroll.value
  if (!el || !panStart) return
  const dx = event.clientX - panStart.x
  const dy = event.clientY - panStart.y
  if (!panning.value && Math.hypot(dx, dy) < 4) return
  panning.value = true
  el.scrollLeft = panStart.left - dx
  window.scrollTo(0, Math.max(0, panStart.winTop - dy))
}
function onPanEnd(event: PointerEvent) {
  const clicked = event.type === 'pointerup' && !panning.value
  const el = cpcScroll.value
  if (el) {
    el.removeEventListener('pointermove', onPanMove)
    el.removeEventListener('pointerup', onPanEnd)
    el.removeEventListener('pointercancel', onPanEnd)
    try {
      el.releasePointerCapture(event.pointerId)
    } catch {
      /* 忽略已释放的指针 */
    }
  }
  panStart = null
  panning.value = false
  if (clicked) deselectOnCanvas()
}
/** 点击画布空白处取消选中：编辑模式保留右侧面板，查看模式收起节点详情，全屏仅清除高亮 */
function deselectOnCanvas() {
  if (!selected.value) return
  if (!cpcEdit.value && !cpcFull.value && cpcAsideOpen.value) {
    cpcAsideOpen.value = false
    if (asideSettle) {
      clearTimeout(asideSettle)
      asideSettle = undefined
    }
  }
  selected.value = undefined
}

function onWindowResize() {
  if (view.value !== 'cpc') return
  void nextTick(() => {
    if (cpcAuto.value) applyFit()
    if (cpcFull.value && fsAuto.value) applyFsFit()
  })
}
watch(() => props.marketCategory, async () => {
  selected.value = undefined
  checked.value = []
  filter.value = ''
  searchConditions.value = []
  marketClassFilter.value = ''
  marketLevelFilter.value = ''
  cpcQuery.value = ''
  cpcError.value = ''
  page.value = 1
  if (typeof route.query.asset === 'string') {
    const next = { ...route.query }
    delete next.asset
    void router.replace({ query: next })
  }
  if (view.value === 'tree') {
    dirTree.value?.clearSearch()
    await nextTick()
    dirTree.value?.collapseAll()
  } else {
    await nextTick()
    if (cpcAuto.value) applyFit()
    if (cpcFull.value && fsAuto.value) applyFsFit()
  }
})
onMounted(() => {
  window.addEventListener('resize', onWindowResize)
  if (view.value === 'cpc') void activateCpc()
  void nextTick(() => dirTree.value?.collapseAll())
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', onWindowResize)
  disconnectObserver()
  stopCpcZoomAnim()
  stopFsZoomAnim()
  if (asideSettle) clearTimeout(asideSettle)
  if (flashTimer) clearTimeout(flashTimer)
  window.removeEventListener('keydown', onFullKey)
  if (cpcFull.value) document.body.style.overflow = fullPrevOverflow
})

/* ---------- 路由定位 ---------- */
watch(
  () => route.query.asset,
  (raw) => {
    if (!raw) { selected.value = undefined; return }
    const target = all.value.find((a) => String(a.id) === String(raw))
    if (!target) return
    selected.value = target
    page.value = 1
    if (view.value === 'cpc') {
      cpcQuery.value = ''
      void nextTick(() => {
        if (selected.value && sameId(selected.value.id, target.id)) scrollToBox(String(target.id), true)
      })
    } else {
      void nextTick(() => dirTree.value?.reveal(target))
    }
  },
  { immediate: true },
)

</script>

<template>
  <div class="market-model">
    <ModelBar class="market-toolbar" :metrics="marketMetrics" :readonly="historical">
      <template #controls>
      <div class="segmented" role="group" aria-label="展示方式">
        <button type="button" :aria-pressed="view === 'cpc'" @click="setView('cpc')">
          <Network :size="15" aria-hidden="true" />CPC 树形图
        </button>
        <button type="button" :aria-pressed="view === 'tree'" @click="setView('tree')">
          <ListTree :size="15" aria-hidden="true" />树形目录
        </button>
      </div>
      </template>
      <template #actions>
      <template v-if="view === 'tree'">
        <template v-if="editor && (!selected || classOf(selected) !== '未分类')">
          <button type="button" class="button primary" @click="addOpen = true"><Plus :size="14" aria-hidden="true" />新增</button>
          <button type="button" class="button" @click="standbyOpen = true">备用与待发布</button>
          <button type="button" class="button" @click="importOpen = true">导入清单</button>
        </template>
        <button
          v-if="editor && checked.length"
          type="button"
          class="button"
          @click="
            batchOpen = true;
            batchScope = '';
            batchResults = []
          "
        >
          批量调整范围 · {{ checked.length }}
        </button>
        <button type="button" class="button" :disabled="!exportRows.length" @click="saveJson(label(kind) + '清单', exportRows)">
          导出{{ checked.length ? '选中' : '筛选' }}清单 · {{ exportRows.length }}
        </button>
      </template>
      <template v-else>
        <button type="button" class="button" :disabled="!cpcDrawable" @click="exportSvg">
          <FileCode2 :size="15" aria-hidden="true" /><span>导出 SVG</span>
        </button>
        <button type="button" class="button" :disabled="!cpcDrawable || cpcExporting === 'png'" @click="exportPng">
          <ImageIcon :size="15" aria-hidden="true" /><span>{{ cpcExporting === 'png' ? '正在生成…' : '导出 PNG' }}</span>
        </button>
        <button
          v-if="cpcDrawable"
          type="button"
          class="button cpc-toggle"
          :class="{ 'is-on': cpcEdit }"
          :aria-pressed="cpcEdit"
          title="拖拽节点、调整顺序/尺寸/颜色，仅影响本机展示，不修改模型内容"
          @click="toggleEdit"
        >
          <SlidersHorizontal :size="15" aria-hidden="true" /><span>布局编辑</span>
        </button>
        <button
          v-if="cpcDrawable"
          type="button"
          class="button cpc-toggle"
          title="全屏沉浸式展示 CPC 树形图"
          @click="openFull"
        >
          <Expand :size="15" aria-hidden="true" /><span>全屏展示</span>
        </button>
      </template>
      </template>
    </ModelBar>

    <p v-if="failure && !dialog" class="inline-error" role="alert">{{ failure }}</p>
    <p v-if="view === 'cpc' && cpcError" class="inline-error" role="alert">{{ cpcError }}</p>
    <RouterLink v-if="partial && !busy" class="link" :to="{ path: '/modeling', query: { draft: partial } }">
      草稿已创建，更新未确认，请核对草稿
    </RouterLink>

    <!-- 树形目录 -->
    <Transition name="model-view-swap" mode="out-in">
    <div v-if="view === 'tree'" class="market-layout">
      <DirectoryTree
        ref="dirTree"
        class="tree-panel"
        title="分类目录"
        :rows="legacy ? [] : dirRows"
        :groups="legacy ? dirGroups : undefined"
        :total="dirTotal"
        :selected-id="selectedKey"
        :editor="editor"
        :historical="historical"
        :meta="dirMeta"
        :can-add="dirCanAdd"
        :can-drag="dirCanDrag"
        empty-text="当前分类暂无节点数据。"
        search-placeholder="查找名称或编码"
        @select="selectNode"
        @open-detail="openDrawer"
        @add-child="create"
        @inline-edit="inlineFromTree"
        @retire="retireFromTree"
        @locate="locateFromTree"
        @drop="onTreeDrop"
      >
        <template #notice>
          <div v-if="legacy" class="data-note">
            <Info :size="14" aria-hidden="true" />
            <span>当前分类节点缺少「上级」归属关系，已按层级平铺显示；使用含「上级」列的清单模板重新导入即可呈现上下级树。</span>
            <button type="button" class="link" @click="importOpen = true">前往导入</button>
          </div>
        </template>
      </DirectoryTree>

      <div class="market-main">
        <Transition name="model-view-swap" mode="out-in">
          <div :key="marketMainStateKey" class="market-main-state">
        <div v-if="selected" class="model-detail-back">
          <button type="button" @click="clearSelection"><ArrowLeft :size="14" aria-hidden="true" />返回列表</button>
        </div>
        <section v-if="selected" class="panel detail-panel">
          <MarketDetail
            v-if="selected"
            :key="selected.id"
            :node="selected"
            :chain="selectedChain"
            :parent="parentOf(selected)"
            :children="childrenOf(selected)"
            :category="classOf(selected)"
            @select="selectNode"
          >
            <template #actions>
              <button type="button" class="button" @click="openDrawer(selected)">完整属性与关联</button>
              <button v-if="editor && classOf(selected) !== '未分类'" type="button" class="button" @click="editManual(selected)">
                编辑{{ label(kind) }}
              </button>
              <button v-if="editor && classOf(selected) !== '未分类'" type="button" class="button" @click="create(selected)">
                新增下级
              </button>
              <button type="button" class="button" @click="showInCpc">在 CPC 树形图中查看</button>
              <RouterLink class="button" :to="{ path: '/governance', query: { tab: 'baselines', asset: selected.id } }">
                追溯基线
              </RouterLink>
            </template>
          </MarketDetail>
          <div v-else class="detail-empty">
            <b>{{ scope.length ? '未选择分类节点' : '当前分类暂无节点数据' }}</b>
            <button v-if="scope.length" type="button" class="link" @click="selectRoot">选中根节点</button>
          </div>
        </section>

        <section v-else class="panel list-panel market-list-panel" aria-label="分类清单">
          <div class="list-panel-head">
            <div class="list-head">
              <h4>分类清单</h4>
              <span class="list-head-sub">{{ list.length }} 项</span>
            </div>
          </div>
          <ModelSearchWindow v-model="filter" v-model:conditions="searchConditions" :fields="PDS_SEARCH_FIELDS" placeholder="搜索名称或编号" />
          <div class="filter list-filter market-list-filters">
            <ModelSelect v-if="!activeCategory" v-model="marketClassFilter" class="model-filter-select" :options="marketClassFilterOptions" aria-label="按市场分类筛选" />
            <ModelSelect v-model="marketLevelFilter" class="model-filter-select" :options="marketLevelFilterOptions" aria-label="按市场层级筛选" />
            <span class="list-count">{{ list.length }} 项</span>
          </div>
          <div class="simple-list-scroll">
            <ModelPdsList :rows="marketListRows" :measure-rows="marketMeasureRows" resize-key="market" empty-text="当前条件下没有分类节点。" @select="selectMarketRow" />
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

    <!-- CPC 树形图 -->
    <div v-else class="cpc-wrap">
      <section class="panel cpc-panel" aria-label="CPC 分层分类树形图">
        <div class="cpc-bar">
          <template v-if="cpcDrawable">
            <label class="search cpc-search">
              <Search :size="15" aria-hidden="true" />
              <input
                v-model="cpcQuery"
                type="search"
                placeholder="搜索名称或编码"
                aria-label="查找分类节点"
                @keydown.enter.prevent="jumpToMatch"
                @keydown.esc="cpcQuery = ''"
              />
            </label>
            <span v-if="cpcMatch" class="cpc-match" :class="{ 'is-empty': !cpcMatch.matched.size }">
              {{ cpcMatch.matched.size ? `高亮匹配 ${cpcMatch.matched.size} 项` : '未找到匹配节点' }}
            </span>
          </template>
          <span class="cpc-spacer"></span>
          <div v-if="cpcDrawable" class="cpc-zoom" role="group" aria-label="缩放控制" title="缩放画布（支持鼠标滚轮与触摸板双指捏合）">
            <button type="button" class="cz-btn" title="缩小" aria-label="缩小" @click="zoomBy(-0.1)">
              <Minus :size="14" aria-hidden="true" />
            </button>
            <button type="button" class="cz-val" title="重置为 100%" @click="resetZoom">{{ zoomPercent }}%</button>
            <button type="button" class="cz-btn" title="放大" aria-label="放大" @click="zoomBy(0.1)">
              <Plus :size="14" aria-hidden="true" />
            </button>
          </div>
          <button
            v-if="cpcDrawable"
            type="button"
            class="button cpc-toggle"
            :class="{ 'is-on': cpcAuto }"
            title="按面板宽度自动适配整张图"
            @click="fitCpc"
          >
            <Maximize2 :size="14" aria-hidden="true" /><span>适应宽度</span>
          </button>
          <button
            v-if="cpcDrawable"
            type="button"
            class="button cpc-toggle"
            :class="{ 'is-on': cpcEdit }"
            :aria-pressed="cpcEdit"
            title="进入布局编辑（结构化/自由），仅影响本机展示，不修改模型内容"
            @click="toggleEdit"
          >
            <SlidersHorizontal :size="14" aria-hidden="true" /><span>布局编辑</span>
          </button>
          <button
            v-if="cpcDrawable"
            type="button"
            class="button cpc-toggle"
            title="全屏沉浸式展示 CPC 树形图"
            @click="openFull"
          >
            <Expand :size="14" aria-hidden="true" /><span>全屏展示</span>
          </button>
          <button
            type="button"
            class="button cpc-toggle"
            :class="{ 'is-on': cpcAsideOpen }"
            :aria-pressed="cpcAsideOpen"
            title="显示或收起右侧节点详情"
            @click="toggleAside()"
          >
            <span>节点详情</span>
          </button>
        </div>
        <div class="cpc-body">
          <div class="cpc-main">
            <header v-if="cpcDrawable" class="cpc-head">
              <div class="cpc-title-line">
                <h3 class="cpc-title">{{ cpcModel.title }}</h3>
                <p class="cpc-counts">{{ cpcModel.subtitle }}</p>
              </div>
              <div class="cpc-rule" aria-hidden="true"></div>
              <p v-if="cpcModel.description" class="cpc-def">分类定义：{{ cpcModel.description }}</p>
            </header>
            <div
              ref="cpcScroll"
              class="cpc-scroll"
              :class="{ 'is-panning': panning, 'is-none': !cpcDrawable }"
              @pointerdown="onPanStart"
              @wheel="onCpcWheel"
            >
              <p v-if="!cpcDrawable" class="cpc-none">{{ cpcNoneText }}</p>
              <div v-else class="cpc-sizer" :style="{ width: cpcSvgW + 'px', height: cpcSvgH + 'px' }">
                <MarketCpcSvg
                  :layout="cpcLayout"
                  :boxes="cpcBoxes"
                  :svg-w="cpcSvgW"
                  :svg-h="cpcSvgH"
                  :model-title="cpcModel.title"
                  :editable="cpcEdit"
                  :structured="cpcEdit && editMode === 'structured'"
                  :sorting="cpcSorting"
                  :sort-axis="cpcSortAxis"
                  :dragging-key="cpcDragging"
                  @pick="pickBox"
                  @press="onBoxPress"
                />
              </div>
            </div>
          </div>
          <aside
            class="cpc-aside"
            :class="{ 'is-open': cpcPanelOpen }"
            :aria-hidden="!cpcPanelOpen"
            :aria-label="cpcEdit ? '布局编辑' : '节点详情'"
          >
            <div class="aside-inner">
              <div class="aside-head">
                <span class="aside-title">{{ cpcEdit ? '布局编辑' : '节点详情' }}</span>
                <button
                  type="button"
                  class="icon-button"
                  :title="cpcEdit ? '退出布局编辑' : '收起节点详情'"
                  :aria-label="cpcEdit ? '退出布局编辑' : '收起节点详情'"
                  @click="closePanel"
                >
                  <X :size="15" aria-hidden="true" />
                </button>
              </div>
              <div v-if="cpcEdit" class="cpc-aside-body edit-body">
                <section class="edit-sec edit-mode-sec">
                  <h5>编辑方式</h5>
                  <div class="segmented edit-modes" role="group" aria-label="编辑方式">
                    <button type="button" :aria-pressed="editMode === 'structured'" @click="setEditMode('structured')">结构化编辑</button>
                    <button type="button" :aria-pressed="editMode === 'free'" @click="setEditMode('free')">自由编辑</button>
                  </div>
                  <p v-if="editMode === 'structured' && hasFreeTransformOverrides" class="edit-hint edit-warn">
                    自由编辑中保存的偏移与尺寸在结构化编辑下暂不生效，切回自由编辑可恢复。
                  </p>
                </section>

                <section class="edit-sec edit-spacing-sec">
                  <h5>行间距与列间距</h5>
                  <div class="edit-range">
                    <span class="edit-range-label">行间距</span>
                    <input
                      type="range"
                      min="50"
                      max="200"
                      step="10"
                      :value="spacingRow"
                      aria-label="行间距"
                      @input="onEditSpacing('row', $event)"
                    />
                    <em>{{ spacingRow }}%</em>
                  </div>
                  <div class="edit-range">
                    <span class="edit-range-label">列间距</span>
                    <input
                      type="range"
                      min="50"
                      max="200"
                      step="10"
                      :value="spacingCol"
                      aria-label="列间距"
                      @input="onEditSpacing('col', $event)"
                    />
                    <em>{{ spacingCol }}%</em>
                  </div>
                  <div class="edit-btns">
                    <button type="button" class="button" :disabled="!hasSpacing" @click="resetSpacing">
                      <RotateCcw :size="13" aria-hidden="true" />恢复默认间距
                    </button>
                  </div>
                </section>

                <template v-if="editKey && editBox && selected">
                  <div class="edit-node">
                    <span class="edit-node-name">{{ selected.name }}</span>
                    <span class="edit-node-meta">{{ selected.code }} · L{{ editBox.depth }} {{ marketLevelName(editBox.depth) }}</span>
                  </div>

                  <section class="edit-sec">
                    <h5>同级顺序</h5>
                    <div class="edit-btns">
                      <button
                        type="button"
                        class="button"
                        :disabled="!editSiblings || editSiblings.index <= 0"
                        @click="moveCpcNode(editKey, -1)"
                      >
                        <ChevronUp :size="14" aria-hidden="true" />前移
                      </button>
                      <button
                        type="button"
                        class="button"
                        :disabled="!editSiblings || editSiblings.index >= editSiblings.list.length - 1"
                        @click="moveCpcNode(editKey, 1)"
                      >
                        <ChevronDown :size="14" aria-hidden="true" />后移
                      </button>
                      <span v-if="editSiblings" class="edit-hint">第 {{ editSiblings.index + 1 }} / {{ editSiblings.list.length }} 个同级节点</span>
                    </div>
                  </section>

                  <section v-if="editMode === 'free'" class="edit-sec">
                    <h5>节点尺寸</h5>
                    <div class="edit-size">
                      <label class="edit-num">
                        <span>宽</span>
                        <input
                          type="number"
                          min="60"
                          max="720"
                          step="4"
                          :value="editBox.w"
                          @change="onEditSize('w', $event)"
                        />
                        <em>px</em>
                      </label>
                      <label class="edit-num">
                        <span>高</span>
                        <input
                          type="number"
                          min="20"
                          max="480"
                          step="2"
                          :value="editBox.h"
                          @change="onEditSize('h', $event)"
                        />
                        <em>px</em>
                      </label>
                    </div>
                    <div class="edit-btns">
                      <button
                        type="button"
                        class="button"
                        :disabled="editOverride.w == null && editOverride.h == null"
                        @click="patchNodeOverride(editKey, {}, ['w', 'h'])"
                      >
                        <RotateCcw :size="13" aria-hidden="true" />恢复默认尺寸
                      </button>
                    </div>
                  </section>

                  <section class="edit-sec">
                    <h5>节点颜色</h5>
                    <div class="edit-palette">
                      <button
                        v-for="c in CPC_PALETTE"
                        :key="c"
                        type="button"
                        class="edit-swatch"
                        :class="{ 'is-on': editOverride.fill === c }"
                        :style="{ background: c }"
                        :title="c"
                        :aria-label="'填充色 ' + c"
                        @click="patchNodeOverride(editKey, { fill: c })"
                      ></button>
                      <label class="edit-color" title="自定义颜色">
                        <input
                          type="color"
                          :value="editOverride.fill || '#b10000'"
                          aria-label="自定义节点颜色"
                          @input="onEditColor"
                        />
                        <span>自定义</span>
                      </label>
                    </div>
                    <div class="edit-btns">
                      <button
                        type="button"
                        class="button"
                        :disabled="!editOverride.fill"
                        @click="patchNodeOverride(editKey, {}, ['fill'])"
                      >
                        <RotateCcw :size="13" aria-hidden="true" />恢复默认颜色
                      </button>
                    </div>
                  </section>

                  <section v-if="editMode === 'free'" class="edit-sec">
                    <h5>节点位置</h5>
                    <div class="edit-btns">
                      <button
                        type="button"
                        class="button"
                        :disabled="editOverride.dx == null && editOverride.dy == null"
                        @click="patchNodeOverride(editKey, {}, ['dx', 'dy'])"
                      >
                        <RotateCcw :size="13" aria-hidden="true" />复位位置
                      </button>
                      <span v-if="editOverride.dx != null || editOverride.dy != null" class="edit-hint">
                        当前偏移 {{ editOverride.dx || 0 }}, {{ editOverride.dy || 0 }} px
                      </span>
                    </div>
                  </section>
                </template>

                <section class="edit-sec edit-global">
                  <p class="edit-hint">仅保存在本机浏览器，不修改模型内容。</p>
                  <button type="button" class="button" :disabled="!hasCpcOverrides" @click="resetCpcLayout">
                    <RotateCcw :size="13" aria-hidden="true" />重置全部布局
                  </button>
                </section>
              </div>
              <div v-else ref="cpcAsideBody" class="cpc-aside-body">
                <MarketDetail
                  v-if="selected"
                  :node="selected"
                  :chain="selectedChain"
                  :parent="parentOf(selected)"
                  :children="childrenOf(selected)"
                  :category="classOf(selected)"
                  compact
                  @select="selectNode"
                />
                <p v-else class="muted">未选择节点</p>
              </div>
            </div>
          </aside>
        </div>
      </section>
    </div>
    </Transition>

    <Teleport to="body">
      <div v-if="cpcFull" class="cpc-full" role="dialog" aria-modal="true" aria-label="CPC 树形图全屏展示">
        <header class="full-bar">
          <div class="full-title">
            <b>{{ cpcModel.title }}</b>
            <span>{{ cpcModel.subtitle }}</span>
          </div>
          <span class="cpc-spacer"></span>
          <label class="cpc-root-select is-full">
            <span>分类</span>
            <ModelSelect :model-value="cpcRootKey" :options="cpcRootOptions" aria-label="选择 CPC 根分类" @change="selectCpcRoot" />
          </label>
          <div class="cpc-zoom" role="group" aria-label="缩放控制" title="缩放画布（支持鼠标滚轮与触摸板双指捏合）">
            <button type="button" class="cz-btn" title="缩小" aria-label="缩小" @click="fsZoomBy(-0.1)">
              <Minus :size="14" aria-hidden="true" />
            </button>
            <button type="button" class="cz-val" title="重置为 100%" @click="fsResetZoom">{{ fsZoomPercent }}%</button>
            <button type="button" class="cz-btn" title="放大" aria-label="放大" @click="fsZoomBy(0.1)">
              <Plus :size="14" aria-hidden="true" />
            </button>
          </div>
          <button
            type="button"
            class="button cpc-toggle"
            :class="{ 'is-on': fsAuto }"
            title="缩放至整张图完整可见"
            @click="fsFit"
          >
            <Maximize2 :size="14" aria-hidden="true" /><span>适应屏幕</span>
          </button>
          <button type="button" class="button" @click="exportSvg">
            <FileCode2 :size="14" aria-hidden="true" /><span>导出 SVG</span>
          </button>
          <button type="button" class="button" :disabled="cpcExporting === 'png'" @click="exportPng">
            <ImageIcon :size="14" aria-hidden="true" /><span>{{ cpcExporting === 'png' ? '正在生成…' : '导出 PNG' }}</span>
          </button>
          <button type="button" class="button primary" @click="closeFull">
            <Shrink :size="14" aria-hidden="true" /><span>退出全屏</span>
          </button>
        </header>
        <div ref="fsScroll" class="full-scroll" :class="{ 'is-panning': fsPanning }" @pointerdown="onFsPanStart" @wheel="onFsWheel">
          <div class="full-sizer" :style="{ width: fsSvgW + 'px', height: fsSvgH + 'px' }">
            <MarketCpcSvg
              :layout="cpcLayout"
              :boxes="cpcBoxes"
              :svg-w="fsSvgW"
              :svg-h="fsSvgH"
              :model-title="cpcModel.title"
              @pick="pickBox"
            />
          </div>
        </div>
      </div>
    </Teleport>

    <el-drawer v-model="dialog" :title="(editing ? '查看与变更' : '新增') + label(kind)" size="min(680px,95vw)">
      <div class="drawer-form">
        <label class="field">编码<input v-model.trim="code" disabled /></label>
        <label class="field">名称<input v-model="name" disabled /></label>
        <FieldEditor v-model="form" :fields="fields" disabled />
        <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
        <div v-if="editor" class="button-row">
          <button v-if="editing" type="button" class="button" @click="retire = !retire">申请退役</button>
        </div>
        <Transition name="fade-slide">
          <div v-if="retire && editing && editor" class="retire-wrap">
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
            <RecordData :value="editing.attributes" />
          </details>
        </template>
      </div>
    </el-drawer>
    <el-dialog
      v-model="batchOpen"
      title="批量修改市场分类范围"
      :show-close="!busy"
      :close-on-click-modal="false"
      :close-on-press-escape="!busy"
    >
      <p>{{ checked.join('、') }}</p>
      <label class="field">新范围<textarea v-model="batchScope" :disabled="busy || !!batchResults.length" /></label>
      <button type="button" class="button primary" :disabled="busy || !batchScope.trim() || !!batchResults.length" @click="batchEdit">
        为 {{ checked.length }} 项分别创建评审草稿
      </button>
      <p v-for="r in batchResults" :key="r.code">
        <RouterLink v-if="r.id && !busy" class="link" :to="{ path: '/modeling', query: { draft: r.id } }">
          {{ r.code }} · 进入评审
        </RouterLink>
        <span v-else>{{ r.code }} · {{ r.error || '草稿已创建' }}</span>
      </p>
      <p v-if="batchResults.some((r) => r.error)" role="alert">
        已停止，剩余 {{ checked.length - batchResults.length }} 项未处理。
      </p>
    </el-dialog>
    <el-dialog v-model="templates" title="选择已发布模板" width="min(960px,95vw)">
      <BusinessLibrary v-if="templates" :graph="graph" :editor="editor" :scenario="false" :picker="types" />
    </el-dialog>
    <ModelAddDrawer v-model="addOpen" :options="createOptions" @select="chooseCreate" />
    <ModelImportDrawer v-model="importOpen" model-label="市场" model-type="MARKET" />
    <ModelEditDrawer
      v-model="manualOpen"
      model="MARKET"
      :asset="manualAsset"
      :market-parent-code="manualParentCode"
      :market-parent-override="manualParentOverride"
      :market-class="manualMarketClass"
      :historical="historical"
    />
    <ModelStandbyDrawer v-model="standbyOpen" title="市场模型 · 备用与待发布" :types="['MARKET']" :editor="editor" />
    <ModelRowPreview v-if="previewRow" :row="previewRow" @close="previewRow = null" @go="goMarketPreview" />
  </div>
</template>

<style scoped>
.market-model {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  align-content: start;
  min-width: 0;
}
.market-toolbar .segmented button { white-space: nowrap; }

/* ---------- 树形目录 ---------- */
.market-layout {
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
.data-note {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  padding: 8px 10px;
  border: 1px dashed #e6d7ae;
  background: #fffbf0;
  border-radius: 8px;
  font-size: 12px;
  line-height: 1.7;
  color: #6b5a2c;
}
.data-note svg {
  flex: none;
  margin-top: 3px;
}
.data-note .link {
  flex: none;
  font-size: 12px;
  white-space: nowrap;
}

.market-main {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 14px;
  align-items: start;
  min-width: 0;
}
.market-main-state { display: grid; grid-template-columns: minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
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
.ops input[type='checkbox'] {
  width: auto;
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

/* ---------- CPC 树形图 ---------- */
.cpc-wrap {
  display: flex;
  min-width: 0;
  animation: view-in 0.2s ease both;
}
.cpc-panel {
  flex: 1;
  min-width: 0;
  overflow: clip;
  display: flex;
  flex-direction: column;
}
.cpc-bar {
  flex: none;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--line);
}
.cpc-root-select {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex: none;
  color: #6e7f92;
  font-size: 12px;
  white-space: nowrap;
}
.cpc-root-select :deep(.model-select-trigger) {
  height: 30px;
  min-width: 82px;
  padding: 0 24px 0 8px;
  border: 1px solid #d8e1ea;
  border-radius: 7px;
  background: #fff;
  color: #33485c;
  font-size: 12px;
  cursor: pointer;
}
.cpc-root-select :deep(.model-select-trigger):focus-visible {
  outline: 2px solid rgba(79, 123, 181, 0.35);
  outline-offset: 1px;
}
.cpc-root-select.is-full {
  margin-left: 2px;
}
.cpc-search {
  flex: 0 1 250px;
}
.cpc-match {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  border-radius: 999px;
  background: #fff7e6;
  color: #a86200;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}
.cpc-match.is-empty {
  background: #f3f4f6;
  color: #6b7686;
}
.cpc-hint {
  color: var(--muted);
  font-size: 12px;
}
.cpc-spacer {
  margin-left: auto;
}
.cpc-zoom {
  display: inline-flex;
  align-items: center;
  height: 32px;
  border: 1px solid #e3e6ec;
  border-radius: 6px;
  background: var(--surface);
  overflow: hidden;
}
.cz-btn,
.cz-val {
  border: 0;
  background: none;
  height: 30px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0 8px;
  font-size: 12px;
  color: var(--ink);
  cursor: pointer;
}
.cz-val {
  min-width: 48px;
  font-variant-numeric: tabular-nums;
  border-left: 1px solid var(--line);
  border-right: 1px solid var(--line);
}
.cz-btn:hover,
.cz-val:hover {
  background: var(--selected-surface);
  color: var(--action);
}
.cpc-toggle.is-on {
  background: var(--selected-surface);
  border-color: #ecb3b3;
  color: var(--action);
}
.cpc-body {
  display: flex;
  position: relative;
}
.cpc-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.cpc-head {
  flex: none;
  padding: 14px 20px 12px;
  border-bottom: 1px solid var(--line);
  background: linear-gradient(180deg, #fffafa 0%, #fff 100%);
}
.cpc-title-line {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 2px 12px;
}
.cpc-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: #a30000;
  letter-spacing: 0.3px;
  line-height: 26px;
}
.cpc-counts {
  margin: 0;
  font-size: 12px;
  color: var(--muted);
  line-height: 18px;
}
.cpc-rule {
  height: 3px;
  border-radius: 2px;
  margin: 8px 0;
  background: linear-gradient(90deg, #a80000, #c81c1c 52%, #eab3b3);
}
.cpc-def {
  margin: 0;
  font-size: 12.5px;
  color: #5a6473;
  line-height: 1.75;
}
.cpc-scroll {
  min-width: 0;
  overflow-x: auto;
  overflow-y: hidden;
  padding: 2px 10px 12px;
  background: var(--surface);
  cursor: grab;
  touch-action: pan-y;
}
.cpc-scroll.is-panning {
  cursor: grabbing;
  user-select: none;
}
.cpc-scroll.is-none {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 240px;
  cursor: default;
  touch-action: auto;
}
.cpc-none {
  margin: 0;
  padding: 24px;
  max-width: 540px;
  color: var(--muted);
  font-size: 13px;
  line-height: 1.9;
  text-align: center;
}
.cpc-sizer {
  margin: 0 auto;
}
.cpc-aside {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  width: 340px;
  border-left: 1px solid var(--line);
  pointer-events: none;
  z-index: 2;
  opacity: 0;
  visibility: hidden;
  transform: translateX(100%);
  transition:
    transform 0.34s cubic-bezier(0.22, 1, 0.36, 1),
    opacity 0.34s cubic-bezier(0.22, 1, 0.36, 1),
    visibility 0s linear 0.34s;
}
.cpc-aside.is-open {
  opacity: 1;
  visibility: visible;
  transform: none;
  transition:
    transform 0.34s cubic-bezier(0.22, 1, 0.36, 1),
    opacity 0.34s cubic-bezier(0.22, 1, 0.36, 1),
    visibility 0s linear 0s;
}
.aside-inner {
  position: sticky;
  top: 72px;
  max-height: min(calc(100vh - 88px), 100%);
  display: flex;
  flex-direction: column;
  min-height: 0;
  background: var(--surface);
  pointer-events: auto;
  transform: translateX(18px);
  transition: transform 0.42s cubic-bezier(0.22, 1, 0.36, 1);
}
.cpc-aside.is-open .aside-inner {
  transform: none;
}
.aside-head {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 8px 8px 16px;
  border-bottom: 1px solid var(--line);
}
.aside-title {
  font-weight: 600;
  font-size: 13px;
  color: var(--ink);
}
.cpc-aside-body {
  flex: 1;
  min-height: 0;
  overflow: auto;
}
.cpc-aside-body > .muted {
  padding: 16px;
}

/* 布局编辑面板 */
.edit-body {
  padding: 14px 14px 18px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.edit-node {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 9px;
  background: #fffafa;
}
.edit-node-name {
  font-size: 14px;
  font-weight: 700;
  color: #1f2329;
  line-height: 20px;
  overflow-wrap: anywhere;
}
.edit-node-meta {
  font-size: 11.5px;
  color: var(--muted);
  font-family: var(--font-mono);
  line-height: 16px;
  overflow-wrap: anywhere;
}
.edit-sec h5 {
  margin: 0 0 8px;
  font-size: 12.5px;
  font-weight: 700;
  color: #2b313b;
  letter-spacing: 0.2px;
}
.edit-btns {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.edit-btns .button {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.edit-hint {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.7;
  color: #8d97a7;
}
.edit-modes {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin-bottom: 8px;
}
.edit-modes button {
  justify-content: center;
}
.edit-warn {
  margin-top: 4px;
  color: #a15c00;
}
.edit-range {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  font-size: 12px;
  color: var(--muted);
}
.edit-range-label {
  flex: none;
  width: 40px;
}
.edit-range input[type='range'] {
  flex: 1;
  min-width: 0;
  accent-color: var(--action);
  cursor: pointer;
}
.edit-range em {
  flex: none;
  width: 40px;
  text-align: right;
  font-style: normal;
  font-variant-numeric: tabular-nums;
  color: var(--ink);
}
.edit-size {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 8px;
}
.edit-num {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 8px;
  border: 1px solid #e3e6ec;
  border-radius: 6px;
  background: #fff;
  font-size: 12px;
  color: var(--muted);
}
.edit-num input {
  flex: 1;
  min-width: 0;
  width: 100%;
  height: 28px;
  border: 0;
  outline: none;
  background: transparent;
  font-size: 12.5px;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
  text-align: right;
}
.edit-num em {
  font-style: normal;
  font-size: 11px;
  color: #9aa3b2;
}
.edit-num:focus-within {
  border-color: #e08c8c;
  box-shadow: 0 0 0 2px rgba(192, 0, 0, 0.08);
}
.edit-palette {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  margin-bottom: 10px;
}
.edit-swatch {
  width: 22px;
  height: 22px;
  border-radius: 6px;
  border: 1px solid rgba(0, 0, 0, 0.12);
  padding: 0;
  cursor: pointer;
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.25);
  transition: transform 0.12s, box-shadow 0.12s;
}
.edit-swatch:hover {
  transform: translateY(-1px);
}
.edit-swatch.is-on {
  box-shadow: 0 0 0 2px #fff, 0 0 0 4px var(--action);
}
.edit-color {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 24px;
  padding: 0 6px;
  border: 1px solid #e3e6ec;
  border-radius: 6px;
  font-size: 11.5px;
  color: var(--muted);
  cursor: pointer;
}
.edit-color input {
  width: 16px;
  height: 16px;
  padding: 0;
  border: 0;
  background: none;
  cursor: pointer;
}
.edit-empty {
  margin: 0;
  padding: 14px 12px;
  font-size: 12.5px;
  color: #8d97a7;
  line-height: 1.8;
  border: 1px dashed #e2e6ed;
  border-radius: 9px;
  background: #fafbfc;
}
.edit-global {
  padding-top: 12px;
  border-top: 1px dashed #e8ebf0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.edit-global .button {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  align-self: flex-start;
}

/* 全屏展示 */
.cpc-full {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  flex-direction: column;
  background: #f4f5f8;
  animation: view-in 0.18s ease both;
}
.full-bar {
  flex: none;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 10px 18px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.05);
}
.full-title {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 2px 12px;
  min-width: 0;
}
.full-title b {
  font-size: 16px;
  font-weight: 700;
  color: #a30000;
  letter-spacing: 0.3px;
}
.full-title span {
  font-size: 12px;
  color: var(--muted);
}
  .full-bar .button {
    display: inline-flex;
    align-items: center;
    gap: 5px;
  }
.full-scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 18px;
  cursor: grab;
  overscroll-behavior: contain;
  background:
    radial-gradient(circle at 1px 1px, #e3e6ec 1px, transparent 0) 0 0 / 18px 18px,
    #f7f8fa;
}
.full-scroll.is-panning {
  cursor: grabbing;
  user-select: none;
}
.full-sizer {
  margin: 0 auto;
  background: #fff;
  border-radius: 8px;
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.08);
  overflow: hidden;
}

.drawer-form {
  display: grid;
  gap: 12px;
}
.drawer-form h3 {
  margin: 0;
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
  .cpc-main,
  .cpc-aside,
  .cpc-aside.is-open,
  .aside-inner {
    transition: none;
  }
  .market-layout,
  .cpc-wrap,
  .cpc-full,
  .detail-panel > *,
  .list-panel tr.is-flash td,
  .list-empty {
    animation: none;
  }
  .row-in-move,
  .fade-slide-enter-active,
  .fade-slide-leave-active,
  .list-panel td {
    transition: none;
  }
}
@media (max-width: 1080px) {
  .cpc-aside {
    width: min(340px, 86vw);
    box-shadow: var(--overlay);
    z-index: 3;
  }
}
@media (max-width: 900px) {
  .market-layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .tree-panel {
    position: static;
    max-height: 300px;
  }
}
</style>
