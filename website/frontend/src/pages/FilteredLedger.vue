<script setup lang="ts" generic="T">
import { computed, ref, shallowRef } from 'vue'
import { download, user } from '../api'
import { matches, text } from '../ui'

const props = defineProps<{
  title: string; rows: T[]; columns: string[]; cells: (row: T) => unknown[]
  filters?: string[]; date?: string; preset?: string
}>()
const query = ref(''), start = ref(''), end = ref(''), page = ref(1)
const selected = ref<Record<string, string>>({})
const saved = shallowRef(false)
const key = computed(() => `eam.report.${user.value?.id}.${props.preset}`)
function save() {
  localStorage.setItem(key.value, JSON.stringify({ query: query.value, start: start.value, end: end.value, selected: selected.value }))
  saved.value = true
}
function restore() {
  const value = JSON.parse(localStorage.getItem(key.value) || '{}')
  query.value = value.query || ''; start.value = value.start || ''; end.value = value.end || ''; selected.value = value.selected || {}
}
if (props.preset) restore()
const entries = computed(() => props.rows.map(row => ({ row, values: props.cells(row).map(text) })))
const options = computed(() => (props.filters || []).map(name => {
  const index = props.columns.indexOf(name)
  return { name, index, values: [...new Set(entries.value.map(item => item.values[index]))].sort() }
}))
const filtered = computed(() => entries.value.filter(({ values }) => {
  const date = props.date && values[props.columns.indexOf(props.date)]?.slice(0, 10)
  return (!start.value || !!date && date >= start.value && date !== '—') && (!end.value || !!date && date <= end.value)
    && options.value.every(({ name, index }) => !selected.value[name] || selected.value[name] === values[index]) && matches(values, query.value)
}))
const pages = computed(() => Math.max(1, Math.ceil(filtered.value.length / 50)))
const current = computed(() => Math.min(page.value, pages.value))
function exportRows() {
  const csv = [props.columns, ...filtered.value.map(item => item.values)].map(line => line.map(value => {
    const clean = value.replace(/[\u0000-\u001f\u007f]/g, ' ')
    const safe = /^[\s\u200b-\u200f]*[=+@＝＋＠－-]/u.test(clean) ? `'${clean}` : clean
    return `"${safe.replaceAll('"', '""')}"`
  }).join(',')).join('\r\n')
  download(new Blob(['\uFEFF', csv], { type: 'text/csv;charset=utf-8' }), `${props.title}.csv`)
}
</script>

<template>
  <section class="panel">
    <div class="panel-heading"><h2>{{ title }} · {{ filtered.length }}</h2><button class="button" :disabled="!filtered.length" @click="exportRows">导出筛选结果 CSV</button></div>
    <div class="button-row padded" @input="page = 1; saved = false">
      <input v-model="query" type="search" placeholder="搜索明细" aria-label="搜索明细">
      <select v-for="option in options" :key="option.name" v-model="selected[option.name]" :aria-label="option.name">
        <option :value="undefined">全部{{ option.name }}</option><option v-for="value in option.values" :key="value">{{ value }}</option>
      </select>
      <template v-if="date">{{ date }}<input v-model="start" type="date" aria-label="起始日期">至<input v-model="end" type="date" aria-label="结束日期"></template>
      <button class="button" @click="query = ''; selected = {}; start = ''; end = ''; page = 1; saved = false">重置</button>
      <button v-if="preset" class="button" @click="save">{{ saved ? '已保存到本机' : '保存常用筛选' }}</button>
    </div>
    <slot :filtered="filtered.map(entry => entry.row)" />
    <div class="table-scroll"><table><thead><tr><th v-for="column in columns" :key="column">{{ column }}</th><th v-if="$slots.action">操作</th></tr></thead>
      <tbody><tr v-for="(entry, index) in filtered.slice((current - 1) * 50, current * 50)" :key="index">
        <td v-for="(value, i) in entry.values" :key="columns[i]"><slot name="cell" :row="entry.row" :column="columns[i]" :value="value">{{ value }}</slot></td>
        <td v-if="$slots.action"><slot name="action" :row="entry.row" /></td>
      </tr></tbody></table></div>
    <p v-if="!filtered.length" class="empty-mini">暂无符合条件的记录。</p>
    <div v-if="pages > 1" class="button-row padded"><button class="button" :disabled="current === 1" @click="page = current - 1">上一页</button>{{ current }} / {{ pages }}<button class="button" :disabled="current === pages" @click="page = current + 1">下一页</button></div>
  </section>
</template>

<style scoped>
.button-row { flex-wrap: wrap; }
td { max-width: 360px; overflow-wrap: anywhere; white-space: normal; }
</style>
