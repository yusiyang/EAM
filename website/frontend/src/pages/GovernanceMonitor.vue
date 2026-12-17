<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { api, download, errorText, sameId, segment, user } from '../api'
import { label, matches, time, useResource } from '../ui'
import ResourceState from '../ResourceState.vue'

interface Run { id:string; baseline:string; actor?:string; started:string; finished?:string; state:string; total:number; processed:number; failed:number }
interface Finding { assetId:string; name:string; code:string; kind:string; version:number; issue:string; owner:string; domain:string; type:string }
interface Task extends Finding { id:string; assignee?:string; assignedName?:string; created:string; due:string; reminded?:string; state:string; note?:string }
const props=defineProps<{ tasks:boolean }>()
const root='/governance/monitor'
const runs=useResource<Run[]>([]), findings=useResource<Finding[]>([])
const inbox=useResource<{tasks:Task[];people:{id:string;name:string}[];days:number}>({tasks:[],people:[],days:0})
const active=ref(''), busy=ref(false), error=ref(''), search=ref(''), filter=ref(''), note=ref(''), assignee=ref(''), selected=ref<Task>(), action=ref('')
const states:Record<string,string>={RUNNING:'巡检中',DONE:props.tasks?'已完成':'已完成巡检',FAILED:'巡检失败',SUPERSEDED:'基线已更新，未派单',OPEN:'待整改',WORKING:'整改中',VERIFY:'待复核'}
const actions:Record<string,string>={ASSIGN:'分派',START:'开始整改',SUBMIT:'提交复核',RETURN:'退回',CLOSE:'复检并完成'}
const manager=computed(()=>['ADMIN','REVIEWER'].includes(user.value?.role||''))
const current=computed(()=>runs.data.value.find(r=>r.id===active.value))
const rows=computed(()=>inbox.data.value.tasks.filter(t=>(!filter.value || filter.value===t.state) && matches([t.name,t.code,t.owner,t.assignedName,t.issue],search.value)))
const rate=(r:Run)=>r.finished && r.state!=='FAILED' && r.total?((r.total-r.failed)*100/r.total).toFixed(1)+'%':'—'
async function show(id:string) {
  active.value=id; findings.clear()
  if (current.value?.finished && current.value.state!=='FAILED') await findings.load(()=>api(root+'/runs/'+segment(id)))
}
async function load(latest=false) {
  if (props.tasks) return inbox.load(()=>api(root+'/tasks'))
  await runs.load(()=>api(root+'/runs'))
  if (runs.data.value.length) await show((!latest && current.value?.id) || runs.data.value[0]!.id)
}
let timer:number|undefined
onMounted(()=>load())
onUnmounted(()=>window.clearInterval(timer))
async function scan() {
  busy.value=true;error.value=''
  timer=window.setInterval(()=>{ if (!runs.busy.value) void load(true) },3000)
  try { await api(root+'/runs',{method:'POST',timeout:300000}) }
  catch(e){error.value=errorText(e)}
  finally {window.clearInterval(timer); busy.value=false;await load(true)}
}
function edit(t:Task,key:string) { selected.value=t; action.value=key; note.value=''; assignee.value=t.assignee||'';error.value='' }
async function submit() {
  if (!selected.value) return
  busy.value=true;error.value=''
  try {
    await api(root+'/tasks/'+segment(selected.value.id),{method:'POST',body:{action:action.value,note:note.value.trim(),assignee:assignee.value}})
    selected.value=undefined;await load()
  } catch(e){error.value=errorText(e)} finally {busy.value=false}
}
function report() {
  download(new Blob([JSON.stringify({run:current.value,passRate:current.value && rate(current.value),findings:findings.data.value},null,2)],{type:'application/json'}),'巡检-'+active.value+'.json')
}
</script>
<template>
  <section class="panel">
    <div class="panel-heading">
      <div><h2>{{ tasks?'巡检整改与督办':'正式基线巡检' }}</h2><p>{{ tasks?'完成前由其他评审人或管理员复核当前基线。':'检查必填字段、层级、关系目标、业务分类、流程及 ER 结构。保鲜预警单列，不计入规则失败数。' }}</p></div>
      <div class="button-row"><button class="button" :disabled="busy" @click="load(true)">刷新</button><button v-if="!tasks && user?.role!=='VIEWER'" class="button primary" :disabled="busy" @click="scan">{{ busy?'巡检中…':'立即巡检' }}</button></div>
    </div>
    <p v-if="error && !selected" class="feedback danger" role="alert">{{ error }}</p>
    <template v-if="!tasks">
      <ResourceState :error="runs.error.value" :busy="runs.busy.value && !runs.data.value.length" :empty="!runs.data.value.length" message="尚无巡检记录" @retry="load()">
        <div class="table-scroll"><table><thead><tr><th>任务时间 / 发起人</th><th>状态</th><th>进度</th><th>不合规资产</th><th>通过率</th><th>详情</th></tr></thead><tbody>
          <tr v-for="r in runs.data.value" :key="r.id"><td>{{ time(r.started) }}<small>{{ r.actor || '自动巡检' }}</small></td><td>{{ states[r.state] }}</td><td>{{ r.processed }} / {{ r.total }}</td><td>{{ r.state==='DONE'||r.state==='SUPERSEDED'?r.failed:'—' }}</td><td>{{ rate(r) }}</td><td><button class="link" @click="show(r.id)">{{ r.id===active?'当前任务':'查看' }}</button></td></tr>
        </tbody></table></div>
        <div v-if="current" class="panel-heading"><div><h3>{{ time(current.started) }} · 问题清单</h3><RouterLink class="link" :to="{query:{tab:'baselines',baseline:current.baseline}}">查看巡检基线</RouterLink></div><button v-if="current.finished && current.state!=='FAILED'" class="button" :disabled="findings.busy.value || !!findings.error.value" @click="report">导出巡检报告</button></div>
        <ResourceState v-if="current?.finished && current.state!=='FAILED'" :busy="findings.busy.value" :error="findings.error.value" :empty="!findings.data.value.length" message="本次巡检没有发现问题" @retry="show(active)">
          <div class="table-scroll"><table><thead><tr><th>资产</th><th>架构域</th><th>问题</th><th>责任人</th></tr></thead><tbody><tr v-for="f in findings.data.value" :key="f.assetId+f.kind"><td>{{ f.name }} · v{{ f.version }}<small>{{ f.code }}</small></td><td>{{ label(f.domain) }}</td><td>{{ f.kind==='STALE'?'保鲜':'规范' }} · {{ f.issue }}</td><td>{{ f.owner || '未指定' }}</td></tr></tbody></table></div>
        </ResourceState>
      </ResourceState>
    </template>
    <template v-else>
      <div class="filter"><input v-model="search" placeholder="资产、问题或责任人" aria-label="搜索任务"><select v-model="filter" aria-label="任务状态"><option value="">全部状态</option><option v-for="s in ['OPEN','WORKING','VERIFY','DONE']" :key="s" :value="s">{{ states[s] }}</option></select></div>
      <ResourceState :busy="inbox.busy.value" :error="inbox.error.value" :empty="!rows.length" message="暂无符合条件的巡检任务" @retry="load()">
        <div class="table-scroll"><table><thead><tr><th>资产 / 问题</th><th>责任人</th><th>状态 / 说明</th><th>派发与截止时间</th><th>操作</th></tr></thead><tbody>
          <tr v-for="t in rows" :key="t.id"><td>{{ t.name }} · v{{ t.version }}<small>{{ t.code }} · {{ t.issue }}</small></td><td>{{ t.assignedName || '待分派' }}<small>{{ t.owner }}</small></td><td>{{ states[t.state] }}<small>{{ t.note }}</small></td><td>{{ time(t.created) }}<small>截止 {{ time(t.due) }}</small><strong v-if="t.state!=='DONE' && Date.parse(t.due)<Date.now()" class="feedback danger">已超时 {{ t.reminded?' · 督办于 '+time(t.reminded):'' }}</strong></td><td><div class="button-row">
            <button v-if="manager && t.state==='OPEN'" class="link" @click="edit(t,'ASSIGN')">分派</button>
            <template v-if="sameId(t.assignee,user?.id) && ['OPEN','WORKING'].includes(t.state)"><RouterLink class="link" :to="{path:'/modeling',query:{new:'1',asset:t.assetId}}">维护资产</RouterLink><button class="link" @click="edit(t,t.state==='OPEN'?'START':'SUBMIT')">{{ t.state==='OPEN'?'开始整改':'提交复核' }}</button></template>
            <template v-if="manager && t.state==='VERIFY' && !sameId(t.assignee,user?.id)"><button class="link" @click="edit(t,'RETURN')">退回</button><button class="link" @click="edit(t,'CLOSE')">复检</button></template>
          </div></td></tr>
        </tbody></table></div>
      </ResourceState>
    </template>
  </section>
  <el-dialog :model-value="!!selected" :title="actions[action]" class="workspace-dialog" @update:model-value="!$event && (selected=undefined)">
    <form @submit.prevent="submit"><p>{{ selected?.name }} · {{ selected?.issue }}</p>
      <label v-if="action==='ASSIGN'" class="field">责任人<select v-model="assignee" required><option value="">请选择</option><option v-for="p in inbox.data.value.people" :key="p.id" :value="p.id">{{ p.name }} · {{ p.id.slice(-6) }}</option></select></label>
      <label v-else class="field">处理说明<textarea v-model="note" rows="4" required maxlength="2000"/></label>
      <p v-if="error" role="alert" class="feedback danger">{{ error }}</p><div class="dialog-actions"><button class="button primary" :disabled="busy">确认{{ actions[action] }}</button></div>
    </form>
  </el-dialog>
</template>
