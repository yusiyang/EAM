<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, errorText, user, type Asset, type Draft, type GraphData } from './api'
import { label, text } from './ui'

const props = defineProps<{ assets: Asset[]; graph: GraphData; kind: string; selected: string }>()
const emit = defineEmits<{ select: [asset: Asset] }>()
const router = useRouter()
const collapsed = ref(new Set<string>())
const parent = ref<Asset>()
const code = ref(''), name = ref(''), busy = ref(false), error = ref('')
const titles: Record<string,string> = { DOMAIN: '领域分解', PROCESS: '流程层级', MARKET: '市场细分', PRODUCT: '产品结构', CAPABILITY: '能力地图' }
const tiers = ['产品线', '产品组', '基础产品']
const canCreate = computed(() => ['ADMIN','DESIGNER'].includes(user.value?.role || ''))
const links = computed(() => {
  const nodes = new Map(props.graph.nodes.map(node => [String(node.id), node]))
  const index = new Map<string, Set<Asset>>()
  function add(id: string, other: string) {
    const item = nodes.get(other)
    if (!item) return
    if (!index.has(id)) index.set(id, new Set())
    index.get(id)!.add(item)
  }
  for (const edge of props.graph.edges) {
    add(String(edge.sourceId), String(edge.targetId))
    add(String(edge.targetId), String(edge.sourceId))
  }
  return index
})
function context(item: Asset) {
  const a = item.attributes
  const nearby = [...(links.value.get(String(item.id)) || [])]
  switch (item.type) {
    case 'PRODUCT': return [a.productTier, a.component, a.limit && `限额 ${a.limit}`, a.conditions]
    case 'MARKET': return [a.marketClass, a.segment, ...nearby.filter(n => ['PRODUCT','PROCESS'].includes(n.type)).map(n => n.name)]
    case 'DOMAIN': return [a.department || a.owner, a.cycle, a.description]
    case 'PROCESS': return [a.level, a.businessRole, a.trigger]
    default: return [a.level, a.responsibleComponent, nearby.some(n => n.domain === 'APPLICATION') ? nearby.filter(n => n.domain === 'APPLICATION').map(n => n.name).join('、') : '尚无直接关联应用']
  }
}
const rows = computed(() => {
  const byCode = new Map(props.assets.map(item => [item.code, item]))
  const children = new Map<string,Asset[]>()
  const roots: Asset[] = []
  for (const item of props.assets) {
    const code = String(item.attributes.parentCode || '').trim().toUpperCase()
    if (!byCode.has(code)) roots.push(item)
    else children.set(code, [...(children.get(code) || []), item])
  }
  const visited = new Set<string>()
  const result: { item: Asset; depth: number; count: number; warning: string }[] = []
  function visit(root: Asset, cycle: boolean) {
    const stack = [{ item: root, depth: 0, hidden: false }]
    while (stack.length) {
      const { item, depth, hidden } = stack.pop()!
      if (visited.has(item.code)) continue
      visited.add(item.code)
      const branch = children.get(item.code) || []
      const warning = cycle && !depth ? '层级循环' : !depth && item.attributes.parentCode ? '上级不在当前列表' : ''
      if (!hidden) result.push({ item, depth, count: branch.length, warning })
      for (const child of [...branch].reverse()) stack.push({ item: child, depth: depth + 1, hidden: hidden || collapsed.value.has(item.code) })
    }
  }
  for (const item of roots) visit(item, false)
  for (const item of props.assets) if (!visited.has(item.code)) visit(item, true)
  return result
})
function start(item: Asset) {
  parent.value = item
  code.value = ''; name.value = ''; error.value = ''
}
async function create() {
  if (!parent.value || busy.value) return
  busy.value = true; error.value = ''
  const p = parent.value
  const index = tiers.indexOf(String(p.attributes.productTier))
  const level = Number(String(p.attributes.level).replace(/^L/, ''))
  const attributes = { parentCode: p.code,
    ...(p.type === 'PRODUCT' && index >= 0 ? { productTier: tiers[index+1] } : {}),
    ...(['CAPABILITY','PROCESS'].includes(p.type) && level >= 1 && level < 4 ? { level: `L${level+1}` } : {}) }
  try {
    const draft = await api<Draft>('/modeling/drafts', { method: 'POST', body: { domain: 'BUSINESS', type: p.type, name: name.value.trim(), code: code.value.trim(), attributes } })
    await router.push({ path: '/modeling', query: { draft: String(draft.id) } })
  } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
</script>
<template>
  <section v-if="titles[kind] && assets.length" class="panel">
    <div class="panel-heading"><h2>{{ titles[kind] }}</h2><button class="link" @click="collapsed.clear()">展开全部</button></div>
    <div v-for="{item, depth, count, warning} in rows" :key="item.id" class="tree-row" :class="{ picked: selected === String(item.id) }" :style="{ paddingLeft: `${14 + Math.min(depth, 8)*18}px` }">
      <button v-if="count" class="link" :aria-expanded="!collapsed.has(item.code)" :aria-label="`展开或折叠${item.name}`" @click="collapsed.has(item.code) ? collapsed.delete(item.code) : collapsed.add(item.code)">{{ collapsed.has(item.code) ? '▸' : '▾' }} {{ count }}</button>
      <button class="link tree-name" @click="emit('select', item)">{{ item.name }}<small>{{ item.code }}</small></button>
      <span class="tree-note">{{ context(item).filter(Boolean).map(v => text(v)).join(' · ') }} <strong v-if="warning">{{ warning }}</strong></span>
      <button v-if="canCreate && item.attributes.productTier !== '基础产品' && item.attributes.level !== 'L4'" class="link" @click="start(item)">新增下级</button>
    </div>
    <el-dialog :model-value="!!parent" :title="`在${parent?.name}下创建${label(kind)}`" width="min(440px, 94vw)" @close="parent = undefined">
      <form class="child-form" @submit.prevent="create">
        <label class="field">编码<input v-model.trim="code" required maxlength="64"></label>
        <label class="field">名称<input v-model.trim="name" required maxlength="200"></label>
        <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
        <button class="button primary" :disabled="busy || !code || !name">创建并编辑草稿</button>
      </form>
    </el-dialog>
  </section>
</template>
<style scoped>
.tree-row { display:flex; align-items:center; gap:12px; padding:10px 16px; border-top:1px solid var(--line); flex-wrap:wrap }
.tree-row.picked { background:var(--selected-surface) }
.tree-name { text-align:left; min-width:130px; overflow-wrap:anywhere }
.tree-name small { display:block; color:var(--muted); font-weight:400 }
.tree-note { flex:1 1 180px; font-size:13px; color:var(--muted); overflow-wrap:anywhere }
.tree-note strong { color:var(--action-hover) }
.child-form { display:grid; gap:16px }
</style>
