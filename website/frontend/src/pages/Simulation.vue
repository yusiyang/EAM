<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { EChartsOption } from 'echarts'
import { Play, RefreshCw } from 'lucide-vue-next'
import { api, download, errorText, getList, segment, user, type Asset, type Id, type RecordRow } from '../api'
import { domainLabels, label, matches, time, useResource } from '../ui'
import { titles } from '../navigation'
import ArchitectureGraph from '../ArchitectureGraph.vue'
import Chart from '../Chart.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'
import Operations from '../Operations.vue'

interface Impact { assetId: Id; name: string; domain: Asset['domain']; depth: number; path: { type: string; from: string; to: string; direction: string }[] }
interface SimRun extends RecordRow { assetId: Id; assetName: string; baselineId: string; scenario: string; maxDepth: number; riskLevel: string; affectedCount: number; createdAt: string; result: { impactedAssets: Impact[]; directCount: number; indirectCount: number; totalCount: number; truncated: boolean; algorithmVersion: string } }
const route = useRoute(), router = useRouter()
const tabs = [825, 832, 837, 842, 847, 852]
const tab = computed(() => {
  if (['cases', 'simulation-cases'].includes(String(route.query.tab))) return 852
  return tabs.find(id => String(id) === route.query.tab) ?? 832
})
const runs = useResource<SimRun[]>([]), assets = useResource<Asset[]>([]), detail = useResource<SimRun | null>(null)
const selected = ref(''), scenario = ref('架构变更影响分析'), depth = ref(3), running = ref(false), error = ref('')
const search = ref(''), risk = ref(''), revision = ref(0), focus = ref('')
const notes = ref(''), emergency = ref('')
const levels: Record<string, string> = { HIGH: '高风险', MEDIUM: '中风险', LOW: '低风险', NONE: '无风险' }
const headings: Record<number, string> = { 832: '参数历史', 837: '影响范围', 842: '任务风险清单', 847: '选择同基线方案', 852: '推演报告台账' }
const visible = computed(() => runs.data.value.filter(run => matches([run.assetName, run.assetId, run.scenario, run.baselineId], search.value) && (tab.value !== 842 || !risk.value || run.riskLevel === risk.value)))
const current = computed(() => visible.value.find(run => String(run.id) === focus.value) ?? visible.value[0])
const layers = computed(() => {
  const impacts = current.value?.result.impactedAssets ?? []
  return [
    { name: '一级直接影响', rows: impacts.filter(item => item.depth === 1) },
    { name: '二级间接影响', rows: impacts.filter(item => item.depth === 2) },
    { name: '深层依赖', rows: impacts.filter(item => item.depth > 2) },
  ]
})
function pathText(impact: Impact) {
  return impact.path.map(step => `${step.direction === 'INBOUND' ? '入向' : '出向'} · ${label(step.type)}`).join(' → ')
}
const comparisons = ref<string[]>([])
const compare = computed(() => runs.data.value.filter(run => comparisons.value.includes(String(run.id))))
const sameBaseline = computed(() => new Set(compare.value.map(run => run.baselineId)).size < 2)
function exportRun() {
  if (!detail.data.value) return
  const report = { ...detail.data.value, notes: notes.value.trim(), emergencyPlan: emergency.value.trim() }
  download(new Blob([JSON.stringify(report, null, 2)], { type: 'application/json' }), `eam-simulation-${report.id}.json`)
}
const compareOption = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'axis' }, legend: { top: 0, right: 0 }, grid: { left: 40, right: 16, top: 30, bottom: 28 },
  xAxis: { type: 'category', data: compare.value.map(run => run.scenario) }, yAxis: { type: 'value', minInterval: 1 },
  series: [
    { name: '直接影响', type: 'bar', stack: 'total', barWidth: 26, data: compare.value.map(run => run.result.directCount), itemStyle: { color: '#c00000' } },
    { name: '间接影响', type: 'bar', stack: 'total', data: compare.value.map(run => run.result.indirectCount), itemStyle: { color: '#de9820' } },
  ],
}))
const canRun = computed(() => ['ADMIN', 'DESIGNER', 'REVIEWER'].includes(user.value?.role || ''))
async function refresh() {
  revision.value++
  if (tab.value === 825) return
  if (tab.value === 832) void assets.load(() => getList('/modeling/assets'))
  await runs.load(() => getList('/simulation/runs'))
  if (!runs.error.value) comparisons.value = compare.value.map(run => String(run.id))
}
watch(tab, () => { search.value = ''; detail.clear(); void refresh() }, { immediate: true })
function reuse(run: SimRun) {
  selected.value = String(run.assetId); depth.value = run.maxDepth; scenario.value = run.scenario
  void router.push({ query: { tab: 832 } })
}
async function start() {
  if (!selected.value || !scenario.value.trim() || running.value) return
  running.value = true; error.value = ''
  try {
    const run = await api<SimRun>('/simulation/runs', { method: 'POST', body: { assetId: selected.value, maxDepth: depth.value, scenario: scenario.value.trim() } })
    focus.value = String(run.id)
    if (tab.value === 832) { detail.data.value = run; await refresh() }
  } catch (failure) { error.value = errorText(failure) }
  finally { running.value = false }
}
const open = (id: Id) => detail.load(() => api(`/simulation/runs/${segment(id)}`))
watch(() => detail.data.value?.id, () => { notes.value = ''; emergency.value = '' })
</script>

<template>
  <header class="page-heading"><div><h1>{{ titles[tab] }}</h1><p>基于生效基线遍历上下游依赖。历史结果保留运行时的基线。</p></div><button class="button" @click="refresh"><RefreshCw :size="16" />刷新</button></header>
  <ArchitectureGraph v-if="tab === 825" :refresh="revision" />
  <template v-else>
    <section v-if="tab === 832" class="panel">
      <div class="panel-heading"><div><h2>新建推演</h2><p>一次计算一项资产。仅目标资产和遍历深度参与测算，方案说明用于区分记录。暂不支持停机时段、优先级及项目关联。</p></div></div>
      <form v-if="canRun" class="padded form-grid" @submit.prevent="start">
        <label class="field"><span>目标资产</span><select v-model="selected" required><option value="">选择已发布资产</option><option v-for="asset in assets.data.value" :key="asset.id" :value="String(asset.id)">{{ asset.code }} · {{ asset.name }}</option></select></label>
        <label class="field"><span>遍历深度</span><input v-model.number="depth" required type="number" min="1" max="10"></label>
        <label class="field span-all"><span>方案说明</span><input v-model="scenario" required maxlength="200"></label>
        <p v-if="error || assets.error.value" class="inline-error span-all" role="alert">{{ error || assets.error.value }}</p>
        <div class="dialog-actions span-all"><button class="button primary" :disabled="running || !selected"><Play :size="16" />{{ running ? '计算中…' : '开始仿真' }}</button></div>
      </form>
      <p v-else class="padded">当前角色仅可查看推演记录。</p>
    </section>
    <section class="panel">
      <div class="panel-heading"><div><h2>{{ headings[tab] }}</h2>
        <p>检索最近 100 条推演。{{ tab === 847 ? '可选择 2 至 3 项，暂缺停机、工作量、运维压力和工单绑定数据。' : '点击目标资产查看和导出报告。' }}</p>
      </div></div>
      <div class="controls"><input v-model="search" type="search" aria-label="检索推演" placeholder="资产、方案说明或基线">
        <select v-if="tab === 842" v-model="risk" aria-label="风险等级"><option value="">全部等级</option><option v-for="(name, key) in levels" :key="key" :value="key">{{ name }}</option></select>
      </div>
      <ResourceState :busy="runs.busy.value" :error="runs.error.value" :empty="!visible.length" message="暂无符合条件的仿真记录" @retry="refresh">
        <template v-if="tab === 842">
          <p class="padded">当前算法按影响数量分级，达到 10 项或遍历截断为高风险，3 至 9 项为中风险，1 至 2 项为低风险，0 项为无风险。尚无业务重要度、故障记录、隐患对策及整改派单数据。</p>
          <div class="risk-summary simulation-risk"><div v-for="(name, key) in levels" :key="key" class="risk-tile" :class="key.toLowerCase()"><strong>{{ visible.filter(run => run.riskLevel === key).length }}</strong><small>{{ name }}</small></div></div>
        </template>
        <template v-if="tab === 837 && current">
          <div class="controls"><select :value="current.id" aria-label="推演记录" @change="focus = ($event.target as HTMLSelectElement).value"><option v-for="run in visible" :key="run.id" :value="run.id">{{ run.assetName }} · {{ run.scenario }} · {{ time(run.createdAt) }}</option></select><button class="link" @click="open(current.id)">查看报告</button></div>
          <p class="padded">基线 {{ current.baselineId }} · 遍历深度 {{ current.maxDepth }} · 共影响 {{ current.affectedCount }} 项。未提供资产业务重要度。</p>
          <p v-if="current.result.truncated" class="inline-error">遍历已截断，结果可能不完整。</p>
          <div v-for="layer in layers" :key="layer.name" class="padded"><h3>{{ layer.name }} · {{ layer.rows.length }}</h3>
            <div v-if="layer.rows.length" class="table-scroll"><table><thead><tr><th>影响资产</th><th>架构域</th><th>深度</th><th>依赖路径</th></tr></thead><tbody><tr v-for="item in layer.rows" :key="item.assetId"><td>{{ item.name }}</td><td>{{ domainLabels[item.domain] }}</td><td>{{ item.depth }}</td><td>{{ pathText(item) }}</td></tr></tbody></table></div>
          </div>
        </template>
        <div v-else class="table-scroll"><table><thead><tr><th v-if="tab === 847">比较</th><th>目标与方案</th><th>遍历深度</th><th>影响资产</th><th>风险</th><th>计算时间</th><th v-if="tab === 847">基线</th><th v-if="canRun && [832,847].includes(tab)">操作</th></tr></thead>
          <tbody><tr v-for="run in visible" :key="run.id">
            <td v-if="tab === 847"><input v-model="comparisons" type="checkbox" :aria-label="`比较 ${run.scenario}`" :value="String(run.id)" :disabled="comparisons.length >= 3 && !comparisons.includes(String(run.id))"></td>
            <td><button class="link" @click="open(run.id)">{{ run.assetName || run.assetId }}</button><small>{{ run.scenario }}</small></td><td>{{ run.maxDepth }}</td><td>{{ run.affectedCount }} {{ run.result.truncated ? '（已截断）' : '' }}</td><td><Status :value="run.riskLevel === 'NONE' ? '无风险' : run.riskLevel" /></td><td>{{ time(run.createdAt) }}</td><td v-if="tab === 847">{{ run.baselineId }}</td>
            <td v-if="canRun && [832,847].includes(tab)"><button class="link" @click="reuse(run)">复用参数</button></td>
          </tr></tbody></table></div>
      </ResourceState>
    </section>
    <section v-if="tab === 847 && compare.length > 1" class="panel">
      <div class="panel-heading"><h2>方案比较</h2><button class="link" @click="comparisons = []">清空选择</button></div>
      <p v-if="!sameBaseline" class="padded inline-error">所选记录的参考基线不同，请按同一基线重新推演后比较。</p>
      <template v-else><div class="chart-card"><Chart :option="compareOption" height="220px" label="方案影响对比" /></div>
        <div class="table-scroll"><table><thead><tr><th>目标</th><th>方案</th><th>直接</th><th>间接</th><th>风险</th><th>遍历深度</th><th>影响架构域</th></tr></thead><tbody><tr v-for="run in compare" :key="run.id"><td>{{ run.assetName }}</td><td>{{ run.scenario }}</td><td>{{ run.result.directCount }}</td><td>{{ run.result.indirectCount }}</td><td>{{ levels[run.riskLevel] || label(run.riskLevel) }}</td><td>{{ run.maxDepth }}</td><td>{{ [...new Set(run.result.impactedAssets.map(item => domainLabels[item.domain]))].join('、') || '—' }}</td></tr></tbody></table></div>
      </template>
    </section>
    <Operations v-if="tab === 852" :key="revision" collection="simulation-cases" />
    <el-dialog :model-value="!!detail.data.value || detail.busy.value || !!detail.error.value" title="影响分析报告" class="workspace-dialog" @update:model-value="!$event && detail.clear()">
      <ResourceState :busy="detail.busy.value" :error="detail.error.value"><template v-if="detail.data.value">
        <p>{{ detail.data.value.assetName }} · {{ detail.data.value.scenario }} · 基线 {{ detail.data.value.baselineId }}</p>
        <p>{{ detail.data.value.result.algorithmVersion }} · 直接 {{ detail.data.value.result.directCount }} 项 · 间接 {{ detail.data.value.result.indirectCount }} 项 {{ levels[detail.data.value.riskLevel] || label(detail.data.value.riskLevel) }}</p>
        <p v-if="detail.data.value.result.truncated" class="inline-error">遍历达到规模上限，结果范围可能不完整。</p>
        <div class="table-scroll"><table><thead><tr><th>影响资产</th><th>架构域</th><th>深度</th><th>依赖路径</th></tr></thead><tbody><tr v-for="impact in detail.data.value.result.impactedAssets" :key="impact.assetId"><td>{{ impact.name }}</td><td>{{ domainLabels[impact.domain] }}</td><td>{{ impact.depth }}</td><td>{{ pathText(impact) }}</td></tr></tbody></table><p v-if="!detail.data.value.result.impactedAssets.length" class="padded">当前遍历范围没有命中关联资产。</p></div>
        <label class="field">评估备注<textarea v-model="notes" rows="2"></textarea></label><label class="field">应急处置方案<textarea v-model="emergency" rows="2"></textarea></label>
        <div class="dialog-actions"><span class="muted">补充内容仅写入本次导出文件，关闭后清除。</span><button class="button" @click="exportRun">导出报告</button></div>
      </template></ResourceState>
    </el-dialog>
  </template>
</template>
