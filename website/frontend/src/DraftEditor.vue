<script lang="ts">
import { assetFields } from './fields'
import type { Data as ModelData, Domain as ModelDomain } from './api'
export function modelFields(domain:ModelDomain,type:string,attributes?:ModelData) {
  const fields=[...new Map(assetFields(domain,type,attributes).map(f=>[f.key,f])).values()]
  if(domain==='APPLICATION'){
    if(!fields.some(f=>f.key==='level')) fields.push({key:'level',label:'层级',kind:'choice',options:['L1','L2','L3','L4']})
    if(!fields.some(f=>f.key==='parentCode')) fields.push({key:'parentCode',label:'上级编码'})
  }
  if(domain==='APPLICATION') fields.push({key:'boundary',label:'职责边界'},{key:'applicationLayer',label:'应用分层',kind:'choice',options:['核心应用','支撑应用','外联应用']})
  if(domain==='TECHNOLOGY') fields.push({key:'infrastructureLayer',label:'设施层级',kind:'choice',options:['物理层','资源层','部署层']},{key:'scenario',label:'适用场景'},{key:'systemLevel',label:'适用系统层级'})
  return fields
}
</script>
<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from 'vue'
import ModelSnapshots from './ModelSnapshots.vue'
import ModelGuidance from './ModelGuidance.vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, CheckCircle2, GitBranch, Plus, Save, Send, Trash2 } from 'lucide-vue-next'
import { api, newId, ApiError, errorText, getList, isData, sameId, segment, user, type Asset, type Data, type Domain, type Draft, type Id, type RecordRow } from './api'
import { domainTypes, fieldLabels } from './fields'
import { differences, domainLabels, label, text, time, useResource } from './ui'
import FieldEditor from './FieldEditor.vue'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'
import { loadRelationTypes, type RelationTypeDefinition } from './relationFoundation'
import BpmnEditor from './BpmnEditor.vue'
import ProcessFlowViewer from './ProcessFlowViewer.vue'
import ErEditor from './ErEditor.vue'
import ResourceState from './ResourceState.vue'
import Status from './Status.vue'

type Relation = { targetId: Id; type: string }
const route = useRoute(), router = useRouter()
const id = computed(() => typeof route.query.draft === 'string' ? route.query.draft : '')
const assetId = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
const projectIdInRoute = computed(() => typeof route.query.project === 'string' ? route.query.project : '')
const draft = ref<Draft | null>(null), original = ref<Asset | null>(null)
const loaded = useResource<true | null>(null)
const projects = useResource<RecordRow[]>([])
const processDiagrams = useResource<any[]>([])
const showSourceFlow = ref(false)
const domainKeys = Object.keys(domainLabels) as Domain[]
const domain = ref<Domain>(domainKeys.find(key => key === route.query.domain) || 'BUSINESS')
const type = ref(typeof route.query.type === 'string' ? route.query.type : domainTypes[domain.value][0])
const code = ref(id.value || assetId.value ? '' : newId()), name = ref(''), attributes = ref<Data>({}), relations = ref<Relation[]>([])
const reason = ref(''), project = ref(projectIdInRoute.value), projectChange = ref(!!projectIdInRoute.value)
const processAssetId = computed(() => draft.value?.assetId || assetId.value || '')
import { importedFlow } from './bpmnLayout'
const processBpmnFlow = computed(() => importedFlow(processDiagrams.data.value))
const editorAttributes = computed<Data>({
  get: () => attributes.value.flow ? attributes.value : (processBpmnFlow.value ? { ...attributes.value, flow: processBpmnFlow.value } : attributes.value),
  set: value => { attributes.value = value },
})
const relationTarget = ref(''), relationType = ref('DEPENDS_ON')
const targets = ref<Asset[]>([]), targetSearch = ref(''), targetLoading = ref(false), relationNames = ref<Record<string, string>>({}), originalRelations = ref<Relation[]>([])
let targetTimer: number | undefined
const relationTypes = ref<RelationTypeDefinition[]>([])
const relationTypeSelectOptions = computed<ModelSelectOption[]>(() =>
  relationTypes.value.filter((item) => item.active).map((item) => ({ value: item.code, label: item.name })))
const targetSelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: targetLoading.value ? '加载中…' : targets.value.length ? '选择已生效资产' : '没有匹配资产' },
  ...targets.value.map((item) => ({ value: String(item.id), label: `${item.name} · ${item.code}` })),
])
const feedback = ref(''), failure = ref(''), checking = ref(false), busy = ref(false), submitOpen = ref(false), conflict = ref<Draft | null>(null)
const conflictLoading = ref(false), needsRebase = ref(false), allowNavigation = ref(false)
const change = ref<RecordRow | null>(null)
const savedForm = ref<Data>({ domain: domain.value, type: type.value, code: code.value, name: '', attributes: {}, relations: [] })
const canEdit = computed(() => ['ADMIN','DESIGNER'].includes(user.value?.role || ''))
const knownFields = computed(() => modelFields(domain.value,type.value,attributes.value))
const labels = computed(() => ({ ...fieldLabels(knownFields.value), name: '名称', relations: '出向关系' } as Record<string, string>))
const types = computed(() => [...new Set([...domainTypes[domain.value], type.value])])
const domainSelectOptions = computed<ModelSelectOption[]>(() =>
  domainKeys.map((entry) => ({ value: entry, label: domainLabels[entry] })),
)
const typeSelectOptions = computed<ModelSelectOption[]>(() => types.value.map((entry) => ({ value: entry, label: label(entry) })))
const locked = computed(() => !canEdit.value || (!!draft.value && draft.value.status !== 'DRAFT'))
const form = computed<Data>(() => ({ domain: domain.value, type: type.value, code: code.value.trim(), name: name.value.trim(), attributes: attributes.value, relations: relations.value }))
const dirty = computed(() => !locked.value && differences(savedForm.value, form.value).length > 0)
const parentOptions = computed(() => ({ parentCode: Object.fromEntries(targets.value
  .filter(node => node.domain === domain.value && node.type === type.value)
  .map(node => [node.code, `${node.code} · ${node.name}`])) }))
const eligibleProjects = computed(() => projects.data.value.filter(row => ['ACTIVE', 'IMPLEMENTING', 'IN_PROGRESS'].includes(row.status || '')))
const projectSelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '选择项目' },
  ...eligibleProjects.value.map((item) => ({ value: String(item.id), label: `${item.code} · ${item.name}` })),
])
const sourceRelations = computed(() => originalRelations.value)
const delta = computed(() => differences({ name: original.value?.name, ...original.value?.attributes, relations: sourceRelations.value }, { name: name.value.trim(), ...attributes.value, relations: relations.value }))
const serverDelta = computed(() => conflict.value ? differences({ name: name.value, ...attributes.value, relations: relations.value }, { name: conflict.value.name, ...conflict.value.attributes, relations: conflict.value.relations || [] }) : [])
function assign(next: Draft) {
  draft.value = next; domain.value = next.domain; type.value = next.type; code.value = next.code; name.value = next.name; attributes.value = { ...next.attributes }; relations.value = (next.relations || []).map(row => ({ ...row })); savedForm.value = JSON.parse(JSON.stringify(form.value))
}
const loadProjects = () => projects.load(() => getList('/projects'))
async function loadTargets() {
  if (targetLoading.value) return
  targetLoading.value = true
  try {
    const params = new URLSearchParams({ page: '1', pageSize: '100' })
    if (targetSearch.value.trim()) params.set('keyword', targetSearch.value.trim())
    const result = await api<{ items: Asset[]; total: number }>(`/modeling/assets?${params}`)
    targets.value = (result.items || []).filter(node => !sameId(node.id, draft.value?.assetId || assetId.value))
    for (const item of targets.value) relationNames.value[String(item.id)] = item.name
  } catch { targets.value = [] } finally { targetLoading.value = false }
}
async function loadRelationNames() {
  const ids = [...new Set(relations.value.map(item => String(item.targetId)))].filter(id => !relationNames.value[id]).slice(0, 40)
  for (const targetId of ids) {
    try { const asset = await api<Asset>(`/modeling/assets/${segment(targetId)}`); relationNames.value[targetId] = asset.name } catch { /* keep id */ }
  }
}
async function loadOriginalRelations(sourceId: string) {
  if (!original.value) throw new Error('无法获取原资产，请刷新重试。')
  const version = await api<{relations:Relation[]}>(`/modeling/assets/${segment(sourceId)}/versions/${segment(original.value.version)}`)
  originalRelations.value = version.relations
}
watch(targetSearch, () => { window.clearTimeout(targetTimer); targetTimer = window.setTimeout(() => { void loadTargets() }, 250) })
async function loadProcessDiagrams() {
  if (type.value !== 'PROCESS' || !processAssetId.value) { processDiagrams.clear(); return }
  await processDiagrams.load(() => api<any[]>(`/modeling/assets/${segment(processAssetId.value)}/process-diagrams`))
}
watch([processAssetId, type], () => { void loadProcessDiagrams() }, { immediate: true })
async function loadDraft() {
  await loaded.load(async () => {
    if (id.value) {
      const records = await getList<Draft>('/modeling/drafts')
      const current = records.find(row => sameId(row.id, id.value))
      if (!current) throw new Error('未找到此草稿，或当前账号没有查看权限。')
      assign(current)
      if (current.assetId) {
        try { original.value = await api<Asset>(`/modeling/assets/${segment(current.assetId)}`) } catch { original.value = null }
        await loadOriginalRelations(String(current.assetId))
      }
      void loadRelationNames()
      try {
        const records = await getList<RecordRow>('/governance/changes')
        change.value = records.find(row => sameId(row.draftId, id.value)) || null
        if (change.value) {
          project.value = String(change.value.projectId || ''); projectChange.value = !!project.value
          if (['RETURNED', 'RESUBMISSION_REQUIRED'].includes(String(change.value.status))) reason.value = String(change.value.reason || '')
          needsRebase.value = change.value.status === 'RESUBMISSION_REQUIRED'
        }
      } catch { change.value = null }
    } else if (assetId.value) {
      const asset = await api<Asset>(`/modeling/assets/${segment(assetId.value)}`)
      original.value = asset; domain.value = asset.domain; type.value = asset.type; code.value = asset.code; name.value = asset.name; attributes.value = { ...asset.attributes }
      await loadOriginalRelations(String(asset.id))
      relations.value = sourceRelations.value.map(item => ({ ...item }))
      savedForm.value = JSON.parse(JSON.stringify(form.value))
      void loadRelationNames()
    }
    if (!id.value && !assetId.value && typeof route.query.template === 'string') {
      const template = (await getList<RecordRow>('/operations/business-templates')).find(t => sameId(t.id,route.query.template) && t.status==='PUBLISHED')
      const kind = String(template?.data?.templateType || '')
      if (!template || !domainTypes.BUSINESS.includes(kind)) throw new Error('模板不可用，请确认机构、发布状态及模板类型。')
      domain.value='BUSINESS'; type.value=kind
      const { modelRef, version, tags } = template.data || {}
      attributes.value={templateId:template.id,templateVersion:version,modelRef,...(Array.isArray(tags)?{tags}:{})}
      const refMatch=/^([^:]+)(?::([1-9]\d*))?$/.exec(String(modelRef||''))
      const source = (await api<{nodes:Asset[]}>('/modeling/graph')).nodes.filter(a=>a.domain==='BUSINESS' && a.type===kind && refMatch && (sameId(a.id,refMatch[1]) || a.code===refMatch[1]))
      if (source.length===1) {
        const base=source[0], pin=refMatch?.[2]
        const versioned=pin && !sameId(base.version,pin) ? (await api<{asset:Asset}>(`/modeling/assets/${segment(base.id)}/versions/${pin}`)).asset : base
        attributes.value={...versioned.attributes,...attributes.value}
        relations.value=[{targetId:base.id,type:'RELATES_TO'}]
        relationNames.value[String(base.id)]=base.name
      }
      feedback.value=`已应用 ${template.name} · ${version}，${source.length===1?'已复用引用模型属性':'未匹配唯一基线模型，仅带入模板引用与标签'}。`
    }
    if (!id.value && typeof route.query.bind==='string') {
      const target=await api<Asset>(`/modeling/assets/${segment(route.query.bind)}`)
      if (sameId(target.id,assetId.value)) throw new Error('不能绑定自身。')
      if (target.domain==='TECHNOLOGY' && (target.attributes.prohibited || target.attributes.banReason || ['禁用','禁止','BANNED','PROHIBITED'].includes(String(target.attributes.complianceLevel)))) throw new Error('该技术资源已禁用，不可绑定。')
      const parent=route.query.link==='PART_OF'
      if (parent && target.domain!==domain.value) throw new Error('上级必须属于相同架构域。')
      if (parent) {
        attributes.value={...attributes.value,parentCode:target.code}
        relations.value=relations.value.filter(r=>r.type!=='PART_OF')
      }
      relationType.value=parent?'PART_OF':'DEPENDS_ON'; relationTarget.value=String(target.id)
      relationNames.value[String(target.id)]=target.name; addRelation()
    }
    return true
  })
}
void loadDraft()
void loadTargets()
void loadRelationTypes().then((rows) => { relationTypes.value = rows }).catch(() => { /* 目录查询失败时由表单提交的错误反馈兜底 */ })
function changeDomain() { type.value = domainTypes[domain.value][0] }
function pickDomain(value: string | number | boolean) { domain.value = String(value) as Domain; changeDomain() }
function pickType(value: string | number | boolean) { type.value = String(value) }
function addRelation() {
  if (!relationTarget.value) return
  if (relations.value.some(row => sameId(row.targetId, relationTarget.value) && row.type === relationType.value)) { failure.value = '此目标和关系类型已存在。'; return }
  relations.value = [...relations.value, { targetId: relationTarget.value, type: relationType.value }]; relationTarget.value = ''; failure.value = ''; checking.value = false
}
function relationText(row: Relation) { return relationNames.value[String(row.targetId)] || String(row.targetId) }
const diagram = ref<{ validate: () => string } | null>(null)
watch(form, () => { checking.value = false; feedback.value = '' }, { flush: 'sync' })
function valid(checkDiagram = true) {
  if (!name.value.trim() || !code.value.trim()) { failure.value = '请填写资产编码和名称。'; return false }
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(code.value.trim())) { failure.value = '资产编码最多 64 位，须以字母或数字开头，可包含点、横线及下划线。'; return false }
  for (const field of knownFields.value) {
    if (!field.required || field.readonly) continue
    const value = attributes.value[field.key]
    const empty = value == null || (typeof value === 'string' && !value.trim()) || (Array.isArray(value) && !value.length)
    if (empty) { failure.value = `请填写“${field.label}”。`; return false }
  }
  if (relations.value.length > 200) { failure.value = '单项资产最多保存 200 条出向关系。'; return false }
  const diagramError = checkDiagram && diagram.value?.validate()
  if (diagramError) { failure.value = diagramError; return false }
  return true
}
function validate() { feedback.value = ''; failure.value = ''; checking.value = valid() }
async function save(rebase = false, openAfterSave = true) {
  if (busy.value || locked.value) return null
  failure.value = ''; feedback.value = ''; checking.value = false
  if (!valid(false)) return null
  busy.value = true
  try {
    const editing = draft.value
    if (!editing) {
      const next = await api<Draft>('/modeling/workspace/drafts', { method: 'POST', body: { baseVersion:original.value?.version, draft:{ assetId: assetId.value || undefined, domain: domain.value, type: type.value, code: code.value.trim(), name: name.value.trim(), attributes: attributes.value }, relations:relations.value } })
      assign(next)
    }
    const current = draft.value!
    if (editing && (dirty.value || rebase)) {
      const patch = await api<Draft>(`/modeling/drafts/${segment(current.id)}`, { method: 'PATCH', revision: current.revision, body: { revision: current.revision, name: name.value.trim(), attributes: attributes.value, ...(differences({ relations: savedForm.value.relations }, { relations: relations.value }).length ? { relations: relations.value } : {}), ...(rebase ? { rebase: true } : {}) } })
      assign(patch)
    }
    paused.value=false
    feedback.value = rebase ? '已更新参考基线，请复核差异后提交。' : '草稿已保存。'
    if (rebase) needsRebase.value = false
    if (!id.value && openAfterSave && route.path==='/modeling' && !disposed) await router.replace({ query: { tab: 'drafts', draft: String(draft.value!.id), project:projectIdInRoute.value || undefined } })
    return draft.value
  } catch (err) {
    failure.value = err instanceof ApiError && err.status === 412 ? `修订冲突。你的编辑仍在当前表单中，请先比较服务端最新版本。${err.payload.currentRevision ? ` 当前服务端修订 ${err.payload.currentRevision}。` : ''}` : errorText(err)
    if (err instanceof ApiError && err.status === 412) void fetchConflict()
    return null
  } finally { busy.value = false }
}
async function fetchConflict() {
  if (!draft.value) return
  conflictLoading.value = true
  try {
    const latest = (await getList<Draft>('/modeling/drafts')).find(row => sameId(row.id, draft.value?.id))
    if (!latest) throw new Error('无法读取服务端草稿。')
    conflict.value = latest
  } catch (err) { failure.value += ` ${errorText(err)}` }
  finally { conflictLoading.value = false }
}
function resolveConflict(keep: boolean) {
  if (!conflict.value) return
  const pendingName = name.value, pendingRelations = relations.value, pendingFields = differences(isData(savedForm.value.attributes) ? savedForm.value.attributes : {}, attributes.value)
  const setName = savedForm.value.name !== pendingName
  const setRelations = differences({ relations: savedForm.value.relations }, { relations: pendingRelations }).length > 0
  assign(conflict.value)
  if (keep && !locked.value) {
    if (setName) name.value = pendingName
    if (setRelations) relations.value = pendingRelations
    for (const field of pendingFields) {
      if (field.after === undefined) delete attributes.value[field.key]
      else attributes.value[field.key] = field.after
    }
    attributes.value = { ...attributes.value }
  }
  conflict.value = null; failure.value = ''; feedback.value = keep && !locked.value ? '已应用本地修改，请核对后重新保存。' : '已加载最新服务端修订。'
}
const submitKey = ref(''), submitSignature = ref('')
function openSubmit() { validate(); if (checking.value) { submitOpen.value = true; void loadProjects() } }
async function submit() {
  if (busy.value || locked.value || conflict.value) return
  if (!reason.value.trim() || ((projectChange.value || projectIdInRoute.value) && !project.value)) { failure.value = '请填写变更原因。项目实施类变更还须选择可用项目。'; return }
  if (needsRebase.value) { failure.value = '请先更新参考基线，再核对变更差异。'; return }
  const current = dirty.value || !draft.value ? await save(false, false) : draft.value
  if (!current) return
  busy.value = true; failure.value = ''
  try {
    const body = { draftId: current.id, draftRevision: current.revision, reason: reason.value.trim(), projectId: project.value || undefined }
    const payload = JSON.stringify(body)
    if (payload !== submitSignature.value) { submitKey.value = newId(); submitSignature.value = payload }
    const result = await api<{ id?: Id; changeId?: Id }>(change.value ? `/governance/changes/${segment(change.value.id)}/submissions` : '/governance/changes', { method: 'POST', body, idempotencyKey: submitKey.value })
    const changeId = result.id ?? result.changeId ?? change.value?.id
    if (changeId == null) throw new Error('服务端已响应，请在智能管控中检查提交结果。')
    allowNavigation.value = true
    submitOpen.value = false
    await router.push({ path: '/governance', query: { change: String(changeId) } })
  } catch (error) {
    failure.value = errorText(error)
    if (error instanceof ApiError && error.status === 412) void fetchConflict()
    if (error instanceof ApiError && error.status === 409 && /reference baseline|rebase|参考基线/i.test(error.message)) needsRebase.value = true
  } finally { busy.value = false }
}
const autoSaving = ref(false), paused = ref(false)
const autoStatus = computed(()=> locked.value?'只读':paused.value || conflict.value?'自动保存已暂停':autoSaving.value?'正在自动保存…':!name.value.trim() || !code.value.trim()?'填写名称和编码后自动保存':dirty.value?'等待自动保存':'自动保存已开启')
let timer:number|undefined
async function autoSave() {
  if (!loaded.data.value || !dirty.value || busy.value || paused.value || conflict.value || conflictLoading.value || submitOpen.value || needsRebase.value || !name.value.trim() || !code.value.trim()) return
  autoSaving.value=true
  try { paused.value=!(await save(false,true)) } finally { autoSaving.value=false }
}
watch(form,()=>{
  window.clearTimeout(timer)
  if (!busy.value && !conflict.value) paused.value=!!route.query.bind && !loaded.data.value
  timer=window.setTimeout(autoSave,2500)
},{deep:true})
const interval=window.setInterval(autoSave,30000)
function unload(e:BeforeUnloadEvent){ if(dirty.value || busy.value){e.preventDefault();e.returnValue=''} }
function hide(){if(document.hidden) void autoSave()}
window.addEventListener('beforeunload',unload)
document.addEventListener('visibilitychange',hide)
let disposed=false
onBeforeUnmount(()=>{disposed=true;window.clearInterval(interval);window.clearTimeout(timer);window.clearTimeout(targetTimer);window.removeEventListener('beforeunload',unload);document.removeEventListener('visibilitychange',hide)})
function checkExit() { return allowNavigation.value || !dirty.value || window.confirm('草稿存在未保存修改，确定离开？') }
onBeforeRouteLeave(checkExit)
onBeforeRouteUpdate(checkExit)
watch(projectChange, enabled => { if (!enabled) project.value = '' })
</script>

<template>
  <header class="page-heading"><div><RouterLink class="link back-link" to="/modeling?tab=drafts"><ArrowLeft :size="15" />我的草稿</RouterLink><h1>{{ draft ? (locked ? '草稿详情' : '编辑草稿') : assetId ? '新建变更草稿' : '新建资产草稿' }}</h1><p>{{ name || '填写资产信息与出向关系。' }}</p></div><div v-if="!locked && !loaded.busy.value && !loaded.error.value" class="button-row"><button class="button" :disabled="busy" @click="validate"><CheckCircle2 :size="16" />校验</button><button class="button" :disabled="busy || !!conflict" @click="save()"><Save :size="16" />{{ busy ? '处理中…' : '保存草稿' }}</button><button class="button primary" :disabled="busy || !!conflict" @click="openSubmit"><Send :size="16" />{{ change ? '重新提交评审' : '提交评审' }}</button></div></header>
  <ResourceState :busy="loaded.busy.value" :error="loaded.error.value" @retry="loadDraft">
    <div class="draft-toolbar panel"><span>机构 <strong>{{ user?.orgId || '—' }}</strong></span><span>参考基线 <RouterLink v-if="draft?.baseBaselineId" class="link" :to="{ path: '/governance', query: { tab: 'baselines', baseline: String(draft.baseBaselineId) } }">{{ draft.baseBaselineId }}</RouterLink><strong v-else>{{ original ? `资产版本 ${original.version}` : '保存时锁定' }}</strong></span><span>修订 <strong>{{ draft?.revision ?? '—' }}</strong></span><span><Status :value="dirty ? '未保存' : draft?.status || 'DRAFT'" /></span><span v-if="draft?.updatedAt">保存于 {{ time(draft.updatedAt) }}</span></div>
    <div class="button-row"><strong role="status">{{ autoStatus }}</strong><ModelSnapshots v-if="draft && canEdit" :draft="draft" :disabled="busy || dirty || !!conflict" :locked="locked" @restored="assign($event); loadRelationNames()" @conflict="fetchConflict" /><RouterLink v-if="draft && !id" class="link" :to="{query:{draft:String(draft.id)}}">打开已保存草稿</RouterLink><span v-if="attributes.templateId">模板 {{ attributes.templateId }} · {{ attributes.templateVersion }} · {{ attributes.modelRef }}</span></div>
    <p v-if="failure && !submitOpen" class="feedback danger" role="alert">{{ failure }}</p><p v-if="checking" class="feedback success" role="status">基础字段与关系数量校验通过。正式规则在提交时由服务端执行。</p><p v-if="feedback" class="feedback success" role="status">{{ feedback }}</p>
    <div v-if="needsRebase" class="feedback warning"><span>参考基线已经变化。更新后请核对当前版本与草稿的差异。</span><button class="button" :disabled="busy || !!conflict" @click="save(true)">更新参考基线</button></div>
    <div v-if="conflictLoading" class="feedback info" role="status">正在读取最新修订…</div>
    <section v-if="conflict" class="panel conflict-panel"><div class="panel-heading"><div><h2>修订冲突</h2><p>本地修订 {{ draft?.revision }} · 服务端修订 {{ conflict.revision }}</p></div></div><div class="table-scroll"><table><thead><tr><th>字段</th><th>本地</th><th>服务端</th></tr></thead><tbody><tr v-for="row in serverDelta" :key="row.key"><td>{{ labels[row.key] || row.key }}</td><td>{{ text(row.before) }}</td><td>{{ text(row.after) }}</td></tr></tbody></table></div><div class="dialog-actions"><button class="button" @click="resolveConflict(false)">使用服务端版本</button><button v-if="['DRAFT', 'EDITABLE', 'RETURNED'].includes(conflict.status)" class="button primary" @click="resolveConflict(true)">在新修订上保留本地修改</button></div></section>
    <div class="draft-grid"><section class="panel"><div class="panel-heading"><h2>资产属性</h2><RouterLink v-if="change" class="link" :to="{ path: '/governance', query: { change: change.id } }">查看关联工单</RouterLink></div><form class="detail-body" @submit.prevent="save()"><div class="form-grid"><label class="field"><span>架构域</span><ModelSelect variant="field" :model-value="domain" :options="domainSelectOptions" :disabled="!!draft || !!assetId || busy" aria-label="架构域" @update:model-value="pickDomain($event)" /></label><label class="field"><span>资产类型</span><ModelSelect variant="field" :model-value="type" :options="typeSelectOptions" :disabled="!!draft || !!assetId || busy" aria-label="资产类型" @update:model-value="pickType($event)" /></label><label class="field"><span>资产编码</span><input v-model="code" maxlength="64" required :disabled="!!draft || !!assetId || busy"></label><label class="field"><span>名称</span><input v-model="name" maxlength="200" required :disabled="locked || busy"></label></div><FieldEditor v-model="attributes" :fields="knownFields" :suggestions="parentOptions" :disabled="locked || busy" /></form></section>
    <section class="panel"><div class="panel-heading"><div><h2>出向关系</h2><p>关系从当前资产指向目标资产。</p></div><GitBranch :size="18" class="muted" /></div><div class="detail-body">
      <ModelGuidance v-if="!locked" :draft="draft" :dirty="dirty" :disabled="busy" :domain="domain" :type="type" :code="code" :name="name" :fields="knownFields" :asset-id="processAssetId" :attributes="attributes" :relations="relations" :diagram-error="diagram?.validate()" @patch="attributes={...attributes,...$event}" @bind="(a,kind)=>{relationNames[String(a.id)]=a.name;relationTarget=String(a.id);relationType=kind;addRelation()}" />
      <form v-if="!locked" class="relation-form" @submit.prevent="addRelation"><label class="field"><span>搜索目标资产</span><input v-model="targetSearch" placeholder="搜索名称或编号" /></label><label class="field"><span>目标资产</span><ModelSelect variant="field" :model-value="relationTarget" :options="targetSelectOptions" :disabled="busy || !targets.length" aria-label="目标资产" @update:model-value="relationTarget = String($event)" /></label><label class="field"><span>关系类型</span><ModelSelect variant="field" :model-value="relationType" :options="relationTypeSelectOptions" :disabled="busy" aria-label="关系类型" @update:model-value="relationType = String($event)" /></label><button class="button" :disabled="!relationTarget || busy"><Plus :size="16" />添加关系</button></form>
      <ul v-if="relations.length" class="compact-list relation-list"><li v-for="(item, index) in relations" :key="`${item.type}:${item.targetId}`"><div><strong>{{ relationText(item) }}</strong><small>{{ label(item.type) }}</small></div><button v-if="!locked" class="icon-button" :disabled="busy" :aria-label="`删除到 ${relationText(item)} 的关系`" @click="relations = relations.filter((_, i) => i !== index)"><Trash2 :size="16" /></button></li></ul><p v-else class="muted">暂无出向关系。</p></div>
    </section></div>
    <section v-if="type === 'ENTITY' || type === 'PROCESS'" class="panel">
      <div class="panel-heading"><h2>{{ type === 'ENTITY' ? '实体关系图（ER）' : '流程画布' }}</h2></div>
      <div class="detail-body">
        <ErEditor v-if="type === 'ENTITY'" ref="diagram" v-model="attributes" :readonly="locked" :disabled="busy" />
        <template v-else>
          <div class="source-process-block">
            <div class="process-bpmn-head">
              <h3>系统 BPMN 流程画布（由源资料自动解析转换，可继续编辑）</h3>
              <button v-if="processDiagrams.data.value.length" type="button" class="button" @click="showSourceFlow = !showSourceFlow">{{ showSourceFlow ? '隐藏源图对照' : '查看源图对照' }}</button>
            </div>
            <p v-if="processDiagrams.busy.value" class="muted">正在加载源资料 BPMN 流程…</p>
            <p v-else-if="processDiagrams.error.value" class="inline-error">{{ processDiagrams.error.value }}</p>
            <BpmnEditor ref="diagram" v-model="editorAttributes" :readonly="locked" :disabled="busy" />
            <p v-if="!processDiagrams.busy.value && !processBpmnFlow && !attributes.flow" class="muted">当前流程尚无源资料 BPMN 流程，可在上方画布手动建模。</p>
            <details v-if="processDiagrams.data.value.length" class="source-compare-details" :open="showSourceFlow">
              <summary @click.prevent="showSourceFlow = !showSourceFlow">源资料流程图对照</summary>
              <div v-if="showSourceFlow" class="source-compare-body">
                <ProcessFlowViewer :diagrams="processDiagrams.data.value" :title="name || original?.name || '流程画布'" />
              </div>
            </details>
          </div>
        </template>
      </div>
    </section>
  </ResourceState>
  <el-dialog v-model="submitOpen" :title="change ? '重新提交评审' : '提交变更评审'" class="workspace-dialog" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy">
    <form @submit.prevent="submit"><p v-if="failure" class="feedback danger" role="alert">{{ failure }}</p><label class="field"><span>变更原因</span><textarea v-model="reason" maxlength="2000" required rows="3" placeholder="变更原因"></textarea></label><label class="checkbox"><input v-model="projectChange" type="checkbox" :disabled="!!projectIdInRoute">属于项目实施变更</label>
    <div v-if="projectChange" class="project-picker"><ResourceState :busy="projects.busy.value" :error="projects.error.value" @retry="loadProjects"><label class="field"><span>关联项目</span><ModelSelect variant="field" :model-value="project" :options="projectSelectOptions" :disabled="busy || projects.busy.value" aria-label="关联项目" @update:model-value="project = String($event)" /><small v-if="!eligibleProjects.length" class="muted">没有处于实施阶段的可用项目。</small></label></ResourceState></div>
    <h3>变更差异</h3><div v-if="delta.length" class="table-scroll diff-table"><table><thead><tr><th>字段</th><th>生效值</th><th>草稿值</th></tr></thead><tbody><tr v-for="row in delta" :key="row.key"><td>{{ labels[row.key] || row.key }}</td><td>{{ text(row.before) }}</td><td>{{ text(row.after) }}</td></tr></tbody></table></div><p v-else class="muted">当前无属性或关系差异。</p>
    <div class="dialog-actions"><button type="button" class="button" :disabled="busy" @click="submitOpen = false">返回编辑</button><button class="button primary" :disabled="busy || !!conflict || needsRebase || (projectChange && (projects.busy.value || !project))">{{ busy ? '正在提交…' : '确认提交' }}</button></div></form>
  </el-dialog>
</template>

<style scoped>
.source-process-block { display: grid; gap: 8px; }
.source-process-block h3 { margin: 0; font-size: 13px; color: var(--muted); font-weight: 600; }
.process-bpmn-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
.source-compare-details { border: 1px solid var(--line); border-radius: 8px; padding: 8px 10px; background: #fff; }
.source-compare-details summary { cursor: pointer; font-size: 13px; color: var(--ink); font-weight: 600; }
.source-compare-body { padding-top: 10px; }
</style>
