<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowDownRight, ArrowUpRight, Network } from 'lucide-vue-next'
import type { Asset, Edge } from './api'
import { label } from './ui'

const props = defineProps<{ nodes: Asset[]; edges: Edge[] }>()
const selected = ref(''), direction = ref<'down' | 'up'>('down'), depth = ref(3)
const dataAssets = computed(() => props.nodes.filter(node => node.domain === 'DATA'))
const start = computed(() => dataAssets.value.find(node => String(node.id) === selected.value) || null)
const paths = computed(() => {
  if (!start.value) return []
  const results: { asset: Asset; level: number; relation: string }[] = []
  const seen = new Set<string>([String(start.value.id)])
  let frontier = [String(start.value.id)]
  for (let level = 1; level <= depth.value && frontier.length; level++) {
    const next: string[] = []
    for (const id of frontier) {
      for (const edge of props.edges) {
        const match = direction.value === 'down' ? String(edge.sourceId) === id : String(edge.targetId) === id
        if (!match) continue
        const other = direction.value === 'down' ? String(edge.targetId) : String(edge.sourceId)
        if (seen.has(other)) continue
        const asset = props.nodes.find(node => String(node.id) === other)
        if (!asset) continue
        seen.add(other); next.push(other); results.push({ asset, level, relation: edge.type })
      }
    }
    frontier = next
  }
  return results
})
</script>

<template>
  <section class="panel lineage">
    <div class="panel-heading"><div><h2><Network :size="16" />血缘分析</h2><p>选择数据资产，按关系方向逐层追溯上下游。</p></div>
      <div class="button-row">
        <select v-model="selected" aria-label="数据资产"><option value="">选择数据资产</option><option v-for="asset in dataAssets" :key="asset.id" :value="String(asset.id)">{{ asset.name }} · {{ asset.code }}</option></select>
        <div class="segmented" aria-label="方向"><button :aria-pressed="direction === 'down'" @click="direction = 'down'"><ArrowDownRight :size="15" />下游</button><button :aria-pressed="direction === 'up'" @click="direction = 'up'"><ArrowUpRight :size="15" />上游</button></div>
        <select v-model.number="depth" aria-label="层级"><option :value="1">1 层</option><option :value="2">2 层</option><option :value="3">3 层</option><option :value="5">5 层</option></select>
      </div>
    </div>
    <div v-if="!selected" class="empty-mini">选择资产后显示血缘链路。</div>
    <div v-else-if="!paths.length" class="empty-mini">当前方向与层级内没有关联资产。</div>
    <div v-else class="table-scroll"><table><thead><tr><th>层级</th><th>资产</th><th>类型</th><th>关系</th></tr></thead><tbody><tr v-for="row in paths" :key="`${row.asset.id}-${row.level}`"><td>L{{ row.level }}</td><td>{{ row.asset.name }}<small>{{ row.asset.code }}</small></td><td>{{ label(row.asset.type) }}</td><td>{{ label(row.relation) }}</td></tr></tbody></table></div>
  </section>
</template>

<style scoped>
.lineage .panel-heading { align-items: center; }
.lineage select { width: auto; min-width: 130px; }
</style>
