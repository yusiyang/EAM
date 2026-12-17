<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { api, download, errorText, user } from '../api'
import { label, time, text, typeLabels } from '../ui'
const props=defineProps<{ messages:boolean }>()
interface Entry { id:string; category:string; at:string; action:string; target:string; urgent:boolean; unread:boolean; ip:string; page:string; details?:{before?:unknown;after?:unknown}; before?:unknown; after?:unknown }
const channels:Record<string,string>={APPROVAL:'审批',RISK:'风险',ASSET:'资产变更',BASELINE:'基线更新',OVERDUE:'整改逾期',MEETING:'评审会议',REPORT:'报表生成',SYSTEM:'系统通知'}
const actions:Record<string,string>={DRAFT_CREATED:'创建草稿',DRAFT_EDITED:'编辑草稿',CHANGE_SUBMITTED:'提交审批',CHANGE_APPROVE:'审批通过',CHANGE_RETURN:'审批退回',REPORT_EXPORTED:'下载报表',PREFERENCE_SAVED:'保存偏好',BASELINE_PUBLISHED:'发布基线',IMPORT_SUBMITTED:'导入送审',ER_IMPORT_SUBMITTED:'ER 导入送审',LOGIN:'登录'}
const categories=props.messages?channels:{...typeLabels,DRAFT:'草稿',BASELINE:'基线',REPORT:'报表',WORKSPACE:'个人空间',risks:'风险',remediations:'整改',projects:'项目',ER_IMPORT:'ER 导入',IMPORT_BATCH:'批量导入'}
const rows=ref<Entry[]>([]), selected=ref<string[]>([]), current=ref<Entry>(), muted=ref<string[]>([])
const category=ref(''),keyword=ref(''),start=ref(''),end=ref(''),read=ref(''),failure=ref(''),info=ref(''),meeting=ref(''),when=ref('')
const page=ref(1),busy=ref(false),exporting=ref(false),ready=ref(false)
const path=props.messages?'/workbench/messages':'/workbench/history'
const types=(row:Entry)=>categories[row.category]||label(row.category)
const title=(row:Entry)=>props.messages?row.action:actions[row.action]||row.action
const details=(row:Entry)=>[row.before??row.details?.before,row.after??row.details?.after,row.details]
let ticket=0
function query() {
  const q=new URLSearchParams({ category:category.value,keyword:Object.keys(actions).find(key=>!props.messages&&actions[key]===keyword.value)||keyword.value })
  if(start.value) q.set('start',new Date(start.value+'T00:00:00').toISOString())
  if(end.value){const d=new Date(end.value+'T00:00:00');d.setDate(d.getDate()+1);q.set('end',d.toISOString())}
  if(read.value) q.set('unread',read.value)
  return path+'?'+q
}
let applied=query()
async function load(p=1) {
  const turn=++ticket
  busy.value=true; failure.value=''; selected.value=[]
  if(p===1) applied=query()
  try { const data=await api<Entry[]>(`${applied}&offset=${(p-1)*50}`); if(turn===ticket){rows.value=data;page.value=p} }
  catch(e){if(turn===ticket) failure.value=errorText(e)} finally {if(turn===ticket) busy.value=false}
}
async function save(path:string,body:unknown,message:string,method='POST') {
  failure.value='';info.value=''
  try {await api('/workbench/'+path,{method,body}); info.value=message; window.dispatchEvent(new Event('inbox-change'));return true}
  catch(e){failure.value=errorText(e);return false}
}
async function mark(ids:string[]) {if(await save('messages/read',ids,'已标为已读')) await load(page.value)}
async function send(){if(await save('meetings',{title:meeting.value,at:new Date(when.value).toISOString()},'已发送给本机构评审人')) {meeting.value='';when.value='';await load()}}
async function exportAll(){
  const snapshot=new URL(query(),location.origin)
  const now=new Date().toISOString()
  if((snapshot.searchParams.get('end')||now)>=now)snapshot.searchParams.set('end',now)
  const url=snapshot.pathname+snapshot.search, lines:string[]=[]
  const add=(values:unknown[])=>lines.push(values.map(v=>'"'+String(v??'').replace(/^[\s]*[=+@-]/,"'$&").replaceAll('"','""')+'"').join(','))
  add(props.messages?['时间','分类','消息','状态','关联页面']:['时间','类型','行为','对象','终端 IP','来源','修改前','修改后','详情'])
  exporting.value=true
  try {
    for(let offset=0;;offset+=500){
      const items=await api<Entry[]>(url+'&limit=500&offset='+offset)
      items.forEach(r=>add([r.at,types(r),title(r),...(props.messages?[r.unread?'未读':'已读',r.target]:[r.target,r.ip,r.page,...details(r).map(text)])]))
      if(items.length<500)break
    }
    download(new Blob(['\uFEFF',lines.join('\r\n')],{type:'text/csv;charset=utf-8'}),props.messages?'消息历史.csv':'个人足迹.csv')
  }catch(e){failure.value=errorText(e)}finally{exporting.value=false}
}
function refresh(){if(props.messages) void load(page.value)}
onMounted(async()=>{
  void load()
  if(props.messages){
    window.addEventListener('inbox-change',refresh)
    try{const settings=await api<{muted?:string[]}>('/workbench/preferences/messages');muted.value=settings.muted??[];ready.value=true}catch(e){failure.value=errorText(e)}
  }
})
onUnmounted(()=>window.removeEventListener('inbox-change',refresh))
</script>
<template>
<section class="panel ledger">
  <details v-if="messages"><summary>推送设置与评审会议</summary>
    <p>勾选要关闭弹窗的类别，消息仍会归档。</p>
    <div class="controls"><label v-for="(name,id) in channels" :key="id"><input type="checkbox" v-model="muted" :value="id">{{ name }}</label><button :disabled="!ready" @click="save('preferences/messages',{muted},'设置已保存','PUT')">保存推送设置</button></div>
    <form class="controls" v-if="['ADMIN','REVIEWER'].includes(user?.role||'')" @submit.prevent="send"><input v-model="meeting" maxlength="160" required placeholder="评审主题及地点"><input type="datetime-local" required v-model="when" aria-label="会议时间"><button>通知本机构评审人</button></form>
  </details>
  <form class="controls" @submit.prevent="load()">
    <input type="date" v-model="start" :max="end" aria-label="开始日期"> 至 <input type="date" v-model="end" :min="start" aria-label="结束日期">
    <select v-model="category" aria-label="类别"><option value="">全部类型</option><option v-for="(name,id) in categories" :key="id" :value="id">{{ name }}</option></select>
    <select v-if="messages" aria-label="阅读状态" v-model="read"><option value="">全部状态</option><option value="true">未读</option><option value="false">已读</option></select>
    <input v-model="keyword" :placeholder="messages?'消息内容':'操作行为'" :list="messages?undefined:'actions'"><datalist id="actions"><option v-for="op in actions" :key="op">{{ op }}</option></datalist>
    <button class="primary" :disabled="busy">查询</button><button type="button" :disabled="exporting" @click="exportAll">导出全部匹配记录</button>
    <button type="button" v-if="messages" :disabled="!selected.length" @click="mark(selected)">批量已读（{{ selected.length }}）</button>
  </form>
  <p v-if="failure" role="alert">{{ failure }}</p><p v-else role="status">{{ busy?'正在查询…':info }}</p>
  <div class="scroll"><table><thead><tr><th v-if="messages"><input type="checkbox" aria-label="选择本页" :checked="!!selected.length&&selected.length===Math.min(rows.length,50)" @change="selected=($event.target as HTMLInputElement).checked?rows.slice(0,50).map(r=>r.id):[]"></th><th>时间</th><th>类型</th><th>{{ messages?'消息':'操作行为' }}</th><th>{{ messages?'状态':'终端 IP' }}</th><th>操作</th></tr></thead>
  <tbody><tr v-for="row in rows.slice(0,50)" :key="row.id" :class="{urgent:row.urgent}"><td v-if="messages"><input type="checkbox" :aria-label="row.action" v-model="selected" :value="row.id"></td><td>{{ time(row.at) }}</td><td>{{ types(row) }}</td><td>{{ title(row) }}</td><td>{{ messages?(row.unread?'未读':'已读'):row.ip||'未记录' }}</td><td><RouterLink v-if="messages" :to="row.target" @click="mark([row.id])">查看</RouterLink><button v-else @click="current=row">详情</button></td></tr></tbody></table></div>
  <p v-if="!busy&&!failure&&!rows.length">暂无匹配记录</p>
  <div class="controls"><button :disabled="busy||page===1" @click="load(page-1)">上一页</button><span aria-live="polite">第 {{ page }} 页</span><button :disabled="busy||rows.length<=50" @click="load(page+1)">下一页</button></div>
  <el-dialog :model-value="!!current" title="操作详情" width="min(680px,94vw)" @close="current=undefined"><template v-if="current"><p>{{ title(current) }} · {{ time(current.at) }} · {{ current.ip||'未记录 IP' }}</p><p>{{ current.target }} · {{ current.page }}</p><template v-for="(value,i) in details(current)" :key="i"><template v-if="value"><strong>{{ ['修改前','修改后','操作摘要'][i] }}</strong><pre>{{ text(value) }}</pre></template></template></template></el-dialog>
</section>
</template>
<style scoped>
.ledger{padding:16px;min-width:0}.controls{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin:12px 0}.controls input:not([type=checkbox]),select{width:auto;max-width:100%}.scroll{overflow:auto}table{min-width:680px;width:100%}.urgent td,[role=alert]{color:var(--action)}pre{white-space:pre-wrap;overflow-wrap:anywhere}summary{cursor:pointer;font-weight:600}td{overflow-wrap:anywhere;max-width:380px}
</style>
