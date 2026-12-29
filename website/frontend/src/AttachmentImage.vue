<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { fetchAttachmentBlob } from './api'

const props = defineProps<{
  attachmentId: string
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
    const blob = await fetchAttachmentBlob(id)
    if (ticket !== sequence) return
    url.value = URL.createObjectURL(blob)
  } catch (failure) {
    if (ticket !== sequence) return
    error.value = failure instanceof Error ? failure.message : '附件读取失败。'
  } finally {
    if (ticket === sequence) loading.value = false
  }
}

watch(() => props.attachmentId, (id) => { void load(id || '') }, { immediate: true })
onBeforeUnmount(() => {
  sequence++
  revoke()
})
</script>

<template>
  <div class="attachment-image">
    <p v-if="loading" class="muted">正在读取上传的图像…</p>
    <p v-else-if="error" class="inline-error" role="alert">{{ error }}</p>
    <img v-else-if="url" :src="url" :alt="alt || '上传的图像'" />
  </div>
</template>

<style scoped>
.attachment-image { display: grid; gap: 6px; }
.attachment-image img { display: block; max-width: 100%; max-height: 460px; border: 1px solid var(--line, #e2e8ef); border-radius: 8px; background: #fff; object-fit: contain; }
.attachment-image p { margin: 0; font-size: 12px; }
</style>
