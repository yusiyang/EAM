<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  clampNumber,
  percentileUnits,
  useResizableColumns,
  type ListColumnSpec,
} from './listColumnResize'

export interface StructureListRow {
  id: string
  name: string
  meta?: string[]
  purpose?: string
  definition?: string
  scope?: string
}

type StructureListColumnKey = 'main' | 'pds'

const props = withDefaults(defineProps<{
  rows: StructureListRow[]
  measureRows?: StructureListRow[]
  emptyText?: string
  resizeKey?: string
}>(), { emptyText: '暂无数据', resizeKey: 'product-structure' })

const emit = defineEmits<{ select: [row: StructureListRow] }>()

const columnSpecs: readonly ListColumnSpec<StructureListColumnKey>[] = [
  { key: 'main', min: 160, max: 420 },
  { key: 'pds', min: 320, max: 2400 },
]
const columns = computed(() => [
  { key: 'main' as const, label: '基础信息', className: 'sl-col-main' },
  { key: 'pds' as const, label: 'PDS', className: 'sl-col-pds' },
])
const wrapRef = ref<HTMLElement | null>(null)
const resizeKey = computed(() => props.resizeKey || 'product-structure')
const widthRows = computed(() => props.measureRows?.length ? props.measureRows : props.rows)

function computeAutoWidths(available: number): Record<StructureListColumnKey, number> {
  const target = available > 0 ? available : 1100
  const mainValues = widthRows.value.flatMap((row) => [
    row.name || '—',
    ...(row.meta || []).flatMap((item) => item.split('·').map((part) => part.trim())),
  ])
  const mainUnits = Math.max(percentileUnits(mainValues), percentileUnits(['基础信息']))
  const main = clampNumber(Math.round(mainUnits * 13.5 + 38), 160, 420)
  const pds = clampNumber(target - main, 320, 2400)
  return { main, pds }
}

const { widths, tableWidth, resizing, startResize, nudge, resetWidths } = useResizableColumns<StructureListColumnKey>({
  storageKey: () => resizeKey.value,
  wrapRef,
  columns: columnSpecs,
  computeAuto: computeAutoWidths,
  flexKey: 'pds',
})

function choose(event: KeyboardEvent, row: StructureListRow) {
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    emit('select', row)
  }
}
</script>

<template>
  <div ref="wrapRef" class="sl-wrap" :class="{ 'is-resizing': resizing }">
    <table v-if="rows.length" class="sl-table" :style="{ width: `${tableWidth}px` }" aria-label="产品结构列表">
      <colgroup>
        <col v-for="column in columns" :key="column.key" :style="{ width: `${widths[column.key]}px` }" />
      </colgroup>
      <thead>
        <tr>
          <th v-for="column in columns" :key="column.key" :class="column.className">
            {{ column.label }}
            <span
              class="sl-col-resizer"
              role="separator"
              aria-orientation="vertical"
              tabindex="0"
              :title="`拖拽调整“${column.label}”列宽，双击恢复默认`"
              :aria-label="`调整“${column.label}”列宽`"
              @pointerdown.stop.prevent="startResize(column.key, $event)"
              @dblclick.stop.prevent="resetWidths"
              @keydown.left.prevent="nudge(column.key, -16)"
              @keydown.right.prevent="nudge(column.key, 16)"
              @keydown.home.prevent="resetWidths"
            ></span>
          </th>
        </tr>
      </thead>
      <tbody>
        <tr
          v-for="row in rows"
          :key="row.id"
          tabindex="0"
          class="sl-row"
          :aria-label="`查看详情 ${row.name}`"
          @click="emit('select', row)"
          @keydown="choose($event, row)"
        >
          <td class="sl-main">
            <strong class="sl-name">{{ row.name || '—' }}</strong>
            <div v-if="row.meta?.length" class="sl-meta">
              <span v-for="item in row.meta" :key="item">{{ item }}</span>
            </div>
          </td>
          <td class="sl-pds-cell">
            <p class="sl-line" :title="row.purpose || ''"><b>P</b><span>{{ row.purpose || '—' }}</span></p>
            <p class="sl-line" :title="row.definition || ''"><b>D</b><span>{{ row.definition || '—' }}</span></p>
            <p class="sl-line" :title="row.scope || ''"><b>S</b><span>{{ row.scope || '—' }}</span></p>
          </td>
        </tr>
      </tbody>
    </table>
    <div v-else class="sl-empty">{{ emptyText }}</div>
  </div>
</template>

<style scoped>
.sl-wrap { min-width: 0; overflow-x: auto; }
.sl-wrap.is-resizing { cursor: col-resize; user-select: none; }
.sl-table { border-collapse: collapse; table-layout: fixed; }
.sl-table th {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 9px 12px;
  border-bottom: 1px solid #e5ebf2;
  background: #f8fafc;
  color: #6f8195;
  font-size: 11.5px;
  font-weight: 600;
  text-align: left;
  white-space: nowrap;
}
.sl-col-resizer {
  position: absolute;
  top: 0;
  right: 0;
  z-index: 2;
  width: 9px;
  height: 100%;
  cursor: col-resize;
  touch-action: none;
  user-select: none;
  outline: none;
}
.sl-col-resizer::after {
  content: '';
  position: absolute;
  top: 22%;
  right: 0;
  bottom: 22%;
  width: 1px;
  background: #dbe4ee;
  transition: background-color 0.15s ease, width 0.15s ease;
}
.sl-col-resizer:hover::after,
.sl-col-resizer:focus-visible::after,
.sl-wrap.is-resizing .sl-col-resizer:active::after {
  width: 2px;
  background: #7a9bbd;
}
.sl-row { cursor: pointer; outline: none; border-bottom: 1px solid #edf1f5; transition: background-color 0.13s ease; }
.sl-row:hover { background: #f7fafc; }
.sl-row:focus-visible { background: #f0f7fd; box-shadow: inset 0 0 0 2px rgba(79, 123, 181, 0.25); }
.sl-row td { padding: 11px 12px; vertical-align: top; }
.sl-main { min-width: 0; }
.sl-name { display: block; color: #243a52; font-size: 13px; font-weight: 600; line-height: 1.65; overflow-wrap: anywhere; }
.sl-meta { display: flex; flex-wrap: wrap; gap: 4px 6px; margin-top: 4px; }
.sl-meta span { color: #7f91a5; font-size: 10.5px; line-height: 1.55; }
.sl-meta span + span::before { content: '·'; margin-right: 6px; color: #b1bdc9; }
.sl-pds-cell { min-width: 0; }
.sl-line { display: flex; align-items: baseline; gap: 6px; min-width: 0; margin: 0; color: #546b82; font-size: 12px; line-height: 1.75; }
.sl-line + .sl-line { margin-top: 1px; }
.sl-line b { flex: none; width: 12px; color: #8a6a43; font-size: 10px; font-weight: 700; line-height: 21px; }
.sl-line span { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sl-empty { padding: 36px 16px; color: #8998aa; font-size: 12.5px; text-align: center; }
</style>
