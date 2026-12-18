<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Plus, RefreshCw, Search } from 'lucide-vue-next'
import { api, errorText, getList, sameId, segment, user, type Asset, type Data, type RecordRow } from './api'
import { actionLabels, catalogFields, fieldLabels, gateMaterials, needsComment, operations, payload, type Collection, type Definition } from './fields'
import { label, matches, time, useResource } from './ui'
import ResourceState from './ResourceState.vue'
import FieldEditor from './FieldEditor.vue'
import RecordData from './RecordData.vue'
import Status from './Status.vue'

const props = defineProps<{ collection: Collection; context?: Data; editorOnly?: boolean }>()
const emit = defineEmits<{ changed: [row: RecordRow] }>()
const spec = computed(() => operations[props.collection])
const endpoint = computed(() => props.collection === 'projects' ? '/projects' : `/operations/${props.collection}`)
const { data: rows, busy, error, load } = useResource<RecordRow[]>([])
const detail = useResource<RecordRow | null>(null)
const jobs = useResource<RecordRow[]>([])
function loadJobs(row: RecordRow) {
  return jobs.load(() => getList(`/operations/report-schedules/${segment(row.id)}/jobs`))
}
const catalog = useResource<Definition[]>([])
const projectFields = ['sourceSystem', 'sourceId', 'department', 'businessDomain', 'objective', 'plannedStart', 'plannedEnd']
const definition = computed<Definition | undefined>(() => props.collection === 'projects' ? {
  collection: 'projects', writeRoles: ['ADMIN', 'DESIGNER'], editableStatuses: ['DRAFT'], actions: [],
  fields: projectFields.map(name => ({ name, type: name.startsWith('source') ? 'REFERENCE' : name.startsWith('planned') ? 'DATE' : 'TEXT', required: false, values: [] })),
} : catalog.data.value.find(item => item.collection === props.collection))
const role = computed(() => user.value?.role || '')
const canWrite = computed(() => definition.value?.writeRoles.includes(role.value))
const search = ref(''), statusFilter = ref(''), open = ref(false)
const mode = ref<'create' | 'view' | 'edit'>('view')
const current = ref<RecordRow | null>(null)
const code = ref(''), name = ref(''), description = ref('')
const values = ref<Data>({}), evidence = ref<Data>({})
const action = ref(''), comment = ref('')
const saving = ref(false), failure = ref(''), message = ref('')
const statuses = computed(() => [...new Set(rows.value.map(row => row.status).filter(Boolean))])
const shown = computed(() => rows.value.filter(row => (!statusFilter.value || row.status === statusFilter.value) && Object.entries(props.context ?? {}).every(([key, value]) => sameId(row.data?.[key], value)) && matches([row.code, row.name, row.description, row.data], search.value)))
const editable = computed(() => canWrite.value && definition.value?.editableStatuses.includes(current.value?.status || ''))
const schema = computed(() => definition.value?.fields || [])
const fields = computed(() => catalogFields(schema.value, values.value, mode.value === 'edit').map(field => ({ ...field, readonly: field.readonly || props.context?.[field.key] != null })))
const availableActions = computed(() => definition.value?.actions.filter(item => item.roles.includes(role.value) && item.from.includes(current.value?.status || '')) || [])
const selected = computed(() => availableActions.value.find(item => item.action === action.value))
const loadCatalog = () => catalog.load(() => getList('/operations/catalog'))
const reload = async () => {
  if (props.editorOnly) return
  await Promise.all([load(() => getList<RecordRow>(endpoint.value)), !definition.value && loadCatalog()])
}
watch(() => props.collection, () => { search.value = ''; statusFilter.value = ''; open.value = false; message.value = ''; void reload() }, { immediate: true })
watch(action, () => { evidence.value = {}; failure.value = '' })
const suggestions = ref<Record<string, Record<string, string>>>({})
const sources: Record<string, string> = { projectId: '/projects', baselineIds: '/governance/baselines', templateId: '/operations/business-templates', riskId: '/operations/risks' }
watch([open, mode], async (_, __, onCleanup) => {
  if (!open.value || mode.value === 'view') return
  suggestions.value = {}
  let stale = false
  onCleanup(() => { stale = true })
  const paths = new Map<string, Promise<RecordRow[]>>()
  for (const field of schema.value) {
    const path = sources[field.name] || (field.type === 'ID' ? '/modeling/assets?projection=labels' : '')
    if (!path || props.context?.[field.name] != null) continue
    if (!paths.has(path)) paths.set(path, getList<RecordRow>(path).catch(() => []))
    const items = await paths.get(path)
    if (stale) return
    suggestions.value[field.name] = Object.fromEntries((items || []).map(item => [item.id, `${item.code} · ${item.name} · ${label(item.status)}`]))
  }
}, { flush: 'sync' })
watch(() => [open.value, mode.value, values.value.baselineIds] as const, async ([visible, state, ids], _, onCleanup) => {
  if (props.collection !== 'project-closeouts' || !visible || state === 'view') return
  let stale = false
  onCleanup(() => { stale = true })
  suggestions.value.assetVersionIds = {}
  if (!Array.isArray(ids) || ids.length > 100) return
  const versions = new Map<string, string>()
  for (const id of new Set(ids)) {
    if (!/^[a-f0-9-]{36}$/i.test(id)) continue
    const baseline = await api<{ assets: Asset[] }>(`/governance/baselines/${segment(id)}`).catch(() => null)
    if (stale) return
    for (const asset of baseline?.assets || []) versions.set(`${asset.id}:${asset.version}`, `${asset.code} · ${asset.name} · v${asset.version}`)
  }
  suggestions.value.assetVersionIds = Object.fromEntries(versions)
})
function populate(row: RecordRow | null) {
  code.value = row?.code || ''; name.value = row?.name || ''; description.value = row?.description || ''
  values.value = { ...props.context, ...row?.data }; failure.value = ''; action.value = ''; comment.value = ''; evidence.value = {}
}
function create() { current.value = null; mode.value = 'create'; populate(null); open.value = true }
async function view(row: RecordRow) {
  current.value = row; mode.value = 'view'; failure.value = ''; open.value = true
  if (props.collection === 'report-schedules') void loadJobs(row)
  await detail.load(() => api<RecordRow>(`${endpoint.value}/${segment(row.id)}`))
  if (detail.data.value && sameId(detail.data.value.id, row.id) && sameId(current.value?.id, row.id)) { current.value = detail.data.value; populate(current.value) }
}
function edit(row: RecordRow) { current.value = row; populate(row); mode.value = 'edit'; open.value = true }
defineExpose({ create, edit })
function formData(before?: Data) {
  const data = payload(schema.value, values.value, before)
  if (data.plannedStart && data.plannedEnd && data.plannedStart > data.plannedEnd) throw new Error('计划完成日期不能早于开始日期。')
  if (!!data.sourceSystem !== !!data.sourceId || String(data.sourceSystem || '').length > 64) throw new Error('来源系统和来源标识需同时填写，系统名最多 64 个字符。')
  if (props.collection === 'tech-costs') {
    if (String(data.periodStart) > String(data.periodEnd)) throw new Error('期间结束日期不能早于开始日期。')
    const currency = String(data.currency).toUpperCase()
    if (!/^[A-Z]{3}$/.test(currency)) throw new Error('请使用三位 ISO 币种代码。')
    data.currency = currency
    const digits = new Intl.NumberFormat('en', { style: 'currency', currency }).resolvedOptions().maximumFractionDigits ?? 2
    if (Number(Number(data.amount).toFixed(digits)) !== data.amount) throw new Error(`${currency} 金额最多保留 ${digits} 位小数。`)
  }
  if (props.collection === 'compliance-runs' && (!!data.projectId !== (data.scope === 'PROJECT') || !!data.domain !== (data.scope === 'DOMAIN'))) throw new Error('项目范围仅填写关联项目，领域范围仅填写架构域，机构范围两项均留空。')
  if (props.collection === 'cross-border' && String(data.sourceRegion).toLowerCase() === String(data.destinationRegion).toLowerCase()) throw new Error('源区域和目标区域不能相同。')
  if (data.assetId && data.assetId === data.replacementAssetId) throw new Error('请选择不同的替代资产。')
  return data
}
async function save() {
  if (saving.value || !canWrite.value) return
  if (!name.value.trim() || !code.value.trim()) { failure.value = '请填写记录编码和名称。'; return }
  saving.value = true; failure.value = ''; message.value = ''
  try {
    const editing = mode.value === 'edit' ? current.value : null
    const body = { code: code.value.trim(), name: name.value.trim(), description: description.value.trim(), data: formData(editing?.data), revision: editing?.revision }
    const result = await api<RecordRow>(editing ? `${endpoint.value}/${segment(editing.id)}` : endpoint.value, { method: editing ? 'PATCH' : 'POST', body, revision: editing?.revision })
    message.value = editing ? '记录已保存。' : '记录已创建。'; open.value = false; emit('changed', result); await reload()
  } catch (err) { failure.value = errorText(err) }
  finally { saving.value = false }
}
async function act() {
  if (!current.value || !selected.value || saving.value) return
  if (needsComment(action.value) && !comment.value.trim()) { failure.value = '请填写操作意见。'; return }
  saving.value = true; failure.value = ''; message.value = ''
  const existing = current.value
  try {
    const data = existing.data || {}
    if (['submit', 'approve', 'queue'].includes(action.value) && data.expiresAt && Date.parse(String(data.expiresAt)) <= Date.now()) throw new Error('记录已过期，请先更新到期时间。')
    if (['submit', 'approve'].includes(action.value) && gateMaterials(data.gateType).some(key => !data[key] || (Array.isArray(data[key]) && !data[key].length))) throw new Error('请先补齐门禁材料。')
    const body = { action: action.value, comment: comment.value.trim(), evidence: payload(selected.value.evidence, evidence.value), revision: existing.revision }
    const result = await api<RecordRow>(`${endpoint.value}/${segment(existing.id)}/actions`, { method: 'POST', body, revision: existing.revision })
    current.value = result; populate(result); emit('changed', result); message.value = '操作已完成，记录已刷新。'; await reload()
  } catch (err) { failure.value = errorText(err) }
  finally { saving.value = false }
}
</script>

<template>
  <section v-if="!editorOnly" class="panel">
    <div class="panel-heading"><div><h2>{{ spec.title }}</h2><p>{{ context?.projectId ? `当前项目 ${context.projectId}` : `查看和维护${spec.title}记录` }}</p></div><button v-if="canWrite" class="button primary" @click="create"><Plus :size="16" />新增记录</button></div>
    <p v-if="message" class="feedback success panel-feedback" role="status">{{ message }}</p>
    <div class="filter" aria-label="记录筛选"><div class="search"><Search :size="16" /><input v-model="search" aria-label="搜索记录" placeholder="搜索编码、名称或字段"></div><select v-model="statusFilter" aria-label="记录状态"><option value="">全部状态</option><option v-for="s in statuses" :key="s" :value="s">{{ label(s) }}</option></select><button class="button icon-button" aria-label="刷新记录" :disabled="busy" @click="reload"><RefreshCw :size="16" /></button></div>
    <ResourceState :busy="busy || catalog.busy.value" :error="error || catalog.error.value || (!definition && !catalog.busy.value ? '未找到表单定义' : '')" :empty="!shown.length" :message="search || statusFilter ? '没有符合筛选条件的记录' : `暂无${spec.title}记录`" @retry="reload">
      <template #empty><button v-if="search || statusFilter" class="button" @click="search = ''; statusFilter = ''">清除筛选</button><button v-else-if="canWrite" class="button" @click="create">新增记录</button></template>
      <div class="table-scroll"><table><thead><tr><th>名称 / 编码</th><th>状态</th><th>更新时间</th><th>修订</th><th>操作</th></tr></thead><tbody><tr v-for="row in shown" :key="row.id"><td><button class="link row-name" @click="view(row)">{{ row.name || row.code || row.id }}</button><small>{{ row.code }}</small></td><td><Status :value="row.status" /></td><td>{{ time(row.updatedAt) }}</td><td>{{ row.revision ?? '—' }}</td><td><button class="link" @click="view(row)">查看</button></td></tr></tbody></table></div>
    </ResourceState>
  </section>
  <el-dialog v-model="open" :title="mode === 'create' ? `新增${spec.title}` : mode === 'edit' ? `编辑${spec.title}` : current?.name || spec.title" class="workspace-dialog" :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
    <p v-if="failure" class="feedback danger" role="alert">{{ failure }}</p>
    <p v-if="collection === 'project-gates'" class="muted">提交和审批时门禁须在有效期内。立项预审需方案和附件版本，上线预检需包含当前发布基线、部署范围及三份文档。</p>
    <p v-if="collection === 'project-closeouts'" class="muted">请先选择基线，再从该基线追加交付资产版本。项目上线后可提交并审批。</p>
    <form v-if="mode !== 'view'" @submit.prevent="save">
      <div class="form-grid"><label class="field"><span>记录编码</span><input v-model="code" :disabled="mode === 'edit'" required maxlength="64" pattern="[a-zA-Z0-9][a-zA-Z0-9._\-]{0,63}" title="以英文字母或数字开头，可包含点、下划线和连字符"></label><label class="field"><span>记录名称</span><input v-model="name" required maxlength="200"></label><label class="field span-all"><span>说明</span><textarea v-model="description" maxlength="4000" rows="2"></textarea></label></div>
      <FieldEditor v-model="values" :fields="fields" :suggestions="suggestions" :disabled="saving" />
      <div class="dialog-actions"><button type="button" class="button" :disabled="saving" @click="current && !editorOnly ? mode = 'view' : open = false">取消</button><button class="button primary" :disabled="saving">{{ saving ? '保存中…' : '保存记录' }}</button></div>
    </form>
    <ResourceState v-else :busy="detail.busy.value" :error="detail.error.value" @retry="current && view(current)">
      <template v-if="current">
        <div class="detail-meta"><Status :value="current.status" /><span>{{ current.code }}</span><span>修订 {{ current.revision ?? '—' }}</span><span>更新于 {{ time(current.updatedAt) }}</span></div>
        <p v-if="current.description">{{ current.description }}</p><RecordData :value="current.data" :fields="fieldLabels(fields)" />
        <template v-if="collection === 'report-schedules'">
          <div class="panel-heading"><h3>最近 100 条调度记录</h3><button class="button" :disabled="jobs.busy.value" @click="loadJobs(current)">刷新记录</button></div>
          <ResourceState :busy="jobs.busy.value" :error="jobs.error.value" :empty="!jobs.data.value.length" message="暂无调度记录" @retry="loadJobs(current)">
            <div class="table-scroll"><table><thead><tr><th>计划时间</th><th>触发方式</th><th>状态</th><th>入队时间</th></tr></thead>
              <tbody><tr v-for="job in jobs.data.value" :key="job.id"><td>{{ time(job.scheduledFor) }}</td><td>{{ label(job.triggerType) }}</td><td><Status :value="job.status" /></td><td>{{ time(job.createdAt) }}</td></tr></tbody>
            </table></div>
          </ResourceState>
        </template>
        <div v-if="editable" class="dialog-actions"><button class="button" :disabled="saving" @click="edit(current)">编辑记录</button></div>
        <form v-if="availableActions.length" class="action-form" @submit.prevent="act">
          <h3>流程操作</h3><label class="field"><span>操作</span><select v-model="action" required :disabled="saving"><option value="">选择操作</option><option v-for="item in availableActions" :key="item.action" :value="item.action">{{ actionLabels[item.action] || item.action }}</option></select></label>
          <FieldEditor v-if="selected?.evidence.length" :key="action" v-model="evidence" :fields="catalogFields(selected.evidence)" :disabled="saving" />
          <label class="field"><span>操作意见{{ needsComment(action) ? ' *' : '' }}</span><textarea v-model="comment" maxlength="2000" :required="needsComment(action)" rows="2"></textarea></label>
          <button class="button primary" :disabled="saving || !selected">{{ saving ? '处理中…' : '确认操作' }}</button>
        </form>
      </template>
    </ResourceState>
  </el-dialog>
</template>
