<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { CheckCircle2, Download, FileText, GitFork, KeyRound, Layers3, Plus, RefreshCw, Search, Upload, XCircle } from 'lucide-vue-next'
import { api, downloadAuthorized, errorText, segment, uploadErImport, user } from '../api'
import { label, text, time } from '../ui'
import Pagination from '../Pagination.vue'

type Row = Record<string, any>
const route = useRoute(), router = useRouter()
const tabs = [
  ['batches', 'ER导入批次'], ['diagrams', 'ER图纸台账'], ['attributes', '实体属性'], ['keys', '主外键'], ['relations', '关系约束'], ['mappings', '数据架构映射'],
] as const
const tab = computed(() => typeof route.query.tab === 'string' && tabs.some(item => item[0] === route.query.tab) ? String(route.query.tab) : 'batches')
const canEdit = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const canReview = computed(() => user.value?.role === 'REVIEWER')
const message = ref(''), error = ref(''), busy = ref('')

// ---- upload & batches
const uploadOpen = ref(false), uploadFiles = ref<File[]>([])
const uploadForm = ref({ sourceSet: '实体ER图', packageVersion: '', reason: '实体ER图增量导入' })
const batches = ref<Row[]>([]), activeBatch = ref<Row | null>(null)
const activeBatchId = ref(typeof route.query.batch === 'string' ? route.query.batch : '')
const issues = ref<Row[]>([]), candidates = ref<Row[]>([]), files = ref<Row[]>([]), reviews = ref<Row[]>([]), reconciliation = ref<Row | null>(null)
const batchTab = ref('issues'), issueRule = ref(''), candidateKind = ref(''), candidateKeyword = ref('')
const candPage = ref(1), candPageSize = ref(20), candTotal = ref(0), candLoading = ref(false), issuesLoading = ref(false)
let candidateTimer: number | undefined
let pollTimer: number | undefined

const groupedIssues = computed(() => {
  const map = new Map<string, { ruleCode: string; severity: string; count: number; open: number; sample: Row; items: Row[]; recommendedAction: string }>()
  for (const issue of issues.value) {
    if (issueRule.value && issue.ruleCode !== issueRule.value) continue
    const key = issue.ruleCode || 'UNKNOWN'
    if (!map.has(key)) map.set(key, { ruleCode: key, severity: issue.severity, count: 0, open: 0, sample: issue, items: [], recommendedAction: issue.detail?.recommendedAction || 'ACCEPT' })
    const group = map.get(key)!
    group.count++; if (issue.state === 'OPEN') group.open++
    group.items.push(issue)
  }
  return [...map.values()].sort((a, b) => b.count - a.count)
})
const filteredCandidates = computed(() => candidates.value.filter(row => (!candidateKind.value || row.kind === candidateKind.value) &&
  (!candidateKeyword.value || [row.name, row.stableKey, row.targetId].some(value => String(value || '').toLowerCase().includes(candidateKeyword.value.toLowerCase())))))
const candidateKinds = computed(() => [...new Set(candidates.value.map(row => String(row.kind)))])
const openIssues = computed(() => issues.value.filter(issue => issue.state === 'OPEN'))
const batchStats = computed(() => (activeBatch.value?.stats || {}) as Row)

function syncQuery(patch: Row) { void router.replace({ query: { ...route.query, ...patch } }) }
function setTab(value: string) { syncQuery({ tab: value }); error.value = ''; message.value = '' }
function pickFiles(event: Event) { uploadFiles.value = [...((event.target as HTMLInputElement).files || [])] }
async function submitUpload() {
  if (!uploadFiles.value.length) { error.value = '请选择 .drawio、.zip 或 .7z 文件。'; return }
  busy.value = 'upload'; error.value = ''; message.value = '正在上传并创建解析任务…'
  try {
    const result = await uploadErImport(uploadFiles.value, uploadForm.value)
    uploadOpen.value = false; uploadFiles.value = []
    activeBatchId.value = String(result.id); syncQuery({ tab: 'batches', batch: String(result.id) })
    message.value = '已创建ER图导入批次，后台正在解析与匹配。'
    await refreshBatch()
    startPolling()
  } catch (failure) { error.value = errorText(failure); message.value = '' } finally { busy.value = '' }
}
async function loadBatches() {
  try { batches.value = await api<Row[]>('/er/imports?limit=100') } catch (failure) { error.value = errorText(failure); return }
  if (!activeBatchId.value && batches.value.length) activeBatchId.value = String(batches.value[0].id)
  if (activeBatchId.value) await refreshBatch(true)
}
async function openBatch(id: string) {
  activeBatchId.value = id; syncQuery({ tab: 'batches', batch: id }); await refreshBatch(true)
  if (['PROCESSING', 'PARSING'].includes(activeBatch.value?.state || '')) startPolling()
}
async function refreshBatch(reset = false) {
  if (!activeBatchId.value) return
  try {
    activeBatch.value = await api<Row>(`/er/imports/${segment(activeBatchId.value)}`, { timeout: 120000 })
    if (reset) { issues.value = []; candidates.value = []; candPage.value = 1; candTotal.value = 0; candidateKind.value = ''; candidateKeyword.value = '' }
    const [fileRows, reviewRows, recon] = await Promise.all([
      api<Row[]>(`/er/imports/${segment(activeBatchId.value)}/files`, { timeout: 120000 }),
      api<Row[]>(`/er/imports/${segment(activeBatchId.value)}/reviews`, { timeout: 120000 }),
      api<Row>(`/er/imports/${segment(activeBatchId.value)}/reconciliation`, { timeout: 120000 }),
    ])
    files.value = fileRows; reviews.value = reviewRows; reconciliation.value = recon
    await loadBatchTab(batchTab.value)
    if (!['PROCESSING', 'PARSING'].includes(activeBatch.value?.state || '')) stopPolling()
  } catch (failure) { error.value = errorText(failure) }
}
async function loadIssues() {
  if (!activeBatchId.value || issuesLoading.value) return
  issuesLoading.value = true
  try {
    const rows = await api<Row[]>(`/er/imports/${segment(activeBatchId.value)}/issues`, { timeout: 120000 })
    await new Promise(resolve => requestAnimationFrame(() => resolve(null)))
    issues.value = rows
  } finally { issuesLoading.value = false }
}
async function loadCandidates() {
  if (!activeBatchId.value || candLoading.value) return
  candLoading.value = true
  try {
    const params = new URLSearchParams({ page: String(candPage.value), pageSize: String(candPageSize.value) })
    if (candidateKind.value) params.set('kind', candidateKind.value)
    if (candidateKeyword.value.trim()) params.set('keyword', candidateKeyword.value.trim())
    const result = await api<Row[] | { items: Row[]; total: number }>(`/er/imports/${segment(activeBatchId.value)}/candidates?${params}`, { timeout: 120000 })
    await new Promise(resolve => requestAnimationFrame(() => resolve(null)))
    if (Array.isArray(result)) { candidates.value = result; candTotal.value = result.length }
    else { candidates.value = result.items || []; candTotal.value = result.total || 0 }
  } finally { candLoading.value = false }
}
async function loadBatchTab(tab: string) {
  if (tab === 'issues') await loadIssues()
  else if (tab === 'candidates') await loadCandidates()
}
watch(batchTab, async tab => { if (!activeBatchId.value) return; try { await loadBatchTab(tab) } catch (failure) { error.value = errorText(failure) } })
watch([candidateKind, candPage, candPageSize], () => { if (batchTab.value === 'candidates') void loadCandidates() })
watch(candidateKeyword, () => { window.clearTimeout(candidateTimer); candidateTimer = window.setTimeout(() => { candPage.value = 1; if (batchTab.value === 'candidates') void loadCandidates() }, 250) })
function startPolling() {
  stopPolling()
  pollTimer = window.setInterval(async () => {
    if (!activeBatchId.value) return
    try {
      const current = await api<Row>(`/er/imports/${segment(activeBatchId.value)}/progress`)
      if (activeBatch.value) activeBatch.value = { ...activeBatch.value, ...current }
      if (['PROCESSING', 'PARSING'].includes(current.state)) return
      stopPolling(); await refreshBatch()
      if (current.state === 'NEEDS_DECISION') message.value = '解析完成，存在待人工裁决的数据质量问题。'
      else if (current.state === 'READY') message.value = '解析完成，可以提交评审。'
      else if (current.state === 'FAILED') error.value = current.errorMessage || '解析失败，请查看文件错误。'
    } catch { stopPolling() }
  }, 1000)
}
function stopPolling() { if (pollTimer) { window.clearInterval(pollTimer); pollTimer = undefined } }

async function resolveRule(group: { ruleCode: string; recommendedAction: string; items: Row[] }) {
  if (!activeBatchId.value) return
  busy.value = group.ruleCode; error.value = ''; message.value = ''
  const action = group.ruleCode === 'ER08' ? 'SKIP' : group.ruleCode === 'ER07' ? (group.recommendedAction === 'CREATE' ? 'CREATE' : 'CREATE') : 'ACCEPT'
  try {
    await api<Row>(`/er/imports/${segment(activeBatchId.value)}/decisions`, { method: 'POST', body: { ruleCode: group.ruleCode, action, reason: `按分组确认：${group.ruleCode}` }, timeout: 120000 })
    message.value = `已处理 ${group.items.filter(i => i.state === 'OPEN').length} 条 ${group.ruleCode} 问题。`
    await refreshBatch()
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = '' }
}
async function batchAction(action: string) {
  if (!activeBatchId.value) return
  busy.value = action; error.value = ''; message.value = ''
  try {
    await api<Row>(`/er/imports/${segment(activeBatchId.value)}/actions`, { method: 'POST', body: { action, reason: `批次操作：${action}` }, timeout: 600000 })
    message.value = action === 'SUBMIT' ? '已提交评审，请由独立评审人审批。' : action === 'RETRY' || action === 'REBASE' ? '已重新提交后台解析。' : `已执行：${label(action)}`
    await refreshBatch(); await loadBatchListOnly()
    if (action === 'RETRY' || action === 'REBASE') startPolling()
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = '' }
}
async function loadBatchListOnly() { try { batches.value = await api<Row[]>('/er/imports?limit=100') } catch { /* keep list */ } }
async function review(decision: string) {
  if (!activeBatchId.value) return
  busy.value = decision; error.value = ''; message.value = ''
  try {
    const result = await api<Row>(`/er/imports/${segment(activeBatchId.value)}/reviews`, { method: 'POST', body: { decision, digest: activeBatch.value?.snapshotDigest, comment: decision === 'APPROVE' ? 'ER图评审通过' : '请补充或核实后重新提交' }, timeout: 600000 })
    message.value = decision === 'APPROVE' ? (result.state === 'NO_CHANGE' ? '重复导入无有效变化，未生成新基线。' : '评审通过，ER数据已发布到新架构基线。') : '已退回提交人修改。'
    await refreshBatch(); await loadBatchListOnly()
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = '' }
}
async function downloadFile(file: Row) {
  try { await downloadAuthorized(`/er/imports/${segment(activeBatchId.value)}/files/${segment(file.id)}/download`, file.fileName) }
  catch (failure) { error.value = errorText(failure) }
}
function stateClass(state: string) { return /PUBLISHED|READY|ACCEPTED|NO_CHANGE|CONFIRMED/.test(state) ? 'chip-success' : /NEEDS|REVIEW|RETURN|CONFLICT|PENDING/.test(state) ? 'chip-warning' : /FAIL|ERROR|SKIP|CANCEL/.test(state) ? 'chip-danger' : 'chip-neutral' }

// ---- diagrams & metadata lists
const page = ref(1), pageSize = ref(50), total = ref(0), keyword = ref(''), entityFilter = ref('')
const listRows = ref<Row[]>([]), listBusy = ref(false), listError = ref('')
const selectedBatchForMapping = ref('')
const mappingForm = ref({ fromKind: 'ENTITY', fromId: '', fromName: '', toKind: 'DATA_MODEL', toId: '', toName: '', mappingType: 'MAPS_TO', note: '' })
const dataAssets = ref<Row[]>([]), businessEntities = ref<Row[]>([])

async function loadList() {
  if (tab.value === 'batches') return
  listBusy.value = true; listError.value = ''
  try {
    const params = new URLSearchParams({ page: String(page.value), pageSize: String(pageSize.value) })
    if (keyword.value.trim()) params.set('keyword', keyword.value.trim())
    if (entityFilter.value.trim()) params.set('entityId', entityFilter.value.trim())
    let path = ''
    if (tab.value === 'diagrams') path = `/er/diagrams?${params}`
    else if (tab.value === 'attributes') path = `/er/attributes?${params}`
    else if (tab.value === 'keys') path = `/er/keys?${params}`
    else if (tab.value === 'relations') path = `/er/relations?${params}`
    else if (tab.value === 'mappings') path = `/er/mappings?${params}`
    const result = await api<{ items: Row[]; total: number }>(path, { timeout: 120000 })
    listRows.value = result.items || []; total.value = result.total || 0
  } catch (failure) { listError.value = errorText(failure) } finally { listBusy.value = false }
}
function reloadList() { page.value = 1; void loadList() }
watch([tab, page, pageSize], () => { error.value = ''; message.value = ''; void loadList() })
watch(keyword, () => { window.clearTimeout((window as any).__erListTimer); (window as any).__erListTimer = window.setTimeout(() => { page.value = 1; void loadList() }, 250) })
watch(entityFilter, () => { window.clearTimeout((window as any).__erEntityTimer); (window as any).__erEntityTimer = window.setTimeout(() => { page.value = 1; void loadList() }, 250) })

async function initMappingOptions() {
  try {
    const [data, entities] = await Promise.all([
      api<{ items: Row[] }>('/modeling/assets?domain=DATA&pageSize=200'),
      api<{ items: Row[] }>('/modeling/assets?domain=BUSINESS&type=ENTITY&pageSize=200'),
    ])
    dataAssets.value = data.items || []; businessEntities.value = entities.items || []
  } catch { /* options are optional; manual ids remain usable */ }
}
async function createMapping() {
  if (!mappingForm.value.fromId.trim() || !mappingForm.value.toId.trim()) { error.value = '请选择或填写源实体和目标数据资产。'; return }
  busy.value = 'mapping'; error.value = ''
  try {
    const payload = {
      stableKey: `${mappingForm.value.fromKind}:${mappingForm.value.fromId.trim()}|${mappingForm.value.mappingType}|${mappingForm.value.toKind}:${mappingForm.value.toId.trim()}`,
      fromKind: mappingForm.value.fromKind, fromId: mappingForm.value.fromId.trim(), fromName: mappingForm.value.fromName,
      toKind: mappingForm.value.toKind, toId: mappingForm.value.toId.trim(), toName: mappingForm.value.toName,
      mappingType: mappingForm.value.mappingType, note: mappingForm.value.note, name: `${mappingForm.value.fromName || mappingForm.value.fromId} → ${mappingForm.value.toName || mappingForm.value.toId}`,
    }
    const draft = await api<Row>('/er/drafts', { method: 'POST', body: { kind: 'MAPPING', stableKey: payload.stableKey, name: payload.name, reason: '新增数据架构映射', payload } })
    message.value = `映射草稿已创建（批次 ${draft.id}），请提交评审后由评审人发布。`
    activeBatchId.value = String(draft.id); setTab('batches'); await loadBatches()
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = '' }
}
function pickFromEntity(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  mappingForm.value.fromId = id
  mappingForm.value.fromName = businessEntities.value.find(item => String(item.id) === id)?.name || ''
}
function pickToAsset(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  mappingForm.value.toId = id
  mappingForm.value.toName = dataAssets.value.find(item => String(item.id) === id)?.name || ''
}

onMounted(async () => {
  await loadBatches(); await loadList(); await initMappingOptions()
})
onBeforeUnmount(stopPolling)
</script>

<template>
  <header class="page-heading">
    <div><h1>ER图纸与实体模型</h1><p>增量导入 Draw.io ER 图，管理实体属性、主外键与关系约束，并与已有正式资产和统一架构基线关联。</p></div>
    <div class="button-row">
      <RouterLink v-if="tab !== 'batches' && tab !== 'mappings'" class="button" to="/business?tab=entity">返回实体建模</RouterLink>
      <RouterLink v-if="tab === 'batches'" class="button" to="/modeling?tab=803">返回批量操作</RouterLink>
      <button v-if="canEdit && tab === 'batches'" class="button primary" @click="uploadOpen = !uploadOpen"><Upload :size="16" />上传ER图</button>
      <button class="button icon-button" aria-label="刷新" :disabled="listBusy || Boolean(busy)" @click="tab === 'batches' ? loadBatches() : loadList()"><RefreshCw :size="16" /></button>
    </div>
  </header>
  <div class="tabs module-tabs" aria-label="ER模型功能"><button v-for="item in tabs" :key="item[0]" :aria-pressed="tab === item[0]" @click="setTab(item[0])">{{ item[1] }}</button></div>
  <p v-if="error" role="alert" class="inline-error">{{ error }}</p>
  <p v-if="message" role="status" class="notice">{{ message }}</p>

  <section v-if="tab === 'batches'" class="er-batches">
    <div v-if="uploadOpen && canEdit" class="panel">
      <div class="panel-heading"><div><h2>上传 ER 图资料</h2><p>支持单个或批量 .drawio、.xml，以及包含它们的 ZIP/7Z 压缩包。原始文件会持久留存并授权下载。</p></div></div>
      <div class="padded form-grid">
        <label class="field span-all"><span>选择文件</span><input type="file" multiple accept=".drawio,.xml,.zip,.7z" @change="pickFiles" /></label>
        <label class="field"><span>来源集合</span><input v-model="uploadForm.sourceSet" /></label>
        <label class="field"><span>资料版本</span><input v-model="uploadForm.packageVersion" placeholder="例如 V1.0" /></label>
        <label class="field span-all"><span>导入说明</span><input v-model="uploadForm.reason" /></label>
        <div class="span-all button-row"><button class="button primary" :disabled="busy === 'upload'" @click="submitUpload">{{ busy === 'upload' ? '上传中…' : '开始上传并解析' }}</button><span v-if="uploadFiles.length" class="muted">已选 {{ uploadFiles.length }} 个文件</span></div>
      </div>
    </div>
    <div class="er-batch-layout">
      <section class="panel er-batch-list">
        <div class="panel-heading"><div><h2>导入批次</h2><p>解析、裁决、提交与发布状态</p></div></div>
        <ul class="compact-list batch-list">
          <li v-for="batch in batches" :key="batch.id" :class="{ 'batch-active': batch.id === activeBatchId }">
            <button class="link batch-link" @click="openBatch(String(batch.id))"><strong>{{ batch.packageVersion || '未标注版本' }} · {{ batch.sourceSet }}</strong><small>{{ time(batch.createdAt) }} · {{ batch.cardCount }} 卡片 / {{ batch.fieldCount }} 字段 / {{ batch.edgeCount }} 连线</small></button>
            <span class="chip" :class="stateClass(batch.state)">{{ label(batch.state) }}</span>
          </li>
        </ul>
        <p v-if="!batches.length" class="muted padded">暂无ER图导入批次，点击右上角上传。</p>
      </section>
      <section v-if="activeBatch" class="panel er-batch-detail">
        <div class="panel-heading">
          <div><h2>批次 {{ activeBatch.id.slice(0, 8) }} · {{ label(activeBatch.state) }}</h2>
            <p>参考基线 {{ activeBatch.baseBaselineId || '无' }} → 发布基线 {{ activeBatch.publishedBaselineId || '未发布' }} · 修订 {{ activeBatch.revision }}</p></div>
          <div class="button-row">
            <button v-if="activeBatch.state === 'RETURNED' || activeBatch.state === 'CONFLICT'" class="button" :disabled="Boolean(busy)" @click="batchAction('RETRY')">重新匹配</button>
            <button v-if="canEdit && activeBatch.state === 'READY'" class="button primary" :disabled="Boolean(busy)" @click="batchAction('SUBMIT')">{{ busy === 'SUBMIT' ? '提交中…' : '提交评审' }}</button>
            <template v-if="canReview && activeBatch.state === 'IN_REVIEW'">
              <button class="button primary" :disabled="Boolean(busy)" @click="review('APPROVE')">{{ busy === 'APPROVE' ? '发布中…' : '评审通过并发布' }}</button>
              <button class="button danger" :disabled="Boolean(busy)" @click="review('RETURN')">退回</button>
            </template>
            <button v-if="canEdit && ['PROCESSING','PARSING'].includes(activeBatch.state)" class="button danger" :disabled="Boolean(busy)" @click="batchAction('CANCEL')">取消</button>
          </div>
        </div>
        <div class="er-metrics">
          <div><span>文件</span><strong>{{ activeBatch.fileCount }}</strong></div><div><span>页面</span><strong>{{ activeBatch.pageCount }}</strong></div>
          <div><span>实体卡片</span><strong>{{ activeBatch.cardCount }}</strong></div><div><span>字段行</span><strong>{{ activeBatch.fieldCount }}</strong></div>
          <div><span>图形连线</span><strong>{{ activeBatch.edgeCount }}</strong></div><div><span>未决问题</span><strong>{{ openIssues.length }}</strong></div>
        </div>
        <p v-if="activeBatch.errorMessage" class="inline-error padded">{{ activeBatch.errorMessage }}</p>
        <div class="tabs batch-tabs">
          <button v-for="item in [['issues','问题裁决'],['candidates','候选与差异'],['files','原始文件'],['reviews','评审记录'],['reconciliation','对账']]" :key="item[0]" :aria-pressed="batchTab === item[0]" @click="batchTab = item[0]">{{ item[1] }}<template v-if="item[0] === 'issues' && openIssues.length">（{{ openIssues.length }}）</template></button>
        </div>
        <div v-if="batchTab === 'issues'" class="padded issue-groups">
          <div class="filter-inline"><select v-model="issueRule" aria-label="规则筛选"><option value="">全部规则</option><option v-for="group in groupedIssues" :key="group.ruleCode" :value="group.ruleCode">{{ group.ruleCode }} · {{ group.count }}</option></select><span class="muted">同规则可批量裁决，裁决结果会写入审计并重新校验。</span></div>
          <article v-for="group in groupedIssues" :key="group.ruleCode" class="issue-group">
            <div class="issue-group-head">
              <div><strong>{{ group.ruleCode }}</strong> <span class="chip" :class="group.severity === 'ERROR' ? 'chip-danger' : 'chip-warning'">{{ group.severity }} · {{ group.open }} 待处理 / {{ group.count }}</span><p>{{ group.sample.message }}</p></div>
              <button v-if="canEdit && group.open && activeBatch.state === 'NEEDS_DECISION'" class="button primary" :disabled="Boolean(busy)" @click="resolveRule(group)">{{ busy === group.ruleCode ? '处理中…' : group.ruleCode === 'ER08' ? '忽略无效连线' : group.ruleCode === 'ER07' ? '按建议确认' : '确认本组' }}</button>
            </div>
            <details><summary>查看 {{ group.items.length }} 条明细</summary>
              <ul class="issue-items"><li v-for="issue in group.items" :key="issue.id"><span class="chip" :class="stateClass(issue.state)">{{ label(issue.state) }}</span><span>{{ issue.message }}</span><small v-if="issue.diagramKey">{{ issue.diagramKey }}<template v-if="issue.pageNo"> · 第{{ issue.pageNo }}页</template></small></li></ul>
            </details>
          </article>
          <p v-if="issuesLoading" class="muted">正在加载质量问题…</p>
          <p v-else-if="!groupedIssues.length" class="muted">当前没有待处理问题。</p>
        </div>
        <div v-else-if="batchTab === 'candidates'" class="padded">
          <div class="filter-inline"><div class="search"><Search :size="16" /><input v-model="candidateKeyword" aria-label="搜索候选" placeholder="搜索名称、稳定键或目标ID" /></div><select v-model="candidateKind"><option value="">全部类型</option><option v-for="kind in candidateKinds" :key="kind" :value="kind">{{ kind }}</option></select><span class="muted">共 {{ candTotal }} 条候选（分页加载，不修改正式资产）</span></div>
          <div v-if="candLoading" class="muted padded">正在加载候选数据…</div>
          <div class="table-scroll er-table"><table><thead><tr><th>类型</th><th>名称</th><th>建议动作</th><th>状态</th><th>目标资产</th><th>来源摘要</th></tr></thead><tbody><tr v-for="candidate in candidates" :key="candidate.id"><td>{{ candidate.kind }}</td><td>{{ candidate.name }}</td><td>{{ label(candidate.action) }}</td><td><span class="chip" :class="stateClass(candidate.state)">{{ label(candidate.state) }}</span></td><td><code v-if="candidate.targetId">{{ String(candidate.targetId).slice(0, 12) }}…</code><span v-else class="muted">—</span></td><td class="muted">{{ candidate.proposed?.cardinality ? `基数 ${candidate.proposed.cardinality}` : candidate.proposed?.pk !== undefined ? `${candidate.proposed.pk ? 'PK ' : ''}${candidate.proposed.fk ? 'FK' : ''}` : '' }}</td></tr></tbody></table></div>
          <Pagination :page="candPage" :page-size="candPageSize" :total="candTotal" @update:page="value => { candPage = value }" @update:page-size="value => { candPageSize = value; candPage = 1 }" />
        </div>
        <div v-else-if="batchTab === 'files'" class="padded">
          <div class="table-scroll"><table><thead><tr><th>文件</th><th>专题</th><th>状态</th><th>大小</th><th>操作</th></tr></thead><tbody><tr v-for="file in files" :key="file.id"><td>{{ file.relativePath }}<small v-if="file.errorMessage" class="inline-error-text">{{ file.errorMessage }}</small></td><td>{{ file.topic || '—' }}</td><td><span class="chip" :class="stateClass(file.state)">{{ label(file.state) }}</span></td><td>{{ Math.round((file.sizeBytes || 0) / 1024) }} KB</td><td><button class="link" @click="downloadFile(file)"><Download :size="14" />下载原件</button></td></tr></tbody></table></div>
        </div>
        <div v-else-if="batchTab === 'reviews'" class="padded">
          <ul class="compact-list"><li v-for="row in reviews" :key="row.id"><div><strong>{{ label(row.decision) }} · 第 {{ row.roundNumber }} 轮</strong><small>{{ time(row.createdAt) }} · {{ row.comment }}</small></div><span class="muted">{{ String(row.digest || '').slice(0, 12) }}…</span></li></ul>
          <p v-if="!reviews.length" class="muted">暂无评审记录。</p>
        </div>
        <div v-else class="padded reconciliation">
          <div class="recon-grid"><div><span>源资料</span><strong>{{ reconciliation?.source?.files || 0 }} 文件 · {{ reconciliation?.source?.pages || 0 }} 页</strong></div><div><span>卡片 / 字段 / 连线</span><strong>{{ reconciliation?.source?.cards || 0 }} / {{ reconciliation?.source?.fields || 0 }} / {{ reconciliation?.source?.edges || 0 }}</strong></div><div><span>发布基线</span><strong>{{ reconciliation?.released?.baselineId || '未发布' }}</strong></div></div>
          <pre class="json-preview">{{ JSON.stringify(reconciliation, null, 2) }}</pre>
        </div>
      </section>
      <section v-else class="panel padded"><p class="muted">请选择或创建ER图导入批次。</p></section>
    </div>
  </section>

  <section v-else class="panel">
    <div class="filter">
      <div class="search"><Search :size="16" /><input v-model="keyword" aria-label="搜索" :placeholder="tab === 'diagrams' ? '搜索图纸名称、专题' : '搜索名称或属性'" /></div>
      <input v-if="['attributes','keys','relations','mappings'].includes(tab)" v-model="entityFilter" class="entity-filter" aria-label="实体ID过滤" placeholder="按实体/资产 ID 精确过滤" />
      <button class="button icon-button" aria-label="刷新列表" @click="loadList"><RefreshCw :size="16" /></button>
    </div>
    <div v-if="tab === 'diagrams'" class="diagram-cards">
      <article v-for="row in listRows" :key="row.id" class="diagram-card">
        <div class="diagram-card-head"><span class="chip chip-info">v{{ row.version }}</span><span class="muted">{{ row.topic || '未分类' }}</span></div>
        <h3><RouterLink :to="`/er/diagrams/${row.id}`">{{ row.name }}</RouterLink></h3>
        <p class="muted">{{ row.sourceFileName || '—' }} · {{ time(row.createdAt) }}</p>
        <div class="diagram-stats"><span>实体 {{ row.stats?.cards || 0 }}</span><span>字段 {{ row.stats?.fields || 0 }}</span><span>连线 {{ row.stats?.edges || 0 }}</span><span>页 {{ row.pageCount || 0 }}</span></div>
        <RouterLink class="button" :to="`/er/diagrams/${row.id}`">查看ER图</RouterLink>
      </article>
    </div>
    <div v-else-if="tab === 'attributes'" class="table-scroll"><table><thead><tr><th>所属实体</th><th>字段名称</th><th>键</th><th>逻辑类型</th><th>定义</th><th>来源图纸</th></tr></thead><tbody><tr v-for="row in listRows" :key="row.id"><td><RouterLink class="link" :to="{ path: '/business', query: { tab: 'entity', asset: row.entityId } }">{{ String(row.entityId).slice(0, 8) }}…</RouterLink></td><td>{{ row.name }}</td><td><span v-if="row.pk" class="key-tag pk">PK</span><span v-if="row.fk" class="key-tag fk">FK</span></td><td>{{ row.type || '未提供' }}</td><td>{{ row.definition || '—' }}</td><td class="muted">{{ row.sourceOccurrences?.length ? `${row.sourceOccurrences.length} 处` : '—' }}</td></tr></tbody></table></div>
    <div v-else-if="tab === 'keys'" class="table-scroll"><table><thead><tr><th>所属实体</th><th>键类型</th><th>名称</th><th>字段</th><th>目标实体 / 字段</th><th>确认状态</th></tr></thead><tbody><tr v-for="row in listRows" :key="row.id"><td>{{ String(row.entityId).slice(0, 8) }}…</td><td><span class="key-tag" :class="row.keyKind === 'PK' ? 'pk' : 'fk'">{{ row.keyKind }}</span></td><td>{{ row.name }}</td><td>{{ (row.attributes || []).join('、') }}</td><td>{{ row.targetEntityId ? `${String(row.targetEntityId).slice(0, 8)}… ${(row.targetAttributes || []).join('、')}` : '—' }}</td><td><span class="chip" :class="row.confirmationState === 'UNCONFIRMED' ? 'chip-warning' : 'chip-neutral'">{{ label(row.confirmationState) }}</span></td></tr></tbody></table></div>
    <div v-else-if="tab === 'relations'" class="table-scroll"><table><thead><tr><th>来源实体</th><th>目标实体</th><th>基数</th><th>关系名称 / R编号</th><th>约束条件 / 业务规则</th><th>状态</th></tr></thead><tbody><tr v-for="row in listRows" :key="row.id"><td>{{ row.sourceName }}</td><td>{{ row.targetName }}</td><td>{{ row.cardinality || '未知' }}</td><td>{{ row.relationName || row.relationType }}<small v-if="row.sourceRelationId">{{ row.sourceRelationId }}</small></td><td>{{ [row.description, row.constraintText, row.ruleText].filter(Boolean).join('；') || '—' }}</td><td><span class="chip chip-neutral">{{ label(row.confirmationState) }}</span></td></tr></tbody></table></div>
    <div v-else-if="tab === 'mappings'">
      <div v-if="canEdit" class="padded mapping-form">
        <h3>新增数据架构映射</h3>
        <div class="form-grid">
          <label class="field"><span>源实体</span><select @change="pickFromEntity"><option value="">选择业务实体</option><option v-for="item in businessEntities" :key="item.id" :value="item.id">{{ item.name }} · {{ item.code }}</option></select></label>
          <label class="field"><span>源实体ID</span><input v-model="mappingForm.fromId" placeholder="也可直接填写ID" /></label>
          <label class="field"><span>目标数据资产</span><select @change="pickToAsset"><option value="">选择数据架构资产</option><option v-for="item in dataAssets" :key="item.id" :value="item.id">{{ item.name }} · {{ item.code }}</option></select></label>
          <label class="field"><span>目标资产ID</span><input v-model="mappingForm.toId" placeholder="也可直接填写ID" /></label>
          <label class="field"><span>映射类型</span><select v-model="mappingForm.mappingType"><option value="MAPS_TO">映射 MAPS_TO</option><option value="REALIZED_BY">数据承载</option><option value="STANDARDIZED_BY">数据标准</option></select></label>
          <label class="field"><span>说明</span><input v-model="mappingForm.note" /></label>
          <div class="span-all"><button class="button primary" :disabled="busy === 'mapping'" @click="createMapping">{{ busy === 'mapping' ? '保存中…' : '创建映射草稿' }}</button></div>
        </div>
      </div>
      <div class="table-scroll"><table><thead><tr><th>名称</th><th>来源</th><th>目标</th><th>映射类型</th><th>说明</th></tr></thead><tbody><tr v-for="row in listRows" :key="row.id"><td>{{ row.name }}</td><td>{{ row.fromKind }} · {{ row.fromName || row.fromId }}</td><td>{{ row.toKind }} · {{ row.toName || row.toId }}</td><td>{{ row.mappingType }}</td><td>{{ row.note || '—' }}</td></tr></tbody></table></div>
    </div>
    <div v-if="listBusy" class="padded muted">正在加载…</div>
    <div v-if="listError" class="padded inline-error">{{ listError }}</div>
    <div v-if="!listBusy && !listError && !listRows.length" class="padded muted">暂无数据。</div>
    <Pagination v-if="tab !== 'batches'" :page="page" :page-size="pageSize" :total="total" @update:page="value => { page = value }" @update:page-size="value => { pageSize = value; page = 1 }" />
  </section>
</template>

<style scoped>
.er-batch-layout { display: grid; grid-template-columns: minmax(250px, 0.7fr) minmax(0, 2fr); gap: 16px; align-items: start; }
.batch-list li { padding: 10px 14px; }
.batch-active { background: var(--selected-surface); }
.batch-link { display: flex; flex-direction: column; align-items: flex-start; gap: 3px; color: var(--ink); }
.batch-link small { color: var(--muted); }
.er-metrics { display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); gap: 8px; padding: 12px 18px; }
.er-metrics > div { border: 1px solid var(--line); border-radius: var(--radius-controls); padding: 8px; display: flex; flex-direction: column; }
.er-metrics span { color: var(--muted); font-size: 11px; }
.er-metrics strong { font-size: 18px; }
.batch-tabs { padding: 0 18px; }
.issue-groups .issue-group { border: 1px solid var(--line); border-radius: var(--radius-controls); padding: 10px 12px; margin-bottom: 8px; }
.issue-group-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 10px; }
.issue-group-head p { margin: 4px 0 0; color: var(--muted); font-size: 12px; }
.issue-items { margin: 8px 0 0; padding: 0; list-style: none; max-height: 180px; overflow: auto; font-size: 12px; }
.issue-items li { display: flex; gap: 8px; align-items: baseline; padding: 4px 0; border-bottom: 1px solid #f0f2f4; }
.issue-items small { margin-left: auto; color: var(--muted); white-space: nowrap; }
.filter-inline { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; margin-bottom: 10px; }
.filter-inline select { width: auto; min-width: 130px; }
.diagram-cards { display: grid; grid-template-columns: repeat(auto-fill, minmax(270px, 1fr)); gap: 12px; padding: 14px 18px; }
.diagram-card { border: 1px solid var(--line); border-radius: var(--radius-panel); padding: 12px; display: flex; flex-direction: column; gap: 6px; background: var(--surface); }
.diagram-card h3 { font-size: 15px; margin: 0; }
.diagram-card p { margin: 0; font-size: 12px; }
.diagram-card-head { display: flex; justify-content: space-between; align-items: center; }
.diagram-stats { display: flex; gap: 8px; flex-wrap: wrap; color: var(--muted); font-size: 12px; margin: 2px 0 4px; }
.recon-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.recon-grid > div { border: 1px solid var(--line); padding: 10px; border-radius: var(--radius-controls); display: flex; flex-direction: column; }
.recon-grid span { color: var(--muted); font-size: 12px; }
.json-preview { background: var(--canvas); padding: 10px; border-radius: var(--radius-controls); max-height: 280px; overflow: auto; font-size: 11px; }
.entity-filter { width: 230px; }
.mapping-form { border-bottom: 1px solid var(--line); }
.mapping-form h3 { margin: 0 0 10px; font-size: 14px; }
.key-tag { display: inline-block; font-size: 10px; padding: 1px 5px; border-radius: 4px; margin-right: 3px; font-weight: 600; }
.key-tag.pk { background: #fff2cc; color: #8a5a00; }
.key-tag.fk { background: #dbeef3; color: #1d6375; }
.inline-error-text { color: var(--danger); display: block; }
@media (max-width: 1080px) { .er-batch-layout { grid-template-columns: 1fr; } .er-metrics { grid-template-columns: repeat(3, 1fr); } }
</style>
