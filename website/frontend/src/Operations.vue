<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Plus, RefreshCw, Search } from 'lucide-vue-next'
import { api, errorText, getList, isData, sameId, segment, type Data, type RecordRow } from './api'
import { fieldLabels, operations, type Collection } from './fields'
import { label, matches, time, useResource } from './ui'
import ResourceState from './ResourceState.vue'
import FieldEditor from './FieldEditor.vue'
import RecordData from './RecordData.vue'
import Status from './Status.vue'

const props = defineProps<{ collection: Collection; context?: Data }>()
const spec = computed(() => operations[props.collection])
const endpoint = computed(() => props.collection === 'projects' ? '/projects' : `/operations/${props.collection}`)
const { data: rows, busy, error, load } = useResource<RecordRow[]>([])
const detail = useResource<RecordRow | null>(null)
const catalog = ref<unknown>()
const search = ref('')
const statusFilter = ref('')
const open = ref(false)
const mode = ref<'create' | 'view' | 'edit'>('view')
const current = ref<RecordRow | null>(null)
const code = ref(''), name = ref(''), description = ref('')
const values = ref<Data>({})
const action = ref(''), comment = ref(''), evidence = ref('')
const saving = ref(false), failure = ref(''), message = ref('')
const statuses = computed(() => [...new Set(rows.value.map(row => row.status).filter(Boolean))])
const shown = computed(() => rows.value.filter(row => (!statusFilter.value || row.status === statusFilter.value) && Object.entries(props.context ?? {}).every(([key, value]) => sameId(row.data?.[key], value)) && matches([row.code, row.name, row.description, row.data], search.value)))
const actionLabels: Record<string, string> = { SUBMIT: '提交', APPROVE: '通过', RETURN: '退回', PUBLISH: '发布', RUN: '执行', RETRY: '重试', ENABLE: '启用', DISABLE: '停用', ARCHIVE: '归档', CLOSE: '关闭', RESOLVE: '处理完成', REOPEN: '重开', ASSIGN: '派发', START: '开始', VERIFY: '复核通过', REMEDIATE: '开始整改', COMPLETE: '完成', REVIEW: '复核', CANCEL: '取消', ACTIVATE: '启用', DEACTIVATE: '停用' }
const availableActions = computed(() => {
  const container = isData(catalog.value) ? catalog.value.collections ?? catalog.value.items ?? catalog.value : catalog.value
  const definition = Array.isArray(container) ? container.find(item => isData(item) && [item.collection, item.key, item.id, item.code].includes(props.collection)) : isData(container) ? container[props.collection] : undefined
  const definitions = current.value?.allowedActions ?? (isData(definition) ? definition.actions : undefined)
  if (!Array.isArray(definitions)) return []
  return definitions.flatMap(item => {
    if (typeof item === 'string') return [{ value: item, label: actionLabels[item] || item }]
    if (!isData(item)) return []
    const key = item.action ?? item.code ?? item.value ?? item.key
    return typeof key === 'string' ? [{ value: key, label: String(item.label ?? actionLabels[key] ?? key) }] : []
  })
})
const reload = () => load(() => getList<RecordRow>(endpoint.value))
watch(() => props.collection, () => { search.value = ''; statusFilter.value = ''; open.value = false; message.value = ''; void reload() }, { immediate: true })
api('/operations/catalog').then(value => { catalog.value = value }).catch(() => { catalog.value = undefined })
function populate(row: RecordRow | null) {
  code.value = row?.code || ''; name.value = row?.name || ''; description.value = row?.description || ''
  values.value = { ...props.context, ...row?.data }; failure.value = ''; action.value = ''; comment.value = ''; evidence.value = ''
}
function create() { current.value = null; mode.value = 'create'; populate(null); open.value = true }
async function view(row: RecordRow) {
  current.value = row; mode.value = 'view'; failure.value = ''; open.value = true
  await detail.load(() => api<RecordRow>(`${endpoint.value}/${segment(row.id)}`))
  if (detail.data.value && sameId(detail.data.value.id, row.id) && sameId(current.value?.id, row.id)) { current.value = detail.data.value; populate(current.value) }
}
function edit() { populate(current.value); mode.value = 'edit' }
async function save() {
  if (saving.value) return
  if (!name.value.trim() || !code.value.trim()) { failure.value = '请填写记录编码和名称。'; return }
  saving.value = true; failure.value = ''; message.value = ''
  try {
    const editing = mode.value === 'edit' && current.value
    const body = { code: code.value.trim(), name: name.value.trim(), description: description.value.trim(), data: values.value, ...(editing && { revision: editing.revision }) }
    const result = await api<RecordRow>(editing ? `${endpoint.value}/${segment(editing.id)}` : endpoint.value, { method: editing ? 'PATCH' : 'POST', body, revision: editing ? editing.revision : undefined })
    message.value = editing ? '记录已保存。' : '记录已创建。'; open.value = false; await reload()
    if (result?.id != null) current.value = result
  } catch (err) { failure.value = errorText(err) }
  finally { saving.value = false }
}
async function act() {
  if (!current.value || !action.value || saving.value) return
  if (['RETURN', 'CANCEL', 'REOPEN'].includes(action.value) && !comment.value.trim()) { failure.value = '请填写操作意见。'; return }
  saving.value = true; failure.value = ''; message.value = ''
  const existing = current.value
  try {
    await api(`${endpoint.value}/${segment(existing.id)}/actions`, { method: 'POST', body: { action: action.value, comment: comment.value.trim(), evidence: evidence.value.trim() || undefined, revision: existing.revision }, revision: existing.revision })
    message.value = '操作已完成，记录已刷新。'; await Promise.all([reload(), view(existing)])
  } catch (err) { failure.value = errorText(err) }
  finally { saving.value = false }
}
</script>

<template>
  <section class="panel">
    <div class="panel-heading"><div><h2>{{ spec.title }}</h2><p>查看和维护{{ spec.title }}记录</p></div><button class="button primary" @click="create"><Plus :size="16" />新增记录</button></div>
    <p v-if="message" class="feedback success panel-feedback" role="status">{{ message }}</p>
    <div class="filter" aria-label="记录筛选"><div class="search"><Search :size="16" /><input v-model="search" aria-label="搜索记录" placeholder="搜索编码、名称或字段"></div><select v-model="statusFilter" aria-label="记录状态"><option value="">全部状态</option><option v-for="s in statuses" :key="s" :value="s">{{ label(s) }}</option></select><button class="button icon-button" aria-label="刷新记录" :disabled="busy" @click="reload"><RefreshCw :size="16" /></button></div>
    <ResourceState :busy="busy" :error="error" :empty="!shown.length" :message="search || statusFilter ? '没有符合筛选条件的记录' : `暂无${spec.title}记录`" @retry="reload">
      <template #empty><button v-if="search || statusFilter" class="button" @click="search = ''; statusFilter = ''">清除筛选</button><button v-else class="button" @click="create">新增记录</button></template>
      <div class="table-scroll"><table><thead><tr><th>名称 / 编码</th><th>状态</th><th>更新时间</th><th>修订</th><th>操作</th></tr></thead><tbody><tr v-for="row in shown" :key="row.id"><td><button class="link row-name" @click="view(row)">{{ row.name || row.code || row.id }}</button><small>{{ row.code }}</small></td><td><Status :value="row.status" /></td><td>{{ time(row.updatedAt) }}</td><td>{{ row.revision ?? '—' }}</td><td><button class="link" @click="view(row)">查看</button></td></tr></tbody></table></div>
    </ResourceState>
  </section>
  <el-dialog v-model="open" :title="mode === 'create' ? `新增${spec.title}` : mode === 'edit' ? `编辑${spec.title}` : current?.name || spec.title" class="workspace-dialog" :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
    <p v-if="failure" class="feedback danger" role="alert">{{ failure }}</p>
    <form v-if="mode !== 'view'" @submit.prevent="save">
      <div class="form-grid"><label class="field"><span>记录编码</span><input v-model="code" :disabled="mode === 'edit'" required></label><label class="field"><span>记录名称</span><input v-model="name" required></label><label class="field span-all"><span>说明</span><textarea v-model="description" rows="2"></textarea></label></div>
      <FieldEditor v-model="values" :fields="spec.fields" :disabled="saving" />
      <div class="dialog-actions"><button type="button" class="button" :disabled="saving" @click="current ? mode = 'view' : open = false">取消</button><button class="button primary" :disabled="saving">{{ saving ? '保存中…' : '保存记录' }}</button></div>
    </form>
    <ResourceState v-else :busy="detail.busy.value" :error="detail.error.value" @retry="current && view(current)">
      <template v-if="current"><div class="detail-meta"><Status :value="current.status" /><span>{{ current.code }}</span><span>修订 {{ current.revision ?? '—' }}</span><span>更新于 {{ time(current.updatedAt) }}</span></div><p v-if="current.description">{{ current.description }}</p><RecordData :value="current.data" :fields="fieldLabels(spec.fields)" /><div class="dialog-actions"><button class="button" :disabled="saving" @click="edit">编辑记录</button></div>
      <form v-if="availableActions.length" class="action-form" @submit.prevent="act"><h3>流程操作</h3><div class="form-grid"><label class="field"><span>操作</span><select v-model="action" required><option value="">选择操作</option><option v-for="item in availableActions" :key="item.value" :value="item.value">{{ item.label }}</option></select></label><label class="field"><span>证据引用</span><input v-model="evidence"></label><label class="field span-all"><span>操作意见</span><textarea v-model="comment" rows="2"></textarea></label></div><button class="button primary" :disabled="saving || !action">{{ saving ? '处理中…' : '确认操作' }}</button></form>
      </template>
    </ResourceState>
  </el-dialog>
</template>
