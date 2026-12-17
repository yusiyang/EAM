<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { needsComment } from '../fields'
import type { EChartsOption } from 'echarts'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, Check, ChevronRight, ClipboardCheck, RefreshCw, X } from 'lucide-vue-next'
import { api, download, errorText, getList, sameId, segment, user, type RecordRow } from '../api'
import { label, matches, time, useResource } from '../ui'
import { titles } from '../navigation'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
import Chart from '../Chart.vue'
import Status from '../Status.vue'

const route = useRoute(), router = useRouter()
const tabs = [705, 710, 715, 720, 725, 730] as const
const active = computed(() => {
  const tab = route.query.tab
  if (tab === 'project-gates') return 710
  if (tab === 'project-closeouts') return 725
  return tabs.find(id => String(id) === tab) ?? 705
})
const gateType = computed(() => active.value === 710 ? 'PRE_REVIEW' : active.value === 720 ? 'GO_LIVE' : undefined)
const context = computed(() => ({ ...(selected.value && { projectId: selected.value }), ...(gateType.value && { gateType: gateType.value }) }))
const search = ref(''), stageFilter = ref(''), department = ref(''), domain = ref('')
const projects = useResource<RecordRow[]>([])
const changes = useResource<RecordRow[]>([])
const gates = useResource<RecordRow[]>([])
const closeouts = useResource<RecordRow[]>([])
const selected = ref('')
const busy = ref(false), failure = ref(''), message = ref('')
const current = computed(() => projects.data.value.find(project => sameId(project.id, selected.value)) || null)
const stages = ['DRAFT', 'PRE_REVIEW', 'PRE_REVIEW_APPROVED', 'IMPLEMENTING', 'GO_LIVE_REVIEW', 'GO_LIVE_APPROVED', 'LIVE', 'CLOSEOUT_REVIEW', 'CLOSED']
const currentStage = computed(() => stages.indexOf(String(current.value?.status)))
const linkedChanges = computed(() => changes.data.value.filter(change => sameId(change.projectId, selected.value)))
const linkedGates = computed(() => gates.data.value.filter(gate => sameId(gate.data?.projectId, selected.value)))
const linkedCloseouts = computed(() => closeouts.data.value.filter(item => sameId(item.data?.projectId, selected.value)))
const filtered = computed(() => projects.data.value.filter(p =>
  (!stageFilter.value || p.status === stageFilter.value) && (!department.value || p.data?.department === department.value) &&
  (!domain.value || p.data?.businessDomain === domain.value) && matches([p.code, p.name, p.description, p.data], search.value)))
function options(field: string) {
  return [...new Set(projects.data.value.map(p => String(p.data?.[field] || '')).filter(Boolean))]
}
const pending = computed(() => projects.data.value.filter(p => p.status === (active.value === 710 ? 'PRE_REVIEW' : 'GO_LIVE_REVIEW')))
const visibleChanges = computed(() => selected.value ? linkedChanges.value : changes.data.value.filter(row => row.projectId))
const statistics = computed(() => filtered.value.map(project => {
  const records = gates.data.value.filter(row => sameId(row.data?.projectId, project.id))
  const reviews = records.filter(row => row.data?.gateType === 'PRE_REVIEW')
  const archives = closeouts.data.value.filter(row => sameId(row.data?.projectId, project.id))
  const complete = archives.filter(({ data }) => data?.topologyId && data.interfaceDocumentId && data.implementationPlanId &&
    Array.isArray(data.assetVersionIds) && data.assetVersionIds.length && Array.isArray(data.baselineIds) && data.baselineIds.length)
  return { project, reviews: reviews.length, approved: reviews.filter(row => row.status === 'APPROVED').length,
    changes: changes.data.value.filter(row => sameId(row.projectId, project.id)).length,
    checks: records.filter(row => row.data?.gateType === 'GO_LIVE').length, archives: archives.length, complete: complete.length }
}))
function ratio(count: number, total: number) { return total ? `${(100 * count / total).toFixed(1)}%（${count}/${total}）` : '—' }
const totals = computed(() => statistics.value.reduce((sum, row) => ({
  reviews: sum.reviews + row.reviews, approved: sum.approved + row.approved, changes: sum.changes + row.changes,
  checks: sum.checks + row.checks, archives: sum.archives + row.archives, complete: sum.complete + row.complete,
}), { reviews: 0, approved: 0, changes: 0, checks: 0, archives: 0, complete: 0 }))
function exportStats() {
  const rows = statistics.value.map(({ project, ...counts }) => ({ code: project.code, name: project.name,
    department: project.data?.department, businessDomain: project.data?.businessDomain, ...counts }))
  const report = { exportedAt: new Date().toISOString(), totals: totals.value, rows }
  download(new Blob([JSON.stringify(report, null, 2)], { type: 'application/json' }), 'project-governance.json')
}
const resources = [projects, changes, gates, closeouts]
const loading = computed(() => resources.some(resource => resource.busy.value))
const loadError = computed(() => resources.find(resource => resource.error.value)?.error.value || '')
const statusOption = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'item' },
  legend: { bottom: 0, icon: 'circle', itemWidth: 8, itemHeight: 8, textStyle: { color: '#7a8699', fontSize: 12 } },
  color: ['#f58220', '#ffa940', '#ffc069', '#ffd8a8', '#ffe7ba'],
  series: [{ type: 'pie', radius: ['48%', '70%'], center: ['50%', '44%'], label: { show: false }, itemStyle: { borderColor: '#fff', borderWidth: 2 }, data: [...new Set(projects.data.value.map(project => String(project.status)))].map(status => ({ name: label(status), value: projects.data.value.filter(project => project.status === status).length })) }],
}))
const changeOption = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'axis' },
  grid: { left: 34, right: 14, top: 24, bottom: 40 },
  xAxis: { type: 'category', data: projects.data.value.map(project => project.code), axisLabel: { color: '#7a8699', rotate: 20 }, axisLine: { lineStyle: { color: '#e5e8ee' } } },
  yAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#f0f2f5' } }, axisLabel: { color: '#7a8699' } },
  series: [{ type: 'bar', barWidth: 22, itemStyle: { color: '#f58220', borderRadius: [4, 4, 0, 0] }, data: projects.data.value.map(project => changes.data.value.filter(change => sameId(change.projectId, project.id)).length) }],
}))
const summary = computed(() => ({
  total: projects.data.value.length,
  reviewing: projects.data.value.filter(project => project.status === 'PRE_REVIEW').length,
  implementing: projects.data.value.filter(project => project.status === 'IMPLEMENTING').length,
  live: projects.data.value.filter(project => ['LIVE', 'CLOSED'].includes(String(project.status))).length,
}))

function stageState(index: number) {
  if (currentStage.value < 0) return 'todo'
  return index < currentStage.value ? 'done' : index === currentStage.value ? 'current' : 'todo'
}
function open(id: unknown) { selected.value = String(id); failure.value = ''; message.value = ''; void router.replace({ query: { tab: 705, project: String(id) } }) }
function close() { selected.value = ''; void router.replace({ query: {} }) }
const reload = () => Promise.all([
  projects.load(() => getList('/projects')),
  changes.load(() => getList('/governance/changes')),
  gates.load(() => getList('/operations/project-gates')),
  closeouts.load(() => getList('/operations/project-closeouts')),
]).then(() => { if (selected.value && !current.value) selected.value = '' })
void reload()
watch(() => route.query.project, id => { selected.value = typeof id === 'string' ? id : '' }, { immediate: true })
watch(active, () => { void reload() })
const projectEditor = ref<InstanceType<typeof Operations>>()
const canWrite = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const comment = ref(''), evidenceId = ref('')
const candidates = computed(() => {
  const project = current.value
  const stage = project?.status
  const type = stage === 'PRE_REVIEW' ? 'PRE_REVIEW' : stage === 'GO_LIVE_REVIEW' ? 'GO_LIVE' : ''
  const records = stage === 'CLOSEOUT_REVIEW' ? linkedCloseouts.value : linkedGates.value.filter(gate => type && gate.data?.gateType === type && Date.parse(String(gate.data?.expiresAt)) > Date.now())
  return records.filter(row => row.status === 'APPROVED' && (!project?.data?.pendingEvidenceId || sameId(project.data.pendingEvidenceId, row.id)))
})
watch(candidates, items => {
  if (!items.some(row => sameId(row.id, evidenceId.value))) evidenceId.value = items.length === 1 ? String(items[0].id) : ''
})
watch(selected, () => { comment.value = ''; failure.value = ''; message.value = '' })
async function saved(row: RecordRow) { await reload(); open(row.id); message.value = '项目已保存。' }
const actions = computed(() => {
  const status = String(current.value?.status || '')
  const rows: { action: string; label: string; roles: string[]; needs?: string }[] = []
  if (status === 'DRAFT') rows.push({ action: 'submit_pre_review', label: '提交立项预审', roles: ['ADMIN', 'DESIGNER'] })
  if (status === 'PRE_REVIEW') rows.push({ action: 'approve_pre_review', label: '通过预审', roles: ['ADMIN', 'REVIEWER'], needs: 'PRE_REVIEW' }, { action: 'return_pre_review', label: '退回预审', roles: ['ADMIN', 'REVIEWER'] })
  if (status === 'PRE_REVIEW_APPROVED') rows.push({ action: 'start_implementation', label: '开始实施', roles: ['ADMIN', 'DESIGNER'] })
  if (status === 'IMPLEMENTING') rows.push({ action: 'submit_go_live', label: '提交上线预检', roles: ['ADMIN', 'DESIGNER'] })
  if (status === 'GO_LIVE_REVIEW') rows.push({ action: 'approve_go_live', label: '通过上线预检', roles: ['ADMIN', 'REVIEWER'], needs: 'GO_LIVE' }, { action: 'return_go_live', label: '退回上线预检', roles: ['ADMIN', 'REVIEWER'] })
  if (status === 'GO_LIVE_APPROVED') rows.push({ action: 'go_live', label: '确认上线', roles: ['ADMIN', 'REVIEWER'] })
  if (status === 'LIVE') rows.push({ action: 'submit_closeout', label: '提交竣工归档', roles: ['ADMIN', 'DESIGNER'] })
  if (status === 'CLOSEOUT_REVIEW') rows.push({ action: 'closeout', label: '确认竣工', roles: ['ADMIN', 'REVIEWER'], needs: 'CLOSEOUT' })
  if (status === 'CLOSEOUT_REVIEW') rows.push({ action: 'return_closeout', label: '退回竣工归档', roles: ['ADMIN', 'REVIEWER'] })
  if (status === 'PRE_REVIEW_APPROVED') rows.push({ action: 'reopen_pre_review', label: '重开立项预审', roles: ['ADMIN', 'DESIGNER'] })
  if (status === 'GO_LIVE_APPROVED') rows.push({ action: 'reopen_go_live', label: '重开上线预检', roles: ['ADMIN', 'DESIGNER'] })
  if (stages.includes(status) && status !== 'CLOSED') rows.push({ action: 'pause', label: '暂停项目', roles: ['ADMIN', 'DESIGNER'] })
  if (status === 'PAUSED') rows.push({ action: 'resume', label: '恢复项目', roles: ['ADMIN', 'DESIGNER'] })
  if (status && !['CLOSED', 'TERMINATED'].includes(status)) rows.push({ action: 'terminate', label: '终止项目', roles: ['ADMIN', 'REVIEWER'] })
  return rows.filter(row => row.roles.includes(String(user.value?.role)))
})
async function run(action: string, needs?: string) {
  if (!current.value || busy.value) return
  busy.value = true; failure.value = ''; message.value = ''
  try {
    if (needsComment(action) && !comment.value.trim()) throw new Error('请填写操作意见。')
    if (action === 'terminate' && !window.confirm('终止后项目无法恢复，确认终止？')) return
    if (needs && !candidates.value.some(item => sameId(item.id, evidenceId.value))) throw new Error(needs === 'CLOSEOUT' ? '请选择本项目已审批的归档记录。' : '请选择本阶段已审批且在有效期内的门禁记录。')
    const evidence = needs ? { [needs === 'CLOSEOUT' ? 'closeoutId' : 'gateId']: evidenceId.value } : {}
    await api(`/projects/${segment(current.value.id)}/actions`, {
      method: 'POST',
      body: { action, comment: comment.value.trim(), evidence, revision: current.value.revision },
    })
    comment.value = ''
    message.value = '项目阶段已更新。'
    await reload()
  } catch (error) {
    failure.value = error instanceof Error ? error.message : errorText(error)
  } finally { busy.value = false }
}
</script>

<template>
  <header class="page-heading"><div><h1>{{ titles[active] }}</h1></div><button class="button" :disabled="loading" @click="reload"><RefreshCw :size="16" />刷新</button></header>
  <div v-if="active === 705 || active === 730" class="controls">
    <input v-model="search" type="search" aria-label="检索项目" placeholder="项目名称、编码或资料">
    <select v-model="stageFilter" aria-label="项目状态"><option value="">全部状态</option><option v-for="s in new Set(projects.data.value.map(p => p.status))" :key="s" :value="s">{{ label(s) }}</option></select>
    <select v-model="domain" aria-label="业务域"><option value="">全部业务域</option><option v-for="v in options('businessDomain')" :key="v">{{ v }}</option></select>
    <select v-model="department" aria-label="部门"><option value="">全部部门</option><option v-for="v in options('department')" :key="v">{{ v }}</option></select>
  </div>
  <div v-else class="controls">
    <select aria-label="筛选项目" :value="selected" @change="router.replace({ query: { tab: active, project: ($event.target as HTMLSelectElement).value || undefined } })">
      <option value="">全部项目</option><option v-for="p in projects.data.value" :key="p.id" :value="p.id">{{ p.code }} · {{ p.name }}</option>
    </select>
    <button v-if="selected" class="link" @click="open(selected)">返回项目 {{ current?.name || selected }}</button>
    <span v-if="projects.error.value" class="inline-error">{{ projects.error.value }}</span>
  </div>
  <section v-if="active === 730" class="panel">
    <div class="panel-heading"><div><h2>项目治理指标 · {{ statistics.length }} 个项目</h2><p>按可见记录当前状态统计。预审批准占比含草稿，归档齐备率按三份资料、资产版本和基线引用计算。无记录时显示 —。</p><p>缺少历史评审结论、缺陷整改、重复建设及路线图数据，无法计算对应考核指标。</p></div><button class="button" :disabled="loading || !!loadError || !statistics.length" @click="exportStats">导出当前统计</button></div>
    <ResourceState :busy="loading" :error="loadError" :empty="!statistics.length" message="暂无符合条件的项目" @retry="reload">
      <div class="table-scroll"><table><thead><tr><th>项目</th><th>责任部门</th><th>业务域</th><th>预审记录批准占比</th><th>关联变更数</th><th>预检记录数</th><th>归档资料齐备率</th></tr></thead>
        <tbody><tr v-for="row in statistics" :key="row.project.id"><td><button class="link" @click="open(row.project.id)">{{ row.project.name }}</button></td><td>{{ row.project.data?.department || '—' }}</td><td>{{ row.project.data?.businessDomain || '—' }}</td><td>{{ ratio(row.approved, row.reviews) }}</td><td>{{ row.changes }}</td><td>{{ row.checks }}</td><td>{{ ratio(row.complete, row.archives) }}</td></tr></tbody>
        <tfoot><tr><th colspan="3">筛选结果合计</th><td>{{ ratio(totals.approved, totals.reviews) }}</td><td>{{ totals.changes }}</td><td>{{ totals.checks }}</td><td>{{ ratio(totals.complete, totals.archives) }}</td></tr></tfoot>
      </table></div>
    </ResourceState>
  </section>
  <section v-else-if="active === 715" class="panel">
    <div class="panel-heading"><div><h2>项目变更工单</h2><p>打开工单查看版本对比及评审意见。尚无立项方案偏差阈值及重大变更备案数据。</p></div></div>
    <ResourceState :busy="changes.busy.value" :error="changes.error.value" :empty="!visibleChanges.length" message="暂无关联变更" @retry="reload">
      <div class="table-scroll"><table><thead><tr><th>变更工单</th><th>项目</th><th>审批进度</th><th>轮次</th><th>变更原因</th><th>发起人</th><th>创建时间</th></tr></thead>
        <tbody><tr v-for="row in visibleChanges" :key="row.id"><td><RouterLink class="link" :to="{ path: '/governance', query: { change: row.id } }">{{ row.name || row.id }}</RouterLink></td><td><button class="link" @click="open(row.projectId)">{{ projects.data.value.find(p => sameId(p.id, row.projectId))?.name || row.projectId }}</button></td><td><Status :value="row.status" /></td><td>{{ row.round }}</td><td>{{ row.reason }}</td><td>{{ row.author }}</td><td>{{ time(row.createdAt) }}</td></tr></tbody>
      </table></div>
    </ResourceState>
  </section>
  <template v-else-if="active !== 705">
    <section v-if="gateType" class="panel padded">
      <h2>{{ active === 710 ? '待立项预审' : '待上线预检' }}</h2>
      <p class="muted">{{ active === 710 ? '核对方案及附件版本。当前未提供自动冲突检测结果。' : '核对发布基线、部署范围和三份文档。当前未提供违规资产和整改复核明细。' }} 点击项目进入阶段审批。</p>
      <div class="button-row"><button v-for="p in pending" :key="p.id" class="link" @click="open(p.id)">{{ p.code }} · {{ p.name }}</button><span v-if="!pending.length && !projects.busy.value && !projects.error.value">暂无待审项目</span></div>
    </section>
    <p v-else class="muted">归档记录绑定交付资产版本、基线及竣工资料引用。资产维护请前往 <RouterLink class="link" to="/modeling">架构建模</RouterLink>，当前未自动归集文件。</p>
    <Operations :key="`${active}-${selected}`" :collection="gateType ? 'project-gates' : 'project-closeouts'" :context="context" @changed="reload" />
  </template>
  <template v-else>
    <Operations v-if="canWrite" ref="projectEditor" collection="projects" editor-only @changed="saved" />
    <p v-if="loadError" class="inline-error" role="alert">项目或关联记录加载失败，统计及详情可能不完整。{{ loadError }}</p>
    <section v-if="!projects.error.value" class="metrics"><div class="metric"><span>项目总数</span><strong>{{ summary.total }}</strong></div><div class="metric"><span>预审中</span><strong>{{ summary.reviewing }}</strong></div><div class="metric"><span>实施中</span><strong>{{ summary.implementing }}</strong></div><div class="metric"><span>已上线</span><strong>{{ summary.live }}</strong></div></section>
    <div v-if="!changes.error.value && !projects.error.value" class="dash-row"><section class="panel chart-card"><div class="card-head"><h2>项目状态分布</h2></div><Chart :option="statusOption" height="220px" label="项目状态分布" /></section><section class="panel chart-card"><div class="card-head"><h2>项目关联变更</h2></div><Chart :option="changeOption" height="220px" label="项目关联变更数量" /></section></div>
    <div class="asset-grid" :class="{ 'has-detail': current }">
      <section class="panel">
        <div class="panel-heading"><div><h2>信息化项目台账</h2><p>当前项目字段未包含建设类型、负责人、预算和立项批复。</p></div><button v-if="canWrite" class="button primary" @click="projectEditor?.create()">新增项目</button><RouterLink class="button" to="/projects?tab=710"><ClipboardCheck :size="16" />立项预审</RouterLink><RouterLink class="button" to="/projects?tab=720">上线预检</RouterLink></div>
        <ResourceState :busy="projects.busy.value" :error="projects.error.value" :empty="!filtered.length" message="暂无符合条件的项目" @retry="reload">
          <div class="table-scroll"><table><thead><tr><th>项目名称 / 编码</th><th>状态</th><th>业务域</th><th>责任部门</th><th>关联变更</th><th>更新时间</th><th></th></tr></thead><tbody><tr v-for="project in filtered" :key="project.id" class="clickable-row" :class="{ selected: sameId(project.id, selected) }" @click="open(project.id)"><td><button class="link row-name" @click="open(project.id)">{{ project.name || project.code }}</button><small>{{ project.code }}</small></td><td><Status :value="project.status" /></td><td>{{ project.data?.businessDomain || '—' }}</td><td>{{ project.data?.department || '—' }}</td><td>{{ changes.error.value || changes.busy.value ? '—' : changes.data.value.filter(change => sameId(change.projectId, project.id)).length }}</td><td>{{ time(project.updatedAt) }}</td><td><button class="icon-button" :aria-label="`查看 ${project.name}`" @click="open(project.id)"><ChevronRight :size="17" /></button></td></tr></tbody></table></div>
        </ResourceState>
      </section>
      <aside v-if="current" class="panel asset-detail" aria-label="项目详情">
        <div class="panel-heading"><h2>项目详情</h2><button class="icon-button" aria-label="关闭项目详情" @click="close"><X :size="19" /></button></div>
        <div class="detail-body">
          <div class="detail-meta"><Status :value="current.status" /><span>{{ current.data?.businessDomain || '未指定业务域' }}</span></div>
          <h3>{{ current.name }}</h3><p class="muted">{{ current.code }} · {{ current.data?.department || '未指定部门' }}</p>
          <p v-if="current.description">{{ current.description }}</p>
          <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
          <p v-if="message" class="feedback success" role="status">{{ message }}</p>
          <h4>阶段进度</h4>
          <ol class="project-timeline">
            <li v-for="(stage, index) in stages" :key="stage" :class="stageState(index)"><span class="dot"><Check v-if="stageState(index) === 'done'" :size="12" /></span><span>{{ label(stage) }}</span></li>
          </ol>
          <h4>项目信息</h4>
          <dl class="project-facts"><div><dt>建设目标</dt><dd>{{ current.data?.objective || '—' }}</dd></div><div><dt>计划开始</dt><dd>{{ current.data?.plannedStart || '—' }}</dd></div><div><dt>计划完成</dt><dd>{{ current.data?.plannedEnd || '—' }}</dd></div></dl>
          <button v-if="canWrite && current.status === 'DRAFT'" class="button" @click="projectEditor?.edit(current)">编辑项目</button>
          <label v-if="actions.some(item => item.needs)" class="field"><span>审批依据</span><select v-model="evidenceId"><option value="">请选择已审批的有效记录</option><option v-for="item in candidates" :key="item.id" :value="String(item.id)">{{ item.code }} · {{ item.name }}</option></select></label>
          <label v-if="actions.length" class="field"><span>操作意见</span><textarea v-model="comment" rows="2" maxlength="2000" placeholder="退回、重开或终止时必填"></textarea></label>
          <div v-if="actions.length" class="button-row detail-buttons"><button v-for="row in actions" :key="row.action" class="button" :class="{ primary: row.action.startsWith('approve') || row.action === 'go_live' || row.action === 'closeout' }" :disabled="busy" @click="run(row.action, row.needs)">{{ row.label }}</button></div>
          <h4>关联变更</h4>
          <ul v-if="linkedChanges.length" class="compact-list"><li v-for="change in linkedChanges" :key="change.id"><RouterLink class="link" :to="{ path: '/governance', query: { change: change.id } }">{{ change.name || change.id }}</RouterLink><Status :value="change.status" /></li></ul>
          <p v-else class="muted">暂无关联变更。</p>
          <h4>门禁与归档</h4>
          <ul v-if="linkedGates.length || linkedCloseouts.length" class="compact-list"><li v-for="gate in linkedGates" :key="gate.id"><span>{{ gate.data?.gateType === 'GO_LIVE' ? '上线预检' : '立项预审' }} · {{ gate.name }}</span><Status :value="gate.status" /></li><li v-for="item in linkedCloseouts" :key="item.id"><span>竣工归档 · {{ item.name }}</span><Status :value="item.status" /></li></ul>
          <p v-else class="muted">暂无门禁或归档记录。</p>
          <div class="button-row detail-buttons"><RouterLink v-for="id in [710,715,720,725] as const" :key="id" class="button" :to="{ path: '/projects', query: { tab: id, project: selected } }">{{ titles[id] }}<ArrowRight :size="14" /></RouterLink></div>
        </div>
      </aside>
    </div>
  </template>
</template>

<style scoped>
.project-timeline { list-style: none; margin: 0; padding: 0 0 0 6px; display: grid; gap: 0; }
.project-timeline li { display: flex; align-items: center; gap: 10px; padding: 5px 0; color: var(--muted); font-size: 13px; position: relative; }
.project-timeline li:not(:last-child)::before { content: ''; position: absolute; left: 8px; top: 22px; bottom: -6px; width: 2px; background: #eef0f4; }
.project-timeline .dot { width: 18px; height: 18px; border-radius: 50%; border: 2px solid #d9dee7; background: #fff; display: grid; place-items: center; color: #fff; z-index: 1; }
.project-timeline li.done .dot { background: var(--action); border-color: var(--action); }
.project-timeline li.current { color: var(--action); font-weight: 600; }
.project-timeline li.current .dot { border-color: var(--action); box-shadow: 0 0 0 3px rgba(245, 130, 32, 0.16); }
.project-facts { display: grid; grid-template-columns: 1fr; gap: 8px; margin: 0; }
.project-facts div { display: grid; grid-template-columns: 76px 1fr; gap: 8px; font-size: 13px; }
.project-facts dt { color: var(--muted); }
.project-facts dd { margin: 0; }
</style>
