<script setup lang="ts">
import { computed, ref } from 'vue'
import { Download, RefreshCw } from 'lucide-vue-next'
import { api, errorText, exportReport, isData, type Overview } from '../api'
import { domainLabels, label, time, useResource } from '../ui'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
const tab = ref('summary'), kind = ref('assets'), exporting = ref(false), notice = ref(''), failure = ref('')
const summary = useResource<(Overview & { baselineId?: string }) | null>(null)
const tabs = [{ key: 'summary', label: '治理指标' }, { key: 'report-schedules', label: '报表计划' }, { key: 'report-dashboards', label: '报表看板' }] as const
const kinds = [{ key: 'assets', label: '资产存量' }, { key: 'changes', label: '变更工单' }, { key: 'baselines', label: '发布基线' }, { key: 'risks', label: '风险台账' }, { key: 'summary', label: '治理概览' }]
const rows = computed(() => Object.entries(summary.data.value?.counts ?? {}).map(([key, counts]) => ({ title: key === 'assetsByDomain' ? '架构域资产分布' : key === 'changesByStatus' ? '工单状态分布' : key, items: isData(counts) ? Object.entries(counts) : [] })))
const load = () => summary.load(() => api('/reporting/summary'))
void load()
async function download() { exporting.value = true; failure.value = ''; notice.value = ''; try { notice.value = await exportReport(kind.value) } catch (error) { failure.value = errorText(error) } finally { exporting.value = false } }
</script>

<template>
  <header class="page-heading"><div><h1>统计报表</h1><p>查看当前授权范围内的资产和治理指标，并导出相同口径的明细。</p></div><button class="button" @click="load"><RefreshCw :size="16" />刷新</button></header>
  <div class="tabs module-tabs" aria-label="统计报表"><button v-for="item in tabs" :key="item.key" :aria-pressed="tab === item.key" @click="tab = item.key">{{ item.label }}</button></div>
  <Operations v-if="tab === 'report-schedules'" collection="report-schedules" />
  <Operations v-else-if="tab === 'report-dashboards'" collection="report-dashboards" />
  <template v-else><ResourceState :busy="summary.busy.value" :error="summary.error.value" @retry="load"><section v-if="summary.data.value" class="metrics"><div v-for="([name, value]) in [['架构资产', summary.data.value.assetCount], ['待评审', summary.data.value.pendingCount], ['基线', summary.data.value.baselineCount], ['风险', summary.data.value.riskCount]]" :key="name" class="metric"><span>{{ name }}</span><strong>{{ value }}</strong></div></section><div class="workbench-grid"><section v-for="row in rows" :key="row.title" class="panel"><div class="panel-heading"><h2>{{ row.title }}</h2></div><div class="table-scroll"><table><thead><tr><th>分类</th><th>数量</th></tr></thead><tbody><tr v-for="[key, value] in row.items" :key="key"><td>{{ domainLabels[key as keyof typeof domainLabels] || label(key) }}</td><td>{{ value }}</td></tr></tbody></table></div></section></div></ResourceState>
  <section class="panel"><div class="panel-heading"><div><h2>报表导出</h2><p>统计时点 {{ time(summary.data.value?.asOf) }}</p></div><div class="button-row"><select v-model="kind" aria-label="报表类型"><option v-for="item in kinds" :key="item.key" :value="item.key">{{ item.label }}</option></select><button class="button primary" :disabled="exporting" @click="download"><Download :size="16" />导出 CSV</button></div></div><p v-if="failure" class="padded inline-error" role="alert">{{ failure }}</p><p v-if="notice" class="padded" role="status">{{ notice }}</p></section></template>
</template>
