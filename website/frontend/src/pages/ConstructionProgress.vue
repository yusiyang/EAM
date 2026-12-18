<script setup lang="ts">
import { computed, ref } from 'vue'
import type { EChartsOption } from 'echarts'
import { download, errorText, getList, sameId, type Asset, type Draft, type RecordRow } from '../api'
import { label } from '../ui'
import Chart from '../Chart.vue'
import FilteredLedger from './FilteredLedger.vue'

const props = defineProps<{ records: RecordRow[]; assets: Asset[]; changes: RecordRow[]; report?: boolean }>()
const year = ref(''), quarter = ref(''), month = ref('')
const assets = ref<Asset[]>(props.assets), drafts = ref<Draft[]>([]), baselines = ref<RecordRow[]>([])
const loading = ref(false), errors = ref<string[]>([]), exportError = ref('')
async function load() {
  loading.value = true
  errors.value = []
  const jobs = await Promise.allSettled([
    props.assets.length ? Promise.resolve(props.assets) : getList<Asset>('/modeling/assets?projection=labels'),
    getList<Draft>('/modeling/drafts'), getList<RecordRow>('/governance/baselines'),
  ])
  if (jobs[0].status === 'fulfilled') assets.value = jobs[0].value
  if (jobs[1].status === 'fulfilled') drafts.value = jobs[1].value
  if (jobs[2].status === 'fulfilled') baselines.value = jobs[2].value
  jobs.forEach((job,i) => { if (job.status === 'rejected') errors.value.push(`${['资产','个人草稿','基线'][i]}加载失败 · ${errorText(job.reason)}`) })
  loading.value = false
}
void load()
const day = 86400000, today = new Date().toLocaleDateString('sv-SE')
const pad = (n: number) => String(n).padStart(2,'0')
const iso = (ms: number) => new Date(ms).toISOString().slice(0,10)
const rate = (n: number, total: number) => total ? +(100*n/total).toFixed(1) : null
const percent = (v: number|null) => v == null ? '—' : `${v}%`
const period = computed(() => {
  const start = month.value ? +month.value : quarter.value ? (+quarter.value-1)*3+1 : 1
  const end = month.value ? start : quarter.value ? start+2 : 12
  return { first:`${year.value}-${pad(start)}-01`, last:`${year.value}-${pad(end)}-31`,
    name: year.value ? `${year.value}年${month.value ? `${month.value}月` : quarter.value ? `第${quarter.value}季度` : ''}` : '全部年份' }
})
const plans = computed(() => {
  const byId = new Map(assets.value.map(a => [String(a.id),a]))
  const byDraft = new Map(drafts.value.map(d => [String(d.id),d]))
  return props.records.map(row => {
    const start = String(row.data?.plannedStart || ''), end = String(row.data?.plannedEnd || '')
    const domain = String(row.data?.businessDomain || '未填写')
    const late = !!end && end < today && !['CLOSED','TERMINATED'].includes(String(row.status))
    const changes = props.changes.filter(c => sameId(c.projectId,row.id))
    const released = rate(changes.filter(c => c.status === 'RELEASED').length,changes.length)
    const bases = baselines.value.filter(b => sameId(b.projectId,row.id) || changes.some(c => sameId(c.baselineId,b.id) || sameId(c.id,b.changeId)))
    const work = changes.map(c => {
      const asset = byId.get(String(c.assetId)), draft = byDraft.get(String(c.draftId))
      const name = asset?.name || draft?.name || c.name || String(c.id)
      const to = asset ? { path:asset.domain === 'BUSINESS' ? '/business' : '/it', query:{ asset:asset.id, domain:asset.domain } }
        : draft?.status === 'DRAFT' ? { path:'/modeling', query:{tab:'drafts',draft:draft.id} }
        : { path:'/governance', query:{tab:'changes',change:c.id} }
      return { id:String(c.assetId || c.draftId || c.id), name, to, asset, draft, change:c }
    })
    return { ...row, start, end, domain, late, changes, released, bases, work, dated:!!start && !!end && start <= end }
  }).sort((a,b) => Number(b.late)-Number(a.late) || a.start.localeCompare(b.start))
})
type Project = typeof plans.value[number]
const years = computed(() => {
  const result = new Set<number>()
  for (const p of plans.value) {
    const end = Number((p.end || p.start).slice(0,4))
    for (let y = Number((p.start || p.end).slice(0,4)); y && y <= end; y++) result.add(y)
  }
  return [...result].sort((a,b) => b-a)
})
const projects = computed(() => plans.value.filter(p => !year.value || ((p.start || p.end) <= period.value.last && (p.end || p.start) >= period.value.first)))
const columns = ['项目','业务域','阶段','计划开始','计划完成','进度提示','关联变更发布率','项目工单','架构基线','关联资产 / 草稿','项目编码']
const cells = (p: Project) => [p.name,p.domain,label(p.status),p.start,p.end,p.late ? '逾期未竣工' : '—',percent(p.released),
  p.changes.map(c => `${c.name || ''} ${c.id} ${label(c.status)}`).join('、'),p.bases.map(b => b.code || b.id).join('、'),p.work.map(w => w.name).join('、'),p.code]
function metrics(rows: Project[]) {
  const closed = rows.filter(p => p.status === 'CLOSED').length
  return { 项目数:rows.length, 已竣工:closed, 竣工率:percent(rate(closed,rows.filter(p => p.status !== 'TERMINATED').length)), 逾期未竣工:rows.filter(p => p.late).length }
}
function groups(rows: Project[]) {
  const domains = new Map<string,Project[]>()
  for (const p of rows) {
    if (!domains.has(p.domain)) domains.set(p.domain,[])
    domains.get(p.domain)!.push(p)
  }
  return Array.from(domains,([name,items]) => {
    const unique = new Map(items.flatMap(p => p.work).map(w => [w.id,w]))
    const done = [...unique.values()].filter(w => w.asset).length
    const stats = metrics(items)
    return { name, stats, total:unique.size, done, coverage: errors.value.some(e => e.startsWith('资产')) ? null : rate(done,unique.size), completion:parseFloat(stats.竣工率) }
  })
}
function pending(rows: Project[]) {
  const result = new Map<string, {name:string; project:string; status:string; to:Project['work'][number]['to']}>()
  for (const p of rows) for (const w of p.work) {
    if (!w.asset && w.change.status !== 'RELEASED') result.set(`${p.id}-${w.id}`,{ name:w.name, project:`${p.domain} · ${p.name}`, status:label(w.change.status),to:w.to })
  }
  if (!year.value && rows.length === plans.value.length) for (const d of drafts.value) {
    if (d.status !== 'DRAFT' || d.assetId || props.changes.some(c => sameId(c.draftId,d.id))) continue
    result.set(String(d.id),{ name:d.name,project:'未关联项目 · 我的草稿',status:label(d.status),to:{path:'/modeling',query:{tab:'drafts',draft:d.id}} })
  }
  return [...result.values()]
}
const note = '竣工率排除已终止项目。甘特图按完整计划周期绘制，深色段为可见关联工单发布率，灰色为未发布或无工单，红色标记逾期。资产梳理率按项目关联资产去重后已纳入当前基线的比例统计。待建模列出尚未纳入基线的未发布工单及本人新建草稿，未关联项目的草稿仅在全部项目视图展示。'
function schedule(rows: Project[]): EChartsOption {
  const dated = rows.filter(p => p.dated)
  const origin = dated.reduce((n,p) => Math.min(n,Date.parse(p.start)),Infinity)
  const duration = (p: Project) => (Date.parse(p.end)-Date.parse(p.start))/day+1
  const complete = (p: Project) => duration(p)*(p.released || 0)/100
  return {
    animation:false, grid:{left:165,right:95,top:38,bottom:40}, toolbox:{feature:{saveAsImage:{name:'建设计划甘特图'}}},
    tooltip:{renderMode:'richText',formatter:params => {
      const p = dated[(Array.isArray(params) ? params[0] : params).dataIndex]
      return `${p.name}\n${p.start} — ${p.end}\n关联变更发布率 ${percent(p.released)}${p.late ? ' · 逾期' : ''}`
    }},
    xAxis:{type:'value',minInterval:1,axisLabel:{formatter:v => iso(origin+v*day),hideOverlap:true}},
    yAxis:{type:'category',inverse:true,axisLabel:{width:150,overflow:'truncate',interval:0},data:dated.map(p => `${p.late ? '逾期 · ' : ''}${p.name || p.code}`)},
    series:[
      { type:'bar',stack:'plan',silent:true,itemStyle:{color:'transparent'},data:dated.map(p => (Date.parse(p.start)-origin)/day) },
      { type:'bar',stack:'plan',barMaxWidth:18,data:dated.map(p => ({value:complete(p),itemStyle:{color:p.late ? '#b52222':'#326993'}})) },
      { type:'bar',stack:'plan',barMaxWidth:18,label:{show:true,position:'right',formatter:p => percent(dated[p.dataIndex].released)},data:dated.map(p => ({value:duration(p)-complete(p),itemStyle:{color:p.late ? '#ffd4cf':'#dce3ea'}})) },
    ],
  }
}
function comparison(rows: Project[]): EChartsOption {
  const data = groups(rows)
  return { animation:false,tooltip:{trigger:'axis',renderMode:'richText'},legend:{left:12},toolbox:{feature:{saveAsImage:{name:'业务域进度对比'}}},
    grid:{left:165,right:75,top:48,bottom:30},xAxis:{type:'value',max:100,axisLabel:{formatter:'{value}%'}},
    yAxis:{type:'category',inverse:true,axisLabel:{width:148,overflow:'truncate',interval:0},data:data.map(g => g.name)},
    series:[{name:'项目竣工率',type:'bar',itemStyle:{color:'#b32323'},label:{show:true,position:'right',formatter:'{c}%'},data:data.map(g => Number.isFinite(g.completion) ? g.completion : '-')},
      {name:'资产梳理率',type:'bar',itemStyle:{color:'#326993'},label:{show:true,position:'right',formatter:'{c}%'},data:data.map(g => g.coverage ?? '-')}] }
}
const height = (rows: Project[]) => Math.max(200,rows.filter(p => p.dated).length*34+85)
const domainHeight = (rows: Project[]) => Math.max(190,groups(rows).length*58+85)
async function exportReport(rows: Project[], image: boolean) {
  exportError.value = ''
  try {
    const { init } = await import('echarts')
    const title = `${period.value.name}架构建设进度汇报`
    const lines = [title, Object.entries(metrics(rows)).map(([k,v]) => `${k} ${v}`).join('    '),note,...errors.value,
      '业务域进度', ...groups(rows).map(g => `${g.name} · ${g.stats.项目数} 项 · 竣工率 ${g.stats.竣工率} · 资产梳理率 ${percent(g.coverage)} · 逾期 ${g.stats.逾期未竣工} 项`),
      '项目明细',columns.join(' / '),...rows.map(p => cells(p).map(v => v || '—').join(' / ')),
      '待建模与待发布',...pending(rows).map(w => `${w.project} · ${w.name} · ${w.status}`),
      '逾期任务',...rows.filter(p => p.late).map(p => `${p.name} · ${p.end} · ${p.work.map(w => w.name).join('、')}`)]
    const charts: [number,EChartsOption][] = [[domainHeight(rows),comparison(rows)]]
    if (rows.some(p => p.dated)) charts.unshift([height(rows),schedule(rows)])
    const canvas = document.createElement('canvas')
    canvas.width = 1450
    const ctx = canvas.getContext('2d')!
    ctx.font = '16px sans-serif'
    const wrapped = lines.flatMap(line => {
      const parts: string[] = []
      let current = ''
      for (const ch of line) {
        if (ctx.measureText(current+ch).width > 1360) { parts.push(current); current = '' }
        current += ch
      }
      return [...parts,current]
    })
    const chartHeight = charts.reduce((sum,[h]) => sum+h,0)
    canvas.height = (image ? wrapped.length : 2)*28 + chartHeight + 65
    if (canvas.height > 32000) throw new Error('报表过长，请缩小筛选范围后导出。')
    ctx.fillStyle = '#fff'; ctx.fillRect(0,0,canvas.width,canvas.height)
    ctx.fillStyle = '#252b36'; ctx.font = 'bold 22px sans-serif'; ctx.fillText(title,30,35)
    ctx.font = '16px sans-serif'; ctx.fillText(lines[1],30,68)
    let top = 85
    for (const [h,option] of charts) {
      const layer = document.createElement('canvas'); layer.width = 1390; layer.height = h
      const chart = init(layer,undefined,{devicePixelRatio:1,width:1390,height:h})
      try { chart.setOption({...option,toolbox:{show:false}}); ctx.drawImage(layer,30,top) } finally { chart.dispose() }
      top += h
    }
    if (image) {
      wrapped.slice(2).forEach((line,i) => ctx.fillText(line,30,top+28*(i+1)))
      canvas.toBlob(blob => { if (blob) download(blob,`${title}.png`); else exportError.value = '生成图片失败，请缩小筛选范围。' })
    } else {
      const doc = document.implementation.createHTMLDocument(title)
      const meta = doc.createElement('meta'); meta.setAttribute('charset','utf-8'); doc.head.prepend(meta)
      doc.body.style.cssText = 'max-width:1250px;margin:auto;padding:24px;font:16px/1.65 sans-serif;color:#252b36;overflow-wrap:anywhere'
      const img = doc.createElement('img'); img.src = canvas.toDataURL(); img.style.width = '100%'; doc.body.append(img)
      for (const line of lines.slice(2)) {
        const el = doc.createElement(['业务域进度','项目明细','待建模与待发布','逾期任务'].includes(line) ? 'h2' : 'p')
        el.textContent = line; doc.body.append(el)
      }
      download(new Blob(['<!doctype html>',doc.documentElement.outerHTML],{type:'text/html;charset=utf-8'}),`${title}.html`)
    }
  } catch (e) { exportError.value = errorText(e) }
}
</script>

<template>
  <div class="button-row">
    <select v-model="year" aria-label="计划年份" @change="quarter=''; month='' "><option value="">全部年份</option><option v-for="y in years" :key="y" :value="String(y)">{{ y }} 年</option></select>
    <select v-model="quarter" :disabled="!year" aria-label="计划季度" @change="month='' "><option value="">全年</option><option v-for="q in 4" :key="q" :value="String(q)">第 {{ q }} 季度</option></select>
    <select v-model="month" :disabled="!year" aria-label="计划月份" @change="quarter = month ? String(Math.ceil(+month/3)) : quarter"><option value="">全部月份</option><option v-for="m in 12" :key="m" :value="String(m)">{{ m }} 月</option></select>
  </div>
  <p v-if="loading" role="status">正在核对资产、草稿和基线…</p>
  <p v-else-if="errors.length" role="alert">{{ errors.join(' · ') }} <button class="link" @click="load">重试</button></p>
  <FilteredLedger :title="report ? '建设项目进度分析' : '建设计划与逾期跟踪'" :rows="projects" :columns="columns" :cells="cells" :filters="['业务域','阶段','进度提示']" date="计划完成">
    <template #default="{ filtered }">
      <div class="metrics"><div v-for="(value,key) in metrics(filtered)" :key="key" class="metric"><span>{{ key }}</span><strong>{{ value }}</strong></div></div>
      <div class="padded">
        <div class="button-row"><h3>{{ period.name }} · 建设计划甘特图</h3>
          <button class="button" :disabled="loading || !filtered.length" @click="exportReport(filtered,false)">导出图文汇报 HTML</button>
          <button class="button" :disabled="loading || !filtered.length" @click="exportReport(filtered,true)">导出完整图片 PNG</button>
        </div>
        <p v-if="exportError" role="alert">{{ exportError }}</p><p class="muted">{{ note }}</p>
        <Chart v-if="filtered.some(p => p.dated)" :height="`${height(filtered)}px`" :option="schedule(filtered)" label="项目计划甘特图" />
        <p v-if="filtered.some(p => !p.dated)" class="muted">{{ filtered.filter(p => !p.dated).length }} 项缺少有效起止日期，仅在明细中展示。</p>
        <h3>业务域进度对比</h3><Chart v-if="filtered.length" :option="comparison(filtered)" :height="`${domainHeight(filtered)}px`" label="业务域进度对比柱状图" />
        <div v-for="g in groups(filtered)" :key="g.name" class="todo-row"><strong>{{ g.name }}</strong>共 {{ g.stats.项目数 }} 项 · 竣工 {{ g.stats.已竣工 }} · 逾期 {{ g.stats.逾期未竣工 }} · 资产梳理 {{ percent(g.coverage) }} {{ g.coverage != null ? `（${g.done}/${g.total}）` : '' }}</div>
        <h3>待建模与待发布 · {{ pending(filtered).length }}</h3>
        <div v-for="(w,i) in pending(filtered)" :key="i" class="todo-row"><RouterLink class="link" :to="w.to">{{ w.name }}</RouterLink>{{ w.project }} · {{ w.status }}</div>
        <h3>逾期任务明细 · {{ metrics(filtered).逾期未竣工 }}</h3>
        <div v-for="p in filtered.filter(item => item.late)" :key="p.id" class="todo-row">
          <RouterLink class="link" :to="p.work[0]?.to || {path:'/projects',query:{project:p.id}}">{{ p.name }}</RouterLink>
          <strong class="inline-error">{{ p.end }} · 逾期 {{ (Date.parse(today)-Date.parse(p.end))/day }} 天</strong>{{ p.domain }} · {{ p.data?.department }}
          <RouterLink v-for="w in p.work" :key="w.change.id" class="link" :to="w.to">{{ w.asset ? '维护资产' : w.draft?.status === 'DRAFT' ? '维护草稿' : '查看工单' }} · {{ w.name }}</RouterLink>
        </div>
      </div>
    </template>
    <template #cell="{row,column,value}">
      <template v-if="column === '项目工单' && row.changes.length"><RouterLink v-for="c in row.changes" :key="c.id" class="link entry" :to="{path:'/governance',query:{tab:'changes',change:String(c.id)}}">{{ c.name || c.id }} · {{ label(c.status) }}</RouterLink></template>
      <template v-else-if="column === '架构基线' && row.bases.length"><RouterLink v-for="b in row.bases" :key="b.id" class="link entry" :to="{path:'/governance',query:{tab:'baselines',baseline:b.id}}">{{ b.code || b.id }}</RouterLink></template>
      <template v-else-if="column === '关联资产 / 草稿' && row.work.length"><RouterLink v-for="w in row.work" :key="w.change.id" class="link entry" :to="w.to">{{ w.name }}</RouterLink></template>
      <strong v-else-if="value === '逾期未竣工'" class="inline-error">{{ value }}</strong><template v-else>{{ value }}</template>
    </template>
    <template #action="{row}"><RouterLink class="link" :to="{path:'/projects',query:{project:row.id}}">项目详情</RouterLink></template>
  </FilteredLedger>
</template>

<style scoped>
.button-row,.todo-row { flex-wrap:wrap; gap:12px }
.entry { display:block; min-width:115px; margin:4px 0 }
h3 { margin:18px 0 10px }
</style>
