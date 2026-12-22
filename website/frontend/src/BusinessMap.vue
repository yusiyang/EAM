<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, errorText, isData, segment, type Asset, type GraphData, type Data, type Draft } from './api'
import { businessTabs, businessTarget, draft, hasFlow, indexGraph, marketKeys, markets, processModel, saveJson, tiers } from './businessModel'
import { label, text, matches } from './ui'
import { assetFields } from './fields'
import BpmnEditor from './BpmnEditor.vue'
import BusinessAssembly from './BusinessAssembly.vue'
import BusinessRelations from './BusinessRelations.vue'
import FieldEditor from './FieldEditor.vue'
import Operations from './Operations.vue'
import Pagination from './Pagination.vue'
import Chart from './Chart.vue'
import RecordData from './RecordData.vue'
import BusinessLibrary from './BusinessLibrary.vue'
import DirectoryTree, { type DirGroup, type DirMeta, type DirRow } from './DirectoryTree.vue'
import { levelClass } from './levels'
const props = defineProps<{
  graph: GraphData
  types: string[]
  editor: boolean
  historical: boolean
  relations: boolean
  hideToolbar?: boolean
  hidePagination?: boolean
}>()
const route = useRoute(),
  router = useRouter(),
  kind = props.types[0],
  process = kind === 'PROCESS',
  market = kind === 'MARKET',
  entity = kind === 'ENTITY'
const index = computed(() => indexGraph(props.graph))
const category = ref(markets[0]),
  query = ref(''),
  filter = ref(''),
  sort = ref('code'),
  reverse = ref(false),
  page = ref(1),
  size = ref(50)
const selected = shallowRef<Asset>(),
  active = shallowRef<Asset>(),
  moving = shallowRef<Asset>(),
  collapsed = ref(new Set<string>())
const form = ref<Data>({}),
  name = ref(''),
  code = ref(''),
  type = ref(kind),
  busy = ref(false),
  failure = ref(''),
  dialog = ref(false),
  inline = ref(false),
  chart = ref(false),
  templates = ref(false),
  retire = ref(false)
const checked = ref<string[]>([]),
  sourceLoading = ref(false)
const partial = ref('')
const batchScope = ref(''),
  batchOpen = ref(false),
  batchResults = ref<{ code: string; id?: string; error?: string }[]>([])
async function batchEdit() {
  if (!market || !props.editor || busy.value || !batchScope.value.trim()) return
  busy.value = true
  const selection = exportRows.value.slice()
  const value = batchScope.value.trim()
  try {
    for (const a of selection) {
      try {
        const d = await draft(a.type, a.code, a.name, { ...a.attributes, scope: value }, a)
        batchResults.value.push({ code: a.code, id: String(d.id) })
      } catch (e) {
        batchResults.value.push({ code: a.code, error: errorText(e) })
        break
      }
    }
  } finally {
    busy.value = false
  }
}
const all = computed(() => props.graph.nodes.filter((a) => props.types.includes(a.type)))
const scope = computed(() =>
  all.value.filter(
    (a) =>
      !market ||
      (markets.includes(String(a.attributes.marketClass)) ? a.attributes.marketClass : '未分类') === category.value,
  ),
)
const tree = computed(() =>
  process || entity ? [...props.graph.nodes.filter((a) => a.type === (process ? 'DOMAIN' : 'BUSINESS_OBJECT')), ...scope.value]
    : kind === 'PRODUCT' ? [...props.graph.nodes.filter(a => a.type === 'PRODUCT_CATEGORY'), ...scope.value] : scope.value,
)
const hierarchyRows = computed<DirRow[]>(() => {
  const visible = new Set(tree.value), seen = new Set<Asset>()
  const result: DirRow[] = []
  const { children, parent } = index.value
  function visit(root: Asset) {
    const stack = [{ a: root, depth: 0 }]
    while (stack.length) {
      const { a, depth } = stack.pop()!
      if (seen.has(a)) continue
      seen.add(a)
      const branch = children.get(a)!.filter(c => visible.has(c))
      result.push({ a, depth, count: branch.length, end: 0 })
      for (const c of branch.reverse()) stack.push({ a: c, depth: depth + 1 })
    }
  }
  for (const a of visible) if (!visible.has(parent.get(a)!)) visit(a)
  for (const a of visible) if (!seen.has(a)) visit(a)
  // 记录子树后的第一个位置，折叠时直接跳过整段后代。
  for (let i = result.length - 1; i >= 0; i--) {
    let end = i + 1
    while (end < result.length && result[end].depth > result[i].depth) end = result[end].end
    result[i].end = end
  }
  return result
})
const objectTopicGroups = computed<DirGroup[] | undefined>(() => {
  if (!props.hideToolbar || kind !== 'BUSINESS_OBJECT') return undefined
  const groups = new Map<string, Asset[]>()
  for (const asset of scope.value) {
    const topic = attrText(asset, 'subject') || '未分类'
    const items = groups.get(topic)
    if (items) items.push(asset)
    else groups.set(topic, [asset])
  }
  return [...groups.entries()]
    .sort(([nameA, itemsA], [nameB, itemsB]) => itemsB.length - itemsA.length || nameA.localeCompare(nameB, 'zh-CN'))
    .map(([topic, items]) => ({ key: topic, label: topic, items }))
})

/* ---------- 树形目录统一元信息（与产品/市场/流程共用 DirectoryTree） ---------- */
const CAPABILITY_LEVEL_NAMES: Record<string, string> = {
  L1: '一级业务能力',
  L2: '二级业务能力',
  L3: '三级业务能力',
}

const overviewItems = computed(() => {
  if (kind === 'CAPABILITY') {
    const total = all.value.length
    const implemented = all.value.filter((a) => String(a.attributes?.implementationStatus || '') === '已实现').length
    return [
      { label: '项业务能力', count: total },
      { label: '项已实现', count: implemented },
      { label: '项未实现', count: total - implemented },
    ]
  }
  if (kind === 'ENTITY') {
    const objects = props.graph.nodes.filter((a) => a.type === 'BUSINESS_OBJECT').length
    return [
      { label: '个业务对象', count: objects },
      { label: '个实体', count: all.value.length },
    ]
  }
  if (kind === 'BUSINESS_OBJECT') return [{ label: '个业务对象', count: all.value.length }]
  return []
})

function capabilityLevelOf(a: Asset): string {
  const match = String(a.attributes?.level ?? '').trim().toUpperCase().match(/L?\s*([1-4])/)
  return match ? `L${match[1]}` : ''
}

function attrText(a: Asset, key: string): string {
  const value = a.attributes?.[key]
  return value == null ? '' : String(value).trim()
}

const treeDirTitle = computed(() =>
  kind === 'CAPABILITY' ? '能力目录' : kind === 'BUSINESS_OBJECT' ? '业务对象目录' : kind === 'ENTITY' ? '实体目录' : '目录',
)
const treeDirHint = computed(() =>
  props.editor && !props.historical
    ? '拖拽调整上级 · 拖到顶部移至顶层 · 右键查看操作'
    : '点击节点查看右侧详情 · 方向键浏览目录 · 右键查看操作',
)
const dirSelectedId = computed(() => {
  const a = active.value || selected.value
  return a ? String(a.id) : ''
})
function dirMeta(a: Asset): DirMeta {
  if (kind === 'CAPABILITY') {
    const level = capabilityLevelOf(a)
    return { level, tag: CAPABILITY_LEVEL_NAMES[level] || '业务能力', code: a.code }
  }
  if (kind === 'ENTITY' && a.type !== 'BUSINESS_OBJECT') {
    const core = a.attributes?.isCore === true || a.attributes?.isCore === 'true'
      || a.attributes?.coreEntity === true || a.attributes?.coreEntity === 'true'
    return { tag: '实体', extra: core ? '核心实体' : '', code: a.code }
  }
  if (kind === 'ENTITY' || kind === 'BUSINESS_OBJECT') {
    return { tag: '业务对象', extra: attrText(a, 'subject'), code: a.code }
  }
  return { level: attrText(a, 'level'), code: a.code }
}
function treeCanDrag(a: Asset) {
  return props.editor && !props.historical && props.types.includes(a.type)
}
function onTreeDrop(payload: { item: Asset; parent?: Asset }) {
  moving.value = payload.item
  move(payload.parent)
}
function beginRetire(a: Asset) {
  void open(a, 'detail')
  retire.value = true
}
const term = computed(() => query.value.trim().toLowerCase())
const searchCollapsed = ref(new Set<string>())
const folds = computed(() => term.value ? searchCollapsed.value : collapsed.value)
const filteredRows = computed(() => {
  const source = hierarchyRows.value, keyword = term.value
  if (!keyword) return source
  const result: typeof source = []
  // 逆序扫描，最近的命中行在当前子树内时保留该祖先。
  let match = source.length
  for (let i = source.length - 1; i >= 0; i--) {
    const row = source[i]
    if (row.a.name.toLowerCase().includes(keyword) || (row.a.type !== 'PRODUCT_CATEGORY' && row.a.code.toLowerCase().includes(keyword))) match = i
    if (match < row.end) result.push({ ...row, end: 0, count: 0 })
  }
  result.reverse()
  const parents: number[] = []
  for (let i = 0; i < result.length; i++) {
    const row = result[i]
    while (parents.length > row.depth) result[parents.pop()!].end = i
    if (parents.length) result[parents[parents.length - 1]].count++
    parents.push(i)
  }
  for (const i of parents) result[i].end = result.length
  return result
})
function highlight(value: string) {
  const keyword = term.value, parts: string[] = []
  if (!keyword) return [value]
  const lower = value.toLowerCase()
  let offset = 0, pos = lower.indexOf(keyword)
  while (pos >= 0) {
    parts.push(value.slice(offset, pos), value.slice(pos, pos + keyword.length))
    offset = pos + keyword.length
    pos = lower.indexOf(keyword, offset)
  }
  parts.push(value.slice(offset))
  return parts
}
const rows = computed(() => {
  const source = filteredRows.value
  if (!folds.value.size) return source
  const result = []
  for (let i = 0; i < source.length;) {
    const row = source[i]
    result.push(row)
    i = row.count && folds.value.has(row.a.code) ? row.end : i + 1
  }
  return result
})
const viewport = ref<HTMLElement>()
const rowHeight = 68, buffer = 6
const first = ref(0), capacity = ref(12)
const virtual = computed(() => hierarchyRows.value.length > 80)
function updateWindow() {
  const el = viewport.value
  if (!el || !virtual.value) return
  const offset = Math.max(0, el.scrollTop - directory.value!.offsetTop)
  first.value = Math.floor(offset / rowHeight / buffer) * buffer
  capacity.value = Math.ceil(el.clientHeight / rowHeight) + 1
}
watch(viewport, (el, _, cleanup) => {
  if (!el) return
  const observer = new ResizeObserver(updateWindow)
  observer.observe(el)
  cleanup(() => observer.disconnect())
}, { flush: 'post' })
watch([term, category], () => {
  searchCollapsed.value.clear()
  first.value = 0
  if (viewport.value) viewport.value.scrollTop = 0
})
const windowRows = computed(() => {
  const source = rows.value
  if (!virtual.value) return { items: source, style: undefined }
  const start = Math.max(0, Math.min(first.value, source.length - capacity.value) - buffer)
  const items = source.slice(start, start + capacity.value + 3 * buffer)
  return { items, style: {
    '--row-height': `${rowHeight}px`, paddingTop: `${start * rowHeight}px`,
    paddingBottom: `${(source.length - start - items.length) * rowHeight}px`,
  } }
})
const popup = ref<HTMLElement>()
const target = shallowRef<Asset>()
const hasChildren = ref(false)
function canAdd(a: Asset) {
  if (!props.editor || props.historical || (entity && a.type !== 'BUSINESS_OBJECT') || (market && category.value === '未分类')) return false
  if (kind === 'PRODUCT') return a.type === 'PRODUCT' && a.attributes.productTier !== tiers.at(-1)
  const level = Number(String(a.attributes.level || '').replace('L', ''))
  return !(process && level >= 4 || kind === 'CAPABILITY' && level >= 3)
}
const directory = ref<HTMLElement>()
const animateRows = ref(false)
async function toggle(a?: Asset, expand = false) {
  const before = rows.value.length
  if (!a) {
    const state = term.value ? searchCollapsed : collapsed
    state.value = expand ? new Set() : new Set(filteredRows.value.filter(row => row.count).map(row => row.a.code))
  } else if (folds.value.has(a.code)) folds.value.delete(a.code)
  else folds.value.add(a.code)
  const changes = rows.value.length - before
  if (!changes) return
  const motion = !window.matchMedia('(prefers-reduced-motion: reduce)').matches
  animateRows.value = motion && !virtual.value
  await nextTick()
  if (virtual.value) updateWindow()
  if (motion && virtual.value && directory.value) {
    const rendered = Array.from(directory.value.children)
    const parent = a ? rendered.findIndex(el => el.getAttribute('data-id') === String(a.id)) : -1
    const changed = a ? rendered.slice(parent + 1, parent + 1 + Math.abs(changes)) : rendered.filter(el => !el.classList.contains('root'))
    for (const row of changed) {
      row.animate([{ transform: `translateY(${changes > 0 ? -8 : 8}px)`, opacity: .55 },
        { transform: 'translateY(0)', opacity: 1 }], { duration: 160, easing: 'ease-out' })
    }
  }
  animateRows.value = false
}
async function context(event: MouseEvent | KeyboardEvent, a: Asset, count: number) {
  const anchor = (event.currentTarget as HTMLElement).getBoundingClientRect()
  const pointer = event instanceof MouseEvent && event.type === 'contextmenu' && (event.clientX || event.clientY)
  target.value = a
  hasChildren.value = count > 0
  await nextTick()
  const menu = popup.value!
  menu.showPopover()
  menu.style.left = `${Math.max(8, Math.min(pointer ? event.clientX : anchor.left, innerWidth - menu.offsetWidth - 8))}px`
  menu.style.top = `${Math.max(8, Math.min(pointer ? event.clientY : anchor.bottom, innerHeight - menu.offsetHeight - 8))}px`
  menu.querySelector('button')?.focus({preventScroll:true})
}
async function locate(a: Asset, edit=false) {
  filter.value = ''
  selected.value = a
  void open(a, edit ? 'row' : 'tree')
  await nextTick()
  page.value = Math.max(1, Math.floor(list.value.indexOf(a) / size.value) + 1)
}
function menuKey(event: KeyboardEvent) {
  if (!['ArrowDown','ArrowUp','Home','End'].includes(event.key)) return
  event.preventDefault()
  const items = Array.from(popup.value!.querySelectorAll('button:not(:disabled),a')) as HTMLElement[]
  const i = items.indexOf(document.activeElement as HTMLElement)
  items[event.key === 'Home' ? 0 : event.key === 'End' ? items.length-1 : (i + (event.key==='ArrowDown'?1:-1) + items.length)%items.length].focus()
}
function subtree(a: Asset) {
  const set = new Set([a])
  for (const item of set) for (const c of index.value.children.get(item) || []) set.add(c)
  return set
}
const columns = computed(() => {
  const extra: Record<string, string[]> = {
    CAPABILITY: ['level', 'sourceBasis', 'domainName'],
    BUSINESS_OBJECT: ['subject'],
    ENTITY: ['businessObject', 'isCore', 'implementationMode'],
  }
  const keys = ['purpose', 'definition', 'scope', ...(extra[kind] || [])]
  const fields = assetFields('BUSINESS', kind)
  return keys.map((k) => fields.find((f) => f.key === k)!).filter(Boolean)
})
const collator = new Intl.Collator('zh', { numeric: true })
const compactProcess = process && !!props.graph.baselineId
const fullProcesses = shallowRef<Map<string, Asset>>()
const fetchingList = ref(false)
const listRequest = new AbortController()
async function readFullProcesses() {
  if (!compactProcess || fullProcesses.value || fetchingList.value) return
  fetchingList.value = true
  failure.value = ''
  try {
    const result = await api<GraphData>(`/modeling/graph?businessView=processDetails&compact=true&baselineId=${segment(props.graph.baselineId!)}`, {
      signal: listRequest.signal, timeout: 90000,
    })
    fullProcesses.value = new Map(result.nodes.map(a => [String(a.id), a]))
  } catch (e) {
    failure.value = errorText(e)
  } finally {
    fetchingList.value = false
  }
}
watch(filter, value => { if (value.trim()) void readFullProcesses() })
async function exportList() {
  await readFullProcesses()
  if (compactProcess && !fullProcesses.value) return
  saveJson(label(kind) + '清单', exportRows.value.map(a => fullProcesses.value?.get(String(a.id)) ?? a))
}
function displayAttributes(a: Asset) {
  if (a.type === 'ENTITY' && !a.attributes.businessObject) {
    const parent = index.value.parent.get(a)
    if (parent?.type === 'BUSINESS_OBJECT') return { ...a.attributes, businessObject: parent.name }
  }
  return a.attributes
}
const list = computed(() => {
  const set = selected.value ? subtree(selected.value) : null
  const val = (a: Asset) => String(a[sort.value] ?? displayAttributes(a)[sort.value] ?? '')
  return scope.value
    .filter((a) => (!set || set.has(a)) && matches([a.name, a.code, fullProcesses.value?.get(String(a.id))?.attributes ?? displayAttributes(a)], filter.value))
    .sort((a, b) => collator.compare(val(a), val(b)) * (reverse.value ? -1 : 1))
})
const visibleList = computed(() =>
  props.hidePagination ? list.value : list.value.slice((page.value - 1) * size.value, page.value * size.value),
)
watch([filter, sort, category, selected], () => {
  page.value = 1
})
const fields = computed(() => {
  const f = assetFields('BUSINESS', type.value)
  return f.map((x) => ({
    ...x,
    readonly: ['parentCode', 'parentName', 'productTier', 'level', 'marketClass', 'processKind'].includes(x.key),
  }))
})
const suggestions = computed(() => {
  const options = (t: string, byName = false, marketClass = '') =>
    Object.fromEntries(
      props.graph.nodes
        .filter((a) => a.type === t && (!marketClass || a.attributes.marketClass === marketClass))
        .map((a) => [byName ? a.name : a.code, `${a.code} · ${a.name}`]),
    )
  return {
    domainName: options('DOMAIN', true),
    businessObject: options('BUSINESS_OBJECT', true),
    capability: options('CAPABILITY'),
    ...Object.fromEntries(marketKeys.map((key, i) => [key, options('MARKET', false, markets[i])])),
  }
})
const related = computed(() => (active.value ? [...(index.value.links.get(active.value) || [])] : []))
const affected = computed(() =>
  kind === 'CAPABILITY'
    ? all.value.flatMap((a) =>
        [...(index.value.links.get(a) || [])]
          .filter((d) => d.type === 'DOMAIN' && Date.parse(String(d.updatedAt)) > Date.parse(String(a.updatedAt)))
          .map((d) => ({ a, d })),
      )
    : [],
)
const objectGroup = computed(() => entity && active.value?.type === 'BUSINESS_OBJECT')
const editable = computed(() => props.editor && !objectGroup.value)
const network = computed(() => {
  const nodes = props.graph.nodes.filter((a) => a.type === 'DOMAIN' || a.type === kind),
    set = new Set(nodes)
  return {
    tooltip: { show: true, renderMode: 'richText' as const },
    series: [
      {
        type: 'graph' as const,
        layout: 'force' as const,
        roam: true,
        force: { repulsion: 180, edgeLength: 90 },
        label: { show: true },
        data: nodes.map((a) => ({
          id: String(a.id),
          name: a.name,
          symbolSize: a.type === 'DOMAIN' ? 32 : 17,
          itemStyle: { color: a.type === 'DOMAIN' ? '#ad1616' : '#da8b5b' },
        })),
        links: nodes.flatMap((a) =>
          [...index.value.links.get(a)!]
            .filter((b) => set.has(b) && String(b.id) > String(a.id))
            .map((b) => ({ source: String(a.id), target: String(b.id) })),
        ),
      },
    ],
  }
})
const drawing = ref(false)
let serial = 0
const original = shallowRef<Data>()
const detailPending = computed(() => sourceLoading.value || (!!active.value && !original.value))
let detailRequest: AbortController | undefined
onBeforeUnmount(() => {
  serial++
  detailRequest?.abort()
  listRequest.abort()
})
async function open(a?: Asset, mode: 'row' | 'tree' | 'detail' = 'tree', changes?: Data) {
  detailRequest?.abort()
  detailRequest = undefined
  original.value = undefined
  if (mode === 'tree' && viewport.value && window.matchMedia('(min-width: 861px)').matches) {
    const layout = viewport.value.closest('.business-layout')
    if (layout && layout.getBoundingClientRect().top < 60) layout.scrollIntoView()
  }
  const ticket = ++serial
  failure.value = ''
  retire.value = false
  sourceLoading.value = false
  drawing.value = false
  selected.value = mode === 'tree' ? a : selected.value
  if (a?.type === 'PRODUCT_CATEGORY') a = undefined
  active.value = a
  inline.value = mode === 'row'
  dialog.value = mode === 'detail'
  if (!a) return
  type.value = a.type
  name.value = a.name
  code.value = a.code
  if (compactProcess && a.type === 'PROCESS') {
    sourceLoading.value = true
    form.value = {}
    const request = detailRequest = new AbortController()
    try {
      const asset = fullProcesses.value?.get(String(a.id)) ?? await api<Asset>(
        `/modeling/assets/${segment(a.id)}?version=${segment(a.version)}`, { signal: request.signal })
      if (serial !== ticket) return
      original.value = asset.attributes
      form.value = structuredClone(asset.attributes)
    } catch (e) {
      if (serial === ticket) {
        failure.value = errorText(e)
        sourceLoading.value = false
      }
      return
    }
  } else {
    original.value = a.attributes
    form.value = JSON.parse(JSON.stringify(displayAttributes(a)))
  }
  if (changes) Object.assign(form.value, changes)
  if (a.type === 'PROCESS' && !hasFlow(form.value.flow) && !props.historical) {
    sourceLoading.value = true
    try {
      const attrs = await processModel({ ...a, attributes: original.value }, false, detailRequest?.signal)
      if (serial === ticket && attrs.flow) form.value = { ...form.value, flow: attrs.flow }
    } catch (e) {
      if (serial === ticket) failure.value = errorText(e)
    }
  }
  if (serial === ticket) sourceLoading.value = false
}
watch(
  () => route.query.asset,
  (id) => {
    const target = id && index.value.ids.get(String(id))
    if (target && entity && target.type === 'BUSINESS_OBJECT' && !props.historical) {
      void router.replace(businessTarget(target))
      return
    }
    const a = target && (props.types.includes(target.type) || (process && target.type === 'DOMAIN')) ? target : undefined
    if (a && market) category.value = String(a.attributes.marketClass || '未分类')
    void open(
      a ||
        (process
          ? all.value.find((a) => a.attributes.flow || a.attributes.hasDiagram) || all.value[0]
          : props.relations || ['PRODUCT', 'CAPABILITY'].includes(kind)
            ? all.value[0]
            : undefined),
    )
  },
  { immediate: true },
)
watch(
  () => props.relations,
  (value) => {
    if (value && !active.value) void open(all.value[0])
  },
)
function hierarchy(t: string, p?: Asset): Data {
  const attrs: Data = { parentCode: p?.code || '', parentName: p?.name || '' }
  const depth = p ? (p.type === 'DOMAIN' ? 1 : Number(String(p.attributes.level || '').replace('L', ''))) : 0
  if (t === 'PRODUCT') {
    const pos = p ? tiers.indexOf(String(p.attributes.productTier)) + 1 : 0
    if (!tiers[pos] || (p && !pos)) throw new Error('请按产品线、产品组、基础产品逐级分解。')
    attrs.productTier = tiers[pos]
  }
  if (t === 'PROCESS' || t === 'CAPABILITY') {
    if ((p && !depth) || depth >= (t === 'PROCESS' ? 4 : 3)) throw new Error('上级缺少有效层级或已达到最大层级。')
    attrs.level = `L${depth + 1}`
    if (t === 'PROCESS') {
      attrs.processKind = ['', 'VALUE_STREAM', 'ACTIVITY', 'TASK'][depth]
      attrs.domainName = p?.type === 'DOMAIN' ? p.name : p?.attributes.domainName || ''
    }
  }
  if (t === 'MARKET') attrs.marketClass = category.value
  if (t === 'ENTITY') attrs.businessObject = p?.name || ''
  return attrs
}
function create(p?: Asset, t = kind) {
  try {
    const attrs = hierarchy(t, p)
    void open()
    type.value = t
    code.value = name.value = ''
    form.value = attrs
    dialog.value = true
  } catch (e) {
    failure.value = errorText(e)
  }
}
function move(p?: Asset) {
  const item = moving.value
  moving.value = undefined
  if (!props.editor || !item || !props.types.includes(item.type)) return
  if (p?.type === 'PRODUCT_CATEGORY') {
    failure.value = '导入分类仅供浏览，请选择已建模的产品作为上级。'
    return
  }
  if ((p && subtree(item).has(p)) || (p && entity && (p.type !== 'BUSINESS_OBJECT' || item.type !== 'ENTITY'))) {
    failure.value = '不能移入自身、下级或不兼容的类型。'
    return
  }
  try {
    const attrs = hierarchy(item.type, p)
    if (
      index.value.children.get(item)?.length &&
      ['level', 'productTier'].some((k) => attrs[k] && attrs[k] !== item.attributes[k])
    )
      throw new Error('移动会改变下级层次，请先调整子节点。')
    void open(item, 'detail', attrs)
  } catch (e) {
    failure.value = errorText(e)
  }
}
function outgoing(row: Draft, base: Asset | undefined, values: Data, before: Data) {
  let links: Data[] = (row.relations || []).map((r) => ({ ...r }))
  const attach = (a: Asset, key: string, relation = 'RELATES_TO') => {
    if (!links.some((l) => l.relationKey === key && String(l.targetId) === String(a.id)))
      links.push({ targetId: a.id, type: relation, relationKey: key })
  }
  if (values.parentCode !== before.parentCode || (entity && values.businessObject !== before.businessObject)) {
    const old = base && index.value.parent.get(base),
      next = index.value.codes.get(String(values.parentCode))
    links = links.filter(
      (r) =>
        !(
          old &&
          String(r.targetId) === String(old.id) &&
          (r.type === 'BELONGS_TO_OBJECT' || (r.type === 'PART_OF' &&
            ['parent', 'part_of', 'in_domain'].includes(String(r.relationKey))))
        ),
    )
    if (next)
      attach(
        next,
        row.type === 'ENTITY'
          ? 'belongs_to_object'
          : next.type === 'DOMAIN' && row.type === 'PROCESS'
            ? 'in_domain'
            : 'parent',
        row.type === 'ENTITY' ? 'BELONGS_TO_OBJECT' : 'PART_OF',
      )
  }
  if (JSON.stringify(values.entityRelations) !== JSON.stringify(before.entityRelations)) {
    links = links.filter((r) => !String(r.relationKey).startsWith('business_er:'))
    if (Array.isArray(values.entityRelations))
      for (const r of values.entityRelations.filter(isData)) {
        links.push({
          targetId: r.target,
          type: 'RELATES_TO',
          relationKey: 'business_er:' + r.id,
          name: r.name || undefined,
          metadataJson: JSON.stringify(r),
        })
      }
  }
  for (const key of [...marketKeys, 'capability', 'domainName']) {
    if (values[key] === before[key]) continue
    const relationKey = 'business_' + key
    links = links.filter((r) => r.relationKey !== relationKey)
    const targets = String(values[key] || '')
      .split(/[,，、;；\n]/)
      .map((s) => s.trim())
      .filter(Boolean)
    for (const target of targets) {
      const candidates = props.graph.nodes.filter(
        (a) =>
          (a.code === target || a.name === target) &&
          (key === 'domainName'
            ? a.type === 'DOMAIN'
            : key === 'capability'
              ? a.type === 'CAPABILITY'
              : a.type === 'MARKET' && a.attributes.marketClass === markets[marketKeys.indexOf(key)]),
      )
      if (candidates.length === 1 && !links.some((r) => r.targetId === candidates[0].id))
        attach(candidates[0], relationKey)
    }
  }
  return links
}
async function save() {
  if (!editable.value || busy.value || detailPending.value || !name.value.trim() || !code.value.trim()) return
  const before = original.value || {}
  busy.value = true
  failure.value = ''
  partial.value = ''
  const base = active.value,
    values: Data = JSON.parse(JSON.stringify(form.value)),
    title = name.value.trim()
  try {
    if (entity && base && values.businessObject === displayAttributes(base).businessObject) {
      if (Object.hasOwn(before, 'businessObject')) values.businessObject = before.businessObject
      else delete values.businessObject
    } else if (entity && values.businessObject !== before.businessObject) {
      const owner = String(values.businessObject || '').trim()
      const matches = props.graph.nodes.filter(a => a.type === 'BUSINESS_OBJECT' && (a.code === owner || a.name === owner))
      const parent = matches.length === 1 ? matches[0] : matches.find(a => a.code === values.parentCode && values.parentCode !== before.parentCode)
      if (owner && !parent) throw new Error('请使用已有业务对象的名称或唯一编码。')
      Object.assign(values, hierarchy('ENTITY', parent))
    }
    const row = base
      ? await api<Draft>('/modeling/drafts', { method: 'POST', body: { assetId: base.id } })
      : await draft(type.value, code.value.trim(), title, values)
    partial.value = String(row.id)
    if (base && String(row.baseVersion) !== String(base.version)) throw new Error('生效版本已变化，请刷新后核对。')
    const relations = outgoing(row, base, values, before)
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
const exportRows = computed(() =>
  checked.value.length ? scope.value.filter((a) => checked.value.includes(a.code)) : list.value,
)
const hasDiagram = computed(() => hasFlow(form.value.flow) || drawing.value)
const processProperties = computed(() => {
  const a = active.value
  if (!a || !process) return []
  const parent = index.value.parent.get(a)
  const attrs = original.value ?? a.attributes
  return [['编码', a.code], ['层级', a.type === 'DOMAIN' ? 'L1' : attrs.level],
    ['上级', parent?.name], ['所属领域', attrs.domainName],
    ...fields.value.filter(f => !['level', 'parentCode', 'processKind'].includes(f.key)).map(f => [f.label, attrs[f.key]])]
    .filter(([, value]) => value != null && value !== '')
})
const showForm = computed(() => !inline.value && !!active.value && ['CAPABILITY', 'PRODUCT'].includes(kind))

// 业务对象专用模块复用的数据维护入口：新增、编辑/申请退役与模板新建继续走既有
// draft → 评审流程，避免另写一套写入逻辑。
defineExpose({
  createBusinessObject: () => create(undefined, kind),
  editBusinessObject: (asset: Asset) => { void open(asset, 'detail') },
  retireBusinessObject: (asset: Asset) => {
    void open(asset, 'detail')
    retire.value = true
  },
  openTemplates: () => { templates.value = true },
  exportBusinessObjects: () => exportList(),
})
</script>
<template>
  <div v-if="market" class="tabs">
    <button
      v-for="m in all.some(a=>!markets.includes(String(a.attributes.marketClass))) ? [...markets, '未分类'] : markets"
      :key="m"
      :aria-pressed="category === m"
      @click="
        category = m;
        checked = []
        open()
      "
    >
      {{ m === '未分类' ? m : m + '分类' }}
    </button>
  </div>
  <div v-if="!hideToolbar" class="button-row">
    <div v-if="overviewItems.length" class="model-overview" aria-live="polite">
      <template v-for="(item, index) in overviewItems" :key="item.label">
        <span v-if="index" class="mo-sep" aria-hidden="true">·</span>
        <span><b>{{ item.count }}</b> {{ item.label }}</span>
      </template>
    </div>
    <template v-if="editor && (!market || category !== '未分类')"
      ><button v-for="t in types" :key="t" class="button primary" @click="create(undefined, t)">
        新增{{ label(t) }}
      </button>
      <button class="button" @click="templates = true">从模板新建</button
      ><RouterLink class="button" to="/imports">导入清单</RouterLink>
    </template>
    <button
      v-if="market && editor && checked.length"
      class="button"
      @click="
        batchOpen = true;
        batchScope = ''
        batchResults = []
      "
    >
      批量调整范围 · {{ checked.length }}
    </button>
    <span v-if="fetchingList" role="status">正在读取完整流程属性…</span>
    <button class="button" :disabled="fetchingList || !exportRows.length" @click="exportList">
      导出{{ checked.length ? '选中' : '筛选' }}清单 · {{ exportRows.length }}
    </button>
    <button v-if="['CAPABILITY', 'DOMAIN'].includes(kind)" class="button" @click="chart = !chart">
      {{ chart ? '收起图谱' : label(kind) + '图谱' }}
    </button>
  </div>
  <details v-if="affected.length" class="feedback warning">
    <summary>{{ affected.length }} 条领域关联更新晚于能力，请评估影响</summary>
    <p v-for="{ a, d } in affected" :key="a.code + d.code">
      <button class="link" @click="open(a)">{{ a.name }}</button> · {{ d.name }} v{{ d.version }}
    </p>
  </details>
  <Chart v-if="chart" :option="network" height="460px" />
  <p v-if="failure && !dialog" class="inline-error" role="alert">{{ failure }}</p>
  <RouterLink v-if="partial && !busy" class="link" :to="{ path: '/modeling', query: { draft: partial } }"
    >草稿已创建，更新未确认，请核对草稿</RouterLink
  >
  <div class="layout business-layout">
    <DirectoryTree
      class="tree-panel"
      :title="treeDirTitle"
      :rows="hierarchyRows"
      :groups="objectTopicGroups"
      :collapse-groups-by-default="hideToolbar"
      :total="hierarchyRows.length"
      :selected-id="dirSelectedId"
      :editor="editor"
      :historical="historical"
      :meta="dirMeta"
      :can-add="canAdd"
      :can-drag="treeCanDrag"
      :hint="hideToolbar ? '' : treeDirHint"
      :add-label="'新增下级' + label(kind)"
      :empty-text="'当前暂无' + label(kind) + '目录数据。'"
      search-placeholder="查找名称或编码"
      @select="open"
      @open-detail="open($event, 'detail')"
      @add-child="create"
      @inline-edit="locate($event, true)"
      @retire="beginRetire"
      @locate="locate"
      @drop="onTreeDrop"
    />
    <div class="main panel details-pane">
      <div v-if="selected?.type === 'PRODUCT_CATEGORY' && !active" class="button-row">
        <b>{{ selected.name }}</b><span class="muted">{{ selected.attributes.productTier }} · 导入分类（只读）</span>
      </div>
      <div v-if="active && !inline" class="button-row">
        <b>{{ active.name }} · v{{ active.version }}</b>
        <span v-if="kind === 'CAPABILITY' && capabilityLevelOf(active)" class="level-badge" :class="levelClass(capabilityLevelOf(active))">
          {{ capabilityLevelOf(active) }} · {{ CAPABILITY_LEVEL_NAMES[capabilityLevelOf(active)] || '业务能力' }}
        </span>
        <RouterLink v-if="objectGroup && !historical" class="link" :to="businessTarget(active)">进入业务对象模型</RouterLink>
        <button class="link" @click="dialog = true">完整属性与关联</button
        ><RouterLink class="link" :to="{ path: '/governance', query: { tab: 'baselines', asset: active.id } }"
          >追溯基线</RouterLink
        >
        <button
          v-if="editable && ((process && active.type === 'PROCESS' && hasDiagram) || showForm || relations)"
          class="button primary"
          :disabled="busy || detailPending"
          @click="save"
        >
          保存草稿并进入评审
        </button>
      </div>
      <template v-if="process && active && !inline">
        <p v-if="sourceLoading">加载流程图…</p>
        <BpmnEditor v-else-if="hasDiagram" :key="active.id" v-model="form" :catalog="graph.nodes" :readonly="!editor" :disabled="busy" />
        <section v-else class="panel process-properties">
          <div class="panel-heading">
            <h3>{{ active.type === 'DOMAIN' ? '领域属性' : '流程属性' }}</h3>
            <button v-if="active.type === 'PROCESS' && editor && !historical && !failure" class="link" @click="drawing = true">绘制流程图</button>
          </div>
          <table><tbody><tr v-for="([key, value], i) in processProperties" :key="i">
            <th scope="row">{{ key }}</th><td>{{ text(value) }}</td>
          </tr></tbody></table>
        </section>
      </template>
      <BusinessRelations
        v-if="entity && relations"
        :key="active?.code"
        v-model="form"
        :graph="graph"
        :current="active"
        :editor="editable"
        @select="open($event)"
      />
      <template v-else>
        <section v-if="showForm" class="panel padded">
          <FieldEditor v-model="form" :fields="fields" :suggestions="suggestions" :disabled="!editor" />
          <BusinessAssembly
            v-if="kind === 'PRODUCT'"
            :key="active?.code"
            v-model="form"
            :products="all"
            :current="active!"
            :editor="editor"
          />
          <template v-else
            ><h3>关联需求</h3>
            <RouterLink
              v-for="a in related.filter((a) => a.type === 'HIGH_REQUIREMENT')"
              :key="a.id"
              class="link"
              :to="{ path: '/business', query: { tab: 'requirements', asset: a.id } }"
              >{{ a.name }}</RouterLink
            >
            <p v-if="!related.some((a) => a.type === 'HIGH_REQUIREMENT')" class="muted">未找到直接关联需求</p></template
          >
        </section>
        <section class="panel">
          <div class="filter">
            <input v-model="filter" type="search" placeholder="筛选名称、编码、属性" aria-label="筛选表格" /><span
              >{{ list.length }} 项</span
            >
          </div>
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>操作</th>
                  <th
                    v-for="col in [{ key: 'code', label: '编码' }, { key: 'name', label: '名称' }, ...columns]"
                    :key="col.key"
                  >
                    <button
                      class="link"
                      @click="
                        reverse = sort === col.key && !reverse;
                        sort = col.key
                      "
                    >
                      {{ col.label }}{{ sort === col.key ? (reverse ? ' ↓' : ' ↑') : '' }}
                    </button>
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="a in visibleList"
                  :key="a.id"
                  class="clickable-row"
                  @click="open(a, 'detail')"
                >
                  <td @click.stop>
                    <input
                      v-if="market"
                      type="checkbox"
                      v-model="checked"
                      :value="a.code"
                      :aria-label="'选择' + a.name"
                    />
                    <template v-if="inline && active === a"
                      ><button class="link" :disabled="busy || detailPending" @click="save">存草稿</button
                      ><button class="link" @click="open(selected)">取消</button></template
                    >
                    <button v-else-if="editor" class="link" @click="open(a, 'row')">编辑</button
                    ><button v-else class="link" @click="open(a, 'detail')">详情</button>
                  </td>
                  <td>{{ a.code }}</td>
                  <td>
                    <input v-if="inline && active === a" v-model="name" @click.stop aria-label="名称" /><button
                      v-else
                      class="link"
                    >
                      {{ a.name }}
                    </button>
                  </td>
                  <td v-for="c in columns" :key="c.key">
                    <template
                      v-if="
                        inline && active === a && !detailPending && !['parentName', 'parentCode', 'productTier', 'level'].includes(c.key)
                      "
                      ><select v-if="c.options" v-model="form[c.key]" @click.stop :aria-label="c.label">
                        <option v-for="v in c.options" :key="v">{{ v }}</option></select
                      ><input
                        v-else-if="c.kind === 'boolean'"
                        type="checkbox"
                        v-model="form[c.key]"
                        @click.stop
                        :aria-label="c.label" /><input
                        v-else
                        v-model="form[c.key]"
                        :aria-label="c.label"
                        @click.stop /></template
                    ><span
                      v-else-if="kind === 'CAPABILITY' && c.key === 'level' && capabilityLevelOf(a)"
                      class="level-badge"
                      :class="levelClass(capabilityLevelOf(a))"
                      >{{ capabilityLevelOf(a) }}</span
                    ><template v-else>{{ text(displayAttributes(a)[c.key]) }}</template>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <Pagination
            v-if="!hidePagination"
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
      </template>
    </div>
  </div>
  <el-drawer v-model="dialog" :title="(active ? editable ? '查看与变更' : '查看' : '新增') + label(type)" size="min(680px,95vw)">
    <div class="main">
      <label class="field">编码<input v-model.trim="code" :disabled="!!active || !editable" /></label
      ><label class="field">名称<input v-model="name" :disabled="!editable" /></label>
      <p v-if="sourceLoading" role="status">正在读取流程详情…</p>
      <FieldEditor v-else-if="!detailPending" v-model="form" :fields="fields" :suggestions="suggestions" :disabled="!editable" />
      <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
      <RouterLink v-if="partial && !busy" class="link" :to="{ path: '/modeling', query: { draft: partial } }"
        >草稿已创建，更新未确认，请核对草稿</RouterLink
      >
      <div v-if="editable" class="button-row">
        <button class="button primary" :disabled="!code || !name.trim() || busy || detailPending" @click="save">
          保存草稿并进入评审</button
        ><button v-if="active" class="button" @click="retire = !retire">申请退役</button>
      </div>
      <Operations v-if="retire && active && editable" collection="retirements" :context="{ assetId: active.id }" />
      <template v-if="active"
        ><h3>关联与变更影响 · {{ related.length }}</h3>
        <div v-for="a in related" :key="a.id">
          <RouterLink
            v-if="businessTabs[a.type] && !historical"
            class="link"
            :to="businessTarget(a)"
            >{{ label(a.type) }} · {{ a.name }}</RouterLink
          ><span v-else>{{ label(a.type) }} · {{ a.name }}</span>
        </div>
        <details>
          <summary>基线原始属性</summary>
          <RecordData v-if="original" :value="original" />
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
    <button class="button primary" :disabled="busy || !batchScope.trim() || !!batchResults.length" @click="batchEdit">
      为 {{ checked.length }} 项分别创建评审草稿
    </button>
    <p v-for="r in batchResults" :key="r.code">
      <RouterLink v-if="r.id && !busy" class="link" :to="{ path: '/modeling', query: { draft: r.id } }"
        >{{ r.code }} · 进入评审</RouterLink
      ><span v-else>{{ r.code }} · {{ r.error || '草稿已创建' }}</span>
    </p>
    <p v-if="batchResults.some((r) => r.error)" role="alert">
      已停止，剩余 {{ checked.length - batchResults.length }} 项未处理。
    </p>
  </el-dialog>
  <el-dialog v-model="templates" title="选择已发布模板" width="min(960px,95vw)"
    ><BusinessLibrary v-if="templates" :graph="graph" :editor="editor" :scenario="false" :picker="types"
  /></el-dialog>
</template>
<style scoped>
.layout {
  display: grid;
  grid-template-columns: clamp(310px, 30%, 450px) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}
.tree-panel {
  position: sticky;
  top: 72px;
  max-height: calc(100dvh - 84px);
  min-height: 0;
}
.level-badge {
  flex: none;
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  border-radius: 6px;
  font-size: 11.5px;
  font-weight: 700;
  letter-spacing: 0.02em;
  white-space: nowrap;
}
.main {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
}
.process-properties th { width: 110px; text-align: left; }
.process-properties td { white-space: pre-wrap; overflow-wrap: anywhere; }
.virtual .branch { box-sizing: border-box; height: var(--row-height); }
.virtual .node span { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; line-height: 18px; overflow: hidden; }
.virtual .node small { line-height: 16px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.tree { padding: 12px; min-height: 0; }
.tree-scroll {
  position: relative;
  overflow-anchor: none;
  scrollbar-gutter: stable;
  overflow: auto;
  margin-top: 6px;
}
.details-pane {
  gap: 0;
  align-content: start;
  overflow-wrap: anywhere;
}
.details-pane > .button-row {
  padding: 12px 16px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
}
.details-pane > .panel { border: 0; border-radius: 0; }
.details-pane > .panel + .panel { border-top: 1px solid var(--line); }
@media (min-width: 861px) {
  .business-layout {
    flex: 1 0 auto;
    align-items: stretch;
    scroll-margin-top: 72px;
  }
  .tree-content {
    position: sticky;
    top: 72px;
    max-height: calc(100dvh - 96px);
  }
  .tree-scroll { contain: size; flex: 1; min-height: 12rem; }
  .details-pane > .button-row {
    position: sticky;
    top: 60px;
    z-index: 3;
  }
}
.tree-content {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}
.tree-content > .button-row {
  margin: 10px 0;
}
.branch {
  display: flex;
  gap: 5px;
  align-items: center;
  padding: 7px 3px 7px calc(var(--indent) + 3px);
  position: relative;
  border-radius: 6px;
}
.branch::before {
  content: ''; position: absolute; inset: 0 auto 0 4px; width: var(--indent);
  background: repeating-linear-gradient(to right,transparent 0 6px,#d8dee6 6px 7px,transparent 7px 20px);
}
.branch:not(.root)::after {
  content: ''; position:absolute; left:calc(var(--indent) - 10px); width:12px; border-top:1px solid #d8dee6;
}
.branch:hover { background: #f7f8fa; }
.branch.picked { background: var(--selected-surface); box-shadow: inset 3px 0 var(--action); }
.fold { flex:none; gap: 3px; }
@media (prefers-reduced-motion: no-preference) {
  .fold svg:first-child { transition: transform 180ms ease; }
  .branch.slide-enter-from, .branch.slide-leave-to { padding-block: 0; }
}
.fold[aria-expanded=true] svg:first-child { transform: rotate(90deg); }
.leaf-icon { color:var(--muted); margin-left:19px; flex:none; }
.node-action { flex:none; justify-content:center; width:23px; height:28px; }
.node-action:hover { background:white; border-radius:4px; }
.node-menu { position:fixed; inset:auto; margin:0; padding:5px; width:210px; max-width:94vw; max-height:calc(100dvh - 16px); border:1px solid var(--line); border-radius:9px; box-shadow:0 6px 24px #19283826; background:white; color:var(--ink); }
.node-menu strong { display:block; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; font-size:13px; padding:8px 10px; border-bottom:1px solid var(--line); }
.node-menu :is(button,a) { display:block; width:100%; padding:9px 10px; background:none; border:0; font:inherit; font-size:14px; text-align:left; color:inherit; border-radius:5px; }
.node-menu :is(button,a):is(:hover,:focus-visible) { background:var(--selected-surface); color:var(--action); text-decoration:none; }
.node-menu .retire, .picked .node { color:var(--action); }
.root .node { font-weight:650; font-size:14px; }
.node {
  display:block;
  color:var(--ink);
  min-width:0;
  text-align: left;
  flex: 1;
  overflow-wrap: anywhere;
}
.node mark { background: #ffe45c; color: #342600; border-radius: 2px; }
.node small {
  display: block;
  color: var(--muted);
  font-weight: 400;
}
.table-scroll {
  max-height: 62vh;
  overflow: auto;
}
td input:not([type='checkbox']) {
  width: 145px;
}
td {
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
th:first-child,
td:first-child {
  position: sticky;
  left: 0;
  background: var(--surface);
  z-index: 1;
}
input[type='checkbox'] {
  width: auto;
}
summary {
  cursor: pointer;
}
@media (max-width: 860px) {
  .layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .tree-panel {
    position: static;
    max-height: 300px;
  }
  .tree {
    max-height: 280px;
  }
}
</style>
