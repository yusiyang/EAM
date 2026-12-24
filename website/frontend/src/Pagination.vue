<script setup lang="ts">
import { computed } from 'vue'
import ModelSelect from './ModelSelect.vue'
const props = withDefaults(defineProps<{ page: number; pageSize: number; total: number; sizes?: number[] }>(), { sizes: () => [20, 50, 100] })
const emit = defineEmits<{ 'update:page': [number]; 'update:pageSize': [number] }>()
const pages = computed(() => Math.max(1, Math.ceil(props.total / props.pageSize)))
const start = computed(() => props.total ? (props.page - 1) * props.pageSize + 1 : 0)
const end = computed(() => Math.min(props.total, props.page * props.pageSize))
function go(page: number) { emit('update:page', Math.min(pages.value, Math.max(1, page))) }
function size(value: string | number | boolean) { emit('update:pageSize', Number(value)); emit('update:page', 1) }
</script>
<template>
  <div class="pagination-bar">
    <span>共 {{ total }} 条 · 当前 {{ start }}–{{ end }}</span>
    <div class="pagination-actions">
      <ModelSelect :model-value="pageSize" class="pagination-size-select" :options="sizes.map((value) => ({ value, label: `${value} 条/页` }))" aria-label="每页条数" @change="size" />
      <button class="button" :disabled="page <= 1" aria-label="上一页" @click="go(page - 1)">‹</button>
      <span class="page-number">{{ page }} / {{ pages }}</span>
      <button class="button" :disabled="page >= pages" aria-label="下一页" @click="go(page + 1)">›</button>
    </div>
  </div>
</template>
<style scoped>
.pagination-bar { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; padding: 10px 18px; border-top: 1px solid var(--line); color: var(--muted); font-size: 12px; }
.pagination-actions { display: flex; align-items: center; gap: 6px; }
.pagination-actions select { width: auto; min-width: 96px; min-height: 30px; }
.pagination-actions :deep(.pagination-size-select) { width: auto; min-width: 96px; height: 30px; padding: 0 26px 0 9px; border: 1px solid #d9e2ec; border-radius: 7px; background: #fff; color: #364d63; font-size: 12px; }
.pagination-actions .button { min-height: 30px; padding: 2px 10px; }
.page-number { min-width: 56px; text-align: center; font-variant-numeric: tabular-nums; }
</style>
