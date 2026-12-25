<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import type { CpcBox, CpcBoxView, CpcLayout } from './marketCpc'

const props = defineProps<{
  layout: CpcLayout
  boxes: CpcBoxView[]
  svgW: number
  svgH: number
  modelTitle: string
  editable?: boolean
  structured?: boolean
  sorting?: boolean
  sortAxis?: Record<string, 'x' | 'y'>
  draggingKey?: string
  expansion?: Record<string, { expanded: boolean; count: string; label: string }>
  animateLayout?: boolean
}>()

const emit = defineEmits<{
  pick: [box: CpcBox]
  press: [box: CpcBox, event: PointerEvent]
  'toggle-expand': [key: string]
}>()

const dragging = computed(() => props.draggingKey || '')
const svgRoot = ref<SVGSVGElement>()

watch(
  () => props.boxes,
  (next, previous) => {
    if (!props.animateLayout || !previous?.length) return
    const oldByKey = new Map(previous.map((item) => [item.box.nodeKey, item.box]))
    void nextTick(() => {
      const root = svgRoot.value
      if (!root || window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return
      const nodes = new Map(
        Array.from(root.querySelectorAll<SVGGElement>('[data-node-key]')).map((el) => [el.dataset.nodeKey || '', el]),
      )
      for (const item of next) {
        const el = nodes.get(item.box.nodeKey)
        if (!el) continue
        el.getAnimations().forEach((animation) => animation.cancel())
        const old = oldByKey.get(item.box.nodeKey)
        if (old) {
          const moved = Math.abs(old.x - item.box.x) > 0.1 || Math.abs(old.y - item.box.y) > 0.1
          const resized = Math.abs(old.w - item.box.w) > 0.1 || Math.abs(old.h - item.box.h) > 0.1
          if (moved || resized) {
            const scale = resized ? ` scale(${old.w / item.box.w}, ${old.h / item.box.h})` : ''
            el.animate(
              [
                { transform: `translate(${old.x}px, ${old.y}px)${scale}` },
                { transform: `translate(${item.box.x}px, ${item.box.y}px)` },
              ],
              { duration: 260, easing: 'cubic-bezier(0.22, 1, 0.36, 1)' },
            )
          }
        } else {
          const tx = item.box.x
          const ty = item.box.y
          el.animate(
            [
              { opacity: 0, transform: `translate(${tx}px, ${ty - 4}px)` },
              { opacity: 1, transform: `translate(${tx}px, ${ty}px)` },
            ],
            { duration: 220, easing: 'ease-out' },
          )
        }
      }
    })
  },
  { flush: 'post' },
)

function press(box: CpcBox, event: Event) {
  emit('press', box, event as PointerEvent)
}
</script>

<template>
  <svg
    ref="svgRoot"
    class="cpc-svg"
    :class="{ 'is-editable': editable, 'is-structured': structured, 'is-sorting': sorting }"
    :width="svgW"
    :height="svgH"
    :viewBox="`0 0 ${layout.width} ${layout.height}`"
    role="img"
    :aria-label="modelTitle"
  >
    <defs>
      <linearGradient id="cpcRoot" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0" stop-color="#d9241f" />
        <stop offset="0.55" stop-color="#b40000" />
        <stop offset="1" stop-color="#940000" />
      </linearGradient>
      <linearGradient id="cpcGroup" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0" stop-color="#cf1f1a" />
        <stop offset="0.6" stop-color="#b10000" />
        <stop offset="1" stop-color="#980000" />
      </linearGradient>
      <linearGradient id="cpcItem" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0" stop-color="#fdf4f4" />
        <stop offset="1" stop-color="#f9e7e7" />
      </linearGradient>
    </defs>
    <rect x="0" y="0" :width="layout.width" :height="layout.height" fill="#ffffff" />
    <path
      v-if="layout.paths.root"
      :d="layout.paths.root"
      fill="none"
      stroke="#c23c3c"
      stroke-width="1.5"
      stroke-linecap="round"
      stroke-linejoin="round"
    />
    <path
      v-if="layout.paths.tree"
      :d="layout.paths.tree"
      fill="none"
      stroke="#d2a1a1"
      stroke-width="1.2"
      stroke-linecap="round"
      stroke-linejoin="round"
    />
    <text
      v-for="(t, i) in layout.texts"
      :key="'t' + i"
      :x="t.x"
      :y="t.y"
      :font-size="t.size"
      :font-weight="t.weight"
      :fill="t.fill"
      :text-anchor="t.anchor"
    >
      {{ t.text }}
    </text>
    <g
      v-for="v in boxes"
      :key="animateLayout ? v.box.nodeKey : v.box.key"
      :data-node-key="v.box.nodeKey"
      class="cpc-box"
      :class="[
        {
          'is-sel': v.sel,
          'is-match': v.matched,
          'is-dim': v.dim,
          'is-tint': !!v.box.fill,
          'is-drag': dragging === v.box.nodeKey,
          'axis-x': sortAxis?.[v.box.nodeKey] === 'x',
          'axis-y': sortAxis?.[v.box.nodeKey] === 'y',
        },
        'k-' + v.box.kind,
      ]"
      :transform="`translate(${v.box.x} ${v.box.y})`"
      tabindex="0"
      role="button"
      :aria-label="v.box.tooltip"
      :aria-pressed="v.sel"
      @click="emit('pick', v.box)"
      @pointerdown="press(v.box, $event)"
      @keydown.enter.prevent="emit('pick', v.box)"
      @keydown.space.prevent="emit('pick', v.box)"
    >
      <title>{{ v.box.tooltip }}</title>
      <rect
        class="bk"
        :width="v.box.w"
        :height="v.box.h"
        :rx="v.paint.radius"
        :fill="v.paint.fill"
        :stroke="v.paint.stroke"
        :stroke-width="v.paint.strokeWidth"
      />
      <rect
        v-if="v.white"
        class="ring"
        x="-1.5"
        y="-1.5"
        :width="v.box.w + 3"
        :height="v.box.h + 3"
        :rx="v.paint.radius + 1.5"
        fill="none"
        stroke="#ffffff"
        stroke-width="3"
      />
      <rect
        v-if="v.ring"
        class="ring"
        :x="v.ring.x"
        :y="v.ring.y"
        :width="v.ring.w"
        :height="v.ring.h"
        :rx="v.ring.rx"
        fill="none"
        :stroke="v.ring.stroke"
        :stroke-width="v.ring.sw"
      />
      <text
        v-for="(t, i) in v.texts"
        :key="i"
        :x="t.x"
        :y="t.y"
        :font-size="t.size"
        :font-weight="t.weight"
        :fill="t.fill"
        text-anchor="middle"
      >
        {{ t.text }}
      </text>
      <g
        v-if="expansion && expansion[v.box.nodeKey]"
        class="cpc-expand"
        :transform="`translate(${v.box.w - 16} ${Math.round(v.box.h / 2)})`"
        role="button"
        tabindex="0"
        :aria-label="expansion[v.box.nodeKey]?.label"
        :aria-expanded="expansion[v.box.nodeKey]?.expanded"
        @click.stop="emit('toggle-expand', v.box.nodeKey)"
        @pointerdown.stop.prevent
        @keydown.enter.stop.prevent="emit('toggle-expand', v.box.nodeKey)"
        @keydown.space.stop.prevent="emit('toggle-expand', v.box.nodeKey)"
      >
        <title>{{ expansion[v.box.nodeKey]?.label }}</title>
        <rect class="hit" x="-16" :y="-v.box.h / 2" width="32" :height="v.box.h" fill="transparent" />
        <circle class="bg" r="9" />
        <path v-if="!expansion[v.box.nodeKey]?.expanded" class="icon" d="M -4 -2 L 0 2 L 4 -2" />
        <path v-else class="icon" d="M -4 2 L 0 -2 L 4 2" />
        <text v-if="expansion[v.box.nodeKey]?.count" class="count" x="-15" y="3.5" text-anchor="end">{{ expansion[v.box.nodeKey]?.count }}</text>
      </g>
    </g>
  </svg>
</template>

<style scoped>
.cpc-svg {
  display: block;
  font-family: var(--font-sans);
  user-select: none;
}
.cpc-svg text {
  pointer-events: none;
}
.cpc-box {
  cursor: pointer;
}
.cpc-box:focus {
  outline: none;
}
.cpc-box .bk {
  transition: fill 0.12s, stroke 0.12s, filter 0.12s;
}
.cpc-box:hover .bk {
  filter: brightness(1.05);
}
.cpc-box.k-item:not(.is-sel):not(.is-match):not(.is-tint):hover .bk {
  fill: #fdeeee;
  stroke: #dd8f8f;
}
.cpc-box:focus-visible .bk {
  stroke: var(--action);
  stroke-width: 2;
}
.cpc-expand {
  cursor: pointer;
  outline: none;
}
.cpc-expand:focus { outline: none; }
.cpc-expand:focus-visible .bg { stroke: var(--action); stroke-width: 2; }
.cpc-expand .hit {
  pointer-events: all;
}
.cpc-expand .bg {
  transition: fill 0.14s ease, stroke 0.14s ease;
}
.cpc-expand .icon {
  fill: none;
  stroke-width: 1.8;
  stroke-linecap: round;
}
.cpc-expand .count {
  font-size: 10px;
  font-weight: 700;
  pointer-events: none;
}
.cpc-box.k-group .cpc-expand .bg {
  fill: rgba(255, 255, 255, 0.16);
  stroke: rgba(255, 255, 255, 0.78);
}
.cpc-box.k-group .cpc-expand:hover .bg {
  fill: rgba(255, 255, 255, 0.3);
}
.cpc-box.k-group .cpc-expand .icon {
  stroke: #fff;
}
.cpc-box.k-group .cpc-expand .count {
  fill: rgba(255, 255, 255, 0.88);
}
.cpc-box.k-item .cpc-expand .bg {
  fill: #fff;
  stroke: #d7a5a5;
}
.cpc-box.k-item .cpc-expand:hover .bg {
  fill: #fff5f5;
  stroke: #c86a6a;
}
.cpc-box.k-item .cpc-expand .icon {
  stroke: #951818;
}
.cpc-box.k-item .cpc-expand .count {
  fill: #9a5a5a;
}
.cpc-box.is-dim {
  opacity: 0.24;
  filter: grayscale(0.5);
}
.cpc-box.is-dim:hover {
  opacity: 0.6;
}
.cpc-box .ring {
  pointer-events: none;
}
.cpc-svg.is-editable .cpc-box {
  cursor: move;
  touch-action: none;
}
.cpc-svg.is-editable.is-structured .cpc-box {
  cursor: pointer;
}
.cpc-svg.is-editable.is-structured .cpc-box.axis-x {
  cursor: ew-resize;
}
.cpc-svg.is-editable.is-structured .cpc-box.axis-y {
  cursor: ns-resize;
}
.cpc-svg.is-editable .cpc-box.is-drag {
  cursor: grabbing;
}
.cpc-svg.is-editable .cpc-box.is-drag .bk {
  filter: drop-shadow(0 3px 6px rgba(15, 23, 42, 0.22));
}
.cpc-svg.is-sorting .cpc-box {
  transition: transform 0.16s cubic-bezier(0.22, 1, 0.36, 1);
}
@media (prefers-reduced-motion: reduce) {
  .cpc-svg.is-sorting .cpc-box {
    transition: none;
  }
}
</style>
