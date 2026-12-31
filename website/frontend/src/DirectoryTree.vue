<script lang="ts">
import type { Asset } from './api'

export interface DirRow {
  a: Asset
  depth: number
  count: number
  end: number
}

export interface DirGroup {
  key: string
  label: string
  items: Asset[]
}

export interface DirMeta {
  level?: string
  tag?: string
  extra?: string
  code?: string
  /** 待处理的校验提示数量（仅用于提醒，不参与搜索/排序）。 */
  warning?: number
}
</script>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref, shallowRef, watch } from 'vue'
import { ChevronRight, Ellipsis, FileText, Folder, FolderOpen, Plus, Search, TriangleAlert } from 'lucide-vue-next'
import { levelClass } from './levels'

const props = withDefaults(
  defineProps<{
    rows?: DirRow[]
    groups?: DirGroup[]
    selectedId?: string
    editor?: boolean
    historical?: boolean
    title: string
    emptyText?: string
    searchPlaceholder?: string
    addLabel?: string
    total?: number
    virtualThreshold?: number
    meta?: (a: Asset) => DirMeta
    canAdd?: (a: Asset) => boolean
    canDrag?: (a: Asset) => boolean
    readonly?: (a: Asset) => boolean
    contextMenu?: boolean
    expandOnly?: (a: Asset) => boolean
    searchText?: (a: Asset) => string
    swapKey?: string | number
  }>(),
  {
    rows: () => [],
    selectedId: '',
    editor: false,
    historical: false,
    emptyText: '当前暂无节点数据。',
    searchPlaceholder: '查找名称或编码',
    addLabel: '新增下级',
    virtualThreshold: 80,
    contextMenu: true,
    expandOnly: undefined,
    swapKey: '',
  },
)

const emit = defineEmits<{
  select: [a: Asset]
  'open-detail': [a: Asset]
  'add-child': [a: Asset]
  'inline-edit': [a: Asset]
  retire: [a: Asset]
  locate: [a: Asset]
  drop: [payload: { item: Asset; parent?: Asset }]
}>()

const ROW_HEIGHT = 64
const BUFFER = 6

const rowKey = (a: Asset) => String(a.id)
const metaOf = (a: Asset): DirMeta => (props.meta ? props.meta(a) : { code: a.code })
const canAdd = (a: Asset) => (props.canAdd ? props.canAdd(a) : false)
const canDrag = (a: Asset) => !!props.canDrag && props.canDrag(a)
const readOnly = (a: Asset) => (props.readonly ? props.readonly(a) : false)
const isGrouped = computed(() => !!props.groups)
const reduced = () => typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches

const total = computed(() => {
  if (props.total != null) return props.total
  if (props.groups) return props.groups.reduce((n, g) => n + g.items.length, 0)
  return (props.rows || []).length
})

/* ---------- 搜索与折叠 ---------- */
const query = ref('')
const term = computed(() => query.value.trim().toLowerCase())
const collapsed = ref(new Set<string>())
const searchCollapsed = ref(new Set<string>())
// 搜索时的折叠状态独立保存，清空关键词后恢复普通浏览状态。
const folds = computed(() => (term.value ? searchCollapsed.value : collapsed.value))

function matchAsset(a: Asset, keyword: string) {
  if (a.name.toLowerCase().includes(keyword)) return true
  const code = metaOf(a).code ?? a.code ?? ''
  if (String(code).toLowerCase().includes(keyword)) return true
  return Boolean(props.searchText?.(a).toLowerCase().includes(keyword))
}

const flat = computed(() => {
  const source = props.rows || []
  const keyword = term.value
  if (!keyword) return { rows: source, matched: 0, matchedKeys: new Set<string>() }
  const result: DirRow[] = []
  const matchedKeys = new Set<string>()
  let matched = 0
  let hit = source.length
  // 逆序扫描：命中行及其祖先保留，其余节点剔除。
  for (let i = source.length - 1; i >= 0; i--) {
    const row = source[i]
    if (matchAsset(row.a, keyword)) {
      hit = i
      matched++
      matchedKeys.add(rowKey(row.a))
    }
    // 叶子节点没有后代，部分调用方按惯例把 end 留为 0；搜索时按单行子树处理，
    // 否则命中的三级/末级节点会被当作“不在命中子树内”而丢掉。
    const subtreeEnd = row.end > i ? row.end : i + 1
    if (hit < subtreeEnd) result.push({ ...row, count: 0, end: 0 })
  }
  result.reverse()
  // 按保留后的子树重算直接下级数与子树终点，折叠只作用于当前筛选结果。
  const parents: number[] = []
  for (let i = 0; i < result.length; i++) {
    const row = result[i]
    while (parents.length > row.depth) result[parents.pop()!].end = i
    if (parents.length) result[parents[parents.length - 1]].count++
    parents.push(i)
  }
  for (const i of parents) result[i].end = result.length
  return { rows: result, matched, matchedKeys }
})

const visibleRows = computed(() => {
  const source = flat.value.rows
  const set = folds.value
  if (!set.size) return source
  const result: DirRow[] = []
  for (let i = 0; i < source.length; ) {
    const row = source[i]
    result.push(row)
    i = row.count && set.has(rowKey(row.a)) ? row.end : i + 1
  }
  return result
})
const hasCollapsedDirectory = computed(() =>
  flat.value.rows.some((row) => row.count > 0 && folds.value.has(rowKey(row.a))))
const hasExpandableDirectory = computed(() => (props.rows || []).some((row) => row.count > 0))
const allToggleLabel = computed(() => (hasCollapsedDirectory.value ? '全部展开' : '全部折叠'))
function toggleAll() {
  if (hasCollapsedDirectory.value) expandAll()
  else collapseAll()
}

const filteredGroups = computed(() => {
  const keyword = term.value
  return (props.groups || [])
    .map((g) => ({ ...g, items: keyword ? g.items.filter((a) => matchAsset(a, keyword)) : g.items }))
    .filter((g) => g.items.length > 0)
})

const matchedCount = computed(() => {
  if (!term.value) return total.value
  if (isGrouped.value) return filteredGroups.value.reduce((n, g) => n + g.items.length, 0)
  return flat.value.matched
})
const statusText = computed(() =>
  matchedCount.value > 0
    ? `筛选结果 ${matchedCount.value} 个节点 / 全部 ${total.value} 个`
    : `未找到匹配「${query.value.trim()}」的分类`,
)

type Line = { kind: 'group'; key: string; label: string } | { kind: 'row'; key: string; row: DirRow }

const lines = computed<Line[]>(() => {
  if (isGrouped.value) {
    const out: Line[] = []
    for (const g of filteredGroups.value) {
      out.push({ kind: 'group', key: 'g:' + g.key, label: g.label })
      for (const a of g.items) out.push({ kind: 'row', key: 'r:' + rowKey(a), row: { a, depth: 0, count: 0, end: 0 } })
    }
    return out
  }
  return visibleRows.value.map((row) => ({ kind: 'row', key: 'r:' + rowKey(row.a), row }))
})

const keyRows = computed(() => lines.value.filter((l): l is Line & { kind: 'row' } => l.kind === 'row').map((l) => l.row))

/* ---------- 虚拟滚动 ---------- */
const viewport = ref<HTMLElement>()
const directory = ref<HTMLElement>()
const first = ref(0)
const capacity = ref(12)
const virtual = computed(() => !isGrouped.value && (props.rows || []).length > props.virtualThreshold)
const animateRows = ref(false)
let animTimer: ReturnType<typeof setTimeout> | undefined

function updateWindow() {
  const el = viewport.value
  if (!el || !virtual.value) return
  const offset = Math.max(0, el.scrollTop - (directory.value?.offsetTop || 0))
  first.value = Math.floor(offset / ROW_HEIGHT / BUFFER) * BUFFER
  capacity.value = Math.ceil(el.clientHeight / ROW_HEIGHT) + 1
}
function onScroll() {
  if (virtual.value) updateWindow()
}
watch(
  viewport,
  (el, _, cleanup) => {
    if (!el || typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(updateWindow)
    observer.observe(el)
    cleanup(() => observer.disconnect())
  },
  { flush: 'post' },
)

const windows = computed(() => {
  const source = lines.value
  if (!virtual.value) return { items: source, style: { '--row-height': `${ROW_HEIGHT}px` } as Record<string, string> }
  const count = source.length
  const start = Math.max(0, Math.min(first.value, Math.max(0, count - capacity.value)) - BUFFER)
  const items = source.slice(start, start + capacity.value + 3 * BUFFER)
  return {
    items,
    style: {
      '--row-height': `${ROW_HEIGHT}px`,
      paddingTop: `${start * ROW_HEIGHT}px`,
      paddingBottom: `${Math.max(0, count - start - items.length) * ROW_HEIGHT}px`,
    } as Record<string, string>,
  }
})

function armAnimation() {
  if (animTimer) clearTimeout(animTimer)
  animateRows.value = !reduced() && !virtual.value
  if (animateRows.value) {
    animTimer = setTimeout(() => {
      animateRows.value = false
      animTimer = undefined
    }, 320)
  }
}

let skipTermAnim = false
watch(term, () => {
  searchCollapsed.value.clear()
  first.value = 0
  if (viewport.value) viewport.value.scrollTop = 0
  updateWindow()
  const skip = skipTermAnim
  skipTermAnim = false
  if (!skip) armAnimation()
})
watch(() => props.swapKey, () => {
  if (!props.swapKey) return
  query.value = ''
  collapsed.value = new Set((props.rows || []).filter((row) => row.count > 0).map((row) => rowKey(row.a)))
  searchCollapsed.value = new Set()
  first.value = 0
  if (viewport.value) viewport.value.scrollTop = 0
  void nextTick(() => updateWindow())
})

async function toggle(a?: Asset, expand = false) {
  const before = lines.value.length
  const key = a ? rowKey(a) : ''
  if (!a) {
    const state = term.value ? searchCollapsed : collapsed
    const source = isGrouped.value ? [] : flat.value.rows
    if (expand) state.value = new Set()
    else {
      // 整体折叠：收起所有含下级的节点；若当前选中了某个节点，仅保留其祖先链展开，其余全部折叠。
      const next = new Set(source.filter((r) => r.count).map((r) => rowKey(r.a)))
      const selectedKey = props.selectedId
      const idx = selectedKey ? source.findIndex((r) => rowKey(r.a) === selectedKey) : -1
      if (idx >= 0) {
        let depth = source[idx].depth
        for (let j = idx - 1; j >= 0 && depth > 0; j--) {
          const row = source[j]
          if (row.depth < depth) {
            depth = row.depth
            next.delete(rowKey(row.a))
          }
        }
      }
      state.value = next
    }
  } else if (folds.value.has(key)) folds.value.delete(key)
  else folds.value.add(key)
  const changes = lines.value.length - before
  if (!changes) return
  armAnimation()
  await nextTick()
  if (virtual.value) {
    updateWindow()
    if (!reduced() && directory.value) {
      const source = visibleRows.value
      const anchor = a ? source.findIndex((r) => rowKey(r.a) === key) : -1
      const from = a ? anchor + 1 : 0
      const affected = new Set(source.slice(from, from + Math.abs(changes)).map((r) => rowKey(r.a)))
      for (const el of Array.from(directory.value.children) as HTMLElement[]) {
        if (!affected.has(el.dataset.id || '')) continue
        el.animate(
          [
            { opacity: 0.25, transform: `translateY(${changes > 0 ? -10 : 10}px)` },
            { opacity: 1, transform: 'translateY(0)' },
          ],
          { duration: 180, easing: 'cubic-bezier(0.2, 0.75, 0.25, 1)' },
        )
      }
    }
  }
}
function expandAll() {
  void toggle(undefined, true)
}
function collapseAll() {
  void toggle(undefined, false)
}
function collapseDepth(depth: number) {
  collapsed.value = new Set((props.rows || [])
    .filter((row) => row.depth === depth && row.count > 0)
    .map((row) => rowKey(row.a)))
  searchCollapsed.value = new Set()
  first.value = 0
  if (viewport.value) viewport.value.scrollTop = 0
  void nextTick(() => updateWindow())
}

/* ---------- 定位与滚动 ---------- */
function rowElement(key: string): HTMLElement | null {
  const root = directory.value
  if (!root) return null
  for (const el of Array.from(root.querySelectorAll<HTMLElement>('[data-id]'))) {
    if (el.dataset.id === key) return el
  }
  return null
}
function assetById(id: string): Asset | undefined {
  const hit = (props.rows || []).find((r) => rowKey(r.a) === id)
  if (hit) return hit.a
  for (const g of props.groups || []) {
    const a = g.items.find((x) => rowKey(x) === id)
    if (a) return a
  }
  return undefined
}
function scrollToKey(key: string, behavior: ScrollBehavior): boolean {
  if (virtual.value) {
    const scroller = viewport.value
    const idx = visibleRows.value.findIndex((r) => rowKey(r.a) === key)
    if (!scroller || idx < 0) return false
    const top = (directory.value?.offsetTop || 0) + idx * ROW_HEIGHT
    const viewTop = scroller.scrollTop
    const viewH = scroller.clientHeight
    if (top >= viewTop && top + ROW_HEIGHT <= viewTop + viewH) return false
    scroller.scrollTo({ top: Math.max(0, top - Math.min(ROW_HEIGHT * 2, viewH / 3)), behavior })
    updateWindow()
    return true
  }
  const el = rowElement(key)
  const scroller = viewport.value
  if (!el || !scroller) return false
  const er = el.getBoundingClientRect()
  const sr = scroller.getBoundingClientRect()
  if (er.top >= sr.top && er.bottom <= sr.bottom) return false
  el.scrollIntoView({ block: 'nearest', behavior })
  return true
}
function pulseRow(key: string) {
  const el = rowElement(key)
  if (!el || reduced()) return
  el.animate(
    [
      { backgroundColor: 'rgba(255, 224, 224, 0.95)', boxShadow: 'inset 0 0 0 1.5px rgba(192, 0, 0, 0.35)' },
      { backgroundColor: 'rgba(255, 224, 224, 0)', boxShadow: 'inset 0 0 0 1.5px rgba(192, 0, 0, 0)' },
    ],
    { duration: 900, easing: 'ease-out' },
  )
}

async function reveal(a?: Asset) {
  const key = a ? rowKey(a) : props.selectedId
  if (!key) return
  const source = isGrouped.value ? [] : props.rows || []
  const idx = source.findIndex((r) => rowKey(r.a) === key)
  let changed = false
  let cleared = false
  if (idx >= 0) {
    if (term.value && !flat.value.matchedKeys.has(key)) {
      skipTermAnim = true
      query.value = ''
      cleared = true
      changed = true
    }
    const set = folds.value
    let depth = source[idx].depth
    for (let j = idx - 1; j >= 0 && depth > 0; j--) {
      const row = source[j]
      if (row.depth < depth) {
        depth = row.depth
        if (set.delete(rowKey(row.a))) changed = true
      }
    }
  }
  if (changed && !cleared) armAnimation()
  await nextTick()
  if (virtual.value) {
    updateWindow()
    await nextTick()
  }
  const behavior: ScrollBehavior = reduced() ? 'auto' : 'smooth'
  const scrolled = scrollToKey(key, behavior)
  if (scrolled || changed) {
    let tries = 0
    const attempt = () => {
      if (rowElement(key)) pulseRow(key)
      else if (tries++ < 45) requestAnimationFrame(attempt)
    }
    requestAnimationFrame(attempt)
  }
}

watch(
  () => props.selectedId,
  (id) => {
    if (!id) return
    const a = assetById(id)
    if (a) void reveal(a)
  },
)
watch(
  [() => props.rows, () => props.groups],
  () => {
    void nextTick(() => updateWindow())
  },
  { flush: 'post' },
)
onMounted(() => {
  void nextTick(() => {
    updateWindow()
    if (props.selectedId) scrollToKey(props.selectedId, reduced() ? 'auto' : 'smooth')
  })
})
function clearSearch() { query.value = '' }
function activateRow(a: Asset) {
  if (props.expandOnly?.(a)) {
    toggle(a)
    return
  }
  emit('select', a)
}
defineExpose({ reveal, collapseAll, clearSearch, collapseDepth })

/* ---------- 高亮与样式辅助 ---------- */
function highlight(value: unknown): string[] {
  const source = String(value ?? '')
  const keyword = term.value
  if (!keyword) return [source]
  const lower = source.toLowerCase()
  if (!lower.includes(keyword)) return [source]
  const parts: string[] = []
  let offset = 0
  let pos = lower.indexOf(keyword)
  while (pos >= 0) {
    parts.push(source.slice(offset, pos), source.slice(pos, pos + keyword.length))
    offset = pos + keyword.length
    pos = lower.indexOf(keyword, offset)
  }
  parts.push(source.slice(offset))
  return parts
}

/* ---------- 键盘与焦点 ---------- */
const tabStopKey = computed(() => {
  const items = windows.value.items
  const sel = props.selectedId
  if (sel && items.some((l) => l.kind === 'row' && rowKey(l.row.a) === sel)) return sel
  const firstRow = items.find((l) => l.kind === 'row')
  return firstRow && firstRow.kind === 'row' ? rowKey(firstRow.row.a) : ''
})
async function focusKey(key: string) {
  if (virtual.value) {
    const idx = visibleRows.value.findIndex((r) => rowKey(r.a) === key)
    if (idx < 0) return
    const scroller = viewport.value
    const top = (directory.value?.offsetTop || 0) + idx * ROW_HEIGHT
    if (scroller) {
      const viewTop = scroller.scrollTop
      const viewH = scroller.clientHeight
      if (top < viewTop || top + ROW_HEIGHT > viewTop + viewH) {
        scroller.scrollTop = Math.max(0, top - ROW_HEIGHT)
        updateWindow()
      }
    }
    await nextTick()
    updateWindow()
    await nextTick()
  } else {
    await nextTick()
  }
  const el = rowElement(key)
  if (!el) return
  el.focus({ preventScroll: true })
  if (!virtual.value) el.scrollIntoView({ block: 'nearest' })
}
function onRowKeydown(event: KeyboardEvent) {
  if (event.target !== event.currentTarget) return
  const el = event.currentTarget as HTMLElement
  const key = el.dataset.id || ''
  const source = keyRows.value
  const i = source.findIndex((r) => rowKey(r.a) === key)
  if (i < 0) return
  const row = source[i]
  const k = event.key
  if (k === 'Enter' || k === ' ') {
    event.preventDefault()
    if (props.expandOnly?.(row.a)) void toggle(row.a)
    else emit('select', row.a)
    return
  }
  if (k === 'ArrowDown' || k === 'ArrowUp' || k === 'Home' || k === 'End') {
    event.preventDefault()
    const next =
      k === 'Home' ? source[0] : k === 'End' ? source[source.length - 1] : source[i + (k === 'ArrowDown' ? 1 : -1)]
    if (!next) return
    emit('select', next.a)
    void focusKey(rowKey(next.a))
    return
  }
  if (k === 'ArrowRight') {
    if (!row.count) return
    event.preventDefault()
    if (folds.value.has(key)) {
      void toggle(row.a)
      void focusKey(key)
    } else {
      const next = source[i + 1]
      if (next && next.depth > row.depth) {
        emit('select', next.a)
        void focusKey(rowKey(next.a))
      }
    }
    return
  }
  if (k === 'ArrowLeft') {
    if (row.count && !folds.value.has(key)) {
      event.preventDefault()
      void toggle(row.a)
      void focusKey(key)
      return
    }
    if (row.depth === 0) return
    let j = i - 1
    while (j >= 0 && source[j].depth >= row.depth) j--
    if (j >= 0) {
      event.preventDefault()
      emit('select', source[j].a)
      void focusKey(rowKey(source[j].a))
    }
  }
}

/* ---------- 右键 / 更多菜单 ---------- */
const popup = ref<HTMLElement>()
const target = shallowRef<Asset>()
const hasChildren = ref(false)
async function context(event: MouseEvent | KeyboardEvent, a: Asset, count: number) {
  if (!props.contextMenu) return
  const current = event.currentTarget as HTMLElement | null
  const anchor = current?.getBoundingClientRect() || (event.target as HTMLElement | null)?.getBoundingClientRect()
  target.value = a
  hasChildren.value = count > 0
  await nextTick()
  const menu = popup.value
  if (!menu || !anchor) return
  if (!menu.matches(':popover-open')) menu.showPopover()
  const w = menu.offsetWidth
  const h = menu.offsetHeight
  const pointer = event instanceof MouseEvent && event.type === 'contextmenu'
  const left = pointer ? event.clientX : event instanceof MouseEvent ? anchor.right - w : anchor.left + 28
  const top = pointer ? event.clientY : anchor.bottom + 2
  menu.style.left = `${Math.max(8, Math.min(left, window.innerWidth - w - 8))}px`
  menu.style.top = `${Math.max(8, Math.min(top, window.innerHeight - h - 8))}px`
  menu.querySelector<HTMLElement>('[role="menuitem"]')?.focus({ preventScroll: true })
}
function menuKey(event: KeyboardEvent) {
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return
  event.preventDefault()
  const items = Array.from(popup.value!.querySelectorAll<HTMLElement>('button:not(:disabled), a'))
  if (!items.length) return
  const active = document.activeElement as HTMLElement | null
  const i = active ? items.indexOf(active) : -1
  const next =
    event.key === 'Home'
      ? 0
      : event.key === 'End'
        ? items.length - 1
        : (i + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length
  items[next]?.focus()
}

/* ---------- 拖拽调整上级 ---------- */
const dragAsset = shallowRef<Asset>()
const draggingKey = ref('')
const dropKey = ref('')
function onDragStart(a: Asset, event: DragEvent) {
  if (!canDrag(a)) return
  dragAsset.value = a
  draggingKey.value = rowKey(a)
  dropKey.value = ''
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
    event.dataTransfer.setData('text/plain', a.code)
  }
}
function onDragEnd() {
  dragAsset.value = undefined
  draggingKey.value = ''
  dropKey.value = ''
}
function onDragOverRow(a: Asset) {
  if (!dragAsset.value) return
  const key = rowKey(a)
  if (key === draggingKey.value) return
  dropKey.value = key
}
function onDropRow(a: Asset) {
  const item = dragAsset.value
  dropKey.value = ''
  if (!item || rowKey(a) === rowKey(item)) return
  emit('drop', { item, parent: a })
}
function onDragOverTop() {
  if (!dragAsset.value) return
  dropKey.value = '__top__'
}
function onDropTop() {
  const item = dragAsset.value
  dropKey.value = ''
  if (!item) return
  emit('drop', { item, parent: undefined })
}
</script>

<template>
  <section class="panel dir-tree" :aria-label="title">
    <Transition name="model-view-swap" mode="out-in">
      <div :key="swapKey || 'default'" class="dir-swap-view">
    <div
      class="dir-head"
      :class="{ 'is-drop': dropKey === '__top__', 'is-dragging': !!dragAsset }"
      :title="editor ? '将节点拖到此处可移至顶层' : undefined"
      @dragover.prevent="onDragOverTop"
      @drop.prevent="onDropTop"
    >
      <div class="dir-head-line">
        <div class="dir-head-main">
          <span class="dir-title">{{ title }}</span>
          <span class="dir-count">{{ total }} 个节点</span>
        </div>
        <div class="dir-tools">
          <button v-if="hasExpandableDirectory" type="button" class="link dir-toggle-all" :title="allToggleLabel" :aria-label="allToggleLabel" @click="toggleAll">{{ allToggleLabel }}</button>
        </div>
      </div>
      <slot name="after-head" />
    </div>
    <label class="search dir-search">
      <Search :size="15" aria-hidden="true" />
      <input
        v-model="query"
        type="search"
        :placeholder="searchPlaceholder"
        :aria-label="searchPlaceholder"
        @keydown.esc="query = ''"
      />
    </label>
    <div v-if="term" class="dir-status">
      <Transition name="dir-fade" mode="out-in">
        <p v-if="term" key="result" class="dir-result" :class="{ 'is-empty': !matchedCount }" role="status">
          {{ statusText }}
        </p>
      </Transition>
    </div>
    <slot name="notice" />
    <div v-if="!total" class="dir-empty">{{ emptyText }}</div>
    <div v-else-if="term && !matchedCount" class="dir-empty">未找到匹配的分类。</div>
    <div v-else ref="viewport" class="dir-scroll" @scroll.passive="onScroll">
      <div
        ref="directory"
        class="dir-list"
        :class="{ 'is-virtual': virtual, 'is-grouped': isGrouped }"
        :style="windows.style"
        role="tree"
        :aria-label="title"
      >
        <!-- 虚拟滚动窗口平移时禁用位移过渡：Vue 的 move 检测只认 moveClass 是否带 transform 过渡，不看 :css -->
        <TransitionGroup
          name="dir-fold"
          :css="animateRows"
          :move-class="virtual ? 'dir-fold-static' : 'dir-fold-move'"
        >
          <div
            v-for="item in windows.items"
            :key="item.key"
            :class="
              item.kind === 'group'
                ? 'tgroup'
                : [
                    'branch',
                    {
                      picked: rowKey(item.row.a) === selectedId,
                      root: !isGrouped && item.row.depth === 0,
                      flat: isGrouped,
                      'is-dragging': draggingKey === rowKey(item.row.a),
                      'is-drop-target': dropKey === rowKey(item.row.a) && draggingKey !== rowKey(item.row.a),
                    },
                  ]
            "
            :style="item.kind === 'row' ? { '--indent': Math.min(item.row.depth, 7) * 20 + 'px' } : undefined"
            :role="item.kind === 'group' ? 'presentation' : 'treeitem'"
            :aria-selected="item.kind === 'row' ? rowKey(item.row.a) === selectedId : undefined"
            :aria-expanded="item.kind === 'row' && item.row.count ? !folds.has(rowKey(item.row.a)) : undefined"
            :aria-level="item.kind === 'row' ? item.row.depth + 1 : undefined"
            :tabindex="item.kind === 'row' ? (tabStopKey === rowKey(item.row.a) ? 0 : -1) : undefined"
            :data-id="item.kind === 'row' ? item.row.a.id : undefined"
            :draggable="item.kind === 'row' && canDrag(item.row.a) ? 'true' : undefined"
            @click="item.kind === 'row' && activateRow(item.row.a)"
            @keydown="item.kind === 'row' && onRowKeydown($event)"
            @keydown.shift.f10.prevent="item.kind === 'row' && context($event, item.row.a, item.row.count)"
            @contextmenu.prevent="item.kind === 'row' && context($event, item.row.a, item.row.count)"
            @dragstart="item.kind === 'row' && onDragStart(item.row.a, $event)"
            @dragend="onDragEnd"
            @dragover.prevent="item.kind === 'row' && onDragOverRow(item.row.a)"
            @drop.prevent="item.kind === 'row' && onDropRow(item.row.a)"
          >
            <template v-if="item.kind === 'group'">{{ item.label }}<i aria-hidden="true"></i></template>
            <template v-else>
              <button
                v-if="item.row.count"
                type="button"
                class="link fold"
                tabindex="-1"
                :aria-label="(folds.has(rowKey(item.row.a)) ? '展开 ' : '折叠 ') + item.row.a.name"
                :aria-expanded="!folds.has(rowKey(item.row.a))"
                @click.stop="toggle(item.row.a)"
              >
                <ChevronRight :size="15" aria-hidden="true" />
                <component :is="folds.has(rowKey(item.row.a)) ? Folder : FolderOpen" :size="16" aria-hidden="true" />
              </button>
              <FileText v-else class="leaf-icon" :size="15" aria-hidden="true" />
              <button
                type="button"
                class="link node"
                tabindex="-1"
                :title="[item.row.a.name, metaOf(item.row.a).code || item.row.a.code].filter(Boolean).join(' · ')"
                @click.stop="activateRow(item.row.a)"
              >
                <span class="node-name">
                  <template v-for="(part, i) in highlight(item.row.a.name)" :key="i"
                    ><mark v-if="i % 2">{{ part }}</mark
                    ><template v-else>{{ part }}</template></template
                  >
                </span>
                <small class="node-sub">
                  <span
                    v-if="metaOf(item.row.a).level"
                    class="node-level"
                    :class="levelClass(metaOf(item.row.a).level)"
                    >{{ metaOf(item.row.a).level }}</span
                  >
                  <span
                    v-if="metaOf(item.row.a).warning"
                    class="node-warning"
                    :title="`源泳道图有 ${metaOf(item.row.a).warning} 张存在校验提示，点击活动查看、忽略或修改`"
                    :aria-label="`源泳道图有 ${metaOf(item.row.a).warning} 张存在校验提示`"
                  >
                    <TriangleAlert :size="11" aria-hidden="true" />{{ metaOf(item.row.a).warning }}
                  </span>
                  <template v-if="metaOf(item.row.a).tag">{{ metaOf(item.row.a).tag }}</template>
                  <template v-if="metaOf(item.row.a).extra">
                    <span v-if="metaOf(item.row.a).level || metaOf(item.row.a).tag" class="node-dot" aria-hidden="true"
                      >·</span
                    >
                    <span class="node-extra">{{ metaOf(item.row.a).extra }}</span>
                  </template>
                  <template v-if="metaOf(item.row.a).code">
                    <span
                      v-if="metaOf(item.row.a).level || metaOf(item.row.a).tag || metaOf(item.row.a).extra"
                      class="node-dot"
                      aria-hidden="true"
                      >·</span
                    >
                    <span class="node-code"
                      ><template v-for="(part, i) in highlight(metaOf(item.row.a).code)" :key="i"
                        ><mark v-if="i % 2">{{ part }}</mark
                        ><template v-else>{{ part }}</template></template
                      ></span
                    >
                  </template>
                </small>
              </button>
              <button
                v-if="canAdd(item.row.a)"
                type="button"
                class="link node-action"
                tabindex="-1"
                :aria-label="'新增下级 ' + item.row.a.name"
                title="新增下级"
                @click.stop="emit('add-child', item.row.a)"
              >
                <Plus :size="14" aria-hidden="true" />
              </button>
              <button
                type="button"
                class="link node-action"
                tabindex="-1"
                :aria-label="'更多操作 ' + item.row.a.name"
                title="更多操作"
                aria-haspopup="menu"
                @click.stop="context($event, item.row.a, item.row.count)"
              >
                <Ellipsis :size="16" aria-hidden="true" />
              </button>
            </template>
          </div>
        </TransitionGroup>
      </div>
    </div>
      </div>
    </Transition>

    <div
      ref="popup"
      popover="auto"
      class="node-menu"
      role="menu"
      aria-label="节点操作"
      @keydown="menuKey"
      @click="popup?.hidePopover()"
    >
      <template v-if="target">
        <strong>{{ target.name }}</strong>
        <button type="button" role="menuitem" @click="emit('locate', target)">定位到列表</button>
        <button v-if="hasChildren" type="button" role="menuitem" @click="toggle(target)">
          {{ folds.has(rowKey(target)) ? '展开下级' : '折叠下级' }}
        </button>
        <template v-if="!readOnly(target)">
          <button type="button" role="menuitem" @click="emit('open-detail', target)">查看属性与关联</button>
          <RouterLink role="menuitem" :to="{ path: '/governance', query: { tab: 'baselines', asset: target.id } }">
            追溯基线
          </RouterLink>
        </template>
        <template v-if="editor && !historical && !readOnly(target)">
          <button v-if="canAdd(target)" type="button" role="menuitem" @click="emit('add-child', target)">
            {{ addLabel }}
          </button>
          <button type="button" role="menuitem" @click="emit('inline-edit', target)">行内编辑</button>
          <button type="button" role="menuitem" class="retire" @click="emit('retire', target)">申请退役</button>
        </template>
      </template>
    </div>
  </section>
</template>

<style scoped>
.dir-tree {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 8px 10px;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  color: var(--ink);
}
.dir-swap-view {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  gap: 8px;
  min-width: 0;
  min-height: 0;
}
.dir-head {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  flex-wrap: nowrap;
  gap: 4px;
  padding: 3px 6px;
  border-radius: 7px;
  transition: background-color 0.16s ease, box-shadow 0.16s ease;
}
.dir-head.is-dragging {
  box-shadow: inset 0 0 0 1px #f0d2d2;
}
.dir-head.is-drop {
  background: #fdeeee;
  box-shadow: inset 0 0 0 1.5px #e59a9a;
}
.dir-head-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  width: 100%;
  min-width: 0;
}
.dir-head-main {
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
}
.dir-title {
  flex: none;
  font-size: 13px;
  font-weight: 700;
  color: #2b313b;
  white-space: nowrap;
}
.dir-count {
  flex: 0 1 auto;
  min-width: 0;
  overflow: hidden;
  color: var(--muted);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dir-tools {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 0;
  white-space: nowrap;
}
.dir-tools .link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 26px;
  padding: 0 5px;
  border-radius: 5px;
  font-size: 12px;
  line-height: 1.5;
  white-space: nowrap;
  transition: color 0.14s ease, background-color 0.14s ease;
}
.dir-tools .link:hover {
  color: var(--action-hover);
  background: #fbf4f4;
}
.dir-search {
  flex: none;
  display: flex;
  align-items: center;
  width: 100%;
}
.dir-search > svg {
  top: 50%;
  transform: translateY(-50%);
}
.dir-search input,
.dir-search input:not([type='checkbox']):not([type='radio']) {
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}
.dir-search input:hover {
  border-color: #dcc2c2;
}
.dir-search input:focus {
  border-color: #dba0a0;
  outline: none;
}
.dir-search input:focus-visible {
  box-shadow: 0 0 0 3px rgba(192, 0, 0, 0.1);
}
.dir-status {
  flex: none;
  min-height: 17px;
  padding: 0 6px;
}
.dir-result {
  margin: 0;
  font-size: 12px;
  color: #a86200;
  line-height: 17px;
}
.dir-result.is-empty {
  color: #8692a3;
}
.dir-hint {
  margin: 0;
  font-size: 12px;
  color: var(--muted);
  line-height: 17px;
}
.dir-empty {
  padding: 22px 10px;
  color: var(--muted);
  font-size: 13px;
  text-align: center;
  line-height: 1.6;
  animation: dir-in 0.18s ease both;
}
.dir-scroll {
  position: relative;
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
  overflow-anchor: none;
  scrollbar-gutter: stable;
  padding-bottom: 2px;
}
.dir-list {
  display: flex;
  flex-direction: column;
  min-width: 0;
  --row-height: 64px;
}
.branch {
  position: relative;
  display: flex;
  align-items: center;
  gap: 5px;
  flex: none;
  height: var(--row-height);
  box-sizing: border-box;
  padding: 0 3px 0 calc(var(--indent, 0px) + 3px);
  border-radius: 7px;
  cursor: pointer;
  transition: background-color 0.14s ease, box-shadow 0.16s ease, opacity 0.14s ease;
}
.branch:not(.root):not(.flat)::before {
  content: '';
  position: absolute;
  top: 0;
  bottom: 0;
  left: 4px;
  width: var(--indent, 0px);
  background: repeating-linear-gradient(to right, transparent 0 6px, #d8dee6 6px 7px, transparent 7px 20px);
  pointer-events: none;
}
.branch:not(.root):not(.flat)::after {
  content: '';
  position: absolute;
  left: calc(var(--indent, 0px) - 10px);
  top: 50%;
  width: 12px;
  border-top: 1px solid #d8dee6;
  pointer-events: none;
}
.branch:hover {
  background: #f6f7f9;
}
.branch:focus-visible {
  outline: none;
  box-shadow: 0 0 0 2px rgba(192, 0, 0, 0.28);
}
.branch.picked {
  background: var(--selected-surface);
  box-shadow: inset 3px 0 0 var(--action);
}
.branch.picked:hover {
  background: #ffe8e8;
}
.branch.picked:focus-visible {
  box-shadow: inset 3px 0 0 var(--action), 0 0 0 2px rgba(192, 0, 0, 0.28);
}
.branch.is-dragging {
  opacity: 0.42;
}
.branch.is-drop-target {
  background: #fff2f2;
  box-shadow: inset 0 0 0 1.5px rgba(192, 0, 0, 0.45);
}
.fold {
  flex: none;
  width: 36px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 2px;
  color: #b25a5a;
  border-radius: 5px;
  transition: color 0.14s ease, background-color 0.14s ease;
}
.fold:hover {
  background: #fdeeee;
  color: var(--action);
}
.fold svg:first-child {
  flex: none;
  transition: transform 0.18s ease;
}
.fold[aria-expanded='true'] svg:first-child {
  transform: rotate(90deg);
}
.leaf-icon {
  flex: none;
  margin-left: 19px;
  color: #98a3b2;
}
.node {
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: stretch;
  align-self: stretch;
  flex: 1;
  min-width: 0;
  height: 100%;
  padding: 0 2px;
  text-align: left;
  color: var(--ink);
  transition: color 0.14s ease;
}
.node-name {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  overflow: hidden;
  font-size: 13.5px;
  font-weight: 500;
  line-height: 18px;
  color: #2b313b;
  overflow-wrap: anywhere;
  transition: color 0.14s ease;
}
.branch.root .node-name {
  font-size: 14px;
  font-weight: 650;
}
.branch.picked .node-name,
.branch.picked .node {
  color: #a30000;
}
.node-sub {
  display: flex;
  align-items: center;
  gap: 4px;
  height: 16px;
  margin-top: 2px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  font-size: 11.5px;
  line-height: 16px;
  color: #8792a2;
  font-variant-numeric: tabular-nums;
}
.node-level {
  flex: none;
  display: inline-block;
  height: 14px;
  padding: 0 4px;
  border-radius: 3px;
  font-family: var(--font-mono);
  font-size: 9.5px;
  font-weight: 700;
  line-height: 14px;
  letter-spacing: 0.2px;
}
.node-warning {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 1px;
  height: 15px;
  color: #a87116;
  font-size: 10.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.node-warning svg {
  flex: none;
}
.node-dot {
  flex: none;
  color: #b3bcc9;
}
.node-extra {
  flex: 0 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.node-code {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: var(--font-mono);
  font-size: 11px;
}
.node mark {
  background: #ffe45c;
  color: #342600;
  border-radius: 2px;
  padding: 0 1px;
  animation: mark-in 0.16s ease;
}
.node-action {
  flex: none;
  width: 24px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: #7b8696;
  border-radius: 6px;
  opacity: 0;
  transform: translateX(4px);
  transition: opacity 0.14s ease, transform 0.16s ease, background-color 0.12s ease, color 0.12s ease;
}
.branch:hover .node-action,
.branch:focus-within .node-action,
.branch.picked .node-action {
  opacity: 1;
  transform: none;
}
.node-action:hover {
  background: #fdeaea;
  color: var(--action);
}
.tgroup {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: none;
  height: 28px;
  box-sizing: border-box;
  padding: 0 8px 0 6px;
  font-size: 11px;
  font-weight: 700;
  color: #8792a2;
  letter-spacing: 0.4px;
}
.tgroup i {
  flex: 1;
  height: 1px;
  background: #ebedf2;
}
.node-menu {
  position: fixed;
  inset: auto;
  margin: 0;
  padding: 5px;
  width: 210px;
  max-width: 94vw;
  max-height: calc(100dvh - 16px);
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: 10px;
  box-shadow: 0 10px 30px rgba(25, 40, 56, 0.18);
  background: #fff;
  color: var(--ink);
  opacity: 0;
  transform: scale(0.96) translateY(-4px);
  transform-origin: top left;
  transition:
    opacity 0.13s ease,
    transform 0.16s cubic-bezier(0.2, 0.8, 0.2, 1),
    overlay 0.16s allow-discrete,
    display 0.16s allow-discrete;
}
.node-menu:popover-open {
  opacity: 1;
  transform: none;
}
@starting-style {
  .node-menu:popover-open {
    opacity: 0;
    transform: scale(0.96) translateY(-4px);
  }
}
.node-menu strong {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  padding: 7px 10px 8px;
  border-bottom: 1px solid var(--line);
}
.node-menu :is(button, a) {
  display: block;
  width: 100%;
  padding: 8px 10px;
  background: none;
  border: 0;
  font: inherit;
  font-size: 13.5px;
  text-align: left;
  color: inherit;
  border-radius: 6px;
  transition: background-color 0.12s ease, color 0.12s ease;
}
.node-menu :is(button, a):is(:hover, :focus-visible) {
  background: var(--selected-surface);
  color: var(--action);
  text-decoration: none;
  outline: none;
}
.node-menu .retire {
  color: var(--action);
}

.dir-fade-enter-active,
.dir-fade-leave-active {
  transition: opacity 0.12s ease, transform 0.12s ease;
}
.dir-fade-enter-from,
.dir-fade-leave-to {
  opacity: 0;
  transform: translateY(-2px);
}
.dir-list .dir-fold-move {
  transition: transform 0.22s cubic-bezier(0.2, 0.75, 0.25, 1);
}
.dir-list .dir-fold-enter-active,
.dir-list .dir-fold-leave-active {
  overflow: hidden;
  transition:
    height 0.22s cubic-bezier(0.2, 0.75, 0.25, 1),
    opacity 0.18s ease;
}
.dir-list .dir-fold-enter-from,
.dir-list .dir-fold-leave-to {
  height: 0;
  opacity: 0;
}
@keyframes dir-in {
  from {
    opacity: 0;
    transform: translateY(3px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}
@keyframes mark-in {
  from {
    background-color: #fff6c9;
  }
}
</style>
