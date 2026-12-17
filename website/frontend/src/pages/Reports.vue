<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { titles } from '../navigation'
import { type Asset } from '../api'
import AssetStatistics from './AssetStatistics.vue'
import FilteredLedger from './FilteredLedger.vue'
import GovernanceAnalysis from './GovernanceAnalysis.vue'
import type { EChartsOption } from 'echarts'
import { Download, RefreshCw } from 'lucide-vue-next'
import { api, errorText, exportReport, getList, isData, type Overview, type RecordRow } from '../api'
import { domainLabels, label, time } from '../ui'
import Chart from '../Chart.vue'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'

import { useRoute, useRouter } from 'vue-router'

const route = useRoute(), router = useRouter(), refresh = ref(0)
const tab = computed({
  get: () => String(route.query.tab || 'summary'),
  set: value => { void router.replace({ query: { ...route.query, tab: value } }) },
})
const kind = ref('assets'), exporting = ref(false), notice = ref(''), failure = ref('')
const scheduledExport = computed(() => tab.value === 'report-schedules' && route.query.view === 'export')
const summary = ref<(Overview & { baselineId?: string }) | null>(null)
const changes = ref<RecordRow[]>([]), risks = ref<RecordRow[]>([])
const busy = ref(false), error = ref('')
const headings: Record<string,string> = { summary: titles[629], designer: titles[636], 'report-schedules': titles[641], health: titles[646], progress: titles[651], risks: titles[656], compliance: titles[898], dimensions: titles[930], trends: titles[935], regions: titles[940], 'report-dashboards': '已保存看板' }
const template = ref('summary')
const templates = { summary: '治理概览', assets: '资产存量', changes: '变更工单', risks: '风险台账', compliance: '合规巡检', progress: '项目建设', costs: '资源成本', baselines: '发布基线' }
const mode = computed(() => tab.value === 'summary' ? template.value : tab.value)
const assets = ref<Asset[]>([]), records = ref<RecordRow[]>([])
const period = ref('月')
const trends = computed(() => {
  const buckets = new Map<string, { key: string; created: number; approved: number; returned: number }>()
  for (const row of records.value) {
    if (!['CHANGE_SUBMITTED','CHANGE_APPROVE','CHANGE_RETURN'].includes(String(row.action))) continue
    const date = new Date(String(row.createdAt))
    if (!Number.isFinite(date.getTime())) continue
    const key = String(date.getFullYear()) + (period.value === '月' ? `-${String(date.getMonth()+1).padStart(2,'0')}` : period.value === '季度' ? ` Q${Math.floor(date.getMonth()/3)+1}` : '')
    const item = buckets.get(key) || { key, created: 0, approved: 0, returned: 0 }
    if (row.action === 'CHANGE_SUBMITTED') item.created++
    else if (row.action === 'CHANGE_APPROVE') item.approved++
    else item.returned++
    buckets.set(key,item)
  }
  return [...buckets.values()].sort((a,b) => a.key.localeCompare(b.key))
})
const reviewChart = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'axis' }, legend: {}, toolbox: { feature: { saveAsImage: {} } },
  xAxis: { type: 'category', data: trends.value.map(row => row.key) }, yAxis: { type: 'value', minInterval: 1 },
  series: [{ name: '变更提交', type: 'line', data: trends.value.map(row => row.created) }, { name: '评审通过', type: 'bar', data: trends.value.map(row => row.approved) }, { name: '评审退回', type: 'bar', data: trends.value.map(row => row.returned) }],
}))
interface Widget { id: string; type: string; title: string }
const widgets = ref<Widget[]>(loadWidgets())
const dashboardTitle = ref('自定义治理看板'), preview = ref<HTMLElement>()
async function fullscreen() {
  try { await preview.value?.requestFullscreen() } catch (error) { dashboardError.value = errorText(error) }
}
const dragIndex = ref<number | null>(null)
const savingDashboard = ref(false), dashboardMessage = ref(''), dashboardError = ref('')
function loadWidgets(): Widget[] {
  try { const value = JSON.parse(localStorage.getItem('eam.dash.widgets') || '[]'); return Array.isArray(value) ? value : [] } catch { return [] }
}
function saveWidgets() { localStorage.setItem('eam.dash.widgets', JSON.stringify(widgets.value)) }
function addWidget(type: string) {
  const names: Record<string, string> = { kpi: '指标卡', donut: '资产分布', bar: '工单状态', line: '变更趋势', table: '明细表' }
  widgets.value = [...widgets.value, { id: `${type}-${Date.now()}`, type, title: names[type] || '图表' }]
  saveWidgets()
}
function removeWidget(id: string) { widgets.value = widgets.value.filter(widget => widget.id !== id); saveWidgets() }
function drop(index: number) {
  if (dragIndex.value === null || dragIndex.value === index) return
  const next = [...widgets.value]
  const [moved] = next.splice(dragIndex.value, 1)
  next.splice(index, 0, moved)
  widgets.value = next; dragIndex.value = null; saveWidgets()
}
async function saveDashboard() {
  savingDashboard.value = true; dashboardError.value = ''; dashboardMessage.value = ''
  try {
    await api('/operations/report-dashboards', { method: 'POST', body: { code: `DASH-${Date.now()}`, name: dashboardTitle.value, description: '看板设计器保存', data: { title: dashboardTitle.value, metricCodes: widgets.value.map(widget => widget.type), layout: 'GRID', refreshMinutes: 60 } } })
    dashboardMessage.value = '看板已保存到“已保存看板”。'
  } catch (failure) { dashboardError.value = errorText(failure) } finally { savingDashboard.value = false }
}
const kinds = [{ key: 'assets', label: '资产存量' }, { key: 'changes', label: '变更工单' }, { key: 'baselines', label: '发布基线' }, { key: 'risks', label: '风险台账' }, { key: 'summary', label: '治理概览' }]
const domains = ['BUSINESS', 'APPLICATION', 'DATA', 'TECHNOLOGY', 'INTEGRATION']
const domainCounts = computed<Record<string, number>>(() => (summary.value?.counts?.assetsByDomain as Record<string, number>) ?? {})
const statusCounts = computed(() => {
  const map: Record<string, number> = {}
  for (const change of changes.value) map[String(change.status)] = (map[String(change.status)] ?? 0) + 1
  return map
})
const riskCounts = computed(() => {
  const map: Record<string, number> = { HIGH: 0, MEDIUM: 0, LOW: 0 }
  for (const risk of risks.value) if (risk.status !== 'CLOSED') {
    const severity = risk.data?.severity === 'CRITICAL' ? 'HIGH' : String(risk.data?.severity)
    map[severity] = (map[severity] ?? 0) + 1
  }
  return map
})
const donutOption = computed<EChartsOption>(() => ({
  toolbox: { feature: { saveAsImage: {} } },
  tooltip: { trigger: 'item', formatter: '{b}：{c}（{d}%）' },
  legend: { bottom: 0, icon: 'circle', itemWidth: 9, itemHeight: 9, textStyle: { color: '#7a8699', fontSize: 12 } },
  color: ['#f58220', '#ffa940', '#ffc069', '#ffd8a8', '#ffe7ba'],
  series: [{ type: 'pie', radius: ['50%', '72%'], center: ['50%', '44%'], label: { show: false }, itemStyle: { borderColor: '#fff', borderWidth: 2 }, data: domains.map(domain => ({ name: domainLabels[domain as keyof typeof domainLabels], value: domainCounts.value[domain] ?? 0 })) }],
}))
const statusOption = computed<EChartsOption>(() => ({
  toolbox: { feature: { saveAsImage: {} } },
  tooltip: { trigger: 'axis' },
  grid: { left: 38, right: 14, top: 24, bottom: 34 },
  xAxis: { type: 'category', data: Object.keys(statusCounts.value).map(label), axisLabel: { color: '#7a8699', interval: 0, rotate: 20 }, axisLine: { lineStyle: { color: '#e5e8ee' } } },
  yAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#f0f2f5' } }, axisLabel: { color: '#7a8699' } },
  series: [{ type: 'bar', barWidth: 22, itemStyle: { color: '#f58220', borderRadius: [4, 4, 0, 0] }, data: Object.values(statusCounts.value) }],
}))
const riskOption = computed<EChartsOption>(() => ({
  toolbox: { feature: { saveAsImage: {} } },
  tooltip: { trigger: 'item', formatter: '{b}：{c}' },
  legend: { bottom: 0, icon: 'circle', itemWidth: 9, itemHeight: 9, textStyle: { color: '#7a8699', fontSize: 12 } },
  color: ['#d93026', '#d48806', '#4b7bb5'],
  series: [{ type: 'pie', radius: ['48%', '70%'], center: ['50%', '44%'], label: { show: false }, itemStyle: { borderColor: '#fff', borderWidth: 2 }, data: [{ name: '高及重大风险', value: riskCounts.value.HIGH }, { name: '中风险', value: riskCounts.value.MEDIUM }, { name: '低风险', value: riskCounts.value.LOW }] }],
}))
const trendOption = computed<EChartsOption>(() => {
  const months: { key: string; label: string }[] = []
  const now = new Date()
  for (let index = 5; index >= 0; index--) {
    const date = new Date(now.getFullYear(), now.getMonth() - index, 1)
    months.push({ key: `${date.getFullYear()}-${date.getMonth()}`, label: `${date.getMonth() + 1}月` })
  }
  return {
    toolbox: { feature: { saveAsImage: {} } },
  tooltip: { trigger: 'axis' },
    grid: { left: 34, right: 14, top: 24, bottom: 24 },
    xAxis: { type: 'category', data: months.map(month => month.label), axisLine: { lineStyle: { color: '#e5e8ee' } }, axisLabel: { color: '#7a8699' } },
    yAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#f0f2f5' } }, axisLabel: { color: '#7a8699' } },
    series: [{ type: 'line', smooth: true, symbolSize: 6, data: months.map(month => changes.value.filter(change => {
      if (!change.createdAt) return false
      const date = new Date(String(change.createdAt))
      return `${date.getFullYear()}-${date.getMonth()}` === month.key
    }).length), lineStyle: { width: 2.5, color: '#f58220' }, itemStyle: { color: '#f58220' }, areaStyle: { color: 'rgba(245,130,32,0.10)' } }],
  }
})
const rows = computed(() => Object.entries(summary.value?.counts ?? {}).map(([key, counts]) => ({ title: key === 'assetsByDomain' ? '架构域资产分布' : key === 'changesByStatus' ? '工单状态分布' : key, items: isData(counts) ? Object.entries(counts) : [] })))
const endpoints: Record<string,string> = { progress: '/projects', trends: '/governance/audit', compliance: '/operations/compliance-runs', regions: '/operations/cross-border', baselines: '/governance/baselines', costs: '/operations/tech-costs' }
let generation = 0
async function load() {
  const request = ++generation, key = mode.value
  busy.value = true; error.value = ''
  const overviewMode = ['summary','designer'].includes(key)
  const needsAssets = ['assets','dimensions','regions','compliance','health','risks'].includes(key)
  try {
    const [overview, changeRows, riskRows, assetRows, detail] = await Promise.all([
      overviewMode ? api<Overview>('/reporting/summary') : null,
      overviewMode || ['changes','progress'].includes(key) ? getList<RecordRow>('/governance/changes') : [],
      overviewMode || needsAssets ? getList<RecordRow>('/operations/risks') : [],
      needsAssets ? getList<Asset>('/modeling/assets') : [],
      endpoints[key] ? getList<RecordRow>(endpoints[key]) : [],
    ])
    if (request !== generation) return
    summary.value = overview; changes.value = changeRows; risks.value = riskRows; assets.value = assetRows; records.value = detail
    refresh.value++
  } catch (failure) { if (request === generation) error.value = errorText(failure) } finally { if (request === generation) busy.value = false }
}
watch(tab, () => { template.value = 'summary' })
watch(mode, load, { immediate: true })
async function download() { exporting.value = true; failure.value = ''; notice.value = ''; try { notice.value = await exportReport(kind.value) } catch (error) { failure.value = errorText(error) } finally { exporting.value = false } }
</script>

<template>
  <header class="page-heading"><div><h1>{{ scheduledExport ? titles[945] : headings[tab] || headings.summary }}</h1><p v-if="scheduledExport">在报表计划中设置报表类型、格式与执行周期，打开计划查看调度记录。入队状态仅表示任务已提交。</p><p v-else-if="tab === 'report-schedules'">支持周期、时区、文件格式与启停配置。当前接口未提供收件人、邮件投递和签收记录。</p></div><button class="button" :disabled="busy" @click="load()"><RefreshCw :size="16" />刷新</button></header>
  <div v-if="tab === 'summary'" class="tabs module-tabs" aria-label="专项报表"><button v-for="(name,key) in templates" :key="key" :aria-pressed="template === key" @click="template = key">{{ name }}</button></div>
  <div v-if="['designer','report-dashboards'].includes(tab)" class="tabs module-tabs"><button :aria-pressed="tab === 'designer'" @click="tab = 'designer'">看板设计器</button><button :aria-pressed="tab === 'report-dashboards'" @click="tab = 'report-dashboards'">已保存看板</button></div>
  <ResourceState v-if="busy || error" :busy="busy" :error="error" @retry="load" />
  <template v-else-if="tab === 'report-schedules'">
    <section v-if="scheduledExport" class="panel">
      <div class="panel-heading"><h2>立即导出</h2><div class="button-row">
        <select v-model="kind" aria-label="报表类型"><option v-for="item in kinds" :key="item.key" :value="item.key">{{ item.label }}</option></select>
        <button class="button primary" :disabled="exporting" @click="download"><Download :size="16" />导出 CSV</button>
      </div></div>
      <p v-if="failure" class="padded inline-error" role="alert">{{ failure }}</p><p v-if="notice" class="padded" role="status">{{ notice }}</p>
    </section>
    <Operations :key="refresh" collection="report-schedules" />
  </template>
  <Operations v-else-if="tab === 'report-dashboards'" :key="refresh" collection="report-dashboards" />
  <GovernanceAnalysis v-else-if="mode === 'risks' || mode === 'progress'" report :mode="mode" :records="mode === 'risks' ? risks : records" :assets="assets" :changes="changes" />
  <AssetStatistics v-else-if="['assets','health','compliance','dimensions','regions'].includes(mode)" :key="mode" :mode="mode === 'assets' ? 'summary' : mode" :assets="assets" :risks="risks" :records="records" />
  <template v-else-if="mode === 'trends'">
    <section class="panel chart-card"><div class="card-head"><h2>变更提交与评审次数</h2><select v-model="period" aria-label="汇总周期"><option>月</option><option>季度</option><option>年</option></select></div>
      <p class="muted">按最近 500 条可见治理审计中的事件时间统计，重复提交按次计数。通过率为通过次数除以通过与退回总次数。</p>
      <Chart v-if="trends.length" :option="reviewChart" label="评审趋势" />
    </section>
    <FilteredLedger title="各期评审通过率" :rows="trends" :columns="['周期','变更提交','通过','退回','评审通过率']" :cells="row => [row.key,row.created,row.approved,row.returned,row.approved+row.returned ? `${(100*row.approved/(row.approved+row.returned)).toFixed(1)}%` : '—']" />
  </template>
  <FilteredLedger v-else-if="mode === 'changes'" title="变更工单" preset="changes" :rows="changes" :columns="['工单','原因','申请人','状态','轮次','提交时间']" :filters="['状态','申请人']" date="提交时间" :cells="row => [row.name || row.id,row.reason,row.author,label(row.status),row.round,row.createdAt]" />
  <FilteredLedger v-else-if="mode === 'baselines'" title="发布基线" preset="baselines" :rows="records" :columns="['基线','关联变更','发布时间']" date="发布时间" :cells="row => [row.name || row.id,row.changeId,row.publishedAt]" />
  <FilteredLedger v-else-if="mode === 'costs'" title="技术资源成本" preset="costs" :rows="records" :columns="['名称','组件编号','类型','金额','币种','起始日期','截止日期','状态']" date="起始日期" :filters="['类型','币种','状态']" :cells="row => [row.name,row.data?.componentAssetId,row.data?.costType,row.data?.amount,row.data?.currency,row.data?.periodStart,row.data?.periodEnd,label(row.status)]" />
  <section v-else-if="tab === 'designer'" class="panel">
    <div class="panel-heading"><div><h2>看板设计器</h2><p>拖拽排序组件，配置后保存为报表看板。</p></div><div class="button-row"><input v-model.trim="dashboardTitle" aria-label="看板名称" placeholder="看板名称"><button class="button" :disabled="!widgets.length" @click="fullscreen">全屏预览</button><button class="button primary" :disabled="savingDashboard || !widgets.length || !dashboardTitle" @click="saveDashboard">{{ savingDashboard ? '保存中…' : '保存看板' }}</button></div></div>
    <div class="designer-palette"><button v-for="type in ['kpi','donut','bar','line','table']" :key="type" class="button" @click="addWidget(type)">+ {{ ({ kpi: '指标卡', donut: '资产分布', bar: '工单状态', line: '变更趋势', table: '明细表' } as Record<string,string>)[type] }}</button></div>
    <p v-if="dashboardError" class="padded inline-error" role="alert">{{ dashboardError }}</p><p v-if="dashboardMessage" class="padded" role="status">{{ dashboardMessage }}</p>
    <div ref="preview" class="designer-grid">
      <h2>{{ dashboardTitle }}</h2>
      <div v-for="(widget, index) in widgets" :key="widget.id" class="designer-card" draggable="true" @dragstart="dragIndex = index" @dragover.prevent @drop="drop(index)">
        <div class="designer-head"><strong>{{ widget.title }}</strong><button class="icon-button" aria-label="删除组件" @click="removeWidget(widget.id)">×</button></div>
        <div v-if="widget.type === 'kpi'" class="designer-kpi">{{ summary?.assetCount ?? '—' }}<small>架构资产</small></div>
        <Chart v-else-if="widget.type === 'donut'" :option="donutOption" height="180px" label="资产分布预览" />
        <Chart v-else-if="widget.type === 'bar'" :option="statusOption" height="180px" label="工单状态预览" />
        <Chart v-else-if="widget.type === 'line'" :option="trendOption" height="180px" label="变更趋势预览" />
        <table v-else class="feed"><thead><tr><th>分类</th><th>数量</th></tr></thead><tbody><tr v-for="row in rows" :key="row.title"><td>{{ row.title }}</td><td>{{ row.items.length }}</td></tr></tbody></table>
      </div>
      <p v-if="!widgets.length" class="empty-mini">从上方添加组件开始设计看板。</p>
    </div>
  </section>
  <template v-else>
    <ResourceState :busy="busy && !summary" :error="error" @retry="load">
      <section v-if="summary" class="metrics"><div v-for="([name, value]) in [['架构资产', summary.assetCount], ['待评审', summary.pendingCount], ['发布基线', summary.baselineCount], ['开放风险', summary.riskCount]]" :key="name" class="metric"><span>{{ name }}</span><strong>{{ value }}</strong></div></section>
      <div class="dash-row">
        <section class="panel chart-card"><div class="card-head"><h2>资产域分布</h2><span class="muted">当前生效</span></div><Chart :option="donutOption" height="250px" label="资产域分布" /></section>
        <section class="panel chart-card"><div class="card-head"><h2>工单状态</h2><span class="muted">全部变更</span></div><Chart :option="statusOption" height="250px" label="工单状态分布" /></section>
      </div>
      <div class="dash-row">
        <section class="panel chart-card"><div class="card-head"><h2>风险等级</h2><span class="muted">开放风险</span></div><Chart :option="riskOption" height="250px" label="风险等级分布" /></section>
        <section class="panel chart-card"><div class="card-head"><h2>变更趋势</h2><span class="muted">近 6 个月</span></div><Chart :option="trendOption" height="250px" label="变更趋势" /></section>
      </div>
      <div class="workbench-grid"><section v-for="row in rows" :key="row.title" class="panel"><div class="panel-heading"><h2>{{ row.title }}</h2></div><div class="table-scroll"><table><thead><tr><th>分类</th><th>数量</th></tr></thead><tbody><tr v-for="[key, value] in row.items" :key="key"><td>{{ domainLabels[key as keyof typeof domainLabels] || label(key) }}</td><td>{{ value }}</td></tr></tbody></table></div></section></div>
    </ResourceState>
    <section class="panel"><div class="panel-heading"><div><h2>报表导出</h2><p>统计时点 {{ time(summary?.asOf) }}</p></div><div class="button-row"><select v-model="kind" aria-label="报表类型"><option v-for="item in kinds" :key="item.key" :value="item.key">{{ item.label }}</option></select><button class="button primary" :disabled="exporting" @click="download"><Download :size="16" />导出 CSV</button></div></div><p v-if="failure" class="padded inline-error" role="alert">{{ failure }}</p><p v-if="notice" class="padded" role="status">{{ notice }}</p></section>
  </template>

</template>

<style scoped>
.designer-palette { display: flex; gap: 8px; padding: 10px 16px; border-bottom: 1px solid var(--line); flex-wrap: wrap; }
.designer-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(240px, 1fr)); gap: 12px; padding: 16px; }
.designer-grid h2 { grid-column: 1 / -1; }
.designer-grid:fullscreen { background: white; overflow: auto; align-content: start; grid-template-columns: repeat(auto-fit,minmax(min(380px,100%), 1fr)); }
.designer-grid:fullscreen .icon-button { display: none; }
.designer-card { border: 1px solid var(--line); border-radius: 9px; background: #fff; padding: 10px; cursor: grab; }
.designer-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px; }
.designer-kpi { font-size: 34px; font-weight: 600; color: var(--action); }
.designer-kpi small { display: block; font-size: 12px; line-height: 18px; color: var(--muted); margin-top: 2px; }
</style>
