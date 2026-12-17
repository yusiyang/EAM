<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, download, errorText } from '../api'
import CockpitChart from './CockpitChart.vue'
import { favorites } from '../favorites'
const starred = ref<{name:string;to:string}[]>([])
import { assetLink, available, blocks, charts, defaults, dimensions, metrics, percent, permitted, readViews, readWorkspace, shortcuts, text, tile, viewPath, type Summary, type View, type Workspace } from './cockpit'

const route = useRoute(), router = useRouter()
const result = ref<Summary>(), busy = ref(false), error = ref(''), prefError = ref(''), saving = ref(false)
const workspace = ref<Workspace>({layout:defaults(),links:[],groups:[]})
const views = ref<View[]>([]), name = ref(''), ready = ref(false)
const filters = ref<Record<string,string>>(Object.fromEntries(Object.keys(dimensions).map(k => [k,'']))), focus = ref('priority'), value = ref(''), page = ref(1)
const details = ref<HTMLElement>(), reveal = ref(false)
const layout = computed(() => {
  const list = workspace.value.layout.filter(t => available(t.key))
  return reveal.value && !list.some(t => t.key==='details') ? [...list,tile('details')] : list
})
const title = computed(() => (charts[focus.value] || metrics[focus.value] || '高风险或待梳理') + (value.value ? ` · ${text(focus.value,value.value)}` : ''))
const month = computed(() => result.value?.asOf.slice(0,7) || '')
let serial = 0, debounce = 0, timer = 0
async function load() {
  window.clearTimeout(debounce)
  const request = ++serial
  busy.value = true; error.value = ''
  try {
    const query = new URLSearchParams({...filters.value,focus:focus.value,value:value.value,page:String(page.value)})
    const data = await api<Summary>(`/workbench/cockpit?${query}`,{timeout:90000})
    if (request === serial) result.value = data
  } catch (e) { if (request === serial) { error.value = errorText(e); result.value = undefined } }
  finally { if (request === serial) busy.value = false }
}
function refresh() {
  serial++; busy.value = true; window.clearTimeout(debounce)
  debounce = window.setTimeout(load,220)
}
function apply(view?:View) {
  filters.value = Object.fromEntries(Object.keys(dimensions).map(k => [k,view?.filters[k] || '']))
  name.value = view?.name || ''
  focus.value = 'priority'; value.value = ''; page.value = 1; reveal.value = false
  refresh()
}
function fromRoute() { apply(views.value.find(v => v.name === route.query.view)) }
watch(() => route.query.view, () => { if (ready.value) fromRoute() })
async function saveView(remove=false) {
  const key = name.value.trim()
  if (!key || saving.value) return
  const next = views.value.filter(v => v.name !== key)
  if (!remove) next.push({name:key,filters:{...filters.value}})
  saving.value = true
  try {
    await api(viewPath,{method:'PUT',body:{views:next}})
    views.value = next; name.value = remove ? '' : key; prefError.value = ''
  } catch (e) { prefError.value = errorText(e) }
  finally { saving.value = false }
}
function drill(key:string, item='') {
  if (key==='open' || key==='pending') { router.push(`/workbench?tab=${key==='open'?'risks':'pending'}`); return }
  if (key in dimensions && item) filters.value[key] = item
  focus.value = key; value.value = item; page.value = 1; reveal.value = true
  const task = load(), request = serial
  task.then(async () => {
    if (request !== serial || !result.value) return
    if (item && result.value.matches === 1) {
      await router.push(assetLink(result.value.rows[0]))
      return
    }
    await nextTick()
    details.value?.scrollIntoView({block:'nearest'})
  })
}
function changePage(delta:number) { page.value += delta; load() }
function hint(key:string, m:Record<string,number>) {
  if (key==='added' || key==='retired') {
    const prior = m[key==='added'?'priorAdded':'priorRetired']
    return `去年同期 ${prior} · 同比 ${prior ? ((m[key]-prior)*100/prior).toFixed(1)+'%' : '—'}`
  }
  return ['adapted','secret','high','due'].includes(key) ? `占比 ${percent(m[key],m.total)}` : ''
}
function report(r:Summary) {
  const rows:unknown[][] = [['基线',r.baseline,'统计时间',r.asOf], ...Object.entries(dimensions).map(([k,l]) => [l,filters.value[k]?text(k,filters.value[k]):'全部']),['指标','数量','占比或同比']]
  for (const [k,l] of Object.entries(metrics)) if (k in r.metrics) rows.push([l,r.metrics[k],hint(k,r.metrics)])
  rows.push(['分布','类别或月份','数量','占比'])
  for (const [key,values] of Object.entries(r.charts)) for (const [n,count] of Object.entries(values)) {
    rows.push([charts[key] || (key==='added'?'新增':'退役'),text(key,n),count,key in charts ? percent(count,r.metrics.total):''])
  }
  rows.push([title.value,`第 ${page.value} 页`, `共 ${r.matches} 项`],['编码','名称','架构域','业务域','关联风险','最近发布','首次发布','退役生效'])
  for (const a of r.rows) rows.push([a.code,a.name,text('domain',a.domain),a.business,a.risks,a.updated,a.added,a.retired])
  const csv = rows.map(line => line.map(v => `"${String(v ?? '').replace(/^([\s]*[=+@-])/,"'$1").replaceAll('"','""')}"`).join(',')).join('\r\n')
  download(new Blob(['\ufeff',csv],{type:'text/csv;charset=utf-8'}),`驾驶舱统计-${month.value}.csv`)
}
function schedule() {
  const now = Date.now(), day = 86400000
  timer = window.setTimeout(() => { if (['added','retired'].includes(focus.value)) apply({name:name.value,filters:filters.value}); else load(); schedule() },day-(now+8*3600000)%day+1000)
}
onMounted(() => {
  readWorkspace().then(async w => {
    workspace.value = w
    if (!favorites.value.length || !w.layout.some(t=>t.key==='favorites')) return
    const ids = favorites.value.map(a=>encodeURIComponent(a.id)).join(',')
    const assets = await api<{id:string;domain:string;name:string}[]>(`/workbench/cockpit/assets?ids=${ids}`)
    starred.value = assets.map(a=>({name:a.name,to:assetLink(a)})).filter(a=>!w.links.some(l=>l.to===a.to))
  }).catch(e => prefError.value = errorText(e))
  readViews().then(v => { views.value = v; ready.value = true; if (route.query.view) fromRoute() }).catch(e => prefError.value = errorText(e))
  load(); schedule()
})
onBeforeUnmount(() => { serial++; window.clearTimeout(timer); window.clearTimeout(debounce) })
</script>
<template>
  <div class="cockpit">
    <section class="panel filters">
      <div class="bar"><strong>架构资产全局总览</strong><small>{{ busy ? '更新中…' : result?.asOf.slice(0,19).replace('T',' ') }} 北京时间</small>
        <RouterLink class="link" to="/workbench?tab=workspace">自定义首页</RouterLink><button @click="load">刷新</button><button class="primary" :disabled="busy || !result" @click="result && report(result)">批量导出统计 CSV</button>
      </div>
      <div class="bar"><label v-for="(caption,key) in dimensions" :key="key">{{ caption }}
        <select v-model="filters[key]" @change="apply({name,filters})"><option value="">全部</option><option v-for="n in result?.options[key]" :key="n" :value="n">{{ text(key,n) }}</option></select>
      </label><button @click="apply()">重置</button></div>
      <div class="bar"><input v-model.trim="name" aria-label="视图名称" placeholder="视图名称" maxlength="32"><button :disabled="!ready || saving || !name" @click="saveView()">{{ views.some(v=>v.name===name)?'更新':'保存' }}视图</button>
        <button v-if="views.some(v=>v.name===name)" :disabled="saving" @click="saveView(true)">删除视图</button>
        <button v-for="v in views" :key="v.name" class="link" @click="apply(v)">{{ v.name }}</button>
      </div>
      <details><summary>统计口径</summary>按当前组织基线及当前属性筛选。新增按首版发布日期，退役按已执行下线的首次生效日，本月累计与去年同月同日止对比，基数为零时不计算增幅。风险按未关闭记录，风险类型按资产去重，可交叉。待梳理指满 90 天未发布。占比以筛选后资产为分母。全组织风险与个人待审批不受资产筛选影响。导出包含所有统计及当前页明细。</details>
      <div v-if="prefError" role="alert">个人配置 · {{ prefError }}</div><div v-if="error" role="alert">{{ error }}</div>
    </section>
    <div v-if="result" class="grid" :aria-busy="busy">
      <section v-for="t in layout" :key="t.key" class="panel cell" :style="{'--span':t.width}">
        <button v-if="t.key in metrics" class="metric" :disabled="busy" @click="drill(t.key,['added','retired'].includes(t.key)?month:'')">{{ blocks[t.key] }}<strong>{{ result.metrics[t.key] ?? '—' }}</strong><small>{{ hint(t.key,result.metrics) }}</small></button>
        <CockpitChart v-else-if="t.key in charts" :kind="t.key" :result="result" @drill="drill" />
        <div v-else-if="t.key==='quick'" class="bar links"><strong>快捷操作</strong><RouterLink v-for="[caption,to] in shortcuts.filter(s=>permitted(s[1]))" :key="to" class="link" :to="to">{{ caption }}</RouterLink></div>
        <div v-else-if="t.key==='favorites'" class="bar links"><strong>我的收藏</strong><RouterLink v-for="l in workspace.links.filter(l=>permitted(l.to))" :key="l.to" class="link" :to="l.to">{{ l.name }}</RouterLink><template v-if="starred.length"><small>本机星标</small><RouterLink v-for="a in starred" :key="a.to" class="link" :to="a.to">{{ a.name }}</RouterLink></template><RouterLink to="/workbench?tab=workspace">管理收藏</RouterLink></div>
        <div v-else :ref="el => { if (el) details=el as HTMLElement }" class="links">
          <div class="bar"><strong>{{ title }} · {{ result.matches }}</strong><button v-for="key in ['priority','high','due','total']" :key="key" class="link" @click="drill(key)">{{ metrics[key] || '重点资产' }}</button></div>
          <div style="overflow:auto"><table><thead><tr><th>资产 / 编码</th><th>架构域</th><th>业务域</th><th>未关闭风险</th><th>最近发布</th><th>关注项</th></tr></thead><tbody><tr v-for="row in result.rows" :key="row.id">
            <td><RouterLink class="link" :to="assetLink(row)">{{ row.name }} · {{ row.code }}</RouterLink></td><td>{{ text('domain',row.domain) }}</td><td>{{ row.business }}</td><td>{{ row.risks }}</td><td>{{ row.updated }}</td><td>{{ row.high?'高及重大风险 ':'' }}{{ row.due?'待梳理':'' }}</td>
          </tr></tbody></table></div>
          <div class="bar"><span v-if="!result.rows.length">当前范围无匹配资产</span><button :disabled="busy || page===1" @click="changePage(-1)">上一页</button>{{ page }} / {{ Math.max(1,Math.ceil(result.matches/10)) }}<button :disabled="busy || page*10>=result.matches" @click="changePage(1)">下一页</button></div>
        </div>
      </section>
    </div>
  </div>
</template>
<style scoped>
.cockpit{container-type:inline-size;min-width:0}.filters,.links{padding:14px}.bar{display:flex;flex-wrap:wrap;align-items:center;gap:10px 14px}.bar+.bar,summary,table{margin-top:12px}.bar strong{margin-right:auto}.filters label{display:grid;flex:1;gap:4px;min-width:115px;color:var(--muted);font-size:12px}.filters select{width:100%;min-width:0}.grid{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px;margin-top:12px}.cell{grid-column:span var(--span);min-width:0;margin:0;overflow:hidden}.metric{width:100%;height:100%;min-height:112px;display:grid;text-align:left;justify-content:start;gap:5px;border:0;padding:14px 18px;background:var(--surface)}.metric strong{font-size:26px;color:var(--action);line-height:1.25}.metric:hover{background:var(--selected-surface)}small,details{font-size:12px;color:var(--muted)}summary{cursor:pointer}[role=alert]{color:var(--action)}.links a{overflow-wrap:anywhere}td,th{white-space:nowrap}@container(max-width:860px){.grid{grid-template-columns:repeat(2,minmax(0,1fr))}.cell{grid-column:span min(2,var(--span))}}@container(max-width:510px){.grid{grid-template-columns:1fr}.cell{grid-column:span 1}}
</style>
