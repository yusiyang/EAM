<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, sameId, type Asset, type GraphData } from './api'
import { domainLabels, label, matches, useResource } from './ui'
import Topology from './Topology.vue'
import ResourceState from './ResourceState.vue'
import RelationshipMatrix from './RelationshipMatrix.vue'

const props = defineProps<{ refresh: number; matrix?: boolean }>()
const { data, busy, error, load } = useResource<GraphData>({ nodes: [], edges: [] })
const domain = ref(''), search = ref(''), focus = ref('')
function reload() { return load(() => api<GraphData>('/modeling/graph')) }
watch(() => props.refresh, reload, { immediate: true })
const assets = computed(() => new Map(data.value.nodes.map(node => [String(node.id), node])))
const edges = computed(() => data.value.edges.filter(edge => assets.value.has(String(edge.sourceId)) && assets.value.has(String(edge.targetId))))
const selected = computed(() => assets.value.get(focus.value))
const neighbors = computed(() => edges.value.filter(edge => sameId(edge.sourceId, focus.value) || sameId(edge.targetId, focus.value)).map(edge => {
  const outgoing = sameId(edge.sourceId, focus.value)
  return { edge, outgoing, node: assets.value.get(String(outgoing ? edge.targetId : edge.sourceId))! }
}))
const view = computed(() => {
  const ids = new Set<string>()
  if (selected.value) {
    ids.add(focus.value)
    for (const item of neighbors.value) ids.add(String(item.node.id))
  } else {
    for (const node of data.value.nodes) {
      if ((!domain.value || domain.value === node.domain) && matches([node.name, node.code, label(node.type)], search.value)) ids.add(String(node.id))
    }
  }
  return { nodes: data.value.nodes.filter(node => ids.has(String(node.id))), edges: edges.value.filter(edge => ids.has(String(edge.sourceId)) && ids.has(String(edge.targetId))) }
})
function select(node: Asset) { focus.value = String(node.id) }
</script>

<template>
  <section class="panel architecture">
    <ResourceState :busy="busy" :error="error" :empty="!data.nodes.length" message="当前基线暂无架构资产" @retry="reload">
      <RelationshipMatrix v-if="matrix" :nodes="data.nodes" :edges="edges" />
      <template v-else>
        <div class="card-head"><h2>全域架构全景图</h2><RouterLink class="link" to="/reports?tab=matrix">关系矩阵</RouterLink></div>
        <div class="controls">
          <template v-if="selected">
            <button class="button" @click="focus = ''">返回全景</button>
            <RouterLink class="link" :to="{path:'/modeling',query:{asset:focus}}">{{ selected.name }} · 查看详情</RouterLink>
          </template>
          <template v-else>
            <select v-model="domain" aria-label="架构域"><option value="">全部架构域</option><option v-for="(name, key) in domainLabels" :key="key" :value="key">{{ name }}</option></select>
            <input v-model="search" type="search" aria-label="搜索架构资产" placeholder="名称、编码或类型">
          </template>
          <span class="muted">{{ view.nodes.length }} 项资产 · {{ view.edges.length }} 条关系</span>
        </div>
        <Topology v-if="view.nodes.length" :nodes="view.nodes" :edges="view.edges" :selected="focus" @select="select" />
        <p v-else class="empty-mini">没有符合条件的资产。</p>
        <div v-if="selected" class="neighbors">
          <button v-for="item in neighbors" :key="item.edge.id" class="link" @click="select(item.node)">{{ item.outgoing ? '出向 →' : '入向 ←' }} {{ label(item.edge.type) }} · {{ item.node.name }}（{{ item.node.code }}）</button>
          <span v-if="!neighbors.length" class="muted">当前资产没有直接关联。</span>
        </div>
        <p v-else class="hint muted">选择节点查看跨域入向和出向关系，可继续下钻至关联资产。</p>
      </template>
      <p v-if="edges.length < data.edges.length" class="hint muted">有 {{ data.edges.length - edges.length }} 条关系缺少可见端点，未纳入统计。</p>
    </ResourceState>
  </section>
</template>

<style scoped>
.architecture { min-width: 0; }
.controls, .neighbors { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; padding: 12px 16px; }
.controls :is(select,input) { width: auto; max-width: 100%; }
.neighbors { max-height: 145px; overflow: auto; }
.hint { padding: 10px 16px; margin: 0; }
.architecture :deep(.graph) { height: 380px; }
</style>
