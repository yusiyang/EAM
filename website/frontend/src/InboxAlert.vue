<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { api } from './api'
interface Alert { id:string; title:string; target:string }
const current = ref<Alert>()
const hidden = new Set<string>()
let timer = 0, ticket = 0
async function refresh() {
  const generation = ++ticket
  try {
    const items = await api<Alert[]>('/workbench/alerts')
    if (generation === ticket) current.value = items.find(item => !hidden.has(item.id))
  } catch { if (generation === ticket) current.value = undefined }
}
function dismiss(id:string) { hidden.add(id); current.value = undefined }
async function open(id:string) {
  dismiss(id)
  await api('/workbench/messages/read', { method:'POST', body:[id] }).then(() => window.dispatchEvent(new Event('inbox-change'))).catch(() => hidden.delete(id))
}
onMounted(() => { refresh(); timer=window.setInterval(refresh,15000); window.addEventListener('inbox-change',refresh) })
onUnmounted(() => { clearInterval(timer); window.removeEventListener('inbox-change',refresh) })
</script>
<template>
  <aside v-if="current" class="alert-toast" role="status">
    <button aria-label="暂时关闭" @click="dismiss(current.id)">×</button><strong>治理消息</strong>
    <RouterLink :to="current.target" @click="open(current.id)">{{ current.title }}</RouterLink>
    <RouterLink to="/workbench?tab=messages" @click="dismiss(current.id)">全部消息</RouterLink>
  </aside>
</template>
<style scoped>
.alert-toast{position:fixed;right:16px;bottom:16px;z-index:90;width:min(320px,90vw);padding:14px;background:white;border-top:3px solid var(--action);border-radius:8px;box-shadow:0 4px 24px #0002;overflow-wrap:anywhere}.alert-toast button{float:right}.alert-toast a{display:block;margin-top:10px;max-height:6em;overflow:auto}.alert-toast a:last-child{color:var(--action)}
</style>
