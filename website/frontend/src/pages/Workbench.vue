<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { titles } from '../navigation'
import type { Asset } from '../api'
import GovernanceAnalysis from './GovernanceAnalysis.vue'
import FilteredLedger from './FilteredLedger.vue'
import { useRoute } from 'vue-router'
import type { EChartsOption } from 'echarts'
import {
  AlertTriangle, BellRing, Boxes, ClipboardCheck, Database, FilePenLine, FolderOpen, Layers3,
  RefreshCw, Route, Server, Settings2, ShieldAlert, Star, Workflow,
} from 'lucide-vue-next'
import { api, errorText, getList, sameId, segment, user, type Data, type RecordRow } from '../api'
import { favorites } from '../favorites'
import { domainLabels, label, time } from '../ui'
import Chart from '../Chart.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'

interface Overview {
  assetCount: number
  pendingCount: number
  baselineCount: number
  riskCount: number
  counts?: { assetsByDomain?: Record<string, number>; changesByStatus?: Record<string, number> }
  recent?: RecordRow[]
  asOf?: string
}
interface AuditRow extends Data { id?: string; action?: string; actor?: string; entityType?: string; entityId?: string; createdAt?: string }
interface ApprovalItem { id: string; source: string; title: string; status: string; author: string; authorId?: string; createdAt?: string; link: string; itemCount?: number; linkCount?: number; issueCount?: number; round?: string }

const route = useRoute()
const overview = ref<Overview | null>(null)
const changes = ref<RecordRow[]>([])
const approvals = ref<ApprovalItem[]>([])
const risks = ref<RecordRow[]>([])
const projects = ref<RecordRow[]>([])
const retirements = ref<RecordRow[]>([])
const audit = ref<AuditRow[]>([])
const busy = ref(false)
const error = ref('')
const layout = ref(loadLayout())
const approvalOpen = ref(false), approvalTab = ref('pending'), selectedIds = ref<string[]>([]), batchBusy = ref(false), batchError = ref('')
const messagePrefs = ref(loadMessagePrefs())
function loadMessagePrefs(): Record<string, boolean> { try { return { change: true, risk: true, ...JSON.parse(localStorage.getItem('eam.dash.messages') || '{}') } } catch { return { change: true, risk: true } } }

const domains = [
  { key: 'BUSINESS', label: '业务架构', icon: Workflow, to: '/business' },
  { key: 'APPLICATION', label: '应用架构', icon: Boxes, to: '/it?domain=APPLICATION' },
  { key: 'DATA', label: '数据架构', icon: Database, to: '/it?domain=DATA' },
  { key: 'TECHNOLOGY', label: '技术架构', icon: Server, to: '/it?domain=TECHNOLOGY' },
  { key: 'INTEGRATION', label: '集成架构', icon: Route, to: '/it?domain=INTEGRATION' },
]
const totalAssets = computed(() => overview.value?.assetCount ?? 0)
const counts = computed(() => overview.value?.counts?.assetsByDomain ?? {})
const kpis = computed(() => domains.map(domain => ({
  ...domain,
  value: counts.value[domain.key] ?? 0,
  share: totalAssets.value ? Math.round((counts.value[domain.key] ?? 0) / totalAssets.value * 100) : 0,
})))
const openRisks = computed(() => risks.value.filter(risk => !['CLOSED'].includes(String(risk.status))))
const riskCounts = computed(() => ({
  high: openRisks.value.filter(risk => severityRank(risk) >= 3).length,
  medium: openRisks.value.filter(risk => risk.data?.severity === 'MEDIUM').length,
  low: openRisks.value.filter(risk => risk.data?.severity === 'LOW').length,
}))
const topRisks = computed(() => [...openRisks.value].sort((a, b) => severityRank(b) - severityRank(a)).slice(0, 3))
const baselines = ref<RecordRow[]>([]), remediations = ref<RecordRow[]>([])
const reviewer = computed(() => user.value?.role === 'REVIEWER')
const catalogReviewer = computed(() => reviewer.value || user.value?.role === 'ADMIN')
function actionable(change: RecordRow) {
  return reviewer.value && change.status === 'PENDING_REVIEW' && !!change.authorId && !sameId(change.authorId, user.value?.id)
    && Number.isInteger(change.round) && Number(change.round) > 0
}
const pendingChanges = computed(() => changes.value.filter(actionable))
const pendingApprovals = computed<ApprovalItem[]>(() => approvals.value.length ? approvals.value : pendingChanges.value.map(change => ({
  id: String(change.id), source: 'CHANGE', title: String(change.name || change.reason || change.id), status: String(change.status),
  author: String(change.author || ''), authorId: String(change.authorId || ''), createdAt: change.createdAt ? String(change.createdAt) : undefined,
  link: `/governance?change=${change.id}`, round: String(change.round ?? ''),
})))
const importApprovals = computed(() => approvals.value.filter(item => item.source !== 'CHANGE'))
const sourceLabel = (source: string) => ({ CHANGE: '架构变更', IMPORT: '六模型导入', ER_IMPORT: 'ER图导入' } as Record<string, string>)[source] || source
const returnedChanges = computed(() => changes.value.filter(change => change.status === 'RETURNED' && sameId(change.authorId, user.value?.id)))
const projectsInReview = computed(() => catalogReviewer.value ? projects.value.filter(project => project.status === 'PRE_REVIEW') : [])
const retirementsInReview = computed(() => catalogReviewer.value ? retirements.value.filter(item => item.status === 'IN_REVIEW') : [])
const myRemediations = computed(() => remediations.value.filter(item => {
  const actor = user.value
  if (item.status === 'PENDING_VERIFICATION') return catalogReviewer.value
  return actor && ['ADMIN', 'DESIGNER'].includes(actor.role) && ['OPEN', 'IN_PROGRESS'].includes(String(item.status))
    && [actor.id, actor.username, actor.displayName].some(value => sameId(value, item.data?.owner))
}))
const todoRows = computed(() => [
  { label: '我的审批', count: pendingApprovals.value.length, to: { path: route.path, query: { tab: 'pending' } }, icon: ClipboardCheck },
  { label: '项目立项预审', count: projectsInReview.value.length, to: '/projects', icon: FolderOpen },
  { label: '风险整改工单', count: myRemediations.value.length, to: '/governance?tab=remediations', icon: ShieldAlert },
  { label: '资产处置审批', count: retirementsInReview.value.length, to: '/governance?tab=retirements', icon: Layers3 },
])
const approvalRows = computed(() => {
  if (approvalTab.value === 'pending') return pendingChanges.value
  if (approvalTab.value === 'done') return changes.value.filter(change => change.status === 'RELEASED')
  if (approvalTab.value === 'returned') return returnedChanges.value
  return changes.value.filter(change => sameId(change.authorId, user.value?.id))
})
const myAudit = computed(() => audit.value.filter(row => sameId(row.actorId, user.value?.id)))
const personalKey = `eam.workbench.${user.value?.id}`
function local<T>(name: string, fallback: T): T {
  try { return JSON.parse(localStorage.getItem(`${personalKey}.${name}`) || 'null') ?? fallback } catch { return fallback }
}
const readIds = ref(local<string[]>('read', []))
function markRead(ids: string[]) {
  readIds.value = [...new Set([...readIds.value, ...ids])]
  localStorage.setItem(`${personalKey}.read`, JSON.stringify(readIds.value))
}
const messages = computed(() => [
  ...(messagePrefs.value.risk ? openRisks.value.filter(risk => severityRank(risk) >= 3).map(risk => ({ id: `risk-${risk.id}-${risk.updatedAt}`, type: '风险预警', title: `${risk.name || risk.code} ${label(risk.data?.severity)}风险待处置`, at: risk.updatedAt, to: '/governance?tab=risks', tone: 'danger' })) : []),
  ...(messagePrefs.value.change ? returnedChanges.value.map(change => ({ id: `return-${change.id}-${change.round}`, type: '退回提醒', title: `${change.name || change.id} 已退回`, at: change.createdAt, to: `/governance?change=${change.id}`, tone: 'warning' })) : []),
  ...(messagePrefs.value.change ? pendingApprovals.value.map(item => ({ id: `pending-${item.source}-${item.id}-${item.round}`, type: '待审批', title: `${item.title} 等待评审`, at: item.createdAt, to: item.link, tone: 'info' })) : []),
])
const feed = computed(() => audit.value.slice(0, 6))
const progressRows = computed(() => projects.value.slice(0, 5).map(project => {
  const linked = changes.value.filter(change => sameId(change.projectId, project.id))
  const released = linked.filter(change => change.status === 'RELEASED').length
  return {
    ...project, name: project.name || project.code || '未命名项目', plan: project.data?.plannedEnd,
    percent: linked.length ? Math.round(100 * released / linked.length) : null,
    summary: linked.length ? `已发布 ${released}/${linked.length}` : '暂无可见关联变更',
  }
}))
const headings: Record<string, string> = { overview: titles[299], risks: titles[306], pending: titles[311], workspace: titles[316], progress: titles[321], history: titles[326], messages: titles[331] }
const tab = computed(() => Object.hasOwn(headings, String(route.query.tab)) ? String(route.query.tab) : 'overview')
const assets = ref<Asset[]>([])
const sections = { risk: '风险预警', todo: '我的待办', message: '消息通知', history: '我的操作', space: '我的空间' }
const order = ref(local('order', Object.keys(sections)))
const dragging = ref('')
function move(key: string, target: number) {
  if (!key || target < 0 || target >= order.value.length) return
  order.value = order.value.filter(item => item !== key)
  order.value.splice(target, 0, key)
  localStorage.setItem(`${personalKey}.order`, JSON.stringify(order.value))
}
const groups = ref(local<Record<string,string[]>>('groups', {}))
const selectedFavorites = ref<string[]>([]), groupName = ref(''), group = ref('')
function assignGroup() {
  const name = groupName.value.trim() || group.value
  const ids = selectedFavorites.value
  for (const key of Object.keys(groups.value)) groups.value[key] = groups.value[key].filter(id => !ids.includes(id))
  if (name) groups.value = { ...groups.value, [name]: [...(Object.hasOwn(groups.value,name) ? groups.value[name] : []), ...ids] }
  groupName.value = ''; group.value = name; selectedFavorites.value = []
  localStorage.setItem(`${personalKey}.groups`, JSON.stringify(groups.value))
}
function resetLayout() {
  localStorage.removeItem('eam.dash.layout'); localStorage.removeItem(`${personalKey}.order`)
  layout.value = loadLayout(); order.value = Object.keys(sections)
}
const listTab = ref('pending')
const listTabs = { pending: '待我审批', mine: '我提交的', returned: '退回给我', done: '已发布' }
const pendingList = computed<ApprovalItem[]>(() => {
  if (listTab.value === 'pending') return pendingApprovals.value
  const rows = listTab.value === 'returned' ? returnedChanges.value : changes.value.filter(row =>
    listTab.value === 'done' ? row.status === 'RELEASED' : sameId(row.authorId, user.value?.id))
  return rows.map(row => ({ id: String(row.id), source: 'CHANGE', title: String(row.name || row.reason || row.id), status: String(row.status),
    author: String(row.author || ''), createdAt: row.createdAt ? String(row.createdAt) : undefined, round: String(row.round ?? ''), link: `/governance?change=${segment(row.id)}` }))
})
function approvalCells(item: ApprovalItem) {
  const scale = item.source === 'CHANGE' ? '1 项资产变更' : `${item.itemCount ?? '—'} 项 / ${item.linkCount ?? '—'} 关系 / ${item.issueCount ?? '—'} 问题`
  return [item.id, sourceLabel(item.source), item.title, label(item.status), item.author, item.round, scale, item.createdAt]
}
watch(tab, () => { if (!batchBusy.value) approvalOpen.value = false })

const donutOption = computed<EChartsOption>(() => ({
  toolbox: { feature: { saveAsImage: {} } },
  tooltip: { trigger: 'item', formatter: '{b}：{c}（{d}%）' },
  legend: { bottom: 0, icon: 'circle', itemWidth: 9, itemHeight: 9, textStyle: { color: '#7a8699', fontSize: 12 } },
  color: ['#f58220', '#ffa940', '#ffc069', '#ffd8a8', '#ffe7ba'],
  series: [{
    type: 'pie', radius: ['52%', '74%'], center: ['50%', '44%'], avoidLabelOverlap: true,
    label: { show: false }, itemStyle: { borderColor: '#fff', borderWidth: 2 },
    data: domains.map(domain => ({ name: domain.label, value: counts.value[domain.key] ?? 0 })),
  }],
}))

const trendOption = computed<EChartsOption>(() => {
  const months: { key: string; label: string }[] = []
  const now = new Date()
  for (let index = 5; index >= 0; index--) {
    const date = new Date(now.getFullYear(), now.getMonth() - index, 1)
    months.push({ key: `${date.getFullYear()}-${date.getMonth()}`, label: `${date.getMonth() + 1}月` })
  }
  const bucket = (status?: 'RELEASED') => {
    const events = status ? baselines.value.filter(row => row.changeId).map(row => row.publishedAt) : changes.value.map(row => row.createdAt)
    return months.map(month => events.filter(value => {
      const date = new Date(String(value))
      return `${date.getFullYear()}-${date.getMonth()}` === month.key
    }).length)
  }
  return {
    toolbox: { feature: { saveAsImage: {} } },
  tooltip: { trigger: 'axis' },
    legend: { top: 0, right: 0, icon: 'circle', itemWidth: 8, itemHeight: 8, textStyle: { color: '#7a8699', fontSize: 12 } },
    grid: { left: 34, right: 12, top: 30, bottom: 24 },
    xAxis: { type: 'category', data: months.map(month => month.label), axisLine: { lineStyle: { color: '#e5e8ee' } }, axisLabel: { color: '#7a8699' } },
    yAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#f0f2f5' } }, axisLabel: { color: '#7a8699' } },
    series: [
      { name: '提交变更', type: 'line', smooth: true, symbolSize: 6, data: bucket(), lineStyle: { width: 2.5, color: '#f58220' }, itemStyle: { color: '#f58220' }, areaStyle: { color: 'rgba(245,130,32,0.10)' } },
      { name: '已发布', type: 'line', smooth: true, symbolSize: 5, data: bucket('RELEASED'), lineStyle: { width: 2, color: '#ffc069' }, itemStyle: { color: '#ffc069' } },
    ],
  }
})

function severityRank(risk: RecordRow) {
  return ({ CRITICAL: 4, HIGH: 3, MEDIUM: 2, LOW: 1 } as Record<string, number>)[String(risk.data?.severity)] ?? 0
}
function severityTone(severity: unknown) {
  return severity === 'HIGH' || severity === 'CRITICAL' ? 'danger' : severity === 'MEDIUM' ? 'warning' : 'info'
}
const batchNotice = ref(''), comment = ref('')
function resetBatch() {
  selectedIds.value = []; batchError.value = ''; batchNotice.value = ''; comment.value = ''
}
function loadLayout(): Record<string, boolean> {
  try {
    const value = JSON.parse(localStorage.getItem('eam.dash.layout') || '{}')
    return { history: true, risk: true, todo: true, message: true, space: true, ...value }
  } catch {
    return { history: true, risk: true, todo: true, message: true, space: true }
  }
}
function toggleMessage(key: string, value: boolean) {
  messagePrefs.value = { ...messagePrefs.value, [key]: value }
  localStorage.setItem('eam.dash.messages', JSON.stringify(messagePrefs.value))
}
async function batchDecision(decision: 'APPROVE' | 'RETURN') {
  if (batchBusy.value || busy.value || error.value || approvalTab.value !== 'pending' || !reviewer.value) return
  const rows = pendingChanges.value.filter(row => selectedIds.value.includes(String(row.id)))
  if (!rows.length || rows.length !== selectedIds.value.length) return
  const note = comment.value.trim()
  batchNotice.value = ''; batchError.value = ''
  if (decision === 'RETURN' && !note) { batchError.value = '请填写退回意见。'; return }
  if (!window.confirm(`确认${decision === 'RETURN' ? '退回' : '通过'}所选 ${rows.length} 条变更？`)) return
  batchBusy.value = true
  let completed = 0
  try {
    for (const row of rows) {
      if (!actionable(row)) throw new Error('当前账号已无法审批该工单。')
      await api(`/governance/changes/${segment(row.id)}/decisions`, { method: 'POST', body: { decision, comment: note, round: row.round } })
      completed++
    }
  } catch (failure) {
    batchError.value = `批量处理已停止，请核对工单状态。${errorText(failure)}`
  } finally {
    selectedIds.value = []; comment.value = ''
    batchNotice.value = `已确认提交 ${completed}/${rows.length} 条评审意见。`
    await load(); batchBusy.value = false
  }
}
function toggleLayout(key: string, value: boolean) {
  layout.value = { ...layout.value, [key]: value }
  localStorage.setItem('eam.dash.layout', JSON.stringify(layout.value))
}
const actionNames: Record<string, string> = {
  CHANGE_SUBMITTED: '提交变更', CHANGE_APPROVE: '评审通过', CHANGE_RETURN: '评审退回', BASELINE_PUBLISHED: '发布基线',
  RELEASE_FAILED: '发布失败', SIMULATION_COMPLETED: '完成仿真', USER_CREATED: '创建账号', create: '创建记录', patch: '编辑记录',
}
const feedLink = (row: AuditRow) => row.entityType === 'CHANGE' ? `/governance?change=${row.entityId}` : '/governance?tab=audit'
const assetLink = (item: { id: string; domain: string }) =>
  item.domain === 'BUSINESS' ? `/business?asset=${encodeURIComponent(item.id)}` : `/it?domain=${item.domain}&asset=${encodeURIComponent(item.id)}`
const domainName = (domain: string) => domainLabels[domain as keyof typeof domainLabels] || domain

let generation = 0
async function load() {
  const request = ++generation, active = tab.value
  const needed = (...tabs: string[]) => active === 'overview' || tabs.includes(active)
  busy.value = true
  error.value = ''
  try {
    const [summary, changeRows, approvalRows, riskRows, projectRows, retirementRows, auditRows, releases, tasks, assetRows] = await Promise.all([
      active === 'overview' ? api<Overview>('/workbench/overview') : null,
      needed('pending','progress','messages') ? getList<RecordRow>('/governance/changes') : [],
      needed('pending','messages') ? getList<ApprovalItem>('/workbench/approvals') : [],
      needed('risks','messages') ? getList<RecordRow>('/operations/risks') : [],
      needed('pending','progress') ? getList<RecordRow>('/projects') : [],
      needed('pending') ? getList<RecordRow>('/operations/retirements') : [],
      needed('history') ? getList<AuditRow>('/governance/audit') : [],
      active === 'overview' ? getList<RecordRow>('/governance/baselines') : [],
      needed('pending') ? getList<RecordRow>('/operations/remediations') : [],
      active === 'risks' ? getList<Asset>('/modeling/assets') : [],
    ])
    if (request !== generation) return
    assets.value = assetRows
    baselines.value = releases
    remediations.value = tasks
    selectedIds.value = []
    overview.value = summary
    changes.value = changeRows
    approvals.value = approvalRows
    risks.value = riskRows
    projects.value = projectRows
    retirements.value = retirementRows
    audit.value = auditRows
  } catch (failure) {
    if (request === generation) error.value = errorText(failure)
  } finally {
    if (request === generation) busy.value = false
  }
}
onMounted(load)
watch(tab, () => { overview.value = null; void load() })
</script>

<template>
  <div class="dash-head">
    <div>
      <h1>{{ headings[tab] }}</h1>
      <p v-if="tab === 'overview'">{{ user?.displayName || user?.username }}，今天是 {{ new Date().toLocaleDateString('zh-CN', { year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' }) }}，查看全域架构资产与治理动态。</p>
    </div>
    <div class="button-row">
      <details v-if="tab === 'overview'" class="layout-menu">
        <summary class="button"><Settings2 :size="16" />自定义布局</summary>
        <div class="layout-pop">
          <label v-for="item in [{ key: 'risk', label: '风险预警' }, { key: 'todo', label: '我的待办' }, { key: 'message', label: '消息通知' }, { key: 'space', label: '我的空间' }]" :key="item.key">
            <input type="checkbox" :checked="layout[item.key]" @change="toggleLayout(item.key, ($event.target as HTMLInputElement).checked)">{{ item.label }}
          </label>
        </div>
      </details>
      <button class="button" :disabled="busy" @click="load"><RefreshCw :size="16" />刷新</button>
      <RouterLink v-if="tab === 'overview'" to="/reports?tab=summary" class="button">统计与导出</RouterLink>
      <RouterLink v-if="tab === 'overview'" to="/modeling?new=1" class="button primary">新建资产</RouterLink>
    </div>
  </div>

  <ResourceState :busy="busy && !overview" :error="error" @retry="load">
    <GovernanceAnalysis v-if="tab === 'risks' || tab === 'progress'" :key="tab" :mode="tab" :records="tab === 'risks' ? risks : projects" :changes="changes" :assets="assets" />
    <template v-else-if="tab === 'history'">
      <p class="muted">从最近 500 条可见治理审计中按账号筛选。接口未提供访问页面和终端 IP。</p>
      <FilteredLedger title="我的治理操作" :rows="myAudit" :columns="['操作时间','对象类型','操作行为','对象编号','操作详情']" :filters="['对象类型','操作行为']" date="操作时间" :cells="row => [row.createdAt, label(row.entityType), actionNames[String(row.action)] || row.action, row.entityId, row.details]">
        <template #action="{ row }"><RouterLink class="link" :to="feedLink(row)">查看记录</RouterLink></template>
      </FilteredLedger>
    </template>
    <template v-else-if="tab === 'messages'">
      <div class="button-row"><label v-for="(name,key) in {change:'审批与退回',risk:'高风险与重大风险'}" :key="key"><input type="checkbox" :checked="messagePrefs[key]" @change="toggleMessage(key, ($event.target as HTMLInputElement).checked)">{{ name }}</label></div>
      <p class="muted">由当前工单和风险生成，时间为工单提交或风险更新时间。已读状态保存在本机，暂无推送历史。</p>
      <FilteredLedger title="当前治理提醒" :rows="messages" :columns="['类型','内容','关联时间','状态']" :filters="['类型','状态']" date="关联时间" :cells="row => [row.type, row.title, row.at, readIds.includes(row.id) ? '已读' : '未读']">
        <template #default="{ filtered }"><div class="padded"><button class="button" :disabled="!filtered.length" @click="markRead(filtered.map(row => row.id))">筛选结果标为已读</button></div></template>
        <template #action="{ row }"><RouterLink :to="row.to" class="link" @click="markRead([row.id])">查看事项</RouterLink></template>
      </FilteredLedger>
    </template>
    <div v-else-if="tab === 'workspace'" class="dash-row">
      <section class="panel"><div class="card-head"><h2>首页侧栏 · 拖动排序，自动保存到本机</h2><button class="button" @click="resetLayout">恢复默认</button></div>
        <div v-for="(key,index) in order" :key="key" draggable="true" class="todo-row" @dragstart="dragging = key" @dragover.prevent @drop="move(dragging, index)" @dragend="dragging = ''">
          <label class="grow"><input type="checkbox" :checked="layout[key] !== false" @change="toggleLayout(key, ($event.target as HTMLInputElement).checked)">{{ sections[key as keyof typeof sections] }}</label>
          <button class="button" :disabled="!index" @click="move(key,index-1)">上移</button><button class="button" :disabled="index === order.length - 1" @click="move(key,index+1)">下移</button>
        </div>
      </section>
      <section class="panel"><div class="card-head"><h2>资产收藏分组</h2><RouterLink class="link" to="/modeling?tab=755">查找资产</RouterLink></div>
        <div class="button-row padded"><select v-model="group" aria-label="目标分组"><option value="">未分组</option><option v-for="name in Object.keys(groups)" :key="name">{{ name }}</option></select><input v-model="groupName" placeholder="新分组名称" aria-label="新分组名称"><button class="button" :disabled="!groupName.trim() && !selectedFavorites.length" @click="assignGroup">{{ groupName.trim() ? '新建并移入' : '移动所选' }}</button></div>
        <div v-for="item in favorites" :key="item.id" class="todo-row"><input v-model="selectedFavorites" type="checkbox" :value="item.id" :aria-label="item.name"><RouterLink :to="assetLink(item)" class="link grow">{{ item.name }}</RouterLink>{{ Object.keys(groups).find(name => groups[name].includes(item.id)) || '未分组' }}</div>
        <p v-if="!favorites.length" class="empty-mini">在资产详情点击星标后可分组。</p>
      </section>
    </div>
    <template v-else-if="tab === 'pending'">
      <div class="button-row">
        <button class="button primary" @click="resetBatch(); approvalTab = reviewer ? 'pending' : 'mine'; approvalOpen = true">变更中心与批量审批</button>
        <RouterLink v-for="row in todoRows.slice(1)" :key="row.label" class="button" :to="row.to">{{ row.label }} · {{ row.count }}</RouterLink>
        <RouterLink to="/governance" class="link">全部工单</RouterLink>
      </div>
      <div class="tabs"><button v-for="(name,key) in listTabs" :key="key" :aria-pressed="listTab === key" @click="listTab = key">{{ name }}</button>
        <RouterLink v-if="['ADMIN','DESIGNER'].includes(user?.role || '')" class="link" to="/modeling?tab=drafts">我的草稿</RouterLink>
      </div>
      <p class="muted">待审批包含架构变更、六模型导入与 ER 图评审。其他分类仅展示可见变更，暂无审批时限数据。</p>
      <FilteredLedger :key="listTab" :title="listTab === 'pending' ? '我的审批' : '变更工单'" :rows="pendingList" :columns="['工单编号','类型','事项','状态','提交人','轮次','规模','提交时间']" :filters="['类型','状态']" date="提交时间" :cells="approvalCells">
        <template #cell="{ column, row, value }"><Status v-if="column === '状态'" :value="row.status" /><RouterLink v-else-if="column === '事项'" class="link" :to="row.link">{{ value }}</RouterLink><template v-else>{{ value }}</template></template>
        <template #action="{ row }"><RouterLink class="button primary" :to="row.link">{{ listTab === 'pending' ? '进入评审' : '查看详情' }}</RouterLink></template>
      </FilteredLedger>
    </template>

    <template v-else>
    <section class="metrics"><div class="metric"><span>架构资产</span><strong>{{ totalAssets }}</strong></div><RouterLink class="metric" to="?tab=risks"><span>开放风险</span><strong>{{ overview?.riskCount }}</strong></RouterLink><RouterLink class="metric" to="?tab=pending"><span>我的审批</span><strong>{{ pendingApprovals.length }}</strong></RouterLink><RouterLink class="metric" to="?tab=messages"><span>未读提醒</span><strong>{{ messages.filter(item => !readIds.includes(item.id)).length }}</strong></RouterLink></section>
    <section class="kpi-grid" aria-label="架构资产概况">
      <RouterLink v-for="item in kpis" :key="item.key" :to="item.to" class="kpi-card">
        <div><div class="kpi-label">{{ item.label }}数量</div><div class="kpi-value">{{ item.value }}</div><div class="kpi-foot">占全域资产 {{ item.share }}%</div></div>
        <span class="kpi-icon"><component :is="item.icon" :size="22" /></span>
      </RouterLink>
    </section>

    <div class="dash-grid">
      <div class="dash-main">
        <div class="dash-row">
          <section class="panel chart-card">
            <div class="card-head"><h2>架构资产分布</h2><span class="muted">当前生效版本</span></div>
            <Chart :option="donutOption" height="238px" label="架构资产按域分布环形图" />
          </section>
          <section class="panel chart-card">
            <div class="card-head"><h2>变更趋势</h2><span class="muted">近 6 个月</span></div>
            <Chart :option="trendOption" height="238px" label="近六个月变更提交与发布趋势" />
          </section>
        </div>
      </div>

      <aside class="dash-rail">
        <section v-if="layout.risk" :style="{order: order.indexOf('risk')}" class="panel">
          <div class="card-head"><h2><AlertTriangle :size="16" />风险预警</h2><RouterLink to="?tab=risks" class="link">更多</RouterLink></div>
          <div class="risk-summary">
            <RouterLink to="?tab=risks" class="risk-tile high"><strong>{{ riskCounts.high }}</strong><small>高及重大风险</small></RouterLink>
            <RouterLink to="?tab=risks" class="risk-tile medium"><strong>{{ riskCounts.medium }}</strong><small>中风险</small></RouterLink>
            <RouterLink to="?tab=risks" class="risk-tile low"><strong>{{ riskCounts.low }}</strong><small>低风险</small></RouterLink>
          </div>
          <ul class="side-list">
            <li v-for="risk in topRisks" :key="risk.id"><RouterLink :to="{ path: '/governance', query: { tab: 'risks' } }"><span class="grow"><strong>{{ risk.name || risk.code }}</strong><small>{{ risk.data?.owner || '未指定责任人' }}</small></span><span class="chip" :class="`chip-${severityTone(risk.data?.severity)}`">{{ label(risk.data?.severity) + '风险' }}</span></RouterLink></li>
            <li v-if="!topRisks.length" class="empty-mini">暂无开放风险。</li>
          </ul>
        </section>

        <section v-if="layout.todo" :style="{order: order.indexOf('todo')}" class="panel">
          <div class="card-head"><h2><ClipboardCheck :size="16" />我的待办</h2><button class="link" @click="resetBatch(); approvalTab = reviewer ? 'pending' : 'mine'; approvalOpen = true">变更中心</button></div>
          <div>
            <RouterLink v-for="row in todoRows" :key="row.label" :to="row.to" class="todo-row">
              <span class="todo-icon"><component :is="row.icon" :size="16" /></span><span class="grow">{{ row.label }}</span><span class="side-count">{{ row.count }}</span>
            </RouterLink>
          </div>
        </section>

        <section v-if="layout.message" :style="{order: order.indexOf('message')}" class="panel">
          <div class="card-head"><h2><BellRing :size="16" />消息通知</h2><details class="layout-menu"><summary class="link">设置</summary><div class="layout-pop"><label><input type="checkbox" :checked="messagePrefs.change" @change="toggleMessage('change', ($event.target as HTMLInputElement).checked)">变更提醒</label><label><input type="checkbox" :checked="messagePrefs.risk" @change="toggleMessage('risk', ($event.target as HTMLInputElement).checked)">风险提醒</label></div></details></div>
          <ul class="side-list">
            <li v-for="item in messages.slice(0, 5)" :key="item.id"><RouterLink :to="item.to"><span class="grow"><strong>{{ item.title }}</strong><small>{{ time(item.at) }}</small></span><span class="chip" :class="`chip-${item.tone}`">提醒</span></RouterLink></li>
            <li v-if="!messages.length" class="empty-mini">暂无治理提醒。</li>
          </ul>
        </section>

        <section v-if="layout.history" :style="{order: order.indexOf('history')}" class="panel">
          <div class="card-head"><h2><FilePenLine :size="16" />我的操作</h2><RouterLink to="/admin?tab=audit" class="link">审计</RouterLink></div>
          <ul class="side-list"><li v-for="row in myAudit.slice(0, 5)" :key="String(row.id)"><RouterLink :to="feedLink(row)"><span class="grow"><strong>{{ actionNames[String(row.action)] || row.action }}</strong><small>{{ time(row.createdAt) }}</small></span></RouterLink></li><li v-if="!myAudit.length" class="empty-mini">暂无个人操作记录。</li></ul>
        </section>
        <section v-if="layout.space" :style="{order: order.indexOf('space')}" class="panel">
          <div class="card-head"><h2><Star :size="16" />我的空间</h2><RouterLink to="/modeling?tab=755" class="link">资产查询</RouterLink></div>
          <div v-if="favorites.length" class="space-list">
            <RouterLink v-for="item in favorites.slice(0, 5)" :key="item.id" :to="assetLink(item)" class="space-item"><Star :size="14" />{{ item.name }}<small>{{ domainName(item.domain) }}</small></RouterLink>
          </div>
          <p v-else class="empty-mini">在资产详情点击星标，收藏常用资产。</p>
        </section>
      </aside>
    </div>

    <div class="dash-bottom">
      <section class="panel">
        <div class="card-head"><h2>近期治理动态</h2><RouterLink to="/governance?tab=audit" class="link">审计追溯</RouterLink></div>
        <div v-if="feed.length" class="table-scroll"><table class="feed"><thead><tr><th>时间</th><th>事件</th><th>类型</th><th>发起人</th></tr></thead><tbody><tr v-for="row in feed" :key="String(row.id)"><td>{{ time(row.createdAt) }}</td><td><RouterLink class="link" :to="feedLink(row)">{{ actionNames[String(row.action)] || row.action }}</RouterLink></td><td>{{ label(row.entityType) }}</td><td>{{ row.actor || '—' }}</td></tr></tbody></table></div>
        <p v-else class="empty-mini">暂无治理动态。</p>
      </section>
      <section class="panel">
        <div class="card-head"><h2>重点建设进度</h2><RouterLink to="/projects" class="link">全部项目</RouterLink></div>
        <div v-if="progressRows.length" class="progress-list">
          <div v-for="row in progressRows" :key="row.id" class="progress-row">
            <strong>{{ row.name }}</strong><span class="muted">{{ label(row.status) }}</span>
            <small>可见关联变更 · {{ row.summary }}<span v-if="row.plan"> · 计划结束 {{ row.plan }}</span></small>
            <span v-if="row.percent !== null" class="muted">发布率 {{ row.percent }}%</span>
            <span v-if="row.percent !== null" class="bar-track"><i :style="{ width: `${row.percent}%` }"></i></span>
          </div>
        </div>
        <p v-else class="empty-mini">暂无项目。</p>
      </section>
    </div>
    </template>
  </ResourceState>
  <el-dialog v-model="approvalOpen" title="审批待办中心" class="workspace-dialog" :before-close="(done: () => void) => { if (!batchBusy) done() }">
    <div class="tabs" aria-label="待办状态">
      <button v-if="reviewer" :disabled="batchBusy" :aria-pressed="approvalTab === 'pending'" @click="resetBatch(); approvalTab = 'pending'">待我审批</button>
      <button v-for="item in [{ key: 'mine', title: '我提交的' }, { key: 'returned', title: '退回给我' }, { key: 'done', title: '已发布' }]" :key="item.key" :disabled="batchBusy" :aria-pressed="approvalTab === item.key" @click="resetBatch(); approvalTab = item.key">{{ item.title }}</button>
      <RouterLink v-if="!batchBusy && ['ADMIN','DESIGNER'].includes(user?.role || '')" class="link" to="/modeling?tab=drafts">我的草稿</RouterLink>
    </div>
    <p v-if="batchNotice" role="status">{{ batchNotice }}</p>
    <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
    <p v-if="batchError" class="inline-error" role="alert">{{ batchError }}</p>
    <div class="table-scroll"><table><thead><tr><th>选择</th><th>变更资产</th><th>状态</th><th>申请人</th><th>提交时间</th></tr></thead><tbody><tr v-for="row in approvalRows" :key="row.id"><td><input v-if="approvalTab === 'pending' && actionable(row)" :disabled="batchBusy || busy || !!error" v-model="selectedIds" type="checkbox" :value="String(row.id)" :aria-label="`选择 ${row.name}`"></td><td><RouterLink class="link" :to="{ path: '/governance', query: { change: row.id } }">{{ row.name || row.id }}</RouterLink><small>{{ row.reason }}</small></td><td><Status :value="row.status" /></td><td>{{ row.author }}</td><td>{{ time(row.createdAt) }}</td></tr><tr v-if="!approvalRows.length"><td colspan="5" class="muted">该分类暂无工单。</td></tr></tbody></table></div>
    <template v-if="approvalTab === 'pending' && importApprovals.length">
      <h4 style="margin: 14px 0 6px;">六模型导入与 ER 图评审批次</h4>
      <div class="table-scroll"><table><thead><tr><th>类型</th><th>待审批批次</th><th>状态</th><th>提交人</th><th>规模</th><th>提交时间</th><th>操作</th></tr></thead><tbody>
        <tr v-for="item in importApprovals" :key="item.id"><td><span class="chip chip-neutral">{{ sourceLabel(item.source) }}</span></td><td>{{ item.title }}</td><td><Status :value="item.status" /></td><td>{{ item.author }}</td><td><small>{{ item.itemCount || 0 }} 项 / {{ item.linkCount || 0 }} 关系 / {{ item.issueCount || 0 }} 问题</small></td><td>{{ time(item.createdAt) }}</td><td><RouterLink class="button primary" :to="item.link">去评审</RouterLink></td></tr>
      </tbody></table></div>
    </template>
    <div class="dialog-actions">
      <button class="button" :disabled="batchBusy" @click="approvalOpen = false">关闭</button>
      <template v-if="reviewer && approvalTab === 'pending' && !error">
        <input v-model="comment" maxlength="2000" :disabled="batchBusy" aria-label="批量评审意见" placeholder="评审意见（退回必填）">
        <button class="button" :disabled="!selectedIds.length || batchBusy || busy" @click="batchDecision('RETURN')">批量退回</button>
        <button class="button primary" :disabled="!selectedIds.length || batchBusy || busy" @click="batchDecision('APPROVE')">{{ batchBusy ? '处理中…' : '批量通过' }}</button>
      </template>
    </div>
  </el-dialog>
</template>

<style scoped>
.layout-menu { position: relative; }
.layout-menu summary { list-style: none; cursor: pointer; }
.layout-menu summary::-webkit-details-marker { display: none; }
.layout-pop { position: absolute; right: 0; top: calc(100% + 8px); z-index: 30; min-width: 168px; background: #fff; border: 1px solid var(--line); border-radius: 10px; box-shadow: var(--overlay); padding: 10px 12px; display: grid; gap: 8px; }
.layout-pop label { display: flex; align-items: center; gap: 8px; font-size: 13px; color: var(--ink); }
</style>
