<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch, type CSSProperties } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowRight,
  BookOpen,
  FileText,
  GitBranch,
  ListTree,
  Network,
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
import BusinessAssembly from './BusinessAssembly.vue'
import BusinessLibrary from './BusinessLibrary.vue'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import FieldEditor from './FieldEditor.vue'
import Operations from './Operations.vue'
import Pagination from './Pagination.vue'
import ProductDetail from './ProductDetail.vue'
import RecordData from './RecordData.vue'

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

// 当前基线只加载 PRODUCT 资产，目录分类由属性合成；历史基线保留服务端分类节点并裁剪到产品域
const catalogGraph = computed<GraphData>(() => {
  const source = props.graph
  const serverCategories = source.nodes.filter((a) => a.type === 'PRODUCT_CATEGORY')
  const productNodes = source.nodes.filter((a) => a.type === 'PRODUCT')
  if (serverCategories.length) {
    const keep = [...serverCategories, ...productNodes]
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
      attributes: { productTier: '产品线', productLine: line, synthetic: true },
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
        attributes: { productTier: '产品组', productLine: line, productGroup: group, synthetic: true },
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

const lineOptions = computed(() => [...new Set(lineCategoryNodes.value.map((a) => a.name))])
function groupsForLine(line: string): string[] {
  if (!line) return []
  const names = groupCategoryNodes.value.filter((g) => lineOfCategory(g) === line).map((g) => g.name)
  return [...new Set(names)].sort(
    (a, b) => groupOrderIndex(line, a) - groupOrderIndex(line, b) || compareText(a, b),
  )
}

/* ---------- 基础状态 ---------- */
const filter = ref('')
const sort = ref('code')
const reverse = ref(false)
const page = ref(1)
const size = ref(50)
const selected = shallowRef<Asset>()
const dirTree = ref<InstanceType<typeof DirectoryTree>>()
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
const selectedChain = computed(() => chainOf(selected.value))

const columnLabels: Record<string, string> = {
  productGroup: '所属产品组',
  purpose: '业务目的',
  definition: '业务定义',
  scope: '适用范围',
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
  'productTier',
  'parentName',
  'parentCode',
  'legacyProductText',
  'purpose',
  'definition',
  'scope',
  'remarks',
  'conditions',
  'component',
  'limit',
  'owner',
  'description',
]
const fields = computed<Field[]>(() => {
  const merged = new Map<string, Field>()
  for (const f of assetFields('BUSINESS', 'PRODUCT')) merged.set(f.key, f)
  const labels: Record<string, string> = {
    purpose: '业务目的',
    definition: '业务定义',
    scope: '适用范围',
    remarks: '备注',
    conditions: '适用条件',
    legacyProductText: '对应客户现状表三级产品',
  }
  const longKeys = ['purpose', 'definition', 'scope', 'remarks', 'conditions', 'legacyProductText']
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
      readonly: ['parentCode', 'parentName', 'productTier', 'level', 'marketClass', 'processKind'].includes(f.key),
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
const dirHint = computed(() =>
  canEdit.value
    ? '拖拽基础产品调整产品组 · 右键查看操作'
    : '点击节点查看详情 · 方向键浏览目录 · 右键查看操作',
)

/* ---------- 条件实例化谱系 ---------- */
type ViewKey = 'tree' | 'lineage'
const view = ref<ViewKey>('tree')
function setView(next: ViewKey) {
  if (view.value === next) return
  view.value = next
}
async function locateFromLineage(a: Asset) {
  view.value = 'tree'
  if (!isSelected(a)) selectNode(a)
  await nextTick()
  await locateInList(a)
  await nextTick()
  dirTree.value?.reveal(a)
}

type ConditionTag = { text: string; rule: boolean }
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

type LineColor = { main: string; soft: string }
const LINE_COLORS: Record<string, LineColor> = {
  存款: { main: '#2F6FED', soft: '#EAF1FF' },
  贷款: { main: '#C00000', soft: '#FDECEC' },
  中间业务及金融服务: { main: '#0E8A7D', soft: '#E6F6F3' },
  投资: { main: '#B7791F', soft: '#FBF2E1' },
  资金与同业: { main: '#6B46C1', soft: '#F1EBFB' },
}
// 数据新增未知产品线时按顺序取用，避免新列都落成同一种灰色
const LINE_PALETTE: LineColor[] = [
  { main: '#B83280', soft: '#FCE9F3' },
  { main: '#5B7A12', soft: '#F1F6E4' },
  { main: '#0284C7', soft: '#E6F3FB' },
  { main: '#8A5A2B', soft: '#F7EEE4' },
  { main: '#475569', soft: '#EEF2F6' },
]
function baseLineColor(line: string): LineColor | undefined {
  return LINE_COLORS[canonicalLine(line)]
}
function lineVars(line: string): CSSProperties {
  const c = lineColorMap.value.get(line) || LINE_PALETTE[0]!
  return {
    '--lc': c.main,
    '--lc2': c.main + 'cc',
    '--ls': c.soft,
    '--ls-tint': c.soft + '55',
    '--lc44': c.main + '44',
  } as CSSProperties
}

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
  const remarks = String(a.attributes?.remarks || '').trim()
  if (!remarks) return []
  const quoted = remarks.match(/[「『【][^」』】]+[」』】]/g) || []
  const names = [...new Set(quoted.map((s) => s.replace(/[「」『』【】\s]/g, '')).filter(Boolean))]
  if (names.length) return names.map((text) => ({ text, rule: false }))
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
// 产品组较多时拆为多个子列：每子列不超过 6 组，按估算高度（普通卡 / 条件卡 / 条件数量）连续均衡切分
const GROUPS_PER_SUBCOL = 6
function groupWeight(g: LineageGroup) {
  return 1 + g.cards.reduce((n, c) => n + (c.conditional ? 3 + Math.max(0, c.conditions.length - 2) * 0.6 : 2), 0)
}
function splitGroups(groups: LineageGroup[]): LineageGroup[][] {
  const parts = Math.min(groups.length, Math.max(1, Math.ceil(groups.length / GROUPS_PER_SUBCOL)))
  if (parts === 1) return [groups]
  const weights = groups.map(groupWeight)
  const result: LineageGroup[][] = []
  let start = 0
  let restTotal = weights.reduce((a, b) => a + b, 0)
  for (let p = 0; p < parts - 1; p++) {
    const restParts = parts - p - 1
    const target = restTotal / (restParts + 1)
    let acc = 0
    let cut = start + 1
    let best = Infinity
    // 为后续子列至少保留 restParts 个产品组
    for (let i = start; i < groups.length - restParts; i++) {
      acc += weights[i]!
      const diff = Math.abs(acc - target)
      if (diff < best) {
        best = diff
        cut = i + 1
      }
    }
    result.push(groups.slice(start, cut))
    for (let i = start; i < cut; i++) restTotal -= weights[i]!
    start = cut
  }
  result.push(groups.slice(start))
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
// 按实际产品线动态分配主题色：已知线（含改名别名线）用品牌色，全新线取调色板中未使用的颜色
const lineColorMap = computed(() => {
  const map = new Map<string, LineColor>()
  const used = new Set<string>()
  const rest: string[] = []
  for (const col of lineage.value) {
    const known = baseLineColor(col.line)
    if (known && !used.has(known.main)) {
      map.set(col.line, known)
      used.add(known.main)
    } else rest.push(col.line)
  }
  rest.forEach((line, i) => {
    const c = LINE_PALETTE.find((p) => !used.has(p.main)) || LINE_PALETTE[i % LINE_PALETTE.length]!
    map.set(line, c)
    used.add(c.main)
  })
  return map
})
// 轨道数随产品线及其子列数动态变化，每个子列一条最小 196px 的轨道，列宽不足时容器内横向滚动
const lineageGrid = computed(() => {
  const tracks = lineage.value.reduce((n, col) => n + col.subColumns.length, 0)
  return tracks ? `repeat(${tracks}, minmax(196px, 1fr))` : ''
})
function lineStyle(col: LineageColumn): CSSProperties {
  return { ...lineVars(col.line), gridColumn: `span ${col.subColumns.length}` }
}
const lineageStats = computed(() => {
  const cards = lineageCards.value
  const cond = cards.filter((c) => c.conditional)
  const plain = cards.filter((c) => !c.conditional)
  return {
    cond: cond.length,
    condMapped: cond.filter((c) => c.mapped).length,
    plain: plain.length,
    plainMapped: plain.filter((c) => c.mapped).length,
  }
})
const ruleCards = computed(() => lineageCards.value.filter((c) => c.conditions.some((tag) => tag.rule)))
const enumSamples = computed(() => {
  const names: string[] = []
  for (const card of lineageCards.value)
    for (const tag of card.conditions) if (!tag.rule && !names.includes(tag.text)) names.push(tag.text)
  return names
})
const lineageFoot = computed(() => {
  const kinds: string[] = []
  if (enumSamples.value.length) {
    const shown = enumSamples.value.slice(0, 4).join(' / ')
    kinds.push(`枚举型条件：如 ${shown}${enumSamples.value.length > 4 ? ' 等' : ''}`)
  }
  if (ruleCards.value.length) kinds.push('规则型条件：见下方规则带')
  return `读图：每条产品线 1 : N 展开为基础产品 → 带实例化条件的基础产品按实例化条件生成可售产品${kinds.length ? `（${kinds.join('；')}）` : ''} → 对应客户现状表三级产品（LEGACY_PRODUCT）`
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
// 依赖关系可能成链也可能成环/分叉：把全部依赖边拆成若干条通路，通路内相邻节点均为真实依赖，每条边只出现一次
const dependencyChains = computed<Asset[][]>(() => {
  const nodes = new Map<string, Asset>()
  const edges: { a: string; b: string; used: boolean }[] = []
  for (const { a, b } of dependencyEdges.value) {
    nodes.set(String(a.id), a)
    nodes.set(String(b.id), b)
    edges.push({ a: String(a.id), b: String(b.id), used: false })
  }
  const orderKey = (n: Asset) => [
    lineOrderIndex(productLineOf(n)),
    groupOrderIndex(productLineOf(n), productGroupOf(n)),
  ]
  const byOrder = (x: string, y: string) => {
    const a = nodes.get(x)!
    const b = nodes.get(y)!
    const ao = orderKey(a)
    const bo = orderKey(b)
    return ao[0] - bo[0] || ao[1] - bo[1] || compareText(a.code, b.code)
  }
  const keys = [...nodes.keys()].sort(byOrder)
  const degree = (k: string) => edges.filter((e) => e.a === k || e.b === k).length
  const hasUnused = (k: string) => edges.some((e) => !e.used && (e.a === k || e.b === k))
  const takeUnused = (k: string) => {
    const e = edges.find((x) => !x.used && (x.a === k || x.b === k))
    if (!e) return ''
    e.used = true
    return e.a === k ? e.b : e.a
  }
  const starts = [...keys.filter((k) => degree(k) === 1), ...keys]
  const chains: Asset[][] = []
  for (const start of starts) {
    while (hasUnused(start)) {
      const chain: Asset[] = [nodes.get(start)!]
      const seen = new Set<string>([start])
      let cur = start
      for (;;) {
        const next = takeUnused(cur)
        if (!next || seen.has(next)) break
        seen.add(next)
        chain.push(nodes.get(next)!)
        cur = next
      }
      if (chain.length > 1) chains.push(chain)
    }
  }
  return chains
})
const dependencyNotes = computed(() =>
  lineageCards.value
    .filter((c) => c.depends)
    .map((c) => `${c.asset.name}：${text(c.asset.attributes.remarks)}`),
)

/* ---------- 谱系节点浅层展开 ---------- */
const previewOpen = ref(false)
const previewCard = shallowRef<LineageCard>()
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
  const assembly = [
    { label: '产品组件', count: Array.isArray(attrs.components) ? attrs.components.length : 0 },
    { label: '产品条件', count: Array.isArray(attrs.productConditions) ? attrs.productConditions.length : 0 },
    { label: '产品属性', count: Array.isArray(attrs.productAttributes) ? attrs.productAttributes.length : 0 },
  ].filter((item) => item.count > 0)
  return {
    card,
    asset: a,
    line: productLineOf(a),
    group: productGroupOf(a),
    remarks,
    dependsOn,
    dependedBy,
    summary: [
      { key: 'purpose', label: '业务目的', value: text(attrs.purpose) },
      { key: 'definition', label: '业务定义', value: text(attrs.definition) },
      { key: 'scope', label: '适用范围', value: text(attrs.scope) },
    ].filter((row) => row.value !== '—'),
    assembly,
    statusText: label(a.status),
    updated: time(a.updatedAt),
    standard: String(attrs.standardCode ?? '').trim(),
  }
})
const previewStyle = computed<CSSProperties>(() => lineVars(preview.value?.line || ''))
const previewTitle = computed(() => (preview.value ? `${preview.value.asset.name} · 浅层展开` : '基础产品浅层展开'))
function openLineagePreview(card: LineageCard) {
  previewCard.value = card
  previewSeq.value++
  previewOpen.value = true
}
function openPreviewByName(name: string) {
  const target = cardByName.value.get(name)
  if (target) openLineagePreview(target)
}
function previewRelated(card?: LineageCard) {
  if (!card || card === previewCard.value) return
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
  page.value = 1
}
function reloadSelected() {
  const current = selected.value
  const fresh = current ? all.value.find((a) => sameId(a.id, current.id)) : undefined
  selected.value = fresh || defaultSelection()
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
    .filter((a) => (!set || set.has(a)) && matches([a.name, a.code, a.attributes], filter.value))
    .sort((a, b) => compareText(val(a), val(b)) * (reverse.value ? -1 : 1))
})
const pageRows = computed(() => list.value.slice((page.value - 1) * size.value, page.value * size.value))
const exportRows = computed(() => list.value)
watch([filter, sort, selected], () => {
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
const currentLine = computed(() => String(form.value.productLine || '').trim())
const currentGroup = computed(() => String(form.value.productGroup || '').trim())
const groupOptions = computed(() => groupsForLine(currentLine.value))

type RelatedLink = { id: string | number; name: string; type: string }
const extraRelated = shallowRef<RelatedLink[]>([])
const related = computed<RelatedLink[]>(() => {
  if (!editing.value) return []
  const local: RelatedLink[] = [...(index.value.links.get(editing.value) || [])]
    .filter((x) => x.type !== 'PRODUCT_CATEGORY')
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
        if (other.type === 'PRODUCT_CATEGORY' || seen.has(other.id)) continue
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
  openDrawer()
  form.value = newProductDefaults(target)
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
  openDrawer(item)
  const line = lineOfCategory(p)
  form.value = {
    ...form.value,
    productLine: line || productLineOf(item),
    productGroup: p.name,
    parentName: p.name,
    parentCode: '',
  }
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
    failure.value = '请选择所属产品线与产品组。'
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
    if (!raw) return
    const key = String(raw)
    const target = all.value.find((a) => String(a.id) === key || a.code === key)
    if (!target) return
    selected.value = target
    page.value = 1
    void nextTick(() => dirTree.value?.reveal(target))
  },
  { immediate: true },
)

/* ---------- 初始化 ---------- */
if (!selected.value) selected.value = defaultSelection()
onBeforeUnmount(() => {
  if (flashTimer) clearTimeout(flashTimer)
  relatedTicket.value++
})
</script>

<template>
  <div class="product-model">
    <div class="button-row product-toolbar">
      <div class="segmented" role="group" aria-label="展示方式">
        <button type="button" :aria-pressed="view === 'tree'" @click="setView('tree')">
          <ListTree :size="15" aria-hidden="true" />树形目录
        </button>
        <button type="button" :aria-pressed="view === 'lineage'" @click="setView('lineage')">
          <Network :size="15" aria-hidden="true" />条件实例化谱系
        </button>
      </div>
      <div class="product-overview" aria-live="polite">
        <span><b>{{ lineCount }}</b> 条产品线</span>
        <span class="po-sep" aria-hidden="true">·</span>
        <span><b>{{ groupCount }}</b> 个产品组</span>
        <span class="po-sep" aria-hidden="true">·</span>
        <span><b>{{ products.length }}</b> 项基础产品</span>
      </div>
      <template v-if="view === 'tree'">
        <template v-if="canEdit">
          <button type="button" class="button primary" @click="create()">新增基础产品</button>
          <button type="button" class="button" @click="templates = true">从模板新建</button>
          <RouterLink class="button" to="/imports">导入清单</RouterLink>
        </template>
        <button type="button" class="button" :disabled="!exportRows.length" @click="saveJson('产品清单', exportRows)">
          导出筛选清单 · {{ exportRows.length }}
        </button>
      </template>
    </div>

    <p v-if="failure && !dialog" class="inline-error" role="alert">{{ failure }}</p>
    <RouterLink v-if="partial && !busy" class="link" :to="{ path: '/modeling', query: { draft: partial } }">
      草稿已创建，更新未确认，请核对草稿
    </RouterLink>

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
        :hint="dirHint"
        empty-text="暂无产品目录数据。请先导入产品分类清单。"
        search-placeholder="查找产品、产品组或编码"
        add-label="新增基础产品"
        @select="selectNode"
        @open-detail="openDrawer"
        @add-child="create"
        @inline-edit="inlineFromTree"
        @retire="retireFromTree"
        @locate="locateFromTree"
        @all="selectRoot"
        @drop="onTreeDrop"
      />

      <div class="product-main">
        <section class="panel detail-panel">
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
          >
            <template #actions>
              <template v-if="!isCategory(selected)">
                <button type="button" class="button" @click="openDrawer(selected)">完整属性与关联</button>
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
            <span>{{
              products.length
                ? '在左侧产品目录中点击产品线、产品组或基础产品，查看业务目的、定义、范围、层级关系与现状映射。'
                : '可通过「导入清单」或「从模板新建」维护产品模型。'
            }}</span>
            <button v-if="products.length" type="button" class="link" @click="selectRoot">选中根节点</button>
          </div>
        </section>

        <section class="panel list-panel" aria-label="产品清单">
          <div class="list-panel-head">
            <div class="list-head">
              <h4>产品清单</h4>
              <span class="list-head-sub">当前范围基础产品 · 支持筛选与排序</span>
            </div>
          </div>
          <div class="filter list-filter">
            <label class="search list-search">
              <Search :size="15" aria-hidden="true" />
              <input v-model="filter" type="search" placeholder="筛选名称、编码、属性" aria-label="筛选产品表格" />
            </label>
            <span class="list-count">{{ list.length }} 项</span>
            <span v-if="listScoped && selected" class="list-scope">
              {{ listScopeLabel }}
              <button type="button" class="link" @click="clearSelection">查看全部</button>
            </span>
          </div>
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>操作</th>
                  <th v-for="col in sortColumns" :key="col.key">
                    <button type="button" class="link" @click="toggleSort(col.key)">
                      {{ col.label }}{{ sort === col.key ? (reverse ? ' ↓' : ' ↑') : '' }}
                    </button>
                  </th>
                </tr>
              </thead>
              <TransitionGroup name="row-in" tag="tbody">
                <tr
                  v-for="a in pageRows"
                  :key="a.id"
                  :data-row="a.id"
                  class="clickable-row"
                  :class="{ selected: isSelected(a), 'is-flash': flashKey === String(a.id), 'is-editing': editingInline(a) }"
                  @click="onRowClick(a)"
                >
                  <td @click.stop>
                    <div class="ops">
                      <template v-if="editingInline(a)">
                        <button type="button" class="link" :disabled="busy" @click="save">存草稿</button>
                        <button type="button" class="link" @click="cancelInline">取消</button>
                      </template>
                      <button v-else-if="canEdit" type="button" class="link" @click="openInline(a)">编辑</button>
                      <button v-else type="button" class="link" @click="openDrawer(a)">详情</button>
                    </div>
                  </td>
                  <td class="cell-code">{{ a.code }}</td>
                  <td>
                    <input v-if="editingInline(a)" v-model="name" class="cell-input" aria-label="名称" @click.stop />
                    <button v-else type="button" class="link row-name" @click.stop="openDrawer(a)">{{ a.name }}</button>
                  </td>
                  <td v-for="c in tableColumns" :key="c.key">
                    <template v-if="editingInline(a) && editableColumn(c.key)">
                      <input v-model="form[c.key]" :aria-label="c.label" @click.stop />
                    </template>
                    <template v-else>{{ text(a.attributes[c.key]) }}</template>
                  </td>
                </tr>
              </TransitionGroup>
            </table>
          </div>
          <div v-if="!list.length" class="list-empty">当前条件下没有基础产品。</div>
          <Pagination
            :page="page"
            :page-size="size"
            :total="list.length"
            @update:page="page = $event"
            @update:page-size="
              size = $event;
              page = 1
            "
          />
        </section>
      </div>
    </div>

    <section v-else class="lineage" aria-label="条件实例化谱系">
      <header class="lg-head">
        <h3>产品线 → 基础产品（1:N）· 条件实例化谱系</h3>
        <p>
          甲方口径：1 条产品线对应 N 项基础产品，基础产品按产品组归并；带条件的基础产品经「实例化条件」生成可售产品（对应客户现状表三级产品
          LEGACY_PRODUCT），无实例化条件的基础产品直接对应现状产品。
        </p>
      </header>
      <div class="lg-legend" role="note">
        <div class="lg-lg-item">
          <i class="lg-bar is-cond" aria-hidden="true"></i>
          <span
            ><b>条件实例化 · {{ lineageStats.cond }} 项</b
            >：卡片左侧色条 +「条件实例化」徽标，配置条件后生成可售产品（{{ lineageStats.condMapped }} 已映射 /
            {{ lineageStats.cond - lineageStats.condMapped }} 待映射）</span
          >
        </div>
        <div class="lg-lg-item">
          <i class="lg-bar is-plain" aria-hidden="true"></i>
          <span
            ><b>直接映射 · {{ lineageStats.plain }} 项</b
            >：无侧条 +「直接映射」徽标，未配置实例化条件，直接对应现状产品（{{ lineageStats.plainMapped }} 已映射 /
            {{ lineageStats.plain - lineageStats.plainMapped }} 待映射）</span
          >
        </div>
        <div v-if="dependencyChains.length" class="lg-lg-item">
          <span class="lg-dep-tag">依赖</span>
          <span>跨产品依赖{{ dependencyEdges.length > 1 ? ` · ${dependencyEdges.length} 条` : '' }}</span>
        </div>
      </div>
      <div v-if="!lineage.length" class="lg-empty">当前范围内没有基础产品数据。</div>
      <div v-else class="lg-cols" :style="lineageGrid ? { gridTemplateColumns: lineageGrid } : undefined">
        <section
          v-for="col in lineage"
          :key="col.line"
          class="lg-col"
          :style="lineStyle(col)"
          :aria-label="`${col.line}：${col.total} 项基础产品`"
        >
          <header class="lg-col-head">
            <div class="lg-col-top">
              <b>{{ col.line }}</b>
              <span class="lg-ratio">1 : {{ col.total }}</span>
            </div>
            <div class="lg-col-sub">{{ col.groups.length }} 个产品组 · <b>{{ col.total }}</b> 项基础产品</div>
          </header>
          <div class="lg-col-body" :class="{ 'is-split': col.subColumns.length > 1 }">
            <div v-for="(sub, si) in col.subColumns" :key="si" class="lg-subcol">
              <div v-for="group in sub" :key="group.name" class="lg-group">
                <div class="lg-group-name">
                  <span>{{ group.name }}</span>
                  <em>{{ group.cards.length }}</em>
                </div>
                <div class="lg-cards">
                  <button
                    v-for="card in group.cards"
                    :key="card.asset.id"
                    type="button"
                    class="lg-card"
                    :class="{ 'is-cond': card.conditional }"
                    :title="`查看「${card.asset.name}」浅层展开`"
                    aria-haspopup="dialog"
                    @click="openLineagePreview(card)"
                  >
                    <span class="lg-card-top">
                      <span class="lg-name">{{ card.asset.name }}</span>
                      <span class="lg-kind" :class="card.conditional ? 'is-cond' : 'is-plain'">{{
                        card.conditional ? '条件实例化' : '直接映射'
                      }}</span>
                    </span>
                    <span class="lg-flow">
                      <template v-if="card.conditional">
                        <span class="lg-conds">
                          <span v-for="(tag, ti) in card.conditions" :key="ti" class="lg-cond">{{ tag.text }}</span>
                        </span>
                        <span class="lg-arrow" aria-hidden="true">→</span>
                        <span class="lg-inst" :class="{ 'is-none': !card.mapped }">{{
                          card.mapped ? `现状 ${card.legacy.length} 项` : '待映射'
                        }}</span>
                        <span v-if="card.depends" class="lg-dep-tag">依赖</span>
                      </template>
                      <template v-else>
                        <span class="lg-plain-note">无实例化条件</span>
                        <span v-if="card.depends" class="lg-dep-tag">依赖</span>
                        <span class="lg-grow"></span>
                        <span class="lg-inst" :class="{ 'is-none': !card.mapped }">{{
                          card.mapped ? `现状 ${card.legacy.length} 项` : '待映射'
                        }}</span>
                      </template>
                    </span>
                    <span v-if="card.conditional && card.mapped" class="lg-ex"
                      >例：{{ card.legacy[0] }}{{ card.legacy.length > 1 ? ` 等 ${card.legacy.length} 项` : '' }}</span
                    >
                  </button>
                </div>
              </div>
            </div>
          </div>
        </section>
      </div>
      <div v-if="ruleCards.length || dependencyChains.length" class="lg-bands">
        <div v-for="card in ruleCards" :key="card.asset.id" class="lg-band rule">
          <b>规则型条件 · {{ card.asset.name }}</b>
          <span>{{ text(card.asset.attributes.remarks) }}</span>
        </div>
        <div v-if="dependencyChains.length" class="lg-band dep">
          <span class="lg-band-title">跨产品依赖关系</span>
          <div class="lg-dep-nodes">
            <template v-for="(chain, ci) in dependencyChains" :key="ci">
              <span v-if="ci > 0" class="lg-dep-more" aria-hidden="true">；</span>
              <template v-for="(node, i) in chain" :key="node.id">
                <span v-if="i > 0" class="lg-dep-link"><i aria-hidden="true"></i>依赖<i aria-hidden="true"></i></span>
                <button
                  v-if="cardByName.get(node.name)"
                  type="button"
                  class="lg-dep-node is-clickable"
                  :title="`查看「${node.name}」浅层展开`"
                  aria-haspopup="dialog"
                  @click="openPreviewByName(node.name)"
                >
                  {{ node.name }}
                </button>
                <span v-else class="lg-dep-node">{{ node.name }}</span>
              </template>
            </template>
          </div>
          <span class="lg-dep-note">{{ dependencyNotes.join('；') }}</span>
        </div>
      </div>
      <footer class="lg-foot">
        <span>{{ lineageFoot }}</span>
        <span>点击卡片查看浅层展开，再决定是否前往树形目录定位</span>
      </footer>
    </section>

    <el-drawer v-model="dialog" :title="(editing ? '查看与变更' : '新增') + '基础产品'" size="min(680px,95vw)">
      <div class="drawer-form">
        <div class="form-grid">
          <label class="field">产品编码<input v-model.trim="code" :disabled="!!editing || !canEdit" /></label>
          <label class="field">产品名称<input v-model="name" :disabled="!canEdit" /></label>
          <label class="field"
            >所属产品线
            <select
              :value="currentLine"
              :disabled="!canEdit"
              @change="onLineChange(($event.target as HTMLSelectElement).value)"
            >
              <option value="" disabled>请选择产品线</option>
              <option v-if="currentLine && !lineOptions.includes(currentLine)" :value="currentLine">{{ currentLine }}</option>
              <option v-for="line in lineOptions" :key="line" :value="line">{{ line }}</option>
            </select>
          </label>
          <label class="field"
            >所属产品组
            <select
              :value="currentGroup"
              :disabled="!canEdit"
              @change="onGroupChange(($event.target as HTMLSelectElement).value)"
            >
              <option value="" disabled>请选择产品组</option>
              <option v-if="currentGroup && !groupOptions.includes(currentGroup)" :value="currentGroup">{{ currentGroup }}</option>
              <option v-for="group in groupOptions" :key="group" :value="group">{{ group }}</option>
            </select>
          </label>
        </div>
        <FieldEditor v-model="form" :fields="fields" :disabled="!canEdit" />
        <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
        <RouterLink v-if="partial && !busy" class="link" :to="{ path: '/modeling', query: { draft: partial } }">
          草稿已创建，更新未确认，请核对草稿
        </RouterLink>
        <section v-if="editing" class="drawer-assembly">
          <h3 class="drawer-sub-title">产品装配</h3>
          <BusinessAssembly
            :key="editing.id"
            v-model="form"
            :products="products"
            :current="editing"
            :editor="canEdit"
          />
        </section>
        <p v-else class="muted assembly-tip">
          保存草稿并评审发布后，可继续在产品装配中维护产品组件、产品条件与产品属性。
        </p>
        <div v-if="canEdit" class="button-row">
          <button type="button" class="button primary" :disabled="!code || !name.trim() || busy" @click="save">
            保存草稿并进入评审
          </button>
          <button v-if="editing" type="button" class="button" @click="retire = !retire">申请退役</button>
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
            <RecordData :value="editing.attributes" />
          </details>
        </template>
      </div>
    </el-drawer>
    <el-drawer
      v-model="previewOpen"
      :with-header="false"
      :title="previewTitle"
      size="min(540px, 94vw)"
      class="lp-drawer"
      modal-class="lp-overlay"
      body-class="lp-host"
    >
      <div v-if="preview" :key="previewSeq" class="lp" :style="previewStyle">
        <header class="lp-head">
          <div class="lp-head-top">
            <nav class="lp-crumbs" aria-label="产品分类路径">
              <span class="lp-crumb">{{ preview.line }}</span>
              <span class="lp-crumb-sep" aria-hidden="true">›</span>
              <span class="lp-crumb">{{ preview.group }}</span>
              <span class="lp-crumb-sep" aria-hidden="true">›</span>
              <span class="lp-crumb is-cur">基础产品</span>
            </nav>
            <button type="button" class="lp-close" aria-label="关闭浅层展开" title="关闭" @click="closePreview">
              <X :size="16" aria-hidden="true" />
            </button>
          </div>
          <div class="lp-title-row">
            <h3 class="lp-title">{{ preview.asset.name }}</h3>
            <span class="lp-badge" :class="preview.card.conditional ? 'is-cond' : 'is-plain'">
              {{ preview.card.conditional ? '条件实例化' : '直接映射' }}
            </span>
            <span v-if="preview.dependsOn.length || preview.dependedBy.length" class="lp-badge is-dep">依赖</span>
          </div>
          <div class="lp-meta">
            <span>编码 <b class="lp-code">{{ preview.asset.code }}</b></span>
            <span v-if="preview.standard && preview.standard !== preview.asset.code"
              >标准编码 <b class="lp-code">{{ preview.standard }}</b></span
            >
            <span>v{{ preview.asset.version }} · {{ preview.statusText }}</span>
            <span v-if="preview.updated !== '—'">更新 {{ preview.updated }}</span>
          </div>
        </header>

        <div class="lp-scroll">
          <section class="lp-sec">
            <div class="lp-sec-head">
              <span class="lp-ico"><Network :size="13" aria-hidden="true" /></span>
              <h4>实例化路径</h4>
              <span class="lp-sec-en">PATH</span>
            </div>
            <div class="lp-flow">
              <div class="lp-flow-step">
                <span class="lp-flow-cap">实例化条件</span>
                <div v-if="preview.card.conditions.length" class="lp-conds">
                  <span
                    v-for="(tag, ti) in preview.card.conditions"
                    :key="ti"
                    class="lp-cond"
                    :class="{ 'is-rule': tag.rule }"
                    >{{ tag.text }}</span
                  >
                </div>
                <span v-else class="lp-none-chip">无实例化条件</span>
              </div>
              <span class="lp-flow-arrow" aria-hidden="true"><ArrowRight :size="15" /></span>
              <div class="lp-flow-step">
                <span class="lp-flow-cap">客户现状表三级产品</span>
                <span v-if="preview.card.mapped" class="lp-mapped"><b>{{ preview.card.legacy.length }}</b> 项已映射</span>
                <span v-else class="lp-mapped is-pending">待映射</span>
              </div>
            </div>
          </section>

          <section class="lp-sec">
            <div class="lp-sec-head">
              <span class="lp-ico"><FileText :size="13" aria-hidden="true" /></span>
              <h4>实例化条件与备注</h4>
              <span
                v-if="preview.card.conditions.length"
                class="lp-kind-tag"
                :class="preview.card.conditions.some((t) => t.rule) ? 'is-rule' : 'is-enum'"
                >{{ preview.card.conditions.some((t) => t.rule) ? '规则型' : '枚举型' }}</span
              >
            </div>
            <template v-if="preview.card.conditions.length || preview.remarks">
              <div v-if="preview.card.conditions.length" class="lp-conds lp-conds-lg">
                <span
                  v-for="(tag, ti) in preview.card.conditions"
                  :key="ti"
                  class="lp-cond"
                  :class="{ 'is-rule': tag.rule }"
                  >{{ tag.text }}</span
                >
              </div>
              <div v-if="preview.remarks" class="lp-remark">
                <span class="lp-remark-cap">备注原文</span>
                <p>{{ preview.remarks }}</p>
              </div>
            </template>
            <p v-else class="lp-muted">未维护实例化条件与备注，基础产品直接对应现状产品。</p>
          </section>

          <section class="lp-sec">
            <div class="lp-sec-head">
              <span class="lp-ico"><ListTree :size="13" aria-hidden="true" /></span>
              <h4>对应客户现状表三级产品</h4>
              <em class="lp-cnt">{{ preview.card.legacy.length }}</em>
            </div>
            <div v-if="preview.card.legacy.length" class="lp-map-list">
              <span v-for="(name, i) in preview.card.legacy" :key="i" class="lp-map-tag">
                <i aria-hidden="true"></i>{{ name }}
              </span>
            </div>
            <p v-else class="lp-pending">
              <b>待映射</b>：尚未关联客户现状表三级产品，可前往内容页在「完整属性与关联」中补充。
            </p>
          </section>

          <section v-if="preview.dependsOn.length || preview.dependedBy.length" class="lp-sec">
            <div class="lp-sec-head">
              <span class="lp-ico"><GitBranch :size="13" aria-hidden="true" /></span>
              <h4>跨产品依赖</h4>
            </div>
            <div v-if="preview.dependsOn.length" class="lp-dep-group">
              <span class="lp-flow-cap">本产品依赖</span>
              <div class="lp-dep-list">
                <template v-for="item in preview.dependsOn" :key="item.name">
                  <button
                    v-if="item.card"
                    type="button"
                    class="lp-dep-chip is-link"
                    :title="`查看「${item.name}」的浅层展开`"
                    @click="previewRelated(item.card)"
                  >
                    {{ item.name }}<ArrowRight :size="11" aria-hidden="true" />
                  </button>
                  <span v-else class="lp-dep-chip is-plain" title="当前产品范围内未找到同名基础产品">{{
                    item.name
                  }}</span>
                </template>
              </div>
            </div>
            <div v-if="preview.dependedBy.length" class="lp-dep-group">
              <span class="lp-flow-cap">被以下产品依赖</span>
              <div class="lp-dep-list">
                <button
                  v-for="item in preview.dependedBy"
                  :key="item.name"
                  type="button"
                  class="lp-dep-chip is-link"
                  :title="`查看「${item.name}」的浅层展开`"
                  @click="previewRelated(item.card)"
                >
                  {{ item.name }}<ArrowRight :size="11" aria-hidden="true" />
                </button>
              </div>
            </div>
          </section>

          <section class="lp-sec">
            <div class="lp-sec-head">
              <span class="lp-ico"><BookOpen :size="13" aria-hidden="true" /></span>
              <h4>业务摘要</h4>
            </div>
            <dl v-if="preview.summary.length" class="lp-summary">
              <div v-for="row in preview.summary" :key="row.key">
                <dt>{{ row.label }}</dt>
                <dd>{{ row.value }}</dd>
              </div>
            </dl>
            <p v-if="preview.assembly.length" class="lp-assembly">
              <span v-for="item in preview.assembly" :key="item.label">{{ item.label }} <b>{{ item.count }}</b></span>
            </p>
            <p v-if="!preview.summary.length && !preview.assembly.length" class="lp-muted">
              暂无业务目的、业务定义、适用范围等摘要信息。
            </p>
          </section>
        </div>

        <footer class="lp-foot">
          <span class="lp-foot-note">浅层展开仅展示关键信息，完整属性、装配与关联可在内容页查看。</span>
          <div class="lp-foot-actions">
            <button type="button" class="button lp-cancel" @click="closePreview">关闭</button>
            <button type="button" class="button primary lp-go" @click="goFromPreview">
              <ListTree :size="14" aria-hidden="true" />前往内容页定位
            </button>
          </div>
        </footer>
      </div>
    </el-drawer>
    <el-dialog v-model="templates" title="选择已发布模板" width="min(960px,95vw)">
      <BusinessLibrary v-if="templates" :graph="graph" :editor="editor" :scenario="false" :picker="types" />
    </el-dialog>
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
.product-toolbar {
  align-items: center;
}
.product-toolbar .segmented button {
  white-space: nowrap;
  transition: background-color 0.18s ease, color 0.18s ease;
}
.product-overview {
  margin-right: auto;
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12.5px;
  color: var(--muted);
  line-height: 20px;
}
.product-overview b {
  color: var(--action);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.po-sep {
  color: #c4cad4;
}

/* ---------- 树形目录 ---------- */
.product-layout {
  display: grid;
  grid-template-columns: clamp(300px, 28%, 400px) minmax(0, 1fr);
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
  padding: 14px 12px 0;
}
.list-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding-bottom: 8px;
  border-bottom: 1px dashed #e8ebf0;
}
.list-head h4 {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
  color: #23272e;
  position: relative;
  padding-left: 10px;
  line-height: 20px;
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
  grid-template-columns: repeat(5, minmax(196px, 1fr));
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
  align-items: flex-start;
  justify-content: space-between;
  gap: 6px;
  min-width: 0;
}
.lg-name {
  font-size: 12.5px;
  font-weight: 700;
  color: #23272e;
  line-height: 1.3;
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

/* ---------- 谱系节点浅层展开抽屉 ---------- */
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
  background: #3b2a63;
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
.drawer-form > * {
  min-width: 0;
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
