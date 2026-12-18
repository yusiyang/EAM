<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from 'vue'
import ModelLayers from './ModelLayers.vue'
import { segment } from '../api'
import { useRoute, useRouter } from 'vue-router'
import { Download, RefreshCw, Search } from 'lucide-vue-next'
import { api, download, sameId, user, type Asset, type Domain, type GraphData } from '../api'
import { domainLabels, label, matches, time, useResource } from '../ui'
import ResourceState from '../ResourceState.vue'
import Topology from '../Topology.vue'
import Pagination from '../Pagination.vue'
import ModelingCsv from './ModelingCsv.vue'
import AssetFreshness from './AssetFreshness.vue'

const props = defineProps<{ tab: string }>()
const route = useRoute(), router = useRouter()
const graph = useResource<GraphData>({ nodes: [], edges: [] })
const scoped=['738','745','755','818'].includes(props.tab)
const spaces=useResource<string[]>([]), org=ref(String(user.value?.orgId||'')), created=ref<Record<string,string>>({}),draftCount=ref(0)
const local=computed(()=>sameId(org.value,user.value?.orgId))
const root='/modeling/workspace/spaces'
if(scoped) void spaces.load(async()=>{
  const list=await api<string[]>(root)
  const requested=String(route.query.org||'')
  if(list.includes(requested))org.value=requested
  return list
})
function load() {
  const key=org.value
  return graph.load(async()=>{
    if(!scoped)return api<GraphData>(props.tab === '803' ? '/modeling/graph' : '/modeling/graph?compact=true')
    const result=await api<{graph:GraphData;created:Record<string,string>;drafts:number}>(`${root}/${segment(key)}${props.tab === '738' ? '' : '?compact=true'}`)
    if(key===org.value){created.value=result.created;draftCount.value=result.drafts}
    return result.graph
  })
}
watch(org,()=>{graph.clear();created.value={};void load()})
const timer=setInterval(()=>{if(props.tab==='745' && !document.hidden && !graph.busy.value)void load()},30000)
onBeforeUnmount(()=>clearInterval(timer))
const until=ref(''),tag=ref(''),depth=ref(4)
const summary=useResource<{org:string;assets:number;drafts:number}[]>([])
function aggregate(){return summary.load(()=>api('/modeling/workspace/totals'))}
const topology = ['738', '777', '792'].includes(props.tab)
const checks = ['772', '808'].includes(props.tab)
const scope: Record<string, Domain[]> = {
  767: ['APPLICATION'], 772: ['APPLICATION'], 777: ['APPLICATION', 'INTEGRATION'],
  782: ['TECHNOLOGY'], 792: ['TECHNOLOGY', 'APPLICATION'],
}
const domains = scope[props.tab] || Object.keys(domainLabels) as Domain[]
const domain = ref(domains.find(key => key === route.query.domain) || '')
const search = ref(''), type = ref(''), level = ref(''), category = ref(''), since = ref(''), edgeType = ref('')
const page = ref(1), pageSize = ref(20), hit = ref(''), adjacent = ref(false)
const canEdit = computed(() => local.value && ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const assets = computed(() => graph.data.value.nodes.filter(node => domains.includes(node.domain) && (props.tab !== '772' || ['SYSTEM', 'SERVICE', 'COMPONENT'].includes(node.type))))
const types = computed(() => [...new Set(assets.value.map(a => a.type))])
const categories = computed(() => [...new Set(assets.value.map(a => String(a.attributes?.category || '')).filter(Boolean))])
const levels = computed(() => [...new Set(assets.value.map(a => String(a.attributes?.level || '')).filter(Boolean))].sort())
const filtered = computed(() => assets.value.filter(a =>
  (!domain.value || a.domain === domain.value) && (!type.value || a.type === type.value) &&
  (!level.value || String(a.attributes?.level) === level.value) && (!category.value || a.attributes?.category === category.value) &&
  (!since.value || new Date(created.value[a.id]) >= new Date(`${since.value}T00:00:00`)) &&
  (!until.value || new Date(created.value[a.id]) <= new Date(`${until.value}T23:59:59.999`)) &&
  (!tag.value || matches([a.attributes.tags],tag.value)) &&
  (props.tab!=='738' || !/^L[1-4]$/.test(String(a.attributes.level)) || Number(String(a.attributes.level)[1])<=depth.value) &&
  matches([a.name, a.code, a.type, label(a.type), a.attributes?.tags, a.attributes?.owner, a.attributes?.vendor, a.attributes?.location], search.value)))
const selected = computed(() => filtered.value.find(a => sameId(a.id, route.query.asset)))
const links = computed(() => {
  const ids = new Set(filtered.value.map(a => String(a.id)))
  return graph.data.value.edges.filter(e => ids.has(String(e.sourceId)) && ids.has(String(e.targetId)))
})
const relations = computed(() => [...new Set(links.value.map(e => e.type))])
const edges = computed(() => links.value.filter(e => !edgeType.value || e.type === edgeType.value))
const related = computed(() => {
  const id = selected.value?.id
  const index = new Map(filtered.value.map(a => [String(a.id), a]))
  return edges.value.filter(e => sameId(e.sourceId, id) || sameId(e.targetId, id)).map(e => {
    const outgoing = sameId(e.sourceId, id)
    return { edge: e, outgoing, asset: index.get(String(outgoing ? e.targetId : e.sourceId))! }
  })
})
const largeGraph = computed(() => filtered.value.length > 300 || edges.value.length > 800)
const nodes = computed(() => {
  if (!selected.value || (!adjacent.value && !largeGraph.value)) return filtered.value
  const ids = new Set(related.value.map(r => r.asset.id))
  ids.add(selected.value.id)
  return filtered.value.filter(a => ids.has(a.id))
})
const visibleEdges = computed(() => (adjacent.value || largeGraph.value) && selected.value ? related.value.map(r => r.edge) : edges.value)
const counts = computed(() => domains.map(key => ({ key, count: filtered.value.filter(a => a.domain === key).length })))
const children=computed(()=>assets.value.filter(a=>selected.value && a.domain===selected.value.domain && a.attributes.parentCode===selected.value.code))
const statistics=computed(()=>{
  const data=filtered.value, first=data.filter(a=>Number(a.version)===1).length
  const assessed=data.filter(a=>['合规','不合规','COMPLIANT','NON_COMPLIANT'].includes(String(a.attributes.complianceLevel)))
  const passed=assessed.filter(a=>['合规','COMPLIANT'].includes(String(a.attributes.complianceLevel))).length
  const month=new Date();month.setDate(1);month.setHours(0,0,0,0)
  const newCount=data.filter(a=>new Date(created.value[a.id])>=month).length
  return {'资产总量':data.length,'本月新增':newCount,'首版未变更':first,'已变更资产':data.length-first,'合规 / 已评定':`${passed} / ${assessed.length}`,'合规率':assessed.length?`${(100*passed/assessed.length).toFixed(1)}%`:'无结论'}
})
const warnings = computed(() => {
  const names = new Map<string, number>(), connected = new Set<string>(), supports = new Set<string>(), mapped = new Set<string>()
  for (const a of assets.value) names.set(a.name, (names.get(a.name) || 0) + 1)
  for (const e of graph.data.value.edges) {
    connected.add(String(e.sourceId)).add(String(e.targetId))
    if (e.type === 'SUPPORTS') supports.add(String(e.sourceId))
    if (['PART_OF', 'MAPS_TO'].includes(e.type)) mapped.add(String(e.sourceId))
  }
  const boundaries=new Map<string,number>(),index=new Map(graph.data.value.nodes.map(a=>[a.id,a]))
  const cross=new Set(graph.data.value.edges.filter(e=>e.type==='PART_OF' && index.get(e.sourceId)?.domain!==index.get(e.targetId)?.domain).map(e=>e.sourceId))
  for(const a of assets.value){const b=String(a.attributes.boundary||'').trim();boundaries.set(b,(boundaries.get(b)||0)+1)}
  const result = new Map<Asset, string[]>()
  for (const a of filtered.value) {
    const tips = [], id = String(a.id)
    if(a.domain==='APPLICATION'){
      const b=String(a.attributes.boundary||'').trim()
      if(!b)tips.push('请填写职责边界')
      else if((boundaries.get(b)||0)>1)tips.push('职责边界相同，请拆分或确认归属')
      if(cross.has(a.id))tips.push('跨域归属，请核对 PART_OF')
    }
    if (!connected.has(id)) tips.push('孤立资产，请补充关联')
    if ((names.get(a.name) || 0) > 1) tips.push('存在同名资产，请核对职责范围')
    if (a.domain === 'APPLICATION' && ['SYSTEM', 'SERVICE'].includes(a.type) && !supports.has(id)) tips.push('缺少 SUPPORTS，请核对承载能力')
    if (props.tab === '808') {
      if (!a.attributes?.owner) tips.push('请补充责任人')
      if (a.domain === 'DATA' && a.type === 'TABLE' && !mapped.has(id)) tips.push('请核对表与模型的 PART_OF 或 MAPS_TO 关系')
    }
    if (tips.length) result.set(a, tips)
  }
  return result
})
const rows = computed(() => checks ? [...warnings.value.keys()] : filtered.value)
const paged = computed(() => rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch(rows, () => { page.value = 1 })
watch(selected, asset => { if (!asset) adjacent.value = false })
watch([graph.busy, selected], ([busy, asset]) => {
  if (!busy && topology && asset) requestAnimationFrame(() => requestAnimationFrame(() => { hit.value = `${asset.id}-${Date.now()}` }))
}, { flush: 'post' })
function locate(asset: Asset) { void router.push({ path: '/modeling', query: { tab: '738', org:org.value, asset: String(asset.id) } }) }
const drawing=ref<HTMLElement>()
function exportSvg(){
  const layer=drawing.value?.querySelector<HTMLElement>('.graph-layer')
  if(!layer)return
  const svg=document.createElementNS('http://www.w3.org/2000/svg','svg')
  const boxes=Array.from(layer.querySelectorAll<HTMLElement>('.graph-node'))
  const x=Math.min(...boxes.map(b=>b.offsetLeft))-70,y=Math.min(...boxes.map(b=>b.offsetTop))-50
  const w=Math.max(...boxes.map(b=>b.offsetLeft+b.offsetWidth))-x+80,h=Math.max(...boxes.map(b=>b.offsetTop+b.offsetHeight))-y+50
  svg.setAttribute('viewBox',`${x} ${y} ${w} ${h}`)
  const lines=layer.querySelector('svg')!.cloneNode(true) as SVGElement
  lines.setAttribute('overflow','visible');lines.setAttribute('stroke','#77869a');lines.setAttribute('fill','none')
  svg.append(lines)
  for(const box of boxes){
    const rect=document.createElementNS(svg.namespaceURI,'rect'),text=document.createElementNS(svg.namespaceURI,'text')
    for(const [key,value] of Object.entries({x:box.offsetLeft,y:box.offsetTop,width:box.offsetWidth,height:box.offsetHeight,rx:6,fill:'white',stroke:'#b32628'}))rect.setAttribute(key,String(value))
    text.setAttribute('x',String(box.offsetLeft+6));text.setAttribute('y',String(box.offsetTop+32));text.setAttribute('font-size','12');text.textContent=box.title
    if(box.title.length>13){text.setAttribute('textLength','155');text.setAttribute('lengthAdjust','spacingAndGlyphs')}
    svg.append(rect,text)
  }
  download(new Blob([new XMLSerializer().serializeToString(svg)],{type:'image/svg+xml'}),'eam-topology.svg')
}
function select(asset: Asset) { void router.replace({ query: { ...route.query, asset: String(asset.id) } }) }
function change(asset: Asset) { return { path: '/modeling', query: { new: '1', asset: String(asset.id), domain: asset.domain } } }
function exportJson() {
  const data = checks ? rows.value.map(a => ({ code: a.code, name: a.name, suggestions: warnings.value.get(a) })) : { nodes: nodes.value, edges: visibleEdges.value }
  download(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }), checks ? 'eam-modeling-health.json' : 'eam-topology.json')
}
void load()
</script>

<template>
  <section class="panel">
    <div v-if="scoped" class="filter"><label>机构 <select v-model="org" :disabled="spaces.data.value.length<2"><option v-for="s in spaces.data.value" :key="s">{{ s }}</option></select></label><span v-if="!local">跨机构只读</span><span v-if="spaces.error.value">{{ spaces.error.value }}</span>
      <template v-if="tab==='818'"><span>基线资产 {{ assets.length }} · 机构草稿 {{ draftCount }}</span><RouterLink class="link" :to="{query:{tab:'738',org}}">机构全景</RouterLink><button v-if="spaces.data.value.length>1" class="button" @click="aggregate">总部汇总</button><span v-if="summary.busy.value">汇总中…</span>{{ summary.error.value }}<span v-for="s in summary.data.value" :key="s.org">{{ s.org }} · {{ s.assets }} 项资产 / {{ s.drafts }} 份草稿</span></template>
    </div>
    <div v-if="tab === '803'" class="panel-heading">
      <div class="button-row"><RouterLink class="button" to="/imports">咨询成果导入</RouterLink><RouterLink class="button" to="/er?tab=batches">ER 导入批次</RouterLink></div>
      <RouterLink class="link" to="/modeling?tab=813">查看生成的草稿</RouterLink>
    </div>
    <ResourceState :busy="graph.busy.value" :error="graph.error.value" @retry="load">
      <div v-if="tab === '803'" class="panel-heading"><h2>资产 CSV</h2><div class="button-row"><ModelingCsv :graph="graph.data.value" :disabled="graph.busy.value" /></div></div>
      <template v-else-if="tab === 'freshness'">
        <AssetFreshness v-if="assets.length" :assets="assets" @locate="locate" @refresh="load" />
        <ResourceState v-else empty message="暂无已发布资产" />
      </template>
      <template v-else>
        <div class="filter">
          <div class="search"><Search :size="16" /><input v-model="search" aria-label="检索资产" placeholder="名称、编码、标签、责任人"></div>
          <select v-if="domains.length > 1" v-model="domain" aria-label="架构域"><option value="">全部架构域</option><option v-for="key in domains" :key="key" :value="key">{{ domainLabels[key] }}</option></select>
          <select v-model="type" aria-label="资产类型"><option value="">全部类型</option><option v-for="key in types" :key="key" :value="key">{{ label(key) }}</option></select>
          <select v-if="levels.length" v-model="level" aria-label="层级"><option value="">全部层级</option><option v-for="key in levels" :key="key">{{ key }}</option></select>
          <select v-if="tab === '767'" v-model="category" aria-label="系统分类"><option value="">全部分类</option><option v-for="key in categories" :key="key">{{ key }}</option></select>
          <template v-if="tab==='745'||tab==='755'"><label>首版起日 <input v-model="since" type="date"></label><label>截至 <input v-model="until" type="date"></label><input v-model="tag" aria-label="标签" placeholder="筛选标签"></template>
          <template v-if="tab==='738'"><button class="button" :disabled="depth<=1" @click="depth--">收起一级</button>显示至 L{{ depth }}<button class="button" :disabled="depth>=4" @click="depth++">展开一级</button></template>
          <button v-if="topology && nodes.length && (!largeGraph || selected)" class="button" @click="exportSvg">导出 SVG</button>
          <select v-if="topology" v-model="edgeType" aria-label="关系类型"><option value="">全部关系</option><option v-for="key in relations" :key="key" :value="key">{{ label(key) }}</option></select>
          <label v-if="topology && selected && !largeGraph"><input v-model="adjacent" type="checkbox"> 仅相邻节点</label>
          <button class="button icon-button" aria-label="刷新资产" @click="load"><RefreshCw :size="16" /></button>
          <button v-if="topology || checks" class="button" :disabled="!rows.length" @click="exportJson"><Download :size="16" />导出 JSON</button>
          <RouterLink v-if="checks" class="link" to="/governance?tab=compliance-runs">合规检查</RouterLink>
          <RouterLink v-if="tab === '782' && canEdit" class="button" to="/modeling?new=1&domain=TECHNOLOGY&type=COMPONENT">新建组件</RouterLink>
          <RouterLink v-if="tab === '767'" class="link" to="/it?domain=APPLICATION&tab=422">应用拓扑</RouterLink>
          <RouterLink v-if="tab === '792'" class="link" to="/it?domain=TECHNOLOGY&tab=530">组件与部署</RouterLink>
          <RouterLink v-if="tab === '777'" class="link" to="/it?domain=INTEGRATION&tab=577">接口管理</RouterLink>
          <RouterLink v-if="tab === '782'" class="link" to="/it?domain=TECHNOLOGY&tab=523">组件详情</RouterLink>
        </div>
        <ResourceState :empty="!filtered.length" :message="assets.length ? '没有符合条件的资产' : '暂无已发布资产'">
          <ModelLayers v-if="['767','782','792'].includes(tab)" :tab="tab" :assets="filtered" :all="graph.data.value.nodes" :editable="canEdit" @select="select" />
          <template v-if="tab === '745'">
            <div class="stats"><div v-for="(value,key) in statistics" :key="key">{{ key }}<h2>{{ value }}</h2></div></div>
            <div class="panel-heading"><h2>{{ filtered.length }} 项资产 · {{ links.length }} 条域内及跨域关系</h2><RouterLink class="link" to="/reports">统计报表</RouterLink></div>
            <div class="domain-counts"><div v-for="item in counts" :key="item.key"><span>{{ domainLabels[item.key] }}</span><progress :value="item.count" :max="filtered.length" :aria-label="domainLabels[item.key]" /><strong>{{ item.count }}</strong></div></div>
          </template>
          <template v-else-if="topology">
            <div class="panel-heading"><h2>{{ nodes.length }} 项资产 · {{ visibleEdges.length }} 条关系</h2><span v-if="largeGraph && selected">当前仅显示所选资产及相邻节点</span><span v-else-if="!largeGraph && !selected">选择节点查看详情</span></div>
            <p v-if="largeGraph && !selected" class="padded muted">当前范围较大，请筛选或从下方选择资产查看相邻关系。</p>
            <div v-else ref="drawing"><Topology :nodes="nodes" :edges="visibleEdges" :selected="selected?.id" :hit="hit" @select="select" /></div>
            <div v-if="tab==='738' && children.length" class="filter">下级资产<button v-for="a in children" :key="a.id" class="button" @click="depth=4;level='';type='';search='';select(a)">{{ a.name }}</button></div>
            <div v-if="tab==='777'" class="filter"><button v-for="a in nodes.filter(n=>n.type==='INTERFACE')" :key="a.id" class="button" :title="`${a.attributes.consumer||'调用方未登记'} → ${a.attributes.provider||'提供方未登记'} · ${a.attributes.protocol||'协议未登记'} · ${a.attributes.description||a.code}`" @click="select(a)">{{ a.name }}</button></div>
            <template v-if="largeGraph && !selected">
              <div class="table-scroll"><table><thead><tr><th>资产</th><th>架构域</th><th>类型</th></tr></thead>
                <tbody><tr v-for="a in paged" :key="a.id"><td><button class="link" @click="select(a)">{{ a.name }}</button><small>{{ a.code }}</small></td><td>{{ domainLabels[a.domain] }}</td><td>{{ label(a.type) }}</td></tr></tbody>
              </table></div>
              <Pagination v-model:page="page" v-model:page-size="pageSize" :total="rows.length" />
            </template>
            <template v-if="selected">
              <button v-if="largeGraph" class="button" @click="router.replace({ query: { ...route.query, asset: undefined } })">返回资产列表</button>
              <div class="panel-heading"><div><h2>{{ selected.name }}</h2><p>{{ selected.code }} · {{ label(selected.type) }} · {{ selected.attributes?.level || '未标层级' }} · {{ selected.attributes?.protocol || selected.attributes?.location || '—' }}</p></div><RouterLink v-if="canEdit" :to="change(selected)" class="button">发起变更</RouterLink></div>
              <div class="filter"><span v-if="!related.length">当前筛选下无关联资产</span><button v-for="item in related" :key="item.edge.id" class="button" @click="select(item.asset)">{{ item.outgoing ? '出向' : '入向' }} · {{ label(item.edge.type) }} · {{ item.asset.name }}</button></div>
            </template>
          </template>
          <ResourceState v-else :empty="!rows.length" message="当前筛选下未发现上述问题">
            <div class="table-scroll"><table><thead><tr><th>资产 / 编码</th><th>架构域 / 类型</th><th v-if="checks">核对建议</th><th v-else-if="tab === '782'">厂商 / 版本</th><th v-else>层级 / 分类</th><th>最近更新</th><th>操作</th></tr></thead>
              <tbody><tr v-for="a in paged" :key="a.id" @dblclick="locate(a)"><td>{{ a.name }}<small>{{ a.code }}</small></td><td>{{ domainLabels[a.domain] }} · {{ label(a.type) }}</td>
                <td v-if="checks" class="warning-cell">{{ warnings.get(a)?.join('；') }}</td><td v-else-if="tab === '782'">{{ a.attributes?.vendor || '—' }} / {{ a.attributes?.productVersion || '—' }}</td><td v-else>{{ a.attributes?.level || '—' }} / {{ a.attributes?.category || '—' }}</td>
                <td>{{ time(a.updatedAt) }}</td><td><div class="button-row"><button class="link" @click="locate(a)">全景定位</button><RouterLink v-if="canEdit" class="link" :to="change(a)">发起变更</RouterLink></div></td>
              </tr></tbody></table></div>
            <Pagination v-model:page="page" v-model:page-size="pageSize" :total="rows.length" />
          </ResourceState>
        </ResourceState>
      </template>
    </ResourceState>
    <RouterLink v-if="tab==='745' && local" class="link" to="/governance?tab=changes">查看本机构变更工单</RouterLink>
  </section>
</template>

<style scoped>
.stats {display:grid;grid-template-columns:repeat(auto-fit,minmax(135px,1fr));padding:16px;gap:12px}
.stats div {padding:14px;border:1px solid var(--line);border-radius:8px;color:var(--muted)}
.stats h2 {margin-top:10px;color:var(--ink)}
.warning-cell {color:#ad241f;white-space:normal;max-width:38em}
.domain-counts { display: grid; gap: 16px; padding: 16px; }
.domain-counts div { display: grid; grid-template-columns: 6em 1fr 4em; gap: 12px; align-items: center; }
.domain-counts progress { width: 100%; accent-color: var(--action); }
.domain-counts strong { text-align: right; }
</style>
