<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, CheckCircle2, GitBranch, Plus, Save, Send, Trash2 } from 'lucide-vue-next'
import { api, newId, ApiError, errorText, getList, isData, sameId, segment, user, type Asset, type Data, type Domain, type Draft, type Id, type RecordRow } from './api'
import { assetFields, domainTypes, fieldLabels } from './fields'
import { differences, domainLabels, label, text, time, useResource } from './ui'
import FieldEditor from './FieldEditor.vue'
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
const code = ref(''), name = ref(''), attributes = ref<Data>({}), relations = ref<Relation[]>([])
const reason = ref(''), project = ref(projectIdInRoute.value), projectChange = ref(!!projectIdInRoute.value)
const processAssetId = computed(() => draft.value?.assetId || assetId.value || '')
const processBpmnFlow = computed(() => {
  const rows = processDiagrams.data.value || []
  return rows.find((row: any) => row.bpmn && Array.isArray(row.bpmn.nodes) && row.bpmn.nodes.length)?.bpmn || null
})
const editorAttributes = computed<Data>({
  get: () => attributes.value.flow ? attributes.value : (processBpmnFlow.value ? { ...attributes.value, flow: processBpmnFlow.value } : attributes.value),
  set: value => { attributes.value = value },
})
const relationTarget = ref(''), relationType = ref('DEPENDS_ON')
const targets = ref<Asset[]>([]), targetSearch = ref(''), targetLoading = ref(false), relationNames = ref<Record<string, string>>({}), originalRelations = ref<Relation[]>([])
let targetTimer: number | undefined
const relationTypes = ['DEPENDS_ON', 'CALLS', 'PROVIDES', 'WRITES', 'READS', 'SUPPORTS', 'HOSTS', 'RELATES_TO', 'PART_OF', 'FLOWS_TO', 'MAPS_TO', 'SEQUENCE', 'PARALLEL', 'EXCLUSIVE']
const feedback = ref(''), failure = ref(''), checking = ref(false), busy = ref(false), submitOpen = ref(false), conflict = ref<Draft | null>(null)
const conflictLoading = ref(false), needsRebase = ref(false), allowNavigation = ref(false)
const change = ref<RecordRow | null>(null)
const savedForm = ref<Data>({ domain: domain.value, type: type.value, code: '', name: '', attributes: {}, relations: [] })
const knownFields = computed(() => assetFields(domain.value, type.value))
const labels = computed(() => ({ ...fieldLabels(knownFields.value), name: '名称', relations: '出向关系' } as Record<string, string>))
const types = computed(() => [...new Set([...domainTypes[domain.value], type.value])])
const locked = computed(() => !!draft.value && !['DRAFT', 'EDITABLE', 'RETURNED'].includes(draft.value.status))
const form = computed<Data>(() => ({ domain: domain.value, type: type.value, code: code.value.trim(), name: name.value.trim(), attributes: attributes.value, relations: relations.value }))
const dirty = computed(() => !locked.value && differences(savedForm.value, form.value).length > 0)
const parentOptions = computed(() => ({ parentCode: Object.fromEntries(targets.value
  .filter(node => node.domain === domain.value && node.type === type.value)
  .map(node => [node.code, `${node.code} · ${node.name}`])) }))
const eligibleProjects = computed(() => projects.data.value.filter(row => ['ACTIVE', 'IMPLEMENTING', 'IN_PROGRESS'].includes(row.status || '')))
const sourceRelations = computed(() => originalRelations.value)
const delta = computed(() => differences({ name: original.value?.name, ...original.value?.attributes, relations: sourceRelations.value }, { name: name.value.trim(), ...attributes.value, relations: relations.value }))
const serverDelta = computed(() => conflict.value ? differences({ name: name.value, ...attributes.value, relations: relations.value }, { name: conflict.value.name, ...conflict.value.attributes, relations: conflict.value.relations || [] }) : [])
function assign(next: Draft) {
  draft.value = next; domain.value = next.domain; type.value = next.type; code.value = next.code; name.value = next.name; attributes.value = { ...next.attributes }; relations.value = (next.relations || []).map(({ targetId, type }) => ({ targetId, type })); savedForm.value = form.value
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
  try {
    const rows = await api<{ targetId: string; type: string }[]>(`/modeling/relations?assetId=${segment(sourceId)}`)
    originalRelations.value = rows.map(row => ({ targetId: row.targetId, type: row.type }))
  } catch { originalRelations.value = [] }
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
      savedForm.value = form.value
    }
    return true
  })
}
void loadDraft()
void loadTargets()
function changeDomain() { type.value = domainTypes[domain.value][0] }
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
      const next = await api<Draft>('/modeling/drafts', { method: 'POST', body: { assetId: assetId.value || undefined, domain: domain.value, type: type.value, code: code.value.trim(), name: name.value.trim(), attributes: attributes.value } })
      const localRelations = relations.value
      assign(next)
      if (differences({ relations: relations.value }, { relations: localRelations }).length) relations.value = localRelations
    }
    const current = draft.value!
    if (editing || dirty.value || rebase) {
      const patch = await api<Draft>(`/modeling/drafts/${segment(current.id)}`, { method: 'PATCH', revision: current.revision, body: { revision: current.revision, name: name.value.trim(), attributes: attributes.value, ...(differences({ relations: savedForm.value.relations }, { relations: relations.value }).length ? { relations: relations.value } : {}), ...(rebase ? { rebase: true } : {}) } })
      assign(patch)
    }
    feedback.value = rebase ? '已更新参考基线，请复核差异后提交。' : '草稿已保存。'
    if (rebase) needsRebase.value = false
    if (!id.value && openAfterSave) await router.replace({ query: { tab: 'drafts', draft: String(draft.value!.id) } })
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
function checkExit() { return allowNavigation.value || !dirty.value || window.confirm('草稿存在未保存修改，确定离开？') }
onBeforeRouteLeave(checkExit)
onBeforeRouteUpdate((to, from) => to.query.draft === from.query.draft && to.query.new === from.query.new || checkExit())
watch(projectChange, enabled => { if (!enabled) project.value = '' })
</script>

<template>
  <header class="page-heading"><div><RouterLink class="link back-link" to="/modeling?tab=drafts"><ArrowLeft :size="15" />我的草稿</RouterLink><h1>{{ draft ? (locked ? '草稿详情' : '编辑草稿') : assetId ? '新建变更草稿' : '新建资产草稿' }}</h1><p>{{ name || '填写资产信息与出向关系。' }}</p></div><div v-if="!locked && !loaded.busy.value && !loaded.error.value" class="button-row"><button class="button" :disabled="busy" @click="validate"><CheckCircle2 :size="16" />校验</button><button class="button" :disabled="busy || !!conflict" @click="save()"><Save :size="16" />{{ busy ? '处理中…' : '保存草稿' }}</button><button class="button primary" :disabled="busy || !!conflict" @click="openSubmit"><Send :size="16" />{{ change ? '重新提交评审' : '提交评审' }}</button></div></header>
  <ResourceState :busy="loaded.busy.value" :error="loaded.error.value" @retry="loadDraft">
    <div class="draft-toolbar panel"><span>机构 <strong>{{ user?.orgId || '—' }}</strong></span><span>参考基线 <RouterLink v-if="draft?.baseBaselineId" class="link" :to="{ path: '/governance', query: { tab: 'baselines', baseline: String(draft.baseBaselineId) } }">{{ draft.baseBaselineId }}</RouterLink><strong v-else>{{ original ? `资产版本 ${original.version}` : '保存时锁定' }}</strong></span><span>修订 <strong>{{ draft?.revision ?? '—' }}</strong></span><span><Status :value="dirty ? '未保存' : draft?.status || 'DRAFT'" /></span><span v-if="draft?.updatedAt">保存于 {{ time(draft.updatedAt) }}</span></div>
    <p v-if="failure && !submitOpen" class="feedback danger" role="alert">{{ failure }}</p><p v-if="checking" class="feedback success" role="status">基础字段与关系数量校验通过。正式规则在提交时由服务端执行。</p><p v-if="feedback" class="feedback success" role="status">{{ feedback }}</p>
    <div v-if="needsRebase" class="feedback warning"><span>参考基线已经变化。更新后请核对当前版本与草稿的差异。</span><button class="button" :disabled="busy || !!conflict" @click="save(true)">更新参考基线</button></div>
    <div v-if="conflictLoading" class="feedback info" role="status">正在读取最新修订…</div>
    <section v-if="conflict" class="panel conflict-panel"><div class="panel-heading"><div><h2>修订冲突</h2><p>本地修订 {{ draft?.revision }} · 服务端修订 {{ conflict.revision }}</p></div></div><div class="table-scroll"><table><thead><tr><th>字段</th><th>本地</th><th>服务端</th></tr></thead><tbody><tr v-for="row in serverDelta" :key="row.key"><td>{{ labels[row.key] || row.key }}</td><td>{{ text(row.before) }}</td><td>{{ text(row.after) }}</td></tr></tbody></table></div><div class="dialog-actions"><button class="button" @click="resolveConflict(false)">使用服务端版本</button><button v-if="['DRAFT', 'EDITABLE', 'RETURNED'].includes(conflict.status)" class="button primary" @click="resolveConflict(true)">在新修订上保留本地修改</button></div></section>
    <div class="draft-grid"><section class="panel"><div class="panel-heading"><h2>资产属性</h2><RouterLink v-if="change" class="link" :to="{ path: '/governance', query: { change: change.id } }">查看关联工单</RouterLink></div><form class="detail-body" @submit.prevent="save()"><div class="form-grid"><label class="field"><span>架构域</span><select v-model="domain" :disabled="!!draft || !!assetId || busy" @change="changeDomain"><option v-for="entry in domainKeys" :key="entry" :value="entry">{{ domainLabels[entry] }}</option></select></label><label class="field"><span>资产类型</span><select v-model="type" :disabled="!!draft || !!assetId || busy"><option v-for="entry in types" :key="entry" :value="entry">{{ label(entry) }}</option></select></label><label class="field"><span>资产编码</span><input v-model="code" maxlength="64" required :disabled="!!draft || !!assetId || busy"></label><label class="field"><span>名称</span><input v-model="name" maxlength="200" required :disabled="locked || busy"></label></div><FieldEditor v-model="attributes" :fields="knownFields" :suggestions="parentOptions" :disabled="locked || busy" /></form></section>
    <section class="panel"><div class="panel-heading"><div><h2>出向关系</h2><p>关系从当前资产指向目标资产。</p></div><GitBranch :size="18" class="muted" /></div><div class="detail-body">
      <form v-if="!locked" class="relation-form" @submit.prevent="addRelation"><label class="field"><span>搜索目标资产</span><input v-model="targetSearch" placeholder="输入名称或编码搜索，分页加载" /></label><label class="field"><span>目标资产</span><select v-model="relationTarget" :disabled="busy || !targets.length" required><option value="">{{ targetLoading ? '加载中…' : targets.length ? '选择已生效资产' : '没有匹配资产' }}</option><option v-for="item in targets" :key="item.id" :value="String(item.id)">{{ item.name }} · {{ item.code }}</option></select></label><label class="field"><span>关系类型</span><select v-model="relationType" :disabled="busy"><option v-for="item in relationTypes" :key="item" :value="item">{{ label(item) }}</option></select></label><button class="button" :disabled="!relationTarget || busy"><Plus :size="16" />添加关系</button></form>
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
    <form @submit.prevent="submit"><p v-if="failure" class="feedback danger" role="alert">{{ failure }}</p><label class="field"><span>变更原因</span><textarea v-model="reason" maxlength="2000" required rows="3" placeholder="描述变更目的、影响和实施依据"></textarea></label><label class="checkbox"><input v-model="projectChange" type="checkbox" :disabled="!!projectIdInRoute">属于项目实施变更</label>
    <div v-if="projectChange" class="project-picker"><ResourceState :busy="projects.busy.value" :error="projects.error.value" @retry="loadProjects"><label class="field"><span>关联项目</span><select v-model="project" required><option value="">选择项目</option><option v-for="item in eligibleProjects" :key="item.id" :value="String(item.id)">{{ item.code }} · {{ item.name }}</option></select><small v-if="!eligibleProjects.length" class="muted">没有处于实施阶段的可用项目。</small></label></ResourceState></div>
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
