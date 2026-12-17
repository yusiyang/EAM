<script setup lang="ts">
import { ref, watch } from 'vue'
import { errorText, getList, type Asset, type RecordRow } from '../api'
import RiskWorkbench from './RiskWorkbench.vue'
import ConstructionProgress from './ConstructionProgress.vue'

const props = defineProps<{ mode: 'risks' | 'progress'; report?: boolean; records: RecordRow[]; changes: RecordRow[]; assets: Asset[] }>()
const emit = defineEmits<{ changed: [] }>()
const rows = ref<RecordRow[]>([]), failure = ref(''), loading = ref(false)
let generation = 0
async function load() {
  const ticket = ++generation
  const path = props.mode === 'risks' ? '/operations/risks' : '/projects'
  loading.value = true
  failure.value = ''
  try {
    const result = [...props.records]
    // Both callers currently request the default first page of 100 items.
    if (result.length === 100) {
      while (ticket === generation) {
        const page = await getList<RecordRow>(`${path}?limit=500&offset=${result.length}`)
        result.push(...page)
        if (page.length < 500) break
      }
    }
    if (ticket === generation) rows.value = [...new Map(result.map(row => [String(row.id), row])).values()]
  } catch (error) {
    if (ticket === generation) failure.value = errorText(error)
  } finally { if (ticket === generation) loading.value = false }
}
watch([() => props.mode, () => props.records], load, { immediate: true })
</script>

<template>
  <p v-if="loading" role="status">正在加载完整台账…</p>
  <p v-else-if="failure" role="alert">{{ failure }} <button class="link" @click="load">重试</button></p>
  <RiskWorkbench v-else-if="mode === 'risks'" :records="rows" :assets="assets" :report="report" @changed="emit('changed')" />
  <ConstructionProgress v-else :records="rows" :assets="assets" :changes="changes" :report="report" />
</template>
