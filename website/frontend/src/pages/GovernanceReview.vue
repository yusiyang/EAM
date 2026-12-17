<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api, download, errorText, getList, sameId, segment, user, type Draft, type RecordRow, type Data } from '../api'
import { time, useResource } from '../ui'
import ResourceState from '../ResourceState.vue'
import RecordData from '../RecordData.vue'

interface Person { id: string; name: string }
interface Step { position: number; reviewerId: string; name: string; opinion?: string; decidedAt?: string }
interface Route { steps: Step[]; files: (Person & {author:string})[] }
const props = defineProps<{ retirement?: boolean; change?: RecordRow; round?: Data; create?: boolean; exclude?: string[] }>()
const emit = defineEmits<{ eligible: [allowed:boolean] }>()
const router = useRouter()
const root='/governance/desk'
const draftId=ref(''), reason=ref(''), reviewers=ref<string[]>(['']), busy=ref(false), error=ref('')
const upload=ref<HTMLInputElement>()
const form=useResource<{drafts:Draft[]; people:Person[]}>({drafts:[],people:[]})
const route=useResource<Route>({steps:[],files:[]})
const drafts=computed(()=>form.data.value.drafts.filter(d=>d.status==='DRAFT' && !props.exclude?.includes(String(d.id)) && (!props.create || !d.assetId)))
const draft=computed(()=>drafts.value.find(d=>sameId(d.id,draftId.value)))
const path=computed(()=>`${root}/changes/${segment(props.change?.id || '')}/${props.round?.round}`)
const operations=useResource<RecordRow[]>([])
const operationId=ref('')
const operation=computed(()=>operations.data.value.find(o=>sameId(o.id,operationId.value)))
const retirementPath=computed(()=>root+'/retirements/'+segment(operationId.value))
function materials() {
  route.clear()
  if (operation.value) return route.load(async()=>({steps:[],files:await getList<Person & {author:string}>(retirementPath.value)}))
}
watch(operationId,materials)
async function load() {
  if(props.retirement) {
    await operations.load(()=>getList('/operations/retirements'))
    return materials()
  }
  emit('eligible',false)
  if (!props.change) {
    await form.load(async()=>{
      const [drafts,people]=await Promise.all([getList<Draft>('/modeling/drafts'), getList<Person>(root+'/reviewers')])
      reviewers.value=people.length>1?['','']:['']
      return {drafts,people}
    })
  } else {
    route.clear()
    await route.load(()=>api(path.value))
    const steps=route.data.value.steps
    emit('eligible',!route.error.value && !route.busy.value && (!steps.length || sameId(steps.find(s=>!s.decidedAt)?.reviewerId,user.value?.id)))
  }
}
watch(path,load,{immediate:true})
async function evidence() {
  const file=upload.value?.files?.[0]
  if (!file) return undefined
  if (file.size>2097152 || !file.size) throw new Error('文件不能为空或超过 2 MB')
  const content=await new Promise<string>((resolve,reject)=>{
    const reader=new FileReader()
    reader.onload=()=>resolve(String(reader.result).split(',')[1]!)
    reader.onerror=()=>reject(new Error('文件读取失败'))
    reader.readAsDataURL(file)
  })
  return {name:file.name,content}
}
async function send() {
  busy.value=true; error.value=''
  try {
    const file=await evidence()
    if (props.retirement && operation.value && file) {
      await api(retirementPath.value+'/'+operation.value.revision,{method:'POST',body:file})
      await materials()
    } else if (props.change) {
      if (!file) throw new Error('请选择佐证材料')
      await api(path.value,{method:'POST',body:file})
      if(upload.value) upload.value.value=''
      await load()
    } else if(draft.value) {
      const request={draftId:draftId.value,draftRevision:draft.value.revision,reason:reason.value.trim()}
      const result=await api<RecordRow>(root+'/applications',{method:'POST',body:{request,reviewers:reviewers.value,file}})
      await router.push({query:{tab:'changes',change:result.id}})
    }
  } catch(e) {error.value=errorText(e)} finally {busy.value=false}
}
async function save(id:string) {
  try {
    const file=await api<{content:string;name:string}>(root+(props.retirement?'/retirements':'')+'/files/'+segment(id))
    download(new Blob([Uint8Array.from(atob(file.content),c=>c.charCodeAt(0))]),file.name)
  } catch(e) {error.value=errorText(e)}
}
</script>
<template>
  <section :class="change?'detail-body':'panel detail-body'">
    <div v-if="retirement" class="panel-heading"><h2>归档废止佐证材料</h2><button class="button" @click="load">刷新处置工单</button></div>
    <ResourceState :busy="operations.busy.value || form.busy.value || route.busy.value" :error="operations.error.value || form.error.value || route.error.value" @retry="load">
      <form @submit.prevent="send">
        <template v-if="retirement">
          <label class="field">先保存工单，上传后将材料编号填写到对应环节的佐证引用中<select v-model="operationId" :disabled="busy"><option value="">选择处置工单</option><option v-for="o in operations.data.value" :key="o.id" :value="o.id">{{ o.code }} · {{ o.name }}</option></select></label>
          <div v-for="f in route.data.value.files" :key="f.id" class="button-row"><button type="button" class="link" @click="save(f.id)">下载 {{ f.name }} · {{ f.author }}</button><code>{{ f.id }}</code></div>
        </template>
        <template v-else-if="change">
          <h3>第 {{ round?.round }} 轮审批 · {{ time(round?.submittedAt || change.createdAt) }}</h3>
          <p>{{ round?.reason || change.reason }}</p>
          <ol class="compact-list"><li v-for="s in route.data.value.steps" :key="s.position">
            <strong>{{ s.position }}. {{ s.name }}</strong>
            <span v-if="s.decidedAt">已通过 · {{ time(s.decidedAt) }} · {{ s.opinion }}</span>
            <span v-else-if="(round?.review as Data)?.reviewerId===s.reviewerId">{{ (round?.review as Data).decision==='RETURN'?'已退回':'已通过' }} · {{ (round?.review as Data).comment }}</span>
            <span v-else>{{ round?.review?'未执行':route.data.value.steps.find(step=>!step.decidedAt)===s?'待审批':'待流转' }}</span>
          </li></ol>
          <div class="button-row"><button v-for="f in route.data.value.files" :key="f.id" type="button" class="link" @click="save(f.id)">下载 {{ f.name }} · {{ f.author }}</button></div>
        </template>
        <template v-else>
          <h2>{{ create?'新增资产申请':'提交变更申请' }}</h2>
          <div class="filter"><select v-model="draftId" required aria-label="选择我的草稿"><option value="">选择未提交的草稿（{{ drafts.length }}）</option><option v-for="d in drafts" :key="d.id" :value="d.id">{{ d.code }} · {{ d.name }} · 修订 {{ d.revision }}</option></select><RouterLink class="link" to="/modeling?tab=drafts">维护草稿</RouterLink></div>
          <template v-if="draft">
            <details><summary>核对提交内容</summary><RecordData :value="draft"/></details>
            <label class="field">变更原因及内容<textarea v-model="reason" required maxlength="2000" rows="3"/></label>
            <div class="filter"><label v-for="(_,i) in reviewers" :key="i">第 {{ i+1 }} 级 <select v-model="reviewers[i]" required><option value="">选择审批人</option><option v-for="p in form.data.value.people" :key="p.id" :value="p.id" :disabled="reviewers.includes(p.id) && reviewers[i]!==p.id">{{ p.name }} · {{ p.id.slice(-6) }}</option></select></label>
              <button v-if="reviewers.length<form.data.value.people.length" type="button" class="button" @click="reviewers.push('')">增加节点</button><button v-if="reviewers.length>2" type="button" class="button" @click="reviewers.pop()">移除末级</button>
            </div><p v-if="!form.data.value.people.length" role="alert">本机构暂无可用审批人。</p>
          </template>
        </template>
        <div v-if="(operation && operation.status!=='EXECUTED' && (user?.role==='ADMIN'||user?.role===(operation.status==='DRAFT'?'DESIGNER':'REVIEWER'))) || draft || (change?.status==='PENDING_REVIEW' && change.round===round?.round && (sameId(change.authorId,user?.id)||user?.role==='REVIEWER') && !route.data.value.steps.some(s=>s.decidedAt))" class="button-row">
          <label>模型图纸或佐证材料（PDF、PNG、JPEG，≤ 2 MB）<input ref="upload" type="file" :required="!!change || !!retirement" accept=".pdf,.png,.jpg,.jpeg"></label>
          <button class="button primary" :disabled="busy">{{ change || retirement?'上传佐证':'校验并提交审批' }}</button>
        </div>
      </form>
    </ResourceState>
    <p v-if="error" class="feedback danger" role="alert">{{ error }}</p>
  </section>
</template>
