<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { ArrowUpRight, Expand, FileImage, Loader2, Minus, Plus, Shrink, SquarePen, X } from 'lucide-vue-next'
import { api, errorText, type Asset } from './api'
import {
  domainErTarget,
  erDetailContext,
  erObjectCanonicalName,
  erObjectLabelParts,
  fetchBusinessObjectCatalog,
  fetchDomainErDiagrams,
  fetchErDiagramDetail,
  normalizeErObjectName,
  resolveErObjectAsset,
  type ErCard,
  type ErDiagramDetail,
  type ErDiagramSummary,
  type ErNode,
  type ErObjectRef,
} from './domainEr'

const props = withDefaults(defineProps<{
  domainName: string
  baseline?: string
  focusEntityId?: string
  focusObjectId?: string
  focusDiagramId?: string
  focusPageNo?: number | string
}>(), {
  baseline: '',
  focusEntityId: '',
  focusObjectId: '',
  focusDiagramId: '',
  focusPageNo: 0,
})

const summaries = shallowRef<ErDiagramSummary[]>([])
const loading = ref(true)
const error = ref('')
const activeDiagramId = ref('')
const detail = shallowRef<ErDiagramDetail | null>(null)
const detailLoading = ref(false)
const detailError = ref('')
const pageIndex = ref(0)
const svgMarkup = ref('')
const svgLoading = ref(false)
const svgError = ref('')
const svgWidth = ref(1)
const svgHeight = ref(1)
const zoom = ref(0.55)
const fullscreen = ref(false)
const dragging = ref(false)
const scrollerRef = ref<HTMLElement | null>(null)
const svgHostRef = ref<HTMLElement | null>(null)
const catalog = shallowRef<Asset[]>([])
const catalogReady = ref(false)
let catalogTask: Promise<void> | null = null

interface ErPreview {
  kind: 'entity' | 'object'
  cellId: string
  key: string
  name: string
  entityId?: string
  card?: ErCard
  node?: ErNode
}
const selected = shallowRef<ErPreview | null>(null)
const selectedAsset = shallowRef<Asset | null>(null)
const selectedAssetLoading = ref(false)
const selectedAssetError = ref('')
const focusNotice = ref('')
const editNotice = ref('')
const entityCache = new Map<string, Asset>()
let listSequence = 0
let detailSequence = 0
let svgSequence = 0
let assetSequence = 0
let previousBodyOverflow = ''
let dragStart: { pointerId: number; x: number; y: number; left: number; top: number; moved: boolean } | null = null
let dragEndedAt = 0

const activeSummary = computed(() => summaries.value.find((item) => String(item.id) === activeDiagramId.value) || null)
const currentPage = computed(() => detail.value?.pages?.[pageIndex.value] || detail.value?.pages?.[0] || null)
const currentPageNo = computed(() => Number(currentPage.value?.pageNo || pageIndex.value + 1))
const activeTopic = computed(() => String(activeSummary.value?.topic || detail.value?.topic || currentPage.value?.topic || ''))
const zoomPercent = computed(() => Math.round(zoom.value * 100))
const hasFocus = computed(() => Boolean(props.focusEntityId || props.focusObjectId))
const selectedCard = computed(() => selected.value?.kind === 'entity' ? selected.value.card || null : null)
const selectedFields = computed(() => selectedCard.value?.fields || [])
const selectedFieldPreview = computed(() => selectedFields.value.slice(0, 12))
const selectedTitle = computed(() => {
  if (selected.value?.kind === 'object' && selectedAsset.value) return selectedAsset.value.name
  return selected.value?.name || ''
})
const selectedObjectDescription = computed(() => {
  if (selected.value?.kind !== 'object') return ''
  const asset = selectedAsset.value
  const purpose = String(asset?.attributes?.purpose || '').trim()
  const definition = String(asset?.attributes?.definition || '').trim()
  if (purpose || definition) return definition || purpose
  return erObjectLabelParts(selected.value.node, selected.value.name).description
})
const selectedObjectPurpose = computed(() => {
  if (selected.value?.kind !== 'object') return ''
  return String(selectedAsset.value?.attributes?.purpose || '').trim()
    || erObjectLabelParts(selected.value.node, selected.value.name).description
})
const selectedTarget = computed(() => {
  if (!selected.value || !activeDiagramId.value) return null
  const context = erDetailContext(props.domainName, activeDiagramId.value, currentPageNo.value)
  if (selected.value.kind === 'entity' && selected.value.entityId) {
    return {
      path: '/business',
      query: { tab: 'entity', asset: selected.value.entityId, ...context },
    }
  }
  if (selected.value.kind === 'object' && selectedAsset.value?.type === 'BUSINESS_OBJECT') {
    return {
      path: '/business',
      query: { tab: 'object', asset: String(selectedAsset.value.id), ...context },
    }
  }
  return null
})

function attrOf(asset: Asset | null | undefined, key: string): string {
  const value = asset?.attributes?.[key]
  return value == null ? '' : String(value).trim()
}

function resetSelection() {
  assetSequence += 1
  selected.value = null
  selectedAsset.value = null
  selectedAssetLoading.value = false
  selectedAssetError.value = ''
  for (const element of svgHostRef.value?.querySelectorAll('.dre-picked') || []) {
    element.classList.remove('dre-picked')
  }
}

function ensureCatalog(): Promise<void> {
  if (catalogReady.value) return Promise.resolve()
  if (!catalogTask) {
    catalogTask = fetchBusinessObjectCatalog()
      .then((items) => {
        catalog.value = items
        catalogReady.value = true
      })
      .finally(() => { catalogTask = null })
  }
  return catalogTask
}

function pageHasFocus(pageIndexValue: number): boolean {
  const page = detail.value?.pages?.[pageIndexValue]
  if (!page) return false
  if (props.focusEntityId) {
    return (page.cards || []).some((card) => String(card.entityId || '') === props.focusEntityId)
  }
  if (props.focusObjectId) {
    return (page.nodes || []).some((node) =>
      node.id.startsWith('bo_')
      && String(resolveErObjectAsset(node.id, catalog.value, detail.value?.payload?.objectRefs || [])?.id || '') === props.focusObjectId)
  }
  return false
}

async function resolveTargetDiagramId(items: ErDiagramSummary[]): Promise<string> {
  if (!items.length) return ''
  if (props.focusDiagramId && items.some((item) => String(item.id) === props.focusDiagramId)) {
    return props.focusDiagramId
  }
  if (items.length === 1) return String(items[0].id)
  if (!props.focusEntityId && !props.focusObjectId) return String(items[0].id)
  if (props.focusObjectId) {
    try { await ensureCatalog() } catch { /* 仍按名称/ID尝试匹配，失败则回退到其它方式 */ }
  }
  for (const item of items) {
    try {
      const candidate = await fetchErDiagramDetail(item.id, props.baseline)
      const pages = candidate.pages || []
      for (let index = 0; index < pages.length; index++) {
        const page = pages[index]
        let hit = false
        if (props.focusEntityId) {
          hit = (page.cards || []).some((card) => String(card.entityId || '') === props.focusEntityId)
        } else if (props.focusObjectId) {
          hit = (page.nodes || []).some((node) =>
            node.id.startsWith('bo_')
            && String(resolveErObjectAsset(node.id, catalog.value, candidate.payload?.objectRefs || [])?.id || '') === props.focusObjectId)
        }
        if (hit) return String(item.id)
      }
      void candidate
    } catch { /* 单个候选读取失败时继续寻找其他图纸 */ }
  }
  return String(items[0].id)
}

async function loadDomain(force = false) {
  const sequence = ++listSequence
  loading.value = true
  error.value = ''
  focusNotice.value = ''
  editNotice.value = ''
  resetSelection()
  detailSequence += 1
  svgSequence += 1
  detail.value = null
  activeDiagramId.value = ''
  summaries.value = []
  try {
    const items = await fetchDomainErDiagrams(props.domainName, props.baseline, undefined, force)
    if (sequence !== listSequence) return
    summaries.value = items
    if (!items.length) return
    const targetId = await resolveTargetDiagramId(items)
    if (sequence !== listSequence) return
    loading.value = false
    activeDiagramId.value = targetId
    await loadDiagram(targetId, true)
  } catch (failure) {
    if (sequence === listSequence) error.value = errorText(failure)
  } finally {
    if (sequence === listSequence) loading.value = false
  }
}

function parseSvgSize(markup: string) {
  const viewBox = markup.match(/viewBox="([^"]+)"/)
  if (viewBox) {
    const parts = viewBox[1].trim().split(/[\s,]+/).map(Number)
    if (parts.length === 4 && parts[2] > 0 && parts[3] > 0) {
      svgWidth.value = parts[2]
      svgHeight.value = parts[3]
      return
    }
  }
  const width = markup.match(/\bwidth="([\d.]+)(?:px)?"/)
  const height = markup.match(/\bheight="([\d.]+)(?:px)?"/)
  svgWidth.value = Number(width?.[1] || 1200)
  svgHeight.value = Number(height?.[1] || 900)
}

async function loadSvg(data: ErDiagramDetail, sequence: number) {
  const svgToken = ++svgSequence
  svgLoading.value = true
  svgError.value = ''
  svgMarkup.value = ''
  resetSelection()
  try {
    const topic = String(data.topic || data.payload?.topic || summaries.value.find((item) => item.id === data.id)?.topic || activeTopic.value || '').trim()
    const response = await fetch(`${import.meta.env.BASE_URL}er-drawio/${encodeURIComponent(topic)}.svg`)
    if (!response.ok) throw new Error(`未找到「${topic}」的本地 ER 图资源（${response.status}）`)
    const text = await response.text()
    if (sequence !== detailSequence || svgToken !== svgSequence) return
    const cleaned = text
      .replace(/^\s*<\?xml[^>]*\?>\s*/i, '')
      .replace(/^\s*<!DOCTYPE[^>]*>\s*/i, '')
    parseSvgSize(cleaned)
    svgMarkup.value = cleaned
    await nextTick()
    if (sequence !== detailSequence || svgToken !== svgSequence) return
    zoom.value = hasFocus.value ? 0.65 : 0.55
  } catch (failure) {
    if (sequence === detailSequence && svgToken === svgSequence) svgError.value = errorText(failure)
  } finally {
    if (svgToken === svgSequence) svgLoading.value = false
  }
}

async function loadDiagram(id: string, initial = false) {
  if (!id) return
  const sequence = ++detailSequence
  detailLoading.value = true
  detailError.value = ''
  focusNotice.value = ''
  editNotice.value = ''
  resetSelection()
  detail.value = null
  try {
    const data = await fetchErDiagramDetail(id, props.baseline)
    if (sequence !== detailSequence) return
    detail.value = data
    pageIndex.value = 0
    const focusPage = Number(props.focusPageNo || 0)
    if (initial && focusPage > 0) {
      const byNo = (data.pages || []).findIndex((page) => Number(page.pageNo) === focusPage)
      if (byNo >= 0) pageIndex.value = byNo
      else if (props.focusPageNo) pageIndex.value = Math.min(Math.max(focusPage - 1, 0), Math.max((data.pages || []).length - 1, 0))
    }
    if (initial && (props.focusEntityId || props.focusObjectId)) {
      const focusedIndex = (data.pages || []).findIndex((page, index) => {
        if (pageHasFocus(index)) return true
        return false
      })
      if (focusedIndex >= 0) pageIndex.value = focusedIndex
    }
    await loadSvg(data, sequence)
    if (sequence !== detailSequence) return
    await nextTick()
    if (initial) await applyInitialFocus()
  } catch (failure) {
    if (sequence === detailSequence) detailError.value = errorText(failure)
  } finally {
    if (sequence === detailSequence) detailLoading.value = false
  }
}

function syncPicked() {
  const host = svgHostRef.value
  if (!host) return
  for (const element of host.querySelectorAll('.dre-picked')) element.classList.remove('dre-picked')
  const cellId = selected.value?.cellId
  if (!cellId) return
  const matches = Array.from(host.querySelectorAll<SVGElement>('[data-cell-id]'))
    .filter((element) => element.getAttribute('data-cell-id') === cellId)
  if (matches.length) {
    for (const element of matches) element.classList.add('dre-picked')
  } else {
    const children = Array.from(host.querySelectorAll<SVGElement>('[data-cell-id]'))
      .filter((element) => ['_h', '_b'].some((suffix) => element.getAttribute('data-cell-id') === `${cellId}${suffix}`))
    for (const element of children) element.classList.add('dre-picked')
  }
}

function centerCell(cellId: string, smooth = false) {
  const scroller = scrollerRef.value
  const host = svgHostRef.value
  if (!scroller || !host) return
  const target = Array.from(host.querySelectorAll<SVGElement>('[data-cell-id]'))
    .find((element) => {
      const id = element.getAttribute('data-cell-id') || ''
      return id === cellId || id === `${cellId}_h` || id === `${cellId}_b`
    })
  if (!target) return
  const rect = target.getBoundingClientRect()
  const scrollerRect = scroller.getBoundingClientRect()
  const occluded = selected.value ? Math.min(360, Math.max(0, scroller.clientWidth - 240)) : 0
  const visibleWidth = Math.max(160, scroller.clientWidth - occluded)
  const dx = rect.left + rect.width / 2 - (scrollerRect.left + visibleWidth / 2)
  const dy = rect.top + rect.height / 2 - (scrollerRect.top + scroller.clientHeight / 2)
  scroller.scrollTo({
    left: Math.max(0, scroller.scrollLeft + dx),
    top: Math.max(0, scroller.scrollTop + dy),
    behavior: smooth ? 'smooth' : 'auto',
  })
}

async function highlightSelected(center = false) {
  await nextTick()
  syncPicked()
  if (center && selected.value) centerCell(selected.value.cellId)
}

async function previewEntity(card: ErCard, center = false) {
  const entityId = card.entityId ? String(card.entityId) : ''
  const cellId = `e_${card.key}`
  const token = ++assetSequence
  selected.value = { kind: 'entity', cellId, key: card.key, name: card.title, entityId, card }
  selectedAsset.value = entityId ? entityCache.get(entityId) || null : null
  selectedAssetError.value = ''
  selectedAssetLoading.value = Boolean(entityId && !selectedAsset.value)
  await highlightSelected(center)
  if (!entityId || selectedAsset.value) return
  try {
    const asset = await api<Asset>(`/modeling/assets/${encodeURIComponent(entityId)}`, { timeout: 60000 })
    if (token !== assetSequence || selected.value?.cellId !== cellId) return
    entityCache.set(entityId, asset)
    selectedAsset.value = asset
  } catch (failure) {
    if (token === assetSequence && selected.value?.cellId === cellId) {
      selectedAssetError.value = errorText(failure)
    }
  } finally {
    if (token === assetSequence && selected.value?.cellId === cellId) selectedAssetLoading.value = false
  }
}

async function previewObject(node: ErNode, center = false) {
  const cellId = node.id
  const fallbackName = erObjectCanonicalName(node.id)
  const refs: ErObjectRef[] = detail.value?.payload?.objectRefs || []
  const asset = resolveErObjectAsset(node.id, catalog.value, refs)
  const labels = erObjectLabelParts(node, fallbackName)
  const token = ++assetSequence
  selected.value = {
    kind: 'object', cellId, key: node.id, name: asset?.name || labels.title || fallbackName, node,
  }
  selectedAsset.value = asset || null
  selectedAssetError.value = ''
  selectedAssetLoading.value = !catalogReady.value
  await highlightSelected(center)
  if (asset || catalogReady.value) return
  try {
    await ensureCatalog()
    if (token !== assetSequence || selected.value?.cellId !== cellId) return
    const resolved = resolveErObjectAsset(node.id, catalog.value, refs)
    if (resolved) {
      selectedAsset.value = resolved
      selected.value = { ...selected.value, name: resolved.name }
    }
  } catch (failure) {
    if (token === assetSequence && selected.value?.cellId === cellId) {
      selectedAssetError.value = errorText(failure)
    }
  } finally {
    if (token === assetSequence && selected.value?.cellId === cellId) selectedAssetLoading.value = false
  }
}

function resolveSvgNode(target: EventTarget | null): { kind: 'entity'; card: ErCard } | { kind: 'object'; node: ErNode } | null {
  const page = currentPage.value
  if (!page || !(target instanceof Element)) return null
  let element: Element | null = target.closest('[data-cell-id]')
  while (element) {
    const id = element.getAttribute('data-cell-id') || ''
    if (id.startsWith('e_')) {
      const rawKey = id.slice(2)
      const cards = page.cards || []
      const matched = cards.find((card) => card.key === rawKey)
        || cards.find((card) => rawKey.endsWith('_h') || rawKey.endsWith('_b')
          ? card.key === rawKey.slice(0, -2) : false)
      if (matched) return { kind: 'entity', card: matched }
    } else if (id.startsWith('bo_')) {
      const node = (page.nodes || []).find((item) => item.id === id)
      if (node) return { kind: 'object', node }
    }
    element = element.parentElement?.closest('[data-cell-id]') || null
  }
  return null
}

function onCanvasClick(event: MouseEvent) {
  // 拖拽平移结束后浏览器仍会补发 click，不能因此误选节点或关闭抽屉。
  if (performance.now() - dragEndedAt < 350) return
  if (editNotice.value) editNotice.value = ''
  const hit = resolveSvgNode(event.target)
  if (!hit) {
    resetSelection()
    return
  }
  if (hit.kind === 'entity') void previewEntity(hit.card)
  else void previewObject(hit.node)
}

function clearSelection() {
  resetSelection()
}

function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape') return
  if (selected.value) {
    event.preventDefault()
    clearSelection()
  } else if (editNotice.value) {
    editNotice.value = ''
  } else if (fullscreen.value) {
    event.preventDefault()
    toggleFullscreen()
  }
}

function onPointerDown(event: PointerEvent) {
  if (event.button !== 0) return
  const scroller = scrollerRef.value
  if (!scroller) return
  const rect = scroller.getBoundingClientRect()
  // 点在原生滚动条上时交给浏览器处理。
  if (event.clientX >= rect.left + scroller.clientWidth || event.clientY >= rect.top + scroller.clientHeight) return
  dragStart = {
    pointerId: event.pointerId,
    x: event.clientX,
    y: event.clientY,
    left: scroller.scrollLeft,
    top: scroller.scrollTop,
    moved: false,
  }
}

function onPointerMove(event: PointerEvent) {
  const drag = dragStart
  if (!drag || drag.pointerId !== event.pointerId) return
  if (!(event.buttons & 1)) {
    endPointerDrag(event)
    return
  }
  const dx = event.clientX - drag.x
  const dy = event.clientY - drag.y
  if (!drag.moved) {
    if (Math.hypot(dx, dy) < 4) return
    drag.moved = true
    dragging.value = true
    try { scrollerRef.value?.setPointerCapture(event.pointerId) } catch { /* 指针捕获失败不影响滚动 */ }
  }
  if (event.cancelable) event.preventDefault()
  const scroller = scrollerRef.value
  if (!scroller) return
  scroller.scrollLeft = drag.left - dx
  scroller.scrollTop = drag.top - dy
}

function endPointerDrag(event: PointerEvent) {
  const drag = dragStart
  if (!drag || drag.pointerId !== event.pointerId) return
  if (drag.moved) {
    dragEndedAt = performance.now()
    try { scrollerRef.value?.releasePointerCapture(event.pointerId) } catch { /* 已释放时忽略 */ }
  }
  dragStart = null
  dragging.value = false
}

function applyZoomAt(next: number, clientX: number, clientY: number) {
  const scroller = scrollerRef.value
  const host = svgHostRef.value
  const clamped = Math.max(0.2, Math.min(1.8, next))
  if (!scroller || !host || clamped === zoom.value) {
    zoom.value = clamped
    return
  }
  const before = host.getBoundingClientRect()
  if (before.width <= 0 || before.height <= 0) {
    zoom.value = clamped
    return
  }
  const ratioX = (clientX - before.left) / before.width
  const ratioY = (clientY - before.top) / before.height
  zoom.value = clamped
  void nextTick(() => {
    const viewport = scrollerRef.value
    const currentHost = svgHostRef.value
    if (!viewport || !currentHost) return
    const after = currentHost.getBoundingClientRect()
    viewport.scrollLeft += after.left + ratioX * after.width - clientX
    viewport.scrollTop += after.top + ratioY * after.height - clientY
  })
}

function onWheel(event: WheelEvent) {
  if (!event.deltaY) return
  event.preventDefault()
  const scale = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? 320 : 1
  const delta = Math.max(-180, Math.min(180, event.deltaY * scale))
  applyZoomAt(zoom.value * Math.exp(-delta * 0.0015), event.clientX, event.clientY)
}

function setZoom(next: number) {
  const scroller = scrollerRef.value
  const clamped = Math.max(0.2, Math.min(1.8, next))
  if (!scroller) {
    zoom.value = clamped
    return
  }
  const rect = scroller.getBoundingClientRect()
  applyZoomAt(clamped, rect.left + scroller.clientWidth / 2, rect.top + scroller.clientHeight / 2)
}

function zoomBy(delta: number) {
  setZoom(zoom.value + delta)
}

function fitCanvas() {
  const scroller = scrollerRef.value
  if (!scroller || svgWidth.value <= 1 || svgHeight.value <= 1) return
  const width = Math.max(160, scroller.clientWidth - 34)
  const height = Math.max(160, scroller.clientHeight - 34)
  zoom.value = Math.max(0.12, Math.min(1.8, Math.floor(Math.min(width / svgWidth.value, height / svgHeight.value) * 100) / 100))
  void nextTick(() => {
    if (scrollerRef.value) {
      scrollerRef.value.scrollLeft = 0
      scrollerRef.value.scrollTop = 0
    }
  })
}

function toggleFullscreen() {
  fullscreen.value = !fullscreen.value
  if (fullscreen.value) {
    previousBodyOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
  } else {
    document.body.style.overflow = previousBodyOverflow
  }
}

function openEditNotice() {
  editNotice.value = 'ER 图编辑功能暂未开放；当前支持滚轮缩放、左键拖拽、全屏浏览及节点联动。'
}

async function applyInitialFocus() {
  const page = currentPage.value
  if (!page) return
  if (props.focusEntityId) {
    const card = (page.cards || []).find((item) => String(item.entityId || '') === props.focusEntityId)
    if (card) {
      zoom.value = 0.65
      await previewEntity(card, true)
      return
    }
  }
  if (props.focusObjectId) {
    try { await ensureCatalog() } catch { /* 无法取到业务对象目录时仍可展示图形 */ }
    const refs = detail.value?.payload?.objectRefs || []
    const node = (page.nodes || []).find((item) =>
      item.id.startsWith('bo_') && String(resolveErObjectAsset(item.id, catalog.value, refs)?.id || '') === props.focusObjectId)
    if (node) {
      zoom.value = 0.65
      await previewObject(node, true)
      return
    }
  }
  focusNotice.value = (props.focusEntityId || props.focusObjectId)
    ? '当前领域的 ER 图中未找到指定节点，已展示整图。'
    : ''
}

async function switchDiagram(id: string) {
  if (id === activeDiagramId.value) return
  activeDiagramId.value = id
  focusNotice.value = ''
  await loadDiagram(id, false)
}

function reload() {
  void ensureCatalog().catch(() => undefined)
  void loadDomain(true)
}

watch(() => [props.domainName, props.baseline, props.focusDiagramId, props.focusEntityId, props.focusObjectId, props.focusPageNo], () => {
  void loadDomain()
})

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('pointerup', endPointerDrag)
  window.addEventListener('pointercancel', endPointerDrag)
  void ensureCatalog().catch(() => undefined)
  void loadDomain()
})

onBeforeUnmount(() => {
  listSequence += 1
  detailSequence += 1
  svgSequence += 1
  assetSequence += 1
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('pointerup', endPointerDrag)
  window.removeEventListener('pointercancel', endPointerDrag)
  if (fullscreen.value) document.body.style.overflow = previousBodyOverflow
})
</script>

<template>
  <section class="domain-er panel" :class="{ 'is-fullscreen': fullscreen }" aria-label="领域 ER 图">
    <header class="dre-head">
      <div class="dre-heading">
        <span class="dre-eyebrow"><FileImage :size="15" aria-hidden="true" />领域 ER 图</span>
        <h3>{{ detail?.name || `${domainName} · ER图` }}</h3>
        <p v-if="detail">
          {{ activeTopic }} · 来源 {{ detail.payload?.sourceFileName || activeSummary?.sourceFileName || '—' }} · v{{ detail.version }}
        </p>
        <p v-else>Drawio 业务对象与实体关系图</p>
      </div>
      <div v-if="summaries.length > 1" class="segmented dre-diagram-switch" role="group" aria-label="切换当前领域的 ER 图">
        <button
          v-for="item in summaries"
          :key="item.id"
          type="button"
          :aria-pressed="String(item.id) === activeDiagramId"
          @click="switchDiagram(String(item.id))"
        >{{ item.name }}</button>
      </div>
    </header>

    <p v-if="error" class="inline-error dre-error" role="alert">
      ER 图读取失败：{{ error }}
      <button type="button" class="link" @click="reload">重试</button>
    </p>
    <div v-else-if="loading || (detailLoading && !detail)" class="dre-state" role="status" aria-live="polite">
      <Loader2 class="spin" :size="20" aria-hidden="true" />正在读取当前领域的 ER 图…
    </div>
    <div v-else-if="!summaries.length" class="dre-state is-empty">
      <FileImage :size="24" aria-hidden="true" />
      <h3>当前领域暂无对应的 ER 图</h3>
      <p>已提供 39 张实体 ER 图，可通过顶部“切换领域”查看其他领域。</p>
    </div>
    <div v-else-if="detailError" class="dre-state">
      <p class="inline-error" role="alert">{{ detailError }}</p>
      <button type="button" class="button" @click="reload">重新加载</button>
    </div>
    <template v-else-if="detail">
      <div class="dre-toolbar">
        <div class="dre-zoom" role="group" aria-label="缩放 ER 图">
          <button type="button" title="缩小" aria-label="缩小 ER 图" @click="zoomBy(-0.1)"><Minus :size="14" aria-hidden="true" /></button>
          <span>{{ zoomPercent }}%</span>
          <button type="button" title="放大" aria-label="放大 ER 图" @click="zoomBy(0.1)"><Plus :size="14" aria-hidden="true" /></button>
        </div>
        <button type="button" class="button" @click="fitCanvas">适应画布</button>
        <button type="button" class="button" @click="setZoom(1)">100%</button>
        <span class="dre-hint">滚轮缩放 · 左键拖拽 · 点击节点查看说明</span>
        <span class="dre-spacer" />
        <button type="button" class="button" title="基础编辑功能暂未开放" @click="openEditNotice">
          <SquarePen :size="14" aria-hidden="true" />编辑
        </button>
        <button type="button" class="button" :aria-pressed="fullscreen" @click="toggleFullscreen">
          <Shrink v-if="fullscreen" :size="14" aria-hidden="true" /><Expand v-else :size="14" aria-hidden="true" />
          {{ fullscreen ? '退出全屏' : '全屏查看' }}
        </button>
      </div>
      <p v-if="editNotice" class="dre-note" role="status">{{ editNotice }}</p>
      <p v-if="focusNotice" class="dre-note is-warning" role="status">{{ focusNotice }}</p>

      <div class="dre-body">
        <div
          ref="scrollerRef"
          class="dre-scroller"
          :class="{ 'is-dragging': dragging }"
          @click="onCanvasClick"
          @wheel="onWheel"
          @pointerdown="onPointerDown"
          @pointermove="onPointerMove"
          @dragstart.prevent
        >
          <div v-if="svgLoading" class="dre-state" role="status"><Loader2 class="spin" :size="20" aria-hidden="true" />正在载入 drawio 图形…</div>
          <div v-else-if="svgError" class="dre-state">
            <p class="inline-error" role="alert">{{ svgError }}</p>
            <button type="button" class="button" @click="reload">重新加载</button>
          </div>
          <template v-else>
            <div class="dre-stage" :style="{ width: `${svgWidth * zoom}px`, height: `${svgHeight * zoom}px` }">
              <div ref="svgHostRef" class="dre-svg" v-html="svgMarkup" />
            </div>
          </template>
        </div>

        <aside class="dre-aside" :class="{ 'is-open': selected }" :aria-hidden="!selected" aria-label="ER 节点速览">
          <div class="dre-aside-inner">
            <header class="dre-aside-head">
              <div>
                <span class="dre-aside-kind">{{ selected?.kind === 'object' ? '业务对象' : '实体' }}</span>
                <strong>{{ selectedTitle || '节点速览' }}</strong>
              </div>
              <button type="button" class="icon-button" title="收起节点详情" aria-label="收起节点详情" @click="clearSelection">
                <X :size="15" aria-hidden="true" />
              </button>
            </header>

            <div v-if="selected" class="dre-aside-body">
              <div class="dre-aside-badges">
                <span v-if="selected.kind === 'entity'" class="dre-badge">{{ selected.card?.core ? '核心实体' : '描述实体' }}</span>
                <span v-if="selectedAsset?.code" class="dre-code">{{ selectedAsset.code }}</span>
              </div>

              <template v-if="selected.kind === 'entity'">
                <dl class="dre-facts">
                  <div><dt>所属业务对象</dt><dd>{{ attrOf(selectedAsset, 'businessObject') || '—' }}</dd></div>
                  <div><dt>ER 字段</dt><dd>{{ selectedFields.length }} 项</dd></div>
                </dl>
                <p v-if="selectedAssetLoading" class="dre-aside-loading" role="status"><Loader2 class="spin" :size="13" aria-hidden="true" />正在读取实体说明…</p>
                <p v-else-if="selectedAssetError" class="inline-error" role="alert">实体详情读取失败：{{ selectedAssetError }}</p>
                <template v-else-if="selectedAsset">
                  <section class="dre-aside-section">
                    <h4>业务目的</h4>
                    <p>{{ attrOf(selectedAsset, 'purpose') || '—' }}</p>
                  </section>
                  <section class="dre-aside-section">
                    <h4>定义</h4>
                    <p>{{ attrOf(selectedAsset, 'definition') || attrOf(selectedAsset, 'description') || '—' }}</p>
                  </section>
                  <section v-if="attrOf(selectedAsset, 'scope')" class="dre-aside-section">
                    <h4>范围</h4>
                    <p>{{ attrOf(selectedAsset, 'scope') }}</p>
                  </section>
                </template>
                <section v-if="selectedFields.length" class="dre-aside-section">
                  <h4>源图字段 <small>{{ selectedFields.length }}</small></h4>
                  <div class="dre-field-tags">
                    <span v-for="field in selectedFieldPreview" :key="`${field.name}-${field.ordinal || 0}`" class="dre-field-tag">
                      <b v-if="field.pk">PK</b><b v-if="field.fk">FK</b>{{ field.name }}
                    </span>
                    <span v-if="selectedFields.length > selectedFieldPreview.length" class="dre-field-more">… 其余 {{ selectedFields.length - selectedFieldPreview.length }} 项</span>
                  </div>
                </section>
              </template>

              <template v-else>
                <dl class="dre-facts">
                  <div><dt>所属主题</dt><dd>{{ attrOf(selectedAsset, 'subject') || '—' }}</dd></div>
                  <div><dt>操作标记</dt><dd>{{ attrOf(selectedAsset, 'sourceAction') || '—' }}</dd></div>
                </dl>
                <p v-if="selectedAssetLoading" class="dre-aside-loading" role="status"><Loader2 class="spin" :size="13" aria-hidden="true" />正在匹配平台业务对象…</p>
                <p v-else-if="selectedAssetError" class="inline-error" role="alert">业务对象匹配失败：{{ selectedAssetError }}</p>
                <section v-if="selectedObjectPurpose" class="dre-aside-section">
                  <h4>业务用途</h4>
                  <p>{{ selectedObjectPurpose }}</p>
                </section>
                <section v-if="selectedObjectDescription && selectedObjectDescription !== selectedObjectPurpose" class="dre-aside-section">
                  <h4>说明</h4>
                  <p>{{ selectedObjectDescription }}</p>
                </section>
                <section v-if="attrOf(selectedAsset, 'scope')" class="dre-aside-section">
                  <h4>范围</h4>
                  <p>{{ attrOf(selectedAsset, 'scope') }}</p>
                </section>
                <p v-if="!selectedAsset && !selectedAssetLoading" class="dre-unmatched-note">
                  当前 ER 图中的该业务对象尚未在平台业务对象模型中建立同名资产，可先查看图形上下文说明。
                </p>
              </template>
            </div>

            <footer v-if="selected" class="dre-aside-foot">
              <RouterLink v-if="selectedTarget" class="button primary dre-detail-link" :to="selectedTarget">
                查看{{ selected.kind === 'object' ? '业务对象' : '实体' }}详情
                <ArrowUpRight :size="14" aria-hidden="true" />
              </RouterLink>
              <p v-else-if="selected.kind === 'object' && !selectedAssetLoading" class="dre-unmatched-note">
                平台暂未匹配到对应业务对象资产
              </p>
              <button v-else type="button" class="link dre-close-link" @click="clearSelection">关闭节点速览</button>
            </footer>
          </div>
        </aside>
      </div>
    </template>
  </section>
</template>

<style scoped>
.domain-er { display: flex; flex-direction: column; min-width: 0; min-height: 520px; height: calc(100dvh - 300px); overflow: hidden; }
.domain-er.is-fullscreen { position: fixed; inset: 0; z-index: 2200; height: auto; min-height: 0; border-radius: 0; border: 0; background: var(--surface); }
.dre-head { flex: none; display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 8px 16px; padding: 14px 18px 11px; border-bottom: 1px solid var(--line); background: linear-gradient(180deg, #fffafa 0%, #fff 100%); }
.dre-heading { min-width: 0; }
.dre-eyebrow { display: inline-flex; align-items: center; gap: 6px; color: #a33a30; font-size: 11px; font-weight: 700; letter-spacing: .02em; }
.dre-heading h3 { margin: 5px 0 2px; color: #26374a; font-size: 18px; line-height: 1.35; overflow-wrap: anywhere; }
.dre-heading p { margin: 0; color: #7f8da0; font-size: 11.5px; line-height: 1.6; overflow-wrap: anywhere; }
.dre-diagram-switch { flex-wrap: wrap; }
.dre-diagram-switch button { white-space: nowrap; }
.dre-error { margin: 12px 18px 0; }
.dre-state { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; min-height: 220px; padding: 28px; color: #7d8c9f; font-size: 12.5px; text-align: center; }
.dre-state h3 { margin: 2px 0 0; color: #34495f; font-size: 15px; }
.dre-state p { margin: 0; line-height: 1.75; max-width: 560px; }
.dre-toolbar { flex: none; display: flex; align-items: center; flex-wrap: wrap; gap: 7px; padding: 9px 14px; border-bottom: 1px solid var(--line); background: #fff; }
.dre-toolbar .button { min-height: 30px; padding: 4px 9px; font-size: 11.5px; }
.dre-toolbar .button[aria-pressed="true"] { border-color: #c9a09b; background: #fff1f0; color: #a30000; }
.dre-zoom { display: inline-flex; align-items: center; height: 30px; border: 1px solid var(--line); border-radius: 6px; background: #fff; overflow: hidden; }
.dre-zoom button { width: 27px; height: 28px; display: inline-grid; place-items: center; border: 0; background: transparent; color: #4d6075; cursor: pointer; }
.dre-zoom button:hover { background: #f5f8fb; color: #a30000; }
.dre-zoom span { min-width: 46px; padding: 0 5px; color: #4c5d70; font-size: 11.5px; font-variant-numeric: tabular-nums; text-align: center; border-left: 1px solid var(--line); border-right: 1px solid var(--line); line-height: 28px; }
.dre-hint { color: #8796a8; font-size: 11px; line-height: 1.5; }
.dre-spacer { flex: 1; }
.dre-note { flex: none; margin: 0; padding: 7px 16px; border-bottom: 1px solid #f1e2da; background: #fff9f5; color: #7c5a48; font-size: 11.5px; line-height: 1.55; }
.dre-note.is-warning { background: #fff8e8; color: #89631d; border-color: #f1dba9; }
.dre-body { position: relative; flex: 1; min-height: 0; display: flex; min-width: 0; }
.dre-scroller { flex: 1; min-width: 0; overflow: auto; padding: 16px; background: #f5f7fa; scrollbar-gutter: stable; cursor: grab; user-select: none; -webkit-user-select: none; overscroll-behavior: contain; }
.dre-scroller.is-dragging { cursor: grabbing; }
.dre-scroller.is-dragging .dre-svg :deep(g[data-cell-id^="bo_"]), .dre-scroller.is-dragging .dre-svg :deep(g[data-cell-id^="e_"]) { cursor: grabbing; }
.dre-stage { position: relative; margin: 0 auto; background: #fff; box-shadow: 0 2px 10px rgba(31, 46, 63, .08); }
.dre-svg { width: 100%; height: 100%; }
.dre-svg :deep(svg) { display: block; width: 100% !important; height: 100% !important; max-width: none !important; }
.dre-svg :deep(g[data-cell-id^="bo_"]), .dre-svg :deep(g[data-cell-id^="e_"]) { cursor: pointer; }
.dre-svg :deep(g[data-cell-id^="bo_"]:hover), .dre-svg :deep(g[data-cell-id^="e_"]:hover) { filter: drop-shadow(0 0 4px rgba(192, 0, 0, .42)); }
.dre-svg :deep(g.dre-picked) { filter: drop-shadow(0 0 5px rgba(192, 0, 0, .84)) drop-shadow(0 0 9px rgba(192, 0, 0, .32)); }
.dre-aside { position: absolute; z-index: 3; top: 0; right: 0; bottom: 0; width: 360px; max-width: 86%; background: var(--surface); border-left: 1px solid var(--line); box-shadow: -12px 0 28px rgba(22, 36, 54, .13); transform: translateX(102%); opacity: 0; visibility: hidden; pointer-events: none; transition: transform .28s cubic-bezier(.22, 1, .36, 1), opacity .22s ease, visibility 0s linear .28s; }
.dre-aside.is-open { transform: none; opacity: 1; visibility: visible; pointer-events: auto; transition: transform .28s cubic-bezier(.22, 1, .36, 1), opacity .22s ease, visibility 0s linear 0s; }
.dre-aside-inner { display: flex; flex-direction: column; height: 100%; min-height: 0; }
.dre-aside-head { flex: none; display: flex; align-items: flex-start; justify-content: space-between; gap: 8px; padding: 13px 12px 10px 16px; border-bottom: 1px solid var(--line); background: #fffafa; }
.dre-aside-head > div { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.dre-aside-kind { color: #a05d50; font-size: 10.5px; font-weight: 700; letter-spacing: .04em; }
.dre-aside-head strong { color: #26394e; font-size: 15px; line-height: 1.4; overflow-wrap: anywhere; }
.dre-aside-body { flex: 1; min-height: 0; overflow: auto; display: flex; flex-direction: column; gap: 11px; padding: 13px 16px 16px; }
.dre-aside-badges { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.dre-badge { display: inline-flex; padding: 2px 7px; border-radius: 999px; background: #fdf0ee; color: #9f4034; font-size: 10.5px; font-weight: 600; }
.dre-code { display: inline-flex; padding: 2px 5px; border-radius: 4px; background: #f3f6fa; color: #758395; font-family: var(--font-mono); font-size: 10.5px; overflow-wrap: anywhere; }
.dre-facts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 7px; margin: 0; }
.dre-facts > div { min-width: 0; padding: 7px 8px; border: 1px solid #e4ebf2; border-radius: 7px; background: #fbfcfe; }
.dre-facts dt { color: #8996a7; font-size: 10.5px; line-height: 1.4; }
.dre-facts dd { margin: 2px 0 0; color: #34475c; font-size: 12px; font-weight: 600; line-height: 1.45; overflow-wrap: anywhere; }
.dre-aside-section h4 { display: flex; align-items: center; gap: 5px; margin: 0 0 4px; color: #52677d; font-size: 11.5px; font-weight: 700; }
.dre-aside-section h4 small { padding: 0 5px; border-radius: 999px; background: #eef3f8; color: #8795a5; font-size: 10px; font-weight: 500; }
.dre-aside-section p { margin: 0; color: #56687c; font-size: 12px; line-height: 1.78; white-space: pre-wrap; overflow-wrap: anywhere; }
.dre-aside-loading { display: flex; align-items: center; gap: 6px; margin: 0; color: #8392a3; font-size: 11.5px; }
.dre-field-tags { display: flex; flex-wrap: wrap; gap: 5px; }
.dre-field-tag { display: inline-flex; align-items: center; gap: 3px; padding: 2px 6px; border: 1px solid #e3eaf2; border-radius: 5px; background: #fcfdff; color: #506376; font-size: 11px; line-height: 1.55; overflow-wrap: anywhere; }
.dre-field-tag b { color: #a54d3e; font-size: 9px; }
.dre-field-tag b + b { margin-left: 2px; }
.dre-field-more { align-self: center; color: #8795a6; font-size: 10.5px; }
.dre-unmatched-note { margin: 0; padding: 8px 9px; border: 1px solid #f0dfc4; border-radius: 7px; background: #fffaf0; color: #896a2f; font-size: 11.5px; line-height: 1.65; }
.dre-aside-foot { flex: none; padding: 10px 14px 12px; border-top: 1px solid var(--line); background: #fff; }
.dre-detail-link { width: 100%; justify-content: center; min-height: 34px; font-size: 12px; }
.dre-close-link { width: 100%; justify-content: center; }
@media (max-width: 760px) {
  .domain-er { height: calc(100dvh - 270px); min-height: 430px; }
  .dre-aside { width: min(360px, 92%); }
  .dre-hint { display: none; }
  .dre-heading h3 { font-size: 16px; }
}
@media (prefers-reduced-motion: reduce) {
  .dre-aside, .dre-aside.is-open { transition: none; }
}
</style>
