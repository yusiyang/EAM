<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Expand, Maximize2, Minus, Plus, Search, Shrink, X } from 'lucide-vue-next'
import type { CapabilityRecord } from './capabilityModel'
import MarketCpcSvg from './MarketCpcSvg.vue'
import {
  boxPaint,
  boxTextItems,
  buildCpc,
  layoutCpc,
  type CpcBox,
  type CpcBoxRing,
  type CpcBoxView,
} from './marketCpc'

interface CapabilityCpcL2 {
  name: string
  total: number
  done: number
  items: CapabilityRecord[]
}
interface CapabilityCpcL1 {
  name: string
  total: number
  done: number
  groups: CapabilityCpcL2[]
}

const props = defineProps<{ hierarchy: CapabilityCpcL1[] }>()
const emit = defineEmits<{
  select: [capability: CapabilityRecord]
  openGroup: [l1: string, l2?: string]
}>()

interface NodeMeta {
  type: 'root' | 'l1' | 'l2' | 'cap'
  l1?: string
  l2?: string
  capability?: CapabilityRecord
}
const ROOT_KEY = '__capability_root__'
const l1Key = (name: string) => `l1:${encodeURIComponent(name)}`
const l2Key = (l1: string, l2: string) => `l2:${encodeURIComponent(l1)}/${encodeURIComponent(l2)}`
const cpcData = computed(() => {
  const nodes: { key: string; name: string; code: string; level: number; definition?: string }[] = [
    {
      key: ROOT_KEY,
      name: '业务能力全景',
      code: 'BUSINESS_CAPABILITY',
      level: 0,
    },
  ]
  const parents: Record<string, string | undefined> = {}
  const meta = new Map<string, NodeMeta>([ [ROOT_KEY, { type: 'root' }] ])
  for (const l1 of props.hierarchy) {
    const l1k = l1Key(l1.name)
    nodes.push({ key: l1k, name: l1.name, code: '', level: 1, definition: `一级能力 · 下辖 ${l1.groups.length} 个二级能力、${l1.total} 项三级能力，已实现 ${l1.done} 项。` })
    parents[l1k] = ROOT_KEY
    meta.set(l1k, { type: 'l1', l1: l1.name })
    for (const l2 of l1.groups) {
      const l2k = l2Key(l1.name, l2.name)
      nodes.push({ key: l2k, name: l2.name, code: '', level: 2, definition: `二级能力 · 下辖 ${l2.items.length} 项三级能力，已实现 ${l2.done} 项。` })
      parents[l2k] = l1k
      meta.set(l2k, { type: 'l2', l1: l1.name, l2: l2.name })
      for (const cap of l2.items) {
        const key = `cap:${cap.id}`
        nodes.push({
          key,
          name: cap.name,
          code: cap.code,
          level: 3,
          definition: [cap.purpose, cap.definition].filter(Boolean).join(' '),
        })
        parents[key] = l2k
        meta.set(key, { type: 'cap', capability: cap })
      }
    }
  }
  return { nodes, parents, meta }
})
const l2Count = computed(() => props.hierarchy.reduce((count, group) => count + group.groups.length, 0))
const capCount = computed(() => props.hierarchy.reduce((count, group) => count + group.total, 0))

const query = ref('')
const activeKey = ref('')
const cpcMatch = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  if (!keyword) return null
  const matched = new Set<string>()
  for (const node of cpcData.value.nodes) {
    if (node.name.toLowerCase().includes(keyword) || node.code.toLowerCase().includes(keyword)) matched.add(node.key)
  }
  return { keyword, matched }
})
const expandedKeys = ref(new Set<string>())
const expandableMeta = computed(() => {
  const map = new Map<string, { count: number; name: string; detail: string }>()
  for (const l1 of props.hierarchy) {
    for (const l2 of l1.groups) {
      if (l2.items.length) {
        map.set(l2Key(l1.name, l2.name), {
          count: l2.items.length,
          name: l2.name,
          detail: `下辖 ${l2.items.length} 项三级能力`,
        })
      }
    }
  }
  return map
})
const expandableKeys = computed(() => [...expandableMeta.value.keys()])
const allExpanded = computed(() => {
  const keys = expandableKeys.value
  return keys.length > 0 && keys.every((key) => expandedKeys.value.has(key))
})
const allToggleLabel = computed(() => (allExpanded.value ? '全部折叠' : '全部展开'))
const forcedKeys = computed(() => {
  const matched = cpcMatch.value?.matched
  const result = new Set<string>()
  if (!matched?.size) return result
  for (const key of matched) {
    let current: string | undefined = key
    while (current) {
      result.add(current)
      current = cpcData.value.parents[current]
    }
  }
  return result
})
const visibleCpcKeys = computed(() => {
  const searching = !!cpcMatch.value
  const visible = new Set<string>([ROOT_KEY])
  for (const l1 of props.hierarchy) {
    const lk = l1Key(l1.name)
    visible.add(lk)
    for (const l2 of l1.groups) {
      const k2 = l2Key(l1.name, l2.name)
      if (searching ? forcedKeys.value.has(k2) : true) visible.add(k2)
      if (!visible.has(k2)) continue
      for (const cap of l2.items) {
        const ck = `cap:${cap.id}`
        if (searching ? forcedKeys.value.has(ck) : expandedKeys.value.has(k2)) visible.add(ck)
      }
    }
  }
  return visible
})
const cpcModel = computed(() => {
  const visible = visibleCpcKeys.value
  const base = buildCpc({
    category: '业务能力',
    nodes: cpcData.value.nodes.filter((node) => visible.has(node.key)),
    parents: cpcData.value.parents,
  })
  const labels = ['业务能力根节点 L0', '一级能力 L1', '二级能力 L2', '三级能力 L3']
  return {
    ...base,
    title: '业务能力全景图',
    subtitle: `1 个业务能力根节点 · ${props.hierarchy.length} 个一级能力 · ${l2Count.value} 个二级能力 · ${capCount.value} 项三级能力（L0 → L1 → L2 → L3）`,
    legend: base.legend.map((item, index) => ({ ...item, label: labels[index] || item.label })),
  }
})
const cpcLayout = computed(() => {
  const layout = layoutCpc(cpcModel.value)
  return { ...layout, texts: layout.texts.filter((text) => text.text !== '暂无下级分类') }
})
const cpcExpansion = computed(() => {
  const result: Record<string, { expanded: boolean; count: string; label: string }> = {}
  if (cpcMatch.value) return result
  for (const [key, info] of expandableMeta.value) {
    if (!visibleCpcKeys.value.has(key)) continue
    const expanded = expandedKeys.value.has(key)
    result[key] = {
      expanded,
      count: String(info.count),
      label: `${expanded ? '收起' : '展开'}「${info.name}」 · ${info.detail}`,
    }
  }
  return result
})
function toggleExpanded(key: string) {
  const next = new Set(expandedKeys.value)
  if (next.has(key)) next.delete(key)
  else next.add(key)
  expandedKeys.value = next
}
function toggleAllExpanded() {
  expandedKeys.value = allExpanded.value ? new Set() : new Set(expandableKeys.value)
}
const cpcBoxes = computed<CpcBoxView[]>(() => {
  const key = activeKey.value
  const match = cpcMatch.value
  return cpcLayout.value.boxes.map((b) => {
    const selected = !!key && b.nodeKey === key
    const matched = !!match && match.matched.has(b.nodeKey)
    const state = { selected, matched }
    const paint = boxPaint(b, state)
    const big = b.kind === 'root' || b.kind === 'group'
    let ring: CpcBoxRing | null = null
    let white = false
    if (selected) {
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
    const texts = boxTextItems(b, state).map((text) => ({
      x: Math.round((text.x - b.x) * 10) / 10,
      y: Math.round((text.y - b.y) * 10) / 10,
      text: text.text,
      size: text.size,
      weight: text.weight,
      fill: text.fill,
    }))
    return { box: b, paint, sel: selected, matched, dim: !!match && !matched && !selected, white, ring, texts }
  })
})

type PreviewStat = { label: string; value: string; tone?: 'done' | 'pending' }
type PreviewSection = { label: string; text: string }
type PreviewChild = { key: string; name: string; meta: string }
type CpcPreview = {
  level: string
  name: string
  code: string
  path: string
  stats: PreviewStat[]
  sections: PreviewSection[]
  childrenLabel: string
  children: PreviewChild[]
  actionLabel: string
}
function previewOf(patch: Partial<CpcPreview>): CpcPreview {
  return { level: '', name: '', code: '', path: '', stats: [], sections: [], childrenLabel: '', children: [], actionLabel: '', ...patch }
}
const asideOpen = ref(false)
const asideBody = ref<HTMLElement | null>(null)
const cpcPreview = computed<CpcPreview | null>(() => {
  const target = cpcData.value.meta.get(activeKey.value)
  if (!target) return null
  if (target.type === 'root') {
    const done = props.hierarchy.reduce((count, group) => count + group.done, 0)
    return previewOf({
      level: '业务能力全景',
      name: '业务能力全景',
      stats: [
        { label: '一级能力', value: `${props.hierarchy.length} 个` },
        { label: '二级能力', value: `${l2Count.value} 个` },
        { label: '三级能力', value: `${capCount.value} 项` },
        { label: '已实现', value: `${done} 项`, tone: 'done' },
      ],
    })
  }
  if (target.type === 'cap' && target.capability) {
    const cap = target.capability
    const sections = [
      { label: '目的', text: String(cap.purpose || '').trim() },
      { label: '定义', text: String(cap.definition || '').trim() },
      { label: '范围', text: String(cap.scope || '').trim() },
    ].filter((section) => section.text)
    return previewOf({
      level: '三级能力',
      name: cap.name,
      code: cap.code,
      path: [cap.l1, cap.l2].filter(Boolean).join(' / '),
      stats: [
        { label: '是否实现', value: cap.implementationStatus || '未标注', tone: cap.implementationStatus === '已实现' ? 'done' : 'pending' },
        { label: '主责部门', value: cap.ownerDepartment || '—' },
        { label: '版本', value: `v${cap.version}` },
      ],
      sections,
      actionLabel: '查看完整详情',
    })
  }
  const l1 = props.hierarchy.find((group) => group.name === target.l1)
  if (!l1) return null
  if (target.type === 'l1') {
    return previewOf({
      level: '一级能力',
      name: l1.name,
      path: '业务能力全景',
      stats: [
        { label: '二级能力', value: `${l1.groups.length} 个` },
        { label: '三级能力', value: `${l1.total} 项` },
        { label: '已实现', value: `${l1.done} 项`, tone: 'done' },
      ],
      childrenLabel: '下辖二级能力',
      children: l1.groups.map((group) => ({
        key: l2Key(l1.name, group.name),
        name: group.name,
        meta: `${group.items.length} 项三级能力 · 已实现 ${group.done} 项`,
      })),
      actionLabel: '进入能力目录',
    })
  }
  if (target.type === 'l2' && target.l2) {
    const l2 = l1.groups.find((group) => group.name === target.l2)
    if (!l2) return null
    return previewOf({
      level: '二级能力',
      name: l2.name,
      path: l1.name,
      stats: [
        { label: '三级能力', value: `${l2.items.length} 项` },
        { label: '已实现', value: `${l2.done} 项`, tone: 'done' },
      ],
      childrenLabel: '下辖三级能力',
      children: l2.items.map((cap) => ({
        key: `cap:${cap.id}`,
        name: cap.name,
        meta: `${cap.code} · ${cap.implementationStatus || '未标注'}`,
      })),
      actionLabel: '进入能力目录',
    })
  }
  return null
})
function scrollAsideTop() {
  void nextTick(() => {
    if (asideBody.value) asideBody.value.scrollTop = 0
  })
}
function pickBox(box: CpcBox) {
  if (!cpcData.value.meta.has(box.nodeKey)) return
  activeKey.value = box.nodeKey
  asideOpen.value = true
  scrollAsideTop()
}
function previewChild(key: string) {
  const target = cpcData.value.meta.get(key)
  if (!target) return
  activeKey.value = key
  if (target.type === 'cap' && target.l1 && target.l2) {
    const parentKey = l2Key(target.l1, target.l2)
    if (!expandedKeys.value.has(parentKey)) expandedKeys.value = new Set(expandedKeys.value).add(parentKey)
  }
  scrollAsideTop()
}
function closeAside() {
  asideOpen.value = false
}
function onDocumentClick(event: MouseEvent) {
  const target = event.target instanceof Element ? event.target : null
  if (!target) return
  const box = target.closest('.cpc-box')
  const expandControl = target.closest('.cpc-expand')
  if (asideOpen.value && !target.closest('.cpc-aside') && !(box && !expandControl)) {
    closeAside()
  }
  if (target.closest('.cpc-aside') || box) return
  if (target.closest('.cpc-sizer') || target.closest('.cpc-scroll')) activeKey.value = ''
}
function goFromPreview() {
  const target = cpcData.value.meta.get(activeKey.value)
  if (!target) return
  asideOpen.value = false
  if (target.type === 'cap' && target.capability) emit('select', target.capability)
  else if (target.type === 'l2' && target.l1 && target.l2) emit('openGroup', target.l1, target.l2)
  else if (target.type === 'l1' && target.l1) emit('openGroup', target.l1)
}

const scrollRef = ref<HTMLElement | null>(null)
const sizer = ref<HTMLElement | null>(null)
let layoutHeightAnimation: Animation | undefined
const zoom = ref(1)
const fitZoom = ref(1)
const autoFit = ref(true)
const full = ref(false)
const zoomPercent = computed(() => Math.round(zoom.value * 100))
const svgW = computed(() => Math.max(1, Math.floor(cpcLayout.value.width * zoom.value)))
const svgH = computed(() => Math.max(1, Math.floor(cpcLayout.value.height * zoom.value)))
let resizeObserver: ResizeObserver | undefined

function measureFit() {
  const el = scrollRef.value
  if (!el) return
  const styles = getComputedStyle(el)
  const width = el.clientWidth - (parseFloat(styles.paddingLeft) || 0) - (parseFloat(styles.paddingRight) || 0)
  if (!width || !cpcLayout.value.width) return
  fitZoom.value = Math.max(0.35, Math.min(1.4, width / cpcLayout.value.width))
  if (autoFit.value) zoom.value = fitZoom.value
}
function zoomBy(delta: number) {
  autoFit.value = false
  zoom.value = Math.min(2, Math.max(0.4, Math.round((zoom.value + delta) * 100) / 100))
}
function resetZoom() {
  autoFit.value = false
  zoom.value = 1
}
function fitWidth() {
  autoFit.value = true
  zoom.value = fitZoom.value
  void nextTick(measureFit)
}
function onWheel(event: WheelEvent) {
  if (!event.deltaY) return
  event.preventDefault()
  autoFit.value = false
  zoom.value = Math.min(2, Math.max(0.4, Math.round((zoom.value - event.deltaY * 0.001) * 1000) / 1000))
}
function toggleFull() {
  full.value = !full.value
  void nextTick(measureFit)
}
function onKey(event: KeyboardEvent) {
  if (event.key === 'Escape' && asideOpen.value) {
    asideOpen.value = false
    return
  }
  if (event.key === 'Escape' && full.value) full.value = false
}
onMounted(() => {
  window.addEventListener('keydown', onKey)
  document.addEventListener('click', onDocumentClick, true)
  resizeObserver = new ResizeObserver(() => measureFit())
  if (scrollRef.value) resizeObserver.observe(scrollRef.value)
  void nextTick(measureFit)
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKey)
  document.removeEventListener('click', onDocumentClick, true)
  resizeObserver?.disconnect()
  layoutHeightAnimation?.cancel()
})
watch(() => [cpcLayout.value.width, cpcLayout.value.height, props.hierarchy.length], () => void nextTick(measureFit))
watch(
  cpcLayout,
  (next, previous) => {
    if (!previous || !sizer.value) return
    if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return
    const oldHeight = previous.height * zoom.value
    const newHeight = next.height * zoom.value
    if (Math.abs(oldHeight - newHeight) < 0.5) return
    layoutHeightAnimation?.cancel()
    layoutHeightAnimation = sizer.value.animate(
      [{ height: `${oldHeight}px` }, { height: `${newHeight}px` }],
      { duration: 260, easing: 'cubic-bezier(0.22, 1, 0.36, 1)' },
    )
  },
  { flush: 'post' },
)
</script>

<template>
  <div class="capability-cpc" :class="{ 'is-full': full }">
    <section class="panel cpc-panel" aria-label="业务能力全景 CPC 树形图">
      <div class="cpc-bar">
        <label class="search cpc-search">
          <Search :size="15" aria-hidden="true" />
          <input v-model="query" type="search" placeholder="查找能力名称或编码" aria-label="查找能力节点" @keydown.esc="query = ''" />
        </label>
        <span v-if="cpcMatch" class="cpc-match" :class="{ 'is-empty': !cpcMatch.matched.size }">
          {{ cpcMatch.matched.size ? `高亮匹配 ${cpcMatch.matched.size} 项` : '未找到匹配节点' }}
        </span>
        <span class="cpc-hint">显示 {{ cpcLayout.boxes.length }} / {{ cpcData.nodes.length }} 个节点</span>
        <span class="cpc-spacer"></span>
        <button v-if="expandableKeys.length && !cpcMatch" type="button" class="button cpc-toggle" :title="allExpanded ? '收起全部三级能力，保留到二级能力' : '展开全部三级能力'" @click="toggleAllExpanded">
          {{ allToggleLabel }}
        </button>
        <div class="cpc-zoom" role="group" aria-label="缩放控制">
          <button type="button" class="cz-btn" title="缩小" aria-label="缩小" @click="zoomBy(-0.1)"><Minus :size="14" aria-hidden="true" /></button>
          <button type="button" class="cz-val" title="重置为 100%" @click="resetZoom">{{ zoomPercent }}%</button>
          <button type="button" class="cz-btn" title="放大" aria-label="放大" @click="zoomBy(0.1)"><Plus :size="14" aria-hidden="true" /></button>
        </div>
        <button type="button" class="button cpc-toggle" :class="{ 'is-on': autoFit }" title="按面板宽度自动适配整张图" @click="fitWidth">
          <Maximize2 :size="14" aria-hidden="true" /><span>适应宽度</span>
        </button>
        <button type="button" class="button cpc-toggle" :class="{ 'is-on': full }" :title="full ? '退出全屏' : '全屏沉浸式展示能力全景树形图'" @click="toggleFull">
          <Shrink v-if="full" :size="14" aria-hidden="true" /><Expand v-else :size="14" aria-hidden="true" /><span>{{ full ? '退出全屏' : '全屏展示' }}</span>
        </button>
      </div>
      <div class="cpc-body">
        <div class="cpc-main">
          <header class="cpc-head">
            <div class="cpc-title-line">
              <h3 class="cpc-title">{{ cpcModel.title }}</h3>
              <p class="cpc-counts">{{ cpcModel.subtitle }}</p>
            </div>
            <div class="cpc-rule" aria-hidden="true"></div>
          </header>
          <div ref="scrollRef" class="cpc-scroll" @wheel="onWheel">
            <div ref="sizer" class="cpc-sizer" :style="{ width: svgW + 'px', height: svgH + 'px' }">
              <MarketCpcSvg
                :layout="cpcLayout"
                :boxes="cpcBoxes"
                :svg-w="svgW"
                :svg-h="svgH"
                :model-title="cpcModel.title"
                :expansion="cpcExpansion"
                :animate-layout="true"
                @pick="pickBox"
                @toggle-expand="toggleExpanded"
              />
            </div>
          </div>
        </div>
        <aside class="cpc-aside" :class="{ 'is-open': asideOpen }" :aria-hidden="!asideOpen" aria-label="节点速览">
          <div class="aside-inner">
            <div class="aside-head">
              <span class="aside-title">节点速览</span>
              <button type="button" class="cap-pv-close" title="收起节点速览" aria-label="收起节点速览" @click="closeAside">
                <X :size="15" aria-hidden="true" />
              </button>
            </div>
            <div v-if="cpcPreview" class="cap-pv-wrap">
              <div ref="asideBody" class="cpc-aside-body cap-pv">
              <div class="cap-pv-head">
                <span class="cap-pv-level">{{ cpcPreview.level }}</span>
                <code v-if="cpcPreview.code" class="cap-pv-code">{{ cpcPreview.code }}</code>
              </div>
              <h4 class="cap-pv-name">{{ cpcPreview.name }}</h4>
              <p v-if="cpcPreview.path" class="cap-pv-path">{{ cpcPreview.path }}</p>
              <dl class="cap-pv-stats">
                <div v-for="row in cpcPreview.stats" :key="row.label">
                  <dt>{{ row.label }}</dt>
                  <dd :class="row.tone ? `is-${row.tone}` : ''">{{ row.value }}</dd>
                </div>
              </dl>
              <section v-for="section in cpcPreview.sections" :key="section.label" class="cap-pv-sec">
                <h5>{{ section.label }}</h5>
                <p>{{ section.text }}</p>
              </section>
              <section v-if="cpcPreview.children.length" class="cap-pv-sec">
                <h5>{{ cpcPreview.childrenLabel }} <em>{{ cpcPreview.children.length }}</em></h5>
                <div class="cap-pv-list">
                  <button v-for="child in cpcPreview.children" :key="child.key" type="button" class="cap-pv-item" @click="previewChild(child.key)">
                    <span class="cap-pv-item-main"><b>{{ child.name }}</b><small>{{ child.meta }}</small></span>
                    <span class="cap-pv-arrow" aria-hidden="true">›</span>
                  </button>
                </div>
              </section>
              </div>
              <div v-if="cpcPreview.actionLabel" class="cap-pv-foot">
                <button type="button" class="button primary cap-pv-go" @click="goFromPreview">{{ cpcPreview.actionLabel }}</button>
              </div>
            </div>
          </div>
        </aside>
      </div>
    </section>
  </div>
</template>

<style scoped>
.capability-cpc { display: flex; min-width: 0; }
.capability-cpc.is-full { position: fixed; inset: 0; z-index: 2200; padding: 14px; background: #f2f5f9; }
.cpc-panel { flex: 1; min-width: 0; overflow: clip; display: flex; flex-direction: column; }
.cpc-bar { flex: none; display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding: 10px 14px; border-bottom: 1px solid var(--line); }
.cpc-search { flex: 0 1 250px; }
.cpc-match { display: inline-flex; align-items: center; height: 22px; padding: 0 8px; border-radius: 999px; background: #fff7e6; color: #a86200; font-size: 11.5px; font-weight: 600; white-space: nowrap; }
.cpc-match.is-empty { background: #f3f4f6; color: #6b7686; }
.cpc-hint { min-width: 0; overflow: hidden; color: var(--muted); font-size: 12px; text-overflow: ellipsis; white-space: nowrap; }
.cpc-spacer { margin-left: auto; }
.cpc-zoom { display: inline-flex; align-items: center; height: 32px; border: 1px solid #e3e6ec; border-radius: 6px; background: var(--surface); overflow: hidden; }
.cz-btn, .cz-val { border: 0; background: none; height: 30px; display: inline-flex; align-items: center; justify-content: center; padding: 0 8px; font-size: 12px; color: var(--ink); cursor: pointer; }
.cz-val { min-width: 48px; font-variant-numeric: tabular-nums; border-left: 1px solid var(--line); border-right: 1px solid var(--line); }
.cz-btn:hover, .cz-val:hover { background: var(--selected-surface); color: var(--action); }
.cpc-toggle.is-on { background: var(--selected-surface); border-color: #ecb3b3; color: var(--action); }
.cpc-body { display: flex; position: relative; min-height: 0; }
.cpc-main { flex: 1; min-width: 0; display: flex; flex-direction: column; min-height: 0; }
.cpc-head { flex: none; padding: 14px 20px 12px; border-bottom: 1px solid var(--line); background: linear-gradient(180deg, #fffafa 0%, #fff 100%); }
.cpc-title-line { display: flex; align-items: baseline; flex-wrap: wrap; gap: 2px 12px; }
.cpc-title { margin: 0; font-size: 18px; font-weight: 700; color: #a30000; letter-spacing: 0.3px; line-height: 26px; }
.cpc-counts { margin: 0; font-size: 12px; color: var(--muted); line-height: 18px; }
.cpc-rule { height: 3px; border-radius: 2px; margin: 8px 0 0; background: linear-gradient(90deg, #a80000, #c81c1c 52%, #eab3b3); }
.cpc-scroll { min-width: 0; min-height: 300px; max-height: calc(100dvh - 300px); overflow: auto; padding: 2px 10px 12px; background: var(--surface); }
.cpc-sizer { margin: 0 auto; }
.is-full .cpc-panel { min-height: 0; }
.is-full .cpc-body { flex: 1; }
.is-full .cpc-main { min-height: 0; }
.is-full .cpc-scroll { flex: 1; max-height: none; }

/* 节点速览：参考市场 CPC 的右侧缓冲抽屉，先看摘要再决定进入目录或详情。 */
.cpc-aside {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: 2;
  width: 340px;
  border-left: 1px solid var(--line);
  background: var(--surface);
  box-shadow: -10px 0 24px rgba(20, 30, 50, 0.08);
  opacity: 0;
  visibility: hidden;
  pointer-events: none;
  transform: translateX(100%);
  transition: transform 0.34s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.34s cubic-bezier(0.22, 1, 0.36, 1), visibility 0s linear 0.34s;
}
.cpc-aside.is-open {
  opacity: 1;
  visibility: visible;
  pointer-events: auto;
  transform: none;
  transition: transform 0.34s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.34s cubic-bezier(0.22, 1, 0.36, 1), visibility 0s linear 0s;
}
.aside-inner {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  transform: translateX(18px);
  transition: transform 0.42s cubic-bezier(0.22, 1, 0.36, 1);
}
.cpc-aside.is-open .aside-inner { transform: none; }
.aside-head {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 8px 8px 16px;
  border-bottom: 1px solid var(--line);
}
.aside-title { font-size: 13px; font-weight: 600; color: var(--ink); }
.cap-pv-close {
  display: inline-grid;
  place-items: center;
  width: 26px;
  height: 26px;
  border: 0;
  border-radius: 5px;
  background: none;
  color: #718096;
  cursor: pointer;
}
.cap-pv-close:hover { background: var(--selected-surface); color: var(--action); }
.cpc-aside-body { flex: 1; min-height: 0; overflow: auto; }
.cap-pv-wrap { display: flex; flex: 1; flex-direction: column; min-height: 0; }
.cap-pv { display: flex; flex-direction: column; align-items: stretch; gap: 12px; padding: 16px 16px 16px; }
.cap-pv-head { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.cap-pv-level {
  display: inline-flex;
  align-items: center;
  padding: 2px 7px;
  border: 1px solid #f0d0d0;
  border-radius: 999px;
  background: #fdf0f0;
  color: #a30000;
  font-size: 10.5px;
  font-weight: 700;
  line-height: 1.5;
}
.cap-pv-code {
  padding: 1px 5px;
  border-radius: 4px;
  background: #f4f6fa;
  color: #738195;
  font-family: var(--font-mono);
  font-size: 10.5px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.cap-pv-name { margin: 0; color: #1f2d3d; font-size: 16px; font-weight: 700; line-height: 1.45; overflow-wrap: anywhere; }
.cap-pv-path { margin: -6px 0 0; color: #8a96a8; font-size: 11px; line-height: 1.5; }
.cap-pv-stats { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 6px; margin: 0; }
.cap-pv-stats > div { min-width: 0; padding: 8px 9px; border: 1px solid #e4e9f0; border-radius: 8px; background: #fff; }
.cap-pv-stats dt { color: #8a96a8; font-size: 10.5px; line-height: 1.4; }
.cap-pv-stats dd { margin: 2px 0 0; color: #334155; font-size: 12.5px; font-weight: 700; line-height: 1.45; overflow-wrap: anywhere; }
.cap-pv-stats dd.is-done { color: #16825d; }
.cap-pv-stats dd.is-pending { color: #b4690e; }
.cap-pv-sec { min-width: 0; }
.cap-pv-sec h5 { display: flex; align-items: center; gap: 6px; margin: 0 0 6px; color: #455468; font-size: 12px; font-weight: 700; line-height: 1.5; }
.cap-pv-sec h5 em { padding: 1px 6px; border-radius: 999px; background: #f1f4f8; color: #8592a3; font-size: 10px; font-style: normal; }
.cap-pv-sec p { margin: 0; color: #5b6879; font-size: 12px; line-height: 1.75; overflow-wrap: anywhere; white-space: pre-wrap; }
.cap-pv-list { display: flex; flex-direction: column; gap: 4px; }
.cap-pv-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-width: 0;
  padding: 7px 8px;
  border: 1px solid #e3e8ef;
  border-radius: 7px;
  background: #fbfcfd;
  color: #334155;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}
.cap-pv-item:hover { border-color: #ecc0c0; background: #fff7f7; }
.cap-pv-item:focus-visible { outline: 2px solid rgba(192, 0, 0, 0.28); outline-offset: 1px; }
.cap-pv-item-main { display: flex; flex: 1; flex-direction: column; gap: 2px; min-width: 0; }
.cap-pv-item-main b { color: #2c3c4f; font-size: 12px; font-weight: 600; line-height: 1.45; overflow-wrap: anywhere; }
.cap-pv-item-main small { color: #8a96a8; font-size: 10px; line-height: 1.4; overflow-wrap: anywhere; }
.cap-pv-arrow { flex: none; color: #b6a0a0; font-size: 16px; line-height: 1; }
.cap-pv-foot { display: flex; flex: none; flex-direction: column; gap: 7px; padding: 10px 16px 12px; border-top: 1px solid #e7ebf1; background: #fff; }
.cap-pv-go { width: 100%; min-height: 34px; justify-content: center; }
@media (max-width: 1080px) {
  .cpc-aside { z-index: 3; width: min(340px, 86vw); box-shadow: var(--overlay); }
}
@media (prefers-reduced-motion: reduce) {
  .cpc-main,
  .cpc-aside,
  .cpc-aside.is-open,
  .aside-inner { transition: none; }
}
</style>
