<script setup lang="ts">
import { computed,ref,onMounted } from 'vue'
import type {EChartsOption} from 'echarts'
import Chart from '../Chart.vue'
import {api,user,errorText} from '../api'
const props=defineProps<{sheet:{columns:string[];rows:string[][]}}>()
const grades=['高危','预警','良好','优秀'],colors=['#b70000','#b35300','#376998','#22714c']
const mean=(rows:string[][])=>Number((rows.reduce((n,r)=>n+Number(r[2]),0)/rows.length).toFixed(1))
const ranking=computed(()=>{
  const groups=new Map<string,string[][]>()
  for(const r of props.sheet.rows){if(!groups.has(r[1]))groups.set(r[1],[]);groups.get(r[1])!.push(r)}
  return [...groups].map(([name,rows])=>({name,value:mean(rows)})).sort((a,b)=>b.value-a.value)
})
const gauge=computed<EChartsOption>(()=>({series:[{type:'gauge',radius:'88%',axisLine:{lineStyle:{width:12,color:[[.6,colors[0]],[.75,colors[1]],[.9,colors[2]],[1,colors[3]]]}},pointer:{width:4},detail:{fontSize:24,offsetCenter:[0,'72%']},data:[{value:mean(props.sheet.rows)}]}]}))
const bars=computed<EChartsOption>(()=>({tooltip:{trigger:'axis'},grid:{left:44,top:28,right:20,bottom:72},xAxis:{type:'category',data:ranking.value.map(x=>x.name),axisLabel:{rotate:24}},yAxis:{type:'value',max:100},series:[{type:'bar',barMaxWidth:36,itemStyle:{color:'#c00000'},label:{show:true,position:'top'},data:ranking.value}]}))
const grade=ref('低分'),detail=ref<string[]>(),pending=ref(false),message=ref('')
const filtered=computed(()=>props.sheet.rows.filter(r=>grade.value==='全部'||(grade.value==='低分'?Number(r[2])<75:r[3]===grade.value)))
const high=computed(()=>props.sheet.rows.filter(r=>r[3]==='高危'))
const editor=computed(()=>['ADMIN','DESIGNER'].includes(user.value?.role||''))
const auto=ref<{enabled:boolean;result:string}>()
async function watchHealth(toggle=false){
  if(toggle&&!auto.value?.enabled&&!window.confirm('启用后每天扫描本机构全部资产，自动创建高危风险和整改任务，由当前管理员负责，期限 7 天。确认启用？'))return
  pending.value=true
  try{auto.value=await api('/reporting/studio/health-watch',toggle?{method:'POST',body:{enabled:!auto.value?.enabled}}:{})}
  catch(e){message.value=errorText(e)}finally{pending.value=false}
}
onMounted(()=>{if(user.value?.role==='ADMIN')void watchHealth()})
async function assign(items:string[][]){
  if(!window.confirm(`为 ${items.length} 条高危资产建立风险和整改任务，由当前账号负责，期限 7 天。已存在开放预警的资产会跳过。`))return
  pending.value=true
  try{const result=await api<{created:number}>('/reporting/studio/health',{method:'POST',body:items.map(r=>r[10])});message.value=`新增 ${result.created} 项整改任务，已跳过重复或不再高危的资产。`}
  catch(e){message.value=errorText(e)}finally{pending.value=false}
}
</script>
<template>
  <div v-if="auto" class="button-row padded"><button class="button" :disabled="pending" @click="watchHealth(true)">{{auto.enabled?'停用':'启用'}}每日自动派发高危整改</button>{{auto.result}}</div>
  <div v-if="sheet.rows.length" class="padded">
    <div class="dash-row"><div><h2>综合得分</h2><Chart :option="gauge" label="全域资产平均分" /></div><div><h2>业务域平均分排名</h2><Chart :option="bars" label="业务域排名" /></div></div>
    <p class="muted">台账完整、合规达标、风险处置各 20%，变更一次通过和接口稳定各 15%，老旧治理 10%。无观测项剔除后按比例加权，域及全域取资产均分。优秀 ≥90，良好 ≥75，预警 ≥60，其余高危。</p>
    <div class="button-row"><button v-for="(g,i) in grades" :key="g" class="button" :style="{color:colors[i]}" @click="grade=g">{{g}} · {{sheet.rows.filter(r=>r[3]===g).length}}</button>
    <select v-model="grade" aria-label="健康等级"><option>低分</option><option>全部</option><option v-for="g in grades" :key="g">{{g}}</option></select>
    <button v-if="editor" class="button primary" :disabled="pending||!high.length" @click="assign(high)">批量派发全部高危整改（{{high.length}}）</button><RouterLink class="link" to="/governance?tab=risks">风险预警中心</RouterLink></div>
    <p role="status">{{message}}</p>
    <div class="table-scroll"><table><thead><tr><th v-for="c in sheet.columns.slice(0,10)" :key="c">{{c}}</th><th>治理</th></tr></thead><tbody>
      <tr v-for="r in sheet.rows" :key="r[10]" :class="{hide:!filtered.includes(r)}"><td v-for="(v,i) in r.slice(0,10)" :key="i" :style="i===2||i===3?{color:colors[grades.indexOf(r[3])],fontWeight:700}:{}">{{v}}</td><td><button class="button" @click="detail=r">资产详情</button></td></tr>
    </tbody></table></div><p v-if="!filtered.length" class="empty-mini">当前等级暂无资产</p>
    <section v-if="detail" class="panel padded"><div class="panel-heading"><h2>{{detail[0]}} · {{detail[12]}}</h2><button class="button" @click="detail=undefined">关闭</button></div><p>{{detail[11]}} · {{detail[1]}} · {{detail[3]}} {{detail[2]}} 分</p>
      <p v-for="(v,i) in detail.slice(4,10)" :key="i">{{sheet.columns[i+4]}}　{{v==='—'?'无观测':v+' 分'}}</p>
      <button v-if="editor && detail[3]==='高危'" class="button primary" :disabled="pending" @click="assign([detail])">发起整改工单</button>
      <RouterLink class="link" :to="{path:detail[11]==='BUSINESS'?'/business':'/it',query:{asset:detail[10],domain:detail[11]}}">查看资产台账</RouterLink></section>
  </div>
</template>
<style scoped>.button-row{flex-wrap:wrap;margin:14px 0}.hide{display:none}td{white-space:normal;min-width:64px}@media print{.hide{display:table-row}.button-row,section{display:none}td,th{min-width:0;font-size:9px;padding:3px}}</style>
