<script lang="ts">
export const reports: Record<string,string> = {assets:'架构资产存量明细',inventory:'资产盘点账实核对',legacy:'老旧及冗余资产治理',local:'信创资产替换进度',monthly:'变更工单月度汇总',changes:'变更工单明细',baselines:'发布基线',compliance:'合规违规整改台账',risks:'风险台账',performance:'部门治理绩效',projects:'项目建设',interfaces:'接口调用运行指标',rooms:'机房资源占用',costs:'资源成本',documents:'本人文档清单',health:'资产健康度'}
export const studio='/reporting/studio'
export const severity:Record<string,string>={CRITICAL:'重大',HIGH:'高',MEDIUM:'中',LOW:'低'}
</script>
<script setup lang="ts">
import { computed,ref,watch } from 'vue'
import { api,download,errorText,user } from '../api'
import { label } from '../ui'
import ReportHealth from './ReportHealth.vue'
const props=defineProps<{health:boolean}>()
const groups={资产:['assets','inventory','legacy','local','documents'],变更:['monthly','changes','baselines'],合规:['compliance','risks'],绩效:['performance','projects','health'],资源:['interfaces','rooms','costs']}
const kind=ref(props.health?'health':'assets')
const defaults=()=>({period:'全部',year:new Date().getFullYear(),month:new Date().getMonth()+1,quarter:Math.floor(new Date().getMonth()/3)+1,start:'',end:'',business:'',severity:''})
const filters=ref(defaults()), page=ref(1),busy=ref(false),error=ref(''),note=ref('')
const sheet=ref<{columns:string[];rows:string[][];domains:string[];baseline:string}>()
const key=computed(()=>`eam.studio.${user.value?.orgId}.${user.value?.id}.${kind.value}`)
function restore(){try{filters.value={...defaults(),...JSON.parse(localStorage.getItem(key.value)||'{}')}}catch{filters.value=defaults()}}
watch(kind,restore,{immediate:true})
function save(){try{localStorage.setItem(key.value,JSON.stringify(filters.value));note.value='常用筛选已保存到本机'}catch(e){error.value=errorText(e)}}
const filter=computed(()=>{
  const f=filters.value
  let start:string|null=null,end:string|null=null
  if(f.period==='自定义'){start=f.start||null;end=f.end||null}
  else if(f.period!=='全部'){
    const m=f.period==='年'?1:f.period==='季度'?(f.quarter-1)*3+1:f.month
    const last=m+(f.period==='年'?11:f.period==='季度'?2:0)
    start=`${f.year}-${String(m).padStart(2,'0')}-01`; end=`${f.year}-${String(last).padStart(2,'0')}-${new Date(f.year,last,0).getDate()}`
  }
  return {kind:kind.value,start,end,business:f.business,severity:f.severity}
})
let serial=0
async function load(){
  const n=++serial;error.value='';note.value='';busy.value=true;page.value=1
  const body=filter.value
  try{
    if(body.start&&body.end&&body.start>body.end)throw new Error('开始日期应早于或等于结束日期')
    const data=await api<NonNullable<typeof sheet.value>>(studio+'/preview',{method:'POST',body})
    if(n===serial)sheet.value=data
  }catch(e){if(n===serial){error.value=errorText(e);sheet.value=undefined}}
  finally{if(n===serial)busy.value=false}
}
watch(filter,load,{immediate:true})
async function output(format:string){
  const name=reports[kind.value];error.value=''
  try{const {blob}=await api<{blob:Blob}>(studio+'/export/'+format,{method:'POST',body:filter.value,file:true,timeout:90000});download(blob,`${name}.${format}`)}catch(e){error.value=errorText(e)}
}
function printReport(){window.print()}
const basis=computed(()=>({risks:'风险产生日期',legacy:'风险产生日期',compliance:'风险产生日期',monthly:'提交日',changes:'提交日',documents:'上传日',baselines:'发布日',performance:'资产更新日',inventory:'资产更新日',interfaces:'资产更新日',health:'资产更新日'} as Record<string,string>)[kind.value]||'更新日')
const hints:Record<string,string>={inventory:'按台账与实盘属性核对，缺少任一数量时仅展示已有结论。',performance:'按资产所属部门统计关联风险闭环率，未配置正式考核分值。',interfaces:'调用指标来自接口属性，运行事件来自接口事件台账。',local:'仅列示标注信创适配或替换信息的资产。',rooms:'仅列示机房或已标注所属机房的资产。',legacy:'按老旧、冗余风险及其整改记录统计。',compliance:'按合规类风险及关联整改记录统计。'}
</script>
<template>
  <div class="library" :class="{wide:health}">
    <aside v-if="!health" class="panel"><div v-for="(items,group) in groups" :key="group"><h3>{{group}}</h3><button v-for="item in items" :key="item" :aria-pressed="kind===item" @click="kind=item">{{reports[item]}}</button></div></aside>
    <section class="panel report">
      <div class="panel-heading"><h2>{{reports[kind]}} · {{sheet?.rows.length??'—'}}</h2><div class="button-row"><button class="button" :disabled="!sheet || busy" @click="printReport">打印归档</button><button v-for="fmt in ['csv','xlsx']" :key="fmt" class="button primary" :disabled="busy||!sheet" @click="output(fmt)">导出 {{fmt.toUpperCase()}}</button></div></div>
      <div class="button-row padded">
        <select v-model="filters.period" aria-label="统计周期"><option>全部</option><option>年</option><option>季度</option><option>月</option><option>自定义</option></select>
        <template v-if="filters.period==='自定义'"><input v-model="filters.start" aria-label="起始日期" type="date">至<input v-model="filters.end" aria-label="结束日期" type="date"></template>
        <template v-else-if="filters.period!=='全部'"><input v-model.number="filters.year" type="number" min="1900" max="9999" aria-label="年度"><select v-if="filters.period==='季度'" v-model="filters.quarter" aria-label="季度"><option v-for="q in 4" :key="q" :value="q">第{{q}}季度</option></select><select v-if="filters.period==='月'" v-model="filters.month" aria-label="月份"><option v-for="m in 12" :key="m" :value="m">{{m}}月</option></select></template>
        <template v-if="!['documents','baselines'].includes(kind)"><select v-model="filters.business" aria-label="业务域"><option value="">全集团（授权范围）</option><option v-for="d in sheet?.domains" :key="d">{{d}}</option></select>
        <select v-model="filters.severity" aria-label="风险等级"><option value="">全部风险等级</option><option v-for="(v,k) in severity" :key="k" :value="k">{{v}}</option></select></template>
        <button class="button" @click="save">保存常用筛选</button><button class="button" @click="filters=defaults()">重置</button>
      </div>
      <p class="muted padded">按{{basis}}统计 · {{filter.start||'不限'}} 至 {{filter.end||'不限'}} · {{filter.business||'全部可见业务域'}} · {{severity[filter.severity]||'全部等级'}}。{{hints[kind]}} 未标注值不作零值处理。</p>
      <p v-if="error" class="inline-error padded" role="alert">{{error}} <button class="button" @click="load">重试</button></p>
      <p v-if="note" class="padded" role="status">{{note}}</p>
      <p v-if="busy" class="empty-mini">正在统计…</p>
      <template v-else-if="sheet">
        <ReportHealth v-if="kind==='health'" :sheet="sheet" />
        <div v-else class="table-scroll"><table><thead><tr><th v-for="c in sheet.columns" :key="c">{{c}}</th></tr></thead><tbody><tr v-for="(line,i) in sheet.rows" :key="i" :class="{off:Math.floor(i/50)+1!==page}"><td v-for="(v,j) in line" :key="j">{{['状态','工单状态','架构域','风险类型','类型'].includes(sheet.columns[j])?label(v):v||'—'}}</td></tr></tbody></table></div>
        <p v-if="!sheet.rows.length" class="empty-mini">当前范围暂无记录</p>
        <div v-if="sheet.rows.length>50 && kind!=='health'" class="button-row padded"><button class="button" :disabled="page===1" @click="page--">上一页</button>{{page}} / {{Math.ceil(sheet.rows.length/50)}}<button class="button" :disabled="page*50>=sheet.rows.length" @click="page++">下一页</button></div>
      </template>
    </section>
  </div>
</template>
<style scoped>
.library{display:grid;grid-template-columns:205px minmax(0,1fr);gap:16px;align-items:start}.wide{display:block}.report{min-width:0}aside{padding:10px}aside h3{font-size:13px;margin:10px;color:var(--muted)}aside button{display:block;text-align:left;border:none;width:100%;padding:8px 10px;border-radius:5px;color:inherit;background:none;cursor:pointer}aside button:hover,aside button[aria-pressed=true]{background:#fff1ee;color:var(--action);font-weight:600}.button-row,.panel-heading{flex-wrap:wrap;gap:8px}input[type=number]{width:92px}select{max-width:220px}.off{display:none}td{white-space:normal;overflow-wrap:anywhere;min-width:85px}
@media(max-width:950px){.library{display:block}aside{margin-bottom:12px}aside button,aside h3{display:inline;width:auto}}
@media print{.library{display:block}.off{display:table-row}aside,.button-row,:deep(button),:global(body:has(.library) nav),:global(body:has(.library) aside){display:none!important}.report,:deep(.table-scroll){overflow:visible;max-height:none}td,th{font-size:9px;min-width:0;padding:3px;white-space:normal}}
</style>
