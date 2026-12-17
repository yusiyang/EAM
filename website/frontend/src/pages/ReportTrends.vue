<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import type {EChartsOption} from 'echarts'
import Chart from '../Chart.vue'
import {api,download,errorText} from '../api'
import {label} from '../ui'
import {studio} from './ReportLibrary.vue'
const props=defineProps<{risk:boolean}>()
const today=new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai'}).format(new Date())
const source=ref<string[][]>([]),columns=ref<string[]>([]),error=ref(''),loading=ref(false)
const start=ref(''),end=ref(''),selected=ref<Record<number,string>>({}),dimension=ref(props.risk?4:3)
const dimensions=props.risk?[4,3,1,12,11]:[1,7,3,2]
const body={kind:props.risk?'risks':'projects'}
async function load(){
  loading.value=true;error.value=''
  try{const result=await api<{columns:string[];rows:string[][]}>(studio+'/preview',{method:'POST',body});source.value=result.rows;columns.value=result.columns}
  catch(e){error.value=errorText(e)}finally{loading.value=false}
}
onMounted(load)
const date=(s:string)=>/^\d{4}-\d{2}-\d{2}$/.test(s)
const rows=computed(()=>source.value.filter(r=>{
  const d=props.risk?r[9]:date(r[4])?r[4]:r[8]
  return (!start.value||date(d)&&d>=start.value)&&(!end.value||date(d)&&d<=end.value)&&dimensions.every(i=>!selected.value[i]||selected.value[i]===r[i])
}))
const done=(r:string[])=>r[props.risk?5:3]==='CLOSED'
const overdue=(r:string[])=>{const d=r[props.risk?6:5];return date(d)&&!done(r)&&d<today&&(props.risk||r[3]!=='TERMINATED')}
const aged=(r:string[])=>props.risk&&!done(r)&&['HIGH','CRITICAL'].includes(r[4])&&date(r[9])&&Date.parse(today)-Date.parse(r[9])>=30*86400000
const alerts=computed(()=>rows.value.filter(r=>overdue(r)||aged(r)||!props.risk&&date(r[11])&&date(r[5])&&r[11]>r[5]).sort((a,b)=>Number(aged(b))-Number(aged(a))||a[props.risk?6:5].localeCompare(b[props.risk?6:5])))
function stats(items:string[][]){
  const closed=items.filter(done).length,base=props.risk?items.length:items.filter(r=>r[3]!=='TERMINATED').length
  const rate=base?`${(100*closed/base).toFixed(1)}%`:'—'
  return props.risk?{'当日新增':items.filter(r=>r[9]===today).length,'未关闭':base-closed,'已处置':closed,'闭环率':rate,'长期高风险':items.filter(aged).length}:
    {'已启动':items.filter(r=>date(r[9])).length,'实施中':items.filter(r=>r[3]==='IMPLEMENTING').length,'已竣工':closed,'完成率':rate,'逾期未竣工':items.filter(overdue).length}
}
function group(index:number){
  const buckets=new Map<string,string[][]>()
  for(const row of rows.value){const name=row[index];if(!buckets.has(name))buckets.set(name,[]);buckets.get(name)!.push(row)}
  return [...buckets].map(([name,items])=>({name:label(name),value:items.length,stats:stats(items),late:items.filter(overdue).length})).sort((a,b)=>b.late-a.late||b.value-a.value)
}
const groups=computed(()=>group(dimension.value)),comparison=computed(()=>group(props.risk?11:1))
const monthly=computed(()=>{
  const map=new Map<string,number[]>()
  for(const row of rows.value)(props.risk?[9,10]:[9,10,11]).forEach((index,i)=>{
    if(!date(row[index]))return
    const month=row[index].slice(0,7);if(!map.has(month))map.set(month,[0,0,0]);map.get(month)![i]++
  })
  return [...map].sort(([a],[b])=>a.localeCompare(b))
})
const series=props.risk?['新增','已关闭']:['启动实施','上线','竣工']
const trend=computed<EChartsOption>(()=>({color:['#c00000','#db951a','#557395'],tooltip:{trigger:'axis'},legend:{},grid:{left:40,right:25,bottom:45},xAxis:{type:'category',data:monthly.value.map(([month])=>month)},yAxis:{type:'value',minInterval:1},series:series.map((name,i)=>({name,type:'line',data:monthly.value.map(([,v])=>v[i])}))}))
const chart=computed<EChartsOption>(()=>({color:['#c00000','#ed645d','#e8a338','#627a94','#955368'],tooltip:{trigger:'item'},series:[{type:'pie',radius:['32%','65%'],label:{formatter:'{b} {d}%'},data:groups.value.map(({name,value})=>({name,value}))}]}))
async function exportAll(){
  const table=[['统计日期',today],Object.keys(stats(rows.value)),Object.values(stats(rows.value)),['月份',...series],...monthly.value.map(([m,v])=>[m,...v.slice(0,series.length)]),[columns.value[dimension.value],'数量',...Object.keys(stats([]))],...groups.value.map(g=>[g.name,g.value,...Object.values(g.stats)]),[props.risk?'部门':'业务域','逾期',...Object.keys(stats([]))],...comparison.value.map(g=>[g.name,g.late,...Object.values(g.stats)]),['滞后与预警'],columns.value,...alerts.value,['完整明细'],columns.value,...rows.value]
  const csv=table.map(line=>line.map(v=>{const s=String(v).replace(/[\u0000-\u001f]/g,' ');return `"${/^[\s\p{Cf}]*[=+@＝＋＠－-]/u.test(s)?"'":''}${s.replaceAll('"','""')}"`}).join(',')).join('\r\n')
  try{await api(studio+'/analysis-export',{method:'POST',body:{...body,rows:rows.value.length}})}catch(e){error.value=errorText(e);return}
  download(new Blob(['\uFEFF',csv],{type:'text/csv;charset=utf-8'}),`${props.risk?'风险分布统计':'建设月度进度'}-${today}.csv`)
}
</script>
<template>
  <section class="panel padded">
    <div class="panel-heading"><h2>{{risk?'风险分布与薄弱领域':'建设阶段与月度进度'}}</h2><button class="button primary" :disabled="!rows.length" @click="exportAll">导出{{risk?'完整风险分布':'建设月度进度'}} CSV</button></div>
    <p v-if="error" role="alert" class="inline-error">{{error}} <button class="button" @click="load">重试</button></p>
    <p v-if="loading" role="status">正在汇总事件…</p>
    <template v-else>
      <div class="button-row"><select v-for="i in dimensions" :key="i" v-model="selected[i]" :aria-label="columns[i]"><option :value="undefined">全部{{columns[i]}}</option><option v-for="v in [...new Set(source.map(r=>r[i]))]" :key="v" :value="v">{{label(v)}}</option></select>
        {{risk?'产生日期':'计划开始或登记日'}}<input v-model="start" aria-label="开始日期" type="date">至<input v-model="end" aria-label="截止日期" type="date"><button class="button" @click="selected={};start='';end=''">重置</button></div>
      <div class="metrics"><div v-for="(v,k) in stats(rows)" :key="k" class="metric"><span>{{k}}</span><strong>{{v}}</strong></div></div>
      <details v-if="alerts.length" open><summary class="inline-error">{{risk?'逾期或满 30 天未关闭的高及重大风险':'逾期及延迟竣工项目'}} · {{alerts.length}}</summary>
        <div class="table-scroll"><table><thead><tr><th>名称</th><th>业务域</th><th>{{risk?'等级':'改造类型'}}</th><th>期限</th><th>{{risk?'产生日期':'实际竣工'}}</th></tr></thead><tbody><tr v-for="(r,i) in alerts" :key="i"><td class="inline-error">{{r[0]}}</td><td>{{r[1]}}</td><td>{{label(r[risk?4:7])}}</td><td>{{r[risk?6:5]}}</td><td>{{r[risk?9:11]}}</td></tr></tbody></table></div>
      </details>
      <div class="dash-row"><div><select v-model="dimension" aria-label="分布维度"><option v-for="i in dimensions" :key="i" :value="i">{{columns[i]}}分布</option></select><Chart v-if="groups.length" :option="chart" label="数量占比" /></div>
        <div><h2>月度事件趋势</h2><Chart v-if="monthly.length" :option="trend" label="月度趋势" /><p v-else class="empty-mini">暂无可追溯事件</p></div></div>
      <p class="muted">按筛选范围内记录的审计日期统计，缺失事件不推算。{{risk?'处置取当前已关闭风险的最后关闭日期。部门按逾期量排序。':'完成率排除已终止项目。'}}</p>
      <div class="table-scroll"><table><thead><tr><th>{{risk?'责任部门':'业务域'}}</th><th>逾期</th><th v-for="(_,k) in stats([])" :key="k">{{k}}</th></tr></thead><tbody><tr v-for="(g,i) in comparison" :key="i"><td>{{g.name}}</td><td :class="{'inline-error':g.late}">{{g.late}}</td><td v-for="(v,k) in g.stats" :key="k">{{v}}</td></tr></tbody></table></div>
    </template>
  </section>
</template>
<style scoped>.button-row{flex-wrap:wrap;margin:14px 0;gap:7px}.table-scroll{max-height:275px;margin:12px 0}.dash-row,details{margin:16px 0}summary{cursor:pointer}select{max-width:200px}.metrics{grid-template-columns:repeat(auto-fit,minmax(118px,1fr))}</style>
