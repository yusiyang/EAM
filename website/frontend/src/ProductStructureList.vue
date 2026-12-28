<script setup lang="ts">
export interface StructureListRow {
  id: string
  name: string
  meta?: string[]
  purpose?: string
  definition?: string
  scope?: string
}

withDefaults(defineProps<{
  rows: StructureListRow[]
  emptyText?: string
}>(), { emptyText: '暂无数据' })

const emit = defineEmits<{ select: [row: StructureListRow] }>()

function choose(event: KeyboardEvent, row: StructureListRow) {
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    emit('select', row)
  }
}
</script>

<template>
  <div class="sl-wrap">
    <table v-if="rows.length" class="sl-table" aria-label="产品结构列表">
      <thead>
        <tr>
          <th class="sl-col-main">基础信息</th>
          <th class="sl-col-pds">PDS</th>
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
.sl-table { width: 100%; min-width: 680px; border-collapse: collapse; table-layout: fixed; }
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
.sl-col-main { width: 31%; }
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
