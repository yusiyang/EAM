<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { needsComment } from '../fields'
import type { EChartsOption } from 'echarts'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, Check, ChevronRight, ClipboardCheck, RefreshCw, X } from 'lucide-vue-next'
import { api, errorText, getList, sameId, segment, user, type RecordRow } from '../api'
import { label, time, useResource } from '../ui'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
import Chart from '../Chart.vue'
import Status from '../Status.vue'

const route = useRoute(), router = useRouter()
const tabs = [
  { key: 'ledger', title: '项目台账' },
  { key: 'project-gates', title: '预审与预检' },
  { key: 'project-closeouts', title: '竣工归档' },
] as const
const active = computed(() => tabs.find(tab => tab.key === route.query.tab)?.key || 'ledger')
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
function open(id: unknown) { selected.value = String(id); failure.value = ''; message.value = ''; void router.replace({ query: { tab: 'ledger', project: String(id) } }) }
function close() { selected.value = ''; void router.replace({ query: {} }) }
const reload = () => Promise.all([
  projects.load(() => getList('/projects')),
  changes.load(() => getList('/governance/changes')),
  gates.load(() => getList('/operations/project-gates')),
  closeouts.load(() => getList('/operations/project-closeouts')),
]).then(() => { if (selected.value && !current.value) selected.value = '' })
void reload()
watch(() => route.query.project, id => { selected.value = typeof id === 'string' ? id : '' }, { immediate: true })
watch(active, tab => { if (tab === 'ledger') void reload() })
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
  <header class="page-heading"><div><h1>项目联动</h1><p>把项目全生命周期与架构治理衔接，跟踪立项预审、实施变更、上线预检和竣工归档。</p></div><button class="button" :disabled="projects.busy.value" @click="reload"><RefreshCw :size="16" />刷新</button></header>
  <div class="tabs module-tabs" aria-label="项目管理"><button v-for="tab in tabs" :key="tab.key" :aria-pressed="active === tab.key" @click="router.replace({ query: { tab: tab.key } })">{{ tab.title }}</button></div>
  <template v-if="active !== 'ledger'">
    <div v-if="selected" class="button-row"><button class="link" @click="open(selected)">返回项目 {{ current?.name || selected }}</button><RouterLink class="link" :to="{ query: { tab: active } }">显示全部项目</RouterLink></div>
    <Operations :key="`${active}-${selected}`" :collection="active" :context="selected ? { projectId: selected } : undefined" @changed="reload" />
  </template>
  <template v-else>
    <Operations v-if="canWrite" ref="projectEditor" collection="projects" editor-only @changed="saved" />
    <section class="metrics"><div class="metric"><span>项目总数</span><strong>{{ summary.total }}</strong></div><div class="metric"><span>预审中</span><strong>{{ summary.reviewing }}</strong></div><div class="metric"><span>实施中</span><strong>{{ summary.implementing }}</strong></div><div class="metric"><span>已上线</span><strong>{{ summary.live }}</strong></div></section>
    <div class="dash-row"><section class="panel chart-card"><div class="card-head"><h2>项目状态分布</h2></div><Chart :option="statusOption" height="220px" label="项目状态分布" /></section><section class="panel chart-card"><div class="card-head"><h2>项目关联变更</h2></div><Chart :option="changeOption" height="220px" label="项目关联变更数量" /></section></div>
    <div class="asset-grid" :class="{ 'has-detail': current }">
      <section class="panel">
        <div class="panel-heading"><div><h2>信息化项目台账</h2><p>新建、升级、迁移、信创与下线类项目集中登记。</p></div><button v-if="canWrite" class="button primary" @click="projectEditor?.create()">新增项目</button><RouterLink class="button" to="/projects?tab=project-gates"><ClipboardCheck :size="16" />预审与预检</RouterLink></div>
        <ResourceState :busy="projects.busy.value" :error="projects.error.value" :empty="!projects.data.value.length" message="暂无项目" @retry="reload">
          <div class="table-scroll"><table><thead><tr><th>项目名称 / 编码</th><th>状态</th><th>业务域</th><th>责任部门</th><th>关联变更</th><th>更新时间</th><th></th></tr></thead><tbody><tr v-for="project in projects.data.value" :key="project.id" class="clickable-row" :class="{ selected: sameId(project.id, selected) }" @click="open(project.id)"><td><button class="link row-name" @click="open(project.id)">{{ project.name || project.code }}</button><small>{{ project.code }}</small></td><td><Status :value="project.status" /></td><td>{{ project.data?.businessDomain || '—' }}</td><td>{{ project.data?.department || '—' }}</td><td>{{ changes.data.value.filter(change => sameId(change.projectId, project.id)).length }}</td><td>{{ time(project.updatedAt) }}</td><td><button class="icon-button" :aria-label="`查看 ${project.name}`" @click="open(project.id)"><ChevronRight :size="17" /></button></td></tr></tbody></table></div>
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
          <div class="button-row detail-buttons"><RouterLink class="button" :to="{ path: '/projects', query: { tab: 'project-gates', project: selected } }">门禁记录<ArrowRight :size="14" /></RouterLink><RouterLink class="button" :to="{ path: '/projects', query: { tab: 'project-closeouts', project: selected } }">竣工归档<ArrowRight :size="14" /></RouterLink></div>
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
