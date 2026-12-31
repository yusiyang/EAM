<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowUpRight, Expand, Loader2, Minus, Plus, Shrink } from 'lucide-vue-next'
import { api, errorText, type Asset } from './api'
import {
  erObjectCanonicalName,
  erDetailContext,
  fetchErDiagramDetail,
  resolveErObjectAsset,
  type ErCard,
  type ErDiagramDetail,
  type ErObjectOccurrence,
} from './domainEr'
import { cropErObjectSvg, fetchErDiagramSvg } from './erDiagramSvg'
import PdsSection from './PdsSection.vue'

const props = withDefaults(defineProps<{
  occurrence: ErObjectOccurrence
  objectId: string
  objects?: Asset[]
  baseline?: string
}>(), {
  objects: () => [],
  baseline: '',
})

const router = useRouter()
const scrollerRef = ref<HTMLElement | null>(null)
const svgHostRef = ref<HTMLElement | null>(null)
const loading = ref(true)
const error = ref('')
const svgMarkup = ref('')
const svgWidth = ref(1)
const svgHeight = ref(1)
const zoom = ref(0.7)
const fullscreen = ref(false)
const dragging = ref(false)
const detail = shallowRef<ErDiagramDetail | null>(null)
const zoomPercent = computed(() => Math.round(zoom.value * 100))
interface SelectedErNode {
  kind: 'entity' | 'object'
  cellId: string
  name: string
  entityId?: string
  card?: ErCard
}
const selected = shallowRef<SelectedErNode | null>(null)
const drawerOpen = ref(false)
const selectedAsset = shallowRef<Asset | null>(null)
const assetLoading = ref(false)
const assetError = ref('')
let assetSequence = 0
const page = computed(() => {
  const pages = detail.value?.pages || []
  return pages.find((item) => Number(item.pageNo) === Number(props.occurrence.pageNo))
    || pages.find((item) => (item.nodes || []).some((node) => node.id === props.occurrence.nodeId))
    || pages[0]
    || null
})
const cards = computed<ErCard[]>(() => page.value?.cards || [])
const selectedCard = computed(() => selected.value?.kind === 'entity' ? selected.value.card || null : null)
const selectedFields = computed(() => selectedCard.value?.fields || [])
const drawerTitle = computed(() => selected.value?.kind === 'entity' ? '实体预览' : '业务对象预览')
const entityJumpable = computed(() => selected.value?.kind === 'entity' && Boolean(selected.value.entityId))
const objectJumpable = computed(() => selected.value?.kind === 'object'
  && Boolean(selectedAsset.value)
  && String(selectedAsset.value?.id) !== String(props.objectId))
const selectedPds = computed(() => {
  const asset = selectedAsset.value
  if (!asset) return null
  const read = (key: string) => {
    const value = asset.attributes?.[key]
    return value == null ? '' : String(value).trim()
  }
  return { purpose: read('purpose'), definition: read('definition'), scope: read('scope') }
})
const previewJumpNote = computed(() => {
  if (selected.value?.kind === 'entity') return selected.value.entityId ? '' : '该实体尚未绑定正式实体资产。'
  if (!selectedAsset.value) return '未匹配到业务对象资产。'
  if (String(selectedAsset.value.id) === String(props.objectId)) return '当前业务对象，无需跳转。'
  return ''
})

let loadSequence = 0
let dragStart: { pointerId: number; x: number; y: number; left: number; top: number; moved: boolean } | null = null
let dragEndedAt = 0
let previousBodyOverflow = ''

function cardForCellId(cellId: string): ErCard | undefined {
  if (!cellId.startsWith('e_')) return undefined
  const rawKey = cellId.slice(2)
  return cards.value.find((card) => card.key === rawKey)
    || cards.value.find((card) => (rawKey.endsWith('_h') || rawKey.endsWith('_b'))
      && card.key === rawKey.slice(0, -2))
}

function contextQuery() {
  return erDetailContext(props.occurrence.domain, props.occurrence.diagramId, props.occurrence.pageNo)
}

function syncPicked() {
  const host = svgHostRef.value
  if (!host) return
  for (const element of host.querySelectorAll('.bo-er-picked')) element.classList.remove('bo-er-picked')
  const cellId = selected.value?.cellId
  if (!cellId) return
  const matches = Array.from(host.querySelectorAll<SVGElement>('[data-cell-id]'))
    .filter((element) => element.getAttribute('data-cell-id') === cellId)
  if (matches.length) {
    for (const element of matches) element.classList.add('bo-er-picked')
    return
  }
  const children = Array.from(host.querySelectorAll<SVGElement>('[data-cell-id]'))
    .filter((element) => ['_h', '_b'].some((suffix) => element.getAttribute('data-cell-id') === `${cellId}${suffix}`))
  for (const element of children) element.classList.add('bo-er-picked')
}

function clearSelection() {
  assetSequence += 1
  selected.value = null
  selectedAsset.value = null
  assetLoading.value = false
  assetError.value = ''
  syncPicked()
}

async function loadSelectedAsset(entityId: string, cellId: string, token: number) {
  try {
    const asset = await api<Asset>(`/modeling/assets/${encodeURIComponent(entityId)}`, { timeout: 60000 })
    if (token !== assetSequence || selected.value?.cellId !== cellId) return
    selectedAsset.value = asset
    if (!selected.value) return
    selected.value = { ...selected.value, name: asset.name || selected.value.name }
  } catch (failure) {
    if (token === assetSequence && selected.value?.cellId === cellId) assetError.value = errorText(failure)
  } finally {
    if (token === assetSequence && selected.value?.cellId === cellId) assetLoading.value = false
  }
}

function selectEntityCard(card: ErCard) {
  const token = ++assetSequence
  const cellId = `e_${card.key}`
  selectedAsset.value = null
  assetError.value = ''
  assetLoading.value = Boolean(card.entityId)
  selected.value = {
    kind: 'entity',
    cellId,
    name: card.title || '实体',
    entityId: card.entityId ? String(card.entityId) : '',
    card,
  }
  drawerOpen.value = true
  void nextTick(syncPicked)
  if (card.entityId) void loadSelectedAsset(String(card.entityId), cellId, token)
}

function selectObjectNode(nodeId: string) {
  const node = (page.value?.nodes || []).find((item) => item.id === nodeId)
  if (!node) return
  const asset = resolveErObjectAsset(node.id, props.objects || [], detail.value?.payload?.objectRefs || [])
  assetSequence += 1
  selected.value = {
    kind: 'object',
    cellId: node.id,
    name: asset?.name || erObjectCanonicalName(node.id) || '业务对象',
  }
  selectedAsset.value = asset || null
  assetError.value = ''
  assetLoading.value = false
  drawerOpen.value = true
  void nextTick(syncPicked)
}

function jumpSelected() {
  const current = selected.value
  if (!current) return
  if (current.kind === 'entity') {
    if (!current.entityId) return
    void router.push({
      path: '/business',
      query: { tab: 'entity', view: 'ledger', asset: current.entityId, ...contextQuery() },
    })
    drawerOpen.value = false
    return
  }
  const assetId = selectedAsset.value ? String(selectedAsset.value.id) : ''
  if (!assetId || assetId === String(props.objectId)) return
  void router.push({
    path: '/business',
    query: { tab: 'object', asset: assetId, ...contextQuery() },
  })
  drawerOpen.value = false
}

function cellIdOf(target: EventTarget | null): string {
  if (!(target instanceof Element)) return ''
  let element: Element | null = target.closest('[data-cell-id]')
  while (element) {
    const id = element.getAttribute('data-cell-id') || ''
    if (id.startsWith('e_') || id.startsWith('bo_')) return id
    element = element.parentElement?.closest('[data-cell-id]') || null
  }
  return ''
}

function decorateSvg() {
  const host = svgHostRef.value
  if (!host) return
  const refs = detail.value?.payload?.objectRefs || []
  const cardRoots = new Set(cards.value.map((card) => `e_${card.key}`))
  const nodes = page.value?.nodes || []
  for (const element of host.querySelectorAll<SVGElement>('[data-cell-id]')) {
    const id = element.getAttribute('data-cell-id') || ''
    if (id.startsWith('e_')) {
      const card = cardForCellId(id)
      if (!card) continue
      element.classList.add('bo-er-jump')
      if (cardRoots.has(id)) {
        element.setAttribute('title', card.entityId
          ? `${card.title} · 点击查看实体预览`
          : `${card.title} · 未绑定实体资产，点击查看预览`)
      }
    } else if (id.startsWith('bo_')) {
      const node = nodes.find((item) => item.id === id)
      if (!node) continue
      const asset = resolveErObjectAsset(node.id, props.objects || [], refs)
      element.classList.add('bo-er-jump')
      element.setAttribute('title', `${asset?.name || erObjectCanonicalName(node.id) || '业务对象'} · 点击查看业务对象预览`)
    }
  }
}

async function load() {
  const sequence = ++loadSequence
  loading.value = true
  error.value = ''
  svgMarkup.value = ''
  detail.value = null
  drawerOpen.value = false
  clearSelection()
  try {
    const [svgText, diagram] = await Promise.all([
      fetchErDiagramSvg(props.occurrence.topic),
      fetchErDiagramDetail(props.occurrence.diagramId, props.baseline),
    ])
    if (sequence !== loadSequence) return
    const cropped = cropErObjectSvg(svgText, props.occurrence.nodeId)
    if (!cropped) throw new Error(`领域ER图「${props.occurrence.topic}」中未找到该业务对象的方框。`)
    detail.value = diagram
    svgMarkup.value = cropped.markup
    svgWidth.value = cropped.width
    svgHeight.value = cropped.height
    loading.value = false
    await nextTick()
    if (sequence !== loadSequence) return
    decorateSvg()
    fitCanvas()
  } catch (failure) {
    if (sequence === loadSequence) error.value = errorText(failure)
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}

function onCanvasClick(event: MouseEvent) {
  if (performance.now() - dragEndedAt < 350) return
  const cellId = cellIdOf(event.target)
  if (!cellId) {
    drawerOpen.value = false
    return
  }
  if (cellId.startsWith('e_')) {
    const card = cardForCellId(cellId)
    if (card) selectEntityCard(card)
    return
  }
  if (cellId.startsWith('bo_')) selectObjectNode(cellId)
}

function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape') return
  if (drawerOpen.value) return
  if (fullscreen.value) {
    event.preventDefault()
    toggleFullscreen()
  }
}

function onPointerDown(event: PointerEvent) {
  if (event.button !== 0) return
  const scroller = scrollerRef.value
  if (!scroller) return
  const rect = scroller.getBoundingClientRect()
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
  const clamped = Math.max(0.15, Math.min(1.8, next))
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
  const clamped = Math.max(0.15, Math.min(1.8, next))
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
  zoom.value = Math.max(0.15, Math.min(1.8, Math.floor(Math.min(width / svgWidth.value, height / svgHeight.value) * 100) / 100))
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
  void nextTick(() => fitCanvas())
}

watch(
  () => [props.occurrence.diagramId, props.occurrence.pageNo, props.occurrence.nodeId, props.baseline],
  () => { void load() },
)
watch(() => props.objects, () => { decorateSvg() })

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('pointerup', endPointerDrag)
  window.addEventListener('pointercancel', endPointerDrag)
  void load()
})

onBeforeUnmount(() => {
  loadSequence += 1
  assetSequence += 1
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('pointerup', endPointerDrag)
  window.removeEventListener('pointercancel', endPointerDrag)
  if (fullscreen.value) document.body.style.overflow = previousBodyOverflow
})
</script>

<template>
  <section class="bo-er-diagram" :class="{ 'is-fullscreen': fullscreen }" aria-label="业务对象ER图">
    <div v-if="loading" class="bo-er-state" role="status" aria-live="polite">
      <Loader2 class="spin" :size="20" aria-hidden="true" />正在读取业务对象ER图…
    </div>
    <div v-else-if="error" class="bo-er-state">
      <p class="inline-error" role="alert">{{ error }}</p>
      <button type="button" class="button" @click="load">重新加载</button>
    </div>
    <template v-else>
      <div class="bo-er-toolbar">
        <div class="bo-er-zoom" role="group" aria-label="缩放业务对象ER图">
          <button type="button" title="缩小" aria-label="缩小业务对象ER图" @click="zoomBy(-0.1)"><Minus :size="14" aria-hidden="true" /></button>
          <span>{{ zoomPercent }}%</span>
          <button type="button" title="放大" aria-label="放大业务对象ER图" @click="zoomBy(0.1)"><Plus :size="14" aria-hidden="true" /></button>
        </div>
        <button type="button" class="button" @click="fitCanvas">适应画布</button>
        <button type="button" class="button" @click="setZoom(1)">100%</button>
        <span class="bo-er-hint">滚轮缩放 · 左键拖拽 · 点击节点查看预览</span>
        <span class="bo-er-spacer" />
        <button type="button" class="button" :aria-pressed="fullscreen" @click="toggleFullscreen">
          <Shrink v-if="fullscreen" :size="14" aria-hidden="true" /><Expand v-else :size="14" aria-hidden="true" />
          {{ fullscreen ? '退出全屏' : '全屏查看' }}
        </button>
      </div>
      <div
        ref="scrollerRef"
        class="bo-er-scroller"
        :class="{ 'is-dragging': dragging }"
        @click="onCanvasClick"
        @wheel="onWheel"
        @pointerdown="onPointerDown"
        @pointermove="onPointerMove"
        @dragstart.prevent
      >
        <div class="bo-er-stage" :style="{ width: `${svgWidth * zoom}px`, height: `${svgHeight * zoom}px` }">
          <div ref="svgHostRef" class="bo-er-svg" v-html="svgMarkup" />
        </div>
      </div>
    </template>
  </section>

  <el-drawer
    v-model="drawerOpen"
    :title="drawerTitle"
    size="min(430px, 94vw)"
    append-to-body
    modal-class="bo-er-preview-overlay"
    @closed="clearSelection"
  >
    <div v-if="selected" class="bo-er-preview">
      <div class="bo-er-preview-head">
        <span class="bo-er-preview-kind">{{ selected.kind === 'entity' ? '实体节点' : '业务对象节点' }}</span>
        <h3>{{ selected.name }}</h3>
        <div class="bo-er-preview-badges">
          <span v-if="selected.kind === 'entity'" class="bo-er-badge">{{ selected.card?.core ? '核心实体' : '描述实体' }}</span>
          <span v-if="selectedAsset?.code" class="bo-er-code">{{ selectedAsset.code }}</span>
        </div>
        <p v-if="selected.kind === 'entity'">所属业务对象：{{ occurrence.objectName }}</p>
        <p v-else>来源领域ER图：{{ occurrence.topic }}</p>
      </div>

      <p v-if="assetLoading" class="bo-er-preview-state" role="status">
        <Loader2 class="spin" :size="14" aria-hidden="true" />正在读取实体详情…
      </p>
      <p v-else-if="assetError" class="inline-error" role="alert">{{ assetError }}</p>
      <PdsSection v-if="selectedPds && !assetLoading" v-bind="selectedPds" compact />

      <section v-if="selected.kind === 'entity' && selectedFields.length" class="bo-er-preview-section">
        <h4>ER 实体字段 <small>{{ selectedFields.length }} 项</small></h4>
        <div class="bo-er-field-list">
          <span v-for="(field, index) in selectedFields.slice(0, 12)" :key="`${field.name}-${index}`" class="bo-er-field">
            <b v-if="field.pk">PK</b><b v-if="field.fk">FK</b>{{ field.name }}
          </span>
          <span v-if="selectedFields.length > 12" class="bo-er-field-more">+{{ selectedFields.length - 12 }}</span>
        </div>
      </section>

      <footer class="bo-er-preview-actions">
        <button
          v-if="entityJumpable || objectJumpable"
          type="button"
          class="button primary"
          @click="jumpSelected"
        >
          <ArrowUpRight :size="14" aria-hidden="true" />
          {{ selected.kind === 'entity' ? '查看实体详情' : '查看业务对象详情' }}
        </button>
        <p v-else class="bo-er-preview-note">{{ previewJumpNote }}</p>
        <button type="button" class="button" @click="drawerOpen = false">关闭</button>
      </footer>
    </div>
  </el-drawer>
</template>

<style scoped>
.bo-er-diagram { display: flex; flex-direction: column; min-width: 0; height: min(62vh, 640px); min-height: 380px; overflow: hidden; border: 1px solid #f0dee1; border-radius: 12px; background: #fff; }
.bo-er-diagram.is-fullscreen { position: fixed; inset: 0; z-index: 2300; height: auto; min-height: 0; border: 0; border-radius: 0; }
.bo-er-state { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; min-height: 200px; padding: 24px; color: #7d8c9f; font-size: 12.5px; text-align: center; }
.bo-er-state p { margin: 0; }
.bo-er-toolbar { flex: none; display: flex; align-items: center; flex-wrap: wrap; gap: 7px; padding: 9px 12px; border-bottom: 1px solid #f0dee1; background: #fffafa; }
.bo-er-toolbar .button { min-height: 30px; padding: 4px 9px; font-size: 11.5px; }
.bo-er-toolbar .button[aria-pressed='true'] { border-color: #c9a09b; background: #fff1f0; color: #a30000; }
.bo-er-zoom { display: inline-flex; align-items: center; height: 30px; overflow: hidden; border: 1px solid #e6d3d6; border-radius: 6px; background: #fff; }
.bo-er-zoom button { display: inline-grid; place-items: center; width: 27px; height: 28px; padding: 0; border: 0; background: transparent; color: #4d6075; cursor: pointer; }
.bo-er-zoom button:hover { background: #f5f8fb; color: #a30000; }
.bo-er-zoom span { min-width: 46px; padding: 0 5px; border-right: 1px solid #e6d3d6; border-left: 1px solid #e6d3d6; color: #4c5d70; font-size: 11.5px; font-variant-numeric: tabular-nums; line-height: 28px; text-align: center; }
.bo-er-hint { color: #8796a8; font-size: 11px; line-height: 1.5; }
.bo-er-spacer { flex: 1; }
.bo-er-scroller { flex: 1; min-width: 0; min-height: 0; overflow: auto; padding: 16px; background: radial-gradient(circle at 1px 1px, #f1dfe3 1px, transparent 0) 0 0 / 18px 18px, #fffafa; cursor: grab; user-select: none; -webkit-user-select: none; overscroll-behavior: contain; }
.bo-er-scroller.is-dragging { cursor: grabbing; }
.bo-er-stage { position: relative; margin: 0 auto; background: #fff; box-shadow: 0 2px 10px rgba(31, 46, 63, .08); }
.bo-er-svg { width: 100%; height: 100%; }
.bo-er-svg :deep(svg.bo-er-crop-svg) { display: block; width: 100% !important; height: 100% !important; max-width: none !important; }
.bo-er-svg :deep(g[data-cell-id^='bo_']), .bo-er-svg :deep(g[data-cell-id^='e_']) { cursor: default; }
.bo-er-svg :deep(g.bo-er-jump) { cursor: pointer; }
.bo-er-svg :deep(g.bo-er-jump:hover) { filter: drop-shadow(0 0 4px rgba(192, 0, 0, .42)); }
.bo-er-svg :deep(g.bo-er-picked) { filter: drop-shadow(0 0 5px rgba(192, 0, 0, .84)) drop-shadow(0 0 9px rgba(192, 0, 0, .32)); }
.bo-er-scroller.is-dragging .bo-er-svg :deep(g.bo-er-jump) { cursor: grabbing; }
:global(.bo-er-preview-overlay) { z-index: 2400 !important; }
.bo-er-preview { display: flex; flex-direction: column; gap: 14px; min-height: 100%; }
.bo-er-preview-head { display: grid; gap: 4px; min-width: 0; }
.bo-er-preview-kind { color: #a05d50; font-size: 11px; font-weight: 700; letter-spacing: .04em; }
.bo-er-preview-head h3 { margin: 0; color: #26394e; font-size: 19px; line-height: 1.4; overflow-wrap: anywhere; }
.bo-er-preview-badges { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.bo-er-badge { display: inline-flex; align-items: center; padding: 2px 7px; border-radius: 999px; background: #fdf0ee; color: #9f4034; font-size: 10.5px; font-weight: 600; }
.bo-er-code { display: inline-flex; align-items: center; padding: 2px 5px; border-radius: 4px; background: #f3f6fa; color: #758395; font-family: var(--font-mono); font-size: 10.5px; overflow-wrap: anywhere; }
.bo-er-preview-head p { margin: 2px 0 0; color: #7f8da0; font-size: 11.5px; line-height: 1.65; overflow-wrap: anywhere; }
.bo-er-preview-state { display: flex; align-items: center; gap: 6px; margin: 0; color: #8392a3; font-size: 12px; }
.bo-er-preview-section { display: grid; gap: 7px; min-width: 0; }
.bo-er-preview-section h4 { display: flex; align-items: center; gap: 6px; margin: 0; color: #52677d; font-size: 12px; font-weight: 700; }
.bo-er-preview-section h4 small { padding: 0 5px; border-radius: 999px; background: #eef3f8; color: #8795a5; font-size: 10px; font-weight: 500; }
.bo-er-field-list { display: flex; flex-wrap: wrap; gap: 5px; min-width: 0; }
.bo-er-field { display: inline-flex; align-items: center; gap: 3px; padding: 2px 6px; border: 1px solid #e3eaf2; border-radius: 5px; background: #fcfdff; color: #506376; font-size: 11px; line-height: 1.55; }
.bo-er-field b { color: #a54d3e; font-size: 9px; }
.bo-er-field-more { align-self: center; color: #8795a6; font-size: 10.5px; }
.bo-er-preview-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-top: auto; padding-top: 14px; border-top: 1px solid #edf1f6; }
.bo-er-preview-actions .button { min-height: 32px; }
.bo-er-preview-actions .button.primary { margin-right: auto; }
.bo-er-preview-note { margin: 0 auto 0 0; color: #8a97a8; font-size: 11.5px; line-height: 1.6; }
@media (max-width: 760px) {
  .bo-er-diagram { height: min(58vh, 520px); min-height: 340px; }
  .bo-er-hint { display: none; }
}
@media (prefers-reduced-motion: reduce) {
  .bo-er-svg :deep(g.bo-er-jump:hover) { filter: none; }
}
</style>
