<script lang="ts">
export interface Person {id:string;name:string;role:string;department:string;email:boolean}
export interface Design<T>{id?:string;revision:number;spec:T;nextAt?:string}
export interface Tile {type:string;metric:string;title:string;business:string;severity:string;color:string;legend:boolean;size:number;group:string}
export interface Board {name:string;tiles:Tile[];roles:string[];departments:string[]}
export interface Plan {name:string;kind:string;board:string;format:string;frequency:string;period:string;time:string;quietStart:string|null;quietEnd:string|null;recipients:string[];whitelist:string[];channels:string[];enabled:boolean}
export interface Log {id:string;name:string;channel:string;recipient:string;requested:string;generated:string;opened:string;state:string;attempts:number;fault:string;format:string}
export interface Settings {departments:Record<string,string>;boards:Design<Board>[];plans:Design<Plan>[];people:Person[];logs:Log[]}
</script>
<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import {api,user,download,errorText} from '../api'
import {studio,reports,severity} from './ReportLibrary.vue'
import ReportSchedule from './ReportSchedule.vue'
import ReportTile from './ReportTile.vue'
const props=defineProps<{schedule:boolean}>()
const settings=ref<Settings>({departments:{},boards:[],plans:[],people:[],logs:[]}), error=ref(''),note=ref(''),busy=ref(false)
const editor=computed(()=>['ADMIN','DESIGNER'].includes(user.value?.role||''))
const types:Record<string,string>={bar:'柱状图',line:'折线图',pie:'饼图',ring:'环形图',heat:'热力图',graph:'拓扑分布图',kpi:'数字指标卡',table:'明细表格'}
const metrics:Record<string,string>={...reports,assets:'资产总量',risks:'风险占比',compliance:'合规风险闭环率',legacy:'老旧冗余闭环率',monthly:'变更数量',local:'信创适配率',costs:'资源成本（分币种）',health:'平均健康分',performance:'部门业务域组合数'}
function tile(type:string,metric='assets'):Tile{return {type,metric,title:metrics[metric],business:'',severity:'',color:'#c00000',legend:true,size:24,group:metric==='monthly'?'month':'category'}}
function fresh():Design<Board>{return {revision:0,spec:{name:'架构治理看板',tiles:[tile('bar'),tile('ring','risks'),tile('line','monthly'),tile('kpi','health')],roles:[],departments:[]}}}
const design=ref(fresh()),chosen=ref(0),screen=ref<HTMLElement>(),domains=ref<string[]>([])
const board=computed(()=>design.value.spec),selected=computed(()=>board.value.tiles[chosen.value])
const departments=computed(()=>Object.keys(settings.value.departments))
let drag:string|number|undefined
function drop(i:number,source=drag){
  drag=undefined
  if(!editor.value||source===undefined)return
  const list=board.value.tiles
  if(typeof source==='string' && list.length>=20){error.value='每套看板最多 20 个组件';return}
  const item=typeof source==='string'?tile(source):list.splice(source,1)[0]
  const at=Math.min(i,list.length);list.splice(at,0,item);chosen.value=at
}
function choose(id?:string){const found=settings.value.boards.find(b=>b.id===id);design.value=found?JSON.parse(JSON.stringify(found)):fresh();chosen.value=0}
async function refresh(){settings.value=await api<Settings>(studio+'/settings')}
onMounted(async()=>{
  try{await refresh();if(!props.schedule){choose(settings.value.boards[0]?.id);domains.value=(await api<{domains:string[]}>(studio+'/preview',{method:'POST',body:{kind:'assets'}})).domains}}
  catch(e){error.value=errorText(e)}
})
async function save(copy=false){
  busy.value=true;note.value='';error.value=''
  try{
    const result=await api<{id:string}>(studio+'/board',{method:'POST',body:copy?{revision:0,spec:board.value}:design.value})
    await refresh();choose(result.id);note.value='看板已保存'
  }catch(e){error.value=errorText(e)}finally{busy.value=false}
}
async function image(){try{const {blob}=await api<{blob:Blob}>(studio+'/image',{method:'POST',body:board.value,file:true,timeout:90000});download(blob,board.value.name+'.png')}catch(e){error.value=errorText(e)}}
async function fullscreen(){try{await screen.value?.requestFullscreen()}catch(e){error.value=errorText(e)}}
</script>
<template>
  <p v-if="error" role="alert" class="inline-error">{{error}}</p><p v-if="note" role="status">{{note}}</p>
  <ReportSchedule v-if="schedule" :settings="settings" :editor="editor" :refresh="refresh" />
  <template v-else>
    <section class="panel padded button-row">
      <select :value="design.id||''" aria-label="已保存看板" @change="choose(($event.target as HTMLSelectElement).value)"><option value="">新建看板</option><option v-for="b in settings.boards" :key="b.id" :value="b.id">{{b.spec.name}}</option></select>
      <input v-model.trim="board.name" :disabled="!editor" maxlength="60" aria-label="看板名称">
      <button class="button" :disabled="!board.tiles.length" @click="fullscreen">全屏预览</button><button class="button" :disabled="!board.tiles.length" @click="image">导出截图 PNG</button>
      <template v-if="editor"><button v-if="design.id" class="button" :disabled="busy" @click="save(true)">另存为</button><button class="button primary" :disabled="busy||!board.name||!board.tiles.length" @click="save()">保存看板</button></template>
    </section>
    <div class="layout" :class="{readonly:!editor}">
      <aside v-if="editor" class="panel padded"><h2>图表素材</h2><p class="muted">拖入画布或点击添加</p><button v-for="(name,k) in types" :key="k" draggable="true" class="button" @dragstart="drag=String(k)" @dragend="drag=undefined" @click="drop(board.tiles.length,String(k))">+ {{name}}</button></aside>
      <section ref="screen" class="canvas" @dragover.prevent @drop.prevent="drop(board.tiles.length)">
        <h2>{{board.name}}</h2>
        <article v-for="(item,i) in board.tiles" :key="i" :draggable="editor" tabindex="0" :class="{selected:editor&&i===chosen}" @dragstart="drag=i" @dragend="drag=undefined" @dragover.prevent @drop.stop.prevent="drop(i)" @click="chosen=i" @focus="chosen=i">
          <ReportTile :tile="item" />
          <div v-if="editor" class="button-row"><button :disabled="!i" class="button" @click.stop="drop(i-1,i)">前移</button><button class="button" :disabled="i===board.tiles.length-1" @click.stop="drop(i+1,i)">后移</button><button class="button" @click.stop="board.tiles.splice(i,1);chosen=0">移除</button></div>
        </article>
        <p v-if="!board.tiles.length" class="empty-mini">选择左侧图表开始设计</p>
      </section>
      <aside v-if="editor" class="panel padded">
        <template v-if="selected"><h2>组件设置</h2>
          <p v-if="selected.type==='graph'" class="muted">按当前基线真实关系展示最多 10 个关联资产。</p>
          <label v-else>指标<select v-model="selected.metric" @change="selected.title=metrics[selected.metric];selected.group=selected.metric==='monthly'?'month':'category'"><option v-for="(name,k) in metrics" :key="k" :value="k">{{name}}</option></select></label>
          <label v-if="!['graph','table','kpi'].includes(selected.type)">分组<select v-model="selected.group"><option value="category">默认分类</option><option value="business">业务域</option><option v-if="['monthly','changes','assets','risks','compliance','legacy','costs','projects','baselines','documents'].includes(selected.metric)" value="month">月份</option></select></label>
          <label>业务域<select v-model="selected.business"><option value="">全部可见</option><option v-for="d in domains" :key="d">{{d}}</option></select></label>
          <label>风险等级<select v-model="selected.severity"><option value="">全部</option><option v-for="(v,k) in severity" :key="k" :value="k">{{v}}</option></select></label>
          <label>标题<input v-model="selected.title" maxlength="50"></label><label>字号 {{selected.size}}<input v-model.number="selected.size" type="range" min="14" max="32"></label>
          <label>配色 <input v-model="selected.color" type="color"></label><label><input v-model="selected.legend" type="checkbox"> 显示图例</label>
        </template>
        <h2>共享范围</h2><p class="muted">未选角色时仅本人可见。部门为空时覆盖本机构已选角色。</p>
        <label v-for="(name,k) in {ADMIN:'管理员',DESIGNER:'设计人员',REVIEWER:'评审人员',VIEWER:'查看人员'}" :key="k"><input v-model="board.roles" type="checkbox" :value="k"> {{name}}</label>
        <p v-if="!departments.length" class="muted">尚未配置部门映射</p><label v-for="d in departments" :key="d"><input v-model="board.departments" type="checkbox" :value="d"> {{settings.departments[d]}}</label>
      </aside>
    </div>
  </template>
</template>
<style scoped>
.layout{display:grid;grid-template-columns:156px minmax(0,1fr) 215px;align-items:start;gap:12px;margin:14px 0}.readonly{display:block}.canvas{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(330px,100%),1fr));gap:12px;align-content:start}.canvas h2{grid-column:1/-1;color:var(--action);margin:12px 0}.canvas:fullscreen{overflow:auto;background:#f4f5f8;padding:22px;grid-template-columns:repeat(2,minmax(0,1fr))}.canvas:fullscreen .button-row{display:none}article{border:1px solid var(--line);background:white;border-radius:10px;overflow:hidden;min-width:0}article[draggable=true]{cursor:grab}article.selected{border-color:var(--action)}.canvas:fullscreen article{border:none}aside button,aside label{display:block;margin:9px 0}aside button,aside select,aside input:not([type=checkbox]){width:100%}aside select,aside input{margin-top:4px}.button-row{flex-wrap:wrap;gap:6px}article .button-row{padding:7px}aside h2{margin:12px 0;font-size:16px}
@media(max-width:980px){.layout{grid-template-columns:minmax(0,1fr)}aside button{display:inline-block;width:auto;margin:4px}}
</style>
