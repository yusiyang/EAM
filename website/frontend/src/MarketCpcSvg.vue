<script setup lang="ts">
import { computed } from 'vue'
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
}>()

const emit = defineEmits<{
  pick: [box: CpcBox]
  press: [box: CpcBox, event: PointerEvent]
}>()

const dragging = computed(() => props.draggingKey || '')

function press(box: CpcBox, event: Event) {
  emit('press', box, event as PointerEvent)
}
</script>

<template>
  <svg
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
      :key="v.box.key"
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
