<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { RefreshCw } from 'lucide-vue-next'
import type { EChartsOption } from 'echarts'
import { api, errorText, exportReport, getList, type Asset, type Overview, type RecordRow } from '../api'
import { titles } from '../navigation'
import Chart from '../Chart.vue'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
import AssetStatistics from './AssetStatistics.vue'
import GovernanceAnalysis from './GovernanceAnalysis.vue'
import FilteredLedger from './FilteredLedger.vue'
import ReportLibrary from './ReportLibrary.vue'
import ReportStudio from './ReportStudio.vue'
import ReportTrends from './ReportTrends.vue'
import ArchitectureGraph from '../ArchitectureGraph.vue'

const route = useRoute(), refresh = ref(0)
const tab = computed(() => String(route.query.tab || 'summary'))
const scheduledExport = computed(() => tab.value === 'report-schedules' && route.query.view === 'export')
const headings: Record<string,string> = { summary: titles[629], designer: titles[636], 'report-schedules': titles[641], health: titles[646], progress: titles[651], risks: titles[656], compliance: titles[898], dimensions: titles[930], trends: titles[935], regions: titles[940], 'report-dashboards': '已保存看板', matrix: '关系矩阵' }
const kind = ref('assets'), exporting = ref(false), notice = ref(''), failure = ref('')
const kinds = { assets:'资产存量',changes:'变更工单',baselines:'发布基线',risks:'风险台账',summary:'治理概览' }
const assets = ref<Asset[]>([]), changes = ref<RecordRow[]>([]), risks = ref<RecordRow[]>([]), records = ref<RecordRow[]>([])
const overview = ref<Overview>(), busy = ref(false), error = ref(''), period = ref('月')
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
const endpoints: Record<string,string> = {progress:'/projects',trends:'/governance/audit',compliance:'/operations/compliance-runs',regions:'/operations/cross-border'}
let generation = 0
async function load() {
  const request = ++generation, key = tab.value
  busy.value = true; error.value = ''; notice.value = ''; failure.value = ''
  const needAssets = ['dimensions','regions','compliance','risks','progress'].includes(key)
  try {
    const [summary,changeRows,riskRows,assetRows,detail] = await Promise.all([
      key === 'summary' ? api<Overview>('/reporting/summary') : undefined,
      key === 'progress' ? getList<RecordRow>('/governance/changes') : [],
      needAssets ? getList<RecordRow>('/operations/risks') : [],
      needAssets ? getList<Asset>('/modeling/assets?projection=summary') : [],
      endpoints[key] ? getList<RecordRow>(endpoints[key]) : [],
    ])
    if (request !== generation) return
    overview.value=summary; changes.value=changeRows; risks.value=riskRows; assets.value=assetRows; records.value=detail; refresh.value++
  } catch (e) { if (request === generation) error.value = errorText(e) } finally { if (request === generation) busy.value = false }
}
watch(tab, load, { immediate: true })
async function download() { exporting.value = true; failure.value = ''; notice.value = ''; try { notice.value = await exportReport(kind.value) } catch (error) { failure.value = errorText(error) } finally { exporting.value = false } }
</script>

<template>
  <header class="page-heading"><h1>{{ scheduledExport ? titles[945] : headings[tab] || headings.summary }}</h1><button class="button" :disabled="busy" @click="load"><RefreshCw :size="16" />刷新</button></header>
  <ResourceState v-if="busy || error" :busy="busy" :error="error" @retry="load" />
  <ArchitectureGraph v-else-if="tab === 'matrix'" :matrix="true" :refresh="refresh" />
  <template v-else-if="['designer','report-dashboards','report-schedules'].includes(tab)">
    <section v-if="scheduledExport" class="panel padded">
      <div class="button-row"><select v-model="kind" aria-label="报表类型"><option v-for="(item,key) in kinds" :key="key" :value="key">{{ item }}</option></select>
      <button class="button primary" :disabled="exporting" @click="download">立即导出 CSV</button></div>
      <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p><p v-if="notice" role="status">{{ notice }}</p>
    </section>
    <ReportStudio :key="refresh" :schedule="tab === 'report-schedules'" />
    <details><summary>原有{{ tab === 'report-schedules' ? '调度计划与入队记录（不投递）' : '看板发布台账' }}</summary><Operations :collection="tab === 'report-schedules' ? 'report-schedules' : 'report-dashboards'" /></details>
  </template>
  <template v-else-if="tab === 'risks' || tab === 'progress'">
    <ReportTrends :key="refresh" :risk="tab==='risks'" />
    <GovernanceAnalysis report :mode="tab" :records="tab === 'risks' ? risks : records" :assets="assets" :changes="changes" @changed="load" />
  </template>
  <AssetStatistics v-else-if="['health','compliance','dimensions','regions'].includes(tab)" :key="tab" :mode="tab" :assets="assets" :risks="risks" :records="records" />
  <template v-else-if="tab === 'trends'">
    <section class="panel chart-card"><div class="card-head"><h2>变更提交与评审次数</h2><select v-model="period" aria-label="汇总周期"><option>月</option><option>季度</option><option>年</option></select></div>
      <p class="muted">按最近 500 条可见治理审计中的事件时间统计，重复提交按次计数。通过率为通过次数除以通过与退回总次数。</p>
      <Chart v-if="trends.length" :option="reviewChart" label="评审趋势" />
    </section>
    <FilteredLedger title="各期评审通过率" :rows="trends" :columns="['周期','变更提交','通过','退回','评审通过率']" :cells="row => [row.key,row.created,row.approved,row.returned,row.approved+row.returned ? `${(100*row.approved/(row.approved+row.returned)).toFixed(1)}%` : '—']" />
  </template>
  <template v-else>
    <section v-if="overview" class="metrics"><div v-for="([name,value]) in [['架构资产',overview.assetCount],['待评审',overview.pendingCount],['发布基线',overview.baselineCount],['风险总数',overview.riskCount]]" :key="name" class="metric"><span>{{ name }}</span><strong>{{ value }}</strong></div></section>
    <ReportLibrary :key="refresh" :health="tab === 'health'" />
  </template>
</template>
