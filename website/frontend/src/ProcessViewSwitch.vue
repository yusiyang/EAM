<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'

const route = useRoute(), router = useRouter()
const active = computed<'topics' | 'domains'>(() => route.query.view === 'domain' ? 'domains' : 'topics')
function go(view: 'topics' | 'domains') {
  if (active.value === view) return
  const next: Record<string, any> = { ...route.query, tab: 'process' }
  if (view === 'domains') {
    next.view = 'domain'
    delete next.domain
    delete next.scenario
    delete next.process
    delete next.domainAsset
  } else if (next.view === 'domain') {
    delete next.view
    delete next.domainAsset
  }
  void router.replace({ query: next })
}
</script>

<template>
  <div class="segmented process-scope-switch" role="group" aria-label="流程模型视图">
    <button type="button" :aria-pressed="active === 'topics'" @click="go('topics')">流程专题</button>
    <button type="button" :aria-pressed="active === 'domains'" @click="go('domains')">领域模型</button>
  </div>
</template>
