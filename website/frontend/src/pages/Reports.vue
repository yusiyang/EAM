<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import type { EChartsOption } from 'echarts'
import { Download, RefreshCw } from 'lucide-vue-next'
import { api, errorText, exportReport, getList, isData, type Overview, type RecordRow } from '../api'
import { domainLabels, label, time } from '../ui'
import Chart from '../Chart.vue'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'

const tab = ref('summary'), kind = ref('assets'), exporting = ref(false), notice = ref(''), failure = ref('')
const summary = ref<(Overview & { baselineId?: string }) | null>(null)
const changes = ref<RecordRow[]>([]), risks = ref<RecordRow[]>([])
const busy = ref(false), error = ref('')
const tabs = [{ key: 'summary', label: '治理指标' }, { key: 'report-schedules', label: '报表计划' }, { key: 'report-dashboards', label: '报表看板' }] as const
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
  for (const risk of risks.value) if (risk.status !== 'CLOSED') map[String(risk.data?.severity)] = (map[String(risk.data?.severity)] ?? 0) + 1
  return map
})
const donutOption = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'item', formatter: '{b}：{c}（{d}%）' },
  legend: { bottom: 0, icon: 'circle', itemWidth: 9, itemHeight: 9, textStyle: { color: '#7a8699', fontSize: 12 } },
  color: ['#f58220', '#ffa940', '#ffc069', '#ffd8a8', '#ffe7ba'],
  series: [{ type: 'pie', radius: ['50%', '72%'], center: ['50%', '44%'], label: { show: false }, itemStyle: { borderColor: '#fff', borderWidth: 2 }, data: domains.map(domain => ({ name: domainLabels[domain as keyof typeof domainLabels], value: domainCounts.value[domain] ?? 0 })) }],
}))
const statusOption = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'axis' },
  grid: { left: 38, right: 14, top: 24, bottom: 34 },
  xAxis: { type: 'category', data: Object.keys(statusCounts.value).map(label), axisLabel: { color: '#7a8699', interval: 0, rotate: 20 }, axisLine: { lineStyle: { color: '#e5e8ee' } } },
  yAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#f0f2f5' } }, axisLabel: { color: '#7a8699' } },
  series: [{ type: 'bar', barWidth: 22, itemStyle: { color: '#f58220', borderRadius: [4, 4, 0, 0] }, data: Object.values(statusCounts.value) }],
}))
const riskOption = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'item', formatter: '{b}：{c}' },
  legend: { bottom: 0, icon: 'circle', itemWidth: 9, itemHeight: 9, textStyle: { color: '#7a8699', fontSize: 12 } },
  color: ['#d93026', '#d48806', '#4b7bb5'],
  series: [{ type: 'pie', radius: ['48%', '70%'], center: ['50%', '44%'], label: { show: false }, itemStyle: { borderColor: '#fff', borderWidth: 2 }, data: [{ name: '高风险', value: riskCounts.value.HIGH }, { name: '中风险', value: riskCounts.value.MEDIUM }, { name: '低风险', value: riskCounts.value.LOW }] }],
}))
const trendOption = computed<EChartsOption>(() => {
  const months: { key: string; label: string }[] = []
  const now = new Date()
  for (let index = 5; index >= 0; index--) {
    const date = new Date(now.getFullYear(), now.getMonth() - index, 1)
    months.push({ key: `${date.getFullYear()}-${date.getMonth()}`, label: `${date.getMonth() + 1}月` })
  }
  return {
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
async function load() {
  busy.value = true; error.value = ''
  try {
    const [overview, changeRows, riskRows] = await Promise.all([
      api<Overview>('/reporting/summary'),
      getList<RecordRow>('/governance/changes'),
      getList<RecordRow>('/operations/risks'),
    ])
    summary.value = overview; changes.value = changeRows; risks.value = riskRows
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = false }
}
onMounted(load)
async function download() { exporting.value = true; failure.value = ''; notice.value = ''; try { notice.value = await exportReport(kind.value) } catch (error) { failure.value = errorText(error) } finally { exporting.value = false } }
</script>

<template>
  <header class="page-heading"><div><h1>统计分析</h1><p>查看当前授权范围内的资产与治理指标，并导出相同口径的明细。</p></div><button class="button" :disabled="busy" @click="load"><RefreshCw :size="16" />刷新</button></header>
  <div class="tabs module-tabs" aria-label="统计报表"><button v-for="item in tabs" :key="item.key" :aria-pressed="tab === item.key" @click="tab = item.key">{{ item.label }}</button></div>
  <Operations v-if="tab === 'report-schedules'" collection="report-schedules" />
  <Operations v-else-if="tab === 'report-dashboards'" collection="report-dashboards" />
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
