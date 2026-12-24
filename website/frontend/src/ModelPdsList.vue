<script setup lang="ts">
export interface PdsListRow {
  id: string
  code: string
  name: string
  level?: string
  purpose?: string
  definition?: string
  scope?: string
}

withDefaults(defineProps<{
  rows: PdsListRow[]
  emptyText?: string
  levelLabel?: string
}>(), { emptyText: '暂无数据', levelLabel: '层级' })
const emit = defineEmits<{ select: [row: PdsListRow] }>()

function choose(event: KeyboardEvent, row: PdsListRow) {
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    emit('select', row)
  }
}
</script>

<template>
  <div class="pds-list-wrap">
    <table v-if="rows.length" class="pds-list-table" aria-label="数据列表">
      <thead>
        <tr>
          <th class="pds-col-level">{{ levelLabel }}</th>
          <th class="pds-col-code">编号</th>
          <th class="pds-col-name">名称</th>
          <th class="pds-col-pds">PDS</th>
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
.pds-list-table { width: 100%; min-width: 560px; border-collapse: collapse; table-layout: fixed; }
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
.pds-col-level { width: 84px; }
.pds-col-code { width: 180px; }
.pds-col-name { width: 24%; }
.pds-col-pds { width: auto; }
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
