<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Expand, Maximize2, Minus, Plus, Search, Shrink } from 'lucide-vue-next'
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
const cpcData = computed(() => {
  const nodes: { key: string; name: string; code: string; level: number; definition?: string }[] = [
    {
      key: ROOT_KEY,
      name: '业务能力全景',
      code: 'BUSINESS_CAPABILITY',
      level: 0,
      definition: '以业务能力根节点为起点，按一级能力、二级能力、三级能力展开。点击分组可进入对应能力目录，点击三级能力查看详情。',
    },
  ]
  const parents: Record<string, string | undefined> = {}
  const meta = new Map<string, NodeMeta>([ [ROOT_KEY, { type: 'root' }] ])
  for (const l1 of props.hierarchy) {
    const l1Key = `l1:${encodeURIComponent(l1.name)}`
    nodes.push({ key: l1Key, name: l1.name, code: '', level: 1, definition: `一级能力 · 下辖 ${l1.groups.length} 个二级能力、${l1.total} 项三级能力，已实现 ${l1.done} 项。` })
    parents[l1Key] = ROOT_KEY
    meta.set(l1Key, { type: 'l1', l1: l1.name })
    for (const l2 of l1.groups) {
      const l2Key = `l2:${encodeURIComponent(l1.name)}/${encodeURIComponent(l2.name)}`
      nodes.push({ key: l2Key, name: l2.name, code: '', level: 2, definition: `二级能力 · 下辖 ${l2.items.length} 项三级能力，已实现 ${l2.done} 项。` })
      parents[l2Key] = l1Key
      meta.set(l2Key, { type: 'l2', l1: l1.name, l2: l2.name })
      for (const cap of l2.items) {
        const key = `cap:${cap.id}`
        nodes.push({
          key,
          name: cap.name,
          code: cap.code,
          level: 3,
          definition: [cap.purpose, cap.definition].filter(Boolean).join(' '),
        })
        parents[key] = l2Key
        meta.set(key, { type: 'cap', capability: cap })
      }
    }
  }
  return { nodes, parents, meta }
})
const l2Count = computed(() => props.hierarchy.reduce((count, group) => count + group.groups.length, 0))
const capCount = computed(() => props.hierarchy.reduce((count, group) => count + group.total, 0))
const cpcModel = computed(() => {
  const base = buildCpc({ category: '业务能力', nodes: cpcData.value.nodes, parents: cpcData.value.parents })
  const labels = ['业务能力根节点 L0', '一级能力 L1', '二级能力 L2', '三级能力 L3']
  return {
    ...base,
    title: '业务能力全景图',
    subtitle: `1 个业务能力根节点 · ${props.hierarchy.length} 个一级能力 · ${l2Count.value} 个二级能力 · ${capCount.value} 项三级能力（L0 → L1 → L2 → L3）`,
    description: '按业务能力根节点 → 一级能力 → 二级能力 → 三级能力逐层展开；点击分组进入对应能力目录，点击三级能力查看详情。',
    legend: base.legend.map((item, index) => ({ ...item, label: labels[index] || item.label })),
  }
})
const cpcLayout = computed(() => layoutCpc(cpcModel.value))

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

function pickBox(box: CpcBox) {
  const target = cpcData.value.meta.get(box.nodeKey)
  if (!target) return
  activeKey.value = box.nodeKey
  if (target.type === 'cap' && target.capability) emit('select', target.capability)
  else if (target.type === 'l2' && target.l1 && target.l2) emit('openGroup', target.l1, target.l2)
  else if (target.type === 'l1' && target.l1) emit('openGroup', target.l1)
}

const scrollRef = ref<HTMLElement | null>(null)
const zoom = ref(1)
const fitZoom = ref(1)
const autoFit = ref(true)
const full = ref(false)
const zoomPercent = computed(() => Math.round(zoom.value * 100))
const svgW = computed(() => Math.max(1, Math.round(cpcLayout.value.width * zoom.value)))
const svgH = computed(() => Math.max(1, Math.round(cpcLayout.value.height * zoom.value)))
let resizeObserver: ResizeObserver | undefined

function measureFit() {
  const width = scrollRef.value?.clientWidth || 0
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
  if (event.key === 'Escape' && full.value) full.value = false
}
onMounted(() => {
  window.addEventListener('keydown', onKey)
  resizeObserver = new ResizeObserver(() => measureFit())
  if (scrollRef.value) resizeObserver.observe(scrollRef.value)
  void nextTick(measureFit)
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKey)
  resizeObserver?.disconnect()
})
watch(() => [cpcLayout.value.width, cpcLayout.value.height, props.hierarchy.length], () => void nextTick(measureFit))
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
        <span class="cpc-hint">点击节点查看详情 · 点击分组进入能力目录 · 滚轮缩放画布</span>
        <span class="cpc-spacer"></span>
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
            <p class="cpc-def">{{ cpcModel.description }}</p>
          </header>
          <div ref="scrollRef" class="cpc-scroll" @wheel="onWheel">
            <div class="cpc-sizer" :style="{ width: svgW + 'px', height: svgH + 'px' }">
              <MarketCpcSvg
                :layout="cpcLayout"
                :boxes="cpcBoxes"
                :svg-w="svgW"
                :svg-h="svgH"
                :model-title="cpcModel.title"
                @pick="pickBox"
              />
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.capability-cpc { display: flex; min-width: 0; animation: model-switch-in 0.2s cubic-bezier(0.2, 0.75, 0.25, 1) both; }
.capability-cpc.is-full { position: fixed; inset: 0; z-index: 2200; padding: 14px; background: #f2f5f9; }
.cpc-panel { flex: 1; min-width: 0; overflow: clip; display: flex; flex-direction: column; }
.cpc-bar { flex: none; display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding: 10px 14px; border-bottom: 1px solid var(--line); }
.cpc-search { flex: 0 1 250px; }
.cpc-match { display: inline-flex; align-items: center; height: 22px; padding: 0 8px; border-radius: 999px; background: #fff7e6; color: #a86200; font-size: 11.5px; font-weight: 600; white-space: nowrap; }
.cpc-match.is-empty { background: #f3f4f6; color: #6b7686; }
.cpc-hint { color: var(--muted); font-size: 12px; }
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
.cpc-rule { height: 3px; border-radius: 2px; margin: 8px 0; background: linear-gradient(90deg, #a80000, #c81c1c 52%, #eab3b3); }
.cpc-def { margin: 0; font-size: 12.5px; color: #5a6473; line-height: 1.75; }
.cpc-scroll { min-width: 0; min-height: 300px; max-height: calc(100dvh - 300px); overflow: auto; padding: 2px 10px 12px; background: var(--surface); }
.cpc-sizer { margin: 0 auto; }
.is-full .cpc-panel { min-height: 0; }
.is-full .cpc-body { flex: 1; }
.is-full .cpc-main { min-height: 0; }
.is-full .cpc-scroll { flex: 1; max-height: none; }
</style>
