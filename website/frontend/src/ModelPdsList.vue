<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  clampNumber,
  percentileUnits,
  useResizableColumns,
  type ListColumnSpec,
} from './listColumnResize'

export interface PdsListRow {
  id: string
  code: string
  name: string
  level?: string
  purpose?: string
  definition?: string
  scope?: string
}

type PdsListColumnKey = 'level' | 'code' | 'name' | 'pds'

const props = withDefaults(defineProps<{
  rows: PdsListRow[]
  measureRows?: PdsListRow[]
  emptyText?: string
  levelLabel?: string
  resizeKey?: string
}>(), { emptyText: '暂无数据', levelLabel: '层级', resizeKey: 'default' })
const emit = defineEmits<{ select: [row: PdsListRow] }>()

const columnSpecs: readonly ListColumnSpec<PdsListColumnKey>[] = [
  { key: 'level', min: 64, max: 120 },
  { key: 'code', min: 104, max: 220 },
  { key: 'name', min: 112, max: 320 },
  { key: 'pds', min: 320, max: 2400 },
]
const columns = computed(() => [
  { key: 'level' as const, label: props.levelLabel, className: 'pds-col-level' },
  { key: 'code' as const, label: '编号', className: 'pds-col-code' },
  { key: 'name' as const, label: '名称', className: 'pds-col-name' },
  { key: 'pds' as const, label: 'PDS', className: 'pds-col-pds' },
])
const wrapRef = ref<HTMLElement | null>(null)
const resizeKey = computed(() => props.resizeKey || 'default')
const widthRows = computed(() => props.measureRows?.length ? props.measureRows : props.rows)

function computeAutoWidths(available: number): Record<PdsListColumnKey, number> {
  const target = available > 0 ? available : 1100
  const levelUnits = Math.max(
    percentileUnits(widthRows.value.map((row) => row.level || '—')),
    percentileUnits([props.levelLabel]),
  )
  const codeUnits = Math.max(
    percentileUnits(widthRows.value.map((row) => row.code || '—')),
    percentileUnits(['编号']),
  )
  const nameUnits = Math.max(
    percentileUnits(widthRows.value.map((row) => row.name || '—')),
    percentileUnits(['名称']),
  )
  const level = clampNumber(Math.round(levelUnits * 10.5 + 44), 64, 120)
  const code = clampNumber(Math.round(codeUnits * 11.5 + 36), 104, 220)
  const name = clampNumber(Math.round(nameUnits * 13.5 + 38), 112, 320)
  const pds = clampNumber(target - level - code - name, 320, 2400)
  return { level, code, name, pds }
}

const { widths, tableWidth, resizing, startResize, nudge, resetWidths } = useResizableColumns<PdsListColumnKey>({
  storageKey: () => resizeKey.value,
  wrapRef,
  columns: columnSpecs,
  computeAuto: computeAutoWidths,
  flexKey: 'pds',
})

function choose(event: KeyboardEvent, row: PdsListRow) {
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    emit('select', row)
  }
}
</script>

<template>
  <div ref="wrapRef" class="pds-list-wrap" :class="{ 'is-resizing': resizing }">
    <table v-if="rows.length" class="pds-list-table" :style="{ width: `${tableWidth}px` }" aria-label="数据列表">
      <colgroup>
        <col v-for="column in columns" :key="column.key" :style="{ width: `${widths[column.key]}px` }" />
      </colgroup>
      <thead>
        <tr>
          <th v-for="column in columns" :key="column.key" :class="column.className">
            {{ column.label }}
            <span
              class="pds-col-resizer"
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
          class="pds-row"
          :aria-label="`查看详情 ${row.name}`"
          @click="emit('select', row)"
          @keydown="choose($event, row)"
        >
          <td class="pds-level"><span>{{ row.level || '—' }}</span></td>
          <td class="pds-code">{{ row.code || '—' }}</td>
          <td class="pds-name">{{ row.name || '—' }}</td>
          <td class="pds-cell">
            <p class="pds-line" :title="row.purpose || ''"><b>P</b><span>{{ row.purpose || '—' }}</span></p>
            <p class="pds-line" :title="row.definition || ''"><b>D</b><span>{{ row.definition || '—' }}</span></p>
            <p class="pds-line" :title="row.scope || ''"><b>S</b><span>{{ row.scope || '—' }}</span></p>
          </td>
        </tr>
      </tbody>
    </table>
    <div v-else class="pds-list-empty">{{ emptyText }}</div>
  </div>
</template>

<style scoped>
.pds-list-wrap { min-width: 0; overflow-x: auto; }
.pds-list-wrap.is-resizing { cursor: col-resize; user-select: none; }
.pds-list-table { border-collapse: collapse; table-layout: fixed; }
.pds-list-table th {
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
.pds-col-resizer {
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
.pds-col-resizer::after {
  content: '';
  position: absolute;
  top: 22%;
  right: 0;
  bottom: 22%;
  width: 1px;
  background: #dbe4ee;
  transition: background-color 0.15s ease, width 0.15s ease;
}
.pds-col-resizer:hover::after,
.pds-col-resizer:focus-visible::after,
.pds-list-wrap.is-resizing .pds-col-resizer:active::after {
  width: 2px;
  background: #7a9bbd;
}
.pds-row { cursor: pointer; outline: none; border-bottom: 1px solid #edf1f5; transition: background-color 0.13s ease; }
.pds-row:hover { background: #f6faff; }
.pds-row:focus-visible { background: #f0f7fd; box-shadow: inset 0 0 0 2px rgba(79, 123, 181, 0.25); }
.pds-row td { padding: 9px 12px; vertical-align: top; }
.pds-code { color: #71849a; font-family: var(--font-mono); font-size: 11.5px; line-height: 1.7; overflow-wrap: anywhere; }
.pds-level { white-space: nowrap; }
.pds-level span { display: inline-flex; align-items: center; padding: 1px 6px; border-radius: 999px; background: #edf4fa; color: #4f708c; font-size: 10.5px; font-weight: 600; line-height: 1.65; }
.pds-name { color: #243a52; font-size: 13px; font-weight: 600; line-height: 1.65; overflow-wrap: anywhere; }
.pds-cell { min-width: 0; }
.pds-line {
  display: flex;
  align-items: baseline;
  gap: 6px;
  min-width: 0;
  margin: 0;
  color: #546b82;
  font-size: 12px;
  line-height: 1.75;
}
.pds-line + .pds-line { margin-top: 1px; }
.pds-line b {
  flex: none;
  width: 12px;
  color: #8a6a43;
  font-size: 10px;
  font-weight: 700;
  line-height: 21px;
}
.pds-line span { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pds-list-empty { padding: 36px 16px; color: #8998aa; font-size: 12.5px; text-align: center; }
</style>
