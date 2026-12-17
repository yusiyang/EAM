<script setup lang="ts">
import {computed,ref} from 'vue'
import {api,download,errorText,user} from '../api'
import {time} from '../ui'
import {reports,studio} from './ReportLibrary.vue'
import type {Design,Plan,Settings,Log} from './ReportStudio.vue'
const props=defineProps<{settings:Settings;editor:boolean;refresh:()=>Promise<void>}>()
const periods:Record<string,string>={DAY:'日',WEEK:'周一',MONTH:'月初',QUARTER:'季度初',YEAR:'年初'}
const states:Record<string,string>={WAITING:'待执行',RUNNING:'生成投递中',SENT:'已投递',FAILED:'失败',RETRY:'等待重试'}
const channels:Record<string,string>={IN_APP:'站内消息',EMAIL:'邮件'}
const faults:Record<string,string>={ACCESS_FAILED:'权限或配置已变更',EMAIL_FAILED:'邮件网关失败',IN_APP_FAILED:'站内消息写入失败',GENERATION_FAILED:'文件生成或归档失败'}
function fresh():Design<Plan>{return {revision:0,spec:{name:'',kind:'assets',board:'',format:'csv',frequency:'MONTH',period:'ALL',time:'09:00',quietStart:null,quietEnd:null,recipients:[],whitelist:[],channels:['IN_APP'],enabled:false}}}
const draft=ref(fresh()),form=computed(()=>draft.value.spec),editing=ref(false),busy=ref(false),error=ref(''),note=ref('')
const person=(id:string)=>props.settings.people.find(p=>p.id===id)?.name||(id===String(user.value?.id)?'本人':'已停用')
const ready=computed(()=>!!form.value.name&&!!form.value.time&&form.value.channels.length&&form.value.recipients.length&&form.value.recipients.every(id=>form.value.whitelist.includes(id))&&(form.value.kind!=='board'||form.value.board)&&Boolean(form.value.quietStart)===Boolean(form.value.quietEnd)&&(!form.value.quietStart||form.value.quietStart!==form.value.quietEnd))
function edit(item=fresh(),copy=false){draft.value=JSON.parse(JSON.stringify(item));if(copy){draft.value.id=undefined;draft.value.revision=0;form.value.name+=' 副本';form.value.enabled=false}editing.value=true;error.value='';note.value=''}
async function run(fn:()=>Promise<void>,message=''){
  busy.value=true;error.value='';note.value=''
  try{await fn();await props.refresh();note.value=message}catch(e){error.value=errorText(e)}finally{busy.value=false}
}
function authorize(p:Plan){
  if(p.channels.includes('EMAIL')){
    if(p.recipients.some(id=>!props.settings.people.find(x=>x.id===id)?.email)){error.value='邮件网关或收件人地址尚未配置，无法启用邮件投递。';return false}
    return window.confirm(`确认授权通过邮件向 ${p.recipients.map(person).join('、')} 投递「${p.name}」附件？`)
  }
  return true
}
function save(item:Design<Plan>,toggle=false){
  const p={...item.spec,quietStart:item.spec.quietStart||null,quietEnd:item.spec.quietEnd||null,enabled:toggle?!item.spec.enabled:item.spec.enabled}
  if(p.enabled&&!authorize(p))return
  void run(async()=>{await api(studio+'/plan',{method:'POST',body:{...item,spec:p}});editing.value=false},'计划已保存')
}
function dispatch(item:Design<Plan>){if(authorize(item.spec))void run(async()=>{await api(studio+'/dispatch/'+item.id,{method:'POST'})},'已提交补发，免推送时段内将顺延。')}
function open(log:Log){void run(async()=>{const {blob}=await api<{blob:Blob}>(studio+'/open/'+log.id,{method:'POST',file:true});download(blob,log.name+'.'+log.format)})}
</script>
<template>
  <section class="panel">
    <div class="panel-heading"><h2>定时推送 · {{settings.plans.length}}</h2><div class="button-row"><button class="button" :disabled="busy" @click="run(async()=>{})">更新状态</button><button v-if="editor" class="button primary" @click="edit()">新建任务</button></div></div>
    <p v-if="error" role="alert" class="inline-error padded">{{error}}</p><p v-if="note" role="status" class="padded">{{note}}</p>
    <form v-if="editor&&editing" class="padded" @submit.prevent="save(draft)">
      <div class="fields">
        <label>任务名称<input v-model.trim="form.name" required maxlength="60"></label>
        <label>报表类型<select v-model="form.kind" @change="form.format=form.kind==='board'?'png':'csv';form.board='' "><option v-for="(name,k) in reports" :key="k" :value="k">{{name}}</option><option value="board">看板截图</option></select></label>
        <label v-if="form.kind==='board'">已保存看板<select v-model="form.board" required><option value="">请选择</option><option v-for="b in settings.boards" :key="b.id" :value="b.id">{{b.spec.name}}</option></select></label>
        <label>附件格式<select v-model="form.format"><option v-if="form.kind==='board'" value="png">PNG</option><template v-else><option value="csv">CSV</option><option value="xlsx">XLSX</option></template></select></label>
        <label>执行周期<select v-model="form.frequency"><option v-for="(name,k) in periods" :key="k" :value="k">每{{name}}</option></select></label>
        <label>北京时间<input v-model="form.time" type="time" required></label>
        <label>统计区间<select v-model="form.period"><option value="ALL">全部</option><option v-for="(v,k) in {DAY:'当日',WEEK:'本周',MONTH:'本月',QUARTER:'本季度',YEAR:'本年'}" :key="k" :value="k">{{v}}至执行日</option></select></label>
        <label>免推送开始<input v-model="form.quietStart" type="time"></label><label>免推送结束<input v-model="form.quietEnd" type="time"></label>
      </div>
      <div class="button-row"><label v-for="(name,k) in channels" :key="k"><input v-model="form.channels" type="checkbox" :value="k"> {{name}}</label><label><input v-model="form.enabled" type="checkbox"> 启用任务</label></div>
      <p class="muted">按收件人当前权限生成附件。请先勾选白名单，再选择收件人。看板需向对应角色和部门共享。免推送时间可跨午夜。</p>
      <div class="table-scroll people"><table><thead><tr><th>白名单</th><th>收件人</th><th>姓名</th><th>角色</th><th>部门</th><th>邮件通道</th></tr></thead><tbody>
        <tr v-for="u in settings.people" :key="u.id"><td><input v-model="form.whitelist" type="checkbox" :value="u.id" :aria-label="u.name+'白名单'" @change="form.recipients=form.recipients.filter(id=>form.whitelist.includes(id))"></td><td><input v-model="form.recipients" type="checkbox" :aria-label="u.name+'收件人'" :value="u.id" :disabled="!form.whitelist.includes(u.id)"></td><td>{{u.name}}</td><td>{{u.role}}</td><td>{{settings.departments[u.department]||'—'}}</td><td>{{u.email?'已配置':'未配置'}}</td></tr>
      </tbody></table></div>
      <div class="button-row"><button class="button primary" :disabled="busy||!ready">保存任务</button><button class="button" type="button" @click="editing=false">取消</button></div>
    </form>
    <div v-if="editor" class="table-scroll"><table><thead><tr><th>任务</th><th>类型</th><th>周期</th><th>推送对象</th><th>渠道</th><th>运行状态</th><th>下次执行</th><th>操作</th></tr></thead><tbody>
      <tr v-for="p in settings.plans" :key="p.id"><td>{{p.spec.name}}</td><td>{{reports[p.spec.kind]||'看板截图'}}</td><td>每{{periods[p.spec.frequency]}} {{p.spec.time}}</td><td>{{p.spec.recipients.map(person).join('、')}}</td><td>{{p.spec.channels.map(c=>channels[c]).join('、')}}</td><td>{{p.spec.enabled?'已启用':'停用'}}</td><td>{{p.nextAt?time(p.nextAt):'—'}}</td><td><div class="button-row"><button class="button" @click="edit(p)">编辑</button><button class="button" @click="edit(p,true)">复制</button><button class="button" :disabled="busy" @click="save(p,true)">{{p.spec.enabled?'停用':'启用'}}</button><button class="button" :disabled="busy||!p.spec.enabled" @click="dispatch(p)">补发</button></div></td></tr>
    </tbody></table></div>
    <p v-if="editor&&!settings.plans.length" class="empty-mini">暂无定时推送计划</p>
  </section>
  <section class="panel"><div class="panel-heading"><h2>投递与查阅记录</h2></div><p class="padded muted">投递失败后间隔 1、2 分钟重试。邮件状态记录网关受理结果，查阅时间取收件人首次在平台下载归档的时间。</p>
    <div class="table-scroll"><table><thead><tr><th>任务</th><th>接收人</th><th>渠道</th><th>提交</th><th>生成</th><th>状态</th><th>次数</th><th>最近异常</th><th>首次查阅</th><th>附件</th></tr></thead><tbody>
      <tr v-for="log in settings.logs" :key="log.id"><td>{{log.name}}</td><td>{{person(log.recipient)}}</td><td>{{channels[log.channel]}}</td><td>{{time(log.requested)}}</td><td>{{log.generated?time(log.generated):'—'}}</td><td>{{states[log.state]}}</td><td>{{log.attempts}}</td><td>{{faults[log.fault]||'—'}}</td><td>{{log.opened?time(log.opened):'—'}}</td><td><button v-if="log.state==='SENT'&&log.recipient===String(user?.id)" class="button" :disabled="busy" @click="open(log)">查阅 {{log.format}}</button></td></tr>
    </tbody></table></div><p v-if="!settings.logs.length" class="empty-mini">暂无推送记录</p>
  </section>
</template>
<style scoped>.fields{display:grid;grid-template-columns:repeat(auto-fit,minmax(182px,1fr));gap:14px}.fields select,.fields input{display:block;margin-top:5px;width:100%}.button-row{gap:8px;flex-wrap:wrap;margin:10px 0}.people{max-height:270px}section{margin-bottom:16px}form{border-bottom:1px solid var(--line)}td{white-space:normal;min-width:80px}</style>
