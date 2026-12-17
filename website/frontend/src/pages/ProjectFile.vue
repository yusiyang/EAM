<script setup lang="ts">
import { ref, watch } from 'vue'
import { api, BASE, download, errorText, segment } from '../api'
const props = defineProps<{ modelValue?: string; editable?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [id: string]; uploading: [value: boolean] }>()
const name = ref(''),
  error = ref(''),
  busy = ref(false)
watch(
  () => props.modelValue,
  async (id) => {
    name.value = ''
    error.value = ''
    if (!id || !/^[\da-f-]{36}$/i.test(id)) return
    try {
      const file = await api<{ fileName: string }>(`/attachments/${segment(id)}`)
      if (props.modelValue === id) name.value = file.fileName
    } catch (e) {
      if (props.modelValue === id) error.value = errorText(e)
    }
  },
  { immediate: true },
)
async function upload(event: Event) {
  const input = event.target as HTMLInputElement,
    file = input.files?.[0]
  if (!file) return
  const body = new FormData()
  body.append('file', file)
  busy.value = true
  emit('uploading', true)
  error.value = ''
  try {
    const response = await fetch(`${BASE}/attachments`, {
      method: 'POST',
      body,
      headers: { Authorization: `Bearer ${sessionStorage.getItem('eam.session') || ''}` },
      signal: AbortSignal.timeout(60000),
    })
    if (!response.ok) throw new Error(`上传失败（${response.status}），请核对格式、大小和权限。`)
    emit('update:modelValue', (await response.json()).id)
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
    emit('uploading', false)
    input.value = ''
  }
}
async function read() {
  try {
    const result = await api<{ blob: Blob }>(`/attachments/${segment(props.modelValue!)}/download`, { file: true })
    download(result.blob, name.value)
  } catch (e) {
    error.value = errorText(e)
  }
}
</script>
<template>
  <span class="file"
    ><button v-if="name" type="button" class="link" @click="read">{{ name }}</button><span v-else>{{ modelValue || '—' }}</span>
    <input v-if="editable" type="file" aria-label="上传项目文件" :disabled="busy" @change="upload" /><small v-if="busy">上传中…</small
    ><small v-if="error" class="inline-error" role="alert">{{ error }}</small>
  </span>
</template>
<style scoped>
.file {
  display: grid;
  gap: 6px;
  overflow-wrap: anywhere;
  min-width: 0;
}
.file input {
  width: 100%;
  min-width: 0;
}
</style>
