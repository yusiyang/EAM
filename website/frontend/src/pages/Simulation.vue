<script setup lang="ts">
import { computed, ref } from 'vue'
import type { EChartsOption } from 'echarts'
import { Play, RefreshCw } from 'lucide-vue-next'
import { api, download, errorText, getList, segment, user, type Asset, type Id, type RecordRow } from '../api'
import { domainLabels, label, time, useResource } from '../ui'
import Chart from '../Chart.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'
import Operations from '../Operations.vue'

interface Impact { assetId: Id; name: string; domain: Asset['domain']; depth: number; path: { type: string; from: string; to: string }[] }
interface SimRun extends RecordRow { assetName: string; baselineId: string; scenario: string; maxDepth: number; riskLevel: string; affectedCount: number; createdAt: string; result: { impactedAssets: Impact[]; directCount: number; indirectCount: number; totalCount: number; truncated: boolean; algorithmVersion: string } }
const runs = useResource<SimRun[]>([]), assets = useResource<Asset[]>([]), detail = useResource<SimRun | null>(null)
const selected = ref(''), scenario = ref('架构变更影响分析'), depth = ref(3), tab = ref('runs'), running = ref(false), error = ref('')
const comparisons = ref<string[]>([])
const compare = computed(() => runs.data.value.filter(run => comparisons.value.includes(String(run.id))))
const sameBaseline = computed(() => new Set(compare.value.map(run => run.baselineId)).size < 2)
const riskCounts = computed(() => ({
  critical: runs.data.value.filter(run => ['CRITICAL', 'MAJOR'].includes(String(run.riskLevel))).length,
  normal: runs.data.value.filter(run => run.riskLevel === 'NORMAL').length,
  low: runs.data.value.filter(run => run.riskLevel === 'LOW').length,
}))
function exportRun() {
  if (!detail.data.value) return
  download(new Blob([JSON.stringify(detail.data.value, null, 2)], { type: 'application/json' }), `eam-simulation-${detail.data.value.id || 'run'}.json`)
}
const compareOption = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'axis' },
  legend: { top: 0, right: 0, icon: 'circle', itemWidth: 8, itemHeight: 8, textStyle: { color: '#7a8699', fontSize: 12 } },
  grid: { left: 40, right: 16, top: 30, bottom: 28 },
  xAxis: { type: 'category', data: compare.value.map(run => run.scenario), axisLabel: { color: '#7a8699' }, axisLine: { lineStyle: { color: '#e5e8ee' } } },
  yAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#f0f2f5' } }, axisLabel: { color: '#7a8699' } },
  series: [
    { name: '直接影响', type: 'bar', stack: 'total', barWidth: 26, data: compare.value.map(run => run.result?.directCount ?? 0), itemStyle: { color: '#f58220' } },
    { name: '间接影响', type: 'bar', stack: 'total', data: compare.value.map(run => run.result?.indirectCount ?? 0), itemStyle: { color: '#ffc069' } },
  ],
}))
const canRun = computed(() => ['ADMIN', 'DESIGNER', 'REVIEWER'].includes(user.value?.role || ''))
const refresh = () => runs.load(() => getList('/simulation/runs'))
void refresh()
void assets.load(() => getList('/modeling/assets'))
async function start() {
  if (!selected.value || !scenario.value.trim() || running.value) return
  running.value = true; error.value = ''
  try { detail.data.value = await api('/simulation/runs', { method: 'POST', body: { assetId: selected.value, maxDepth: depth.value, scenario: scenario.value.trim() } }); await refresh() }
  catch (failure) { error.value = errorText(failure) }
  finally { running.value = false }
}
const open = (id: Id) => detail.load(() => api(`/simulation/runs/${segment(id)}`))
</script>

<template>
  <header class="page-heading"><div><h1>影响仿真</h1><p>基于当前生效基线追踪上下游依赖，比较推演结果。</p></div><button class="button" @click="refresh"><RefreshCw :size="16" />刷新</button></header>
  <div class="tabs module-tabs" aria-label="仿真管理"><button :aria-pressed="tab === 'runs'" @click="tab = 'runs'">仿真任务</button><button :aria-pressed="tab === 'cases'" @click="tab = 'cases'">案例库</button></div>
  <Operations v-if="tab === 'cases'" collection="simulation-cases" />
  <template v-else>
    <div class="risk-summary simulation-risk"><div class="risk-tile high"><strong>{{ riskCounts.critical }}</strong><small>重大/较大风险</small></div><div class="risk-tile medium"><strong>{{ riskCounts.normal }}</strong><small>一般风险</small></div><div class="risk-tile low"><strong>{{ riskCounts.low }}</strong><small>低风险</small></div></div>
    <section v-if="canRun" class="panel"><div class="panel-heading"><h2>新建推演</h2></div><form class="padded form-grid" @submit.prevent="start"><label class="field"><span>目标资产</span><select v-model="selected" required><option value="">选择已发布资产</option><option v-for="asset in assets.data.value" :key="asset.id" :value="String(asset.id)">{{ asset.code }} · {{ asset.name }}</option></select></label><label class="field"><span>遍历深度</span><input v-model.number="depth" required type="number" min="1" max="10"></label><label class="field span-all"><span>方案说明</span><input v-model="scenario" required maxlength="200"></label><p v-if="error || assets.error.value" class="inline-error span-all" role="alert">{{ error || assets.error.value }}</p><div class="dialog-actions span-all"><button class="button primary" :disabled="running || !selected"><Play :size="16" />{{ running ? '计算中…' : '开始仿真' }}</button></div></form></section>
    <section class="panel"><div class="panel-heading"><div><h2>运行记录</h2><p>选择记录进行同基线比较。</p></div></div><ResourceState :busy="runs.busy.value" :error="runs.error.value" :empty="!runs.data.value.length" message="暂无仿真记录" @retry="refresh"><div class="table-scroll"><table><thead><tr><th>比较</th><th>目标与方案</th><th>影响资产</th><th>风险</th><th>计算时间</th></tr></thead><tbody><tr v-for="run in runs.data.value" :key="run.id"><td><input v-model="comparisons" type="checkbox" :aria-label="`比较 ${run.scenario}`" :value="String(run.id)" :disabled="comparisons.length >= 3 && !comparisons.includes(String(run.id))"></td><td><button class="link" @click="open(run.id)">{{ run.assetName || run.assetId }}</button><small>{{ run.scenario }}</small></td><td>{{ run.affectedCount }}</td><td><Status :value="run.riskLevel" /></td><td>{{ time(run.createdAt) }}</td></tr></tbody></table></div></ResourceState></section>
    <section v-if="compare.length > 1" class="panel"><div class="panel-heading"><h2>方案比较</h2></div><p v-if="!sameBaseline" class="padded inline-error">所选记录的参考基线不同，请按同一基线重新推演后比较。</p><template v-else><div class="chart-card"><Chart :option="compareOption" height="220px" label="方案影响对比" /></div><div class="table-scroll"><table><thead><tr><th>方案</th><th>直接</th><th>间接</th><th>风险</th><th>遍历深度</th></tr></thead><tbody><tr v-for="run in compare" :key="run.id"><td>{{ run.scenario }}</td><td>{{ run.result?.directCount }}</td><td>{{ run.result?.indirectCount }}</td><td>{{ label(run.riskLevel) }}</td><td>{{ run.maxDepth }}</td></tr></tbody></table></div></template></section>
    <el-dialog :model-value="!!detail.data.value || detail.busy.value || !!detail.error.value" title="影响分析报告" class="workspace-dialog" @update:model-value="!$event && detail.clear()"><div v-if="detail.data.value" class="dialog-actions"><button class="button" @click="exportRun">导出报告</button></div><ResourceState :busy="detail.busy.value" :error="detail.error.value"><template v-if="detail.data.value"><p>{{ detail.data.value.scenario }} · 基线 {{ detail.data.value.baselineId }}</p><p v-if="detail.data.value.result?.truncated" class="inline-error">遍历达到规模上限，结果范围可能不完整。</p><div class="table-scroll"><table><thead><tr><th>影响资产</th><th>架构域</th><th>深度</th><th>路径类型</th></tr></thead><tbody><tr v-for="impact in detail.data.value.result?.impactedAssets" :key="impact.assetId"><td>{{ impact.name }}</td><td>{{ domainLabels[impact.domain] }}</td><td>{{ impact.depth }}</td><td>{{ impact.path.map(step => label(step.type)).join(' → ') }}</td></tr></tbody></table><p v-if="!detail.data.value.result?.impactedAssets.length" class="padded">当前基线没有命中关联资产。</p></div></template></ResourceState></el-dialog>
  </template>
</template>
