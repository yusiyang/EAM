<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { api, errorText, segment } from './api'

const props = defineProps<{
  diagramId: string
  alt?: string
}>()

const url = ref('')
const loading = ref(false)
const error = ref('')
let sequence = 0

function revoke() {
  if (url.value) {
    URL.revokeObjectURL(url.value)
    url.value = ''
  }
}

async function load(id: string) {
  const ticket = ++sequence
  revoke()
  error.value = ''
  if (!id) {
    loading.value = false
    return
  }
  loading.value = true
  try {
    const result = await api<{ blob: Blob }>(`/modeling/source-diagrams/${segment(id)}/image`, { file: true, timeout: 60000 })
    if (ticket !== sequence) return
    url.value = URL.createObjectURL(result.blob)
  } catch (failure) {
    if (ticket !== sequence) return
    error.value = errorText(failure)
  } finally {
    if (ticket === sequence) loading.value = false
  }
}

watch(() => props.diagramId, (id) => { void load(id || '') }, { immediate: true })
onBeforeUnmount(() => {
  sequence++
  revoke()
})
</script>

<template>
  <div class="source-diagram-image">
    <p v-if="loading" class="muted">正在读取人工源泳道图…</p>
    <p v-else-if="error" class="inline-error" role="alert">{{ error }}</p>
    <img v-else-if="url" :src="url" :alt="alt || '人工源泳道图'" />
  </div>
</template>

<style scoped>
.source-diagram-image { display: grid; gap: 6px; }
.source-diagram-image img { display: block; max-width: 100%; max-height: 460px; border: 1px solid var(--line, #e2e8ef); border-radius: 8px; background: #fff; object-fit: contain; }
.source-diagram-image p { margin: 0; font-size: 12px; }
</style>
